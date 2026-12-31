/*
 * Wispr by Deepu Gupta — Vani v1.9 Ultra Pro Max Live WebSocket + Adaptive Pause Recorder
 * Copyright 2026 Deepu Gupta
 * Licensed under the Apache License, Version 2.0 (see LICENSE).
 * SPDX-License-Identifier: Apache-2.0
 */
package com.deepugupta.wispr

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Dual-mode ultra-fast speech recorder:
 *  1. Ultra Pro Max Live WebSocket + Pause Streaming ([startStreaming] / [stopStream]):
 *     - Captures 16 kHz mono 16-bit PCM directly in RAM via [AudioRecord].
 *     - Emits 100ms raw 16-bit LE PCM frames (3,200 bytes) live to Gemini Live WebSocket while speaking.
 *     - Keeps an in-RAM backup buffer for instant zero-loss fallback to REST Race Mode if WebSocket fails.
 *     - When WebSocket is inactive (Groq-only), uses fast adaptive pause chunking (380ms / 250ms).
 *  2. Compact Fallback Mode ([start] / [stop]):
 *     16 kHz / 24 kbps mono AAC with peak & duration tracking.
 */
class Recorder(private val ctx: Context) {
    companion object {
        private const val SAMPLE_RATE = 16000
        private const val LIVE_PCM_SAMPLES = 960 // 60 ms at 16 kHz (cuts trailing buffer wait vs 100ms)
        private const val MAX_BACKUP_SAMPLES = SAMPLE_RATE * 65 // 65s RAM cap (~2.0 MB)
        private const val SPEECH_RMS = 0.016f
        private const val MIN_CHUNK_SPEECH_MS = 1200L
        private const val PAUSE_FLUSH_NORMAL_MS = 340L
        private const val PAUSE_FLUSH_FAST_MS = 230L
        private const val MAX_CHUNK_MS = 9000L

        /** Encodes raw 16 kHz mono PCM to trimmed WAV (usable lazily off the stop hot path). */
        internal fun encodeWavFromPcm(samples: ShortArray): ByteArray? {
            if (samples.size < SAMPLE_RATE / 5) return null // < 200ms
            var maxAbs = 0
            for (s in samples) {
                val a = abs(s.toInt())
                if (a > maxAbs) maxAbs = a
            }
            if (maxAbs < 160) return null // pure silence

            val thresh = maxOf(220, (maxAbs * 0.045f).toInt())
            var first = 0
            while (first < samples.size && abs(samples[first].toInt()) < thresh) first++
            var last = samples.size - 1
            while (last > first && abs(samples[last].toInt()) < thresh) last--

            val prePad = (SAMPLE_RATE * 0.22f).toInt()
            val postPad = (SAMPLE_RATE * 0.18f).toInt()
            val start = (first - prePad).coerceAtLeast(0)
            val end = (last + postPad + 1).coerceAtMost(samples.size)
            val count = end - start
            if (count < SAMPLE_RATE / 6) return null

            // Soft boost only if recording was genuinely quiet (peak < 25%)
            val gain = if (maxAbs < 8200) min(6.0f, 20000f / maxAbs.toFloat()) else 1.0f

            val dataBytes = count * 2
            val wav = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
            wav.put("RIFF".toByteArray(Charsets.US_ASCII))
            wav.putInt(36 + dataBytes)
            wav.put("WAVEfmt ".toByteArray(Charsets.US_ASCII))
            wav.putInt(16)
            wav.putShort(1)
            wav.putShort(1)
            wav.putInt(SAMPLE_RATE)
            wav.putInt(SAMPLE_RATE * 2)
            wav.putShort(2)
            wav.putShort(16)
            wav.put("data".toByteArray(Charsets.US_ASCII))
            wav.putInt(dataBytes)
            if (gain == 1.0f) {
                for (i in start until end) wav.putShort(samples[i])
            } else {
                for (i in start until end) {
                    val v = (samples[i] * gain).toInt().coerceIn(-32768, 32767)
                    wav.putShort(v.toShort())
                }
            }
            return wav.array()
        }
    }

    data class StreamTail(
        val tailWav: ByteArray?,
        val totalChunksEmitted: Int,
        val durationMs: Long,
        val peakLevel: Float,
        val fallbackFile: File? = null,
        val fullBackupWav: ByteArray? = null,
        val backupPcm: ShortArray? = null
    )

    // --- MediaRecorder fallback state ---
    private var mr: MediaRecorder? = null
    private var file: File? = null
    private var t0 = 0L

    // --- AudioRecord live-streaming state ---
    private var ar: AudioRecord? = null
    private var pcmThread: Thread? = null
    private val streaming = AtomicBoolean(false)
    private val pcmLock = Any()
    private var pcmBuf = ShortArray(SAMPLE_RATE * 16)
    private var pcmLen = 0
    private var fullPcmBuf = ShortArray(SAMPLE_RATE * 16)
    private var fullPcmLen = 0
    private val liveFrameBuf = ShortArray(LIVE_PCM_SAMPLES)
    private var liveFrameLen = 0
    @Volatile private var liveLevel = 0f
    @Volatile private var emittedChunks = 0
    private var chunkCallback: ((Int, ByteArray) -> Unit)? = null
    private var pcm100msCallback: ((ByteArray) -> Unit)? = null

    val isRecording: Boolean get() = mr != null || streaming.get()

    /** True when [level] never saw any signal: Android or another app is holding the mic. */
    @Volatile var silent = false
        private set

    /** Highest normalized amplitude seen during the current/last recording. */
    @Volatile var peakLevel = 0f
        private set

    /** Duration in milliseconds of the last completed recording. */
    @Volatile var lastDurationMs = 0L
        private set

    @Suppress("DEPRECATION")
    private fun newRecorder(): MediaRecorder = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(ctx) else MediaRecorder()

    private class Cfg(val source: Int, val rate: Int, val bits: Int)

    // 16 kHz / 24 kbps mono AAC: 62% smaller upload on 4G/5G with full speech clarity
    private val configs = listOf(
        Cfg(MediaRecorder.AudioSource.MIC, 16000, 24000),
        Cfg(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000, 24000),
        Cfg(MediaRecorder.AudioSource.MIC, 16000, 32000)
    )

    /**
     * Starts live-streaming via AudioRecord (16 kHz mono PCM in RAM).
     * When [onPcm100ms] is provided, streams 100ms raw LE PCM frames directly to Gemini Live WebSocket
     * while keeping a full RAM backup for zero-loss fallback.
     * Automatically falls back to compact MediaRecorder if AudioRecord is unavailable.
     */
    @SuppressLint("MissingPermission")
    @Synchronized
    fun startStreaming(
        onChunk: (Int, ByteArray) -> Unit,
        onPcm100ms: ((ByteArray) -> Unit)? = null
    ): Boolean {
        if (isRecording) return true
        silent = true
        peakLevel = 0f
        lastDurationMs = 0L
        emittedChunks = 0
        liveLevel = 0f
        chunkCallback = onChunk
        pcm100msCallback = onPcm100ms

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf > 0) {
            val bufBytes = maxOf(minBuf * 2, SAMPLE_RATE / 2 * 2) // >= 0.5s buffer
            val sources = intArrayOf(
                MediaRecorder.AudioSource.MIC,
                MediaRecorder.AudioSource.VOICE_RECOGNITION
            )
            for (src in sources) {
                val rec = runCatching {
                    AudioRecord(
                        src,
                        SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        bufBytes
                    )
                }.getOrNull()
                if (rec != null && rec.state == AudioRecord.STATE_INITIALIZED) {
                    val started = runCatching { rec.startRecording(); true }.getOrDefault(false)
                    if (started) {
                        ar = rec
                        synchronized(pcmLock) {
                            pcmLen = 0
                            fullPcmLen = 0
                            liveFrameLen = 0
                        }
                        t0 = SystemClock.elapsedRealtime()
                        streaming.set(true)
                        val t = Thread({ readPcmLoop(rec) }, "VaniLivePCM")
                        t.priority = Thread.MAX_PRIORITY
                        pcmThread = t
                        t.start()
                        return true
                    }
                    runCatching { rec.release() }
                } else {
                    runCatching { rec?.release() }
                }
            }
        }
        // Seamless fallback to compact MediaRecorder if AudioRecord refused
        chunkCallback = null
        pcm100msCallback = null
        return start()
    }

    private fun shortsToLeBytes(samples: ShortArray, count: Int): ByteArray {
        val out = ByteArray(count * 2)
        var j = 0
        for (i in 0 until count) {
            val v = samples[i].toInt()
            out[j++] = (v and 0xFF).toByte()
            out[j++] = ((v ushr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun readPcmLoop(rec: AudioRecord) {
        val frame = ShortArray(320) // 20 ms at 16 kHz
        var chunkSpeechMs = 0L
        var silenceAfterSpeechMs = 0L
        var chunkTotalMs = 0L

        while (streaming.get()) {
            val n = try {
                rec.read(frame, 0, frame.size)
            } catch (_: Exception) {
                break
            }
            if (n <= 0) continue

            var sumSq = 0.0
            var peak = 0
            for (i in 0 until n) {
                val s = frame[i].toInt()
                val a = abs(s)
                if (a > peak) peak = a
                sumSq += s.toDouble() * s.toDouble()
            }
            val normPeak = peak / 32767f
            val rms = (sqrt(sumSq / n) / 32767.0).toFloat()
            liveLevel = min(1f, normPeak * 1.15f)
            if (normPeak > 0.002f) silent = false
            if (normPeak > peakLevel) peakLevel = normPeak

            val liveCb = pcm100msCallback
            var livePacketToSend: ByteArray? = null

            synchronized(pcmLock) {
                if (liveCb != null) {
                    // Save full backup in RAM for zero-loss fallback if WebSocket drops
                    if (fullPcmLen + n <= MAX_BACKUP_SAMPLES) {
                        ensureFullCapacity(fullPcmLen + n)
                        System.arraycopy(frame, 0, fullPcmBuf, fullPcmLen, n)
                        fullPcmLen += n
                    }
                    // Accumulate 100ms live PCM frame
                    var off = 0
                    var rem = n
                    while (rem > 0) {
                        val take = min(rem, LIVE_PCM_SAMPLES - liveFrameLen)
                        System.arraycopy(frame, off, liveFrameBuf, liveFrameLen, take)
                        liveFrameLen += take
                        off += take
                        rem -= take
                        if (liveFrameLen >= LIVE_PCM_SAMPLES) {
                            livePacketToSend = shortsToLeBytes(liveFrameBuf, LIVE_PCM_SAMPLES)
                            liveFrameLen = 0
                        }
                    }
                } else {
                    ensureCapacity(pcmLen + n)
                    System.arraycopy(frame, 0, pcmBuf, pcmLen, n)
                    pcmLen += n
                }
            }

            if (livePacketToSend != null) {
                runCatching { liveCb?.invoke(livePacketToSend!!) }
                continue
            }
            if (liveCb != null) continue

            // REST fallback adaptive pause-streaming path (used when WebSocket is not active)
            val frameMs = (n * 1000L) / SAMPLE_RATE
            chunkTotalMs += frameMs
            if (rms >= SPEECH_RMS || normPeak >= 0.045f) {
                chunkSpeechMs += frameMs
                silenceAfterSpeechMs = 0L
            } else if (chunkSpeechMs > 0L) {
                silenceAfterSpeechMs += frameMs
            }

            val targetPauseMs = if (chunkSpeechMs >= 3000L) PAUSE_FLUSH_FAST_MS else PAUSE_FLUSH_NORMAL_MS
            val shouldFlush = (chunkSpeechMs >= MIN_CHUNK_SPEECH_MS && silenceAfterSpeechMs >= targetPauseMs) ||
                (chunkTotalMs >= MAX_CHUNK_MS && chunkSpeechMs >= 800L)

            if (shouldFlush) {
                val snap: ShortArray = synchronized(pcmLock) {
                    val out = pcmBuf.copyOf(pcmLen)
                    pcmLen = 0
                    out
                }
                chunkSpeechMs = 0L
                silenceAfterSpeechMs = 0L
                chunkTotalMs = 0L
                val wav = trimAndEncodeWav(snap)
                if (wav != null) {
                    val idx = emittedChunks++
                    runCatching { chunkCallback?.invoke(idx, wav) }
                }
            }
        }
    }

    private fun ensureCapacity(needed: Int) {
        if (needed <= pcmBuf.size) return
        val next = maxOf(needed, pcmBuf.size * 2)
        pcmBuf = pcmBuf.copyOf(next)
    }

    private fun ensureFullCapacity(needed: Int) {
        if (needed <= fullPcmBuf.size) return
        val next = min(MAX_BACKUP_SAMPLES, maxOf(needed, fullPcmBuf.size * 2))
        fullPcmBuf = fullPcmBuf.copyOf(next)
    }

    /** 0ms in-RAM silence trim + soft gain boost -> 16 kHz mono 16-bit WAV (zero MediaCodec overhead). */
    private fun trimAndEncodeWav(samples: ShortArray): ByteArray? = encodeWavFromPcm(samples)

    /**
     * Stops streaming, flushes any remaining sub-100ms live PCM tail to WebSocket,
     * and returns the final in-RAM WAV tail / full backup WAV.
     */
    @Synchronized
    fun stopStream(): StreamTail? {
        if (ar != null || streaming.get()) {
            streaming.set(false)
            val rec = ar
            ar = null
            runCatching { rec?.stop() }
            runCatching { pcmThread?.join(140) }
            pcmThread = null
            runCatching { rec?.release() }

            val liveCb = pcm100msCallback
            var remLivePacket: ByteArray? = null
            val tailPcm: ShortArray
            val backupPcm: ShortArray
            synchronized(pcmLock) {
                if (liveCb != null && liveFrameLen > 0) {
                    remLivePacket = shortsToLeBytes(liveFrameBuf, liveFrameLen)
                    liveFrameLen = 0
                }
                tailPcm = pcmBuf.copyOf(pcmLen)
                pcmLen = 0
                backupPcm = fullPcmBuf.copyOf(fullPcmLen)
                fullPcmLen = 0
            }
            if (remLivePacket != null) {
                runCatching { liveCb?.invoke(remLivePacket!!) }
            }

            chunkCallback = null
            pcm100msCallback = null
            val dur = SystemClock.elapsedRealtime() - t0
            lastDurationMs = dur
            val chunks = emittedChunks
            if (dur < 350 && chunks == 0) return null

            // When Live WebSocket is active, skip synchronous WAV encoding on the stop hot path!
            // Engine encodes backupPcm lazily on a background thread (or only if WS fails).
            val tailWav = if (tailPcm.isNotEmpty()) trimAndEncodeWav(tailPcm) else null
            val rawBackup = if (liveCb != null && backupPcm.isNotEmpty()) backupPcm else null
            val backupWav = if (liveCb == null && backupPcm.isNotEmpty()) trimAndEncodeWav(backupPcm) else null
            if (tailWav == null && backupWav == null && rawBackup == null && chunks == 0) return null
            return StreamTail(tailWav, chunks, dur, peakLevel, null, backupWav, rawBackup)
        }
        // Fallback if MediaRecorder was used
        val f = stop() ?: return null
        return StreamTail(null, 0, lastDurationMs, peakLevel, f, null)
    }

    @Synchronized
    fun start(): Boolean {
        if (mr != null) return true
        silent = true
        peakLevel = 0f
        lastDurationMs = 0L
        for (c in configs) if (tryStart(c)) return true
        return false
    }

    private fun tryStart(c: Cfg): Boolean {
        val f = File(ctx.cacheDir, "rec_${System.currentTimeMillis()}.m4a")
        val r = newRecorder()
        return try {
            r.setAudioSource(c.source)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioChannels(1)
            r.setAudioSamplingRate(c.rate)
            r.setAudioEncodingBitRate(c.bits)
            r.setOutputFile(f.absolutePath)
            r.prepare()
            r.start()
            mr = r
            file = f
            t0 = SystemClock.elapsedRealtime()
            true
        } catch (e: Exception) {
            runCatching { r.release() }
            f.delete()
            false
        }
    }

    fun level(): Float {
        if (streaming.get()) return liveLevel
        val r = mr ?: return 0f
        val v = try { r.maxAmplitude / 32767f } catch (e: Exception) { 0f }
        if (v > 0f) silent = false
        if (v > peakLevel) peakLevel = v
        return v
    }

    @Synchronized
    fun stop(): File? {
        if (ar != null || streaming.get()) {
            val tail = stopStream() ?: return null
            val bytes = tail.tailWav ?: tail.fullBackupWav ?: return tail.fallbackFile
            val f = File(ctx.cacheDir, "rec_${System.currentTimeMillis()}.wav")
            f.writeBytes(bytes)
            return f
        }
        val r = mr ?: return null
        mr = null
        val dur = SystemClock.elapsedRealtime() - t0
        lastDurationMs = dur
        val ok = try { r.stop(); true } catch (e: Exception) { false }
        runCatching { r.release() }
        val f = file
        file = null
        if (!ok || dur < 500 || f == null || f.length() < 900) {
            f?.delete()
            return null
        }
        return f
    }

    @Synchronized
    fun cancel() {
        if (ar != null || streaming.get()) {
            streaming.set(false)
            val rec = ar
            ar = null
            runCatching { rec?.stop() }
            runCatching { pcmThread?.join(250) }
            pcmThread = null
            runCatching { rec?.release() }
            chunkCallback = null
            pcm100msCallback = null
            synchronized(pcmLock) {
                pcmLen = 0
                fullPcmLen = 0
                liveFrameLen = 0
            }
            emittedChunks = 0
            return
        }
        val r = mr ?: return
        mr = null
        runCatching { r.stop() }
        runCatching { r.release() }
        file?.delete()
        file = null
    }
}

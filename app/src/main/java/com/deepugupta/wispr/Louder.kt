// Wispr by Deepu Gupta. Copyright 2026 Deepu Gupta. SPDX-License-Identifier: Apache-2.0
package com.deepugupta.wispr

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Audio conditioner (v19):
 *  - Trims leading & trailing dead silence with 480ms pre-roll and 192ms post-roll (Amical VAD timings)
 *    so STT receives crisp speech without silence hallucinations.
 *  - Boosts quiet recordings (99.5th percentile peak <= 0.25) up to 0.7 (max 10x gain).
 *  - Outputs 16 kHz mono 16-bit WAV when trimmed or boosted; falls back safely to [src] on any error.
 */
object Louder {
    private const val QUIET = 0.25f
    private const val TARGET = 0.7f
    private const val MAX_GAIN = 10f
    private const val MAX_US = 5 * 60 * 1_000_000L
    private const val SILENCE_FRAME_PEAK = 0.012f // ~393 / 32767
    private const val FRAME_MS = 32
    private const val PRE_ROLL_FRAMES = 15  // ~480ms
    private const val POST_ROLL_FRAMES = 6  // ~192ms

    /** Returns a silence-trimmed / boosted 16 kHz WAV next to [src], or [src] if unchanged/error. */
    fun boost(src: File): File = runCatching {
        val (pcm, rate) = decode(src) ?: return src
        val out = condition(pcm, rate) ?: return src
        File(src.path + ".wav").apply { writeBytes(out) }
    }.getOrDefault(src)

    /** Trims leading/trailing silence and boosts quiet speech; returns 16 kHz WAV bytes or null if no change needed. */
    internal fun condition(pcm: ShortArray, rate: Int): ByteArray? {
        if (pcm.isEmpty()) return null
        val step = (rate / 16000).coerceAtLeast(1)
        val hz = rate / step
        val total16k = pcm.size / step
        if (total16k < hz / 4) return null // < 250ms, leave alone

        // Downsample to 16 kHz mono buffer first
        val mono = ShortArray(total16k)
        for (i in 0 until total16k) {
            var sum = 0
            for (k in 0 until step) sum += pcm[i * step + k]
            mono[i] = (sum / step).toShort()
        }

        // 99.5th percentile peak so a single tap doesn't mask quiet speech
        val sorted = IntArray(mono.size) { abs(mono[it].toInt()) }.apply { sort() }
        val peak = sorted[((sorted.size - 1) * 0.995).toInt()] / 32767f
        if (peak <= 0f) return null

        // Energy-based leading & trailing silence trim with Amical pre-roll / post-roll
        val frameSamples = (hz * FRAME_MS / 1000).coerceAtLeast(256)
        val numFrames = (mono.size + frameSamples - 1) / frameSamples
        val thresh = (SILENCE_FRAME_PEAK * 32767f).toInt().coerceAtMost(((peak * 0.15f) * 32767f).toInt().coerceAtLeast(180))
        var firstSpeech = -1
        var lastSpeech = -1
        for (f in 0 until numFrames) {
            val s0 = f * frameSamples
            val s1 = minOf(s0 + frameSamples, mono.size)
            var fPeak = 0
            for (j in s0 until s1) {
                val a = abs(mono[j].toInt())
                if (a > fPeak) fPeak = a
            }
            if (fPeak >= thresh) {
                if (firstSpeech < 0) firstSpeech = f
                lastSpeech = f
            }
        }

        val startFrame = if (firstSpeech >= 0) (firstSpeech - PRE_ROLL_FRAMES).coerceAtLeast(0) else 0
        val endFrame = if (lastSpeech >= 0) (lastSpeech + POST_ROLL_FRAMES + 1).coerceAtMost(numFrames) else numFrames
        val startSample = (startFrame * frameSamples).coerceIn(0, mono.size)
        val endSample = (endFrame * frameSamples).coerceIn(startSample, mono.size)
        val trimmedLen = endSample - startSample
        val meaningfullyTrimmed = (mono.size - trimmedLen) >= (hz * 3) && trimmedLen >= (hz / 3) // only expand to WAV if >= 3s silence saved
        val needsBoost = peak <= QUIET

        if (!meaningfullyTrimmed && !needsBoost) return null

        val sStart = if (meaningfullyTrimmed) startSample else 0
        val sEnd = if (meaningfullyTrimmed) endSample else mono.size
        val n = sEnd - sStart
        val gain = if (needsBoost) minOf(TARGET / peak, MAX_GAIN) else 1f

        val wav = ByteBuffer.allocate(44 + n * 2).order(ByteOrder.LITTLE_ENDIAN)
        wav.put("RIFF".toByteArray()).putInt(36 + n * 2).put("WAVEfmt ".toByteArray())
        wav.putInt(16).putShort(1).putShort(1).putInt(hz).putInt(hz * 2).putShort(2).putShort(16)
        wav.put("data".toByteArray()).putInt(n * 2)
        for (i in sStart until sEnd) {
            val v = if (gain == 1f) mono[i].toInt() else (mono[i].toInt() * gain).roundToInt().coerceIn(-32768, 32767)
            wav.putShort(v.toShort())
        }
        return wav.array()
    }

    private fun decode(src: File): Pair<ShortArray, Int>? {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(src.path)
            val format = ex.getTrackFormat(0)
            if (format.getLong(MediaFormat.KEY_DURATION) > MAX_US) return null
            ex.selectTrack(0)
            val c = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec = c
            c.configure(format, null, null, 0)
            c.start()
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val bytes = ByteArrayOutputStream()
            val info = MediaCodec.BufferInfo()
            var fed = false
            var idle = 0
            while (idle < 500) {
                if (!fed) {
                    val i = c.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val size = ex.readSampleData(c.getInputBuffer(i)!!, 0)
                        fed = size < 0
                        c.queueInputBuffer(i, 0, maxOf(size, 0), if (fed) 0 else ex.sampleTime, if (fed) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                        if (!fed) ex.advance()
                    }
                }
                val o = c.dequeueOutputBuffer(info, 10_000)
                if (o >= 0) {
                    idle = 0
                    val chunk = ByteArray(info.size)
                    c.getOutputBuffer(o)!!.apply { position(info.offset) }.get(chunk)
                    bytes.write(chunk)
                    c.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        val all = ByteBuffer.wrap(bytes.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        return ShortArray(all.limit() / channels) { all.get(it * channels) } to rate
                    }
                } else if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    rate = c.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = c.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                } else idle++
            }
            return null // the decoder stalled: keep the original
        } finally {
            codec?.release()
            ex.release()
        }
    }
}

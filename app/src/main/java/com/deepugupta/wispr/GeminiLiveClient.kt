/*
 * Vani v1.9 Ultra Pro Max — Real-Time WebSocket Streaming ASR (gemini-transcribe-live-1)
 * Streams 100ms 16 kHz PCM chunks over BidiGenerateContent WebSocket while the user speaks
 * so Stop-to-Paste finishes in ~200-400ms (Gboard-class instant feel) with SMART cleanup.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.deepugupta.wispr

import android.os.SystemClock
import android.util.Base64
import android.util.Log
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class GeminiLiveClient(
    private val apiKey: String,
    private val langCode: String = "auto",
    private val vocab: List<String> = emptyList(),
    private val smartMode: Boolean = true
) {
    companion object {
        private const val TAG = "VaniLiveWS"
        private const val MAX_BUFFERED_CHUNKS = 80 // ~8 seconds pre-setup buffer

        private val wsHttp: OkHttpClient = OkHttpClient.Builder()
            .dns(Gemini.sharedDns)
            .connectionPool(
                ConnectionPool(
                    4,
                    ModelConfig.HTTP_KEEP_ALIVE_MINUTES,
                    TimeUnit.MINUTES
                )
            )
            .protocols(listOf(Protocol.HTTP_1_1))
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS) // Required for OkHttp WebSockets
            .writeTimeout(8, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

        private val wsWarmHttp: OkHttpClient by lazy {
            wsHttp.newBuilder()
                .connectTimeout(4, TimeUnit.SECONDS)
                .readTimeout(4, TimeUnit.SECONDS)
                .writeTimeout(4, TimeUnit.SECONDS)
                .callTimeout(4, TimeUnit.SECONDS)
                .build()
        }
        private val warmInFlight = AtomicBoolean(false)

        /** Pre-warms the WebSocket HTTP/1.1 TLS socket pool so LiveWS skips cold handshake on mic tap. */
        fun prewarm() {
            if (!warmInFlight.compareAndSet(false, true)) return
            try {
                runCatching {
                    val req = Request.Builder().url("https://generativelanguage.googleapis.com/").head().build()
                    wsWarmHttp.newCall(req).execute().close()
                }
            } finally {
                warmInFlight.set(false)
            }
        }

        private fun mapBcp47(lang: String): String? = when (lang.trim().lowercase()) {
            "en" -> "en-US"
            "hi" -> "hi-IN"
            "bn" -> "bn-IN"
            "ta" -> "ta-IN"
            "te" -> "te-IN"
            "mr" -> "mr-IN"
            "gu" -> "gu-IN"
            "kn" -> "kn-IN"
            "ml" -> "ml-IN"
            "pa" -> "pa-IN"
            "bgc" -> "hi-IN"
            "ur" -> "ur-PK"
            "zh" -> "zh-CN"
            "ja" -> "ja-JP"
            "ko" -> "ko-KR"
            "es" -> "es-ES"
            "fr" -> "fr-FR"
            "de" -> "de-DE"
            "it" -> "it-IT"
            "pt" -> "pt-BR"
            "ru" -> "ru-RU"
            "ar" -> "ar-SA"
            "tr" -> "tr-TR"
            "vi" -> "vi-VN"
            "th" -> "th-TH"
            "id" -> "id-ID"
            "nl" -> "nl-NL"
            "pl" -> "pl-PL"
            else -> null
        }
    }

    data class LiveResult(
        val text: String,
        val isFinal: Boolean,
        val failed: Boolean,
        val errorCode: Int = 0,
        val errorMsg: String = "",
        val waitMs: Long = 0L,
        val setupWaitMs: Long = 0L,
        val tailWaitMs: Long = 0L
    )

    private val lock = Any()
    private val pendingPcm = ArrayDeque<ByteArray>()
    private var ws: WebSocket? = null

    private val started = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    @Volatile private var setupDone = false
    @Volatile private var streamEndSent = false
    @Volatile private var failed = false
    @Volatile private var errorCode = 0
    @Volatile private var errorMsg = ""

    @Volatile private var finalText = ""
    @Volatile private var interimText = ""
    @Volatile private var finalReceivedAfterEnd = false

    private val setupLatch = CountDownLatch(1)
    private val finalLatch = CountDownLatch(1)

    fun start() {
        if (!started.compareAndSet(false, true)) return
        val url = "${ModelConfig.GEMINI_LIVE_WS_URL}?key=$apiKey"
        val req = Request.Builder().url(url).build()
        ws = wsHttp.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (closed.get()) {
                    webSocket.close(1000, "cancelled")
                    return
                }
                val setup = buildSetupPayload()
                webSocket.send(setup)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleServerFrame(text)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                // Gemini Live API frequently delivers JSON frames as UTF-8 binary frames
                handleServerFrame(bytes.utf8())
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val code = response?.code ?: 0
                failed = true
                errorCode = code
                errorMsg = t.message.orEmpty().take(100)
                Log.w(TAG, "WebSocket failure ($code): $errorMsg")
                setupLatch.countDown()
                finalLatch.countDown()
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (code != 1000 && code != 1001) {
                    failed = true
                    errorCode = code
                    errorMsg = reason.take(100)
                }
                webSocket.close(1000, null)
                setupLatch.countDown()
                finalLatch.countDown()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                setupLatch.countDown()
                finalLatch.countDown()
            }
        })
    }

    private fun buildSetupPayload(): String {
        val transcriptionCfg = JSONObject().apply {
            if (smartMode) put("mode", "SMART")
            val bcp = mapBcp47(langCode)
            if (bcp != null) {
                put("languageCodes", JSONArray().put(bcp))
            } else {
                put("languageCodes", JSONArray())
            }
            if (vocab.isNotEmpty()) {
                val arr = JSONArray()
                for (term in vocab.take(1000)) {
                    val t = term.trim()
                    if (t.isNotEmpty()) arr.put(t)
                }
                if (arr.length() > 0) put("customVocabulary", arr)
            }
        }
        val setup = JSONObject().apply {
            put("model", "models/${ModelConfig.GEMINI_LIVE_TRANSCRIBE_MODEL}")
            put("generationConfig", JSONObject().apply {
                put("responseModalities", JSONArray().put("TEXT"))
            })
            put("inputAudioTranscription", transcriptionCfg)
        }
        return JSONObject().put("setup", setup).toString()
    }

    private fun handleServerFrame(raw: String) {
        if (raw.isBlank()) return
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return

        if (json.has("setupComplete")) {
            setupDone = true
            setupLatch.countDown()
            flushPendingAudio()
            return
        }

        if (json.has("error")) {
            val err = json.optJSONObject("error")
            failed = true
            errorCode = err?.optInt("code", 500) ?: 500
            errorMsg = err?.optString("message", "Live API error").orEmpty().take(100)
            Log.w(TAG, "Server error ($errorCode): $errorMsg")
            setupLatch.countDown()
            finalLatch.countDown()
            return
        }

        val sc = json.optJSONObject("serverContent") ?: return
        val interim = sc.optJSONObject("interimInputTranscription")?.optString("text")
        if (!interim.isNullOrBlank()) {
            interimText = interim.trim()
        }

        val finObj = sc.optJSONObject("inputTranscription")
        if (finObj != null) {
            val txt = finObj.optString("text", "").trim()
            if (smartMode) {
                // SMART mode returns the cumulative cleaned transcript for the entire session
                if (txt.isNotEmpty() || finalText.isNotEmpty()) {
                    finalText = txt
                }
            } else if (txt.isNotEmpty()) {
                finalText = if (finalText.isBlank()) txt else "$finalText $txt"
            }
            interimText = ""
            if (streamEndSent) {
                finalReceivedAfterEnd = true
                finalLatch.countDown()
            }
        }
    }

    fun pushPcm(pcm16Le: ByteArray) {
        if (closed.get() || failed || pcm16Le.isEmpty()) return
        synchronized(lock) {
            if (!setupDone) {
                if (pendingPcm.size >= MAX_BUFFERED_CHUNKS) pendingPcm.removeFirst()
                pendingPcm.addLast(pcm16Le)
                return
            }
        }
        sendPcmFrame(pcm16Le)
    }

    private fun flushPendingAudio() {
        val batch = ArrayList<ByteArray>()
        synchronized(lock) {
            while (pendingPcm.isNotEmpty()) batch.add(pendingPcm.removeFirst())
        }
        for (chunk in batch) {
            if (closed.get() || failed) break
            sendPcmFrame(chunk)
        }
    }

    private fun sendPcmFrame(pcm16Le: ByteArray) {
        val socket = ws ?: return
        val b64 = Base64.encodeToString(pcm16Le, Base64.NO_WRAP)
        val payload = JSONObject().put(
            "realtimeInput",
            JSONObject().put(
                "audio",
                JSONObject()
                    .put("mimeType", "audio/pcm;rate=16000")
                    .put("data", b64)
            )
        ).toString()
        socket.send(payload)
    }

    /**
     * Signals end-of-speech and awaits the finalized transcript up to [deadlineMs].
     * If finalization arrives in ~150-350ms, returns immediately.
     * If deadline expires, falls back to any received final + interim text so pasting never stalls.
     */
    fun finishAndAwait(
        deadlineMs: Long = ModelConfig.LIVE_FINAL_DEADLINE_MS,
        shortUtterance: Boolean = false
    ): LiveResult {
        val t0 = SystemClock.elapsedRealtime()
        if (closed.get()) return LiveResult("", false, true, 0, "cancelled", 0L)

        // If user stopped very quickly before setupComplete arrived, wait briefly for handshake
        var setupWaitMs = 0L
        if (!setupDone && !failed) {
            runCatching { setupLatch.await(ModelConfig.LIVE_SETUP_WAIT_MS, TimeUnit.MILLISECONDS) }
            setupWaitMs = SystemClock.elapsedRealtime() - t0
        }
        var tailWaitMs = 0L
        if (setupDone && !failed) {
            flushPendingAudio()
            streamEndSent = true
            val endPayload = JSONObject().put(
                "realtimeInput",
                JSONObject().put("audioStreamEnd", true)
            ).toString()
            ws?.send(endPayload)

            val effectiveDeadline = when {
                shortUtterance && buildBestTranscript().isNotBlank() ->
                    minOf(deadlineMs, ModelConfig.LIVE_SHORT_FINAL_DEADLINE_MS)
                shortUtterance ->
                    minOf(deadlineMs, ModelConfig.LIVE_SHORT_FINAL_DEADLINE_MS + 350L)
                else -> deadlineMs
            }
            val tTail = SystemClock.elapsedRealtime()
            val remaining = (effectiveDeadline - (tTail - t0)).coerceAtLeast(250L)
            if (!finalReceivedAfterEnd && !failed) {
                runCatching { finalLatch.await(remaining, TimeUnit.MILLISECONDS) }
            }
            tailWaitMs = SystemClock.elapsedRealtime() - tTail
        }

        val waitMs = SystemClock.elapsedRealtime() - t0
        closeInternal("done")

        val bestText = buildBestTranscript()
        return LiveResult(
            text = bestText,
            isFinal = finalReceivedAfterEnd || (finalText.isNotBlank() && interimText.isBlank()),
            failed = failed && bestText.isBlank(),
            errorCode = errorCode,
            errorMsg = errorMsg,
            waitMs = waitMs,
            setupWaitMs = setupWaitMs,
            tailWaitMs = tailWaitMs
        )
    }

    private fun buildBestTranscript(): String {
        val f = finalText.trim()
        val i = interimText.trim()
        return when {
            f.isNotEmpty() && i.isEmpty() -> f
            f.isEmpty() && i.isNotEmpty() -> i
            f.isNotEmpty() && i.isNotEmpty() -> {
                if (i.startsWith(f, ignoreCase = true)) i
                else "$f $i"
            }
            else -> ""
        }.replace(Regex("""\s{2,}"""), " ").trim()
    }

    fun cancel() {
        closeInternal("cancel")
    }

    private fun closeInternal(reason: String) {
        if (!closed.compareAndSet(false, true)) return
        synchronized(lock) { pendingPcm.clear() }
        runCatching { ws?.close(1000, reason) }
        ws = null
        setupLatch.countDown()
        finalLatch.countDown()
    }
}

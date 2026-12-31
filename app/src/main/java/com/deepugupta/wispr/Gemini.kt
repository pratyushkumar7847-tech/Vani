/*
 * Gemini Native Audio bridge added for ALWAYSWISPR (Groq + Gemini Plus Mode)
 * SPDX-License-Identifier: Apache-2.0
 */
package com.deepugupta.wispr

import android.util.Base64
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

object Gemini {
    const val TRANSCRIBE_MODEL = ModelConfig.GEMINI_TRANSCRIBE_MODEL
    const val DEFAULT_MODEL = ModelConfig.GEMINI_TEXT_DEFAULT
    const val FALLBACK_MODEL = ModelConfig.GEMINI_TEXT_FALLBACK
    const val LITE_FALLBACK_MODEL = ModelConfig.GEMINI_TEXT_LITE
    private const val BASE = ModelConfig.GEMINI_BASE_URL
    private val JSON_TYPE = "application/json".toMediaType()

    internal val sharedDns: Dns = Dns.SYSTEM

    private val http: OkHttpClient = OkHttpClient.Builder()
        .dns(sharedDns)
        .connectionPool(
            ConnectionPool(
                ModelConfig.HTTP_MAX_IDLE_CONNECTIONS,
                ModelConfig.HTTP_KEEP_ALIVE_MINUTES,
                TimeUnit.MINUTES
            )
        )
        .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
        .connectTimeout(ModelConfig.CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
        .writeTimeout(ModelConfig.WRITE_TIMEOUT_SEC, TimeUnit.SECONDS)
        .readTimeout(ModelConfig.READ_TIMEOUT_SEC, TimeUnit.SECONDS)
        .callTimeout(ModelConfig.CALL_TIMEOUT_SEC, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val warmHttp: OkHttpClient by lazy {
        http.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .writeTimeout(4, TimeUnit.SECONDS)
            .callTimeout(4, TimeUnit.SECONDS)
            .build()
    }
    private val warmInFlight = AtomicBoolean(false)

    /** Fire-and-forget TLS socket warm-up sharing main pool (4s cap + in-flight dedup). */
    fun prewarm() {
        if (!warmInFlight.compareAndSet(false, true)) return
        try {
            runCatching {
                val req = Request.Builder().url("https://generativelanguage.googleapis.com/").head().build()
                warmHttp.newCall(req).execute().close()
            }
        } finally {
            warmInFlight.set(false)
        }
    }

    private fun postFast(apiKey: String, model: String, payload: JSONObject, disableThinking: Boolean): String {
        if (disableThinking) {
            val cfg = payload.optJSONObject("generationConfig")
            if (cfg != null) cfg.put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
            try {
                return postGenerate(apiKey, model, payload)
            } catch (e: GroqError) {
                // Gracefully fall back if a specific model rejects thinkingConfig
                if (e.code == 400 && (e.message ?: "").contains("thinking", ignoreCase = true)) {
                    cfg?.remove("thinkingConfig")
                    return postGenerate(apiKey, model, payload)
                }
                throw e
            }
        }
        return postGenerate(apiKey, model, payload)
    }

    fun cleanKey(input: String): String =
        input.replace(Regex("[\\s\\u200B-\\u200F\\u2060\\uFEFF\\u00A0\"'`\\u201C\\u201D\\u2018\\u2019<>]"), "")
            .filter { it.code in 33..126 }

    fun modelsToTry(preferred: String): List<String> =
        listOf(preferred.trim().ifEmpty { DEFAULT_MODEL }, DEFAULT_MODEL, FALLBACK_MODEL, LITE_FALLBACK_MODEL).distinct()

    fun audioModelsToTry(preferred: String): List<String> =
        listOf(TRANSCRIBE_MODEL, preferred.trim().ifEmpty { DEFAULT_MODEL }, DEFAULT_MODEL, FALLBACK_MODEL, LITE_FALLBACK_MODEL).distinct()

    /** Turbo single-pass order: native multimodal cleanup/translate model first (1 round-trip total!). */
    fun audioTurboModelsToTry(preferred: String): List<String> =
        listOf(preferred.trim().ifEmpty { DEFAULT_MODEL }, DEFAULT_MODEL, TRANSCRIBE_MODEL, FALLBACK_MODEL, LITE_FALLBACK_MODEL).distinct()

    private fun extractText(body: String): String {
        val json = JSONObject(body)
        val cands = json.optJSONArray("candidates") ?: return ""
        if (cands.length() == 0) return ""
        val parts = cands.getJSONObject(0).optJSONObject("content")?.optJSONArray("parts") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val p = parts.getJSONObject(i)
            if (!p.optBoolean("thought", false) && p.has("text")) {
                sb.append(p.getString("text"))
            }
        }
        return sb.toString().trim()
    }

    private fun postGenerate(apiKey: String, model: String, payload: JSONObject): String {
        val url = "$BASE$model:generateContent?key=$apiKey"
        val req = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(JSON_TYPE))
            .build()
        val (code, body) = try {
            http.newCall(req).execute().use { r -> r.code to r.body.string() }
        } catch (e: IOException) {
            throw GroqError("Couldn't reach Gemini. Check your internet.", true)
        }
        if (code in 200..299) return extractText(body)
        val apiMsg = runCatching {
            JSONObject(body).optJSONObject("error")?.optString("message")
        }.getOrNull().orEmpty().take(110)
        val low = apiMsg.lowercase()
        throw when {
            code == 401 || (code == 400 && low.contains("api key")) ->
                GroqError("Gemini didn't accept this key ($code). ${apiMsg.ifBlank { "Check your key in Google AI Studio." }}", false, auth = true, code = code)
            code == 403 ->
                GroqError("Gemini blocked the request (403). ${apiMsg.ifBlank { "Check key permissions." }}", false, auth = true, code = code)
            code == 429 ->
                GroqError("Gemini rate limit hit, falling back…", true, code = code)
            code == 404 || low.contains("not found") || low.contains("deprecated") ->
                GroqError(apiMsg.ifBlank { "Gemini model unavailable: $model" }, false, modelGone = true, code = code)
            code == 408 || code in 500..599 ->
                GroqError("Gemini is busy right now.", true, code = code)
            else ->
                GroqError(apiMsg.ifBlank { "Gemini error $code" }, false, code = code)
        }
    }

    /** Lightweight key check (sends a tiny text ping, no audio upload needed). */
    fun verify(apiKey: String, preferredModel: String = DEFAULT_MODEL) {
        val payload = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().apply {
                put("parts", JSONArray().put(JSONObject().put("text", "Reply with OK")))
            }))
            put("generationConfig", JSONObject().apply {
                put("maxOutputTokens", 4)
                put("temperature", 0.0)
            })
        }
        var last: GroqError? = null
        for (m in modelsToTry(preferredModel)) {
            try {
                postGenerate(apiKey, m, payload)
                return
            } catch (e: GroqError) {
                if (e.auth) throw e
                last = e
                if (e.modelGone || e.code == 429) continue
                throw e
            }
        }
        throw last ?: GroqError("Couldn't verify Gemini key.", false)
    }

    private fun isWav(audio: ByteArray): Boolean =
        audio.size >= 4 && audio[0] == 'R'.code.toByte() && audio[1] == 'I'.code.toByte() &&
            audio[2] == 'F'.code.toByte() && audio[3] == 'F'.code.toByte()

    /** Direct native audio transcription + cleanup in one pass (gives Gemini-app accuracy). */
    data class AudioResult(val text: String, val singlePassComplete: Boolean)

    fun transcribeAudio(
        apiKey: String,
        audio: ByteArray,
        preferredModel: String,
        deva: Boolean,
        mode: String,
        target: String,
        vocab: List<String>,
        typed: String,
        appName: String = "",
        aggressive: Boolean = false,
        lang: String = "auto"
    ): String = transcribeAudioTurbo(apiKey, audio, preferredModel, deva, mode, target, vocab, typed, appName, aggressive, lang, preferSinglePass = false).text

    /**
     * Turbo single-pass native audio transcription + cleanup + translation.
     * When [preferSinglePass] is true, tries the native multimodal model (gemini-4-hydrogen) first
     * with thinkingBudget=0 so audio -> clean/translated text finishes in ONE round-trip.
     * Falls back seamlessly to gemini-transcribe-1 (which sets singlePassComplete=false so Stage 2 runs).
     */
    fun transcribeAudioTurbo(
        apiKey: String,
        audio: ByteArray,
        preferredModel: String,
        deva: Boolean,
        mode: String,
        target: String,
        vocab: List<String>,
        typed: String,
        appName: String = "",
        aggressive: Boolean = false,
        lang: String = "auto",
        preferSinglePass: Boolean = true
    ): AudioResult {
        val mime = if (isWav(audio)) "audio/wav" else "audio/mp4"
        val b64 = Base64.encodeToString(audio, Base64.NO_WRAP)

        val prompt = Prompts.geminiAudioPrompt(deva, mode, target, vocab, typed, appName, aggressive, lang)

        val payload = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().apply {
                put("parts", JSONArray().apply {
                    put(JSONObject().put("text", prompt))
                    put(JSONObject().put("inline_data", JSONObject().apply {
                        put("mime_type", mime)
                        put("data", b64)
                    }))
                })
            }))
            put("generationConfig", JSONObject().apply {
                put("temperature", 0.0)
                put("maxOutputTokens", 2048)
            })
        }

        val chain = if (preferSinglePass) audioTurboModelsToTry(preferredModel) else audioModelsToTry(preferredModel)
        var last: GroqError? = null
        for (m in chain) {
            try {
                val out = postFast(apiKey, m, payload, disableThinking = true)
                if (out.isNotBlank()) return AudioResult(out, singlePassComplete = (m != TRANSCRIBE_MODEL))
            } catch (e: GroqError) {
                last = e
                if (e.auth) throw e
                if (e.modelGone || e.code == 429 || e.code == 400 || e.code in 500..599) continue
                throw e
            }
        }
        if (last != null) throw last
        return AudioResult("", false)
    }

    /** Dedicated Step-2 text generation for Prompt Builder, Direct AI Write, and Ultra Aggressive rewrite. */
    fun generateText(
        apiKey: String,
        preferredModel: String,
        systemInstruction: String,
        userText: String,
        temperature: Double = 0.25,
        disableThinking: Boolean = false
    ): String {
        val payload = JSONObject().apply {
            put("systemInstruction", JSONObject().apply {
                put("parts", JSONArray().put(JSONObject().put("text", systemInstruction)))
            })
            put("contents", JSONArray().put(JSONObject().apply {
                put("parts", JSONArray().put(JSONObject().put("text", userText)))
            }))
            put("generationConfig", JSONObject().apply {
                put("temperature", temperature)
                put("maxOutputTokens", 2048)
            })
        }
        var last: GroqError? = null
        for (m in modelsToTry(preferredModel)) {
            try {
                val out = postFast(apiKey, m, payload, disableThinking)
                if (out.isNotBlank()) return out
            } catch (e: GroqError) {
                last = e
                if (e.auth) throw e
                if (e.modelGone || e.code == 429) continue
                throw e
            }
        }
        if (last != null) throw last
        return ""
    }

    /** Voice Edit Mode via Gemini (used when Groq key is absent or busy). */
    fun editText(apiKey: String, preferredModel: String, selectedText: String, voiceCommand: String): String {
        val prompt = Prompts.COMMAND_MODE + "\n\nSELECTED_TEXT:\n$selectedText\n\nVOICE_COMMAND:\n$voiceCommand"
        val payload = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().apply {
                put("parts", JSONArray().put(JSONObject().put("text", prompt)))
            }))
            put("generationConfig", JSONObject().apply {
                put("temperature", 0.1)
                put("maxOutputTokens", 2048)
            })
        }
        var last: GroqError? = null
        for (m in modelsToTry(preferredModel)) {
            try {
                val out = postGenerate(apiKey, m, payload)
                if (out.isNotBlank()) return out
            } catch (e: GroqError) {
                last = e
                if (e.auth) throw e
                if (e.modelGone || e.code == 429) continue
                throw e
            }
        }
        if (last != null) throw last
        return selectedText
    }
}

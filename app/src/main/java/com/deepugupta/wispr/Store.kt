/*
 * Wispr by Deepu Gupta
 * Copyright 2026 Deepu Gupta
 * Licensed under the Apache License, Version 2.0 (see LICENSE).
 * SPDX-License-Identifier: Apache-2.0
 */
package com.deepugupta.wispr

import android.content.Context
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** Settings + history, always encrypted at rest. Shared by the app screen and the keyboard bubble. */
class Store private constructor(private val app: Context) {
    private val sp = app.getSharedPreferences("wispr_secure_v1", Context.MODE_PRIVATE)
    val audioDir: File = File(app.filesDir, "audio").apply { mkdirs() }
    private val lock = Any()
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val settings: JSONObject = readEnc("s")?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
    private var history: JSONArray = readEnc("h")?.let { runCatching { JSONArray(it) }.getOrNull() } ?: JSONArray()

    init { migrate() }

    /** One-time fixes for settings saved by older versions. */
    private fun migrate() {
        synchronized(lock) {
            var changed = false
            // Groq shut down Llama 3.x on 16 Aug 2026: every Polish/Hinglish call was failing silently.
            for (k in listOf("llm", "chatModel")) {
                if (settings.optString(k) in Models.DEAD) { settings.put(k, Models.DEFAULT_LLM); changed = true }
            }
            if (settings.optString("stt") in Models.DEAD) { settings.put("stt", Models.DEFAULT_STT); changed = true }
            if (settings.optInt("schema", 0) < 3) {
                // v2 "Hindi + roman" meant Hinglish; v2 "Hindi + as spoken" meant Devanagari.
                if (settings.optString("lang") == "hi") {
                    if (settings.optString("script", "roman") == "native") settings.put("deva", true)
                    else settings.put("lang", "hinglish")
                }
                settings.remove("script")
                settings.put("schema", 3)
                changed = true
            }
            if (settings.optInt("schema", 0) < 4) {
                // v4: Whisper Large v3 by default (v3 used Turbo, which mishears fast speech more often).
                if (settings.optString("stt", Models.FAST_STT) == Models.FAST_STT) settings.put("stt", Models.DEFAULT_STT)
                settings.put("schema", 4)
                changed = true
            }
            if (settings.optInt("schema", 0) < 5) {
                // v5.7: new default text model; older versions also saved rate-limit fallbacks as the pick.
                for (k in listOf("llm", "chatModel")) if (settings.optString(k).startsWith("openai/gpt-oss")) settings.put(k, Models.DEFAULT_LLM)
                settings.put("schema", 5)
                changed = true
            }
            // v5.2.7: always Auto detect; the Hindi switch alone picks Devanagari or Hinglish.
            val old = settings.optString("lang")
            if (old == "hi" || old == "hinglish") {
                settings.put("deva", old == "hi").put("lang", "auto")
                changed = true
            }
            // The "Custom API URL" box is gone: a stray keystroke in it broke every dictation.
            if (settings.has("baseUrl")) { settings.remove("baseUrl"); changed = true }
            if (changed) writeEnc("s", settings.toString())
        }
    }

    private fun readEnc(k: String): String? = sp.getString(k, null)?.let { runCatching { Crypto.decStr(it) }.getOrNull() }
    private fun writeEnc(k: String, v: String) { sp.edit().putString(k, Crypto.encStr(v)).apply() }

    fun str(k: String): String = synchronized(lock) {
        if (settings.has(k)) settings.optString(k) else (DEF[k] as? String ?: "")
    }

    fun bool(k: String): Boolean = synchronized(lock) {
        if (settings.has(k)) settings.optBoolean(k) else (DEF[k] as? Boolean ?: false)
    }

    fun put(k: String, v: Any) {
        synchronized(lock) {
            settings.put(k, v)
            writeEnc("s", settings.toString())
        }
        fire()
    }

    var apiKey: String
        get() = str("key")
        set(v) = put("key", v)

    var geminiKey: String
        get() = str("geminiKey")
        set(v) = put("geminiKey", v)

    var geminiKey2: String
        get() = str("geminiKey2")
        set(v) = put("geminiKey2", v)

    var geminiKey3: String
        get() = str("geminiKey3")
        set(v) = put("geminiKey3", v)

    var geminiModel: String
        get() {
            val saved = str("geminiModel").trim()
            return if (saved.isEmpty() || saved == "gemini-3.5-flash-lite") Gemini.DEFAULT_MODEL else saved
        }
        set(v) = put("geminiModel", v.trim().ifEmpty { Gemini.DEFAULT_MODEL })

    fun isDark(): Boolean = synchronized(lock) {
        if (settings.has("dark")) settings.optBoolean("dark")
        else (app.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }

    /** What the app screen may see. The API key itself is never included. */
    fun publicJson(): String {
        val o = JSONObject()
        synchronized(lock) {
            for ((k, v) in DEF) if (k != "key" && k != "geminiKey" && k != "geminiKey2" && k != "geminiKey3") o.put(k, if (settings.has(k)) settings.get(k) else v)
        }
        o.put("dark", isDark())
        val key = apiKey
        val gKey = geminiKey
        val gKey2 = geminiKey2
        val gKey3 = geminiKey3
        o.put("hasGroqKey", key.isNotBlank())
        o.put("hasGeminiKey", gKey.isNotBlank())
        o.put("hasGeminiKey2", gKey2.isNotBlank())
        o.put("hasGeminiKey3", gKey3.isNotBlank())
        o.put("hasKey", key.isNotBlank() || gKey.isNotBlank() || gKey2.isNotBlank())
        o.put("keyHint", if (key.length > 8) "gsk_…" + key.takeLast(4) else "")
        o.put("geminiKeyHint", if (gKey.length > 8) "AIza…" + gKey.takeLast(4) else "")
        o.put("geminiKey2Hint", if (gKey2.length > 8) "AIza…" + gKey2.takeLast(4) else "")
        o.put("geminiKey3Hint", if (gKey3.length > 8) "AIza…" + gKey3.takeLast(4) else "")
        o.put("version", BuildConfig.VERSION_NAME)
        o.put("owner", Owner.NAME)
        return o.toString()
    }

    /** Whitelisted and type-checked. The UI can never write the key through this. */
    fun putFromUi(k: String, v: Any?): Boolean {
        if (k == "key" || k == "geminiKey" || k == "geminiKey2" || k == "geminiKey3") return false
        val def = DEF[k] ?: return false
        return when {
            def is Boolean && v is Boolean -> { put(k, v); true }
            def is String && v is String && v.length <= 20000 -> { put(k, v); true }
            else -> false
        }
    }

    /**
     * Parses custom dictionary entries supporting BOTH formats:
     *  - "canonical | alias1, alias2" (OpenWhispr pronunciation hints, e.g. "skydiving | sky drive, sky diving")
     *  - "heard = correct" (legacy replacement)
     *  - plain "canonical" word
     */
    fun vocabularyEntries(): List<Pair<String, List<String>>> {
        val out = linkedMapOf<String, Pair<String, MutableList<String>>>()
        for (rawLine in str("spell").split("\n")) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val canonical: String
            val aliases: List<String>
            val pipeIdx = line.indexOf('|')
            val eqIdx = line.indexOf('=')
            when {
                pipeIdx > 0 -> {
                    canonical = line.substring(0, pipeIdx).trim()
                    aliases = line.substring(pipeIdx + 1).split(',')
                        .map { it.trim() }
                        .filter { it.isNotEmpty() && !it.equals(canonical, ignoreCase = true) }
                }
                eqIdx > 0 -> {
                    val heard = line.substring(0, eqIdx).trim()
                    canonical = line.substring(eqIdx + 1).trim()
                    aliases = if (heard.isNotEmpty() && !heard.equals(canonical, ignoreCase = true)) listOf(heard) else emptyList()
                }
                else -> {
                    canonical = line
                    aliases = emptyList()
                }
            }
            if (canonical.isEmpty() || canonical.length > 60) continue
            val k = canonical.lowercase()
            val prev = out[k]
            if (prev == null) {
                out[k] = canonical to aliases.distinctBy { it.lowercase() }.toMutableList()
            } else {
                for (a in aliases) {
                    if (prev.second.none { it.equals(a, ignoreCase = true) }) prev.second.add(a)
                }
            }
        }
        return out.values.map { it.first to it.second.toList() }
    }

    /** Correct spellings from the Spellings list, used as Whisper/Gemini vocabulary. */
    fun vocabulary(): List<String> = vocabularyEntries().map { it.first }

    /** Rich pronunciation hint list for Stage 1 STT and Stage 2 LLM cleanup. */
    fun vocabularyHints(limit: Int = 50): List<String> = vocabularyEntries().take(limit).map { (canonical, aliases) ->
        if (aliases.isEmpty()) canonical else "$canonical (pronounced as: ${aliases.joinToString(", ")})"
    }

    /**
     * Hard replacement ONLY for explicit "heard = correct" lines.
     * Pipe lines ("canonical | alias1, alias2") are context-aware pronunciation HINTS for Stage 1 STT
     * and Stage 2 LLM — NEVER blind global replace (so "Microsoft SkyDrive" or "drive" never gets
     * corrupted into "skydiving" or "dive").
     */
    fun applySpell(text: String): String {
        var t = text
        for (rawLine in str("spell").split("\n")) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.contains('|')) continue
            val i = line.indexOf('=')
            if (i <= 0) continue
            val a = line.substring(0, i).trim()
            val b = line.substring(i + 1).trim()
            if (a.isEmpty()) continue
            val pat = if (a.first().isLetterOrDigit() && a.last().isLetterOrDigit()) {
                "\\b" + Regex.escape(a) + "\\b"
            } else {
                Regex.escape(a)
            }
            t = t.replace(Regex(pat, RegexOption.IGNORE_CASE), Regex.escapeReplacement(b))
        }
        return t
    }

    // ---------- history ----------
    fun historyJson(): String = synchronized(lock) {
        val out = JSONArray()
        for (i in 0 until history.length()) {
            val o = history.getJSONObject(i)
            out.put(
                JSONObject().put("id", o.optString("id")).put("t", o.optLong("t"))
                    .put("text", o.optString("text")).put("status", o.optString("status"))
                    .put("err", o.optString("err")).put("mode", o.optString("mode"))
            )
        }
        out.toString()
    }

    private fun find(id: String): JSONObject? {
        for (i in 0 until history.length()) {
            val o = history.getJSONObject(i)
            if (o.optString("id") == id) return o
        }
        return null
    }

    fun item(id: String): JSONObject? = synchronized(lock) { find(id)?.let { JSONObject(it.toString()) } }

    fun addItem(o: JSONObject) {
        synchronized(lock) {
            val a = JSONArray().put(o)
            for (i in 0 until history.length()) a.put(history.get(i))
            while (a.length() > MAX) {
                val last = a.getJSONObject(a.length() - 1)
                File(audioDir, last.optString("id") + ".enc").delete()
                a.remove(a.length() - 1)
            }
            history = a
            writeEnc("h", history.toString())
        }
        fire()
    }

    fun patchItem(id: String, fn: (JSONObject) -> Unit) {
        synchronized(lock) {
            val o = find(id) ?: return
            fn(o)
            writeEnc("h", history.toString())
        }
        fire()
    }

    fun removeItem(id: String) {
        synchronized(lock) {
            val a = JSONArray()
            for (i in 0 until history.length()) {
                val o = history.getJSONObject(i)
                if (o.optString("id") != id) a.put(o)
            }
            history = a
            writeEnc("h", history.toString())
        }
        File(audioDir, "$id.enc").delete()
        fire()
    }

    fun clearHistory() {
        synchronized(lock) {
            history = JSONArray()
            writeEnc("h", "[]")
        }
        audioDir.listFiles()?.forEach { it.delete() }
        fire()
    }

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    private fun fire() { main.post { for (l in listeners) l() } }

    companion object {
        const val MAX = 40
        val DEF: Map<String, Any> = linkedMapOf<String, Any>(
            "key" to "", "geminiKey" to "", "geminiKey2" to "", "geminiKey3" to "", "geminiModel" to Gemini.DEFAULT_MODEL, "kbDark" to true, "mode" to "polish", "lang" to "auto", "deva" to false, "target" to "en",
            "stt" to Models.DEFAULT_STT, "llm" to Models.DEFAULT_LLM,
            "chatModel" to Models.DEFAULT_LLM, 
            "hold" to "panel", "explainIn" to "hinglish", "fixWrite" to true,
            "autoCopy" to true, "keepHist" to true, "sounds" to false, "spell" to "",
            "dark" to false, "bubble" to true, "camPill" to false, "camPillLang" to "hi", "payPause" to true,
            "updates" to "auto"
        )

        @Volatile private var inst: Store? = null
        fun get(ctx: Context): Store = inst ?: synchronized(this) {
            inst ?: Store(ctx.applicationContext).also { inst = it }
        }
    }
}

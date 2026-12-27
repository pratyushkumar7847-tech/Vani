/*
 * Wispr by Deepu Gupta
 * Copyright 2026 Deepu Gupta
 * Licensed under the Apache License, Version 2.0 (see LICENSE).
 * SPDX-License-Identifier: Apache-2.0
 */
package com.deepugupta.wispr

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/**
 * Types text into another app's text box (Wispr Flow style) and NEVER deletes what is already there.
 *
 * The v3 bug ("Notes / Docs / Word lose old text after save"): when a paste could not be verified, v3 fell back
 * to ACTION_SET_TEXT, which REPLACES the whole field. Rich editors (Google Docs, Word, Samsung Notes, Keep after
 * saving) report only part of their text, or their placeholder, or a select-all selection, so "old + new" became "new".
 *
 * v4 rules:
 *  1. Insert with ACTION_PASTE at the cursor. An insert cannot remove anything.
 *  2. A selection is collapsed to its end first, so a paste never replaces selected text.
 *  3. If the box was not focused (e.g. after Save), it is focused and the cursor goes to the END.
 *  4. SET_TEXT is used only for plain Android EditText fields outside notes/docs apps, whose full text was read
 *     twice identically; the new value always contains every old character.
 *  5. If a plain field ever ends up shorter than before, the old text is put back.
 *  6. Anything else -> text stays on the clipboard and the bubble shows a Paste badge.
 */
class Inserter(private val svc: AccessibilityService) {
    private val h = Handler(Looper.getMainLooper())
    private var target: AccessibilityNodeInfo? = null
    private var targetPkg: String? = null

    /** Remember the box the user is in (call when recording starts or the panel opens). */
    fun remember() {
        val n = focusedEditable()
        if (n != null && n.packageName?.toString() != svc.packageName) {
            target = n
            targetPkg = n.packageName?.toString()
        }
    }

    fun forget() { target = null; targetPkg = null }

    /** True if there is a box we can type into right now. */
    fun hasTarget(): Boolean = findTarget() != null

    /** @param done true = typed into the box; false = couldn't, the text is on the clipboard. */
    fun insert(text: String, done: (Boolean) -> Unit) = attempt(text, 0, done)

    private fun attempt(text: String, n: Int, done: (Boolean) -> Unit) {
        val node = findTarget()
        if (node == null) { retryLater(text, n, done); return }
        val wasFocused = node.isFocused
        if (!wasFocused) node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        h.postDelayed({ pasteInto(node, text, n, !wasFocused, done) }, if (wasFocused) 0L else 200L)
    }

    private fun retryLater(text: String, n: Int, done: (Boolean) -> Unit) {
        if (n < 3) h.postDelayed({ attempt(text, n + 1, done) }, 250L * (n + 1)) else done(false)
    }

    private fun pasteInto(node: AccessibilityNodeInfo, text: String, n: Int, toEnd: Boolean, done: (Boolean) -> Unit) {
        runCatching { node.refresh() }
        if (isTermuxTerminal(node)) {
            pasteIntoTermux(node, text, done)
            return
        }
        val before = readText(node)
        val sel = selection(node, before)
        var s = sel.first
        val e = sel.second
        if (before != null && (toEnd || s != e)) {
            s = if (toEnd) before.length else e
            setCursor(node, s)
        }
        val formatted = formatForInsertion(before, s, text, Store.get(svc).vocabulary())
        val pad = needsLeadingSpace(before, s, formatted)
        val piece = pad + formatted
        Clip.copy(svc, piece)
        val pasted = node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        verify(node, before, s, piece, text, pasted, n, 0, done)
    }

    private fun verify(
        node: AccessibilityNodeInfo, before: String?, s: Int, piece: String, text: String,
        pasted: Boolean, n: Int, check: Int, done: (Boolean) -> Unit
    ) {
        h.postDelayed({
            runCatching { node.refresh() }
            val after = readText(node)
            val probe = text.trim().take(24)
            val landed = after != null && after.contains(probe) &&
                (before == null || !before.contains(probe) || after.length > before.length)
            val shrank = before != null && after != null && after.length < before.length
            when {
                landed -> done(true)
                shrank -> { restore(node, before!!); done(false) }
                pasted && check < CHECKS.size - 1 -> verify(node, before, s, piece, text, pasted, n, check + 1, done)
                // App hides its text (Docs, Word, many WebViews): trust the paste. Never paste twice (no duplicates).
                pasted && (after == null || before == null) -> done(true)
                safeSetText(node, before, s, piece) -> done(true)
                !pasted && n < 3 -> retryLater(text, n, done)
                else -> done(false)
            }
        }, CHECKS[check])
    }

    /** Last resort for plain fields only. The result always keeps every old character. */
    private fun safeSetText(node: AccessibilityNodeInfo, before: String?, s: Int, piece: String): Boolean {
        if (before == null || !isPlainField(node)) return false
        runCatching { node.refresh() }
        if (readText(node) != before) return false // text moving under us: don't touch it
        val cut = s.coerceIn(0, before.length)
        val nt = before.substring(0, cut) + piece + before.substring(cut)
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, nt) }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return false
        setCursor(node, cut + piece.length)
        runCatching { node.refresh() }
        val after = readText(node)
        if (after != null && after.length < before.length) { restore(node, before); return false }
        return true
    }

    private fun restore(node: AccessibilityNodeInfo, old: String) {
        if (!isPlainField(node) || old.isEmpty()) return
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, old) }
        node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun setCursor(node: AccessibilityNodeInfo, p: Int) {
        node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, p)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, p)
        })
    }

    /** A classic single Android text field whose text we can trust. Notes/docs/office editors never qualify. */
    private fun isPlainField(n: AccessibilityNodeInfo): Boolean {
        val cls = n.className?.toString() ?: return false
        val pkg = n.packageName?.toString() ?: return false
        return cls in PLAIN_CLASSES && n.childCount == 0 && !RICH_APPS.containsMatchIn(pkg)
    }

    /** Text in the box; "" if it only shows its placeholder; null if the app hides it. */
    private fun readText(n: AccessibilityNodeInfo): String? {
        if (Build.VERSION.SDK_INT >= 26 && n.isShowingHintText) return ""
        val t = n.text?.toString() ?: return null
        val hint = if (Build.VERSION.SDK_INT >= 26) n.hintText?.toString() else null
        return if (hint != null && t == hint) "" else t
    }

    private fun selection(n: AccessibilityNodeInfo, cur: String?): Pair<Int, Int> {
        val len = cur?.length ?: 0
        var s = n.textSelectionStart
        if (s < 0 || s > len) s = len
        var e = n.textSelectionEnd
        if (e < s || e > len) e = s
        return s to e
    }


    /**
     * Termux TerminalView is a custom View (not EditText):
     *  1. Copy to clipboard + try ACTION_PASTE / visible Termux PASTE key.
     *  2. Try 1-tap Gboard/IME top-bar clipboard paste chip (zero popup, commits via IME InputConnection).
     *  3. Backup: real touch long-press on TerminalView -> tap Termux's floating "Paste" button.
     */
    private fun pasteIntoTermux(node: AccessibilityNodeInfo, text: String, done: (Boolean) -> Unit) {
        Clip.copy(svc, text)
        if (runCatching { node.performAction(AccessibilityNodeInfo.ACTION_PASTE) }.getOrDefault(false)) {
            done(true)
            return
        }
        if (clickVisiblePaste()) {
            done(true)
            return
        }
        val probe = text.trim().replace(WS_RE, " ").take(12)
        h.postDelayed({ tryGboardClipboardChip(node, probe, 0, done) }, 180L)
    }

    private fun tryGboardClipboardChip(node: AccessibilityNodeInfo, probe: String, attempt: Int, done: (Boolean) -> Unit) {
        if (probe.isNotEmpty() && clickImeClipboardChip(probe)) {
            done(true)
            return
        }
        if (attempt < 2) {
            h.postDelayed({ tryGboardClipboardChip(node, probe, attempt + 1, done) }, 200L)
        } else {
            longPressTermuxAndPaste(node, done)
        }
    }

    /** Looks strictly in the top suggestion/toolbar strip of the active IME (e.g. Gboard) for the 1-tap clipboard chip. */
    private fun clickImeClipboardChip(probe: String): Boolean {
        val ws = runCatching { svc.windows }.getOrNull() ?: return false
        for (w in ws) {
            if (w.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue
            val root = runCatching { w.root }.getOrNull() ?: continue
            val imeRect = Rect()
            runCatching { w.getBoundsInScreen(imeRect) }
            val maxStripBottom = if (imeRect.height() > 100) imeRect.top + (imeRect.height() * 0.30f).toInt() else Int.MAX_VALUE
            val hit = findImeChip(root, probe, maxStripBottom, 0)
            if (hit != null) {
                if (clickNodeOrParent(hit)) return true
                val hr = Rect()
                runCatching { hit.getBoundsInScreen(hr) }
                if (hr.width() > 10 && hr.height() > 10) {
                    val p = Path().apply { moveTo(hr.centerX().toFloat(), hr.centerY().toFloat()) }
                    val g = GestureDescription.Builder()
                        .addStroke(GestureDescription.StrokeDescription(p, 0L, 50L))
                        .build()
                    if (runCatching { svc.dispatchGesture(g, null, h) }.getOrDefault(false)) return true
                }
            }
        }
        return false
    }

    private fun findImeChip(n: AccessibilityNodeInfo?, probe: String, maxStripBottom: Int, depth: Int): AccessibilityNodeInfo? {
        if (n == null || depth > 12) return null
        val r = Rect()
        runCatching { n.getBoundsInScreen(r) }
        val inTopStrip = r.height() > 0 && r.top <= maxStripBottom
        if (inTopStrip) {
            val normTxt = n.text?.toString()?.trim()?.replace(WS_RE, " ").orEmpty()
            val normDesc = n.contentDescription?.toString()?.trim()?.replace(WS_RE, " ").orEmpty()
            val resId = n.viewIdResourceName.orEmpty()
            val hasProbe = (normTxt.isNotEmpty() && normTxt.contains(probe, ignoreCase = true)) ||
                (normDesc.isNotEmpty() && normDesc.contains(probe, ignoreCase = true))
            val isClipHint = normDesc.contains("paste", ignoreCase = true) ||
                normDesc.contains("clipboard", ignoreCase = true) ||
                resId.contains("clipboard", ignoreCase = true) ||
                resId.contains("paste", ignoreCase = true)
            if (hasProbe && (probe.length >= 4 || isClipHint)) {
                return n
            }
        }
        val count = n.childCount
        for (i in 0 until count) {
            val child = runCatching { n.getChild(i) }.getOrNull() ?: continue
            findImeChip(child, probe, maxStripBottom, depth + 1)?.let { return it }
        }
        return null
    }

    private fun longPressTermuxAndPaste(node: AccessibilityNodeInfo, done: (Boolean) -> Unit) {
        // Real touch long-press gesture on TerminalView opens Termux's floating "Copy | Paste | More..." bar.
        val r = Rect()
        runCatching { node.getBoundsInScreen(r) }
        if (r.width() < 20 || r.height() < 20) {
            done(false)
            return
        }
        val cx = r.centerX().toFloat()
        val cy = (r.top + (r.height() * 0.35f)).coerceIn(r.top + 40f, r.bottom - 40f)
        val path = Path().apply { moveTo(cx, cy) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 650L))
            .build()
        val dispatched = runCatching {
            svc.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    h.postDelayed({ waitAndClickPaste(0, done) }, 300L)
                }
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    h.post { done(false) }
                }
            }, h)
        }.getOrDefault(false)
        if (!dispatched) done(false)
    }

    private fun waitAndClickPaste(attempt: Int, done: (Boolean) -> Unit) {
        if (clickVisiblePaste()) {
            done(true)
            return
        }
        if (attempt < 5) {
            h.postDelayed({ waitAndClickPaste(attempt + 1, done) }, 180L)
        } else {
            done(false)
        }
    }

    private fun clickVisiblePaste(): Boolean {
        val roots = ArrayList<AccessibilityNodeInfo>()
        runCatching { svc.windows }.getOrNull()?.forEach { w ->
            if (w.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD || w.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) return@forEach
            runCatching { w.root }.getOrNull()?.let { roots.add(it) }
        }
        runCatching { svc.rootInActiveWindow }.getOrNull()?.let { roots.add(it) }
        for (root in roots) {
            val hit = findPasteNode(root, 0)
            if (hit != null && clickNodeOrParent(hit)) return true
        }
        return false
    }

    private fun findPasteNode(n: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
        if (n == null || depth > 14) return null
        val cls = n.className?.toString().orEmpty()
        if (!cls.contains("TerminalView", ignoreCase = true)) {
            val txt = n.text?.toString()?.trim()
            val desc = n.contentDescription?.toString()?.trim()
            if ((txt != null && txt.equals("Paste", ignoreCase = true)) ||
                (desc != null && desc.equals("Paste", ignoreCase = true))) {
                return n
            }
        }
        val count = n.childCount
        for (i in 0 until count) {
            val child = runCatching { n.getChild(i) }.getOrNull() ?: continue
            findPasteNode(child, depth + 1)?.let { return it }
        }
        return null
    }

    private fun clickNodeOrParent(n: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = n
        var hops = 0
        while (cur != null && hops < 4) {
            if (cur.isClickable && runCatching { cur.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)) {
                return true
            }
            cur = runCatching { cur.parent }.getOrNull()
            hops++
        }
        return runCatching { n.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
    }

    private fun isTermuxTerminal(n: AccessibilityNodeInfo?): Boolean {
        if (n == null || !n.isEnabled || n.isPassword) return false
        val pkg = n.packageName?.toString() ?: return false
        if (pkg != TERMUX_PKG) return false
        val cls = n.className?.toString().orEmpty()
        return cls.contains("TerminalView", ignoreCase = true) || n.isFocusable
    }

    private fun findTermuxNode(root: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
        if (root == null || depth > 12) return null
        val cls = root.className?.toString().orEmpty()
        if (cls.contains("TerminalView", ignoreCase = true) && root.isEnabled) return root
        val count = root.childCount
        for (i in 0 until count) {
            val child = runCatching { root.getChild(i) }.getOrNull() ?: continue
            findTermuxNode(child, depth + 1)?.let { return it }
        }
        return null
    }

    private fun editable(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? =
        n?.takeIf { (it.isEditable || isTermuxTerminal(it)) && it.isEnabled && !it.isPassword }

    /** Focused text box, searched across every window (keyboard overlays can hide it from rootInActiveWindow). */
    fun focusedEditable(): AccessibilityNodeInfo? {
        editable(runCatching { svc.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull())?.let { return it }
        val ws = runCatching { svc.windows }.getOrNull() ?: return null
        var termuxRoot: AccessibilityNodeInfo? = null
        for (w in ws) {
            if (w.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD || w.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue
            val root = runCatching { w.root }.getOrNull() ?: continue
            editable(runCatching { root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull())?.let { return it }
            if (termuxRoot == null && root.packageName?.toString() == TERMUX_PKG) termuxRoot = root
        }
        if (termuxRoot != null) {
            findTermuxNode(termuxRoot, 0)?.let { return it }
        }
        val activeRoot = runCatching { svc.rootInActiveWindow }.getOrNull()
        if (activeRoot != null && activeRoot.packageName?.toString() == TERMUX_PKG) {
            findTermuxNode(activeRoot, 0)?.let { return it }
        }
        return null
    }

    /** The box to type into now: the focused one (not ours), else the one remembered earlier, if it still exists. */
    private fun findTarget(): AccessibilityNodeInfo? {
        val f = focusedEditable()
        if (f != null && f.packageName?.toString() != svc.packageName) return f
        val t = target ?: return null
        val alive = runCatching { t.refresh() }.getOrDefault(false)
        return if (alive && editable(t) != null && t.packageName?.toString() == targetPkg) t else null
    }

    companion object {
        private val IGNORABLE_EDGE_RE = Regex("^[\\s\\u00A0\\u00AD\\u200B-\\u200F\\u2060-\\u206F\\uFEFF]+|[\\s\\u00A0\\u00AD\\u200B-\\u200F\\u2060-\\u206F\\uFEFF]+$")
        private val OPENING_PUNCT = setOf('(', '[', '{', '<', '"', '\'', '“', '‘', '`', '/', '\\')
        private val SENTENCE_END_CHARS = setOf('.', '!', '?', '।', '。', '！', '？', '\n', '\r', ':')
        private val KEEP_I = setOf("I", "I'm", "I'll", "I've", "I'd", "I’m", "I’ll", "I’ve", "I’d")

        private const val TERMUX_PKG = "com.termux"
        private val WS_RE = Regex("\\s+")
        private val CHECKS = longArrayOf(160, 320, 650)
        private val PLAIN_CLASSES = setOf(
            "android.widget.EditText", "android.widget.AutoCompleteTextView", "android.widget.MultiAutoCompleteTextView"
        )
        /** Notes, docs and office apps: paste only, never SET_TEXT. */
        private val RICH_APPS = Regex("note|docs|office|word|keep|evernote|notion|onenote|writer|editor|memo|journal", RegexOption.IGNORE_CASE)
    }
    /** Amical-style boundary spacing: avoid adding a space after whitespace or opening brackets/quotes. */
    private fun needsLeadingSpace(before: String?, cursor: Int, text: String): String {
        if (before == null || cursor <= 0 || cursor > before.length || text.isEmpty()) return ""
        val prev = before[cursor - 1]
        if (prev.isWhitespace() || prev == '\u00A0' || prev in OPENING_PUNCT) return ""
        if (text.first() in setOf('.', ',', '!', '?', ';', ':', ')', ']', '}')) return ""
        return " "
    }

    /**
     * Amical-style insertion polish:
     *  - Strips invisible zero-width / BOM / NBSP junk at edges
     *  - Auto-lowercases the first letter when continuing mid-sentence (unless acronym, mixed-case, "I", or custom vocab)
     */
    private fun formatForInsertion(before: String?, cursor: Int, rawText: String, vocab: List<String>): String {
        val clean = rawText.replace(IGNORABLE_EDGE_RE, "")
        if (clean.isEmpty() || before == null || cursor <= 0 || cursor > before.length) return clean
        val prefix = before.substring(0, cursor).trimEnd { it.isWhitespace() || it == '\u00A0' || it == '\u200B' || it == '\uFEFF' }
        if (prefix.isEmpty()) return clean
        val lastChar = prefix.last()
        if (lastChar in SENTENCE_END_CHARS || lastChar in OPENING_PUNCT) return clean

        val first = clean.first()
        if (!first.isUpperCase()) return clean
        val firstWord = clean.takeWhile { it.isLetterOrDigit() || it == '\'' || it == '’' || it == '-' }
        if (firstWord.isEmpty()) return clean
        if (firstWord in KEEP_I) return clean
        // Keep acronyms (API, APK, JSON) or mixed-case brands (GitHub, WhatsApp, iPhone)
        if (firstWord.length >= 2 && firstWord.drop(1).any { it.isUpperCase() }) return clean
        if (vocab.any { it.equals(firstWord, ignoreCase = true) && it.firstOrNull()?.isUpperCase() == true }) return clean
        return first.lowercaseChar() + clean.substring(1)
    }

}

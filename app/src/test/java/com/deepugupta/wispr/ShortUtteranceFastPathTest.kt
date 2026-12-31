/*
 * Vani v1.9.22 — Short-Utterance Fast-Path & Zero-Accuracy-Loss Guard Tests
 * SPDX-License-Identifier: Apache-2.0
 */
package com.deepugupta.wispr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortUtteranceFastPathTest {

    @Test
    fun `stripLocalFillers fixes real stutters without touching polarity`() {
        assertEquals("the cat", Engine.stripLocalFillers("the the cat"))
        assertEquals("main aa raha hoon", Engine.stripLocalFillers("main main aa raha hoon"))
        assertEquals("nahi nahi ruk jao", Engine.stripLocalFillers("nahi nahi ruk jao"))
        assertEquals("no, never", Engine.stripLocalFillers("um no, never"))
    }

    @Test
    fun `short clean live utterances skip redundant stage 2`() {
        for (phrase in listOf("Haan bhai", "Okay done", "No thanks", "Yes", "Kal milte hain")) {
            assertTrue(
                "Expected skip for: $phrase",
                Engine.shouldSkipStage2ForShortCleanLive(
                    text = phrase,
                    isPromptIntent = false,
                    isDeleteIntent = false,
                    wantAgg = false,
                    isTranslateMode = false,
                    deva = false,
                    isSpecificForeignLang = false
                )
            )
        }
    }

    @Test
    fun `stage 2 never skipped when accuracy or script locks apply`() {
        // Devanagari when Roman requested
        assertFalse(Engine.shouldSkipStage2ForShortCleanLive("हाँ भाई", false, false, false, false, false, false))
        // Translate mode
        assertFalse(Engine.shouldSkipStage2ForShortCleanLive("Haan bhai", false, false, false, true, false, false))
        // Delete / Prompt / Aggressive intents
        assertFalse(Engine.shouldSkipStage2ForShortCleanLive("scratch that", false, true, false, false, false, false))
        assertFalse(Engine.shouldSkipStage2ForShortCleanLive("best prompt", true, false, false, false, false, false))
        assertFalse(Engine.shouldSkipStage2ForShortCleanLive("Okay done", false, false, true, false, false, false))
        // 4+ words
        assertFalse(Engine.shouldSkipStage2ForShortCleanLive("bhai kal milte hain", false, false, false, false, false, false))
        // Phonetic repair triggers
        assertFalse(Engine.shouldSkipStage2ForShortCleanLive("gemini apk", false, false, false, false, false, false))
        assertFalse(Engine.shouldSkipStage2ForShortCleanLive("sky drive", false, false, false, false, false, false))
        assertFalse(Engine.shouldSkipStage2ForShortCleanLive("get hub", false, false, false, false, false, false))
        // Arabic/Urdu script
        assertFalse(Engine.shouldSkipStage2ForShortCleanLive("شکریہ", false, false, false, false, false, false))
    }

    @Test
    fun `chinese CJK guard and locks stay preserved`() {
        val sys = Prompts.stage2Translate("zh", emptyList(), "WeChat")
        assertTrue(sys.contains("POLARITY LOCK"))
        assertTrue(sys.contains("CASUAL CHAT TONE"))
        val tSys = Prompts.translate("zh", "hinglish")
        assertTrue(tSys.contains("CODE-MIX"))
        assertTrue(tSys.contains("PROPER NOUN"))
        assertTrue(tSys.contains("POLARITY LOCK"))
    }
}

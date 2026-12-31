/*
 * Centralized AI Provider & Model Configuration for Vani
 * SPDX-License-Identifier: Apache-2.0
 */
package com.deepugupta.wispr

/**
 * Single configuration layer for all ASR & Cleanup providers, timeouts, and cooldown policies.
 * Swap or add providers/models (e.g. Gemini, Groq, SraVaani, Vaani-1) in one place.
 */
object ModelConfig {
    // --- Gemini (Primary Live WebSocket ASR + Fallback Batch ASR + Cleanup) ---
    const val GEMINI_BASE_URL = "https://generativelanguage.googleapis.com/v1beta/models/"
    const val GEMINI_LIVE_WS_URL = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    const val GEMINI_LIVE_TRANSCRIBE_MODEL = "gemini-transcribe-live-1"
    const val GEMINI_TRANSCRIBE_MODEL = "gemini-transcribe-1"
    const val GEMINI_TEXT_DEFAULT = "gemini-4-hydrogen"
    const val GEMINI_TEXT_FALLBACK = "gemini-3.8-flash"
    const val GEMINI_TEXT_LITE = "gemini-3.5-flash-lite"

    // --- Groq (Fallback ASR + Fallback Cleanup + Race Mode) ---
    const val GROQ_STT_DEFAULT = "whisper-large-v3"
    const val GROQ_STT_FAST = "whisper-large-v3-turbo"
    const val GROQ_TEXT_DEFAULT = "qwen/qwen3.8-27b"
    const val GROQ_TEXT_BACKUP = "openai/gpt-oss-120b"

    // --- Ultra Pro Max Live Deadlines (milliseconds) ---
    const val LIVE_SETUP_WAIT_MS = 550L
    const val LIVE_FINAL_DEADLINE_MS = 2600L
    const val LIVE_SHORT_FINAL_DEADLINE_MS = 1250L
    const val LIVE_SHORT_MAX_WORDS = 3
    const val LIVE_SHORT_MAX_DURATION_MS = 2600L
    const val STAGE2_ROMAN_DEADLINE_MS = 950L
    const val PREWARM_MIN_INTERVAL_MS = 55_000L // Under carrier NAT idle TCP drop (45-90s on 4G/5G)

    // --- HTTP/2 Keep-Alive Pool ---
    const val HTTP_MAX_IDLE_CONNECTIONS = 6
    const val HTTP_KEEP_ALIVE_MINUTES = 5L

    // --- Network Timeouts (seconds) ---
    const val CONNECT_TIMEOUT_SEC = 6L
    const val WRITE_TIMEOUT_SEC = 15L
    const val READ_TIMEOUT_SEC = 12L
    const val CALL_TIMEOUT_SEC = 18L

    // --- Status-Aware Failover Cooldowns (milliseconds) ---
    const val COOLDOWN_DAILY_MS = 24L * 60L * 60_000L   // Daily quota exhausted
    const val COOLDOWN_AUTH_MS = 24L * 60L * 60_000L    // HTTP 401/403 invalid key / permission
    const val COOLDOWN_RATE_LIMIT_MS = 10L * 60_000L    // HTTP 429 burst limit (when Retry-After absent)
    const val COOLDOWN_SERVER_MS = 2L * 60_000L         // HTTP 500/503/408 temporary server busy
    const val COOLDOWN_BAD_REQ_MS = 60_000L             // HTTP 400 non-auth (do NOT lock key for 24h)
    const val COOLDOWN_NETWORK_MS = 2L * 60_000L        // Network timeout / IO error
}

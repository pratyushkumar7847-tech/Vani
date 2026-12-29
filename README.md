# Vani

**Ultra-light (~455 KB), private, bring-your-own-key voice typing & translation for Android.**  
Speak naturally in Hinglish, Hindi, English, or 26 more languages (**29 total**) — Vani cleans your speech, fixes phonetic mistakes from context, translates accurately without guessing, and types it straight into any app (WhatsApp, Gmail, Docs, Chrome, Termux, and more).

No account. No subscription. No 20 MB+ bloat. 100% your own free API keys.

## Download (Latest Release)

- [**Vani-Orb.apk**](https://github.com/pratyushkumar7847-tech/Vani/releases/download/latest/Vani-Orb.apk) (~455 KB) — Floating mic orb + Accessibility inserter
- [**Vani-Keyboard.apk**](https://github.com/pratyushkumar7847-tech/Vani/releases/download/latest/Vani-Keyboard.apk) (~445 KB) — Standalone voice keyboard (IME), no Accessibility permission needed
- [**All Releases**](https://github.com/pratyushkumar7847-tech/Vani/releases/tag/latest)

## Why Vani?

- **4-Key Parallel Race & Failover Pipeline (Zero Downtime):**
  - **Stage 1 (Audio → Raw Transcript):** `gemini-transcribe-1` (Key 1) racing with backup keys and automatic failover to **Groq Whisper** (`whisper-large-v3` / turbo, Key 4) if a rate limit hits.
  - **Stage 2 (Smart Cleanup):** `gemini-4-hydrogen` (Key 2) with automatic failover to **Backup Key 3** and Groq LLM.
- **PreWarm+ Instant Connection Pool:** Pre-warms Gemini & Groq TLS sockets on a shared 4s-capped pool with in-flight deduplication and a 4-minute keepalive window — cutting handshake lag without draining battery.
- **ZeroGuess Translation & Universal Code-Mix:**
  - **`PROPER_NOUN_LOCK`:** Preserves anime, character, brand, and language names accurately (never swaps `Japanese` for `Chinese` or drops proper nouns).
  - **`POLARITY_LOCK`:** Protects negation, tense, and pronouns so meaning never flips.
  - **Universal Code-Mix Understanding:** Focuses on your main spoken sentence while decoding occasional dialect, slang, or secondary-language words accurately from context across all 29 languages.
- **Smart Phonetic-Context Thinker:** Repairs sound-alike ASR mistakes (e.g., *"sky drive"* → *"skydiving"*, *"get hub"* → *"GitHub"*) without touching words that already make sense.
- **Triple Anti-Hallucination Guard:** Rejects over-generated replies, instruction executions, or prompt echoes — falling back safely to your real spoken transcript.
- **Audio Conditioning & Silence Trim:** Trims leading/trailing dead silence (`480ms` pre-roll / `192ms` post-roll) and boosts quiet speech up to 10x into crisp 16 kHz WAV before transcription.
- **Surgical Live Delete:** Say *"aage ka hata do"* / *"pehle wala hata do"* / *"scratch that"* to remove only the mistaken clause while keeping earlier valid sentences intact (with meta-talk protection).
- **Human-Style Voice Prompt Builder:** End a rough spoken idea with *"isko best prompt bana do"* / *"make this a prompt"* to turn it into a vivid, ready-to-use prompt — zero robotic template headers.
- **Per-App Presets & Safe Insertion:** Adapts formatting for Email, Personal Chat, Work Chat, Notes, and Code/Termux, marks clipboard data as `IS_SENSITIVE` on Android 13+, and never overwrites existing text.
- **Context-Smart Custom Dictionary:** Add pronunciation hints using `canonical | alias1, alias2` or explicit `heard = correct` rules.
- **29 Supported Languages:** Hinglish, Hindi, English, Bengali, Tamil, Telugu, Marathi, Gujarati, Kannada, Malayalam, Punjabi, Odia, Assamese, Urdu, Nepali, Sindhi, Sinhala, Arabic, Spanish, French, German, Portuguese, Russian, Chinese, Japanese, Korean, Indonesian, Haryanvi, and Turkish.

## Build from Source

Push to GitHub and let **GitHub Actions** (`Build Vani APK`) automatically build both `Vani-Orb.apk` and `Vani-Keyboard.apk` and update the `latest` release.

## License & Attribution

Licensed under **Apache-2.0**. Built upon the open-source foundation of [ALWAYSWISPR](https://github.com/DeepuExplainsAi/ALWAYSWISPR) by Deepu Gupta.

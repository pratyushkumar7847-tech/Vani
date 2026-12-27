# Vani

**Fast, private, bring-your-own-key voice typing for Android.**  
Speak naturally in Hinglish, Hindi, English, or 25+ languages — Vani cleans your speech, fixes phonetic mistakes from context, and types it straight into any app (WhatsApp, Gmail, Docs, Chrome, Termux, and more).

No account. No subscription. 100% your own free API keys.

## Why Vani?

- **4-Key Always-2-Stage Pipeline (Zero Downtime):**
  - **Stage 1 (Audio → Raw Transcript):** `gemini-transcribe-1` (Key 1) with automatic failover to **Groq Whisper** (`whisper-large-v3` / turbo, Key 4) if a limit hits.
  - **Stage 2 (Smart Cleanup — Always On):** `gemini-4-hydrogen` (Key 2) with automatic failover to **Backup Key 3** and Groq LLM.
- **Smart Phonetic-Context Thinker:** Understands the whole sentence first to repair sound-alike ASR mistakes (e.g., *"sky drive"* → *"skydiving"*, *"get hub"* → *"GitHub"*) without ever touching words that already make sense in context.
- **Triple Anti-Hallucination Guard:** Automatically catches and rejects over-generated replies, instruction executions, or prompt echoes — falling back safely to your real spoken transcript.
- **Audio Conditioning & Silence Trim:** Trims leading/trailing dead silence (`480ms` pre-roll / `192ms` post-roll) and boosts quiet speech up to 10x into crisp 16 kHz WAV before transcription.
- **Surgical Live Delete:** Say *"aage ka hata do"* / *"pehle wala hata do"* / *"scratch that"* to remove only the mistaken clause while keeping earlier valid sentences intact (with meta-talk protection so talking *about* the feature never misfires).
- **Human-Style Voice Prompt Builder:** End a rough spoken idea with *"isko best prompt bana do"* / *"make this a prompt"* to turn it into a vivid, concrete, human-written prompt tailored to any topic — zero robotic template headers.
- **Per-App Presets & Safe Insertion:** Adapts formatting for Email, Personal Chat, Work Chat, Notes, and Code/Termux, auto-lowercases mid-sentence insertions, marks clipboard data as `IS_SENSITIVE` on Android 13+, and never overwrites existing text.
- **Context-Smart Custom Dictionary:** Add pronunciation hints using `canonical | alias1, alias2` (context-aware, never blind global replace) or explicit `heard = correct` rules.

## Build from Source

Push to GitHub and let **GitHub Actions** (`Build Vani APK`) automatically build both:
- `Vani-Orb.apk` — Floating mic orb + Accessibility inserter
- `Vani-Keyboard.apk` — Standalone voice keyboard (IME)

## License & Attribution

Licensed under **Apache-2.0**. Built upon the open-source foundation of [ALWAYSWISPR](https://github.com/DeepuExplainsAi/ALWAYSWISPR) by Deepu Gupta.

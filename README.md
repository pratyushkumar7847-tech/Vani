cd ~/Vani && cat << 'EOF' > README.md
# Vani — Ultra Pro Max Voice Typing for Android

**Instant, private, bring-your-own-key voice typing for Android.**  
Speak naturally in Hinglish, Hindi, English, Chinese, or 28+ languages — Vani streams your voice live over WebSocket, cleans fillers and phonetic mistakes, and pastes straight into any app (WhatsApp, Gmail, Docs, Chrome, Termux, and more).

No account. No subscription. 100% your own free API keys.

## Download APK

- **[Vani-Orb.apk](https://github.com/pratyushkumar7847-tech/Vani/releases/latest/download/Vani-Orb.apk)** — Floating mic orb + Accessibility inserter (recommended)
- **[Vani-Keyboard.apk](https://github.com/pratyushkumar7847-tech/Vani/releases/latest/download/Vani-Keyboard.apk)** — Standalone voice keyboard (IME)
- **[All Releases](https://github.com/pratyushkumar7847-tech/Vani/releases/latest)**

## What's New in v1.9 Ultra Pro Max

- **True Live WebSocket Streaming (`gemini-transcribe-live-1`):** Streams 100ms raw 16 kHz PCM chunks while you speak (`mode: SMART` + up to 1,000-term `customVocabulary`) so Stop-to-Paste finishes in a fraction of a second.
- **Zero-Stall Deadlines & Early Prewarm:** Warms connections the moment the keyboard, app, or orb opens; enforces a `1100ms` live final deadline and a `950ms` Roman Hinglish deadline (with 0ms offline transliteration fallback).
- **Hedged Parallel Race Fallback:** If WebSocket ever drops or a key hits a limit, Vani silently switches to in-RAM parallel Race Mode (**Gemini Single-Pass** vs **Groq `whisper-large-v3-turbo`**) with persistent status-aware multi-key cooldowns.
- **28+ Languages & Live Translate Mode:** Speak in any language and translate cleanly to English, Hindi, Hinglish, Chinese, Japanese, Spanish, Arabic, and more — with native script protection.
- **Smart Phonetic-Context Repair & Anti-Hallucination Guard:** Fixes sound-alike ASR mistakes from sentence context (e.g., *"sky drive"* → *"skydiving"*, *"get hub"* → *"GitHub"*) while blocking prompt echoes or unintended AI replies.
- **Context-Smart Custom Dictionary:** Supports `canonical | alias1, alias2` pronunciation hints and `heard = correct` replacements.

## Built-in Voice Commands

Say any of these naturally while dictating — Vani handles them automatically (with meta-talk protection so talking *about* a command won't trigger it):

| Command | Example Phrases | What It Does |
| --- | --- | --- |
| **Surgical Live Delete** | *"aage ka hata do"*, *"pehle wala delete kar do"*, *"scratch that"* | Deletes only the mistaken clause and keeps earlier valid text intact |
| **Voice Prompt Builder** | *"iska prompt bana do"*, *"isko best prompt bana do"*, *"turn this into a prompt"* | Turns a rough spoken idea into a clean, detailed human-style prompt |
| **Aggressive Mode** | *"aggressive mode on"* / *"aggressive mein likh do"* | Switches to strict/sharp rewrite tone (persistent or one-shot) |
| **Translate Mode** | *"translate mode on"* / *"english mode on"* | Turns on instant spoken translation |
| **Normal Mode** | *"normal mode"* / *"aggressive mode off"* / *"translate mode off"* | Returns to standard clean dictation |

## Build from Source

Push to `main` and **GitHub Actions** (`Build Vani APK`) automatically builds and publishes both `Vani-Orb.apk` and `Vani-Keyboard.apk` to Releases.

## License & Attribution

Licensed under **Apache-2.0**. Built upon the open-source foundation of [ALWAYSWISPR](https://github.com/DeepuExplainsAi/ALWAYSWISPR) by Deepu Gupta.
EOF

sed -i 's/name: Vani Latest APK/name: Vani v1.9 Ultra Pro Max (Latest APK)/' .github/workflows/build-gemini.yml
sed -i 's/body: "Direct download for Vani-Orb.apk and Vani-Keyboard.apk (auto-built from latest commit on main)."/body: "Vani v1.9 Ultra Pro Max — Real-time Gemini Live WebSocket (gemini-transcribe-live-1) 100ms PCM streaming, Early Prewarm, Zero-Stall Deadlines, Hedged Race Fallback, 28+ Languages, and Built-in Voice Commands."/' .github/workflows/build-gemini.yml

git add README.md .github/workflows/build-gemini.yml && git commit -m "Docs: Update README with v1.9 Ultra Pro Max features and Voice Commands" && git push origin main
gh repo edit pratyushkumar7847-tech/Vani --description "Vani v1.9 Ultra Pro Max — Real-time Gemini Live WebSocket Android voice typing with Groq Whisper race fallback, 28+ languages, Translate & Voice Commands"
gh release edit latest --title "Vani v1.9 Ultra Pro Max (Latest APK)" --notes "Real-time Gemini Live WebSocket (gemini-transcribe-live-1) 100ms PCM streaming, Early Prewarm, Zero-Stall Deadlines, Hedged Race Fallback, 28+ Languages, and Built-in Voice Commands."

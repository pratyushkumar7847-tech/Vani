# Vani — Free Open-Source AI Voice Dictation for Android (Wispr Flow Alternative)

**Fast, private, bring-your-own-key (BYOK) AI voice typing for Android.**
Speak naturally in **Hinglish, Hindi, English, or 25+ languages** — Vani records via a clean floating **3D Ripple Orb** over any keyboard, fixes spelling and phonetic mistakes from context, and types polished text directly into **WhatsApp, Gmail, Docs, Chrome, Notes, and Termux**.

No account. No subscription. 100% free using your own API keys.

---

## Key Features

- **Wispr Flow–Style Floating 3D Orb**: Works over your existing keyboard (Gboard, SwiftKey, etc.) with a clean PBR 3D Fibonacci Ripple Orb — tap to speak, `[✓]` to paste, `[X]` to cancel.
- **Zero-Downtime 2-Stage AI Pipeline (4-Key BYOK)**:
  - **Stage 1 (Speech-to-Text)**: `gemini-transcribe-1` with automatic failover to **Groq Whisper** (`whisper-large-v3` / turbo).
  - **Stage 2 (Context Cleanup)**: `gemini-4-hydrogen` with automatic backup key + Groq LLM failover.
- **Mutual Smart Key Failover (Persistent 24h Lock)**: If a key hits its daily limit or auth error, Vani silently switches straight to a healthy backup key and remembers it across app restarts — flipping back automatically if all keys cool down.
- **Fast Low-Latency Uploads**: Sends compact `.m4a` audio by default, disables thinking overhead on simple cleanup, pre-warms TLS on mic start, and skips Stage 2 on crisp 1–4 word lines.
- **Context-Aware Custom Dictionary**: Supports both `canonical | alias1, alias2` pronunciation hints (never corrupts normal words) and instant `0ms` offline `heard = correct` replacements.
- **Surgical Live Delete**: Say *"aage ka hata do"*, *"pehle wala hata do"*, or *"scratch that"* to remove only the mistaken clause while preserving earlier valid sentences.
- **Human-Style Voice Prompt Builder**: End any spoken idea with *"isko best prompt bana do"* or *"make this a prompt"* to turn rough thoughts into a clean, ready-to-use prompt.
- **Privacy First**: API keys are encrypted on-device with **Android Keystore (AES-256-GCM)**. Clipboard data is marked `IS_SENSITIVE` on Android 13+. Auto-pauses on UPI/banking apps.

## Quick Start (3 Steps)

1. Download **`Vani-Orb.apk`** from the **Releases** page (or build via **GitHub Actions → Build Vani APK**).
2. Grant Microphone, Accessibility (for the floating orb), and Notification permissions.
3. Paste your free **Gemini Transcribe 1 API key** from [Google AI Studio](https://aistudio.google.com/apikey) (optional: add Gemini 4 Hydrogen, backup Gemini, and Groq keys in Settings), then tap the orb and speak.

## Vani vs Paid Dictation Apps

| Feature | Vani | Paid Cloud Apps |
| --- | --- | --- |
| Price | **Free (Open Source)** | Monthly subscription |
| Account / Login | **None required** | Required |
| API Keys | **BYOK (Encrypted on device)** | Vendor cloud |
| Hinglish + English Mix | **Built-in** | Often weak |
| Multi-Key Auto Failover | **Yes (Persistent 24h Smart Lock)** | No |
| Floating Orb Over Any Keyboard | **Yes** | Limited |

## Build from Source

Push or run **GitHub Actions → `Build Vani APK`** to compile both:
- `Vani-Orb.apk` — Floating 3D orb + Accessibility inserter (recommended)
- `Vani-Keyboard.apk` — Standalone voice keyboard (IME)

## License & Attribution

Licensed under **Apache-2.0**. Built upon the open-source foundation of [ALWAYSWISPR](https://github.com/DeepuExplainsAi/ALWAYSWISPR) by Deepu Gupta.

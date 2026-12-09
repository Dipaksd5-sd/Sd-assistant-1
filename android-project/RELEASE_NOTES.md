# SD Assistant v1.0.0

First public release of **SD Assistant**, a native Android personal AI voice assistant powered by Google Gemini Live API.

## Highlights

- **Real-Time Voice-to-Voice AI (`gemini-3.1-flash-live-preview`)** with Hindi, Hinglish, and English support, natural barge-in interruption, and flexible voice configuration.
- **Background SD Voice ID & Smart Privacy Access:** Automatic on-device speaker verification powered by ONNX Runtime Mobile and the Apache-2.0 Alibaba 3D-Speaker CAM++ model (`3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx`).
  - Normal greetings, general questions, and general help remain open to everyone.
  - Owner-private memories, chat history, notes/files, and owner-only commands require `VERIFIED_OWNER` status and lock automatically when another person speaks.
  - High-sensitivity actions (calls, WhatsApp messages, Gmail drafts) always require Android Biometric/PIN confirmation.
- **Smart 3-Tier Long-Term Memory:** Room Database persistence separating durable user preferences/projects from expiring temporary context and conversation history.
- **AI Toolbox & Real File Creation:** Generate and share real `.html`, `.css`, `.js`, `.py`, `.kt`, `.txt`, `.md`, `.json`, and native `.pdf` files via SAF and Android Sharesheet.
- **13 Native Android Device Tools** + Android-compliant `FOREGROUND_SERVICE_TYPE_MICROPHONE` service + local wake-word detection.

## Requirements

- **Android 8.0 (API 26) or newer** (compiled/targeted for Android 15 / API 35).
- **Internet connection** and a **Google Gemini API key** from [Google AI Studio](https://aistudio.google.com/apikey) (entered at runtime and encrypted on-device with Android Keystore).
- **Microphone permission** (`RECORD_AUDIO`) for voice sessions and local Voice ID.

## Installation Instructions

1. Download the APK attached under **Assets** below.
   - `SD-Assistant-v1.0.0-release-signed.apk` is **release-signed** (R8 minified, signed with the maintainer's private release keystore).
   - `SD-Assistant-v1.0.0-debug-signed.apk` is **debug-signed** (used only if repository signing secrets have not been configured yet).
2. On your Android device, allow **Install unknown apps** for your browser or file manager if prompted.
3. Tap the downloaded APK to install **SD Assistant**.
4. Open the app, grant microphone permission, enter your Gemini API key, and optionally enroll your voice profile in **Voice ID**.

## Security & Privacy Notes

- Release APKs contain **zero embedded API keys** (`DEV_GEMINI_API_KEY` is hard-disabled in release builds).
- API keys and speaker embeddings are encrypted locally with Android Keystore (`AES256-GCM`).
- Enrollment audio never leaves the device and temporary verification buffers are wiped from memory immediately after processing.

## Known Limitations

- On-device speaker verification is not 100% accurate in loud environments or very short utterances; private data stays locked whenever audio is uncertain (`INSUFFICIENT_AUDIO`).
- Replay heuristics are lightweight and not full biometric liveness detection; always rely on Biometric/PIN confirmation for sensitive actions.
- Some Android OEMs aggressively pause background services unless battery optimization is disabled for SD Assistant.

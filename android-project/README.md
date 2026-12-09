# SD Assistant

**Personal AI Voice Assistant for Android powered by Google Gemini.**

SD Assistant is a native Android voice-to-voice AI assistant built with **Kotlin**, **Clean Architecture + MVVM**, and the **official Gemini Live API (`v1beta` `BidiGenerateContent`)**. It supports natural Hindi, Hinglish, and English voice conversations, smart 3-tier long-term memory, an AI content & file creation workspace, 13 native Android device tools, local wake-word detection, and automatic on-device background speaker verification (**SD Voice ID**) with **Smart Privacy Access**.

---

## Features

- **Real-Time Gemini Live Voice-to-Voice (`gemini-3.1-flash-live-preview`)**
  - Bi-directional 16 kHz PCM16 microphone streaming and 24 kHz audio playback with natural barge-in interruption and automatic session reconnect.
  - Supports **Hindi**, **Hinglish**, and **English** seamlessly.
  - Flexible voice configuration (`voiceName` is configurable—never forced to an unwanted voice).
- **Automatic Background Voice ID & Smart Privacy Access**
  - Runs local on-device speaker verification automatically in the background on live speech windows using **ONNX Runtime Mobile** and the verified Apache-2.0 **Alibaba 3D-Speaker CAM++** model (`3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx`).
  - **Open normal conversation:** Anyone can say hello, ask general questions, or ask for general help without being blocked.
  - **Owner-private protection:** Personal memories, private chat history, private files/notes, account settings, and owner-only commands are unlocked dynamically only when the enrolled owner is verified (`VERIFIED_OWNER`), and re-locked automatically if another speaker joins mid-conversation.
  - **High-sensitivity protection:** Phone calls, WhatsApp messages, and Gmail actions require Android `BiometricPrompt` / device PIN confirmation—voice matching alone is never sufficient.
- **Smart 3-Tier Long-Term Memory (Room Database)**
  - Separates durable long-term facts (preferences, projects, goals, confirmed instructions) from expiring temporary context (current time, battery level, transient status) and timestamped conversation history.
  - Supports natural voice commands to remember, update, or forget specific facts.
- **AI Toolbox & Real File Creation**
  - Generates real `.html`, `.css`, `.js`, `.py`, `.kt`, `.txt`, `.md`, `.json`, and native `.pdf` (`PdfDocument`) files with Storage Access Framework (SAF) export and Android Sharesheet (`FileProvider`) sharing.
- **13 Native Android Device Tools**
  - Launch apps, read battery status, toggle flashlight, open camera/system/Wi-Fi/Bluetooth settings, adjust media volume, set alarms, search contacts, and prepare calls, WhatsApp messages, or Gmail drafts with explicit confirmation gating.
- **Android-Compliant Background Audio Service**
  - Uses `FOREGROUND_SERVICE_TYPE_MICROPHONE` strictly after `RECORD_AUDIO` permission is granted, with local wake-word detection (`"Hey SD"` / `"SD"`).

---

## Screenshots

> *Screenshots will be added once captured from an Android device. Place PNG screenshots in `docs/screenshots/` and update the links below.*

| Live Voice Call Screen | Smart Memory & AI Toolbox | SD Voice ID & Privacy Access |
| :---: | :---: | :---: |
| ![Live Call Screen Placeholder](docs/screenshots/live-call.png) | ![AI Toolbox Placeholder](docs/screenshots/ai-toolbox.png) | ![Voice ID Placeholder](docs/screenshots/voice-id.png) |

---

## Technology Stack

| Layer | Technology |
|---|---|
| Language & Architecture | Kotlin 2.0.21, Clean Architecture + MVVM, Coroutines & `StateFlow` |
| UI Host | Jetpack Compose + WebView JS Bridge (preserves approved call screen UI) |
| Live Voice AI | Official Google Gemini Live API (`v1beta` `BidiGenerateContent` WebSocket via OkHttp 4.12) |
| Local Persistence | AndroidX Room 2.6.1 (Database v2 + `MIGRATION_1_2`) |
| On-Device Speaker Verification | ONNX Runtime Mobile (`1.22.0`) + 3D-Speaker CAM++ (`512`-dim embeddings, Apache-2.0) |
| Security & Biometrics | Android Keystore (`AES256-GCM` / `EncryptedSharedPreferences`), `BiometricPrompt`, ProGuard/R8 |
| Android Platform | Compile SDK 35, Target SDK 35, Min SDK 26 (Android 8.0+), Java 17 |

---

## Gemini API Setup Instructions

1. Generate a Gemini API key from [Google AI Studio](https://aistudio.google.com/apikey).
2. **Never commit your API key to Git or hardcode it in source files.**
3. Copy `local.properties.example` to `local.properties` (which is ignored by `.gitignore`):
   ```bash
   cp local.properties.example local.properties
   ```
4. For **local debug builds only**, you may set `GEMINI_API_KEY=<YOUR_GEMINI_API_KEY>` in `local.properties`.
   - **Release builds always force `DEV_GEMINI_API_KEY=""`** so personal keys are never baked into public APKs.
5. In **release builds**, configure your API key at runtime inside the app, where `KeystoreManager` encrypts it at rest using Android Keystore (`AES256-GCM`).

---

## On-Device Speaker Model Setup (Required for Voice ID)

SD Voice ID uses the verified open-source **Alibaba 3D-Speaker CAM++** model packaged by `k2-fsa/sherpa-onnx` (**Apache-2.0 license**, ~29.6 MB):

```bash
mkdir -p app/src/main/assets/models
curl -L -o app/src/main/assets/models/3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx \
  https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx
```

If this model file is omitted, SD Assistant still runs normally for general conversations while keeping Voice ID honestly in `VERIFICATION_UNAVAILABLE` mode (private owner data stays locked).

---

## Android Installation Instructions

### From GitHub Releases (Recommended)
1. Open the repository's **Releases** page and download the APK attached to `SD Assistant v1.0.0`.
2. On your Android device (Android 8.0 / API 26 or newer), open **Settings → Apps → Special app access → Install unknown apps** and allow installation from your browser or file manager.
3. Tap the downloaded `.apk` file to install **SD Assistant**.
4. Open **SD Assistant**, grant microphone permission when prompted, enter your Gemini API key (stored encrypted on-device), and optionally enroll your voice profile in **Voice ID**.

> **Signing Note:**
> - **Release-signed APK** (`SD-Assistant-v1.0.0-release-signed.apk`): Built with R8 minification and signed with the maintainer's private release keystore (stored only in GitHub Secrets / local environment—never committed to Git).
> - **Debug-signed APK** (`SD-Assistant-v1.0.0-debug-signed.apk`): Signed with Android's temporary debug key for testing if no release keystore secret is configured yet.

---

## Build Instructions

### Option 1: Android Studio (Recommended)
1. Clone the repository and open the folder in **Android Studio Ladybug (2024.2+)** with **JDK 17** and **Android SDK 35**.
2. Copy `local.properties.example` to `local.properties` and set `sdk.dir=/path/to/Android/Sdk`.
3. Download the verified ONNX speaker model into `app/src/main/assets/models/` (see command above).
4. Run unit tests:
   ```bash
   ./gradlew testDebugUnitTest
   ```
5. Build a **Debug APK**:
   ```bash
   ./gradlew assembleDebug
   ```
   Output: `app/build/outputs/apk/debug/app-debug.apk`
6. Build a **Release-Signed APK**:
   - Generate a private release keystore outside the repo:
     ```bash
     keytool -genkey -v -keystore ~/sd-release.jks -keyalg RSA -keysize 2048 -validity 10000 -alias sdassistant
     ```
   - Add `RELEASE_STORE_FILE`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, and `RELEASE_KEY_PASSWORD` to your untracked `local.properties` (or export them as environment variables).
   - Run:
     ```bash
     ./gradlew assembleRelease
     ```
   Output: `app/build/outputs/apk/release/app-release.apk`

### Option 2: Automated GitHub Actions Release Pipeline
This repository includes `.github/workflows/android-release.yml`. When you push a version tag (such as `v1.0.0`):
1. GitHub Actions sets up **JDK 17**, **Gradle 8.11.1**, and **Android SDK 35**.
2. Downloads the Apache-2.0 ONNX speaker verification model.
3. Runs all unit tests (`SmartMemoryAndWorkspaceTest`, `SpeakerVerificationTest`, `BackgroundVoicePrivacyAccessTest`).
4. Builds and signs the APK (release-signed when `KEYSTORE_BASE64`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, and `RELEASE_KEY_PASSWORD` are configured in **Settings → Secrets and variables → Actions**; otherwise clearly labeled debug-signed).
5. Publishes the GitHub Release automatically with the verified APK attached.

### Option 3: Build Directly on Android via Termux
```bash
pkg update && pkg upgrade -y
pkg install openjdk-17 gradle unzip git curl -y
# Install Android SDK 35 command-line tools, set ANDROID_HOME & local.properties
gradle testDebugUnitTest assembleDebug
```

---

## Privacy & Security

- **Zero hardcoded credentials:** No API keys, OAuth secrets, signing keystores, passwords, or private user data are stored in source control. Release builds hard-disable `DEV_GEMINI_API_KEY`.
- **Encrypted local storage:** API keys and owner speaker embeddings are encrypted at rest via **Android Keystore (`AES256-GCM` / `EncryptedSharedPreferences`)** with `android:allowBackup="false"` and `android:usesCleartextTraffic="false"`.
- **On-device speaker verification:** Voice enrollment audio is processed locally on the phone, never uploaded to Gemini or any cloud service, and temporary verification buffers are zero-filled in memory immediately after processing.
- **No silent microphone monitoring:** `BackgroundAudioService` verifies `RECORD_AUDIO` permission before starting `FOREGROUND_SERVICE_TYPE_MICROPHONE` and displays Android's required persistent microphone notification.
- **Biometric/PIN confirmation for sensitive actions:** Calls, WhatsApp messages, and Gmail drafts require explicit device biometric/PIN authentication.

---

## Known Limitations

- **Voice verification is not 100% accurate:** Background noise, illness, very short phrases, or poor microphones can cause false rejections or uncertainty; in uncertain states (`INSUFFICIENT_AUDIO`), normal chat stays open while private data stays locked.
- **Not full biometric liveness detection:** `ReplayProtectionAnalyzer` adds lightweight protection against exact duplicate clips and severe speaker distortion, but cannot guarantee defense against high-quality physical audio replay attacks—always rely on Biometric/PIN confirmation for sensitive actions.
- **Requires user-provided Gemini API key & internet access:** Live voice conversations require an active network connection and a valid Google Gemini API key.
- **ONNX model binary size (~29.6 MB):** Excluded from Git to keep the repository clean; downloaded during local setup or GitHub Actions builds.
- **OEM battery optimization:** Some Android manufacturers aggressively stop foreground/background services unless battery optimization is exempted for SD Assistant.

---

## Version & Release History

- **v1.0.0** — Initial public release:
  - Real-time Gemini Live API (`gemini-3.1-flash-live-preview`) voice assistant in Hindi, Hinglish, and English
  - Smart 3-Tier Long-Term Memory + AI Toolbox with real file/PDF creation
  - 13 Native Android device tools with confirmation gating
  - On-device SD Voice ID (CAM++ ONNX) + automatic background speaker verification + Smart Privacy Access (`PrivacyAccessController`)
  - Unit test suites (`SmartMemoryAndWorkspaceTest`, `SpeakerVerificationTest`, `BackgroundVoicePrivacyAccessTest`) and GitHub Actions CI/Release workflows

---

## License

*Pending selection by the repository owner.* Choose an open-source license (such as MIT, Apache-2.0, or GPL-3.0) and add a `LICENSE` file before distributing binaries broadly.

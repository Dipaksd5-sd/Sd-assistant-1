# SD Assistant — Native Android Kotlin Project

Production-grade native Android voice-to-voice personal AI assistant built with **Clean Architecture + MVVM**, **Kotlin Coroutines + StateFlow**, **Official Gemini Live API (`v1beta` BidiGenerateContent)**, **Room Persistent Memory**, **Android Keystore**, **Foreground Microphone Service**, **Local Wake-Word Detection ("Hey SD" / "SD")**, and **13 Native Android Device Tools**.

> **Build Notice:** No APK binary was pre-compiled inside the cloud web workspace because Android SDK / Gradle are not installed in the web container. This archive contains the complete, buildable Android Studio / Termux Kotlin project with both Debug and Release APK configurations ready to compile directly on your machine or phone.

---

## Architecture Overview

```
app/src/main/java/com/sdassistant/
├── SDAssistantApp.kt                      # Application entry point
├── di/AppContainer.kt                     # Thread-safe Clean Architecture DI graph
├── core/
│   ├── permissions/PermissionManager.kt   # On-demand runtime + permanently-denied permission handling
│   └── security/KeystoreManager.kt        # AES256-GCM EncryptedSharedPreferences via Android Keystore
├── data/
│   ├── gemini/GeminiLiveRepository.kt     # Official Gemini Live v1beta BidiGenerateContent WebSocket client
│   ├── memory/
│   │   ├── MemoryDatabase.kt              # Room Database, Entities, and DAO
│   │   └── ConversationMemoryManager.kt   # History, rolling summaries, user preferences, clear/delete
│   └── settings/SettingsRepository.kt     # Flexible model/voice/language/personality settings
├── audio/
│   ├── AudioStreamManager.kt              # PCM16 16kHz AudioRecord + 24kHz AudioTrack + AEC/NS + Barge-in
│   └── WakeWordDetector.kt                # Two-stage low-power VAD + local "Hey SD"/"SD" detector
├── domain/session/LiveSessionManager.kt   # Full session lifecycle, interruptions, exponential reconnect
├── service/BackgroundAudioService.kt      # FOREGROUND_SERVICE_TYPE_MICROPHONE + persistent notification
├── tools/ToolExecutionEngine.kt           # 13 Native Android tools with confirmation gating
└── presentation/
    ├── AssistantViewModel.kt              # Reactive StateFlow MVVM ViewModel
    └── MainActivity.kt                    # Hosts your approved UI unchanged via JS bridge
```

---

## Gemini Live API Setup

1. Obtain a Gemini API key from [Google AI Studio](https://aistudio.google.com/apikey).
2. Copy `local.properties.example` to `local.properties`.
3. Set `sdk.dir` to your Android SDK path and optionally set `GEMINI_API_KEY` for debug builds (never commit `local.properties`).
4. In release builds, pass the key at runtime via `KeystoreManager.saveApiKey(...)` (encrypted at rest in Android Keystore).
5. **Model & Voice Flexibility:**
   - Default model is `gemini-3.1-flash-live-preview` with automatic fallback to `gemini-4-live` if the endpoint reports model unavailability.
   - `voiceName` defaults to `null` (no forced male/female voice). Configure any preferred voice via `SettingsRepository.updateVoiceName(...)`.

---

## Option 1: Build Debug & Release APK in Android Studio

1. Open the extracted `SD-Assistant-Android/` folder in **Android Studio Ladybug (2024.2+) or newer**.
2. Ensure **JDK 17** and **Android SDK Platform 35** are installed.
3. Wait for Gradle Sync to finish.
4. Build Debug APK:
   ```bash
   ./gradlew assembleDebug
   ```
   Output: `app/build/outputs/apk/debug/app-debug.apk`
5. Build Signed Release APK:
   - Generate a keystore (`keytool -genkey -v -keystore sd-release.jks -keyalg RSA -keysize 2048 -validity 10000 -alias sdassistant`).
   - Add `RELEASE_STORE_FILE`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD` to `local.properties`.
   - Run:
     ```bash
     ./gradlew assembleRelease
     ```
   Output: `app/build/outputs/apk/release/app-release.apk`
6. Install on your Android phone via USB (`adb install -r app/build/outputs/apk/debug/app-debug.apk`).

---

## Option 2: Build Directly on Android using Termux

1. Install packages in Termux:
   ```bash
   pkg update && pkg upgrade -y
   pkg install openjdk-17 gradle unzip git wget -y
   ```
2. Install Android Command-Line Tools & SDK 35:
   ```bash
   mkdir -p ~/android-sdk/cmdline-tools
   # Download commandlinetools-linux-*.zip from developer.android.com/studio#command-line-tools-only
   # Unzip into ~/android-sdk/cmdline-tools/latest
   export ANDROID_HOME=$HOME/android-sdk
   export PATH=$PATH:$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools
   sdkmanager "platforms;android-35" "build-tools;35.0.0"
   ```
3. Configure `local.properties`:
   ```bash
   echo "sdk.dir=$HOME/android-sdk" > local.properties
   ```
4. Compile the Debug APK:
   ```bash
   gradle assembleDebug
   ```
5. Copy `app/build/outputs/apk/debug/app-debug.apk` to `/sdcard/Download/` and tap to install.

---

## Implemented Native Android Tools (`ToolExecutionEngine`)

| Tool | Behavior | Confirmation Required |
|---|---|---|
| `openApp(packageName)` | Launches installed package via `PackageManager` | No |
| `getBatteryInfo()` | Reads percentage, charging status, temperature via `BatteryManager` | No |
| `toggleFlashlight(enabled)` | Controls back camera torch via `CameraManager.setTorchMode` | No |
| `openCamera()` | Launches native camera via `MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA` | No |
| `openSettings()` | Launches `Settings.ACTION_SETTINGS` | No |
| `openWifiSettings()` | Launches `Settings.ACTION_WIFI_SETTINGS` | No |
| `openBluetoothSettings()` | Launches `Settings.ACTION_BLUETOOTH_SETTINGS` | No |
| `setMediaVolume(level)` | Scales 0..100% into `AudioManager.STREAM_MUSIC` | No |
| `searchContact(contactName)` | Queries `ContactsContract.CommonDataKinds.Phone` | No |
| `callContact(contactName)` | Resolves contact & calls via `ACTION_CALL` / `ACTION_DIAL` | **Yes (Explicit Boss Confirmation)** |
| `sendWhatsAppMessage(contactName, message)` | Checks WhatsApp installation & opens pre-filled chat | **Yes (Explicit Boss Confirmation)** |
| `sendGmail(recipientEmail, subject, body)` | Opens Gmail compose draft via `ACTION_SENDTO` | **Yes (Explicit Boss Confirmation)** |
| `setAlarm(hour, minute)` | Sets system alarm via `AlarmClock.ACTION_SET_ALARM` | No |

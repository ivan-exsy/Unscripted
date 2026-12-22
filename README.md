# Unscripted

A personal, \$0-infrastructure Android voice chat app built for **AllModels** (`https://api.allmodels.io/oai`) with **Fast ZDR routing** (`deepseek/deepseek-v4.1-flash-abliterated`).

## Highlights
- **\$0 non-LLM cost:** No backend server, no cloud STT/TTS bills, no Play Store fee. Calls AllModels directly from your phone using on-device Android STT and TTS.
- **Fast ZDR Route by default:** Routes to `hopper -> lyber -> nodecode` with `"zdr": true`, automatic failover, and `"reasoning_effort": "none"` for ~0.7–1.0s time-to-first-token.
- **Sentence-chunked streaming TTS:** Speaks the first sentence as soon as it streams in, supports instant barge-in (tap the mic to interrupt), and offers a toggleable hands-free continuous loop.
- **Background Hands-Free Mode:** Runs a `microphone` foreground service (`VoiceSessionService`) with transient audio focus ducking and live notification controls (**Listen/Pause**, **Stop**, **End**) so you can keep talking while Google Maps or another app is on screen. Enable via the **BG** chip under the mic orb or **Settings → Background Hands-Free Mode** (and set **Settings → App Battery Settings → Unrestricted** for best reliability).
- **Clean Mobile UI:**
  - Full scrollable chat history on the main screen.
  - Auto-shrinking bottom-left **Menu** button that expands upward to **`+ New`** (largest), **`Threads`** (browse/continue/delete), and **`Settings`**, and auto-shrinks after 4s of inactivity or when talking.
  - **Settings** includes **Voice (Picker)** (preview & choose female/male voices), **System Prompt** (per-thread + default), live **Model Selector** (`allmodels.io`), **Billing & Credits** (`https://dash.allmodels.io/billing`), encrypted API key storage, speech speed/pitch, and routing defaults.
- **Private Local Thread Continuation:** Because AllModels ZDR is stateless and retains zero data server-side, threads and per-thread system settings are stored locally in Room SQLite on your phone and replayed with each turn.

## Build & Install on Your Android Phone (Free via ADB)

```bash
./gradlew testDebugUnitTest assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Then open **Unscripted**, tap **Set Key** (or **Menu → Settings → AllModels API Key**):
1. Tap **Open AllModels Dashboard** (`https://dash.allmodels.io`) — new accounts include \$0.25 free credits. Create a dedicated key and attach an AllModels **Guardrail** spend cap (e.g. \$2/day or \$5/month).
2. Tap **Paste & Clear** (pastes into the password-hardened field and clears Android's clipboard immediately; screenshots are blocked on this screen).
3. Tap **Verify & Save Key** (runs a free `GET /oai/credits` check) and optionally **Test Route (1 token)** to confirm your Guardrail allows ZDR providers. Keys are encrypted via Android Keystore and only ever sent over HTTPS to `api.allmodels.io`.

## Optional \$0 Offline Neural Voice Upgrade (Sherpa-ONNX / Piper / Kokoro)

By default, the app uses Android's system TTS engine (with female/male voices selectable right inside **Settings → Voice (Picker)**). For even more natural offline voices at \$0:
1. Install **VoxSherpa TTS** or **Sherpa-ONNX TTS Engine** with a **Piper** (`en_US-amy-medium`) or **Kokoro-82M** (`af_bella`, `af_heart`) voice model.
2. Open **Settings → Android System TTS Engine Settings** and select your offline neural engine.

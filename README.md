# Unscripted

A personal, \$0-infrastructure Android voice chat app built for **AllModels** (`https://api.allmodels.io/oai`) with **Fast ZDR routing** (`deepseek/deepseek-v4.1-flash-abliterated`).

## Highlights
- **\$0 non-LLM cost:** No backend server, no cloud STT/TTS bills, no Play Store fee. Calls AllModels directly from your phone using on-device Android STT and TTS.
- **Fast ZDR Route by default:** Routes to `hopper -> lyber -> nodecode` with `"zdr": true`, automatic failover, and `"reasoning_effort": "none"` for ~0.7–1.0s time-to-first-token.
- **Latched Hands-Free Talk Button:** Tap the central Talk button once to latch it in a pressed hands-free state with a live pulsing waveform visualizer — replies stream sentence-by-sentence via on-device TTS and automatically listen again for your next turn. Tap it again anytime to turn listening and the microphone completely off (or tap **Skip** on the right to interrupt mid-reply).
- **Automatic Background Voice Mode + Safety Cutoffs:** Pressing Talk automatically starts a `microphone` foreground service (`VoiceSessionService`) so your conversation keeps working when you switch to Google Maps or another app — no separate BG switch needed. Built-in safety cutoffs prevent idle background listening: consecutive silence auto-off, a 5-minute idle session watchdog, automatic stop on incoming phone calls or competing audio focus, a 15-minute WakeLock cap, and a 1-tap **Turn Mic Off** notification button (set **Settings → App Battery Settings → Unrestricted** for best background reliability).
- **Multilingual Speech Recognition (2 Modes + 1-Tap Pill):** Tap the **`Auto`** pill in the top bar anytime to switch between **`soniox/stt-rt-v6`** (AllModels real-time WebSocket STT with 60+ language auto-detection and mid-sentence code-switching at ~\$0.06/hr) and **Free Android 14+ Auto-Language Switching** (\$0, auto-seeded from your phone's System Languages), or lock to any specific language in 1 tap.
- **Clean Mobile UI:**
  - Full scrollable chat history on the main screen with a 1-tap listening language pill and upper-right **×** button to close the active chat cleanly.
  - Auto-shrinking bottom-left **Menu** button that expands upward to **`+ New`** (largest), **`Threads`** (browse/continue/delete), and **`Settings`**, and auto-shrinks after 4s of inactivity or when talking.
  - **Settings** includes **Voice (Picker)** (**`fish/s3-pro`** expressive AI voices like Hannah/Sarah/Laura at ~\$0.32/hr listed first, plus free on-device Android voices), **Listening Language & STT**, **System Prompt** (carries over as default for next chats), live **Model Selector** (`allmodels.io`), **Billing & Credits** (`https://dash.allmodels.io/billing`), encrypted API key storage, speech speed/pitch, and routing defaults.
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

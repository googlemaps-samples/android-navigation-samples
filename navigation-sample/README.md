# Google Navigation SDK Sample Project (`:app` + `:server`)

This project demonstrates the **Google Navigation SDK for Android (v8.2.0)**, the **Google Places SDK for Android (New)**, and the **Agentic Navigation SDK Reference Copilot** built as a two-module Gradle project:

- **`:app`** (`com.example.navigationapidemo`, Android Views): runs live turn-by-turn navigation, NavSDK `ToolExecutor` (7 built-in tools), `SpeechRecognizer`, `TextToSpeech`, `AudioManager` focus ducking, `Navigator.AudioGuidancePlaybackListener` yielding, and a neutral push-to-talk voice UI. **Holds zero LLM API keys.**
- **`:server`** (Kotlin JVM, Java 17, Ktor Netty, official `com.google.genai:google-genai`): owns `GEMINI_API_KEY` and Gemini API calls, forwards raw NavSDK JSON schemas via `parametersJsonSchema`, enables Google Maps grounding alongside function calling, runs mock partner tools (`getTripDetails`, `messagePassenger`, `completeTrip`), and relays phone tool calls back to `:app` over JSON HTTP.

For protocol payloads and design details, see [AGENTIC_ARCHITECTURE.md](AGENTIC_ARCHITECTURE.md).

---

## Quickstart (< 30 Minutes)

### 1. Prerequisites
- **JDK 17** installed (required by `:server` and `com.google.genai:google-genai`).
- A Google Cloud Project with **Navigation SDK** and **Places API (New)** enabled.
- A **Gemini API key** from Google AI Studio (used **only** on `:server`, never in `:app`).

### 2. Configure Your Android App (`secrets.properties`)
Create a gitignored `secrets.properties` file in `navigation-sample/` (overriding defaults in `local.defaults.properties`):

```properties
MAPS_API_KEY=YOUR_GOOGLE_MAPS_API_KEY
AGENT_SERVER_URL=http://10.0.2.2:8080
AGENT_SERVER_SECRET=
```

> **Never place `GEMINI_API_KEY` in `secrets.properties`, `local.properties`, or `local.defaults.properties`.**

### 3. Start `:server` Locally (JDK 17)
Export your Gemini API key and launch the Ktor relay server:

```bash
export GEMINI_API_KEY="YOUR_GEMINI_API_KEY"
# Optional overrides:
# export GEMINI_MODEL="gemini-3.5-flash"       # default: gemini-3.5-flash-lite
# export GEMINI_API_VERSION="v1"               # default: v1
# export ENABLE_MAPS_GROUNDING="true"          # default: true
# export AGENT_SERVER_SECRET="dev-secret-123"  # optional shared secret
# export PORT="8080"                           # default: 8080

./gradlew :server:run
```

Verify the server is healthy (never exposes keys or secrets):
```bash
curl -sS http://127.0.0.1:8080/health
```

### 4. Connect Android Emulator or Physical USB Phone
`:server` always listens locally on **`http://127.0.0.1:8080`** on your development machine (the terminal stays at `> :server:run` until you press `Ctrl+C`). Choose the client URL that matches your test device:

#### Option A — Android Emulator (default)
Keep the default `AGENT_SERVER_URL` (`http://10.0.2.2:8080`, used automatically when omitted from `secrets.properties`). Inside the Android Emulator, `127.0.0.1` refers to the emulator itself, while `10.0.2.2` is the emulator's built-in alias that forwards traffic to `127.0.0.1` on your host machine.

#### Option B — Physical Android Phone over USB
`10.0.2.2` only works inside an emulator. To test on a physical device connected via USB:
1. Connect your phone with **USB Debugging** enabled and confirm it appears in `adb devices`.
2. Forward port `8080` from the phone's loopback to your computer's `:server` (`127.0.0.1:8080`):
   ```bash
   adb reverse tcp:8080 tcp:8080
   adb reverse --list   # should print: host-.. tcp:8080 tcp:8080
   ```
   *(If you have multiple devices/emulators attached, target the phone with `adb -s <device-serial> reverse tcp:8080 tcp:8080`. Re-run `adb reverse` whenever you unplug/reconnect USB or reboot the phone.)*
3. Override `AGENT_SERVER_URL` in your gitignored **`secrets.properties`** (or **`local.properties`**) in `navigation-sample/`:
   ```properties
   AGENT_SERVER_URL=http://127.0.0.1:8080
   ```
4. Rebuild and reinstall `:app` (`./gradlew :app:installAndLaunch`) so `BuildConfig.AGENT_SERVER_URL` picks up `http://127.0.0.1:8080`.
5. Open **`AgenticNavActivity`** and confirm the top status bar turns green (`Server online (...)`). Tap the status bar at any time to re-check `/health`.

- **Debug-only Cleartext HTTP:** `app/src/debug/res/xml/network_security_config.xml` permits cleartext HTTP **strictly** for `10.0.2.2`, `127.0.0.1`, and `localhost` in debug builds. Release builds omit this file and enforce HTTPS.

### 5. Build, Launch, and Try the 3 CUJs
Build and launch the sample app:
```bash
./gradlew :app:installAndLaunch
```

1. Open **`AgenticNavActivity`** from the demo list.
2. Confirm the top status bar reports the server is online.
3. Tap **`Start Demo Route`** to start a simulated single-stop `LatLng` route in Mountain View to Googleplex (using a `LatLng` waypoint ensures `waypointSide` populates even for testers outside the US).
4. Tap the floating microphone button (push-to-talk) to exercise all 3 CUJs:
   - **CUJ 1 — Arrival, Gate & Drop-off Context:**
     - *"Where is the drop-off gate and what is the gate code?"* (combines `getLiveHeadingAndDistance`, `getTripDetails`, and Google Maps grounding)
     - *"I arrived, stop navigation and complete the delivery."* (executes `stopNavigation` first; `:server` runs `completeTrip` only after `stopNavigation` succeeds)
   - **CUJ 2 — Live Route, Traffic & Map Controls:**
     - *"Show me the traffic along my route."* (calls `getRouteTraffic` + `setMapViewport` with `OVERVIEW`)
     - *"Recenter the map on my vehicle."* (`setMapViewport` with `FOLLOW_ME`)
     - *"Mute navigation voice guidance."* / *"Unmute navigation voice guidance."* (`setGuidanceAudioMode` + baseline sync)
   - **CUJ 3 — Partner Actions, Disruptions & Guardrails:**
     - *"Message the passenger that I am 5 minutes away."* (`getTripProgress` + `messagePassenger`)
     - *"Report a lane closure ahead."* (`reportDisruption` -> when `CONFIRMATION_REQUESTED`, responds along the lines of *"Reporting a lane closure. You can cancel it on screen."*)
     - *"How far is my stop and let Carlos know I am almost there."* (combined NavSDK + partner action)
     - *"What is the weather forecast for tomorrow?"* (concise one-sentence out-of-scope decline)

### 6. Scripted Testing via `adb` (Debug Builds Only)
While `AgenticNavActivity` is visible in a **debug** build, you can inject queries directly from your terminal (the receiver is gated by `android.Manifest.permission.DUMP` and omitted in release builds):

```bash
adb shell am broadcast \
  -a com.example.navigationapidemo.ACTION_ASK_AGENT \
  --es query "Where is the drop-off gate and what is the gate code?"
```

---

## Running Offline Tests & Release Minified Build

All unit tests run offline with zero API keys:

```bash
# Server unit + Ktor route tests
./gradlew :server:test --console=plain --quiet

# Android unit tests (RemoteAgentClient + VoiceAssistantController)
./gradlew :app:testDebugUnitTest --console=plain --quiet

# Minified release build (R8)
./gradlew :app:assembleRelease --console=plain --quiet
```

---

## Google Maps Grounding & Attribution

### Toggle (`ENABLE_MAPS_GROUNDING`)
`:server` enables Grounding with Google Maps by default (`ENABLE_MAPS_GROUNDING=true`). To disable Google Maps grounding (for example, to run only NavSDK and partner function calling):

```bash
export ENABLE_MAPS_GROUNDING=false
./gradlew :server:run
```

*(Any value in `false`, `0`, `no`, `off` disables Maps grounding; all other values or unset keep it enabled.)*

### Server Behavior (`:server`)
- Extracts Google Maps sources from `response.candidates() -> groundingMetadata().groundingChunks() -> maps()` (`title`, `uri`, `placeId`) and `maps.placeAnswerSources().reviewSnippets()` (`title`, `googleMapsUri`).
- Deduplicates sources by `uri` across all tool-calling rounds of a single turn and returns them in `groundingSources` (default `[]`) on every `DONE` response.
- Instructs Gemini in the system prompt that if the driver asks where place or destination information came from, it must state that the answer may include information from Google Maps and direct them to the **Sources** view on screen.

### Android Companion UI & Attribution (`:app`)
- **In-memory-only session transcript:** `AgentTranscriptStore` holds turns strictly in memory for the current navigation session and is never persisted to disk, `SharedPreferences`, or saved instance state (cleared when a new demo route starts or `AgenticNavActivity` is destroyed).
- **Companion overlay card & 1-tap expandable transcript:** Displays the verbatim assistant reply in a compact companion card with 1-tap access to both an expandable **Sources** list directly below any grounded reply and the full **Session Transcript** overlay.
- **Active disclosure:** Whenever Maps-grounded content is shown (in both the compact card and the transcript view), `:app` displays:
  > *"AI-generated answers may include information from Google Maps. View sources below."*
- **Source rows & Google Maps branding:** Each grounded source displays the server-returned title alongside the non-localized `"Google Maps"` attribution string (`strings.xml` `translatable="false"`, single-line/no-wrap, Roboto/`sans-serif`, normal style, weight 400, 12sp, `#FFFFFF` on dark `#2D2E31` surface exceeding 4.5:1 contrast) and opens `source.uri` via `Intent(Intent.ACTION_VIEW, Uri.parse(uri))`.

---

## Production Hardening Reminders
- **Backend Authentication & Abuse Prevention:** Replace the sample's optional `X-Sample-Auth` shared secret with per-user authentication (e.g., OAuth/JWT), enforce per-client rate limiting, and integrate **Firebase App Check** (strongly recommended for production apps using `reportDisruption` and backend LLM relays).
- **Multi-Instance Scaling:** This sample keeps turn state in an in-memory single-process `SessionStore` for local development; for multi-instance production backends, replace it with Redis or another shared low-latency session store.
- **Google Maps Grounding Attribution:** Before launching publicly with `ENABLE_MAPS_GROUNDING=true`, verify your production UI continues to satisfy the latest Google Maps Platform and Gemini API Grounding with Google Maps voice-interface, disclosure, and link attribution requirements.
- **Waypoint PII:** See [AGENTIC_ARCHITECTURE.md](AGENTIC_ARCHITECTURE.md) regarding `Waypoint.getTitle()` privacy considerations.

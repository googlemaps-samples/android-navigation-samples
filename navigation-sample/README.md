# Google Navigation SDK Sample Project

This sample project provides runnable examples demonstrating how to integrate the **Google Navigation SDK for Android** and the **Google Places SDK for Android (New)**, including **Navigation SDK Agentic Capabilities (Experimental)** across two Gradle modules (`:app` and `:server`).

## Prerequisites

Before building and running the sample app, you need a Google Cloud Project with the correct APIs enabled and an API key with billing configured.

### 1. Enable Required APIs
Go to the [Google Cloud Console](https://console.cloud.google.com/) and enable the following APIs for your project:
*   **Navigation SDK**
*   **Places API (New)** (Required for the location search features)

### 2. Configure Your API Key
1. Generate an API Key in the Google Cloud Console (APIs & Services > Credentials).
2. For security, we recommend restricting this API key to your Android app's signing certificate and package name (`com.example.navigationapidemo`).
3. Create a file named `secrets.properties` in the root directory of this project (the folder containing `build.gradle.kts` and `settings.gradle.kts`).
4. Add your API key to `secrets.properties` using the following format:
   ```properties
   MAPS_API_KEY=YOUR_API_KEY
   ```
   *Note: This file is ignored by Git, ensuring your API key is not accidentally committed to version control. The app includes a `local.defaults.properties` fallback if the secrets file is missing.*

## Building and Running

You can build and run this sample project using either Android Studio or the command line.

### Using Android Studio
1. **Open the project in Android Studio.** Let Gradle sync the dependencies downloaded from the `gradle/libs.versions.toml` version catalog.
2. Select an emulator or connected physical device.
3. Click **Run** to build and launch the application.

### Using the Command Line
Ensure you have a device connected or an emulator running (verify with `adb devices`). Run the following command from the root of the project to cleanly build, install, and launch the app in one step:

```bash
./gradlew clean :app:installAndLaunch
```

Alternatively, to only build the APK without installing it:
```bash
./gradlew assembleDebug
```

## Modifying Dependencies
This project uses Gradle Version Catalogs. To update the Navigation SDK or Places SDK to a newer version, modify the version strings declared in `gradle/libs.versions.toml`.

---

## Navigation SDK Agentic Capabilities (Experimental)

> **Experimental APIs:** The Navigation SDK agentic tools API (`com.google.android.libraries.navigation.agentic`) and `Navigator.AudioGuidancePlaybackListener` are **Experimental** in Navigation SDK for Android v8.2.0 and may change in future releases.

The **Navigation SDK Agentic Capabilities** sample (`AgenticNavActivity`) demonstrates a hands-free in-car voice assistant built as a two-module Gradle project:

- **`:app`** (`com.example.navigationapidemo`, Android Views): runs live turn-by-turn navigation, Navigation SDK `ToolExecutor` (7 built-in tools), `SpeechRecognizer`, `TextToSpeech`, `AudioManager` focus management, `Navigator.AudioGuidancePlaybackListener` yielding, and a `NavigationLayoutDelegate` (`AgenticNavigationLayoutDelegate`) that places the push-to-talk mic, companion reply card, and `stopNavigation` confirmation overlay alongside the Google logo / Re-center button and camera viewport. **Holds zero LLM API keys.**
- **`:server`** (Kotlin JVM targeting Java 17, Ktor Netty, official `com.google.genai:google-genai`): owns `GEMINI_API_KEY` and Gemini API calls, forwards raw Navigation SDK JSON schemas via `parametersJsonSchema`, enables Google Maps grounding alongside function calling, runs mock partner tools (`getTripDetails`, `messagePassenger`, `completeTrip`), and relays phone tool calls back to `:app` over JSON HTTP.

For protocol payloads and design details, see [AGENTIC_ARCHITECTURE.md](AGENTIC_ARCHITECTURE.md).

### Additional Prerequisites
- **JDK 17 or newer** installed (`:server` and `:app` both target JVM 17 bytecode).
- A **Google Maps API key with billing enabled** (configured in `secrets.properties` as `MAPS_API_KEY`).
- A **Gemini API key** from Google AI Studio (used **only** on `:server`, never in `:app`).
- A test device or emulator with a **working microphone** and an installed Android **speech recognition service** (for `SpeechRecognizer`).
- On first launch of `AgenticNavActivity`, **accept the Navigation SDK Terms & Conditions dialog** when prompted so `Navigator` can initialize.

### 1. Configure `secrets.properties`
In your gitignored `secrets.properties` file in `navigation-sample/`:

```properties
MAPS_API_KEY=YOUR_GOOGLE_MAPS_API_KEY
AGENT_SERVER_URL=http://10.0.2.2:8080
```

> **Never place `GEMINI_API_KEY` in `secrets.properties`, `local.properties`, or `local.defaults.properties`.**

### 2. Start `:server` Locally
Export your Gemini API key and launch the Ktor relay server:

```bash
export GEMINI_API_KEY="YOUR_GEMINI_API_KEY"
# Optional overrides:
# export GEMINI_MODEL="gemini-3.8-flash"       # default: gemini-3.8-flash
# export GEMINI_API_VERSION="v1"               # default: v1 (use v1beta if testing preview models that reject v1 grounding + tools)
# export ENABLE_MAPS_GROUNDING="true"          # default: true
# export HOST="127.0.0.1"                      # default: 127.0.0.1 (do not bind to a non-loopback address without auth, rate limiting, and HTTPS)
# export PORT="8080"                           # default: 8080
# export LOG_CONVERSATION_CONTENT="false"      # default: false (metadata-only INFO logs by default)

./gradlew :server:run
```

> **Session lifecycle:** Each voice or text question starts a fresh stateless turn session on `:server` (2-minute in-memory TTL for multi-round tool calls, with no cross-turn conversation memory).

Verify the server is healthy (never exposes keys):
```bash
curl -sS http://127.0.0.1:8080/health
```

### 3. Connect Android Emulator or Physical USB Phone
`:server` listens locally on **`http://127.0.0.1:8080`** by default (the terminal stays at `> :server:run` until you press `Ctrl+C`). Choose the client URL that matches your test device:

#### Option A — Android Emulator (default)
Keep the default `AGENT_SERVER_URL` (`http://10.0.2.2:8080`, used automatically when omitted from `secrets.properties`). Inside the Android Emulator, `127.0.0.1` refers to the emulator itself, while `10.0.2.2` forwards traffic to `127.0.0.1` on your host machine.

#### Option B — Physical Android Phone over USB
`10.0.2.2` only works inside an emulator. To test on a physical device connected via USB:
1. Connect your phone with **USB Debugging** enabled and confirm it appears in `adb devices`.
2. Forward port `8080` from the phone's loopback to your computer's `:server` (`127.0.0.1:8080`):
   ```bash
   adb reverse tcp:8080 tcp:8080
   adb reverse --list   # should print: host-.. tcp:8080 tcp:8080
   ```
   *(If you have multiple devices/emulators attached, target the phone with `adb -s <device-serial> reverse tcp:8080 tcp:8080`. Re-run `adb reverse` whenever you unplug/reconnect USB or reboot the phone.)*
3. Override `AGENT_SERVER_URL` in your gitignored **`secrets.properties`** in `navigation-sample/`:
   ```properties
   AGENT_SERVER_URL=http://127.0.0.1:8080
   ```
4. Rebuild and reinstall `:app` (`./gradlew :app:installAndLaunch`) so `BuildConfig.AGENT_SERVER_URL` picks up `http://127.0.0.1:8080`.
5. Open **`AgenticNavActivity`** and confirm the top status bar turns green (`Server online (...)`). Tap the status bar at any time to re-check `/health`.

- **Debug-only Cleartext HTTP:** `app/src/debug/res/xml/network_security_config.xml` permits cleartext HTTP **strictly** for `10.0.2.2`, `127.0.0.1`, and `localhost` in debug builds. Release builds omit this file and enforce HTTPS.

### 4. Try the Voice Assistant CUJs
1. Open **`AgenticNavActivity`** from the demo list (and accept the Navigation SDK Terms dialog on first run).
2. Confirm the top status bar reports the server is online.
3. Tap **`Start Demo Route`** to start a simulated single-stop `LatLng` route in Mountain View to **Googleplex** (using a `LatLng` waypoint ensures `waypointSide` populates even for testers outside the US).
4. Tap the microphone button (placed inside `AgenticNavigationLayoutDelegate` as a compact floating control in the end half in wide mode, or above `UiState.googleLogo` below the turn card in portrait mode) to exercise the voice assistant tools. Tap again while listening to submit what you said immediately, or tap a second time to cancel:
   - **CUJ 1 — Arrival, Gate & Drop-off Context:**
     - *"Where is the drop-off gate and what is the gate code?"* (combines `getLiveHeadingAndDistance`, `getTripDetails`, and Google Maps grounding)
     - *"I arrived, complete the delivery."* (checks remaining distance via `getLiveHeadingAndDistance`, then calls `completeTrip` once close; navigation guidance ends via arrival or an explicit stop request, and the demo screen resets once arrived or within 100 meters)
     - *"Stop navigation."* (calls `stopNavigation`, which displays an on-screen driver confirmation prompt with a fail-safe countdown before stopping guidance)
   - **CUJ 2 — Live Route, Traffic & Map Controls:**
     - *"Show me the traffic along my route."* (calls `getRouteTraffic` + `setMapViewport` with `OVERVIEW`)
     - *"Recenter the map on my vehicle."* (`setMapViewport` with `FOLLOW_ME`)
     - *"Mute navigation voice guidance."* / *"Unmute navigation voice guidance."* (`setGuidanceAudioMode` + baseline sync)
   - **CUJ 3 — Partner Actions, Disruptions & Guardrails:**
     - *"Message the passenger that I am 5 minutes away."* (`getTripProgress`, followed by `messagePassenger` once live ETA is reviewed)
     - *"Report a lane closure ahead."* (`reportDisruption` -> when `CONFIRMATION_REQUESTED`, responds along the lines of *"Reporting a lane closure. You can cancel it on screen."*)
     - *"How far is my stop and let Carlos know I am almost there."* (combined Navigation SDK + partner action)
     - *"What is the weather forecast for tomorrow?"* (concise one-sentence out-of-scope decline)

### 5. Scripted Testing via `adb` (Debug Builds Only)
While `AgenticNavActivity` is visible in a **debug** build, you can inject queries directly from your terminal (the receiver is gated by `android.Manifest.permission.DUMP` and omitted in release builds):

```bash
adb shell am broadcast \
  -a com.example.navigationapidemo.ACTION_ASK_AGENT \
  --es query "Where is the drop-off gate and what is the gate code?"
```

### 6. Running Offline Tests & Release Minified Build
All unit tests run offline with zero API keys:

```bash
# Server unit + Ktor route tests
./gradlew :server:test --console=plain --quiet

# Android unit tests (RemoteAgentClient + VoiceAssistantController + AgentTranscriptStore)
./gradlew :app:testDebugUnitTest --console=plain --quiet

# Minified release build (R8)
./gradlew :app:assembleRelease --console=plain --quiet
```

### 7. Google Maps Grounding, Attribution & Privacy

#### Toggle (`ENABLE_MAPS_GROUNDING`)
`:server` enables Grounding with Google Maps by default (`ENABLE_MAPS_GROUNDING=true`). To disable Google Maps grounding (for example, to run only Navigation SDK and partner function calling):

```bash
export ENABLE_MAPS_GROUNDING=false
./gradlew :server:run
```

*(Any value in `false`, `0`, `no`, `off` disables Maps grounding; all other values or unset keep it enabled. If a model/API-version combination rejects combining Maps grounding with function calling—for example, a preview model on `v1` that requires `GEMINI_API_VERSION=v1beta`—`:server` retries without Maps grounding and sets `mapsGroundingFallback: true` in the `DONE` response.)*

#### Server Behavior (`:server`)
- Attaches `ToolConfig.retrievalConfig(LatLng)` biased to the route's next stop alongside `includeServerSideToolInvocations = true`.
- Extracts Google Maps sources from `response.candidates() -> groundingMetadata().groundingChunks() -> maps()` (`title`, `uri`, `placeId`), `maps.placeAnswerSources().reviewSnippets()` (`title`, `googleMapsUri`), and as a fallback from `Part.toolResponse()` (`GOOGLE_MAPS`).
- Deduplicates sources by `uri` across all tool-calling rounds of a single turn and returns them in `groundingSources` (default `[]`) on every `DONE` response.
- Instructs Gemini in the system prompt that if the driver asks where place or destination information came from, it must state that the answer may include information from Google Maps and direct them to the **Sources** view on screen.

#### Android Companion UI & Attribution (`:app`)
- **In-memory-only session transcript & debug-only logging:** `AgentTranscriptStore` holds turns strictly in memory for the current navigation session and is never persisted to disk, `SharedPreferences`, or saved instance state (cleared when a new demo route starts or `AgenticNavActivity` is destroyed). `:app` only writes `agent_trace` to logcat in debug builds (`BuildConfig.DEBUG`), and `:server` logs metadata only (`sessionId`, outcome, tool names, source count, latency) at `INFO` unless `LOG_CONVERSATION_CONTENT=true` is explicitly set.
- **Companion reply card & 1-tap expandable transcript:** Displays the verbatim assistant reply inside `AgenticNavigationLayoutDelegate` (height-capped in the end half beside the side buttons in wide mode, or height-capped above the ETA/prompt card in portrait with `UiState.googleLogo` anchored directly above it) with 1-tap access to both an expandable **Sources** list directly below any grounded reply and an opaque full-screen **Session Transcript** page.
- **Active disclosure:** Whenever Maps-grounded content is shown (in both the compact card and the transcript view), `:app` displays:
  > *"AI-generated answers may include information from Google Maps. View sources below."*
- **Source rows & Google Maps branding:** Each grounded source displays the server-returned title alongside the non-localized `"Google Maps"` attribution string (`strings.xml` `translatable="false"`, single-line/no-wrap, Roboto/`sans-serif`, normal style, weight 400, 12sp, `#FFFFFF` on dark `#2D2E31` surface exceeding 4.5:1 contrast) and opens `source.uri` via `Intent(Intent.ACTION_VIEW, Uri.parse(uri))`.

#### Privacy & Data Flow
- Spoken audio is processed by the device's configured Android speech recognition service (`SpeechRecognizer`).
- The resulting recognized text—together with the route's next-stop coordinates/title (`nextStop`) and live tool results—is sent to your `:server` and forwarded to the Gemini API to generate the spoken response.

### 8. Production Hardening Reminders
- **Backend Authentication & Abuse Prevention:** This sample binds to `127.0.0.1` for local development only. Before deploying `:server` remotely or binding to a non-loopback `HOST`, add per-user authentication (e.g., OAuth/JWT), enforce per-client rate limiting, deploy behind HTTPS, and integrate **Firebase App Check** (strongly recommended for production apps using `reportDisruption` and backend LLM relays).
- **Multi-Instance Scaling:** This sample keeps turn state in an in-memory single-process `SessionStore` for local development; for multi-instance production backends, replace it with Redis or another shared low-latency session store.
- **Google Maps Grounding Attribution:** Before launching publicly with `ENABLE_MAPS_GROUNDING=true`, verify your production UI continues to satisfy the latest Google Maps Platform and Gemini API Grounding with Google Maps voice-interface, disclosure, and link attribution requirements.
- **Waypoint PII:** See [AGENTIC_ARCHITECTURE.md](AGENTIC_ARCHITECTURE.md) regarding `Waypoint.getTitle()` privacy considerations.

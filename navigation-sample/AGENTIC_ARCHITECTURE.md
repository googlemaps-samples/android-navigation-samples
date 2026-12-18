# Navigation SDK Agentic Capabilities Architecture (Experimental)

> **Experimental APIs:** The Navigation SDK agentic tools API (`com.google.android.libraries.navigation.agentic`) and `Navigator.AudioGuidancePlaybackListener` are **Experimental** in **Navigation SDK for Android v8.2.0** and may change in future releases.

This document describes the client-server architecture, JSON HTTP relay contract, and safety invariants implemented across `:app` and `:server` for the Navigation SDK Agentic Capabilities voice assistant sample.

---

## 1. End-to-End Relay Flow

`:app` owns live navigation state (`Navigator`, `ToolExecutor`) and voice I/O (`SpeechRecognizer`, `TextToSpeech`, `AudioManager`), while `:server` owns `GEMINI_API_KEY`, Gemini API calls, Google Maps grounding, and partner backend tools.

```mermaid
sequenceDiagram
    autonumber
    actor Driver
    participant App as ":app (AgenticNavActivity + RemoteAgentClient)"
    participant NavSDK as "NavSDK ToolExecutor (Main Thread)"
    participant Server as ":server (Ktor + AgentOrchestrator)"
    participant Gemini as "Gemini API (google-genai)"

    Driver->>App: Push-to-talk ("I arrived, complete the delivery")
    App->>NavSDK: getToolDescriptors()
    NavSDK-->>App: List of ToolDescriptor (may be empty if disabled)
    App->>Server: POST /api/chat/start (requestId, query, locale, timeZone, nextStop, clientTools)
    Server->>Gemini: generateContent(systemPrompt, userPrompt, clientTools + partnerTools, GoogleMaps + retrievalConfig)
    Gemini-->>Server: Raw Content [thoughtSignature, getTripDetails, getLiveHeadingAndDistance, completeTrip]

    Note over Server: Mixed round rule:<br/>1. Read-only server tool (getTripDetails) runs immediately.<br/>2. Side-effect server tool (completeTrip) is NOT executed in the mixed round.<br/>3. Raw SDK Content is stored verbatim in SessionStore.

    Server-->>App: 200 OK NEEDS_TOOL_RESULTS (sessionId, round=1, toolCalls=[getLiveHeadingAndDistance])
    App->>NavSDK: execute(GET_LIVE_HEADING_AND_DISTANCE, "{}")
    NavSDK-->>App: ToolResult (remainingMeters=40, waypointSide="RIGHT")
    App->>Server: POST /api/chat/tool-results (sessionId, round=1, results=[getLiveHeadingAndDistance])

    Note over Server: Held side-effect tool receives status=NOT_EXECUTED so Gemini<br/>reviews live navigation data first before re-issuing side effects.<br/>Assemble 1:1 FunctionResponse parts in original call order.

    Server->>Gemini: generateContent([userPrompt, verbatimModelContent, functionResponses])
    Gemini-->>Server: Server-only round: [completeTrip] (or refusal if still far away)
    Note over Server: Server-only round runs completeTrip immediately and continues looping.
    Server->>Gemini: generateContent([..., completeTrip response])
    Gemini-->>Server: Final spoken text + groundingMetadata
    Server-->>App: 200 OK DONE (answer, partnerActions, groundingSources, mapsGroundingFallback, trace)
    App->>Driver: Speak answer via TTS (yielding to NavSDK voice guidance)
```

---

## 2. JSON HTTP Relay Contract

All requests and responses use `application/json`. For local development, `:server` binds to `127.0.0.1` only.

### `GET /health` -> `200 OK`
```json
{
  "status": "ok",
  "model": "gemini-3.8-flash",
  "apiKeyConfigured": true
}
```
*(Never exposes API keys.)*

### `POST /api/chat/start`
Starts a fresh navigation turn so route/telemetry state is never stale. Accepts an optional `requestId` for idempotent retry and resumption on transient timeout or HTTP `502` errors.

Request:
```json
{
  "requestId": "c2f8c7a4-5d01-4a7e-a26d-02a9b5f9d321",
  "query": "Where is the drop-off gate and what is the gate code?",
  "locale": "en-US",
  "timeZone": "America/Los_Angeles",
  "nextStop": {
    "name": "Googleplex",
    "latitude": 37.422,
    "longitude": -122.08406
  },
  "clientTools": [
    {
      "name": "getLiveHeadingAndDistance",
      "description": "Queries live vehicle heading, remaining distance, and cardinal bearing to the waypoint.",
      "parameterSchemaJson": "{\"type\":\"object\",\"properties\":{}}"
    }
  ]
}
```

Paused response (`200 OK` when phone tools are needed):
```json
{
  "sessionId": "8d17f7c2-9f4e-4b3b-8e2c-5df940e7d4b1",
  "round": 1,
  "status": "NEEDS_TOOL_RESULTS",
  "toolCalls": [
    {
      "callId": "call-1",
      "name": "getLiveHeadingAndDistance",
      "args": {}
    }
  ],
  "partnerActions": []
}
```

### `POST /api/chat/tool-results`
Resumes a paused turn after `:app` executes the requested `ToolExecutor` calls.

Request:
```json
{
  "sessionId": "8d17f7c2-9f4e-4b3b-8e2c-5df940e7d4b1",
  "round": 1,
  "results": [
    {
      "callId": "call-1",
      "name": "getLiveHeadingAndDistance",
      "response": {
        "remainingMeters": 145,
        "waypointSide": "RIGHT"
      },
      "latencyMillis": 14,
      "errorCode": null
    }
  ]
}
```
When `ToolExecutor` fails with `ToolExecutionException` (or the driver declines/times out the `stopNavigation` confirmation card), `:app` sends:
```json
{
  "callId": "call-1",
  "name": "stopNavigation",
  "response": {
    "status": "NOT_CONFIRMED",
    "message": "Driver did not confirm stopping navigation. Navigation continues."
  },
  "latencyMillis": 8002,
  "errorCode": "NOT_CONFIRMED"
}
```

Completed response (`200 OK`):
```json
{
  "sessionId": "8d17f7c2-9f4e-4b3b-8e2c-5df940e7d4b1",
  "round": 1,
  "status": "DONE",
  "outcome": "ANSWERED",
  "answer": "The gate is 145 meters ahead on the right. Gate code is one two three four.",
  "partnerActions": [
    {
      "tool": "messagePassenger",
      "summary": "Sent to Carlos: Running 5 minutes late."
    }
  ],
  "groundingSources": [
    {
      "title": "Googleplex",
      "uri": "https://maps.google.com/?cid=...",
      "placeId": "places/ChIJ..."
    }
  ],
  "mapsGroundingFallback": false,
  "trace": {
    "query": "Where is the drop-off gate and what is the gate code?",
    "toolCalls": [
      {
        "round": 1,
        "tool": "getTripDetails",
        "owner": "SERVER",
        "args": {},
        "latencyMillis": 1
      },
      {
        "round": 1,
        "tool": "getLiveHeadingAndDistance",
        "owner": "CLIENT",
        "args": {},
        "latencyMillis": 14
      }
    ],
    "toolRounds": 1,
    "pendingToolCalls": 0,
    "outcome": "ANSWERED",
    "answer": "The gate is 145 meters ahead on the right. Gate code is one two three four.",
    "latencyMillis": 412
  }
}
```

`outcome` values: `ANSWERED`, `NO_ANSWER`, `UNFINISHED`, `FAILED`.

### Error Responses (`status: "ERROR"`)
```json
{
  "sessionId": "8d17f7c2-9f4e-4b3b-8e2c-5df940e7d4b1",
  "status": "ERROR",
  "errorCode": "SESSION_EXPIRED",
  "message": "Turn session expired. Please ask again."
}
```

| HTTP Status | `errorCode` | Trigger |
| :--- | :--- | :--- |
| `400` | `INVALID_REQUEST` | Malformed JSON, blank/oversized query, invalid/colliding `clientTools` or malformed `parameterSchemaJson`, mismatched `round`, or unexpected/missing `callId` |
| `404` | `SESSION_EXPIRED` | Unknown `sessionId` or session evicted after 2-minute TTL |
| `502` | `MODEL_ERROR` | Upstream Gemini API error (session preserved for safe 1x retry) |
| `503` | `API_KEY_MISSING` | `GEMINI_API_KEY` (and fallback `GOOGLE_API_KEY`) not configured on `:server` |

---

## 3. Key Design Invariants

### Raw `parametersJsonSchema` Passthrough & Request Validation
`AgentOrchestrator.startTurn` validates query/schema bounds, rejects blank, duplicate, or server-colliding tool names, and parses each `clientTool.parameterSchemaJson` upfront via `GeminiModelGateway.buildFunctionDeclaration` (returning HTTP `400 INVALID_REQUEST` instead of `500` on malformed schemas). Valid schemas pass straight to `FunctionDeclaration.builder().parametersJsonSchema(...)` with no custom flat-field converter, so future Navigation SDK tools—including nested object or array schemas—work with zero server redeploy.

### Gemini 3 `thoughtSignature` & Verbatim Raw `Content` Retention
`SessionState.history` retains the exact `com.google.genai.types.Content` instance returned by the SDK on every model turn. Never reconstruct model function-call turns from `name` and `args` alone, as doing so strips `Part.thoughtSignature()` bytes and causes Gemini 3 models to fail subsequent rounds with HTTP 400.

### 1:1 Call-to-Response Matching & Deferred Side Effects
- Every `FunctionCall` emitted by Gemini in a round (read-only server tools, phone `ToolExecutor` tools, and deferred side-effect server tools) receives **exactly one** matching `FunctionResponse` part in the following `user` `Content`, preserving original call order.
- When a round mixes phone tools with side-effect server tools (`messagePassenger`, `completeTrip`), `:server` runs read-only tools (`getTripDetails`) immediately and returns `status = "NOT_EXECUTED"` (`errorCode = "DEFERRED_FOR_LIVE_DATA"`) for the side-effect tools once phone results arrive. This ensures Gemini inspects live navigation data (such as remaining distance or ETA) before deciding whether to re-issue the side-effect tool in the following server-only round.
- If a round contains only server tools, `:server` runs them immediately and continues looping within the same HTTP request without pausing.

### Explicit Confirmation for Irreversible `stopNavigation`
- Prompt rules reserve `stopNavigation` exclusively for explicit driver requests to end navigation (never for arrival phrases like `"I arrived"`, which only trigger `completeTrip` once close).
- Before `:app` passes `stopNavigation` to `ToolExecutor.execute(...)`, `RemoteAgentClient` invokes `confirmStopNavigation`, which closes the transcript page if open and displays an on-screen confirmation overlay with an 8-second fail-safe countdown. If cancelled, dismissed, or timed out, `:app` returns `NOT_CONFIRMED` to `:server` without stopping navigation.
- A `completeTrip` partner action resets the demo screen back to **Start Demo Route** only once the driver has arrived (`hasArrivedCurrentRoute`) or is within 100 meters of the destination; otherwise turn-by-turn guidance continues and the card shows the partner action summary.

### Idempotent Retries, Bounded Timeouts & In-Memory TTL
- `GeminiModelGateway` configures `HttpOptions` with a `10_000 ms` per-request timeout and `HttpRetryOptions(attempts = 2)` so slow upstream calls fail fast instead of exhausting the client's 25-second read budget.
- `:server` caches responses per `requestId` on `/api/chat/start` (`round = 0`) and per `(sessionId, round)` on `/api/chat/tool-results` under a per-session lock, and preserves `resumableAfterRound` on `502 MODEL_ERROR`. `:app` performs one safe retry on `SocketTimeoutException` or HTTP `502` using the exact same `requestId` or `(sessionId, round)` without duplicating side effects.
- `HttpUrlConnectionTransport` uses `suspendCancellableCoroutine` to disconnect the underlying socket off the main thread immediately when a coroutine is cancelled.
- `MAX_TOOL_ROUNDS = 5` on `:server` (and `MAX_RELAY_ROUNDS = 6` on `:app`) guards against infinite tool loops and terminates cleanly with `outcome = UNFINISHED`.
- `SessionStore` holds active turns in a `ConcurrentHashMap` with a **2-minute TTL** and lazy eviction. For multi-instance production backends, replace `SessionStore` with Redis or another shared low-latency store.

### Graceful Degradation When Navigation Tools Are Unavailable
When `ToolExecutor.getInstance().toolDescriptors` returns an empty list (for example, if Navigation SDK agentic tools are temporarily disabled via remote kill switch):
1. `:app` still sends the turn to `:server` with `clientTools = []`.
2. `:server` runs Gemini with partner tools (`PartnerTools.descriptors`) and Google Maps grounding while adding a system-prompt notice that live navigation tools are temporarily unavailable, so the assistant can still answer partner/destination questions without guessing ETAs or route data.

### Privacy, Grounding Attribution, & Security
- **Privacy-Safe Default Logging:** `:server` logs metadata only (`sessionId`, `outcome`, `toolRounds`, tool names, `groundingSources` count, `errorType`, latency) at `INFO` by default; full `agent_trace` query/argument/answer JSON and source titles/URIs are only logged when `LOG_CONVERSATION_CONTENT=true` is explicitly enabled. On `:app`, default `agent_trace` logcat output is gated on `BuildConfig.DEBUG`.
- **Voice & Text Data Flow:** Speech audio is sent to the device's configured Android speech recognition service (`SpeechRecognizer`); recognized text, `nextStop` context, and tool results are sent to `:server` and forwarded to the Gemini API.
- **`Waypoint.getTitle()` PII Notice:** `RemoteAgentClient.nextStopFromNavigator` forwards `Waypoint.getTitle()` as `nextStop.name` to `:server` to assist Google Maps grounding (e.g., store entrances or landmarks). Production apps must avoid storing passenger PII (full names, phone numbers, apartment codes) inside `Waypoint.title`.
- **Google Maps Grounding Attribution:** When `ENABLE_MAPS_GROUNDING=true`, `:server` attaches `Tool.googleMaps`, biases retrieval to `nextStop` via `ToolConfig.retrievalConfig(LatLng)`, extracts Maps chunks (`title`, `uri`, `placeId`), `placeAnswerSources.reviewSnippets` (`title`, `googleMapsUri`), and fallback `Part.toolResponse()` (`GOOGLE_MAPS`), deduplicates by `uri` across rounds, and returns `groundingSources` (plus `mapsGroundingFallback` if combined grounding fell back) in every `DONE` response. `:app` keeps an in-memory-only session transcript (never persisted; shown on an opaque full-screen page that automatically closes if `stopNavigation` confirmation appears), anchors `googleLogo` / Re-center directly above the prompt or ETA card when the reply card is hidden (and directly above the height-capped reply card when shown) inside `AgenticNavigationLayoutDelegate` (`NavigationLayoutDelegate` — keeping `viewport` and side buttons anchored above the card so Re-center never shifts them, floating the compact mic row above `googleLogo` in portrait, and capping the reply card height beside full-height side buttons in wide mode so the end-half `viewport` stays unobstructed alongside the stop-navigation confirmation overlay), displays the active Google Maps disclosure whenever grounded content is shown, and renders each clickable source (`Intent.ACTION_VIEW`) with compliant non-localized `"Google Maps"` attribution within 1 tap.
- **No LLM Keys in `:app`:** Only `:server` holds `GEMINI_API_KEY`. Debug builds allow cleartext HTTP exclusively to `10.0.2.2`, `127.0.0.1`, and `localhost`; release builds require HTTPS.

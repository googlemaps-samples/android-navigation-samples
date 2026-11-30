# Agentic Navigation SDK Reference Copilot Architecture

This document describes the client-server architecture, JSON HTTP relay contract, and safety invariants implemented across `:app` and `:server` for **Navigation SDK for Android v8.2.0**.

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

    Driver->>App: Push-to-talk ("I arrived, complete delivery")
    App->>NavSDK: getToolDescriptors()
    NavSDK-->>App: List of ToolDescriptor (kill-switch check)
    App->>Server: POST /api/chat/start (query, locale, timeZone, nextStop, clientTools)
    Server->>Gemini: generateContent(systemPrompt, userPrompt, clientTools + partnerTools, GoogleMaps)
    Gemini-->>Server: Raw Content [thoughtSignature, getTripDetails, stopNavigation, completeTrip]

    Note over Server: Mixed round rule:<br/>1. Read-only server tool (getTripDetails) runs immediately.<br/>2. Side-effect server tool (completeTrip) is HELD.<br/>3. Raw SDK Content is stored verbatim in SessionStore.

    Server-->>App: 200 OK NEEDS_TOOL_RESULTS (sessionId, round=1, toolCalls=[stopNavigation])
    App->>NavSDK: execute(STOP_NAVIGATION, "{}")
    NavSDK-->>App: ToolResult (or ToolExecutionException)
    App->>Server: POST /api/chat/tool-results (sessionId, round=1, results=[stopNavigation])

    Note over Server: On stopNavigation success -> execute held completeTrip.<br/>On stopNavigation failure -> SKIP completeTrip with error FunctionResponse.<br/>Assemble 1:1 FunctionResponse parts in original call order.

    Server->>Gemini: generateContent([userPrompt, verbatimModelContent, functionResponses])
    Gemini-->>Server: Final spoken text + groundingMetadata
    Server-->>App: 200 OK DONE (answer, partnerActions, groundingSources, trace)
    App->>Driver: Speak answer via TTS (yielding to NavSDK voice guidance)
```

---

## 2. JSON HTTP Relay Contract

All requests and responses use `application/json`. When `AGENT_SERVER_SECRET` is configured (non-blank) on `:server`, every `/api/chat/*` request must include `X-Sample-Auth: <secret>`, verified via constant-time `MessageDigest.isEqual`.

### `GET /health` -> `200 OK`
```json
{
  "status": "ok",
  "model": "gemini-2.5-flash",
  "apiKeyConfigured": true,
  "authRequired": false
}
```
*(Never exposes API keys or auth secrets.)*

### `POST /api/chat/start`
Starts a fresh navigation turn so route/telemetry state is never stale.

Request:
```json
{
  "query": "Where is the drop-off gate and what is the gate code?",
  "locale": "en-US",
  "timeZone": "America/Los_Angeles",
  "nextStop": {
    "name": "Tartine Bakery",
    "latitude": 37.76145,
    "longitude": -122.42411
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
When `ToolExecutor` fails with `ToolExecutionException`, `:app` sends:
```json
{
  "callId": "call-1",
  "name": "stopNavigation",
  "response": {
    "errorCode": "NAVIGATION_NOT_ACTIVE",
    "message": "Navigation is not active"
  },
  "latencyMillis": 5,
  "errorCode": "NAVIGATION_NOT_ACTIVE"
}
```

Completed response (`200 OK`):
```json
{
  "sessionId": "8d17f7c2-9f4e-4b3b-8e2c-5df940e7d4b1",
  "round": 1,
  "status": "DONE",
  "outcome": "ANSWERED",
  "answer": "The gate is 145 meters ahead on the right. Gate code is 1234.",
  "partnerActions": [
    {
      "tool": "messagePassenger",
      "summary": "Sent to Carlos: Running 5 minutes late."
    }
  ],
  "groundingSources": [
    {
      "title": "Tartine Bakery",
      "uri": "https://maps.google.com/?cid=...",
      "placeId": "places/ChIJ..."
    }
  ],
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
    "answer": "The gate is 145 meters ahead on the right. Gate code is 1234.",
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
| `400` | `INVALID_REQUEST` | Malformed JSON, blank query, mismatched `round`, or unexpected/missing `callId` |
| `401` | `UNAUTHORIZED` | Missing or invalid `X-Sample-Auth` when `AGENT_SERVER_SECRET` is set |
| `404` | `SESSION_EXPIRED` | Unknown `sessionId` or session evicted after 2-minute TTL |
| `502` | `MODEL_ERROR` | Upstream Gemini API error |
| `503` | `API_KEY_MISSING` | `GEMINI_API_KEY` (and fallback `GOOGLE_API_KEY`) not configured on `:server` |

---

## 3. Key Design Invariants

### Raw `parametersJsonSchema` Passthrough
`GeminiModelGateway.buildFunctionDeclaration` parses each uploaded `clientTool.parameterSchemaJson` into plain JSON objects (`Map`/`List`/primitives) and passes it straight to `FunctionDeclaration.builder().parametersJsonSchema(...)`. There is no custom flat-field schema converter, so future NavSDK tools—including tools with nested object or array schemas—work with zero server redeploy.

### Gemini 3 `thoughtSignature` & Verbatim Raw `Content` Retention
`SessionState.history` retains the exact `com.google.genai.types.Content` instance returned by the SDK on every model turn. Never reconstruct model function-call turns from `name` and `args` alone, as doing so strips `Part.thoughtSignature()` bytes and causes Gemini 3 models to fail subsequent rounds with HTTP 400.

### 1:1 Call-to-Response Matching & Side-Effect Ordering
- Every `FunctionCall` emitted by Gemini in a round (read-only server tools, phone `ToolExecutor` tools, and held side-effect server tools) receives **exactly one** matching `FunctionResponse` part in the following `user` `Content`, preserving original call order.
- When a round contains both phone tools and side-effect server tools (`messagePassenger`, `completeTrip`), `:server` runs read-only tools (`getTripDetails`) immediately but **holds** side-effect tools until `/api/chat/tool-results` arrives.
- If `stopNavigation` fails (non-null `errorCode`), `:server` skips `completeTrip` and returns a `FunctionResponse` explaining why it was skipped, preventing inconsistent dispatch state.
- If a round contains only server tools, `:server` runs them immediately and continues looping within the same HTTP request without pausing.

### Idempotent Retries, Loop Guard & In-Memory TTL
- `:server` caches the response produced for each `(sessionId, round)` inside `SessionState.roundResponseCache` under a per-session lock. If `:app` hits a read timeout on `/api/chat/tool-results` and retries with the same `(sessionId, round)`, `:server` returns the cached response without duplicating `messagePassenger`/`completeTrip` side effects or invoking Gemini twice.
- `MAX_TOOL_ROUNDS = 5` on `:server` (and `MAX_RELAY_ROUNDS = 6` on `:app`) guards against infinite tool loops and terminates cleanly with `outcome = UNFINISHED`.
- `SessionStore` holds active turns in a `ConcurrentHashMap` with a **2-minute TTL** and lazy eviction. Because session state is in-process for local development, production multi-instance backends should replace `SessionStore` with Redis or another shared low-latency store.

### Kill-Switch Fallback
When the Navigation SDK remote kill switch disables agentic tools, `ToolExecutor.getInstance().toolDescriptors` returns an empty list:
1. `:app` (`RemoteAgentClient`) fast-fails locally without calling `:server`.
2. `:server` (`AgentOrchestrator`) also enforces an empty `clientTools` guard and returns `DONE` (`NO_ANSWER`) without asking Gemini to guess navigation data.

### Privacy, Grounding Attribution, & Security
- **`Waypoint.getTitle()` PII Notice:** `RemoteAgentClient.nextStopFromNavigator` forwards `Waypoint.getTitle()` as `nextStop.name` to `:server` to assist Google Maps grounding (e.g., store entrances or landmarks). Production apps must avoid storing passenger PII (full names, phone numbers, apartment codes) inside `Waypoint.title`.
- **Google Maps Grounding Attribution:** When `ENABLE_MAPS_GROUNDING=true`, `:server` attaches `Tool.googleMaps`, extracts Maps chunks (`title`, `uri`, `placeId`) and `placeAnswerSources.reviewSnippets` (`title`, `googleMapsUri`), deduplicates by `uri` across rounds, and returns `groundingSources` in every `DONE` response. `:app` keeps an in-memory-only session transcript (never persisted), displays the active Google Maps disclosure whenever grounded content is shown, and renders each clickable source (`Intent.ACTION_VIEW`) with compliant non-localized `"Google Maps"` attribution within 1 tap. Verify Google Maps Platform and Gemini API attribution/display requirements before launching publicly.
- **No LLM Keys in `:app`:** Only `:server` holds `GEMINI_API_KEY`. Debug builds allow cleartext HTTP exclusively to `10.0.2.2`, `127.0.0.1`, and `localhost`; release builds require HTTPS.


/*
 * Copyright 2026 Google LLC
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.example.navigationapidemo.server

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** Shared JSON codec for the HTTP relay protocol and structured trace logging. */
val ProtocolJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

@Serializable
data class HealthResponse(
    val status: String = "ok",
    val model: String,
    val apiKeyConfigured: Boolean,
)

@Serializable
data class NextStopContext(
    val name: String? = null,
    val latitude: Double,
    val longitude: Double,
) {
    /** Returns true when coordinates are finite WGS84 degrees (`lat` in `[-90, 90]`, `lng` in `[-180, 180]`). */
    fun hasValidCoordinates(): Boolean =
        latitude.isFinite() &&
            longitude.isFinite() &&
            latitude in -90.0..90.0 &&
            longitude in -180.0..180.0
}

@Serializable
data class ClientToolDescriptor(
    val name: String,
    val description: String,
    val parameterSchemaJson: String,
)

@Serializable
data class ChatStartRequest(
    val requestId: String? = null,
    val query: String,
    val locale: String = "en-US",
    val timeZone: String = "UTC",
    val nextStop: NextStopContext? = null,
    val clientTools: List<ClientToolDescriptor> = emptyList(),
)

@Serializable
data class ToolCallRequest(
    val callId: String,
    val name: String,
    val args: JsonObject = JsonObject(emptyMap()),
)

@Serializable
data class ClientToolResult(
    val callId: String,
    val name: String,
    val response: JsonObject,
    val latencyMillis: Long = 0L,
    val errorCode: String? = null,
)

@Serializable
data class ChatToolResultsRequest(
    val sessionId: String,
    val round: Int,
    val results: List<ClientToolResult>,
)

@Serializable
enum class TurnOutcome {
    ANSWERED,
    NO_ANSWER,
    UNFINISHED,
    FAILED,
}

@Serializable
enum class ToolOwner {
    SERVER,
    CLIENT,
}

@Serializable
data class PartnerAction(
    val tool: String,
    val summary: String,
)

@Serializable
data class GroundingSource(
    val title: String,
    val uri: String,
    val placeId: String? = null,
)

@Serializable
data class ToolCallTrace(
    val round: Int,
    val tool: String,
    val owner: ToolOwner,
    val args: JsonObject = JsonObject(emptyMap()),
    val errorCode: String? = null,
    val latencyMillis: Long = 0L,
)

@Serializable
data class AgentTrace(
    val query: String,
    val toolCalls: List<ToolCallTrace> = emptyList(),
    val toolRounds: Int = 0,
    val pendingToolCalls: Int = 0,
    val outcome: TurnOutcome,
    val answer: String? = null,
    val errorType: String? = null,
    val latencyMillis: Long = 0L,
)

@Serializable
data class ChatTurnResponse(
    val sessionId: String? = null,
    val round: Int? = null,
    val status: String,
    val toolCalls: List<ToolCallRequest>? = null,
    val outcome: TurnOutcome? = null,
    val answer: String? = null,
    val partnerActions: List<PartnerAction>? = null,
    val groundingSources: List<GroundingSource> = emptyList(),
    val mapsGroundingFallback: Boolean = false,
    val trace: AgentTrace? = null,
    val errorCode: String? = null,
    val message: String? = null,
)

object TurnStatus {
    const val NEEDS_TOOL_RESULTS = "NEEDS_TOOL_RESULTS"
    const val DONE = "DONE"
    const val ERROR = "ERROR"
}

object ServerErrorCode {
    const val SESSION_EXPIRED = "SESSION_EXPIRED"
    const val INVALID_REQUEST = "INVALID_REQUEST"
    const val MODEL_ERROR = "MODEL_ERROR"
    const val API_KEY_MISSING = "API_KEY_MISSING"
}


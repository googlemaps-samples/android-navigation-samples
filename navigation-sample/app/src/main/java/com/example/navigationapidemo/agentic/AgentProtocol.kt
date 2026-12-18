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

package com.example.navigationapidemo.agentic

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** Shared JSON serializer for client <-> :server HTTP relay payloads. */
val AgentProtocolJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
    coerceInputValues = true
}

@Serializable
data class AgentHealthStatus(
    val status: String = "",
    val model: String = "",
    val apiKeyConfigured: Boolean = false,
)

@Serializable
data class NextStopPayload(
    val name: String? = null,
    val latitude: Double,
    val longitude: Double,
)

@Serializable
data class ClientToolPayload(
    val name: String,
    val description: String,
    val parameterSchemaJson: String,
)

@Serializable
data class ChatStartPayload(
    val requestId: String? = null,
    val query: String,
    val locale: String,
    val timeZone: String,
    val nextStop: NextStopPayload? = null,
    val clientTools: List<ClientToolPayload>,
)

@Serializable
data class ToolCallPayload(
    val callId: String,
    val name: String,
    val args: JsonObject = JsonObject(emptyMap()),
)

@Serializable
data class ClientToolResultPayload(
    val callId: String,
    val name: String,
    val response: JsonObject,
    val latencyMillis: Long = 0L,
    val errorCode: String? = null,
)

@Serializable
data class ChatToolResultsPayload(
    val sessionId: String,
    val round: Int,
    val results: List<ClientToolResultPayload>,
)

@Serializable
data class PartnerActionPayload(
    val tool: String,
    val summary: String,
)

@Serializable
data class GroundingSourcePayload(
    val title: String,
    val uri: String,
    val placeId: String? = null,
)

@Serializable
data class ChatTurnPayload(
    val sessionId: String? = null,
    val round: Int? = null,
    val status: String = "",
    val toolCalls: List<ToolCallPayload>? = null,
    val outcome: String? = null,
    val answer: String? = null,
    val partnerActions: List<PartnerActionPayload>? = null,
    val groundingSources: List<GroundingSourcePayload> = emptyList(),
    val mapsGroundingFallback: Boolean = false,
    val trace: JsonObject? = null,
    val errorCode: String? = null,
    val message: String? = null,
)


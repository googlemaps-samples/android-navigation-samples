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

import com.google.genai.types.Content
import com.google.genai.types.FunctionCall
import com.google.genai.types.Part
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class ServerRoutesTest {

    private val toolList =
        listOf(
            ClientToolDescriptor(
                name = "getLiveHeadingAndDistance",
                description = "Gets live distance.",
                parameterSchemaJson = """{"type":"object","properties":{}}""",
            )
        )

    @Test
    fun healthEndpointReturnsStatusAndNeverExposesSecrets() = testApplication {
        val config =
            ServerConfig(
                geminiApiKey = "super-secret-api-key",
                model = "gemini-2.5-flash",
            )
        application {
            agentServerModule(config, AgentOrchestrator(config, null))
        }

        val response = client.get("/health")
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("nosniff", response.headers["X-Content-Type-Options"])
        assertEquals("no-store", response.headers[HttpHeaders.CacheControl])

        val body = response.bodyAsText()
        assertFalse(body.contains("super-secret-api-key"))
        val health = ProtocolJson.decodeFromString<HealthResponse>(body)
        assertEquals("ok", health.status)
        assertEquals("gemini-2.5-flash", health.model)
        assertTrue(health.apiKeyConfigured)
    }

    @Test
    fun chatStartReturnsDoneWithEmptyGroundingSourcesArrayWhenUngrounded() = testApplication {
        val config = ServerConfig(geminiApiKey = "key")
        val gateway =
            object : ModelGateway {
                override fun generate(request: ModelTurnRequest): ModelTurnResponse =
                    ModelTurnResponse(
                        rawModelContent = Content.builder().role("model").parts(listOf(Part.fromText("Hello."))).build(),
                        functionCalls = emptyList(),
                        text = "Hello.",
                        groundingSources = emptyList(),
                    )
            }
        application {
            agentServerModule(config, AgentOrchestrator(config, gateway))
        }

        val payload = ProtocolJson.encodeToString(ChatStartRequest(query = "Hi", clientTools = toolList))
        val okResp =
            client.post("/api/chat/start") {
                contentType(ContentType.Application.Json)
                setBody(payload)
            }
        assertEquals(HttpStatusCode.OK, okResp.status)
        val okBodyText = okResp.bodyAsText()
        assertTrue(okBodyText.contains("\"groundingSources\":[]"))
        val okBody = ProtocolJson.decodeFromString<ChatTurnResponse>(okBodyText)
        assertEquals(TurnStatus.DONE, okBody.status)
        assertEquals("Hello.", okBody.answer)
        assertTrue(okBody.groundingSources.isEmpty())
    }

    @Test
    fun errorStatusMappingForMissingKeyModelErrorMalformedJsonAndExpiredSession() = testApplication {
        // 503 API_KEY_MISSING
        val noKeyConfig = ServerConfig(geminiApiKey = null)
        application {
            agentServerModule(noKeyConfig, AgentOrchestrator(noKeyConfig, null))
        }

        val missingKeyResp =
            client.post("/api/chat/start") {
                contentType(ContentType.Application.Json)
                setBody(ProtocolJson.encodeToString(ChatStartRequest(query = "ETA?", clientTools = toolList)))
            }
        assertEquals(HttpStatusCode.ServiceUnavailable, missingKeyResp.status)
        assertEquals(
            ServerErrorCode.API_KEY_MISSING,
            ProtocolJson.decodeFromString<ChatTurnResponse>(missingKeyResp.bodyAsText()).errorCode,
        )

        // 400 INVALID_REQUEST on malformed JSON
        val badJsonResp =
            client.post("/api/chat/start") {
                contentType(ContentType.Application.Json)
                setBody("{not valid json")
            }
        assertEquals(HttpStatusCode.BadRequest, badJsonResp.status)
        assertEquals(
            ServerErrorCode.INVALID_REQUEST,
            ProtocolJson.decodeFromString<ChatTurnResponse>(badJsonResp.bodyAsText()).errorCode,
        )

        // 404 SESSION_EXPIRED on unknown session
        val expiredResp =
            client.post("/api/chat/tool-results") {
                contentType(ContentType.Application.Json)
                setBody(
                    ProtocolJson.encodeToString(
                        ChatToolResultsRequest(
                            sessionId = "does-not-exist",
                            round = 1,
                            results = emptyList(),
                        )
                    )
                )
            }
        assertEquals(HttpStatusCode.NotFound, expiredResp.status)
        assertEquals(
            ServerErrorCode.SESSION_EXPIRED,
            ProtocolJson.decodeFromString<ChatTurnResponse>(expiredResp.bodyAsText()).errorCode,
        )
    }

    @Test
    fun upstreamModelFailureReturns502ModelError() = testApplication {
        val config = ServerConfig(geminiApiKey = "key")
        val failingGateway =
            object : ModelGateway {
                override fun generate(request: ModelTurnRequest): ModelTurnResponse {
                    throw ModelGatewayException("Upstream 500", RuntimeException("boom"))
                }
            }
        application {
            agentServerModule(config, AgentOrchestrator(config, failingGateway))
        }

        val resp =
            client.post("/api/chat/start") {
                contentType(ContentType.Application.Json)
                setBody(ProtocolJson.encodeToString(ChatStartRequest(query = "Traffic?", clientTools = toolList)))
            }
        assertEquals(HttpStatusCode.BadGateway, resp.status)
        val parsed = ProtocolJson.decodeFromString<ChatTurnResponse>(resp.bodyAsText())
        assertEquals(TurnStatus.ERROR, parsed.status)
        assertEquals(ServerErrorCode.MODEL_ERROR, parsed.errorCode)
    }

    @Test
    fun fullTwoHopHttpRelayRoundTripAndInvalidRoundValidation() = testApplication {
        val config = ServerConfig(geminiApiKey = "key")
        var step = 0
        val gateway =
            object : ModelGateway {
                override fun generate(request: ModelTurnRequest): ModelTurnResponse {
                    return if (step++ == 0) {
                        val fc = FunctionCall.builder().id("c-1").name("getLiveHeadingAndDistance").args(emptyMap()).build()
                        ModelTurnResponse(
                            rawModelContent = Content.builder().role("model").parts(listOf(Part.builder().functionCall(fc).build())).build(),
                            functionCalls = listOf(ExtractedFunctionCall("c-1", "c-1", "getLiveHeadingAndDistance", JsonObject(emptyMap()))),
                            text = null,
                            groundingSources = emptyList(),
                        )
                    } else {
                        ModelTurnResponse(
                            rawModelContent = Content.builder().role("model").parts(listOf(Part.fromText("145 meters ahead on the right."))).build(),
                            functionCalls = emptyList(),
                            text = "145 meters ahead on the right.",
                            groundingSources =
                                listOf(
                                    GroundingSource(
                                        title = "Tartine Bakery",
                                        uri = "https://maps.google.com/?cid=1",
                                        placeId = "places/ChIJ1",
                                    )
                                ),
                        )
                    }
                }
            }
        application {
            agentServerModule(config, AgentOrchestrator(config, gateway))
        }

        val startResp =
            client.post("/api/chat/start") {
                contentType(ContentType.Application.Json)
                setBody(ProtocolJson.encodeToString(ChatStartRequest(query = "Where is the gate?", clientTools = toolList)))
            }
        assertEquals(HttpStatusCode.OK, startResp.status)
        val paused = ProtocolJson.decodeFromString<ChatTurnResponse>(startResp.bodyAsText())
        assertEquals(TurnStatus.NEEDS_TOOL_RESULTS, paused.status)
        assertEquals(1, paused.round)

        // Mismatched round -> 400 INVALID_REQUEST
        val wrongRoundResp =
            client.post("/api/chat/tool-results") {
                contentType(ContentType.Application.Json)
                setBody(
                    ProtocolJson.encodeToString(
                        ChatToolResultsRequest(
                            sessionId = paused.sessionId!!,
                            round = 99,
                            results =
                                listOf(
                                    ClientToolResult("c-1", "getLiveHeadingAndDistance", JsonObject(emptyMap()))
                                ),
                        )
                    )
                )
            }
        assertEquals(HttpStatusCode.BadRequest, wrongRoundResp.status)
        assertEquals(
            ServerErrorCode.INVALID_REQUEST,
            ProtocolJson.decodeFromString<ChatTurnResponse>(wrongRoundResp.bodyAsText()).errorCode,
        )

        // Valid tool results -> 200 DONE
        val validToolResults =
            ProtocolJson.encodeToString(
                ChatToolResultsRequest(
                    sessionId = paused.sessionId!!,
                    round = 1,
                    results =
                        listOf(
                            ClientToolResult(
                                callId = "c-1",
                                name = "getLiveHeadingAndDistance",
                                response =
                                    buildJsonObject {
                                        put("remainingMeters", 145)
                                        put("waypointSide", "RIGHT")
                                    },
                                latencyMillis = 14,
                            )
                        ),
                )
            )
        val doneResp =
            client.post("/api/chat/tool-results") {
                contentType(ContentType.Application.Json)
                setBody(validToolResults)
            }
        assertEquals(HttpStatusCode.OK, doneResp.status)
        val doneBodyText = doneResp.bodyAsText()
        assertTrue(doneBodyText.contains("\"groundingSources\""))
        assertTrue(doneBodyText.contains("\"placeId\":\"places/ChIJ1\""))
        val done = ProtocolJson.decodeFromString<ChatTurnResponse>(doneBodyText)
        assertEquals(TurnStatus.DONE, done.status)
        assertEquals(TurnOutcome.ANSWERED, done.outcome)
        assertEquals("145 meters ahead on the right.", done.answer)
        assertEquals(
            listOf(
                GroundingSource(
                    title = "Tartine Bakery",
                    uri = "https://maps.google.com/?cid=1",
                    placeId = "places/ChIJ1",
                )
            ),
            done.groundingSources,
        )
    }

    @Test
    fun malformedClientSchemaOrPartnerToolCollisionReturns400InvalidRequest() = testApplication {
        val config = ServerConfig(geminiApiKey = "key")
        val gateway =
            object : ModelGateway {
                override fun generate(request: ModelTurnRequest): ModelTurnResponse =
                    error("Should fail validation before calling model")
            }
        application {
            agentServerModule(config, AgentOrchestrator(config, gateway))
        }

        val badSchemaResp =
            client.post("/api/chat/start") {
                contentType(ContentType.Application.Json)
                setBody(
                    ProtocolJson.encodeToString(
                        ChatStartRequest(
                            query = "Where am I?",
                            clientTools =
                                listOf(
                                    ClientToolDescriptor(
                                        name = "badTool",
                                        description = "desc",
                                        parameterSchemaJson = "{bad json",
                                    )
                                ),
                        )
                    )
                )
            }
        assertEquals(HttpStatusCode.BadRequest, badSchemaResp.status)
        assertEquals(
            ServerErrorCode.INVALID_REQUEST,
            ProtocolJson.decodeFromString<ChatTurnResponse>(badSchemaResp.bodyAsText()).errorCode,
        )

        val collisionResp =
            client.post("/api/chat/start") {
                contentType(ContentType.Application.Json)
                setBody(
                    ProtocolJson.encodeToString(
                        ChatStartRequest(
                            query = "Where am I?",
                            clientTools =
                                listOf(
                                    ClientToolDescriptor(
                                        name = PartnerTools.COMPLETE_TRIP,
                                        description = "collides with partner tool",
                                        parameterSchemaJson = """{"type":"object","properties":{}}""",
                                    )
                                ),
                        )
                    )
                )
            }
        assertEquals(HttpStatusCode.BadRequest, collisionResp.status)
        assertEquals(
            ServerErrorCode.INVALID_REQUEST,
            ProtocolJson.decodeFromString<ChatTurnResponse>(collisionResp.bodyAsText()).errorCode,
        )
    }
}


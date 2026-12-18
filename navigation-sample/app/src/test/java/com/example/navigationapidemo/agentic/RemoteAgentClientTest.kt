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

import com.google.android.libraries.navigation.agentic.ToolErrorCode
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteAgentClientTest {

    private val sampleDescriptors =
        listOf(
            NavToolDescriptor(
                rawName = "getLiveHeadingAndDistance",
                description = "Gets live distance and side.",
                parameterSchemaJson = """{"type":"object","properties":{}}""",
            ),
            NavToolDescriptor(
                rawName = "setGuidanceAudioMode",
                description = "Sets guidance audio mode and volume.",
                parameterSchemaJson =
                    """{"type":"object","properties":{"mode":{"type":"string"},"volume":{"type":"string"}}}""",
            ),
        )

    @Test
    fun emptyDescriptorsDegradeGracefullyAndStillCallServerWithEmptyClientTools() = runTest {
        val startPayloads = mutableListOf<ChatStartPayload>()
        val transport =
            object : HttpTransport {
                override suspend fun get(url: String, headers: Map<String, String>): HttpResponseData =
                    HttpResponseData(200, "")

                override suspend fun postJson(
                    url: String,
                    headers: Map<String, String>,
                    jsonBody: String,
                ): HttpResponseData {
                    startPayloads.add(AgentProtocolJson.decodeFromString<ChatStartPayload>(jsonBody))
                    return HttpResponseData(
                        200,
                        AgentProtocolJson.encodeToString(
                            ChatTurnPayload(
                                sessionId = "s-degraded",
                                round = 0,
                                status = RemoteAgentClient.STATUS_DONE,
                                outcome = "ANSWERED",
                                answer = "The gate code is one two three four.",
                            )
                        ),
                    )
                }
            }
        val bridge = FakeNavToolBridge(descriptors = emptyList())
        val client =
            RemoteAgentClient(
                serverBaseUrl = "http://10.0.2.2:8080",
                toolBridge = bridge,
                httpTransport = transport,
                requestIdProvider = { "req-degraded-1" },
                logSink = {},
            )

        val answer = client.ask("What is the gate code?")

        assertEquals("The gate code is one two three four.", answer)
        assertEquals(1, startPayloads.size)
        assertEquals("req-degraded-1", startPayloads[0].requestId)
        assertTrue(startPayloads[0].clientTools.isEmpty())
    }

    @Test
    fun stopNavigationRequiresExplicitDriverConfirmationBeforeExecuting() = runTest {
        // Case 1: Driver cancels / confirmation times out -> NOT_CONFIRMED returned, bridge never called.
        val declinedResults = mutableListOf<ChatToolResultsPayload>()
        var stopNotifiedWhenDeclined = false
        val declinedBridge =
            FakeNavToolBridge(
                descriptors = sampleDescriptors,
                outcomes = mapOf("stopNavigation" to NavToolOutcome.Success("""{"stopped":true}""")),
            )
        val declinedClient =
            RemoteAgentClient(
                serverBaseUrl = "http://10.0.2.2:8080",
                toolBridge = declinedBridge,
                httpTransport =
                    object : HttpTransport {
                        override suspend fun get(url: String, headers: Map<String, String>) =
                            HttpResponseData(200, "")

                        override suspend fun postJson(
                            url: String,
                            headers: Map<String, String>,
                            jsonBody: String,
                        ): HttpResponseData {
                            return if (url.endsWith("/api/chat/start")) {
                                HttpResponseData(
                                    200,
                                    AgentProtocolJson.encodeToString(
                                        ChatTurnPayload(
                                            sessionId = "s-stop-1",
                                            round = 1,
                                            status = RemoteAgentClient.STATUS_NEEDS_TOOL_RESULTS,
                                            toolCalls = listOf(ToolCallPayload("c-stop", "stopNavigation")),
                                        )
                                    ),
                                )
                            } else {
                                declinedResults.add(AgentProtocolJson.decodeFromString(jsonBody))
                                HttpResponseData(
                                    200,
                                    AgentProtocolJson.encodeToString(
                                        ChatTurnPayload(
                                            sessionId = "s-stop-1",
                                            round = 1,
                                            status = RemoteAgentClient.STATUS_DONE,
                                            outcome = "ANSWERED",
                                            answer = "Okay, continuing navigation.",
                                        )
                                    ),
                                )
                            }
                        }
                    },
                confirmStopNavigation = { false },
                onNavigationStopped = { stopNotifiedWhenDeclined = true },
                logSink = {},
            )

        assertEquals("Okay, continuing navigation.", declinedClient.ask("Stop navigation"))
        assertTrue(declinedBridge.executedTools.isEmpty())
        assertFalse(stopNotifiedWhenDeclined)
        assertEquals(1, declinedResults.size)
        assertEquals(
            RemoteAgentClient.ERROR_NOT_CONFIRMED,
            declinedResults[0].results[0].errorCode,
        )

        // Case 2: Driver confirms -> bridge executes stopNavigation and notifies listener.
        var stopNotifiedWhenConfirmed = false
        val confirmedBridge =
            FakeNavToolBridge(
                descriptors = sampleDescriptors,
                outcomes = mapOf("stopNavigation" to NavToolOutcome.Success("""{"stopped":true}""")),
            )
        val confirmedClient =
            RemoteAgentClient(
                serverBaseUrl = "http://10.0.2.2:8080",
                toolBridge = confirmedBridge,
                httpTransport =
                    object : HttpTransport {
                        override suspend fun get(url: String, headers: Map<String, String>) =
                            HttpResponseData(200, "")

                        override suspend fun postJson(
                            url: String,
                            headers: Map<String, String>,
                            jsonBody: String,
                        ): HttpResponseData {
                            return if (url.endsWith("/api/chat/start")) {
                                HttpResponseData(
                                    200,
                                    AgentProtocolJson.encodeToString(
                                        ChatTurnPayload(
                                            sessionId = "s-stop-2",
                                            round = 1,
                                            status = RemoteAgentClient.STATUS_NEEDS_TOOL_RESULTS,
                                            toolCalls = listOf(ToolCallPayload("c-stop", "stopNavigation")),
                                        )
                                    ),
                                )
                            } else {
                                HttpResponseData(
                                    200,
                                    AgentProtocolJson.encodeToString(
                                        ChatTurnPayload(
                                            sessionId = "s-stop-2",
                                            round = 1,
                                            status = RemoteAgentClient.STATUS_DONE,
                                            outcome = "ANSWERED",
                                            answer = "Navigation stopped.",
                                        )
                                    ),
                                )
                            }
                        }
                    },
                confirmStopNavigation = { true },
                onNavigationStopped = { stopNotifiedWhenConfirmed = true },
                logSink = {},
            )

        assertEquals("Navigation stopped.", confirmedClient.ask("Stop navigation"))
        assertEquals(listOf("stopNavigation"), confirmedBridge.executedTools)
        assertTrue(stopNotifiedWhenConfirmed)
    }

    @Test
    fun retriesOnceOn502BadGatewayForStartAndToolResultsWithSameRequestId() = runTest {
        val startRequestIds = mutableListOf<String?>()
        var startAttempts = 0
        var toolResultsAttempts = 0
        val bridge =
            FakeNavToolBridge(
                descriptors = sampleDescriptors,
                outcomes =
                    mapOf(
                        "getLiveHeadingAndDistance" to
                            NavToolOutcome.Success("""{"remainingMeters":120}""")
                    ),
            )
        val client =
            RemoteAgentClient(
                serverBaseUrl = "http://10.0.2.2:8080",
                toolBridge = bridge,
                requestIdProvider = { "req-retry-502" },
                httpTransport =
                    object : HttpTransport {
                        override suspend fun get(url: String, headers: Map<String, String>) =
                            HttpResponseData(200, "")

                        override suspend fun postJson(
                            url: String,
                            headers: Map<String, String>,
                            jsonBody: String,
                        ): HttpResponseData {
                            return if (url.endsWith("/api/chat/start")) {
                                startAttempts++
                                val start = AgentProtocolJson.decodeFromString<ChatStartPayload>(jsonBody)
                                startRequestIds.add(start.requestId)
                                if (startAttempts == 1) {
                                    HttpResponseData(
                                        502,
                                        """{"status":"ERROR","errorCode":"MODEL_ERROR"}""",
                                    )
                                } else {
                                    HttpResponseData(
                                        200,
                                        AgentProtocolJson.encodeToString(
                                            ChatTurnPayload(
                                                sessionId = "s-502",
                                                round = 1,
                                                status = RemoteAgentClient.STATUS_NEEDS_TOOL_RESULTS,
                                                toolCalls =
                                                    listOf(
                                                        ToolCallPayload(
                                                            "c-1",
                                                            "getLiveHeadingAndDistance",
                                                        )
                                                    ),
                                            )
                                        ),
                                    )
                                }
                            } else {
                                toolResultsAttempts++
                                if (toolResultsAttempts == 1) {
                                    HttpResponseData(
                                        502,
                                        """{"status":"ERROR","errorCode":"MODEL_ERROR"}""",
                                    )
                                } else {
                                    HttpResponseData(
                                        200,
                                        AgentProtocolJson.encodeToString(
                                            ChatTurnPayload(
                                                sessionId = "s-502",
                                                round = 1,
                                                status = RemoteAgentClient.STATUS_DONE,
                                                outcome = "ANSWERED",
                                                answer = "You are 120 meters away.",
                                                mapsGroundingFallback = true,
                                            )
                                        ),
                                    )
                                }
                            }
                        }
                    },
                logSink = {},
            )

        val result = client.askTurn("How far am I?")
        assertEquals("You are 120 meters away.", result.answer)
        assertTrue(result.mapsGroundingFallback)
        assertEquals(2, startAttempts)
        assertEquals(listOf("req-retry-502", "req-retry-502"), startRequestIds)
        assertEquals(2, toolResultsAttempts)
    }

    @Test
    fun uploadsDescriptorsLocaleTimeZoneNextStopAndRelaysMultiRoundWithRetry() = runTest {
        val requests = mutableListOf<RecordedPost>()
        val loggedChunks = mutableListOf<String>()
        val partnerActions = mutableListOf<PartnerActionPayload>()
        val grounding = mutableListOf<GroundingSourcePayload>()
        var syncedAudio: Pair<String?, String?>? = null
        var toolResultsAttempts = 0

        val transport =
            object : HttpTransport {
                override suspend fun get(url: String, headers: Map<String, String>): HttpResponseData =
                    HttpResponseData(
                        200,
                        """{"status":"ok","model":"gemini-2.5-flash","apiKeyConfigured":true}""",
                    )

                override suspend fun postJson(
                    url: String,
                    headers: Map<String, String>,
                    jsonBody: String,
                ): HttpResponseData {
                    requests.add(RecordedPost(url, headers, jsonBody))
                    return when {
                        url.endsWith("/api/chat/start") ->
                            HttpResponseData(
                                200,
                                AgentProtocolJson.encodeToString(
                                    ChatTurnPayload(
                                        sessionId = "sess-1",
                                        round = 1,
                                        status = RemoteAgentClient.STATUS_NEEDS_TOOL_RESULTS,
                                        toolCalls =
                                            listOf(
                                                ToolCallPayload(
                                                    callId = "c-1",
                                                    name = "setGuidanceAudioMode",
                                                    args =
                                                        buildJsonObject {
                                                            put("mode", "MUTED")
                                                            put("volume", "LOW")
                                                        },
                                                ),
                                                ToolCallPayload(
                                                    callId = "c-2",
                                                    name = "unknownFutureTool",
                                                    args = JsonObject(emptyMap()),
                                                ),
                                            ),
                                    )
                                ),
                            )

                        url.endsWith("/api/chat/tool-results") -> {
                            toolResultsAttempts++
                            if (toolResultsAttempts == 1) {
                                // First attempt times out -> client must retry with same (sessionId, round).
                                throw SocketTimeoutException("Simulated timeout")
                            }
                            if (toolResultsAttempts == 2) {
                                HttpResponseData(
                                    200,
                                    AgentProtocolJson.encodeToString(
                                        ChatTurnPayload(
                                            sessionId = "sess-1",
                                            round = 2,
                                            status = RemoteAgentClient.STATUS_NEEDS_TOOL_RESULTS,
                                            toolCalls =
                                                listOf(
                                                    ToolCallPayload(
                                                        callId = "c-3",
                                                        name = "getLiveHeadingAndDistance",
                                                        args = JsonObject(emptyMap()),
                                                    )
                                                ),
                                        )
                                    ),
                                )
                            } else {
                                HttpResponseData(
                                    200,
                                    AgentProtocolJson.encodeToString(
                                        ChatTurnPayload(
                                            sessionId = "sess-1",
                                            round = 2,
                                            status = RemoteAgentClient.STATUS_DONE,
                                            outcome = "ANSWERED",
                                            answer = "Voice muted. You are 145 meters away.",
                                            partnerActions =
                                                listOf(
                                                    PartnerActionPayload(
                                                        "messagePassenger",
                                                        "Sent to Carlos: Almost there.",
                                                    )
                                                ),
                                            groundingSources =
                                                listOf(
                                                    GroundingSourcePayload(
                                                        "Tartine Bakery",
                                                        "https://maps.google.com/?cid=1",
                                                    )
                                                ),
                                            trace = buildJsonObject { put("query", "Mute and check distance") },
                                        )
                                    ),
                                )
                            }
                        }

                        else -> error("Unexpected URL: $url")
                    }
                }
            }

        val bridge =
            FakeNavToolBridge(
                descriptors = sampleDescriptors,
                outcomes =
                    mapOf(
                        "setGuidanceAudioMode" to NavToolOutcome.Success("""{"mode":"MUTED","volume":"LOW"}"""),
                        "unknownFutureTool" to
                            NavToolOutcome.Failure(
                                ToolErrorCode.UNSUPPORTED_TOOL.name,
                                "Unsupported navigation tool: unknownFutureTool",
                            ),
                        "getLiveHeadingAndDistance" to
                            NavToolOutcome.Failure(
                                ToolErrorCode.NAVIGATION_NOT_ACTIVE.name,
                                "Guidance is not active",
                            ),
                    ),
            )

        val client =
            RemoteAgentClient(
                serverBaseUrl = "http://10.0.2.2:8080/",
                toolBridge = bridge,
                httpTransport = transport,
                nextStopProvider = { NextStopPayload("Tartine Bakery", 37.76145, -122.42411) },
                localeProvider = { "en-US" },
                timeZoneProvider = { "America/Los_Angeles" },
                logSink = loggedChunks::add,
                onGuidanceAudioChanged = { mode, vol -> syncedAudio = mode to vol },
                onPartnerAction = partnerActions::add,
                onGroundingSources = grounding::addAll,
            )

        val health = client.checkHealth()
        assertEquals("gemini-2.5-flash", health?.model)
        assertTrue(health?.apiKeyConfigured == true)

        val answer = client.ask("Mute and check distance")

        assertEquals("Voice muted. You are 145 meters away.", answer)
        assertEquals("MUTED" to "LOW", syncedAudio)
        assertEquals(1, partnerActions.size)
        assertEquals("messagePassenger", partnerActions.first().tool)
        assertEquals(1, grounding.size)
        assertEquals("Tartine Bakery", grounding.first().title)
        assertTrue(loggedChunks.any { it.startsWith("agent_trace ") })

        // Verify start payload.
        val startReq = requests[0]
        assertEquals("http://10.0.2.2:8080/api/chat/start", startReq.url)
        val parsedStart = AgentProtocolJson.decodeFromString<ChatStartPayload>(startReq.body)
        assertEquals("en-US", parsedStart.locale)
        assertEquals("America/Los_Angeles", parsedStart.timeZone)
        assertEquals("Tartine Bakery", parsedStart.nextStop?.name)
        assertEquals(2, parsedStart.clientTools.size)
        assertEquals(sampleDescriptors[0].parameterSchemaJson, parsedStart.clientTools[0].parameterSchemaJson)

        // Verify retry sent exact same (sessionId, round=1) payload twice!
        assertEquals(requests[1].body, requests[2].body)
        val round1Payload = AgentProtocolJson.decodeFromString<ChatToolResultsPayload>(requests[1].body)
        assertEquals("sess-1", round1Payload.sessionId)
        assertEquals(1, round1Payload.round)
        assertNull(round1Payload.results[0].errorCode)
        assertEquals("UNSUPPORTED_TOOL", round1Payload.results[1].errorCode)

        // Verify ToolExecutionException failure mapped to error JSON in round 2.
        val round2Payload = AgentProtocolJson.decodeFromString<ChatToolResultsPayload>(requests[3].body)
        assertEquals(2, round2Payload.round)
        assertEquals("NAVIGATION_NOT_ACTIVE", round2Payload.results[0].errorCode)
        assertTrue(round2Payload.results[0].response.toString().contains("NAVIGATION_NOT_ACTIVE"))
    }

    @Test
    fun unreachableServerAndServerErrorCodesReturnSpokenFallbacks() = runTest {
        val bridge = FakeNavToolBridge(sampleDescriptors)

        val connectFailClient =
            RemoteAgentClient(
                serverBaseUrl = "http://10.0.2.2:8080",
                toolBridge = bridge,
                httpTransport =
                    object : HttpTransport {
                        override suspend fun get(url: String, headers: Map<String, String>) =
                            throw ConnectException("Connection refused")

                        override suspend fun postJson(
                            url: String,
                            headers: Map<String, String>,
                            jsonBody: String,
                        ) = throw ConnectException("Connection refused")
                    },
                logSink = {},
            )
        assertNull(connectFailClient.checkHealth())
        assertEquals(RemoteAgentClient.SERVER_UNREACHABLE_FALLBACK, connectFailClient.ask("ETA?"))

        val errorCodes =
            listOf(
                404 to "SESSION_EXPIRED",
                503 to "API_KEY_MISSING",
                502 to "MODEL_ERROR",
            )
        for ((httpStatus, code) in errorCodes) {
            val errorClient =
                RemoteAgentClient(
                    serverBaseUrl = "http://10.0.2.2:8080",
                    toolBridge = bridge,
                    httpTransport =
                        object : HttpTransport {
                            override suspend fun get(url: String, headers: Map<String, String>) =
                                HttpResponseData(httpStatus, "")

                            override suspend fun postJson(
                                url: String,
                                headers: Map<String, String>,
                                jsonBody: String,
                            ) = HttpResponseData(
                                httpStatus,
                                """{"status":"ERROR","errorCode":"$code","message":"Server error"}""",
                            )
                        },
                    logSink = {},
                )
            val fallback = errorClient.ask("Traffic?")
            assertTrue("Fallback for $code should be non-blank", fallback.isNotBlank())
            assertFalse("Fallback should be spoken prose, not raw code", fallback.contains(code))
        }
    }

    @Test
    fun utf8LogcatChunkingRespects4000ByteLimitWithoutSplittingMultibyteCharacters() {
        // Mix ASCII, 3-byte CJK chars, and 4-byte emoji around the 4000-byte boundary.
        val sampleUnit = "route-ナビ-🚗-"
        val longText = sampleUnit.repeat(600)
        assertTrue(longText.toByteArray(StandardCharsets.UTF_8).size > 4_000)

        val chunks = RemoteAgentClient.chunkUtf8(longText, maxBytes = 4_000)
        assertTrue(chunks.size >= 2)
        for (chunk in chunks) {
            val byteCount = chunk.toByteArray(StandardCharsets.UTF_8).size
            assertTrue("Chunk exceeded 4000 UTF-8 bytes: $byteCount", byteCount <= 4_000)
            assertFalse("Chunk must not contain UTF-8 replacement char", chunk.contains('\uFFFD'))
        }
        assertEquals(longText, chunks.joinToString(""))
    }

    @Test
    fun askTurnDeserializesGroundingSourcesWithPlaceIdAndHandlesEmptyDefault() = runTest {
        val bridge = FakeNavToolBridge(descriptors = sampleDescriptors)
        val groundedClient =
            RemoteAgentClient(
                serverBaseUrl = "http://10.0.2.2:8080",
                toolBridge = bridge,
                httpTransport =
                    object : HttpTransport {
                        override suspend fun get(url: String, headers: Map<String, String>) =
                            HttpResponseData(200, "")

                        override suspend fun postJson(
                            url: String,
                            headers: Map<String, String>,
                            jsonBody: String,
                        ) = HttpResponseData(
                            200,
                            """
                            {
                              "sessionId": "s-grounding",
                              "round": 1,
                              "status": "DONE",
                              "outcome": "ANSWERED",
                              "answer": "Tartine Bakery is open until 5 PM.",
                              "groundingSources": [
                                {
                                  "title": "Tartine Bakery",
                                  "uri": "https://maps.google.com/?cid=12345",
                                  "placeId": "places/ChIJ12345"
                                },
                                {
                                  "title": "Bakery Review",
                                  "uri": "https://www.google.com/maps/reviews/r1"
                                },
                                {
                                  "title": "Duplicate",
                                  "uri": "https://maps.google.com/?cid=12345"
                                }
                              ]
                            }
                            """.trimIndent(),
                        )
                    },
                logSink = {},
            )

        val result = groundedClient.askTurn("When does Tartine Bakery close?")
        assertEquals("Tartine Bakery is open until 5 PM.", result.answer)
        assertEquals(
            listOf(
                GroundingSourcePayload(
                    title = "Tartine Bakery",
                    uri = "https://maps.google.com/?cid=12345",
                    placeId = "places/ChIJ12345",
                ),
                GroundingSourcePayload(
                    title = "Bakery Review",
                    uri = "https://www.google.com/maps/reviews/r1",
                    placeId = null,
                ),
            ),
            result.groundingSources,
        )

        val ungroundedClient =
            RemoteAgentClient(
                serverBaseUrl = "http://10.0.2.2:8080",
                toolBridge = bridge,
                httpTransport =
                    object : HttpTransport {
                        override suspend fun get(url: String, headers: Map<String, String>) =
                            HttpResponseData(200, "")

                        override suspend fun postJson(
                            url: String,
                            headers: Map<String, String>,
                            jsonBody: String,
                        ) = HttpResponseData(
                            200,
                            """{"status":"DONE","outcome":"ANSWERED","answer":"Traffic is clear."}""",
                        )
                    },
                logSink = {},
            )

        val ungrounded = ungroundedClient.askTurn("How is traffic?")
        assertEquals("Traffic is clear.", ungrounded.answer)
        assertTrue(ungrounded.groundingSources.isEmpty())
    }

    @Test
    fun mapErrorCodeCoversAllEnumValues() {
        assertEquals("UNKNOWN", NavSdkToolBridge.mapErrorCode(ToolErrorCode.UNKNOWN))
        assertEquals("UNSUPPORTED_TOOL", NavSdkToolBridge.mapErrorCode(ToolErrorCode.UNSUPPORTED_TOOL))
        assertEquals("INVALID_ARGUMENT", NavSdkToolBridge.mapErrorCode(ToolErrorCode.INVALID_ARGUMENT))
        assertEquals("NAVIGATION_NOT_ACTIVE", NavSdkToolBridge.mapErrorCode(ToolErrorCode.NAVIGATION_NOT_ACTIVE))
        assertEquals("LOCATION_UNAVAILABLE", NavSdkToolBridge.mapErrorCode(ToolErrorCode.LOCATION_UNAVAILABLE))
        assertEquals("INTERNAL_ERROR", NavSdkToolBridge.mapErrorCode(ToolErrorCode.INTERNAL_ERROR))
        assertEquals("UNKNOWN", NavSdkToolBridge.mapErrorCode(null))
    }

    private data class RecordedPost(
        val url: String,
        val headers: Map<String, String>,
        val body: String,
    )

    private class FakeNavToolBridge(
        private val descriptors: List<NavToolDescriptor>,
        private val outcomes: Map<String, NavToolOutcome> = emptyMap(),
    ) : NavToolBridge {
        val executedTools = mutableListOf<String>()

        override fun getToolDescriptors(): List<NavToolDescriptor> = descriptors

        override suspend fun execute(toolName: String, argumentsJson: String): NavToolOutcome {
            executedTools.add(toolName)
            return outcomes[toolName]
                ?: NavToolOutcome.Failure(
                    ToolErrorCode.UNSUPPORTED_TOOL.name,
                    "Unsupported navigation tool: $toolName",
                )
        }
    }
}


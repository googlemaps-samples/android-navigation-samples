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
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class AgentOrchestratorTest {

    private val sampleClientTools =
        listOf(
            ClientToolDescriptor(
                name = "getLiveHeadingAndDistance",
                description = "Gets live distance and side.",
                parameterSchemaJson = """{"type":"object","properties":{}}""",
            ),
            ClientToolDescriptor(
                name = "stopNavigation",
                description = "Stops active navigation.",
                parameterSchemaJson = """{"type":"object","properties":{}}""",
            ),
        )

    private val testConfig =
        ServerConfig(
            geminiApiKey = "test-key",
            model = "gemini-2.5-flash",
            enableMapsGrounding = true,
            agentServerSecret = null,
        )

    @Test
    fun emptyClientToolsKillSwitchFastFailsWithoutCallingModel() {
        var modelCalls = 0
        val gateway =
            object : ModelGateway {
                override fun generate(request: ModelTurnRequest): ModelTurnResponse {
                    modelCalls++
                    error("Should never be called when clientTools is empty")
                }
            }
        val orchestrator = AgentOrchestrator(testConfig, gateway)

        val response =
            orchestrator.startTurn(
                ChatStartRequest(
                    query = "How far am I?",
                    clientTools = emptyList(),
                )
            )

        assertEquals(0, modelCalls)
        assertEquals(TurnStatus.DONE, response.status)
        assertEquals(TurnOutcome.NO_ANSWER, response.outcome)
        assertTrue(response.answer.orEmpty().contains("unavailable", ignoreCase = true))
    }

    @Test
    fun serverOnlyRoundRunsImmediatelyWithoutPausing() {
        val modelContent = modelFunctionCallContent(FunctionCall.builder().id("fc-1").name("getTripDetails").args(emptyMap()).build())
        val fakeGateway =
            ScriptedModelGateway(
                listOf(
                    ModelTurnResponse(
                        rawModelContent = modelContent,
                        functionCalls = listOf(ExtractedFunctionCall("fc-1", "fc-1", "getTripDetails", JsonObject(emptyMap()))),
                        text = null,
                        groundingSources = emptyList(),
                    ),
                    ModelTurnResponse(
                        rawModelContent = modelTextContent("The gate code is 1234."),
                        functionCalls = emptyList(),
                        text = "The gate code is 1234.",
                        groundingSources = emptyList(),
                    ),
                )
            )
        val orchestrator = AgentOrchestrator(testConfig, fakeGateway)

        val response =
            orchestrator.startTurn(
                ChatStartRequest(query = "What is the gate code?", clientTools = sampleClientTools)
            )

        assertEquals(TurnStatus.DONE, response.status)
        assertEquals(TurnOutcome.ANSWERED, response.outcome)
        assertEquals("The gate code is 1234.", response.answer)
        assertEquals(2, fakeGateway.recordedRequests.size)
        // Verify verbatim Content object retained in history.
        assertSame(modelContent, fakeGateway.recordedRequests[1].contents[1])
    }

    @Test
    fun mixedRoundRunsReadOnlyImmediatelyHoldsSideEffectsAndPreservesThoughtSignatureContent() {
        val signatureBytes = byteArrayOf(1, 2, 3, 4, 5)
        val rawModelContent =
            Content.builder()
                .role("model")
                .parts(
                    listOf(
                        Part.builder()
                            .thoughtSignature(signatureBytes)
                            .functionCall(
                                FunctionCall.builder()
                                    .id("call-trip")
                                    .name("getTripDetails")
                                    .args(emptyMap())
                                    .build()
                            )
                            .build(),
                        Part.builder()
                            .functionCall(
                                FunctionCall.builder()
                                    .id("call-stop")
                                    .name("stopNavigation")
                                    .args(emptyMap())
                                    .build()
                            )
                            .build(),
                        Part.builder()
                            .functionCall(
                                FunctionCall.builder()
                                    .id("call-complete")
                                    .name("completeTrip")
                                    .args(mapOf("note" to "Handed to Carlos"))
                                    .build()
                            )
                            .build(),
                    )
                )
                .build()

        val fakeGateway =
            ScriptedModelGateway(
                listOf(
                    ModelTurnResponse(
                        rawModelContent = rawModelContent,
                        functionCalls =
                            listOf(
                                ExtractedFunctionCall("call-trip", "call-trip", "getTripDetails", JsonObject(emptyMap())),
                                ExtractedFunctionCall("call-stop", "call-stop", "stopNavigation", JsonObject(emptyMap())),
                                ExtractedFunctionCall(
                                    "call-complete",
                                    "call-complete",
                                    "completeTrip",
                                    buildJsonObject { put("note", "Handed to Carlos") },
                                ),
                            ),
                        text = null,
                        groundingSources = emptyList(),
                    ),
                    ModelTurnResponse(
                        rawModelContent = modelTextContent("Navigation stopped and order 4082 is completed."),
                        functionCalls = emptyList(),
                        text = "Navigation stopped and order 4082 is completed.",
                        groundingSources = emptyList(),
                    ),
                )
            )
        val orchestrator = AgentOrchestrator(testConfig, fakeGateway)

        // Step 1: startTurn pauses for stopNavigation; completeTrip MUST be held (not in partnerActions yet).
        val tartineStop = NextStopContext("Tartine Bakery", 37.76145, -122.42411)
        val paused =
            orchestrator.startTurn(
                ChatStartRequest(
                    query = "I arrived, complete the delivery.",
                    nextStop = tartineStop,
                    clientTools = sampleClientTools,
                )
            )
        assertEquals(TurnStatus.NEEDS_TOOL_RESULTS, paused.status)
        assertEquals(1, paused.round)
        assertEquals(listOf("stopNavigation"), paused.toolCalls?.map { it.name })
        assertTrue(paused.partnerActions.orEmpty().isEmpty(), "Side-effect tool must be held until phone succeeds")

        // Step 2: phone reports stopNavigation succeeded -> completeTrip now executes!
        val resultsRequest =
            ChatToolResultsRequest(
                sessionId = paused.sessionId!!,
                round = 1,
                results =
                    listOf(
                        ClientToolResult(
                            callId = "call-stop",
                            name = "stopNavigation",
                            response = buildJsonObject { put("stopped", true) },
                            latencyMillis = 12,
                            errorCode = null,
                        )
                    ),
            )
        val done = orchestrator.submitToolResults(resultsRequest)
        assertEquals(TurnStatus.DONE, done.status)
        assertEquals(TurnOutcome.ANSWERED, done.outcome)
        assertEquals(1, done.partnerActions?.size)
        assertEquals("completeTrip", done.partnerActions?.first()?.tool)

        // Verify verbatim raw SDK Content (with thoughtSignature) and nextStop persisted across submitToolResults.
        assertEquals(tartineStop, fakeGateway.recordedRequests[1].nextStop)
        val secondRequestContents = fakeGateway.recordedRequests[1].contents
        assertEquals(3, secondRequestContents.size)
        assertSame(rawModelContent, secondRequestContents[1])

        // Verify 1:1 matching FunctionResponse parts in exact order: getTripDetails, stopNavigation, completeTrip.
        val responseParts = secondRequestContents[2].parts().orElse(emptyList())
        assertEquals(3, responseParts.size)
        assertEquals(
            listOf("getTripDetails", "stopNavigation", "completeTrip"),
            responseParts.map { it.functionResponse().orElseThrow().name().orElseThrow() },
        )
        assertEquals(
            "COMPLETED",
            responseParts[2].functionResponse().orElseThrow().response().orElseThrow()["status"],
        )

        // Step 3: Idempotent retry of the same (sessionId, round=1) returns cached DONE without re-running model or side effects!
        val retried = orchestrator.submitToolResults(resultsRequest)
        assertEquals(done, retried)
        assertEquals(2, fakeGateway.recordedRequests.size, "Idempotent retry must not invoke Gemini again")
        assertEquals(1, retried.partnerActions?.size, "Idempotent retry must not duplicate partnerActions")
    }

    @Test
    fun heldCompleteTripIsSkippedWhenStopNavigationFails() {
        val rawModelContent =
            modelFunctionCallContent(
                FunctionCall.builder().id("c-stop").name("stopNavigation").args(emptyMap()).build(),
                FunctionCall.builder().id("c-complete").name("completeTrip").args(emptyMap()).build(),
            )
        val fakeGateway =
            ScriptedModelGateway(
                listOf(
                    ModelTurnResponse(
                        rawModelContent = rawModelContent,
                        functionCalls =
                            listOf(
                                ExtractedFunctionCall("c-stop", "c-stop", "stopNavigation", JsonObject(emptyMap())),
                                ExtractedFunctionCall("c-complete", "c-complete", "completeTrip", JsonObject(emptyMap())),
                            ),
                        text = null,
                        groundingSources = emptyList(),
                    ),
                    ModelTurnResponse(
                        rawModelContent = modelTextContent("Navigation is not active, so I did not complete the trip."),
                        functionCalls = emptyList(),
                        text = "Navigation is not active, so I did not complete the trip.",
                        groundingSources = emptyList(),
                    ),
                )
            )
        val orchestrator = AgentOrchestrator(testConfig, fakeGateway)

        val paused =
            orchestrator.startTurn(
                ChatStartRequest(query = "Complete my delivery", clientTools = sampleClientTools)
            )
        val done =
            orchestrator.submitToolResults(
                ChatToolResultsRequest(
                    sessionId = paused.sessionId!!,
                    round = 1,
                    results =
                        listOf(
                            ClientToolResult(
                                callId = "c-stop",
                                name = "stopNavigation",
                                response =
                                    buildJsonObject {
                                        put("errorCode", "NAVIGATION_NOT_ACTIVE")
                                        put("message", "No active navigation")
                                    },
                                latencyMillis = 5,
                                errorCode = "NAVIGATION_NOT_ACTIVE",
                            )
                        ),
                )
            )

        assertEquals(TurnStatus.DONE, done.status)
        assertTrue(done.partnerActions.orEmpty().isEmpty(), "completeTrip must NOT execute when stopNavigation failed")

        val responseParts = fakeGateway.recordedRequests[1].contents[2].parts().orElse(emptyList())
        assertEquals(2, responseParts.size, "1:1 FunctionResponse matching must still hold when skipped")
        val completeResponse = responseParts[1].functionResponse().orElseThrow().response().orElseThrow()
        assertEquals("SKIPPED", completeResponse["status"])
        assertEquals("STOP_NAVIGATION_FAILED", completeResponse["errorCode"])
    }

    @Test
    fun maxToolRoundsReturnsUnfinishedAndTtlExpiryThrowsSessionExpired() {
        val loopingGateway =
            object : ModelGateway {
                override fun generate(request: ModelTurnRequest): ModelTurnResponse {
                    val fc = FunctionCall.builder().id("loop-${request.roundNumber}").name("getTripDetails").args(emptyMap()).build()
                    return ModelTurnResponse(
                        rawModelContent = modelFunctionCallContent(fc),
                        functionCalls =
                            listOf(
                                ExtractedFunctionCall(
                                    callId = "loop-${request.roundNumber}",
                                    sdkCallId = "loop-${request.roundNumber}",
                                    name = "getTripDetails",
                                    args = JsonObject(emptyMap()),
                                )
                            ),
                        text = null,
                        groundingSources = emptyList(),
                    )
                }
            }

        val orchestrator = AgentOrchestrator(testConfig, loopingGateway)
        val response =
            orchestrator.startTurn(ChatStartRequest(query = "Loop forever", clientTools = sampleClientTools))
        assertEquals(TurnStatus.DONE, response.status)
        assertEquals(TurnOutcome.UNFINISHED, response.outcome)
        assertEquals(AgentOrchestrator.UNFINISHED_MESSAGE, response.answer)
        assertEquals(AgentOrchestrator.MAX_TOOL_ROUNDS, response.trace?.toolRounds)
        assertEquals(1, response.trace?.pendingToolCalls)

        // Verify 2-minute session TTL expiry.
        val mutableClock = MutableClock(Instant.parse("2026-06-15T12:00:00Z"))
        val store = SessionStore(clock = mutableClock)
        val pauseGateway =
            ScriptedModelGateway(
                listOf(
                    ModelTurnResponse(
                        rawModelContent =
                            modelFunctionCallContent(
                                FunctionCall.builder().id("c1").name("getLiveHeadingAndDistance").args(emptyMap()).build()
                            ),
                        functionCalls =
                            listOf(
                                ExtractedFunctionCall("c1", "c1", "getLiveHeadingAndDistance", JsonObject(emptyMap()))
                            ),
                        text = null,
                        groundingSources = emptyList(),
                    )
                )
            )
        val ttlOrchestrator = AgentOrchestrator(testConfig, pauseGateway, store, mutableClock)
        val paused =
            ttlOrchestrator.startTurn(ChatStartRequest(query = "How far?", clientTools = sampleClientTools))
        assertNotNull(paused.sessionId)

        // Advance past 2-minute TTL.
        mutableClock.advanceSeconds(121)
        assertFailsWith<SessionExpiredException> {
            ttlOrchestrator.submitToolResults(
                ChatToolResultsRequest(
                    sessionId = paused.sessionId!!,
                    round = 1,
                    results =
                        listOf(
                            ClientToolResult("c1", "getLiveHeadingAndDistance", JsonObject(emptyMap()))
                        ),
                )
            )
        }
    }

    @Test
    fun groundingSourcesAcrossRoundsAreDeduplicatedByUriAndReturnedInDone() {
        val modelContent =
            modelFunctionCallContent(
                FunctionCall.builder().id("fc-1").name("getTripDetails").args(emptyMap()).build()
            )
        val fakeGateway =
            ScriptedModelGateway(
                listOf(
                    ModelTurnResponse(
                        rawModelContent = modelContent,
                        functionCalls =
                            listOf(
                                ExtractedFunctionCall(
                                    "fc-1",
                                    "fc-1",
                                    "getTripDetails",
                                    JsonObject(emptyMap()),
                                )
                            ),
                        text = null,
                        groundingSources =
                            listOf(
                                GroundingSource(
                                    title = "Tartine Bakery",
                                    uri = "https://maps.google.com/?cid=12345",
                                    placeId = null,
                                ),
                                GroundingSource(
                                    title = "Alley Gate Review",
                                    uri = "https://www.google.com/maps/reviews/r1",
                                    placeId = null,
                                ),
                            ),
                    ),
                    ModelTurnResponse(
                        rawModelContent = modelTextContent("Use the alley entrance at Tartine Bakery."),
                        functionCalls = emptyList(),
                        text = "Use the alley entrance at Tartine Bakery.",
                        groundingSources =
                            listOf(
                                GroundingSource(
                                    title = "Tartine Bakery (Duplicate URI)",
                                    uri = "https://maps.google.com/?cid=12345",
                                    placeId = "places/ChIJ12345",
                                ),
                                GroundingSource(
                                    title = "Parking Garage",
                                    uri = "https://maps.google.com/?cid=67890",
                                    placeId = "places/ChIJ67890",
                                ),
                            ),
                    ),
                )
            )
        val orchestrator = AgentOrchestrator(testConfig, fakeGateway)

        val tartineStop = NextStopContext("Tartine Bakery", 37.76145, -122.42411)
        val response =
            orchestrator.startTurn(
                ChatStartRequest(
                    query = "Where is the drop-off entrance?",
                    nextStop = tartineStop,
                    clientTools = sampleClientTools,
                )
            )

        assertEquals(TurnStatus.DONE, response.status)
        assertEquals(TurnOutcome.ANSWERED, response.outcome)
        assertEquals(2, fakeGateway.recordedRequests.size)
        assertEquals(tartineStop, fakeGateway.recordedRequests[0].nextStop)
        assertEquals(tartineStop, fakeGateway.recordedRequests[1].nextStop)
        assertEquals(
            listOf(
                GroundingSource(
                    title = "Tartine Bakery",
                    uri = "https://maps.google.com/?cid=12345",
                    placeId = "places/ChIJ12345",
                ),
                GroundingSource(
                    title = "Alley Gate Review",
                    uri = "https://www.google.com/maps/reviews/r1",
                    placeId = null,
                ),
                GroundingSource(
                    title = "Parking Garage",
                    uri = "https://maps.google.com/?cid=67890",
                    placeId = "places/ChIJ67890",
                ),
            ),
            response.groundingSources,
        )

        // Invalid nextStop coordinates are dropped rather than forwarded to retrievalConfig.
        val invalidStopGateway =
            ScriptedModelGateway(
                listOf(
                    ModelTurnResponse(
                        rawModelContent = modelTextContent("Check the drop-off signs."),
                        functionCalls = emptyList(),
                        text = "Check the drop-off signs.",
                        groundingSources = emptyList(),
                    )
                )
            )
        AgentOrchestrator(testConfig, invalidStopGateway).startTurn(
            ChatStartRequest(
                query = "Where do I park?",
                nextStop = NextStopContext("Out of range", 95.0, -200.0),
                clientTools = sampleClientTools,
            )
        )
        assertEquals(null, invalidStopGateway.recordedRequests[0].nextStop)
    }

    @Test
    fun transientModelFailureAfterHeldSideEffectResumesWithoutReexecutingSideEffect() {
        val rawModelContent =
            modelFunctionCallContent(
                FunctionCall.builder().id("c-stop").name("stopNavigation").args(emptyMap()).build(),
                FunctionCall.builder().id("c-complete").name("completeTrip").args(emptyMap()).build(),
            )
        var modelCalls = 0
        val flakyGateway =
            object : ModelGateway {
                override fun generate(request: ModelTurnRequest): ModelTurnResponse {
                    modelCalls++
                    return when (modelCalls) {
                        1 ->
                            ModelTurnResponse(
                                rawModelContent = rawModelContent,
                                functionCalls =
                                    listOf(
                                        ExtractedFunctionCall("c-stop", "c-stop", "stopNavigation", JsonObject(emptyMap())),
                                        ExtractedFunctionCall("c-complete", "c-complete", "completeTrip", JsonObject(emptyMap())),
                                    ),
                                text = null,
                                groundingSources = emptyList(),
                            )

                        2 -> throw ModelGatewayException("Transient upstream 502")
                        else ->
                            ModelTurnResponse(
                                rawModelContent = modelTextContent("Navigation stopped and order 4082 is completed."),
                                functionCalls = emptyList(),
                                text = "Navigation stopped and order 4082 is completed.",
                                groundingSources = emptyList(),
                            )
                    }
                }
            }
        val orchestrator = AgentOrchestrator(testConfig, flakyGateway)

        val paused =
            orchestrator.startTurn(
                ChatStartRequest(query = "I arrived, complete my delivery.", clientTools = sampleClientTools)
            )
        val resultsRequest =
            ChatToolResultsRequest(
                sessionId = paused.sessionId!!,
                round = 1,
                results =
                    listOf(
                        ClientToolResult(
                            callId = "c-stop",
                            name = "stopNavigation",
                            response = buildJsonObject { put("stopped", true) },
                            latencyMillis = 10,
                        )
                    ),
            )

        // First submit executes completeTrip, then fails transiently inside runModelLoop.
        assertFailsWith<ModelGatewayException> {
            orchestrator.submitToolResults(resultsRequest)
        }
        assertEquals(2, modelCalls)

        // Wrong round is still rejected while waiting to resume round 1.
        assertFailsWith<InvalidRequestException> {
            orchestrator.submitToolResults(resultsRequest.copy(round = 99))
        }

        // Retrying round 1 resumes runModelLoop without re-executing completeTrip.
        val done = orchestrator.submitToolResults(resultsRequest)
        assertEquals(TurnStatus.DONE, done.status)
        assertEquals(TurnOutcome.ANSWERED, done.outcome)
        assertEquals(3, modelCalls)
        assertEquals(1, done.partnerActions?.size, "Held side-effect tool must not re-execute on retry")
        assertEquals(1, done.trace?.toolCalls?.count { it.tool == "completeTrip" })

        // Subsequent retry after success returns the cached response without calling the model again.
        val cached = orchestrator.submitToolResults(resultsRequest)
        assertEquals(done, cached)
        assertEquals(3, modelCalls)
    }

    private fun modelFunctionCallContent(vararg calls: FunctionCall): Content =
        Content.builder()
            .role("model")
            .parts(calls.map { Part.builder().functionCall(it).build() })
            .build()

    private fun modelTextContent(text: String): Content =
        Content.builder().role("model").parts(listOf(Part.fromText(text))).build()

    private class ScriptedModelGateway(private val responses: List<ModelTurnResponse>) : ModelGateway {
        val recordedRequests = mutableListOf<ModelTurnRequest>()
        private var index = 0

        override fun generate(request: ModelTurnRequest): ModelTurnResponse {
            recordedRequests.add(request)
            return responses[index++]
        }
    }

    private class MutableClock(private var currentInstant: Instant) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = this
        override fun instant(): Instant = currentInstant
        fun advanceSeconds(seconds: Long) {
            currentInstant = currentInstant.plusSeconds(seconds)
        }
    }
}


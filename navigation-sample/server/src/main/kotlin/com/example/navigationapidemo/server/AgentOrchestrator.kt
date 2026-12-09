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

import java.time.Clock
import java.util.UUID
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory

class InvalidRequestException(message: String, val sessionId: String? = null) : RuntimeException(message)

class SessionExpiredException(val sessionId: String) :
    RuntimeException("Turn session expired. Please ask again.")

class ApiKeyMissingException :
    RuntimeException("GEMINI_API_KEY is not configured on the server.")

/**
 * Orchestrates multi-round Gemini turns across server mock partner tools and Android NavSDK tools.
 */
class AgentOrchestrator(
    private val config: ServerConfig,
    private val modelGateway: ModelGateway?,
    private val sessionStore: SessionStore = SessionStore(),
    private val clock: Clock = Clock.systemUTC(),
    private val sessionIdGenerator: () -> String = { UUID.randomUUID().toString() },
) {
    private val logger = LoggerFactory.getLogger(AgentOrchestrator::class.java)

    fun startTurn(request: ChatStartRequest): ChatTurnResponse {
        val startedAt = clock.millis()
        val query = request.query.trim()
        if (query.isEmpty()) {
            throw InvalidRequestException("Query must not be blank.")
        }

        // Kill-switch guard: never ask Gemini to guess route/navigation state when NavSDK tools are
        // unavailable or disabled.
        if (request.clientTools.isEmpty()) {
            val sessionId = sessionIdGenerator()
            val answer = TOOLS_UNAVAILABLE_MESSAGE
            val trace =
                AgentTrace(
                    query = query,
                    toolCalls = emptyList(),
                    toolRounds = 0,
                    pendingToolCalls = 0,
                    outcome = TurnOutcome.NO_ANSWER,
                    answer = answer,
                    latencyMillis = (clock.millis() - startedAt).coerceAtLeast(0L),
                )
            logTrace(sessionId, trace)
            return ChatTurnResponse(
                sessionId = sessionId,
                round = 0,
                status = TurnStatus.DONE,
                outcome = TurnOutcome.NO_ANSWER,
                answer = answer,
                partnerActions = emptyList(),
                groundingSources = emptyList(),
                trace = trace,
            )
        }

        val gateway = modelGateway ?: throw ApiKeyMissingException()
        val locale = PromptBuilder.parseLocale(request.locale)
        val systemInstruction = PromptBuilder.buildSystemInstruction(PromptBuilder.useMiles(locale))
        val validNextStop = request.nextStop?.takeIf { it.hasValidCoordinates() }
        val userPrompt =
            PromptBuilder.buildUserPrompt(
                query = query,
                localeTag = request.locale,
                timeZoneId = request.timeZone,
                nextStop = validNextStop,
                clock = clock,
            )

        // Merge client NavSDK tool descriptors (verbatim) with server mock partner tool descriptors.
        val allToolDeclarations = request.clientTools + PartnerTools.descriptors
        val sessionId = sessionIdGenerator()
        val session =
            SessionState(
                sessionId = sessionId,
                startedAtMillis = startedAt,
                lastTouchedAtMillis = startedAt,
                query = query,
                systemInstruction = systemInstruction,
                toolDeclarations = allToolDeclarations,
                history = mutableListOf(GeminiModelGateway.buildUserTextContent(userPrompt)),
                nextStop = validNextStop,
            )

        sessionStore.put(session)
        return synchronized(session.lock) {
            runModelLoop(session, gateway)
        }
    }

    fun submitToolResults(request: ChatToolResultsRequest): ChatTurnResponse {
        if (request.sessionId.isBlank()) {
            throw InvalidRequestException("sessionId must not be blank.")
        }
        val session = sessionStore.get(request.sessionId)
            ?: throw SessionExpiredException(request.sessionId)

        return synchronized(session.lock) {
            // Idempotent retry: return exact cached response for a previously processed round
            // without re-executing side-effect tools or calling Gemini again.
            session.roundResponseCache[request.round]?.let { cached ->
                return@synchronized cached
            }

            // Transient model failure retry: if side-effect tools and history for this round were
            // already committed before a prior runModelLoop failure, resume Gemini directly without
            // re-executing side-effect tools or returning 400.
            if (session.resumableAfterRound == request.round) {
                val gateway = modelGateway ?: throw ApiKeyMissingException()
                val response = runModelLoop(session, gateway)
                session.resumableAfterRound = null
                session.roundResponseCache[request.round] = response
                return@synchronized response
            }

            val pending = session.pendingRound
                ?: throw InvalidRequestException(
                    message = "Session has no pending tool calls for round ${request.round}.",
                    sessionId = session.sessionId,
                )

            if (pending.round != request.round) {
                throw InvalidRequestException(
                    message = "Expected round ${pending.round} but received round ${request.round}.",
                    sessionId = session.sessionId,
                )
            }

            val resultsByCallId = LinkedHashMap<String, ClientToolResult>(request.results.size)
            for (result in request.results) {
                if (resultsByCallId.put(result.callId, result) != null) {
                    throw InvalidRequestException(
                        message = "Duplicate tool result for callId '${result.callId}'.",
                        sessionId = session.sessionId,
                    )
                }
                val expected = pending.expectedClientCalls[result.callId]
                    ?: throw InvalidRequestException(
                        message = "Unexpected tool result callId '${result.callId}'.",
                        sessionId = session.sessionId,
                    )
                if (expected.name != result.name) {
                    throw InvalidRequestException(
                        message = "Mismatched tool name for callId '${result.callId}': expected '${expected.name}', got '${result.name}'.",
                        sessionId = session.sessionId,
                    )
                }
            }
            if (resultsByCallId.size != pending.expectedClientCalls.size) {
                throw InvalidRequestException(
                    message = "Missing tool results for round ${pending.round}.",
                    sessionId = session.sessionId,
                )
            }

            // Record client tool call traces.
            for ((callId, expectedCall) in pending.expectedClientCalls) {
                val clientResult = resultsByCallId.getValue(callId)
                session.toolCallTraces.add(
                    ToolCallTrace(
                        round = pending.round,
                        tool = expectedCall.name,
                        owner = ToolOwner.CLIENT,
                        args = expectedCall.args,
                        errorCode = clientResult.errorCode,
                        latencyMillis = clientResult.latencyMillis.coerceAtLeast(0L),
                    )
                )
            }

            val stopNavigationFailed =
                request.results.any {
                    it.name == STOP_NAVIGATION_TOOL && !it.errorCode.isNullOrBlank()
                }
            val allPhoneCallsFailed =
                request.results.isNotEmpty() && request.results.all { !it.errorCode.isNullOrBlank() }

            // Execute held side-effect server tools ONLY now that phone results have arrived.
            val heldSideEffectResponses = LinkedHashMap<String, ModelFunctionResponse>()
            for (heldCall in pending.heldSideEffectCalls) {
                val response =
                    executeHeldSideEffectCall(
                        session = session,
                        round = pending.round,
                        call = heldCall,
                        stopNavigationFailed = stopNavigationFailed,
                        allPhoneCallsFailed = allPhoneCallsFailed,
                    )
                heldSideEffectResponses[heldCall.callId] = response
            }

            // Build 1:1 matching FunctionResponse parts in the exact order Gemini emitted them.
            val orderedResponses =
                pending.allCallsInOrder.map { call ->
                    pending.readOnlyServerResponses[call.callId]
                        ?: heldSideEffectResponses[call.callId]
                        ?: resultsByCallId[call.callId]?.let { clientResult ->
                            ModelFunctionResponse(
                                sdkCallId = call.sdkCallId,
                                name = call.name,
                                response = clientResult.response,
                            )
                        }
                        ?: error("Missing function response for callId=${call.callId}")
                }

            session.history.add(GeminiModelGateway.buildFunctionResponseContent(orderedResponses))
            session.pendingRound = null
            session.toolRoundsExecuted = pending.round
            session.resumableAfterRound = pending.round

            val gateway = modelGateway ?: throw ApiKeyMissingException()
            val response = runModelLoop(session, gateway)
            session.resumableAfterRound = null
            session.roundResponseCache[request.round] = response
            response
        }
    }

    private fun executeHeldSideEffectCall(
        session: SessionState,
        round: Int,
        call: ExtractedFunctionCall,
        stopNavigationFailed: Boolean,
        allPhoneCallsFailed: Boolean,
    ): ModelFunctionResponse {
        val start = clock.millis()
        if (call.name == PartnerTools.COMPLETE_TRIP && stopNavigationFailed) {
            val skippedJson = buildJsonObject {
                put("status", "SKIPPED")
                put("errorCode", "STOP_NAVIGATION_FAILED")
                put(
                    "message",
                    "completeTrip was skipped because stopping navigation failed.",
                )
            }
            session.toolCallTraces.add(
                ToolCallTrace(
                    round = round,
                    tool = call.name,
                    owner = ToolOwner.SERVER,
                    args = call.args,
                    errorCode = "STOP_NAVIGATION_FAILED",
                    latencyMillis = (clock.millis() - start).coerceAtLeast(0L),
                )
            )
            return ModelFunctionResponse(
                sdkCallId = call.sdkCallId,
                name = call.name,
                response = skippedJson,
            )
        }

        if (call.name == PartnerTools.MESSAGE_PASSENGER && allPhoneCallsFailed) {
            val skippedJson = buildJsonObject {
                put("status", "SKIPPED")
                put("errorCode", "PREREQUISITE_TOOL_FAILED")
                put(
                    "message",
                    "messagePassenger was skipped because the navigation tool call failed.",
                )
            }
            session.toolCallTraces.add(
                ToolCallTrace(
                    round = round,
                    tool = call.name,
                    owner = ToolOwner.SERVER,
                    args = call.args,
                    errorCode = "PREREQUISITE_TOOL_FAILED",
                    latencyMillis = (clock.millis() - start).coerceAtLeast(0L),
                )
            )
            return ModelFunctionResponse(
                sdkCallId = call.sdkCallId,
                name = call.name,
                response = skippedJson,
            )
        }

        return executeServerCallNow(session, round, call)
    }

    private fun executeServerCallNow(
        session: SessionState,
        round: Int,
        call: ExtractedFunctionCall,
    ): ModelFunctionResponse {
        val start = clock.millis()
        val result = PartnerTools.execute(call.name, call.args)
        result.partnerAction?.let(session.partnerActions::add)
        session.toolCallTraces.add(
            ToolCallTrace(
                round = round,
                tool = call.name,
                owner = ToolOwner.SERVER,
                args = call.args,
                errorCode = result.errorCode,
                latencyMillis = (clock.millis() - start).coerceAtLeast(0L),
            )
        )
        return ModelFunctionResponse(
            sdkCallId = call.sdkCallId,
            name = call.name,
            response = result.response,
        )
    }

    private fun runModelLoop(
        session: SessionState,
        gateway: ModelGateway,
    ): ChatTurnResponse {
        while (true) {
            val nextRound = session.toolRoundsExecuted + 1
            val modelResponse =
                try {
                    gateway.generate(
                        ModelTurnRequest(
                            model = config.model,
                            systemInstruction = session.systemInstruction,
                            contents = session.history.toList(),
                            toolDeclarations = session.toolDeclarations,
                            enableMapsGrounding = config.enableMapsGrounding,
                            roundNumber = nextRound,
                            nextStop = session.nextStop,
                        )
                    )
                } catch (e: ModelGatewayException) {
                    val errorTrace =
                        AgentTrace(
                            query = session.query,
                            toolCalls = session.toolCallTraces.toList(),
                            toolRounds = session.toolRoundsExecuted,
                            pendingToolCalls = 0,
                            outcome = TurnOutcome.FAILED,
                            answer = null,
                            errorType = (e.cause ?: e).javaClass.simpleName,
                            latencyMillis = (clock.millis() - session.startedAtMillis).coerceAtLeast(0L),
                        )
                    logTrace(session.sessionId, errorTrace)
                    throw e
                }

            session.addGroundingSources(modelResponse.groundingSources)

            val calls = modelResponse.functionCalls
            if (calls.isEmpty()) {
                val answer = modelResponse.text?.takeIf { it.isNotBlank() }
                val outcome = if (answer != null) TurnOutcome.ANSWERED else TurnOutcome.NO_ANSWER
                val finalAnswer = answer ?: NO_ANSWER_FALLBACK
                val trace =
                    AgentTrace(
                        query = session.query,
                        toolCalls = session.toolCallTraces.toList(),
                        toolRounds = session.toolRoundsExecuted,
                        pendingToolCalls = 0,
                        outcome = outcome,
                        answer = finalAnswer,
                        latencyMillis = (clock.millis() - session.startedAtMillis).coerceAtLeast(0L),
                    )
                logTrace(session.sessionId, trace)
                return ChatTurnResponse(
                    sessionId = session.sessionId,
                    round = session.toolRoundsExecuted,
                    status = TurnStatus.DONE,
                    outcome = outcome,
                    answer = finalAnswer,
                    partnerActions = session.partnerActions.toList(),
                    groundingSources = session.groundingSources,
                    trace = trace,
                )
            }

            // Enforce MAX_TOOL_ROUNDS guard.
            if (nextRound > MAX_TOOL_ROUNDS) {
                val trace =
                    AgentTrace(
                        query = session.query,
                        toolCalls = session.toolCallTraces.toList(),
                        toolRounds = session.toolRoundsExecuted,
                        pendingToolCalls = calls.size,
                        outcome = TurnOutcome.UNFINISHED,
                        answer = UNFINISHED_MESSAGE,
                        latencyMillis = (clock.millis() - session.startedAtMillis).coerceAtLeast(0L),
                    )
                logTrace(session.sessionId, trace)
                return ChatTurnResponse(
                    sessionId = session.sessionId,
                    round = session.toolRoundsExecuted,
                    status = TurnStatus.DONE,
                    outcome = TurnOutcome.UNFINISHED,
                    answer = UNFINISHED_MESSAGE,
                    partnerActions = session.partnerActions.toList(),
                    groundingSources = session.groundingSources,
                    trace = trace,
                )
            }

            // Retain exact verbatim SDK Content returned by Gemini (critical for Gemini 3
            // thoughtSignature continuity).
            val rawModelContent =
                modelResponse.rawModelContent
                    ?: throw ModelGatewayException("Model emitted function calls without Content.")
            session.history.add(rawModelContent)

            val clientCalls = calls.filter { !PartnerTools.isServerTool(it.name) }
            if (clientCalls.isEmpty()) {
                // Server-only round: execute all server tools immediately and continue looping
                // in the same HTTP call without pausing.
                val responses = calls.map { call -> executeServerCallNow(session, nextRound, call) }
                session.history.add(GeminiModelGateway.buildFunctionResponseContent(responses))
                session.toolRoundsExecuted = nextRound
                continue
            }

            // Mixed or client-only round:
            // - Read-only server tools run immediately.
            // - Side-effect server tools are HELD until /api/chat/tool-results arrives.
            val readOnlyResponses = LinkedHashMap<String, ModelFunctionResponse>()
            val heldSideEffects = mutableListOf<ExtractedFunctionCall>()
            for (call in calls) {
                if (PartnerTools.isServerTool(call.name)) {
                    if (PartnerTools.isSideEffectTool(call.name)) {
                        heldSideEffects.add(call)
                    } else {
                        readOnlyResponses[call.callId] = executeServerCallNow(session, nextRound, call)
                    }
                }
            }

            val expectedClientCalls = LinkedHashMap<String, ExtractedFunctionCall>(clientCalls.size)
            for (clientCall in clientCalls) {
                expectedClientCalls[clientCall.callId] = clientCall
            }

            session.pendingRound =
                PendingRoundState(
                    round = nextRound,
                    allCallsInOrder = calls,
                    expectedClientCalls = expectedClientCalls,
                    readOnlyServerResponses = readOnlyResponses,
                    heldSideEffectCalls = heldSideEffects,
                )

            return ChatTurnResponse(
                sessionId = session.sessionId,
                round = nextRound,
                status = TurnStatus.NEEDS_TOOL_RESULTS,
                toolCalls =
                    clientCalls.map { call ->
                        ToolCallRequest(
                            callId = call.callId,
                            name = call.name,
                            args = call.args,
                        )
                    },
                partnerActions = session.partnerActions.toList(),
            )
        }
    }

    private fun logTrace(sessionId: String, trace: AgentTrace) {
        logger.info("agent_trace sessionId={} {}", sessionId, ProtocolJson.encodeToString(trace))
    }

    companion object {
        const val MAX_TOOL_ROUNDS = 5
        const val STOP_NAVIGATION_TOOL = "stopNavigation"
        const val UNFINISHED_MESSAGE = "Sorry, I couldn't finish that."
        const val NO_ANSWER_FALLBACK = "Sorry, I couldn't get an answer for that."
        const val TOOLS_UNAVAILABLE_MESSAGE = "Navigation assistant tools are currently unavailable."
    }
}

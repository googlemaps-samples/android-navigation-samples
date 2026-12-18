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
        if (query.length > MAX_QUERY_LENGTH) {
            throw InvalidRequestException("Query exceeds maximum length of $MAX_QUERY_LENGTH characters.")
        }

        val normalizedRequestId = request.requestId?.trim()?.takeIf { it.isNotEmpty() }
        if (normalizedRequestId != null && normalizedRequestId.length > MAX_REQUEST_ID_LENGTH) {
            throw InvalidRequestException(
                "requestId exceeds maximum length of $MAX_REQUEST_ID_LENGTH characters."
            )
        }

        val validatedClientTools = validateClientTools(request.clientTools)
        val gateway = modelGateway ?: throw ApiKeyMissingException()

        val locale = PromptBuilder.parseLocale(request.locale)
        val systemInstruction =
            PromptBuilder.buildSystemInstruction(
                useMiles = PromptBuilder.useMiles(locale),
                navigationToolsAvailable = validatedClientTools.isNotEmpty(),
            )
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
        val allToolDeclarations = validatedClientTools + PartnerTools.descriptors
        val session =
            sessionStore.getOrPutByRequestId(normalizedRequestId) {
                SessionState(
                    sessionId = sessionIdGenerator(),
                    startedAtMillis = startedAt,
                    lastTouchedAtMillis = startedAt,
                    query = query,
                    systemInstruction = systemInstruction,
                    toolDeclarations = allToolDeclarations,
                    history = mutableListOf(GeminiModelGateway.buildUserTextContent(userPrompt)),
                    nextStop = validNextStop,
                    requestId = normalizedRequestId,
                ).apply {
                    resumableAfterRound = 0
                }
            }

        return synchronized(session.lock) {
            // Idempotent retry on /api/chat/start: return the exact initial response if already
            // produced for this requestId without re-running Gemini or server tools.
            session.roundResponseCache[0]?.let { cached ->
                return@synchronized cached
            }
            val response = runModelLoop(session, gateway)
            session.resumableAfterRound = null
            session.roundResponseCache[0] = response
            response
        }
    }

    private fun validateClientTools(
        clientTools: List<ClientToolDescriptor>,
    ): List<ClientToolDescriptor> {
        if (clientTools.size > MAX_CLIENT_TOOLS) {
            throw InvalidRequestException(
                "clientTools exceeds maximum count of $MAX_CLIENT_TOOLS."
            )
        }
        val seenNames = HashSet<String>(clientTools.size)
        return clientTools.map { descriptor ->
            val trimmedName = descriptor.name.trim()
            if (trimmedName.isEmpty()) {
                throw InvalidRequestException("Client tool name must not be blank.")
            }
            if (trimmedName.length > MAX_TOOL_NAME_LENGTH || !TOOL_NAME_REGEX.matches(trimmedName)) {
                throw InvalidRequestException("Invalid client tool name '$trimmedName'.")
            }
            if (!seenNames.add(trimmedName)) {
                throw InvalidRequestException("Duplicate client tool name '$trimmedName'.")
            }
            if (PartnerTools.isServerTool(trimmedName)) {
                throw InvalidRequestException(
                    "Client tool '$trimmedName' collides with a server partner tool."
                )
            }
            if (descriptor.description.length > MAX_TOOL_DESCRIPTION_LENGTH) {
                throw InvalidRequestException(
                    "Description for tool '$trimmedName' exceeds $MAX_TOOL_DESCRIPTION_LENGTH characters."
                )
            }
            if (descriptor.parameterSchemaJson.length > MAX_SCHEMA_JSON_LENGTH) {
                throw InvalidRequestException(
                    "parameterSchemaJson for tool '$trimmedName' exceeds $MAX_SCHEMA_JSON_LENGTH characters."
                )
            }
            val normalized =
                if (trimmedName == descriptor.name) descriptor else descriptor.copy(name = trimmedName)
            try {
                GeminiModelGateway.buildFunctionDeclaration(normalized)
            } catch (e: IllegalArgumentException) {
                throw InvalidRequestException(
                    e.message ?: "Invalid parameterSchemaJson for tool '$trimmedName'."
                )
            }
            normalized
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

            // Never blindly execute side-effect server tools from a mixed round before Gemini has
            // seen the live navigation tool results. Return NOT_EXECUTED so Gemini can inspect the
            // phone results first and re-issue the side-effect tool in the next round if needed.
            val heldSideEffectResponses = LinkedHashMap<String, ModelFunctionResponse>()
            for (heldCall in pending.heldSideEffectCalls) {
                heldSideEffectResponses[heldCall.callId] =
                    buildDeferredSideEffectResponse(
                        session = session,
                        round = pending.round,
                        call = heldCall,
                    )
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

    private fun buildDeferredSideEffectResponse(
        session: SessionState,
        round: Int,
        call: ExtractedFunctionCall,
    ): ModelFunctionResponse {
        val deferredJson = buildJsonObject {
            put("status", STATUS_NOT_EXECUTED)
            put("errorCode", ERROR_DEFERRED_FOR_LIVE_DATA)
            put(
                "message",
                "Deferred because live navigation tool calls ran in the same round. " +
                    "Review the navigation tool results first and re-issue ${call.name} only if appropriate.",
            )
        }
        session.toolCallTraces.add(
            ToolCallTrace(
                round = round,
                tool = call.name,
                owner = ToolOwner.SERVER,
                args = call.args,
                errorCode = ERROR_DEFERRED_FOR_LIVE_DATA,
                latencyMillis = 0L,
            )
        )
        return ModelFunctionResponse(
            sdkCallId = call.sdkCallId,
            name = call.name,
            response = deferredJson,
        )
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
                            enableMapsGrounding =
                                config.enableMapsGrounding && !session.mapsGroundingFallback,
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
                    logTrace(session.sessionId, errorTrace, session.groundingSources.size)
                    throw e
                }

            session.addGroundingSources(modelResponse.groundingSources)
            if (modelResponse.mapsGroundingFallback) {
                session.mapsGroundingFallback = true
            }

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
                logTrace(session.sessionId, trace, session.groundingSources.size)
                return ChatTurnResponse(
                    sessionId = session.sessionId,
                    round = session.toolRoundsExecuted,
                    status = TurnStatus.DONE,
                    outcome = outcome,
                    answer = finalAnswer,
                    partnerActions = session.partnerActions.toList(),
                    groundingSources = session.groundingSources,
                    mapsGroundingFallback = session.mapsGroundingFallback,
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
                logTrace(session.sessionId, trace, session.groundingSources.size)
                return ChatTurnResponse(
                    sessionId = session.sessionId,
                    round = session.toolRoundsExecuted,
                    status = TurnStatus.DONE,
                    outcome = TurnOutcome.UNFINISHED,
                    answer = UNFINISHED_MESSAGE,
                    partnerActions = session.partnerActions.toList(),
                    groundingSources = session.groundingSources,
                    mapsGroundingFallback = session.mapsGroundingFallback,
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
            // - Side-effect server tools are deferred (returned as NOT_EXECUTED once phone results
            //   arrive) so Gemini sees live navigation data before deciding whether to re-issue them.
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

    private fun logTrace(
        sessionId: String,
        trace: AgentTrace,
        groundingSourceCount: Int,
    ) {
        val toolNames = trace.toolCalls.joinToString(",") { it.tool }
        logger.info(
            "agent_turn sessionId={} outcome={} toolRounds={} tools=[{}] groundingSources={} errorType={} latencyMs={}",
            sessionId,
            trace.outcome,
            trace.toolRounds,
            toolNames,
            groundingSourceCount,
            trace.errorType ?: "none",
            trace.latencyMillis,
        )
        if (config.logConversationContent) {
            logger.info("agent_trace sessionId={} {}", sessionId, ProtocolJson.encodeToString(trace))
        }
    }

    companion object {
        const val MAX_TOOL_ROUNDS = 5
        const val MAX_QUERY_LENGTH = 2_000
        const val MAX_REQUEST_ID_LENGTH = 128
        const val MAX_CLIENT_TOOLS = 20
        const val MAX_TOOL_NAME_LENGTH = 64
        const val MAX_TOOL_DESCRIPTION_LENGTH = 4_000
        const val MAX_SCHEMA_JSON_LENGTH = 16_384
        private val TOOL_NAME_REGEX = Regex("^[A-Za-z_][A-Za-z0-9_.-]*$")

        const val STATUS_NOT_EXECUTED = "NOT_EXECUTED"
        const val ERROR_DEFERRED_FOR_LIVE_DATA = "DEFERRED_FOR_LIVE_DATA"
        const val UNFINISHED_MESSAGE = "Sorry, I couldn't finish that."
        const val NO_ANSWER_FALLBACK = "Sorry, I couldn't get an answer for that."
    }
}

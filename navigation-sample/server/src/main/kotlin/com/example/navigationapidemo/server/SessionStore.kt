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
import java.time.Clock
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

/** State of a paused round awaiting phone (`ToolExecutor`) tool results. */
data class PendingRoundState(
    val round: Int,
    val allCallsInOrder: List<ExtractedFunctionCall>,
    val expectedClientCalls: Map<String, ExtractedFunctionCall>,
    val readOnlyServerResponses: Map<String, ModelFunctionResponse>,
    val heldSideEffectCalls: List<ExtractedFunctionCall>,
)

/**
 * In-memory turn state for a single navigation question.
 *
 * Stores verbatim SDK [Content] history (preserving Gemini 3 `thoughtSignature` bytes) and caches
 * per-round responses so network retries on `/api/chat/tool-results` are idempotent and never
 * re-execute side-effect partner tools.
 */
class SessionState(
    val sessionId: String,
    val startedAtMillis: Long,
    @Volatile var lastTouchedAtMillis: Long,
    val query: String,
    val systemInstruction: String,
    val toolDeclarations: List<ClientToolDescriptor>,
    val history: MutableList<Content>,
    val nextStop: NextStopContext? = null,
    val requestId: String? = null,
) {
    val lock: Any = Any()
    var pendingRound: PendingRoundState? = null
    var resumableAfterRound: Int? = null
    var toolRoundsExecuted: Int = 0
    var mapsGroundingFallback: Boolean = false
    val partnerActions: MutableList<PartnerAction> = mutableListOf()
    private val groundingSourcesByUri: LinkedHashMap<String, GroundingSource> = linkedMapOf()
    val groundingSources: List<GroundingSource>
        get() = groundingSourcesByUri.values.toList()
    val toolCallTraces: MutableList<ToolCallTrace> = mutableListOf()
    val roundResponseCache: MutableMap<Int, ChatTurnResponse> = mutableMapOf()

    /** Adds [sources] to this turn, deduplicating by [GroundingSource.uri] while preserving order. */
    fun addGroundingSources(sources: List<GroundingSource>) {
        for (source in sources) {
            val uri = source.uri.trim()
            if (uri.isEmpty()) continue
            val normalized = if (uri == source.uri) source else source.copy(uri = uri)
            val existing = groundingSourcesByUri[uri]
            if (existing == null) {
                groundingSourcesByUri[uri] = normalized
            } else if (existing.placeId == null && normalized.placeId != null) {
                groundingSourcesByUri[uri] = existing.copy(placeId = normalized.placeId)
            }
        }
    }
}

/**
 * In-memory TTL store for active multi-round turns.
 *
 * Single-process in-memory store for local development. For horizontally scaled production
 * deployments, replace this store with Redis or another shared low-latency store.
 */
class SessionStore(
    private val ttl: Duration = DEFAULT_TTL,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val sessions = ConcurrentHashMap<String, SessionState>()
    private val sessionsByRequestId = ConcurrentHashMap<String, SessionState>()

    fun put(session: SessionState) {
        evictExpired()
        session.lastTouchedAtMillis = clock.millis()
        sessions[session.sessionId] = session
        session.requestId?.takeIf { it.isNotBlank() }?.let { requestId ->
            sessionsByRequestId[requestId] = session
        }
    }

    /**
     * Atomically returns an active session already associated with [requestId], or registers and
     * returns a new session produced by [factory].
     */
    fun getOrPutByRequestId(requestId: String?, factory: () -> SessionState): SessionState {
        evictExpired()
        val normalizedRequestId = requestId?.trim()?.takeIf { it.isNotEmpty() }
        if (normalizedRequestId == null) {
            val created = factory()
            put(created)
            return created
        }

        val now = clock.millis()
        val existing = sessionsByRequestId[normalizedRequestId]
        if (existing != null) {
            if (!isExpired(existing, now)) {
                existing.lastTouchedAtMillis = now
                return existing
            }
            sessionsByRequestId.remove(normalizedRequestId, existing)
            sessions.remove(existing.sessionId, existing)
        }

        val candidate = factory()
        candidate.lastTouchedAtMillis = now
        val raced = sessionsByRequestId.putIfAbsent(normalizedRequestId, candidate)
        if (raced != null && !isExpired(raced, now)) {
            raced.lastTouchedAtMillis = now
            return raced
        }
        if (raced != null) {
            sessionsByRequestId[normalizedRequestId] = candidate
        }
        sessions[candidate.sessionId] = candidate
        return candidate
    }

    fun get(sessionId: String): SessionState? {
        evictExpired()
        val session = sessions[sessionId] ?: return null
        if (isExpired(session, clock.millis())) {
            sessions.remove(sessionId, session)
            session.requestId?.let { sessionsByRequestId.remove(it, session) }
            return null
        }
        session.lastTouchedAtMillis = clock.millis()
        return session
    }

    fun getByRequestId(requestId: String): SessionState? {
        evictExpired()
        val session = sessionsByRequestId[requestId] ?: return null
        if (isExpired(session, clock.millis())) {
            sessionsByRequestId.remove(requestId, session)
            sessions.remove(session.sessionId, session)
            return null
        }
        session.lastTouchedAtMillis = clock.millis()
        return session
    }

    fun evictExpired() {
        val now = clock.millis()
        val iterator = sessions.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (isExpired(entry.value, now)) {
                iterator.remove()
                entry.value.requestId?.let { sessionsByRequestId.remove(it, entry.value) }
            }
        }
        val reqIterator = sessionsByRequestId.entries.iterator()
        while (reqIterator.hasNext()) {
            val entry = reqIterator.next()
            if (isExpired(entry.value, now)) {
                reqIterator.remove()
            }
        }
    }

    fun size(): Int {
        evictExpired()
        return sessions.size
    }

    private fun isExpired(session: SessionState, nowMillis: Long): Boolean =
        nowMillis - session.lastTouchedAtMillis >= ttl.toMillis()

    companion object {
        val DEFAULT_TTL: Duration = Duration.ofMinutes(2)
    }
}


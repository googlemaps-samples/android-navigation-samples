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

/**
 * Single completed assistant turn held strictly in memory for the current navigation session.
 *
 * Never persisted to disk, `SharedPreferences`, or `Bundle` state.
 */
data class AgentTranscriptTurn(
    val id: Long,
    val query: String,
    val answer: String,
    val partnerActions: List<PartnerActionPayload> = emptyList(),
    val groundingSources: List<GroundingSourcePayload> = emptyList(),
) {
    val isMapsGrounded: Boolean
        get() = groundingSources.isNotEmpty()
}

/**
 * In-memory-only transcript store scoped to the active navigation session.
 *
 * Cleared whenever a new navigation session starts or the hosting activity is destroyed; never
 * written to `SharedPreferences`, local storage, or saved instance state.
 */
class AgentTranscriptStore {
    private val turns = mutableListOf<AgentTranscriptTurn>()
    private var nextId: Long = 1L

    fun appendTurn(
        query: String,
        answer: String,
        partnerActions: List<PartnerActionPayload> = emptyList(),
        groundingSources: List<GroundingSourcePayload> = emptyList(),
    ): AgentTranscriptTurn {
        val turn =
            AgentTranscriptTurn(
                id = nextId++,
                query = query.trim(),
                answer = answer,
                partnerActions = partnerActions.toList(),
                groundingSources = normalizeGroundingSources(groundingSources),
            )
        turns.add(turn)
        return turn
    }

    fun turns(): List<AgentTranscriptTurn> = turns.toList()

    fun latestTurn(): AgentTranscriptTurn? = turns.lastOrNull()

    fun turnCount(): Int = turns.size

    fun hasGroundedTurns(): Boolean = turns.any { it.isMapsGrounded }

    fun clear() {
        turns.clear()
    }

    companion object {
        /** Deduplicates grounding sources by trimmed URI while preserving order and ignoring blanks. */
        fun normalizeGroundingSources(
            sources: List<GroundingSourcePayload>,
        ): List<GroundingSourcePayload> {
            val byUri = LinkedHashMap<String, GroundingSourcePayload>(sources.size)
            for (source in sources) {
                val uri = source.uri.trim()
                if (uri.isEmpty()) continue
                val title = source.title.trim().ifEmpty { uri }
                val placeId = source.placeId?.trim()?.takeIf { it.isNotEmpty() }
                val existing = byUri[uri]
                if (existing == null) {
                    byUri[uri] = GroundingSourcePayload(title = title, uri = uri, placeId = placeId)
                } else if (existing.placeId == null && placeId != null) {
                    byUri[uri] = existing.copy(placeId = placeId)
                }
            }
            return byUri.values.toList()
        }

        /**
         * Returns true only for external `http://` or `https://` URIs with a non-empty authority,
         * preventing unsafe intent scheme launches when opening a grounding source.
         */
        fun isAllowedSourceUri(uri: String): Boolean {
            val trimmed = uri.trim()
            val afterScheme =
                when {
                    trimmed.startsWith("https://", ignoreCase = true) -> trimmed.substring(8)
                    trimmed.startsWith("http://", ignoreCase = true) -> trimmed.substring(7)
                    else -> return false
                }
            if (afterScheme.isEmpty()) return false
            val hostPart = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
            return hostPart.isNotEmpty() && hostPart.none { it.isWhitespace() }
        }
    }
}

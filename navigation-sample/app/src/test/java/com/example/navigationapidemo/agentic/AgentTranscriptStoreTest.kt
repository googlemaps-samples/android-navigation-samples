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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentTranscriptStoreTest {

    @Test
    fun maintainsInMemoryTurnOrderDeduplicatesSourcesAndClearsOnSessionReset() {
        val store = AgentTranscriptStore()
        assertEquals(0, store.turnCount())
        assertNull(store.latestTurn())
        assertFalse(store.hasGroundedTurns())

        val turn1 =
            store.appendTurn(
                query = "  How is traffic? ",
                answer = "Traffic is light along your route.",
            )
        assertEquals("How is traffic?", turn1.query)
        assertFalse(turn1.isMapsGrounded)
        assertFalse(store.hasGroundedTurns())

        val turn2 =
            store.appendTurn(
                query = "Where is the drop-off entrance?",
                answer = "The entrance is on the alley side of Tartine Bakery.",
                groundingSources =
                    listOf(
                        GroundingSourcePayload(
                            title = "Tartine Bakery",
                            uri = "https://maps.google.com/?cid=12345",
                            placeId = null,
                        ),
                        GroundingSourcePayload(
                            title = "Tartine Duplicate",
                            uri = "https://maps.google.com/?cid=12345",
                            placeId = "places/ChIJ12345",
                        ),
                        GroundingSourcePayload(
                            title = "  ",
                            uri = "https://www.google.com/maps/reviews/r1",
                        ),
                        GroundingSourcePayload(
                            title = "Blank URI Ignored",
                            uri = "   ",
                        ),
                    ),
            )

        assertTrue(turn2.isMapsGrounded)
        assertTrue(store.hasGroundedTurns())
        assertEquals(2, store.turnCount())
        assertEquals(turn2, store.latestTurn())
        assertEquals(listOf(turn1, turn2), store.turns())
        assertEquals(
            listOf(
                GroundingSourcePayload(
                    title = "Tartine Bakery",
                    uri = "https://maps.google.com/?cid=12345",
                    placeId = "places/ChIJ12345",
                ),
                GroundingSourcePayload(
                    title = "https://www.google.com/maps/reviews/r1",
                    uri = "https://www.google.com/maps/reviews/r1",
                    placeId = null,
                ),
            ),
            turn2.groundingSources,
        )

        store.clear()
        assertEquals(0, store.turnCount())
        assertNull(store.latestTurn())
        assertFalse(store.hasGroundedTurns())
        assertTrue(store.turns().isEmpty())
    }

    @Test
    fun isAllowedSourceUriPermitsOnlyHttpAndHttpsWithNonEmptyHost() {
        assertTrue(AgentTranscriptStore.isAllowedSourceUri("https://maps.google.com/?cid=12345"))
        assertTrue(AgentTranscriptStore.isAllowedSourceUri("https://www.google.com/maps/place/foo"))
        assertTrue(AgentTranscriptStore.isAllowedSourceUri("http://maps.google.com/?q=test"))

        assertFalse(AgentTranscriptStore.isAllowedSourceUri(""))
        assertFalse(AgentTranscriptStore.isAllowedSourceUri("https://"))
        assertFalse(AgentTranscriptStore.isAllowedSourceUri("https://maps google.com/test"))
        assertFalse(AgentTranscriptStore.isAllowedSourceUri("javascript:alert(1)"))
        assertFalse(AgentTranscriptStore.isAllowedSourceUri("file:///etc/passwd"))
        assertFalse(AgentTranscriptStore.isAllowedSourceUri("intent://scan/#Intent;end"))
    }
}

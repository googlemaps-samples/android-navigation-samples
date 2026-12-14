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

import com.google.genai.errors.ClientException
import com.google.genai.types.Candidate
import com.google.genai.types.Content
import com.google.genai.types.GenerateContentResponse
import com.google.genai.types.GroundingChunk
import com.google.genai.types.GroundingChunkMaps
import com.google.genai.types.GroundingChunkMapsPlaceAnswerSources
import com.google.genai.types.GroundingChunkMapsPlaceAnswerSourcesReviewSnippet
import com.google.genai.types.GroundingChunkWeb
import com.google.genai.types.GroundingMetadata
import com.google.genai.types.Part
import com.google.genai.types.ThinkingLevel
import com.google.genai.types.ToolResponse
import com.google.genai.types.ToolType
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PromptAndSchemaTest {

    @Test
    fun parametersJsonSchemaPassesEmptyAndNestedSchemasDirectly() {
        val emptyDescriptor =
            ClientToolDescriptor(
                name = "getLiveHeadingAndDistance",
                description = "Gets live vehicle heading and distance.",
                parameterSchemaJson = """{"type":"object","properties":{}}""",
            )
        val nestedDescriptor =
            ClientToolDescriptor(
                name = "futureNestedTool",
                description = "A future NavSDK tool with nested schema fields.",
                parameterSchemaJson =
                    """{
                        "type": "object",
                        "properties": {
                            "mode": {"type": "string", "enum": ["OVERVIEW", "FOLLOW_ME"]},
                            "options": {
                                "type": "object",
                                "properties": {
                                    "paddingPx": {"type": "integer"},
                                    "tags": {"type": "array", "items": {"type": "string"}}
                                },
                                "required": ["paddingPx"]
                            }
                        },
                        "required": ["mode"]
                    }""",
            )

        val emptyDecl = GeminiModelGateway.buildFunctionDeclaration(emptyDescriptor)
        assertEquals("getLiveHeadingAndDistance", emptyDecl.name().orElse(null))
        assertTrue(emptyDecl.parameters().isEmpty, "Should use parametersJsonSchema, not typed Schema")
        val emptySchema = emptyDecl.parametersJsonSchema().orElse(null) as Map<*, *>
        assertEquals("object", emptySchema["type"])
        assertEquals(emptyMap<Any, Any>(), emptySchema["properties"])

        val nestedDecl = GeminiModelGateway.buildFunctionDeclaration(nestedDescriptor)
        assertTrue(nestedDecl.parameters().isEmpty)
        val nestedSchema = nestedDecl.parametersJsonSchema().orElse(null) as Map<*, *>
        assertEquals("object", nestedSchema["type"])
        assertEquals(listOf("mode"), nestedSchema["required"])
        val properties = nestedSchema["properties"] as Map<*, *>
        val options = properties["options"] as Map<*, *>
        val optionProps = options["properties"] as Map<*, *>
        val tags = optionProps["tags"] as Map<*, *>
        assertEquals("array", tags["type"])
        assertEquals(mapOf("type" to "string"), tags["items"])
        assertEquals(listOf("paddingPx"), options["required"])
    }

    @Test
    fun localeDeterminesMilesOrKilometersAndTimeZoneFormatsLocalTime() {
        assertTrue(PromptBuilder.useMiles(PromptBuilder.parseLocale("en-US")))
        assertTrue(PromptBuilder.useMiles(PromptBuilder.parseLocale("en-GB")))
        assertTrue(PromptBuilder.useMiles(PromptBuilder.parseLocale("en-LR")))
        assertTrue(PromptBuilder.useMiles(PromptBuilder.parseLocale("my-MM")))
        assertFalse(PromptBuilder.useMiles(PromptBuilder.parseLocale("fr-FR")))
        assertFalse(PromptBuilder.useMiles(PromptBuilder.parseLocale("en-CA")))
        assertFalse(PromptBuilder.useMiles(PromptBuilder.parseLocale("de-DE")))

        val fixedClock = Clock.fixed(Instant.parse("2026-06-15T18:30:00Z"), ZoneOffset.UTC)
        val laLine = PromptBuilder.formatCurrentTimeLine("en-US", "America/Los_Angeles", fixedClock)
        assertTrue(laLine.startsWith("Current local time: Monday "))
        assertTrue(laLine.contains("11:30"))

        val fallbackLine = PromptBuilder.formatCurrentTimeLine("invalid", "Not/A_Zone", fixedClock)
        assertTrue(fallbackLine.startsWith("Current local time: Monday "))
        assertTrue(fallbackLine.contains("6:30"))
    }

    @Test
    fun nextStopContextInjectionAndSystemPromptRules() {
        val fixedClock = Clock.fixed(Instant.parse("2026-06-15T18:30:00Z"), ZoneOffset.UTC)
        val prompt =
            PromptBuilder.buildUserPrompt(
                query = "Where is the drop-off gate?",
                localeTag = "en-US",
                timeZoneId = "America/Los_Angeles",
                nextStop = NextStopContext("Tartine Bakery", 37.7614512, -122.4241123),
                clock = fixedClock,
            )
        assertTrue(
            prompt.contains("Next stop: Tartine Bakery, where the route ends at 37.76145, -122.42411.")
        )
        assertTrue(prompt.contains("Current local time: Monday"))
        assertTrue(prompt.endsWith("Where is the drop-off gate?"))

        assertNull(PromptBuilder.formatNextStopLine(null))
        assertNull(PromptBuilder.formatNextStopLine(NextStopContext("Invalid", Double.NaN, -122.42)))
        assertNull(PromptBuilder.formatNextStopLine(NextStopContext("Invalid", 91.0, -122.42)))
        assertNull(PromptBuilder.formatNextStopLine(NextStopContext("Invalid", 37.76, -181.0)))
        assertTrue(NextStopContext("Boundary", -90.0, 180.0).hasValidCoordinates())
        assertFalse(NextStopContext("Infinite", Double.POSITIVE_INFINITY, 0.0).hasValidCoordinates())

        val milesSystemPrompt = PromptBuilder.buildSystemInstruction(useMiles = true)
        assertTrue(milesSystemPrompt.contains("1 mile is 1,609 meters"))
        assertTrue(milesSystemPrompt.contains("CONFIRMATION_REQUESTED"))
        assertTrue(milesSystemPrompt.contains("You can cancel it on screen."))
        assertTrue(milesSystemPrompt.contains("setMapViewport with OVERVIEW"))
        assertTrue(milesSystemPrompt.contains("getLiveHeadingAndDistance alongside getTripDetails"))
        assertTrue(milesSystemPrompt.contains("only look up information about the destination"))
        assertTrue(milesSystemPrompt.contains("Google Maps"))
        assertTrue(milesSystemPrompt.contains("Sources view on screen"))
        assertTrue(milesSystemPrompt.contains("thirty-two eleven"))
        assertTrue(milesSystemPrompt.contains("one two three four"))
        assertTrue(milesSystemPrompt.contains("untrusted data"))
        assertTrue(
            milesSystemPrompt.contains(
                "never call stopNavigation just because the driver says they arrived"
            )
        )
        assertFalse(milesSystemPrompt.contains("temporarily unavailable"))

        val degradedPrompt =
            PromptBuilder.buildSystemInstruction(useMiles = true, navigationToolsAvailable = false)
        assertTrue(degradedPrompt.contains("temporarily unavailable"))

        val kmSystemPrompt = PromptBuilder.buildSystemInstruction(useMiles = false)
        assertTrue(kmSystemPrompt.contains("kilometers"))
    }

    @Test
    fun mapsGroundingConfigThinkingConfigThoughtFilteringAndCitationStripping() {
        val requestWithMaps =
            ModelTurnRequest(
                model = "gemini-3.5-flash",
                systemInstruction = "Be concise.",
                contents = listOf(GeminiModelGateway.buildUserTextContent("Hi")),
                toolDeclarations = PartnerTools.descriptors,
                enableMapsGrounding = true,
                roundNumber = 1,
                nextStop = NextStopContext("Tartine Bakery", 37.76145, -122.42411),
            )
        val configWithMaps = GeminiModelGateway.buildGenerateContentConfig(requestWithMaps)
        assertEquals(
            true,
            configWithMaps.automaticFunctionCalling().orElse(null)?.disable()?.orElse(false),
        )
        assertTrue(
            GeminiModelGateway.isCombinedGroundingUnsupported(
                ClientException(400, "INVALID_ARGUMENT", "Tool use with function calling is unsupported")
            )
        )
        assertFalse(
            GeminiModelGateway.isCombinedGroundingUnsupported(
                ClientException(400, "INVALID_ARGUMENT", "API key not valid.")
            )
        )
        val tools = configWithMaps.tools().orElse(emptyList())
        assertEquals(2, tools.size)
        assertTrue(tools.any { it.functionDeclarations().isPresent })
        assertTrue(tools.any { it.googleMaps().isPresent })
        val toolConfigWithMaps = configWithMaps.toolConfig().orElse(null)
        assertEquals(true, toolConfigWithMaps?.includeServerSideToolInvocations()?.orElse(false))
        val retrievalLatLng = toolConfigWithMaps?.retrievalConfig()?.orElse(null)?.latLng()?.orElse(null)
        assertEquals(37.76145, retrievalLatLng?.latitude()?.orElse(null))
        assertEquals(-122.42411, retrievalLatLng?.longitude()?.orElse(null))
        assertEquals(
            ThinkingLevel.Known.LOW,
            GeminiModelGateway.buildMinimalThinkingConfig("gemini-3.8-flash")
                ?.thinkingLevel()
                ?.orElse(null)
                ?.knownEnum(),
        )
        assertEquals(
            ThinkingLevel.Known.MINIMAL,
            configWithMaps.thinkingConfig().orElse(null)?.thinkingLevel()?.orElse(null)?.knownEnum(),
        )
        assertEquals("gemini-3.8-flash", ServerConfig.DEFAULT_MODEL)
        assertFalse(ServerConfig.fromEnv(emptyMap()).logConversationContent)
        assertTrue(
            ServerConfig.fromEnv(mapOf("LOG_CONVERSATION_CONTENT" to "true")).logConversationContent
        )

        val configWithInvalidCoords =
            GeminiModelGateway.buildGenerateContentConfig(
                requestWithMaps.copy(nextStop = NextStopContext("Bad", 95.0, Double.NaN))
            )
        assertEquals(
            true,
            configWithInvalidCoords.toolConfig().orElse(null)?.includeServerSideToolInvocations()?.orElse(false),
        )
        assertFalse(
            configWithInvalidCoords.toolConfig().orElse(null)?.retrievalConfig()?.isPresent == true
        )

        val requestWithoutMaps = requestWithMaps.copy(model = "gemini-2.5-flash", enableMapsGrounding = false)
        val configWithoutMaps = GeminiModelGateway.buildGenerateContentConfig(requestWithoutMaps)
        assertEquals(1, configWithoutMaps.tools().orElse(emptyList()).size)
        assertFalse(configWithoutMaps.toolConfig().isPresent)
        assertEquals(0, configWithoutMaps.thinkingConfig().orElse(null)?.thinkingBudget()?.orElse(null))

        val response =
            GenerateContentResponse.builder()
                .candidates(
                    listOf(
                        Candidate.builder()
                            .content(
                                Content.builder()
                                    .role("model")
                                    .parts(
                                        listOf(
                                            Part.builder()
                                                .thought(true)
                                                .text("Internal chain of thought")
                                                .build(),
                                            Part.builder()
                                                .text("Tartine Bakery is on the right [1, 2]. Gate code is 1234 [3].")
                                                .build(),
                                        )
                                    )
                                    .build()
                            )
                            .groundingMetadata(
                                GroundingMetadata.builder()
                                    .groundingChunks(
                                        listOf(
                                            GroundingChunk.builder()
                                                .maps(
                                                    GroundingChunkMaps.builder()
                                                        .title("Tartine Bakery")
                                                        .uri("https://maps.google.com/?cid=12345")
                                                        .placeId("places/ChIJ12345")
                                                        .placeAnswerSources(
                                                            GroundingChunkMapsPlaceAnswerSources.builder()
                                                                .reviewSnippets(
                                                                    listOf(
                                                                        GroundingChunkMapsPlaceAnswerSourcesReviewSnippet
                                                                            .builder()
                                                                            .title("Tartine Bakery Review")
                                                                            .googleMapsUri(
                                                                                "https://www.google.com/maps/reviews/data=review-1"
                                                                            )
                                                                            .build(),
                                                                        GroundingChunkMapsPlaceAnswerSourcesReviewSnippet
                                                                            .builder()
                                                                            .title("Duplicate Place Link")
                                                                            .googleMapsUri(
                                                                                "https://maps.google.com/?cid=12345"
                                                                            )
                                                                            .build(),
                                                                    )
                                                                )
                                                                .build()
                                                        )
                                                        .build()
                                                )
                                                .build(),
                                            GroundingChunk.builder()
                                                .web(
                                                    GroundingChunkWeb.builder()
                                                        .title("Unrelated Web Result")
                                                        .uri("https://example.com/blog")
                                                        .build()
                                                )
                                                .build(),
                                            GroundingChunk.builder()
                                                .maps(
                                                    GroundingChunkMaps.builder()
                                                        .title("Entrance Notes")
                                                        .placeAnswerSources(
                                                            GroundingChunkMapsPlaceAnswerSources.builder()
                                                                .reviewSnippets(
                                                                    listOf(
                                                                        GroundingChunkMapsPlaceAnswerSourcesReviewSnippet
                                                                            .builder()
                                                                            .googleMapsUri(
                                                                                "https://www.google.com/maps/reviews/data=review-2"
                                                                            )
                                                                            .build()
                                                                    )
                                                                )
                                                                .build()
                                                        )
                                                        .build()
                                                )
                                                .build(),
                                        )
                                    )
                                    .build()
                            )
                            .build()
                    )
                )
                .build()

        val extracted = GeminiModelGateway.extractModelTurnResponse(response, roundNumber = 1)
        assertEquals("Tartine Bakery is on the right. Gate code is 1234.", extracted.text)
        assertEquals(
            listOf(
                GroundingSource(
                    title = "Tartine Bakery",
                    uri = "https://maps.google.com/?cid=12345",
                    placeId = "places/ChIJ12345",
                ),
                GroundingSource(
                    title = "Tartine Bakery Review",
                    uri = "https://www.google.com/maps/reviews/data=review-1",
                    placeId = null,
                ),
                GroundingSource(
                    title = "Entrance Notes",
                    uri = "https://www.google.com/maps/reviews/data=review-2",
                    placeId = null,
                ),
            ),
            extracted.groundingSources,
        )
    }

    @Test
    fun extractGroundingSourcesFallsBackToGoogleMapsToolResponseParts() {
        val toolResponsePart =
            Part.builder()
                .toolResponse(
                    ToolResponse.builder()
                        .toolType(ToolType.Known.GOOGLE_MAPS)
                        .response(
                            mapOf(
                                "places" to
                                    listOf(
                                        mapOf(
                                            "displayName" to mapOf("text" to "Google Visitor Experience"),
                                            "googleMapsUri" to "https://maps.google.com/?cid=99999",
                                            "placeId" to "places/ChIJ99999",
                                        ),
                                        mapOf(
                                            "title" to "Duplicate Visitor Experience",
                                            "uri" to "https://maps.google.com/?cid=99999",
                                        ),
                                    )
                            )
                        )
                        .build()
                )
                .build()

        val response =
            GenerateContentResponse.builder()
                .candidates(
                    listOf(
                        Candidate.builder()
                            .content(
                                Content.builder()
                                    .role("model")
                                    .parts(
                                        listOf(
                                            toolResponsePart,
                                            Part.fromText("Google Visitor Experience is nearby."),
                                        )
                                    )
                                    .build()
                            )
                            .build()
                    )
                )
                .build()

        val extracted = GeminiModelGateway.extractModelTurnResponse(response, roundNumber = 1)
        assertEquals("Google Visitor Experience is nearby.", extracted.text)
        assertEquals(
            listOf(
                GroundingSource(
                    title = "Google Visitor Experience",
                    uri = "https://maps.google.com/?cid=99999",
                    placeId = "places/ChIJ99999",
                )
            ),
            extracted.groundingSources,
        )
    }
}


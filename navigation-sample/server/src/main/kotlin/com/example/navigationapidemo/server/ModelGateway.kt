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

import com.google.genai.Client
import com.google.genai.errors.ApiException
import com.google.genai.errors.ClientException
import com.google.genai.types.AutomaticFunctionCallingConfig
import com.google.genai.types.Candidate
import com.google.genai.types.Content
import com.google.genai.types.FunctionDeclaration
import com.google.genai.types.FunctionResponse
import com.google.genai.types.GenerateContentConfig
import com.google.genai.types.GenerateContentResponse
import com.google.genai.types.GoogleMaps
import com.google.genai.types.HttpOptions
import com.google.genai.types.HttpRetryOptions
import com.google.genai.types.LatLng
import com.google.genai.types.Part
import com.google.genai.types.RetrievalConfig
import com.google.genai.types.ThinkingConfig
import com.google.genai.types.ThinkingLevel
import com.google.genai.types.Tool
import com.google.genai.types.ToolConfig
import com.google.genai.types.ToolType
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import org.slf4j.LoggerFactory

/** Request sent to [ModelGateway] for a single Gemini generation round. */
data class ModelTurnRequest(
    val model: String,
    val systemInstruction: String,
    val contents: List<Content>,
    val toolDeclarations: List<ClientToolDescriptor>,
    val enableMapsGrounding: Boolean,
    val roundNumber: Int,
    val nextStop: NextStopContext? = null,
)

/** A single function call emitted by the model in a round. */
data class ExtractedFunctionCall(
    val callId: String,
    val sdkCallId: String?,
    val name: String,
    val args: JsonObject,
)

/** Normalized response returned by [ModelGateway], retaining verbatim raw SDK [Content]. */
data class ModelTurnResponse(
    val rawModelContent: Content?,
    val functionCalls: List<ExtractedFunctionCall>,
    val text: String?,
    val groundingSources: List<GroundingSource>,
    val mapsGroundingFallback: Boolean = false,
)

/** A single function response paired 1:1 with a model [ExtractedFunctionCall]. */
data class ModelFunctionResponse(
    val sdkCallId: String?,
    val name: String,
    val response: JsonObject,
)

/** Exception thrown when the upstream Gemini API call fails. */
class ModelGatewayException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/** Testable seam hiding [com.google.genai.Client] so unit tests run offline with zero API key. */
interface ModelGateway {
    fun generate(request: ModelTurnRequest): ModelTurnResponse
}

/** Production [ModelGateway] backed by the official Google Gen AI Java SDK (`com.google.genai`). */
class GeminiModelGateway(
    apiKey: String,
    apiVersion: String = ServerConfig.DEFAULT_API_VERSION,
    private val logConversationContent: Boolean = false,
) : ModelGateway, AutoCloseable {
    private val client: Client =
        Client.builder()
            .apiKey(apiKey)
            .httpOptions(
                HttpOptions.builder()
                    .apiVersion(apiVersion)
                    .timeout(HTTP_TIMEOUT_MILLIS)
                    .retryOptions(HttpRetryOptions.builder().attempts(HTTP_RETRY_ATTEMPTS).build())
                    .build()
            )
            .build()

    override fun generate(request: ModelTurnRequest): ModelTurnResponse {
        val config = buildGenerateContentConfig(request)
        var usedMapsGroundingFallback = false
        val response =
            try {
                client.models.generateContent(request.model, request.contents, config)
            } catch (e: ClientException) {
                if (request.enableMapsGrounding && isCombinedGroundingUnsupported(e)) {
                    usedMapsGroundingFallback = true
                    logger.warn(
                        "Model '{}' rejected combining Google Maps grounding with function calling " +
                            "(HTTP {} {}: {}). Retrying without Google Maps grounding. Set " +
                            "ENABLE_MAPS_GROUNDING=false to avoid this retry, use a model that " +
                            "supports both (for example GEMINI_MODEL={}), or check GEMINI_API_VERSION " +
                            "(v1beta may be required for preview models).",
                        request.model,
                        e.code(),
                        e.status(),
                        e.message(),
                        ServerConfig.DEFAULT_MODEL,
                    )
                    val fallbackConfig =
                        buildGenerateContentConfig(request.copy(enableMapsGrounding = false))
                    try {
                        client.models.generateContent(request.model, request.contents, fallbackConfig)
                    } catch (fallbackError: Exception) {
                        throw ModelGatewayException("Upstream Gemini request failed.", fallbackError)
                    }
                } else {
                    throw ModelGatewayException("Upstream Gemini request failed.", e)
                }
            } catch (e: Exception) {
                throw ModelGatewayException("Upstream Gemini request failed.", e)
            }
        return extractModelTurnResponse(
            response = response,
            roundNumber = request.roundNumber,
            mapsGroundingFallback = usedMapsGroundingFallback,
            logConversationContent = logConversationContent,
        )
    }

    override fun close() {
        client.close()
    }

    companion object {
        const val HTTP_TIMEOUT_MILLIS = 10_000
        const val HTTP_RETRY_ATTEMPTS = 2
        private const val MAX_TOOL_RESPONSE_DEPTH = 6
        private val logger = LoggerFactory.getLogger(GeminiModelGateway::class.java)

        /**
         * Builds a [FunctionDeclaration] passing raw JSON Schema directly via
         * [FunctionDeclaration.Builder.parametersJsonSchema] (no flat-field converter).
         */
        internal fun buildFunctionDeclaration(descriptor: ClientToolDescriptor): FunctionDeclaration {
            val schemaElement =
                try {
                    ProtocolJson.parseToJsonElement(descriptor.parameterSchemaJson)
                } catch (e: Exception) {
                    throw IllegalArgumentException(
                        "Invalid parameterSchemaJson for tool '${descriptor.name}'.",
                        e,
                    )
                }
            val rawSchema = jsonElementToPlainObject(schemaElement)
                ?: linkedMapOf<String, Any?>("type" to "object", "properties" to emptyMap<String, Any?>())
            return FunctionDeclaration.builder()
                .name(descriptor.name)
                .description(descriptor.description)
                .parametersJsonSchema(rawSchema)
                .build()
        }

        internal fun buildGenerateContentConfig(request: ModelTurnRequest): GenerateContentConfig {
            val declarations = request.toolDeclarations.map(::buildFunctionDeclaration)
            val tools = mutableListOf<Tool>()
            if (declarations.isNotEmpty()) {
                tools.add(Tool.builder().functionDeclarations(declarations).build())
            }
            if (request.enableMapsGrounding) {
                tools.add(Tool.builder().googleMaps(GoogleMaps.builder().build()).build())
            }

            val configBuilder =
                GenerateContentConfig.builder()
                    .systemInstruction(
                        Content.builder()
                            .role("user")
                            .parts(listOf(Part.fromText(request.systemInstruction)))
                            .build()
                    )
                    .automaticFunctionCalling(
                        AutomaticFunctionCallingConfig.builder().disable(true).build()
                    )
                    .tools(tools)

            if (request.enableMapsGrounding) {
                val validNextStop = request.nextStop?.takeIf { it.hasValidCoordinates() }
                val includeServerSideTools = declarations.isNotEmpty()
                if (includeServerSideTools || validNextStop != null) {
                    val toolConfigBuilder = ToolConfig.builder()
                    if (includeServerSideTools) {
                        toolConfigBuilder.includeServerSideToolInvocations(true)
                    }
                    if (validNextStop != null) {
                        toolConfigBuilder.retrievalConfig(
                            RetrievalConfig.builder()
                                .latLng(
                                    LatLng.builder()
                                        .latitude(validNextStop.latitude)
                                        .longitude(validNextStop.longitude)
                                        .build()
                                )
                                .build()
                        )
                    }
                    configBuilder.toolConfig(toolConfigBuilder.build())
                }
            }

            buildMinimalThinkingConfig(request.model)?.let(configBuilder::thinkingConfig)
            return configBuilder.build()
        }

        internal fun isCombinedGroundingUnsupported(e: ApiException): Boolean {
            if (e.code() != 400) return false
            val msg = e.message()?.lowercase().orEmpty()
            return (msg.contains("tool") || msg.contains("maps") || msg.contains("grounding")) &&
                (msg.contains("function") || msg.contains("unsupported") || msg.contains("multiple"))
        }

        internal fun buildMinimalThinkingConfig(model: String): ThinkingConfig? {
            val normalized = model.lowercase()
            return when {
                // Gemini 3.8 Flash supports LOW/MEDIUM/HIGH thinking levels (not MINIMAL).
                normalized.startsWith("gemini-3.8") ->
                    ThinkingConfig.builder()
                        .thinkingLevel(ThinkingLevel.Known.LOW)
                        .includeThoughts(false)
                        .build()

                normalized.startsWith("gemini-3") ->
                    ThinkingConfig.builder()
                        .thinkingLevel(ThinkingLevel.Known.MINIMAL)
                        .includeThoughts(false)
                        .build()

                normalized.startsWith("gemini-2.5-flash") ->
                    ThinkingConfig.builder()
                        .thinkingBudget(0)
                        .includeThoughts(false)
                        .build()

                else -> null
            }
        }

        internal fun extractModelTurnResponse(
            response: GenerateContentResponse,
            roundNumber: Int,
            mapsGroundingFallback: Boolean = false,
            logConversationContent: Boolean = false,
        ): ModelTurnResponse {
            val candidate = response.candidates().orElse(emptyList()).firstOrNull()
            val rawContent = candidate?.content()?.orElse(null)
            val parts = rawContent?.parts()?.orElse(emptyList()).orEmpty()

            val textParts = mutableListOf<String>()
            val calls = mutableListOf<ExtractedFunctionCall>()

            parts.forEach { part ->
                val isThought = part.thought().orElse(false)
                if (!isThought) {
                    part.text().orElse(null)?.takeIf { it.isNotBlank() }?.let(textParts::add)
                }
                part.functionCall().orElse(null)?.let { fc ->
                    val sdkId = fc.id().orElse(null)?.takeIf { it.isNotBlank() }
                    val callId = sdkId ?: "call-$roundNumber-${calls.size + 1}"
                    val name = fc.name().orElse("")
                    val argsMap = fc.args().orElse(emptyMap())
                    calls.add(
                        ExtractedFunctionCall(
                            callId = callId,
                            sdkCallId = sdkId,
                            name = name,
                            args = plainMapToJsonObject(argsMap),
                        )
                    )
                }
            }

            val groundingSources = extractGroundingSources(response)
            if (groundingSources.isNotEmpty()) {
                if (logConversationContent) {
                    logger.info(
                        "Extracted {} Maps grounding source(s): {}",
                        groundingSources.size,
                        groundingSources.joinToString(", ") { src ->
                            val placeSuffix = src.placeId?.let { ", placeId=$it" }.orEmpty()
                            "${src.title} (${src.uri}$placeSuffix)"
                        },
                    )
                } else {
                    logger.info("Extracted {} Maps grounding source(s).", groundingSources.size)
                }
            }

            val cleanedText =
                textParts
                    .joinToString(" ")
                    .let(PromptBuilder::stripCitations)
                    .takeIf { it.isNotEmpty() }

            return ModelTurnResponse(
                rawModelContent = rawContent,
                functionCalls = calls,
                text = cleanedText,
                groundingSources = groundingSources,
                mapsGroundingFallback = mapsGroundingFallback,
            )
        }

        internal fun extractGroundingSources(response: GenerateContentResponse): List<GroundingSource> {
            val byUri = LinkedHashMap<String, GroundingSource>()
            val candidates = response.candidates().orElse(emptyList())
            for (candidate in candidates) {
                for (source in extractGroundingSources(candidate)) {
                    val existing = byUri[source.uri]
                    if (existing == null) {
                        byUri[source.uri] = source
                    } else if (existing.placeId == null && source.placeId != null) {
                        byUri[source.uri] = existing.copy(placeId = source.placeId)
                    }
                }
            }
            return byUri.values.toList()
        }

        internal fun extractGroundingSources(
            candidate: Candidate?,
        ): List<GroundingSource> {
            val chunks =
                candidate
                    ?.groundingMetadata()
                    ?.orElse(null)
                    ?.groundingChunks()
                    ?.orElse(emptyList())
                    .orEmpty()

            val byUri = LinkedHashMap<String, GroundingSource>()
            fun recordSource(title: String, uri: String, placeId: String? = null) {
                if (uri.isEmpty()) return
                val resolvedTitle = title.ifEmpty { uri }
                val existing = byUri[uri]
                if (existing == null) {
                    byUri[uri] = GroundingSource(title = resolvedTitle, uri = uri, placeId = placeId)
                } else if (existing.placeId == null && placeId != null) {
                    byUri[uri] = existing.copy(placeId = placeId)
                }
            }

            for (chunk in chunks) {
                val maps = chunk.maps().orElse(null) ?: continue
                val placeUri = maps.uri().orElse("").trim()
                val placeTitle = maps.title().orElse("").trim()
                val placeId = maps.placeId().orElse(null)?.trim()?.takeIf { it.isNotEmpty() }
                if (placeUri.isNotEmpty()) {
                    recordSource(title = placeTitle, uri = placeUri, placeId = placeId)
                }

                val placeAnswerSources = maps.placeAnswerSources().orElse(null)
                if (placeAnswerSources != null) {
                    val snippets =
                        placeAnswerSources.reviewSnippets().orElse(emptyList()).orEmpty() +
                            placeAnswerSources.reviewSnippet().orElse(emptyList()).orEmpty()
                    for (snippet in snippets) {
                        val snippetUri = snippet.googleMapsUri().orElse("").trim()
                        val snippetTitle = snippet.title().orElse("").trim().ifEmpty { placeTitle }
                        if (snippetUri.isNotEmpty()) {
                            recordSource(title = snippetTitle, uri = snippetUri)
                        }
                    }
                }
            }

            // Fallback for server-side tool invocations (includeServerSideToolInvocations = true)
            // when a model returns Google Maps data inside Part.toolResponse instead of (or in
            // addition to) groundingMetadata.groundingChunks.
            val parts =
                candidate?.content()?.orElse(null)?.parts()?.orElse(emptyList()).orEmpty()
            for (part in parts) {
                val toolResponse = part.toolResponse().orElse(null) ?: continue
                val toolType = toolResponse.toolType().orElse(null)
                val isGoogleMapsTool =
                    toolType != null &&
                        (toolType.knownEnum() == ToolType.Known.GOOGLE_MAPS ||
                            toolType.toString().contains("GOOGLE_MAPS", ignoreCase = true))
                if (toolType != null && !isGoogleMapsTool) continue

                val responseMap = toolResponse.response().orElse(null) ?: continue
                extractSourcesFromToolResponseValue(
                    value = responseMap,
                    requireMapsUrlHost = !isGoogleMapsTool,
                    depth = 0,
                    recordSource = ::recordSource,
                )
            }

            return byUri.values.toList()
        }

        private fun extractSourcesFromToolResponseValue(
            value: Any?,
            requireMapsUrlHost: Boolean,
            depth: Int,
            recordSource: (title: String, uri: String, placeId: String?) -> Unit,
        ) {
            if (value == null || depth > MAX_TOOL_RESPONSE_DEPTH) return
            when (value) {
                is Map<*, *> -> {
                    val uri =
                        listOf("googleMapsUri", "mapsUri", "uri", "url")
                            .firstNotNullOfOrNull { key ->
                                (value[key] as? String)?.trim()?.takeIf { candidateUri ->
                                    isHttpUri(candidateUri) &&
                                        (!requireMapsUrlHost || isGoogleMapsHostUri(candidateUri))
                                }
                            }
                    if (uri != null) {
                        val title = extractTitleFromToolResponseMap(value)
                        val placeId =
                            (value["placeId"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
                        recordSource(title, uri, placeId)
                    }
                    for (entryValue in value.values) {
                        if (entryValue is Map<*, *> || entryValue is Iterable<*>) {
                            extractSourcesFromToolResponseValue(
                                value = entryValue,
                                requireMapsUrlHost = requireMapsUrlHost,
                                depth = depth + 1,
                                recordSource = recordSource,
                            )
                        }
                    }
                }

                is Iterable<*> -> {
                    for (item in value) {
                        extractSourcesFromToolResponseValue(
                            value = item,
                            requireMapsUrlHost = requireMapsUrlHost,
                            depth = depth + 1,
                            recordSource = recordSource,
                        )
                    }
                }
            }
        }

        private fun extractTitleFromToolResponseMap(map: Map<*, *>): String {
            (map["title"] as? String)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
            when (val displayName = map["displayName"]) {
                is String -> displayName.trim().takeIf { it.isNotEmpty() }?.let { return it }
                is Map<*, *> ->
                    (displayName["text"] as? String)?.trim()?.takeIf { it.isNotEmpty() }?.let {
                        return it
                    }
            }
            (map["name"] as? String)
                ?.trim()
                ?.takeIf { it.isNotEmpty() && !it.startsWith("places/") }
                ?.let { return it }
            return ""
        }

        private fun isHttpUri(uri: String): Boolean {
            val lower = uri.lowercase()
            return lower.startsWith("https://") || lower.startsWith("http://")
        }

        private fun isGoogleMapsHostUri(uri: String): Boolean {
            val lower = uri.lowercase()
            return lower.contains("google.com/maps") ||
                lower.contains("maps.google.") ||
                lower.contains("maps.app.goo.gl")
        }

        internal fun buildUserTextContent(text: String): Content =
            Content.builder()
                .role("user")
                .parts(listOf(Part.fromText(text)))
                .build()

        internal fun buildFunctionResponseContent(responses: List<ModelFunctionResponse>): Content {
            val parts =
                responses.map { item ->
                    val frBuilder =
                        FunctionResponse.builder()
                            .name(item.name)
                            .response(jsonObjectToPlainMap(item.response))
                    if (!item.sdkCallId.isNullOrBlank()) {
                        frBuilder.id(item.sdkCallId)
                    }
                    Part.builder().functionResponse(frBuilder.build()).build()
                }
            return Content.builder()
                .role("user")
                .parts(parts)
                .build()
        }

        internal fun jsonElementToPlainObject(element: JsonElement): Any? =
            when (element) {
                is JsonNull -> null
                is JsonPrimitive ->
                    if (element.isString) {
                        element.content
                    } else {
                        element.booleanOrNull
                            ?: element.longOrNull
                            ?: element.doubleOrNull
                            ?: element.content
                    }

                is JsonArray -> element.map(::jsonElementToPlainObject)
                is JsonObject -> jsonObjectToPlainMap(element)
            }

        internal fun jsonObjectToPlainMap(jsonObject: JsonObject): Map<String, Any> {
            val map = LinkedHashMap<String, Any>(jsonObject.size)
            for ((key, value) in jsonObject) {
                val plain = jsonElementToPlainObject(value)
                if (plain != null) {
                    map[key] = plain
                }
            }
            return map
        }

        internal fun plainMapToJsonObject(map: Map<String, Any?>): JsonObject {
            val entries = LinkedHashMap<String, JsonElement>(map.size)
            for ((key, value) in map) {
                entries[key] = plainValueToJsonElement(value)
            }
            return JsonObject(entries)
        }

        private fun plainValueToJsonElement(value: Any?): JsonElement =
            when (value) {
                null -> JsonNull
                is JsonElement -> value
                is Boolean -> JsonPrimitive(value)
                is Number -> JsonPrimitive(value)
                is String -> JsonPrimitive(value)
                is Map<*, *> -> {
                    val entries = LinkedHashMap<String, JsonElement>(value.size)
                    for ((k, v) in value) {
                        if (k != null) {
                            entries[k.toString()] = plainValueToJsonElement(v)
                        }
                    }
                    JsonObject(entries)
                }

                is Iterable<*> -> JsonArray(value.map(::plainValueToJsonElement))
                is Array<*> -> JsonArray(value.map(::plainValueToJsonElement))
                else -> JsonPrimitive(value.toString())
            }
    }
}


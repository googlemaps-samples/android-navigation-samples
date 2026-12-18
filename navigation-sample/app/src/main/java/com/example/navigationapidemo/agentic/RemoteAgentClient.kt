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

import android.util.Log
import com.example.navigationapidemo.BuildConfig
import com.google.android.libraries.navigation.Navigator
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Raw HTTP response returned by [HttpTransport]. */
data class HttpResponseData(
    val statusCode: Int,
    val body: String,
)

/** Complete client-side result of a single voice or text assistant turn. */
data class AgentTurnResult(
    val answer: String,
    val partnerActions: List<PartnerActionPayload> = emptyList(),
    val groundingSources: List<GroundingSourcePayload> = emptyList(),
    val mapsGroundingFallback: Boolean = false,
)

/** Injectable HTTP seam so [RemoteAgentClient] can be unit tested completely offline. */
interface HttpTransport {
    suspend fun get(url: String, headers: Map<String, String> = emptyMap()): HttpResponseData

    suspend fun postJson(
        url: String,
        headers: Map<String, String> = emptyMap(),
        jsonBody: String,
    ): HttpResponseData
}

/**
 * [HttpTransport] backed by [HttpURLConnection] with explicit per-hop timeouts and clean socket
 * disconnect on coroutine cancellation.
 */
class HttpUrlConnectionTransport(
    private val connectTimeoutMillis: Int = CONNECT_TIMEOUT_MILLIS,
    private val readTimeoutMillis: Int = READ_TIMEOUT_MILLIS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : HttpTransport {

    override suspend fun get(url: String, headers: Map<String, String>): HttpResponseData =
        execute(method = "GET", url = url, headers = headers, jsonBody = null)

    override suspend fun postJson(
        url: String,
        headers: Map<String, String>,
        jsonBody: String,
    ): HttpResponseData =
        execute(method = "POST", url = url, headers = headers, jsonBody = jsonBody)

    private suspend fun execute(
        method: String,
        url: String,
        headers: Map<String, String>,
        jsonBody: String?,
    ): HttpResponseData =
        suspendCancellableCoroutine { continuation ->
            val connectionRef = AtomicReference<HttpURLConnection?>()
            continuation.invokeOnCancellation {
                val activeConnection = connectionRef.getAndSet(null) ?: return@invokeOnCancellation
                ioDispatcher.dispatch(EmptyCoroutineContext) { activeConnection.disconnect() }
            }

            ioDispatcher.dispatch(EmptyCoroutineContext) {
                if (!continuation.isActive) return@dispatch
                var openedConnection: HttpURLConnection? = null
                try {
                    val connection = (URL(url).openConnection() as HttpURLConnection)
                    openedConnection = connection
                    connectionRef.set(connection)
                    if (!continuation.isActive) {
                        connectionRef.getAndSet(null)?.disconnect()
                        return@dispatch
                    }

                    connection.requestMethod = method
                    connection.connectTimeout = connectTimeoutMillis
                    connection.readTimeout = readTimeoutMillis
                    connection.setRequestProperty("Accept", "application/json")
                    headers.forEach { (key, value) -> connection.setRequestProperty(key, value) }

                    if (jsonBody != null) {
                        connection.doOutput = true
                        connection.setRequestProperty(
                            "Content-Type",
                            "application/json; charset=UTF-8",
                        )
                        val bytes = jsonBody.toByteArray(StandardCharsets.UTF_8)
                        connection.setFixedLengthStreamingMode(bytes.size)
                        connection.outputStream.use { out ->
                            out.write(bytes)
                            out.flush()
                        }
                    }

                    val statusCode = connection.responseCode
                    val stream =
                        if (statusCode in 200..299) {
                            connection.inputStream
                        } else {
                            connection.errorStream
                        }
                    val body =
                        stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }
                            .orEmpty()
                    if (continuation.isActive) {
                        continuation.resume(HttpResponseData(statusCode = statusCode, body = body))
                    }
                } catch (e: Throwable) {
                    if (continuation.isActive) {
                        continuation.resumeWithException(e)
                    }
                } finally {
                    connectionRef.getAndSet(null)?.disconnect()
                    openedConnection?.disconnect()
                }
            }
        }

    companion object {
        const val CONNECT_TIMEOUT_MILLIS = 10_000
        const val READ_TIMEOUT_MILLIS = 25_000
    }
}

/**
 * Exchanges JSON turns with `:server` and executes requested NavSDK tools locally via
 * [NavToolBridge]. Holds zero LLM API keys.
 */
class RemoteAgentClient(
    serverBaseUrl: String,
    private val toolBridge: NavToolBridge,
    private val httpTransport: HttpTransport = HttpUrlConnectionTransport(),
    private val nextStopProvider: () -> NextStopPayload? = { null },
    private val localeProvider: () -> String = { Locale.getDefault().toLanguageTag() },
    private val timeZoneProvider: () -> String = { TimeZone.getDefault().id },
    private val requestIdProvider: () -> String = { UUID.randomUUID().toString() },
    private val monotonicMillis: () -> Long = { System.nanoTime() / 1_000_000L },
    private val logSink: (String) -> Unit = { chunk ->
        if (BuildConfig.DEBUG) {
            Log.i(TAG, chunk)
        }
    },
    private val confirmStopNavigation: suspend () -> Boolean = { false },
    private val onGuidanceAudioChanged: (mode: String?, volume: String?) -> Unit = { _, _ -> },
    private val onNavigationStopped: () -> Unit = {},
    private val onPartnerAction: (PartnerActionPayload) -> Unit = {},
    private val onGroundingSources: (List<GroundingSourcePayload>) -> Unit = {},
) {
    private val normalizedBaseUrl = serverBaseUrl.trim().trimEnd('/')

    suspend fun checkHealth(): AgentHealthStatus? =
        try {
            val response = httpTransport.get("$normalizedBaseUrl/health")
            if (response.statusCode in 200..299 && response.body.isNotBlank()) {
                AgentProtocolJson.decodeFromString<AgentHealthStatus>(response.body)
            } else {
                null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    suspend fun ask(query: String): String = askTurn(query).answer

    suspend fun askTurn(query: String): AgentTurnResult {
        val trimmedQuery = query.trim()
        if (trimmedQuery.isEmpty()) return AgentTurnResult(answer = DEFAULT_NO_ANSWER_FALLBACK)

        // Degrade gracefully when NavSDK tool descriptors are empty: still send the turn with an
        // empty clientTools list so partner tools and Google Maps grounding remain available.
        val descriptors = toolBridge.getToolDescriptors()

        val startPayload =
            ChatStartPayload(
                requestId = requestIdProvider(),
                query = trimmedQuery,
                locale = localeProvider(),
                timeZone = timeZoneProvider(),
                nextStop = nextStopProvider(),
                clientTools =
                    descriptors.map { descriptor ->
                        ClientToolPayload(
                            name = descriptor.rawName,
                            description = descriptor.description,
                            parameterSchemaJson = descriptor.parameterSchemaJson,
                        )
                    },
            )

        val encodedStart = AgentProtocolJson.encodeToString(startPayload)
        var turn =
            try {
                val httpResponse =
                    postWithTransientRetry(
                        url = "$normalizedBaseUrl/api/chat/start",
                        jsonBody = encodedStart,
                    )
                decodeTurnPayload(httpResponse)
            } catch (e: CancellationException) {
                throw e
            } catch (e: SocketTimeoutException) {
                return AgentTurnResult(answer = TIMEOUT_FALLBACK)
            } catch (e: ConnectException) {
                return AgentTurnResult(answer = SERVER_UNREACHABLE_FALLBACK)
            } catch (e: UnknownHostException) {
                return AgentTurnResult(answer = SERVER_UNREACHABLE_FALLBACK)
            } catch (e: IOException) {
                return AgentTurnResult(answer = SERVER_UNREACHABLE_FALLBACK)
            } catch (_: Exception) {
                return AgentTurnResult(answer = GENERIC_ERROR_FALLBACK)
            }

        var relayRound = 0
        while (turn.status == STATUS_NEEDS_TOOL_RESULTS && relayRound < MAX_RELAY_ROUNDS) {
            relayRound++
            val sessionId = turn.sessionId ?: return AgentTurnResult(answer = GENERIC_ERROR_FALLBACK)
            val roundNumber = turn.round ?: relayRound
            val toolCalls = turn.toolCalls.orEmpty()

            val results = executeClientTools(toolCalls)
            val resultsPayload =
                ChatToolResultsPayload(
                    sessionId = sessionId,
                    round = roundNumber,
                    results = results,
                )
            val encodedResults = AgentProtocolJson.encodeToString(resultsPayload)

            turn =
                try {
                    val httpResponse =
                        postWithTransientRetry(
                            url = "$normalizedBaseUrl/api/chat/tool-results",
                            jsonBody = encodedResults,
                        )
                    decodeTurnPayload(httpResponse)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SocketTimeoutException) {
                    return AgentTurnResult(answer = TIMEOUT_FALLBACK)
                } catch (e: ConnectException) {
                    return AgentTurnResult(answer = SERVER_UNREACHABLE_FALLBACK)
                } catch (e: UnknownHostException) {
                    return AgentTurnResult(answer = SERVER_UNREACHABLE_FALLBACK)
                } catch (e: IOException) {
                    return AgentTurnResult(answer = SERVER_UNREACHABLE_FALLBACK)
                } catch (_: Exception) {
                    return AgentTurnResult(answer = GENERIC_ERROR_FALLBACK)
                }
        }

        return when (turn.status) {
            STATUS_DONE -> {
                val partnerActions = turn.partnerActions.orEmpty()
                partnerActions.forEach(onPartnerAction)
                val sources = AgentTranscriptStore.normalizeGroundingSources(turn.groundingSources)
                if (sources.isNotEmpty()) {
                    onGroundingSources(sources)
                }
                turn.trace?.let { trace ->
                    logUtf8Chunked("agent_trace ${AgentProtocolJson.encodeToString(trace)}")
                }
                val answer = turn.answer?.takeIf { it.isNotBlank() } ?: DEFAULT_NO_ANSWER_FALLBACK
                AgentTurnResult(
                    answer = answer,
                    partnerActions = partnerActions,
                    groundingSources = sources,
                    mapsGroundingFallback = turn.mapsGroundingFallback,
                )
            }

            STATUS_ERROR -> AgentTurnResult(answer = mapServerErrorToSpokenFallback(turn.errorCode))
            STATUS_NEEDS_TOOL_RESULTS -> AgentTurnResult(answer = UNFINISHED_FALLBACK)
            else -> AgentTurnResult(answer = GENERIC_ERROR_FALLBACK)
        }
    }

    private suspend fun postWithTransientRetry(
        url: String,
        jsonBody: String,
    ): HttpResponseData {
        val firstResponse =
            try {
                httpTransport.postJson(url = url, jsonBody = jsonBody)
            } catch (_: SocketTimeoutException) {
                // Safe 1x idempotent retry using the exact same requestId or (sessionId, round).
                return httpTransport.postJson(url = url, jsonBody = jsonBody)
            }
        if (firstResponse.statusCode == HTTP_BAD_GATEWAY) {
            // Server preserves the pending session/round on 502 MODEL_ERROR so one retry resumes cleanly.
            return httpTransport.postJson(url = url, jsonBody = jsonBody)
        }
        return firstResponse
    }

    private suspend fun executeClientTools(
        toolCalls: List<ToolCallPayload>,
    ): List<ClientToolResultPayload> =
        toolCalls.map { call ->
            val started = monotonicMillis()
            if (call.name == STOP_NAVIGATION_TOOL) {
                val confirmed = confirmStopNavigation()
                if (!confirmed) {
                    val elapsed = (monotonicMillis() - started).coerceAtLeast(0L)
                    return@map ClientToolResultPayload(
                        callId = call.callId,
                        name = call.name,
                        response =
                            buildJsonObject {
                                put("status", ERROR_NOT_CONFIRMED)
                                put(
                                    "message",
                                    "Driver did not confirm stopping navigation. Navigation continues.",
                                )
                            },
                        latencyMillis = elapsed,
                        errorCode = ERROR_NOT_CONFIRMED,
                    )
                }
            }
            val outcome = toolBridge.execute(call.name, call.args.toString())
            val elapsed = (monotonicMillis() - started).coerceAtLeast(0L)

            when (outcome) {
                is NavToolOutcome.Success -> {
                    val responseObject = parseResultAsJsonObject(outcome.jsonResult)
                    if (call.name == SET_GUIDANCE_AUDIO_MODE_TOOL) {
                        val mode =
                            extractStringField(call.args, "mode", "guidanceMode")
                                ?: extractStringField(responseObject, "mode", "guidanceMode")
                        val volume =
                            extractStringField(call.args, "volume", "volumeLevel")
                                ?: extractStringField(responseObject, "volume", "volumeLevel")
                        onGuidanceAudioChanged(mode, volume)
                    } else if (call.name == STOP_NAVIGATION_TOOL) {
                        onNavigationStopped()
                    }
                    ClientToolResultPayload(
                        callId = call.callId,
                        name = call.name,
                        response = responseObject,
                        latencyMillis = elapsed,
                        errorCode = null,
                    )
                }

                is NavToolOutcome.Failure ->
                    ClientToolResultPayload(
                        callId = call.callId,
                        name = call.name,
                        response =
                            buildJsonObject {
                                put("errorCode", outcome.errorCode)
                                put("message", outcome.message)
                            },
                        latencyMillis = elapsed,
                        errorCode = outcome.errorCode,
                    )
            }
        }

    private fun decodeTurnPayload(httpResponse: HttpResponseData): ChatTurnPayload {
        if (httpResponse.body.isNotBlank()) {
            val decoded =
                try {
                    AgentProtocolJson.decodeFromString<ChatTurnPayload>(httpResponse.body)
                } catch (_: Exception) {
                    null
                }
            if (decoded != null && decoded.status.isNotBlank()) {
                return decoded
            }
        }
        val fallbackErrorCode =
            when (httpResponse.statusCode) {
                404 -> "SESSION_EXPIRED"
                400 -> "INVALID_REQUEST"
                502 -> "MODEL_ERROR"
                503 -> "API_KEY_MISSING"
                else -> "HTTP_${httpResponse.statusCode}"
            }
        return ChatTurnPayload(
            status = STATUS_ERROR,
            errorCode = fallbackErrorCode,
            message = "Server returned HTTP ${httpResponse.statusCode}",
        )
    }

    private fun parseResultAsJsonObject(jsonResult: String): JsonObject =
        try {
            val element = AgentProtocolJson.parseToJsonElement(jsonResult)
            (element as? JsonObject) ?: buildJsonObject { put("result", element) }
        } catch (_: Exception) {
            buildJsonObject { put("result", jsonResult) }
        }

    private fun extractStringField(obj: JsonObject, vararg keys: String): String? {
        for (key in keys) {
            val value = (obj[key] as? JsonPrimitive)?.contentOrNull?.trim()
            if (!value.isNullOrEmpty()) return value
        }
        return null
    }

    private fun logUtf8Chunked(message: String) {
        chunkUtf8(message, MAX_LOGCAT_CHUNK_BYTES).forEach(logSink)
    }

    private fun mapServerErrorToSpokenFallback(errorCode: String?): String =
        when (errorCode) {
            "SESSION_EXPIRED" -> "That request timed out. Please ask again."
            "API_KEY_MISSING" -> "The assistant server is missing its API key."
            "MODEL_ERROR" -> "The assistant had trouble answering. Please try again."
            "INVALID_REQUEST" -> "Sorry, that request could not be processed."
            else -> GENERIC_ERROR_FALLBACK
        }

    companion object {
        private const val TAG = "RemoteAgentClient"
        private const val HTTP_BAD_GATEWAY = 502
        const val MAX_RELAY_ROUNDS = 6
        const val MAX_LOGCAT_CHUNK_BYTES = 4_000
        const val SET_GUIDANCE_AUDIO_MODE_TOOL = "setGuidanceAudioMode"
        const val STOP_NAVIGATION_TOOL = "stopNavigation"
        const val ERROR_NOT_CONFIRMED = "NOT_CONFIRMED"

        const val STATUS_NEEDS_TOOL_RESULTS = "NEEDS_TOOL_RESULTS"
        const val STATUS_DONE = "DONE"
        const val STATUS_ERROR = "ERROR"

        const val SERVER_UNREACHABLE_FALLBACK = "I can't reach the assistant server right now."
        const val TIMEOUT_FALLBACK = "The assistant server took too long to respond."
        const val UNFINISHED_FALLBACK = "Sorry, I couldn't finish that."
        const val DEFAULT_NO_ANSWER_FALLBACK = "Sorry, I didn't get an answer for that."
        const val GENERIC_ERROR_FALLBACK = "Sorry, the assistant encountered an error."

        /** Extracts the current route segment's next stop for `:server` context injection. */
        fun nextStopFromNavigator(navigator: Navigator?): NextStopPayload? {
            val segment = navigator?.currentRouteSegment ?: return null
            val waypoint = segment.destinationWaypoint
            val latLng = waypoint?.position ?: segment.destinationLatLng ?: return null
            val title = waypoint?.title?.trim()?.takeIf { it.isNotEmpty() }
            return NextStopPayload(
                name = title,
                latitude = latLng.latitude,
                longitude = latLng.longitude,
            )
        }

        /**
         * Splits [text] into UTF-8 chunks of at most [maxBytes] bytes without splitting multi-byte
         * UTF-8 continuation bytes (`(b and 0xC0) == 0x80`).
         */
        fun chunkUtf8(text: String, maxBytes: Int = MAX_LOGCAT_CHUNK_BYTES): List<String> {
            require(maxBytes >= 4) { "maxBytes must be at least 4 to fit any UTF-8 code point." }
            val bytes = text.toByteArray(StandardCharsets.UTF_8)
            if (bytes.size <= maxBytes) return listOf(text)

            val chunks = mutableListOf<String>()
            var offset = 0
            while (offset < bytes.size) {
                var end = minOf(offset + maxBytes, bytes.size)
                if (end < bytes.size) {
                    while (end > offset && (bytes[end].toInt() and 0xC0) == 0x80) {
                        end--
                    }
                    if (end == offset) {
                        end = minOf(offset + maxBytes, bytes.size)
                    }
                }
                chunks.add(String(bytes, offset, end - offset, StandardCharsets.UTF_8))
                offset = end
            }
            return chunks
        }
    }
}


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

import com.google.genai.errors.ApiException
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.request.ContentTransformationException
import io.ktor.server.request.header
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import org.slf4j.LoggerFactory

private val logger = LoggerFactory.getLogger("AgentServer")

const val SAMPLE_AUTH_HEADER = "X-Sample-Auth"

fun main() {
    val config = ServerConfig.fromEnv()
    val host = System.getenv("HOST")?.trim()?.takeIf { it.isNotEmpty() } ?: "127.0.0.1"
    val gateway = config.geminiApiKey?.let { GeminiModelGateway(it, config.apiVersion) }
    val sessionStore = SessionStore()
    val orchestrator = AgentOrchestrator(config, gateway, sessionStore)

    logger.info("Starting Agentic Navigation sample server on {}:{} ({})", host, config.port, config)
    embeddedServer(Netty, port = config.port, host = host) {
        monitor.subscribe(ApplicationStopped) { gateway?.close() }
        agentServerModule(config, orchestrator)
    }.start(wait = true)
}

fun Application.agentServerModule(
    config: ServerConfig,
    orchestrator: AgentOrchestrator,
) {
    install(ContentNegotiation) {
        json(ProtocolJson)
    }

    // Security headers on every HTTP response.
    // Production note: For production deployments, add per-client rate limiting, replace the
    // optional shared secret with per-user OAuth/JWT + Firebase App Check, and deploy behind HTTPS.
    intercept(ApplicationCallPipeline.Plugins) {
        call.response.header("X-Content-Type-Options", "nosniff")
        call.response.header("X-Frame-Options", "DENY")
        call.response.header(HttpHeaders.CacheControl, "no-store")
    }

    routing {
        get("/health") {
            call.respond(
                HttpStatusCode.OK,
                HealthResponse(
                    status = "ok",
                    model = config.model,
                    apiKeyConfigured = config.apiKeyConfigured,
                    authRequired = config.authRequired,
                ),
            )
        }

        post("/api/chat/start") {
            if (!call.verifyAuth(config)) return@post
            val request =
                try {
                    call.receive<ChatStartRequest>()
                } catch (_: Exception) {
                    call.respondError(
                        status = HttpStatusCode.BadRequest,
                        errorCode = ServerErrorCode.INVALID_REQUEST,
                        message = "Invalid JSON payload for /api/chat/start.",
                    )
                    return@post
                }

            call.handleOrchestratorCall { orchestrator.startTurn(request) }
        }

        post("/api/chat/tool-results") {
            if (!call.verifyAuth(config)) return@post
            val request =
                try {
                    call.receive<ChatToolResultsRequest>()
                } catch (_: Exception) {
                    call.respondError(
                        status = HttpStatusCode.BadRequest,
                        errorCode = ServerErrorCode.INVALID_REQUEST,
                        message = "Invalid JSON payload for /api/chat/tool-results.",
                    )
                    return@post
                }

            call.handleOrchestratorCall(request.sessionId) {
                orchestrator.submitToolResults(request)
            }
        }
    }
}

private suspend fun ApplicationCall.verifyAuth(config: ServerConfig): Boolean {
    val expected = config.agentServerSecret ?: return true
    val provided = request.header(SAMPLE_AUTH_HEADER)
    val matches =
        provided != null &&
            MessageDigest.isEqual(
                provided.toByteArray(StandardCharsets.UTF_8),
                expected.toByteArray(StandardCharsets.UTF_8),
            )
    if (!matches) {
        respondError(
            status = HttpStatusCode.Unauthorized,
            errorCode = ServerErrorCode.UNAUTHORIZED,
            message = "Unauthorized request.",
        )
        return false
    }
    return true
}

private suspend fun ApplicationCall.handleOrchestratorCall(
    sessionIdHint: String? = null,
    block: () -> ChatTurnResponse,
) {
    try {
        val response = withContext(Dispatchers.IO) { block() }
        respond(HttpStatusCode.OK, response)
    } catch (e: SessionExpiredException) {
        respondError(
            status = HttpStatusCode.NotFound,
            errorCode = ServerErrorCode.SESSION_EXPIRED,
            message = e.message ?: "Turn session expired. Please ask again.",
            sessionId = e.sessionId,
        )
    } catch (e: InvalidRequestException) {
        respondError(
            status = HttpStatusCode.BadRequest,
            errorCode = ServerErrorCode.INVALID_REQUEST,
            message = e.message ?: "Invalid request.",
            sessionId = e.sessionId ?: sessionIdHint,
        )
    } catch (e: ApiKeyMissingException) {
        respondError(
            status = HttpStatusCode.ServiceUnavailable,
            errorCode = ServerErrorCode.API_KEY_MISSING,
            message = e.message ?: "GEMINI_API_KEY is not configured on the server.",
            sessionId = sessionIdHint,
        )
    } catch (e: ModelGatewayException) {
        val cause = e.cause
        if (cause is ApiException) {
            logger.error(
                "Upstream model failure ({} HTTP {} {}): {}",
                cause.javaClass.simpleName,
                cause.code(),
                cause.status(),
                cause.message(),
            )
        } else {
            logger.error(
                "Upstream model failure ({})",
                cause?.javaClass?.simpleName ?: e.javaClass.simpleName,
            )
        }
        respondError(
            status = HttpStatusCode.BadGateway,
            errorCode = ServerErrorCode.MODEL_ERROR,
            message = "The assistant model encountered an error. Please try again.",
            sessionId = sessionIdHint,
        )
    } catch (e: BadRequestException) {
        respondError(
            status = HttpStatusCode.BadRequest,
            errorCode = ServerErrorCode.INVALID_REQUEST,
            message = "Invalid request.",
            sessionId = sessionIdHint,
        )
    } catch (e: ContentTransformationException) {
        respondError(
            status = HttpStatusCode.BadRequest,
            errorCode = ServerErrorCode.INVALID_REQUEST,
            message = "Invalid JSON payload.",
            sessionId = sessionIdHint,
        )
    } catch (e: SerializationException) {
        respondError(
            status = HttpStatusCode.BadRequest,
            errorCode = ServerErrorCode.INVALID_REQUEST,
            message = "Invalid JSON payload.",
            sessionId = sessionIdHint,
        )
    }
}

private suspend fun ApplicationCall.respondError(
    status: HttpStatusCode,
    errorCode: String,
    message: String,
    sessionId: String? = null,
) {
    respond(
        status,
        ChatTurnResponse(
            sessionId = sessionId,
            status = TurnStatus.ERROR,
            errorCode = errorCode,
            message = message,
        ),
    )
}


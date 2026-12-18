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

/** Runtime configuration loaded from environment variables. */
data class ServerConfig(
    val geminiApiKey: String?,
    val model: String = DEFAULT_MODEL,
    val apiVersion: String = DEFAULT_API_VERSION,
    val enableMapsGrounding: Boolean = true,
    val port: Int = DEFAULT_PORT,
    val logConversationContent: Boolean = false,
) {
    val apiKeyConfigured: Boolean
        get() = !geminiApiKey.isNullOrBlank()

    override fun toString(): String =
        "ServerConfig(model=$model, apiVersion=$apiVersion, enableMapsGrounding=$enableMapsGrounding, " +
            "apiKeyConfigured=$apiKeyConfigured, port=$port, logConversationContent=$logConversationContent)"

    companion object {
        const val DEFAULT_MODEL = "gemini-3.8-flash"
        const val DEFAULT_API_VERSION = "v1"
        const val DEFAULT_PORT = 8080

        fun fromEnv(env: Map<String, String> = System.getenv()): ServerConfig {
            val apiKey =
                env["GEMINI_API_KEY"]?.trim()?.takeIf { it.isNotEmpty() }
                    ?: env["GOOGLE_API_KEY"]?.trim()?.takeIf { it.isNotEmpty() }
            val model = env["GEMINI_MODEL"]?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_MODEL
            val apiVersion =
                env["GEMINI_API_VERSION"]?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_API_VERSION
            val enableMapsGrounding =
                env["ENABLE_MAPS_GROUNDING"]?.trim()?.lowercase()?.let { value ->
                    value !in setOf("false", "0", "no", "off")
                } ?: true
            val port = env["PORT"]?.trim()?.toIntOrNull()?.takeIf { it in 1..65535 } ?: DEFAULT_PORT
            val logConversationContent =
                env["LOG_CONVERSATION_CONTENT"]?.trim()?.lowercase()?.let { value ->
                    value in setOf("true", "1", "yes", "on")
                } ?: false
            return ServerConfig(
                geminiApiKey = apiKey,
                model = model,
                apiVersion = apiVersion,
                enableMapsGrounding = enableMapsGrounding,
                port = port,
                logConversationContent = logConversationContent,
            )
        }
    }
}


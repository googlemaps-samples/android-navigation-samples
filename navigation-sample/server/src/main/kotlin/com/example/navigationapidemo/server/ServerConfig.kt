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
    val agentServerSecret: String? = null,
    val port: Int = DEFAULT_PORT,
) {
    val apiKeyConfigured: Boolean
        get() = !geminiApiKey.isNullOrBlank()

    val authRequired: Boolean
        get() = !agentServerSecret.isNullOrBlank()

    override fun toString(): String =
        "ServerConfig(model=$model, apiVersion=$apiVersion, enableMapsGrounding=$enableMapsGrounding, " +
            "apiKeyConfigured=$apiKeyConfigured, authRequired=$authRequired, port=$port)"

    companion object {
        const val DEFAULT_MODEL = "gemini-3.5-flash-lite"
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
            val secret = env["AGENT_SERVER_SECRET"]?.trim()?.takeIf { it.isNotEmpty() }
            val port = env["PORT"]?.trim()?.toIntOrNull()?.takeIf { it in 1..65535 } ?: DEFAULT_PORT
            return ServerConfig(
                geminiApiKey = apiKey,
                model = model,
                apiVersion = apiVersion,
                enableMapsGrounding = enableMapsGrounding,
                agentServerSecret = secret,
                port = port,
            )
        }
    }
}


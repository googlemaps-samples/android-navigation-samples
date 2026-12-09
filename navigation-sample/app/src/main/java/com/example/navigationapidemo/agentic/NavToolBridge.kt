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

import com.google.android.libraries.navigation.agentic.ToolErrorCode
import com.google.android.libraries.navigation.agentic.ToolExecutionCallback
import com.google.android.libraries.navigation.agentic.ToolExecutionException
import com.google.android.libraries.navigation.agentic.ToolExecutor
import com.google.android.libraries.navigation.agentic.ToolName
import com.google.android.libraries.navigation.agentic.ToolResult
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** Public-AAR-safe representation of a NavSDK [com.google.android.libraries.navigation.agentic.ToolDescriptor]. */
data class NavToolDescriptor(
    val rawName: String,
    val description: String,
    val parameterSchemaJson: String,
)

/** Result of executing a local NavSDK tool through [NavToolBridge]. */
sealed interface NavToolOutcome {
    data class Success(val jsonResult: String) : NavToolOutcome

    data class Failure(val errorCode: String, val message: String) : NavToolOutcome
}

/**
 * Abstraction over NavSDK's [ToolExecutor] so unit tests remain completely decoupled from
 * Navigation SDK private runtime classes.
 */
interface NavToolBridge {
    fun getToolDescriptors(): List<NavToolDescriptor>

    suspend fun execute(toolName: String, argumentsJson: String): NavToolOutcome
}

/** Production [NavToolBridge] delegating to [ToolExecutor.getInstance]. */
class NavSdkToolBridge(
    private val executorProvider: () -> ToolExecutor = { ToolExecutor.getInstance() },
) : NavToolBridge {

    override fun getToolDescriptors(): List<NavToolDescriptor> =
        executorProvider().toolDescriptors.map { descriptor ->
            NavToolDescriptor(
                rawName = descriptor.name.rawValue,
                description = descriptor.description,
                parameterSchemaJson = descriptor.parameterSchemaJson,
            )
        }

    override suspend fun execute(toolName: String, argumentsJson: String): NavToolOutcome =
        withContext(Dispatchers.Main.immediate) {
            val executor = executorProvider()
            val resolvedName =
                executor.toolDescriptors.firstOrNull { it.name.rawValue == toolName }?.name
                    ?: KNOWN_TOOLS_BY_RAW_VALUE[toolName]
                    ?: return@withContext NavToolOutcome.Failure(
                        errorCode = ToolErrorCode.UNSUPPORTED_TOOL.name,
                        message = "Unsupported navigation tool: $toolName",
                    )

            suspendCancellableCoroutine<NavToolOutcome> { continuation ->
                executor.execute(
                    resolvedName,
                    argumentsJson,
                    object : ToolExecutionCallback {
                        override fun onSuccess(result: ToolResult) {
                            if (continuation.isActive) {
                                continuation.resume(NavToolOutcome.Success(result.jsonString))
                            }
                        }

                        override fun onFailure(exception: ToolExecutionException) {
                            if (continuation.isActive) {
                                val code = mapErrorCode(exception.errorCode)
                                continuation.resume(
                                    NavToolOutcome.Failure(
                                        errorCode = code,
                                        message =
                                            exception.message?.takeIf { it.isNotBlank() } ?: code,
                                    )
                                )
                            }
                        }
                    },
                )
            }
        }

    companion object {
        private val KNOWN_TOOLS_BY_RAW_VALUE: Map<String, ToolName> =
            listOf(
                ToolName.GET_TRIP_PROGRESS,
                ToolName.GET_ROUTE_TRAFFIC,
                ToolName.GET_LIVE_HEADING_AND_DISTANCE,
                ToolName.SET_MAP_VIEWPORT,
                ToolName.SET_GUIDANCE_AUDIO_MODE,
                ToolName.STOP_NAVIGATION,
                ToolName.REPORT_DISRUPTION,
            ).associateBy { it.rawValue }

        fun mapErrorCode(errorCode: ToolErrorCode?): String =
            when (errorCode) {
                ToolErrorCode.UNKNOWN -> "UNKNOWN"
                ToolErrorCode.UNSUPPORTED_TOOL -> "UNSUPPORTED_TOOL"
                ToolErrorCode.INVALID_ARGUMENT -> "INVALID_ARGUMENT"
                ToolErrorCode.NAVIGATION_NOT_ACTIVE -> "NAVIGATION_NOT_ACTIVE"
                ToolErrorCode.LOCATION_UNAVAILABLE -> "LOCATION_UNAVAILABLE"
                ToolErrorCode.INTERNAL_ERROR -> "INTERNAL_ERROR"
                else -> errorCode?.name ?: "UNKNOWN"
            }
    }
}


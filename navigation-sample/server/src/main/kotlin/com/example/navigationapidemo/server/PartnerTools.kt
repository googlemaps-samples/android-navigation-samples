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

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Result of executing a server-owned mock partner tool. */
data class PartnerToolExecutionResult(
    val response: JsonObject,
    val partnerAction: PartnerAction? = null,
    val errorCode: String? = null,
)

/**
 * Mock partner backend tools representing a rideshare / delivery dispatch backend.
 *
 * Read-only tools ([GET_TRIP_DETAILS]) execute immediately, while side-effect tools
 * ([MESSAGE_PASSENGER], [COMPLETE_TRIP]) are deferred when a round also calls phone NavSDK tools
 * so side effects never fire before phone actions succeed.
 */
object PartnerTools {
    const val GET_TRIP_DETAILS = "getTripDetails"
    const val MESSAGE_PASSENGER = "messagePassenger"
    const val COMPLETE_TRIP = "completeTrip"

    private const val MOCK_PASSENGER_NAME = "Carlos"
    private const val MOCK_ORDER_ID = "4082"

    val readOnlyToolNames: Set<String> = setOf(GET_TRIP_DETAILS)
    val sideEffectToolNames: Set<String> = setOf(MESSAGE_PASSENGER, COMPLETE_TRIP)
    val allToolNames: Set<String> = readOnlyToolNames + sideEffectToolNames

    val descriptors: List<ClientToolDescriptor> = listOf(
        ClientToolDescriptor(
            name = GET_TRIP_DETAILS,
            description =
                "Returns the current trip and delivery details including passenger name, " +
                    "gate code, drop-off instructions, trip notes, and order summary.",
            parameterSchemaJson = """{"type":"object","properties":{}}""",
        ),
        ClientToolDescriptor(
            name = MESSAGE_PASSENGER,
            description =
                "Sends a short in-app text message to the passenger or customer, such as an " +
                    "ETA update or arrival notice.",
            parameterSchemaJson =
                """{"type":"object","properties":{"message":{"type":"string","description":"Short text message to send to the passenger."}},"required":["message"]}""",
        ),
        ClientToolDescriptor(
            name = COMPLETE_TRIP,
            description =
                "Marks the current single-stop trip or delivery order as completed in the " +
                    "partner dispatch system. Only call when the driver has arrived and wants " +
                    "to complete the trip.",
            parameterSchemaJson =
                """{"type":"object","properties":{"note":{"type":"string","description":"Optional delivery or drop-off note."}}}""",
        ),
    )

    fun isServerTool(name: String): Boolean = name in allToolNames

    fun isSideEffectTool(name: String): Boolean = name in sideEffectToolNames

    fun execute(name: String, args: JsonObject): PartnerToolExecutionResult =
        when (name) {
            GET_TRIP_DETAILS ->
                PartnerToolExecutionResult(
                    response = buildJsonObject {
                        put("passengerName", MOCK_PASSENGER_NAME)
                        put("gateCode", "1234")
                        put(
                            "dropoffInstructions",
                            "Pull up to the visitor drop-off area on Amphitheatre Parkway; gate code is 1234.",
                        )
                        put(
                            "tripNotes",
                            "Quiet ride requested; passenger has two carry-on bags.",
                        )
                        put(
                            "orderSummary",
                            "Order #4082 for Googleplex drop-off (1600 Amphitheatre Pkwy): 2 coffee boxes, 1 pastry tray (hand to customer).",
                        )
                    }
                )

            MESSAGE_PASSENGER -> {
                val message = (args["message"] as? JsonPrimitive)?.contentOrNull?.trim()
                if (message.isNullOrEmpty()) {
                    PartnerToolExecutionResult(
                        response = buildJsonObject {
                            put("errorCode", "INVALID_ARGUMENT")
                            put("message", "A non-empty message string is required.")
                        },
                        errorCode = "INVALID_ARGUMENT",
                    )
                } else {
                    PartnerToolExecutionResult(
                        response = buildJsonObject {
                            put("status", "SENT")
                            put("recipient", MOCK_PASSENGER_NAME)
                            put("message", message)
                        },
                        partnerAction = PartnerAction(
                            tool = MESSAGE_PASSENGER,
                            summary = "Sent to $MOCK_PASSENGER_NAME: $message",
                        ),
                    )
                }
            }

            COMPLETE_TRIP -> {
                val note = (args["note"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                val summary =
                    if (note.isNotEmpty()) {
                        "Completed Order #$MOCK_ORDER_ID ($note)"
                    } else {
                        "Completed Order #$MOCK_ORDER_ID"
                    }
                PartnerToolExecutionResult(
                    response = buildJsonObject {
                        put("status", "COMPLETED")
                        put("orderId", MOCK_ORDER_ID)
                        put("note", note)
                    },
                    partnerAction = PartnerAction(
                        tool = COMPLETE_TRIP,
                        summary = summary,
                    ),
                )
            }

            else ->
                PartnerToolExecutionResult(
                    response = buildJsonObject {
                        put("errorCode", "UNSUPPORTED_TOOL")
                        put("message", "Unknown server tool: $name")
                    },
                    errorCode = "UNSUPPORTED_TOOL",
                )
        }
}


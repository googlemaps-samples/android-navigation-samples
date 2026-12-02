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

package com.example.navigationapidemo.layoutdelegate

import android.content.Intent
import android.net.Uri
import java.util.Locale

/**
 * Supported layout delegate types for the navigation sample application.
 *
 * @property displayName Human-readable label shown in the sample UI selector.
 */
enum class LayoutDelegateType(val displayName: String) {
  /**
   * Default SDK layout without a custom
   * [com.google.android.libraries.navigation.layoutcustomization.NavigationLayoutDelegate].
   */
  NONE("None (Default)"),
  /** Standard UI elements layout delegate implemented in Java. */
  STANDARD_UI_ELEMENTS_JAVA("Standard UI Elements sample (Java)"),
  /** All UI elements layout delegate implemented in Java. */
  ALL_UI_ELEMENTS_JAVA("All UI Elements sample (Java)"),
  /** Standard UI elements layout delegate implemented in Kotlin. */
  STANDARD_UI_ELEMENTS_KOTLIN("Standard UI Elements sample (Kotlin)"),
  /** All UI elements layout delegate implemented in Kotlin. */
  ALL_UI_ELEMENTS_KOTLIN("All UI Elements sample (Kotlin)"),
  /** Portrait bottom sheet layout delegate implemented in Java. */
  BOTTOM_SHEET_JAVA("Bottom Sheet sample (Java)"),
  /** Landscape bottom sheet layout delegate implemented in Java. */
  BOTTOM_SHEET_LANDSCAPE_JAVA("Bottom Sheet Landscape sample (Java)"),
  /** Portrait bottom sheet layout delegate implemented in Kotlin. */
  BOTTOM_SHEET_KT("Bottom Sheet sample (Kotlin)"),
  /** Landscape bottom sheet layout delegate implemented in Kotlin. */
  BOTTOM_SHEET_LANDSCAPE_KT("Bottom Sheet Landscape sample (Kotlin)");

  /** Helper for handling layout delegate types in Intents and Deep Link URIs. */
  object IntentHelper {
    /** Intent string extra key used to pass the selected [LayoutDelegateType]. */
    const val EXTRA_LAYOUT_DELEGATE_TYPE = "LAYOUT_DELEGATE_TYPE"
    /** Deep link query parameter key `layout_delegate`. */
    const val QUERY_PARAM_LAYOUT_DELEGATE = "layout_delegate"

    /**
     * Parses a string into a [LayoutDelegateType].
     *
     * Matches enum names (case-insensitive, hyphen/underscore-insensitive) or display names.
     */
    @JvmStatic
    fun parseType(value: String?): LayoutDelegateType {
      val trimmed = value?.trim()?.takeIf { it.isNotEmpty() } ?: return NONE
      val normalized = trimmed.uppercase(Locale.US).replace('-', '_')
      return entries.firstOrNull { type ->
        type.name == normalized || type.displayName.equals(trimmed, ignoreCase = true)
      } ?: NONE
    }

    /**
     * Safely retrieves and parses the layout delegate type from the given deep link URI query
     * parameters. Returns [NONE] if the URI is null, is not hierarchical, doesn't contain the
     * parameter, or contains an invalid value.
     */
    @JvmStatic
    fun fromUri(uri: Uri?): LayoutDelegateType {
      if (uri == null || !uri.isHierarchical) {
        return NONE
      }

      return parseType(uri.getQueryParameter(QUERY_PARAM_LAYOUT_DELEGATE))
    }

    /**
     * Safely retrieves and parses the layout delegate type from the given intent. Checks both
     * intent extras ([EXTRA_LAYOUT_DELEGATE_TYPE]) and deep link URI query parameters. Returns
     * [NONE] if the intent is null, doesn't contain the parameter, or contains an invalid value.
     */
    @JvmStatic
    fun fromIntent(intent: Intent?): LayoutDelegateType {
      if (intent == null) {
        return NONE
      }

      val type = parseType(intent.getStringExtra(EXTRA_LAYOUT_DELEGATE_TYPE))
      return if (type != NONE) type else fromUri(intent.data)
    }
  }
}

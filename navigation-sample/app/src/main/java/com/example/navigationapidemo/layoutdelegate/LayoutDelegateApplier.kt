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
import androidx.annotation.MainThread
import androidx.annotation.VisibleForTesting
import com.google.android.libraries.navigation.NavigationFragment
import com.google.android.libraries.navigation.NavigationView
import com.google.android.libraries.navigation.layoutcustomization.NavigationLayoutDelegate

/** Applier for layout delegates in the navigation sample application. */
object LayoutDelegateApplier {

  /** Applies the appropriate layout delegate to the given [NavigationFragment]. */
  @MainThread
  @JvmStatic
  fun applyLayoutDelegate(type: LayoutDelegateType?, fragment: NavigationFragment?) {
    if (type == null || fragment == null) {
      return
    }
    applyLayoutDelegateToConsumer(type, fragment::setLayoutDelegate)
  }

  /** Applies the appropriate layout delegate to the given [NavigationView]. */
  @MainThread
  @JvmStatic
  fun applyLayoutDelegate(type: LayoutDelegateType?, view: NavigationView?) {
    if (type == null || view == null) {
      return
    }
    applyLayoutDelegateToConsumer(type, view::setLayoutDelegate)
  }

  /**
   * Instantiates the [NavigationLayoutDelegate] for [type] and passes it to [applier], or does
   * nothing when [type] is [LayoutDelegateType.NONE].
   */
  @MainThread
  @VisibleForTesting
  internal fun applyLayoutDelegateToConsumer(
    type: LayoutDelegateType,
    applier: (NavigationLayoutDelegate) -> Unit,
  ) {
    when (type) {
      LayoutDelegateType.STANDARD_UI_ELEMENTS_JAVA -> applier(StandardUiElementsLayoutDelegate())
      LayoutDelegateType.ALL_UI_ELEMENTS_JAVA -> applier(AllUiElementsLayoutDelegate())
      LayoutDelegateType.STANDARD_UI_ELEMENTS_KOTLIN ->
        applier(StandardUiElementsLayoutDelegateKt())
      LayoutDelegateType.ALL_UI_ELEMENTS_KOTLIN -> applier(AllUiElementsLayoutDelegateKt())
      LayoutDelegateType.BOTTOM_SHEET_JAVA -> applier(BottomSheetLayoutDelegate())
      LayoutDelegateType.BOTTOM_SHEET_LANDSCAPE_JAVA ->
        applier(BottomSheetLandscapeLayoutDelegate())
      LayoutDelegateType.BOTTOM_SHEET_KT -> applier(BottomSheetLayoutDelegateKt())
      LayoutDelegateType.BOTTOM_SHEET_LANDSCAPE_KT ->
        applier(BottomSheetLandscapeLayoutDelegateKt())
      LayoutDelegateType.NONE -> {}
    }
  }

  /**
   * Extracts the layout delegate type from the intent and applies it to the given
   * [NavigationFragment].
   */
  @MainThread
  @JvmStatic
  fun applyLayoutDelegateFromIntent(intent: Intent?, fragment: NavigationFragment?) {
    if (intent != null && fragment != null) {
      applyLayoutDelegate(LayoutDelegateType.IntentHelper.fromIntent(intent), fragment)
    }
  }

  /**
   * Extracts the layout delegate type from the intent and applies it to the given [NavigationView].
   */
  @MainThread
  @JvmStatic
  fun applyLayoutDelegateFromIntent(intent: Intent?, view: NavigationView?) {
    if (intent != null && view != null) {
      applyLayoutDelegate(LayoutDelegateType.IntentHelper.fromIntent(intent), view)
    }
  }
}

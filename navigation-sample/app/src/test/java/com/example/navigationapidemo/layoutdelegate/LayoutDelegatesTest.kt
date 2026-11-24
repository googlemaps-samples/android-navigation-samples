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

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Outline
import android.view.View
import androidx.constraintlayout.widget.ConstraintLayout
import com.google.android.libraries.navigation.layoutcustomization.AutoHidingVerticalLayout
import com.google.android.libraries.navigation.layoutcustomization.NavigationLayoutDelegate
import com.google.android.libraries.navigation.layoutcustomization.NavigationUiButton.ButtonKnownType.COMPASS
import com.google.maps.android.robolectric.powerassert.assertGeo
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Headless JVM Robolectric unit tests for the Kotlin [NavigationLayoutDelegate] implementations
 * ([StandardUiElementsLayoutDelegateKt], [AllUiElementsLayoutDelegateKt],
 * [BottomSheetLayoutDelegateKt], and [BottomSheetLandscapeLayoutDelegateKt]) and their structural
 * parity with the corresponding Java layout delegates.
 *
 * Uses **Kotlin Power-Assert** (`assertGeo`) to verify view hierarchy attachments, constraint
 * geometry, high-priority compass button configuration, bottom sheet expand/collapse transitions,
 * and prompt lifecycle.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class LayoutDelegatesTest {

  private lateinit var activity: Activity

  @Before
  fun setUp() {
    activity = Robolectric.buildActivity(Activity::class.java).create().get()
  }

  private fun executeFullStateMachine(
    delegate: NavigationLayoutDelegate,
    wideMode: Boolean = false,
    expectWideSplitGuideline: Boolean = false,
  ): FakeNavigationUiParent {
    val parent = FakeNavigationUiParent(activity)
    val readyState = FakeNavigationReadyUiState(activity, wideMode = wideMode)
    val activeState = FakeActiveGuidanceUiState(activity, readyState, wideMode = wideMode)
    val prompt1 = View(activity).apply { id = View.generateViewId() }
    val prompt2 = View(activity).apply { id = View.generateViewId() }

    // 1. Enter Navigation Ready
    delegate.onEnterNavigationReady(parent, readyState)
    val rootLayout = checkNotNull(parent.currentLayout as? ConstraintLayout)
    assertGeo(
      readyState.viewport.parent === rootLayout &&
        readyState.googleLogo.parent === rootLayout &&
        readyState.navigationReadyButtons.all { it.view.parent != null }
    )

    // 2. Enter Active Guidance
    delegate.onEnterActiveGuidance(parent, readyState, activeState)
    val compassButton = activeState.activeGuidanceButtons.first { it.type == COMPASS }.view
    val nonCompassButton = activeState.activeGuidanceButtons.first { it.type != COMPASS }.view
    val compassParams = compassButton.layoutParams as? AutoHidingVerticalLayout.LayoutParams
    val nonCompassParams = nonCompassButton.layoutParams as? AutoHidingVerticalLayout.LayoutParams
    assertGeo(
      activeState.turnCard.parent === rootLayout &&
        readyState.navigationReadyButtons.all { it.view.parent == null } &&
        activeState.activeGuidanceButtons.all { it.view.parent != null } &&
        compassParams?.isHighPriority == true &&
        nonCompassParams?.isHighPriority == false
    )

    // Verify viewport constraints in portrait vs wide-mode 50% guideline split
    val viewportLp = activeState.viewport.layoutParams as ConstraintLayout.LayoutParams
    if (expectWideSplitGuideline) {
      val guideline = checkNotNull(findHalfwayGuideline(rootLayout))
      assertGeo(
        viewportLp.startToStart == guideline.id &&
          viewportLp.bottomToBottom == ConstraintLayout.LayoutParams.PARENT_ID
      )
    } else {
      assertGeo(viewportLp.startToStart == ConstraintLayout.LayoutParams.PARENT_ID)
    }

    // 3. Prompt lifecycle: Show -> Change -> Hide
    delegate.onShowPrompt(parent, prompt1)
    assertGeo(prompt1.parent === rootLayout)

    delegate.onChangePrompt(parent, prompt1, prompt2)
    assertGeo(prompt1.parent == null && prompt2.parent === rootLayout)

    delegate.onHidePrompt(parent, prompt2)
    assertGeo(prompt2.parent == null)

    // 4. Size change callback in Active Guidance preserves hierarchy & constraints
    delegate.onSizeChanged(parent, activeState)
    val viewportAfterResize = activeState.viewport.layoutParams as ConstraintLayout.LayoutParams
    assertGeo(
      activeState.turnCard.parent === rootLayout &&
        (if (expectWideSplitGuideline) {
          viewportAfterResize.bottomToBottom == ConstraintLayout.LayoutParams.PARENT_ID
        } else {
          viewportAfterResize.startToStart == ConstraintLayout.LayoutParams.PARENT_ID
        })
    )

    // 5. Leave Active Guidance -> tears down active guidance views & restores Navigation Ready
    delegate.onLeaveActiveGuidance(parent, activeState, readyState)
    val keepsBottomSheetInReady = delegate is BottomSheetLayoutDelegateKt
    assertGeo(
      activeState.turnCard.parent == null &&
        activeState.etaCard.parent == null &&
        activeState.tripProgressBar.parent == null &&
        activeState.speedWidget.parent == null &&
        activeState.activeGuidanceButtons.all { it.view.parent == null } &&
        ((findBottomSheet(rootLayout) != null) == keepsBottomSheetInReady) &&
        readyState.navigationReadyButtons.all { it.view.parent != null }
    )

    // 6. Leave Navigation Ready -> detaches layout from NavigationUiParent
    delegate.onLeaveNavigationReady(parent, readyState)
    assertGeo(parent.currentLayout == null && rootLayout.childCount == 0)

    return parent
  }

  @Test
  fun standardUiElementsLayoutDelegateKt_completesFullLifecycleStateMachine() {
    executeFullStateMachine(StandardUiElementsLayoutDelegateKt(), wideMode = false)
  }

  @Test
  fun allUiElementsLayoutDelegateKt_supportsPortraitAndWideModeConstraintsAndWidgets() {
    val delegate = AllUiElementsLayoutDelegateKt()
    val parent = FakeNavigationUiParent(activity)
    val readyState = FakeNavigationReadyUiState(activity, wideMode = false)
    val activePortrait = FakeActiveGuidanceUiState(activity, readyState, wideMode = false)

    delegate.onEnterNavigationReady(parent, readyState)
    delegate.onEnterActiveGuidance(parent, readyState, activePortrait)
    val root = checkNotNull(parent.currentLayout as? ConstraintLayout)

    val portraitViewportLp = activePortrait.viewport.layoutParams as ConstraintLayout.LayoutParams
    assertGeo(
      activePortrait.etaCard.parent === root &&
        activePortrait.tripProgressBar.parent != null &&
        activePortrait.speedWidget.parent != null &&
        portraitViewportLp.startToStart == ConstraintLayout.LayoutParams.PARENT_ID &&
        portraitViewportLp.bottomToTop == activePortrait.etaCard.id
    )

    // Transition portrait -> wide mode via onSizeChanged using the same attached state views
    activePortrait.wideMode = true
    delegate.onSizeChanged(parent, activePortrait)
    val guideline = checkNotNull(findHalfwayGuideline(root))
    val wideViewportLp = activePortrait.viewport.layoutParams as ConstraintLayout.LayoutParams
    assertGeo(
      wideViewportLp.startToStart == guideline.id &&
        wideViewportLp.bottomToBottom == ConstraintLayout.LayoutParams.PARENT_ID
    )

    // Transition back wide -> portrait via onSizeChanged
    activePortrait.wideMode = false
    delegate.onSizeChanged(parent, activePortrait)
    val restoredViewportLp = activePortrait.viewport.layoutParams as ConstraintLayout.LayoutParams
    assertGeo(
      restoredViewportLp.startToStart == ConstraintLayout.LayoutParams.PARENT_ID &&
        restoredViewportLp.bottomToTop == activePortrait.etaCard.id
    )

    delegate.onLeaveActiveGuidance(parent, activePortrait, readyState)
    assertGeo(
      activePortrait.etaCard.parent == null &&
        activePortrait.tripProgressBar.parent == null &&
        activePortrait.speedWidget.parent == null &&
        activePortrait.activeGuidanceButtons.all { it.view.parent == null }
    )

    // Also run the full state machine starting directly in wideMode = true
    executeFullStateMachine(
      AllUiElementsLayoutDelegateKt(),
      wideMode = true,
      expectWideSplitGuideline = true,
    )
  }

  @Test
  fun bottomSheetLayoutDelegateKt_togglesBottomSheetHeightAnchorsPromptAndGeneratesRoundedOutline() {
    val delegate = BottomSheetLayoutDelegateKt()
    val parent = FakeNavigationUiParent(activity)
    val readyState = FakeNavigationReadyUiState(activity)
    val activeState = FakeActiveGuidanceUiState(activity, readyState)

    delegate.onEnterNavigationReady(parent, readyState)
    delegate.onEnterActiveGuidance(parent, readyState, activeState)

    val rootLayout = checkNotNull(parent.currentLayout as? ConstraintLayout)
    val bottomSheet = checkNotNull(findBottomSheet(rootLayout))

    val collapsedHeight = bottomSheet.layoutParams.height
    val screenHeight = activity.resources.displayMetrics.heightPixels

    // Clicking the bottom sheet expands it to 50% of the screen height
    bottomSheet.performClick()
    val expandedHeight = bottomSheet.layoutParams.height
    assertGeo(
      collapsedHeight > 0 &&
        expandedHeight == (screenHeight * 0.50f).toInt() &&
        expandedHeight > collapsedHeight
    )

    // Clicking again collapses it back to its original 110dp height
    bottomSheet.performClick()
    assertGeo(bottomSheet.layoutParams.height == collapsedHeight)

    // Showing a prompt anchors it above the bottom sheet and configures rounded-corner Outline
    val prompt = View(activity).apply { id = View.generateViewId() }
    delegate.onShowPrompt(parent, prompt)
    val promptLp = prompt.layoutParams as ConstraintLayout.LayoutParams
    val viewportLp = activeState.viewport.layoutParams as ConstraintLayout.LayoutParams
    assertGeo(
      prompt.parent === rootLayout &&
        promptLp.bottomToTop == bottomSheet.id &&
        viewportLp.bottomToTop == prompt.id &&
        prompt.clipToOutline &&
        prompt.outlineProvider != null &&
        prompt.background != null
    )

    // Invoke ViewOutlineProvider.getOutline directly to verify non-empty rounded rect outline
    prompt.layout(0, 0, 320, 120)
    val outline = Outline()
    prompt.outlineProvider.getOutline(prompt, outline)
    assertGeo(!outline.isEmpty && outline.radius > 0f)

    // Also run the full state machine on a fresh BottomSheetLayoutDelegateKt instance
    executeFullStateMachine(BottomSheetLayoutDelegateKt(), wideMode = false)
  }

  @Test
  fun bottomSheetLandscapeLayoutDelegateKt_adaptsConstraintsAcrossPortraitAndLandscapeAndNullReadyState() {
    // 1. Portrait full state machine
    executeFullStateMachine(BottomSheetLandscapeLayoutDelegateKt(), wideMode = false)

    // 2. Null NavigationReadyUiState guard does not crash and still attaches root container
    val nullStateParent = FakeNavigationUiParent(activity)
    val nullStateDelegate = BottomSheetLandscapeLayoutDelegateKt()
    nullStateDelegate.onEnterNavigationReady(nullStateParent, null)
    assertGeo(nullStateParent.currentLayout is ConstraintLayout)

    // 3. Landscape (wide mode) bottom sheet expansion/collapse with active prompt constraints
    val originalOrientation = activity.resources.configuration.orientation
    activity.resources.configuration.orientation = Configuration.ORIENTATION_LANDSCAPE
    try {
      val delegate = BottomSheetLandscapeLayoutDelegateKt()
      val parent = FakeNavigationUiParent(activity)
      val readyState = FakeNavigationReadyUiState(activity, wideMode = true)
      val activeState = FakeActiveGuidanceUiState(activity, readyState, wideMode = true)

      delegate.onEnterNavigationReady(parent, readyState)
      delegate.onEnterActiveGuidance(parent, readyState, activeState)

      val rootLayout = checkNotNull(parent.currentLayout as? ConstraintLayout)
      val bottomSheet = checkNotNull(findBottomSheet(rootLayout))
      val collapsedHeight = bottomSheet.layoutParams.height
      val guideline = checkNotNull(findHalfwayGuideline(rootLayout))
      val initialViewportLp = activeState.viewport.layoutParams as ConstraintLayout.LayoutParams
      assertGeo(initialViewportLp.startToStart == guideline.id && collapsedHeight > 0)

      val prompt = View(activity).apply { id = View.generateViewId() }
      delegate.onShowPrompt(parent, prompt)

      // Collapsed landscape: prompt anchored above bottomSheet; bottomSheet has fixed height
      val collapsedPromptLp = prompt.layoutParams as ConstraintLayout.LayoutParams
      val collapsedSheetLp = bottomSheet.layoutParams as ConstraintLayout.LayoutParams
      assertGeo(
        collapsedPromptLp.bottomToTop == bottomSheet.id &&
          collapsedSheetLp.topToTop == ConstraintLayout.LayoutParams.UNSET &&
          collapsedSheetLp.height == collapsedHeight
      )

      // First click expands bottom sheet to overlap turnCard and re-anchors prompt to PARENT_ID
      bottomSheet.performClick()
      val expandedPromptLp = prompt.layoutParams as ConstraintLayout.LayoutParams
      val expandedSheetLp = bottomSheet.layoutParams as ConstraintLayout.LayoutParams
      assertGeo(
        prompt.parent === rootLayout &&
          expandedSheetLp.topToTop == activeState.turnCard.id &&
          expandedSheetLp.height == ConstraintLayout.LayoutParams.MATCH_CONSTRAINT &&
          expandedPromptLp.bottomToBottom == ConstraintLayout.LayoutParams.PARENT_ID
      )

      // Second click collapses bottom sheet back and restores prompt above bottomSheet
      bottomSheet.performClick()
      val recollapsedPromptLp = prompt.layoutParams as ConstraintLayout.LayoutParams
      val recollapsedSheetLp = bottomSheet.layoutParams as ConstraintLayout.LayoutParams
      assertGeo(
        recollapsedSheetLp.topToTop == ConstraintLayout.LayoutParams.UNSET &&
          recollapsedSheetLp.height == collapsedHeight &&
          recollapsedPromptLp.bottomToTop == bottomSheet.id
      )

      delegate.onHidePrompt(parent, prompt)
      assertGeo(prompt.parent == null && bottomSheet.parent === rootLayout)
    } finally {
      activity.resources.configuration.orientation = originalOrientation
    }
  }

  @Test
  fun layoutDelegates_handleAdversarialLeaveWhilePromptVisibleAndReEnterActiveGuidance() {
    val delegates =
      listOf(
        StandardUiElementsLayoutDelegateKt(),
        AllUiElementsLayoutDelegateKt(),
        BottomSheetLayoutDelegateKt(),
        BottomSheetLandscapeLayoutDelegateKt(),
      )

    for (delegate in delegates) {
      val parent = FakeNavigationUiParent(activity)
      val readyState = FakeNavigationReadyUiState(activity, wideMode = false)
      val activeState1 = FakeActiveGuidanceUiState(activity, readyState, wideMode = false)
      val prompt = View(activity).apply { id = View.generateViewId() }

      delegate.onEnterNavigationReady(parent, readyState)
      delegate.onEnterActiveGuidance(parent, readyState, activeState1)
      val root = checkNotNull(parent.currentLayout as? ConstraintLayout)

      // Expand bottom sheet if present and show a prompt before leaving active guidance
      findBottomSheet(root)?.performClick()
      delegate.onShowPrompt(parent, prompt)
      assertGeo(prompt.parent === root)

      // Leaving active guidance while prompt is visible / bottom sheet expanded must not crash.
      // BottomSheetLayoutDelegateKt intentionally keeps its bottom sheet attached in NavigationReady.
      delegate.onLeaveActiveGuidance(parent, activeState1, readyState)
      val keepsBottomSheetInReady = delegate is BottomSheetLayoutDelegateKt
      assertGeo(
        activeState1.turnCard.parent == null &&
          ((findBottomSheet(root) != null) == keepsBottomSheetInReady) &&
          activeState1.activeGuidanceButtons.all { it.view.parent == null } &&
          readyState.navigationReadyButtons.all { it.view.parent != null }
      )

      // Clean up prompt if the delegate expects SDK to hide it, then re-enter ActiveGuidance
      if (prompt.parent != null) {
        delegate.onHidePrompt(parent, prompt)
      }
      assertGeo(prompt.parent == null)

      val activeState2 = FakeActiveGuidanceUiState(activity, readyState, wideMode = false)
      delegate.onEnterActiveGuidance(parent, readyState, activeState2)
      val rootAfterReenter = checkNotNull(parent.currentLayout as? ConstraintLayout)
      assertGeo(
        activeState2.turnCard.parent === rootAfterReenter &&
          activeState2.activeGuidanceButtons.all { it.view.parent != null } &&
          readyState.navigationReadyButtons.all { it.view.parent == null }
      )

      delegate.onLeaveActiveGuidance(parent, activeState2, readyState)
      delegate.onLeaveNavigationReady(parent, readyState)
      assertGeo(parent.currentLayout == null && rootAfterReenter.childCount == 0)
    }
  }

  @Test
  fun javaAndKotlinLayoutDelegates_produceMatchingChildHierarchyAcrossPortraitWidePromptAndLeaveStates() {
    val pairs =
      listOf(
        StandardUiElementsLayoutDelegate() to StandardUiElementsLayoutDelegateKt(),
        AllUiElementsLayoutDelegate() to AllUiElementsLayoutDelegateKt(),
        BottomSheetLayoutDelegate() to BottomSheetLayoutDelegateKt(),
        BottomSheetLandscapeLayoutDelegate() to BottomSheetLandscapeLayoutDelegateKt(),
      )

    for (wideMode in listOf(false, true)) {
      for ((javaDelegate, kotlinDelegate) in pairs) {
        val javaParent = FakeNavigationUiParent(activity)
        val ktParent = FakeNavigationUiParent(activity)
        val javaReady = FakeNavigationReadyUiState(activity, wideMode = wideMode)
        val ktReady = FakeNavigationReadyUiState(activity, wideMode = wideMode)
        val javaActive = FakeActiveGuidanceUiState(activity, javaReady, wideMode = wideMode)
        val ktActive = FakeActiveGuidanceUiState(activity, ktReady, wideMode = wideMode)

        javaDelegate.onEnterNavigationReady(javaParent, javaReady)
        kotlinDelegate.onEnterNavigationReady(ktParent, ktReady)

        val javaRoot = checkNotNull(javaParent.currentLayout as? ConstraintLayout)
        val ktRoot = checkNotNull(ktParent.currentLayout as? ConstraintLayout)
        assertGeo(ktRoot.childCount == javaRoot.childCount)

        javaDelegate.onEnterActiveGuidance(javaParent, javaReady, javaActive)
        kotlinDelegate.onEnterActiveGuidance(ktParent, ktReady, ktActive)
        assertGeo(ktRoot.childCount == javaRoot.childCount)

        // Prompt show & hide parity
        val javaPrompt = View(activity).apply { id = View.generateViewId() }
        val ktPrompt = View(activity).apply { id = View.generateViewId() }
        javaDelegate.onShowPrompt(javaParent, javaPrompt)
        kotlinDelegate.onShowPrompt(ktParent, ktPrompt)
        assertGeo(ktRoot.childCount == javaRoot.childCount)

        javaDelegate.onHidePrompt(javaParent, javaPrompt)
        kotlinDelegate.onHidePrompt(ktParent, ktPrompt)
        assertGeo(ktRoot.childCount == javaRoot.childCount)

        // Leave ActiveGuidance & NavigationReady parity
        javaDelegate.onLeaveActiveGuidance(javaParent, javaActive, javaReady)
        kotlinDelegate.onLeaveActiveGuidance(ktParent, ktActive, ktReady)
        assertGeo(ktRoot.childCount == javaRoot.childCount)

        javaDelegate.onLeaveNavigationReady(javaParent, javaReady)
        kotlinDelegate.onLeaveNavigationReady(ktParent, ktReady)
        assertGeo(
          ktParent.currentLayout == null &&
            javaParent.currentLayout == null &&
            ktRoot.childCount == javaRoot.childCount
        )
      }
    }
  }
}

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

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import androidx.constraintlayout.widget.ConstraintLayout
import com.example.navigationapidemo.R
import com.example.navigationapidemo.layoutdelegate.FakeActiveGuidanceUiState
import com.example.navigationapidemo.layoutdelegate.FakeNavigationReadyUiState
import com.example.navigationapidemo.layoutdelegate.FakeNavigationUiParent
import com.example.navigationapidemo.layoutdelegate.findHalfwayGuideline
import com.google.android.libraries.navigation.layoutcustomization.StyleValues.headerNominalHeightDp
import com.google.maps.android.robolectric.powerassert.assertGeo
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class AgenticNavigationLayoutAndGuardTest {

    private lateinit var activity: Activity

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).create().get()
    }

    @Test
    fun portraitMode_anchorsLogoDirectlyAboveEtaOrPromptAndCapsAssistantAboveLogo() {
        val micView = View(activity).apply { id = View.generateViewId() }
        val answerView = View(activity).apply { id = View.generateViewId() }
        val stopConfirmView = View(activity).apply { id = View.generateViewId() }
        val delegate = AgenticNavigationLayoutDelegate(micView, answerView, stopConfirmView)

        val parent = FakeNavigationUiParent(activity)
        val readyState = FakeNavigationReadyUiState(activity, wideMode = false)
        val activeState = FakeActiveGuidanceUiState(activity, readyState, wideMode = false)
        val prompt = View(activity).apply { id = View.generateViewId() }

        delegate.onEnterNavigationReady(parent, readyState)
        delegate.onEnterActiveGuidance(parent, readyState, activeState)

        val logoLp = activeState.googleLogo.layoutParams as ConstraintLayout.LayoutParams
        val answerLp = answerView.layoutParams as ConstraintLayout.LayoutParams
        val micLp = micView.layoutParams as ConstraintLayout.LayoutParams
        val viewportLp = activeState.viewport.layoutParams as ConstraintLayout.LayoutParams
        val headerPx =
            TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_DIP,
                    headerNominalHeightDp().toFloat(),
                    activity.resources.displayMetrics,
                )
                .toInt()

        assertGeo(
            logoLp.bottomToTop == activeState.etaCard.id &&
                answerLp.bottomToTop == activeState.googleLogo.id &&
                answerLp.topToTop == ConstraintLayout.LayoutParams.PARENT_ID &&
                answerLp.topMargin > headerPx &&
                micLp.bottomToTop == answerView.id &&
                micLp.topToTop == ConstraintLayout.LayoutParams.PARENT_ID &&
                micLp.topMargin >= headerPx &&
                viewportLp.topMargin >= headerPx &&
                viewportLp.bottomToTop == answerView.id
        )

        delegate.onShowPrompt(parent, prompt)
        val logoWithPromptLp = activeState.googleLogo.layoutParams as ConstraintLayout.LayoutParams
        assertGeo(logoWithPromptLp.bottomToTop == prompt.id)

        delegate.onHidePrompt(parent, prompt)
        val logoAfterHideLp = activeState.googleLogo.layoutParams as ConstraintLayout.LayoutParams
        assertGeo(logoAfterHideLp.bottomToTop == activeState.etaCard.id)
    }

    @Test
    fun wideMode_anchorsLogoAtBottomStartAndPlacesAssistantInEndHalfUnderViewport() {
        val micView = View(activity).apply { id = View.generateViewId() }
        val answerView = View(activity).apply { id = View.generateViewId() }
        val stopConfirmView = View(activity).apply { id = View.generateViewId() }
        val delegate = AgenticNavigationLayoutDelegate(micView, answerView, stopConfirmView)

        val parent = FakeNavigationUiParent(activity)
        val readyState = FakeNavigationReadyUiState(activity, wideMode = true)
        val activeState = FakeActiveGuidanceUiState(activity, readyState, wideMode = true)
        val prompt = View(activity).apply { id = View.generateViewId() }

        delegate.onEnterNavigationReady(parent, readyState)
        delegate.onEnterActiveGuidance(parent, readyState, activeState)
        val root = checkNotNull(parent.currentLayout as? ConstraintLayout)
        val guideline = checkNotNull(findHalfwayGuideline(root))

        val logoLp = activeState.googleLogo.layoutParams as ConstraintLayout.LayoutParams
        val answerLp = answerView.layoutParams as ConstraintLayout.LayoutParams
        val micLp = micView.layoutParams as ConstraintLayout.LayoutParams
        val viewportLp = activeState.viewport.layoutParams as ConstraintLayout.LayoutParams

        assertGeo(
            logoLp.startToStart == ConstraintLayout.LayoutParams.PARENT_ID &&
                logoLp.bottomToTop == activeState.etaCard.id &&
                answerLp.startToStart == guideline.id &&
                answerLp.endToEnd == ConstraintLayout.LayoutParams.PARENT_ID &&
                answerLp.bottomToBottom == ConstraintLayout.LayoutParams.PARENT_ID &&
                micLp.startToStart == guideline.id &&
                micLp.bottomToTop == answerView.id &&
                viewportLp.startToStart == guideline.id &&
                viewportLp.bottomToTop == micView.id
        )

        delegate.onShowPrompt(parent, prompt)
        val logoWithPromptLp = activeState.googleLogo.layoutParams as ConstraintLayout.LayoutParams
        assertGeo(logoWithPromptLp.bottomToTop == prompt.id)
    }

    @Test
    fun shouldResetDemoOnTripCompleted_requiresArrivalOrCloseProximity() {
        assertGeo(
            AgenticNavActivity.shouldResetDemoOnTripCompleted(
                hasArrived = true,
                isGuidanceRunning = true,
                remainingMeters = 500,
            )
        )
        assertGeo(
            AgenticNavActivity.shouldResetDemoOnTripCompleted(
                hasArrived = false,
                isGuidanceRunning = true,
                remainingMeters = AgenticNavActivity.COMPLETE_TRIP_RESET_DISTANCE_METERS,
            )
        )
        assertGeo(
            !AgenticNavActivity.shouldResetDemoOnTripCompleted(
                hasArrived = false,
                isGuidanceRunning = true,
                remainingMeters = AgenticNavActivity.COMPLETE_TRIP_RESET_DISTANCE_METERS + 1,
            )
        )
        assertGeo(
            !AgenticNavActivity.shouldResetDemoOnTripCompleted(
                hasArrived = false,
                isGuidanceRunning = true,
                remainingMeters = null,
            )
        )
        assertGeo(
            !AgenticNavActivity.shouldResetDemoOnTripCompleted(
                hasArrived = false,
                isGuidanceRunning = false,
                remainingMeters = 0,
            )
        )
    }

    @Test
    fun transcriptOverlay_isOpaqueFullScreenPage() {
        val root =
            LayoutInflater.from(activity)
                .inflate(R.layout.activity_agentic_nav, null, false)
        val overlay = root.findViewById<View>(R.id.agentic_transcript_overlay)
        val bg = overlay.background as? ColorDrawable
        assertGeo(
            bg != null &&
                Color.alpha(bg.color) == 255 &&
                overlay.isClickable &&
                overlay.isFocusable
        )
    }
}

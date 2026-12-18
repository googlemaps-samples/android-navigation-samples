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
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintLayout
import com.example.navigationapidemo.R
import com.example.navigationapidemo.layoutdelegate.FakeActiveGuidanceUiState
import com.example.navigationapidemo.layoutdelegate.FakeNavigationReadyUiState
import com.example.navigationapidemo.layoutdelegate.FakeNavigationUiParent
import com.example.navigationapidemo.layoutdelegate.findHalfwayGuideline
import com.google.android.libraries.navigation.layoutcustomization.ActiveGuidanceUiState
import com.google.android.libraries.navigation.layoutcustomization.AutoHidingVerticalLayout
import com.google.android.libraries.navigation.layoutcustomization.NavigationReadyUiState
import com.google.android.libraries.navigation.layoutcustomization.NavigationUiButton
import com.google.android.libraries.navigation.layoutcustomization.NavigationUiButton.ButtonKnownType.COMPASS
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
        activity.setTheme(R.style.AgenticNavTheme)
    }

    @Test
    fun portraitMode_anchorsAnswerAboveEtaOrPromptAndLogoAboveAnswer() {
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
        val root = checkNotNull(parent.currentLayout as? ConstraintLayout)
        val buttonsContainer = findButtonsContainer(root)
        val buttonsLp = buttonsContainer.layoutParams as ConstraintLayout.LayoutParams
        val headerPx = dpToPx(headerNominalHeightDp())

        assertGeo(
            answerLp.bottomToTop == activeState.etaCard.id &&
                answerLp.topToTop == ConstraintLayout.LayoutParams.PARENT_ID &&
                answerLp.topMargin > headerPx &&
                logoLp.bottomToTop == answerView.id &&
                micLp.bottomToTop == activeState.googleLogo.id &&
                micLp.topToTop == ConstraintLayout.LayoutParams.PARENT_ID &&
                micLp.topMargin >= headerPx &&
                buttonsLp.bottomToTop == answerView.id &&
                viewportLp.topMargin >= headerPx &&
                viewportLp.bottomToTop == answerView.id
        )

        delegate.onShowPrompt(parent, prompt)
        val answerWithPromptLp = answerView.layoutParams as ConstraintLayout.LayoutParams
        val logoWithPromptLp = activeState.googleLogo.layoutParams as ConstraintLayout.LayoutParams
        assertGeo(
            answerWithPromptLp.bottomToTop == prompt.id &&
                logoWithPromptLp.bottomToTop == answerView.id
        )

        delegate.onHidePrompt(parent, prompt)
        val answerAfterHideLp = answerView.layoutParams as ConstraintLayout.LayoutParams
        val logoAfterHideLp = activeState.googleLogo.layoutParams as ConstraintLayout.LayoutParams
        assertGeo(
            answerAfterHideLp.bottomToTop == activeState.etaCard.id &&
                logoAfterHideLp.bottomToTop == answerView.id
        )
    }

    @Test
    fun wideMode_anchorsLogoAtBottomStartAndCapsAnswerBesideButtons() {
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
        val buttonsContainer = findButtonsContainer(root)

        val logoLp = activeState.googleLogo.layoutParams as ConstraintLayout.LayoutParams
        val answerLp = answerView.layoutParams as ConstraintLayout.LayoutParams
        val micLp = micView.layoutParams as ConstraintLayout.LayoutParams
        val buttonsLp = buttonsContainer.layoutParams as ConstraintLayout.LayoutParams
        val viewportLp = activeState.viewport.layoutParams as ConstraintLayout.LayoutParams

        assertGeo(
            logoLp.startToStart == ConstraintLayout.LayoutParams.PARENT_ID &&
                logoLp.bottomToTop == activeState.etaCard.id &&
                buttonsLp.bottomToBottom == ConstraintLayout.LayoutParams.PARENT_ID &&
                answerLp.startToStart == guideline.id &&
                answerLp.endToStart == buttonsContainer.id &&
                answerLp.bottomToBottom == ConstraintLayout.LayoutParams.PARENT_ID &&
                answerLp.matchConstraintMaxHeight ==
                    dpToPx(AgenticNavigationLayoutDelegate.WIDE_MODE_ANSWER_CARD_MAX_HEIGHT_DP) &&
                micLp.startToStart == guideline.id &&
                micLp.bottomToTop == answerView.id &&
                viewportLp.startToStart == guideline.id &&
                viewportLp.bottomToTop == answerView.id
        )

        delegate.onShowPrompt(parent, prompt)
        val logoWithPromptLp = activeState.googleLogo.layoutParams as ConstraintLayout.LayoutParams
        assertGeo(logoWithPromptLp.bottomToTop == prompt.id)
    }

    @Test
    fun portraitMeasuredBounds_neverOverlapAndRecenterDoesNotShiftViewportOrButtons() {
        val inflater = LayoutInflater.from(activity)
        val micView = inflater.inflate(R.layout.view_agentic_mic_control, null, false)
        micView.findViewById<View>(R.id.agentic_voice_button).visibility = View.VISIBLE
        micView.findViewById<TextView>(R.id.agentic_transcript_pill_button).apply {
            text = "Transcript (2)"
            visibility = View.VISIBLE
        }
        micView.visibility = View.VISIBLE

        val answerView = inflater.inflate(R.layout.view_agentic_answer_footer, null, false)
        answerView.findViewById<TextView>(R.id.agentic_answer_text).text =
            "Turn onto Amphitheatre Parkway. ".repeat(24)
        val stopConfirmView = View(activity).apply { id = View.generateViewId(); visibility = View.GONE }

        val delegate = AgenticNavigationLayoutDelegate(micView, answerView, stopConfirmView)
        val parent = FakeNavigationUiParent(activity)
        val readyState = MeasuredNavigationReadyUiState(wideMode = false)
        val activeState = MeasuredActiveGuidanceUiState(readyState, wideMode = false)

        delegate.onEnterNavigationReady(parent, readyState)
        delegate.onEnterActiveGuidance(parent, readyState, activeState)
        val root = checkNotNull(parent.currentLayout as? ConstraintLayout)
        val buttonsContainer = findButtonsContainer(root)

        val widthPx = dpToPx(412)
        val heightPx = dpToPx(915)

        // 1. Card GONE: googleLogo sits directly above etaCard; viewport & buttons anchor to etaCard.
        answerView.visibility = View.GONE
        layoutAtSize(root, widthPx, heightPx)
        val initialViewportBottom = activeState.viewport.bottom
        val initialButtonsBottom = buttonsContainer.bottom
        assertGeo(activeState.googleLogo.bottom == activeState.etaCard.top) {
            dumpBounds("portrait-gone", root, activeState, buttonsContainer, micView, answerView)
        }
        assertGeo(initialViewportBottom == activeState.etaCard.top) {
            dumpBounds("portrait-gone", root, activeState, buttonsContainer, micView, answerView)
        }
        assertGeo(initialButtonsBottom == activeState.etaCard.top) {
            dumpBounds("portrait-gone", root, activeState, buttonsContainer, micView, answerView)
        }
        assertGeo(micView.bottom <= activeState.googleLogo.top) {
            dumpBounds("portrait-gone", root, activeState, buttonsContainer, micView, answerView)
        }

        // Simulate logo -> taller Re-center toggle: viewport and side buttons must not shift.
        activeState.logoStub.setTargetDp(140, 64)
        layoutAtSize(root, widthPx, heightPx)
        assertGeo(
            activeState.viewport.bottom == initialViewportBottom &&
                buttonsContainer.bottom == initialButtonsBottom &&
                micView.bottom <= activeState.googleLogo.top &&
                micView.top >= activeState.turnCard.bottom
        ) {
            dumpBounds("portrait-recenter", root, activeState, buttonsContainer, micView, answerView)
        }

        // 2. Long card VISIBLE: stacks cleanly above etaCard with logo -> mic above card, below turnCard.
        answerView.visibility = View.VISIBLE
        layoutAtSize(root, widthPx, heightPx)
        assertGeo(
            answerView.bottom <= activeState.etaCard.top &&
                activeState.googleLogo.bottom <= answerView.top &&
                micView.bottom <= activeState.googleLogo.top &&
                micView.top >= activeState.turnCard.bottom &&
                buttonsContainer.bottom <= answerView.top &&
                activeState.viewport.bottom <= answerView.top &&
                micView.right <= buttonsContainer.left
        ) {
            dumpBounds("portrait-visible", root, activeState, buttonsContainer, micView, answerView)
        }
    }

    @Test
    fun landscapeMeasuredBounds_preservesViewportSpaceWhenCardGoneAndVisible() {
        val inflater = LayoutInflater.from(activity)
        val micView = inflater.inflate(R.layout.view_agentic_mic_control, null, false)
        micView.findViewById<View>(R.id.agentic_voice_button).visibility = View.VISIBLE
        micView.visibility = View.VISIBLE

        val answerView = inflater.inflate(R.layout.view_agentic_answer_footer, null, false)
        answerView.findViewById<TextView>(R.id.agentic_answer_text).text =
            "The drop-off gate is on the right after the crosswalk. ".repeat(24)
        val stopConfirmView = View(activity).apply { id = View.generateViewId(); visibility = View.GONE }

        val delegate = AgenticNavigationLayoutDelegate(micView, answerView, stopConfirmView)
        val parent = FakeNavigationUiParent(activity)
        val readyState = MeasuredNavigationReadyUiState(wideMode = true)
        val activeState = MeasuredActiveGuidanceUiState(readyState, wideMode = true)

        delegate.onEnterNavigationReady(parent, readyState)
        delegate.onEnterActiveGuidance(parent, readyState, activeState)
        val root = checkNotNull(parent.currentLayout as? ConstraintLayout)
        val buttonsContainer = findButtonsContainer(root)

        val widthPx = dpToPx(915)
        val heightPx = dpToPx(412)

        // 1. Card GONE: viewport and buttonsContainer span the full 412dp landscape height.
        answerView.visibility = View.GONE
        layoutAtSize(root, widthPx, heightPx)
        assertGeo(activeState.viewport.height == heightPx) {
            dumpBounds("landscape-gone", root, activeState, buttonsContainer, micView, answerView)
        }
        assertGeo(buttonsContainer.bottom == heightPx) {
            dumpBounds("landscape-gone", root, activeState, buttonsContainer, micView, answerView)
        }
        assertGeo(micView.left >= widthPx / 2 && micView.right <= buttonsContainer.left && micView.bottom == heightPx) {
            dumpBounds("landscape-gone", root, activeState, buttonsContainer, micView, answerView)
        }

        // 2. Long card VISIBLE: card caps at <= 160dp, keeping >= 250dp viewport and uncrowded buttons.
        answerView.visibility = View.VISIBLE
        layoutAtSize(root, widthPx, heightPx)
        val maxCardPx = dpToPx(AgenticNavigationLayoutDelegate.WIDE_MODE_ANSWER_CARD_MAX_HEIGHT_DP)
        assertGeo(
            answerView.height in 1..maxCardPx &&
                answerView.right <= buttonsContainer.left &&
                activeState.viewport.height >= dpToPx(250) &&
                buttonsContainer.bottom == heightPx &&
                micView.bottom <= answerView.top &&
                micView.top >= 0
        ) {
            dumpBounds("landscape-visible", root, activeState, buttonsContainer, micView, answerView)
        }
    }

    @Test
    fun navReadyTopBarHeight_updatesViewportTopClearance() {
        val micView = View(activity).apply { id = View.generateViewId(); visibility = View.GONE }
        val answerView = View(activity).apply { id = View.generateViewId(); visibility = View.GONE }
        val stopConfirmView = View(activity).apply { id = View.generateViewId(); visibility = View.GONE }
        val delegate = AgenticNavigationLayoutDelegate(micView, answerView, stopConfirmView)

        val parent = FakeNavigationUiParent(activity)
        val readyState = FakeNavigationReadyUiState(activity, wideMode = false)
        delegate.onEnterNavigationReady(parent, readyState)

        val measuredTopBarWithCutoutPx = dpToPx(104)
        delegate.setNavReadyTopBarHeightPx(measuredTopBarWithCutoutPx)

        val root = checkNotNull(parent.currentLayout as? ConstraintLayout)
        layoutAtSize(root, dpToPx(412), dpToPx(915))
        assertGeo(readyState.viewport.top >= measuredTopBarWithCutoutPx)
    }

    private inner class FixedDpView(widthDp: Int, heightDp: Int) : View(activity) {
        private var targetWidthPx = dpToPx(widthDp)
        private var targetHeightPx = dpToPx(heightDp)

        init {
            id = generateViewId()
        }

        fun setTargetDp(widthDp: Int, heightDp: Int) {
            targetWidthPx = dpToPx(widthDp)
            targetHeightPx = dpToPx(heightDp)
            requestLayout()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(
                resolveSize(targetWidthPx, widthMeasureSpec),
                resolveSize(targetHeightPx, heightMeasureSpec),
            )
        }
    }

    private inner class MeasuredButton(private val buttonType: Int) : NavigationUiButton {
        private val buttonView = FixedDpView(48, 48)

        override fun getView(): View = buttonView

        override fun getType(): Int = buttonType
    }

    private inner class MeasuredNavigationReadyUiState(
        private val wideMode: Boolean,
    ) : NavigationReadyUiState {
        val logoStub = FixedDpView(96, 36)
        private val viewportView = View(activity).apply { id = View.generateViewId() }
        private val buttons = listOf(MeasuredButton(COMPASS), MeasuredButton(COMPASS + 1))

        override fun isWideMode(): Boolean = wideMode

        override fun getGoogleLogo(): View = logoStub

        override fun getViewport(): View = viewportView

        override fun getNavigationReadyButtons(): List<NavigationUiButton> = buttons
    }

    private inner class MeasuredActiveGuidanceUiState(
        readyState: MeasuredNavigationReadyUiState,
        private val wideMode: Boolean,
    ) : ActiveGuidanceUiState {
        val logoStub = readyState.logoStub
        private val viewportView = readyState.viewport
        private val turnCardView = FixedDpView(320, 120)
        private val etaCardView = FixedDpView(320, 72)
        private val progressBarView = FixedDpView(12, 160)
        private val speedWidgetView = FixedDpView(56, 56)
        private val buttons = listOf(MeasuredButton(COMPASS), MeasuredButton(COMPASS + 1))

        override fun isWideMode(): Boolean = wideMode

        override fun getGoogleLogo(): View = logoStub

        override fun getViewport(): View = viewportView

        override fun getTurnCard(): View = turnCardView

        override fun getEtaCard(): View = etaCardView

        override fun getTripProgressBar(): View = progressBarView

        override fun getSpeedWidget(): View = speedWidgetView

        override fun getActiveGuidanceButtons(): List<NavigationUiButton> = buttons
    }

    private fun findButtonsContainer(root: ConstraintLayout): AutoHidingVerticalLayout =
        (0 until root.childCount)
            .map { root.getChildAt(it) }
            .filterIsInstance<AutoHidingVerticalLayout>()
            .single()

    private fun layoutAtSize(root: ConstraintLayout, widthPx: Int, heightPx: Int) {
        root.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, widthPx, heightPx)
    }

    private fun dumpBounds(
        tag: String,
        root: ConstraintLayout,
        activeState: ActiveGuidanceUiState,
        buttons: View,
        mic: View,
        answer: View,
    ): String {
        fun View.b() = "[$left,$top..$right,$bottom vis=$visibility w=$width h=$height]"
        return "$tag root=${root.b()} turn=${activeState.turnCard.b()} eta=${activeState.etaCard.b()} logo=${activeState.googleLogo.b()} vp=${activeState.viewport.b()} btn=${buttons.b()} mic=${mic.b()} ans=${answer.b()}"
    }

    private fun dpToPx(dp: Int): Int =
        TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                dp.toFloat(),
                activity.resources.displayMetrics,
            )
            .toInt()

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

    @Test
    fun onLeaveActiveGuidance_invokesExitCallback() {
        val micView = View(activity).apply { id = View.generateViewId() }
        val answerView = View(activity).apply { id = View.generateViewId() }
        val stopConfirmView = View(activity).apply { id = View.generateViewId() }
        var exitCount = 0
        val delegate =
            AgenticNavigationLayoutDelegate(
                micControlView = micView,
                answerCardView = answerView,
                stopConfirmOverlay = stopConfirmView,
                onActiveGuidanceExited = { exitCount++ },
            )

        val parent = FakeNavigationUiParent(activity)
        val readyState = FakeNavigationReadyUiState(activity, wideMode = false)
        val activeState = FakeActiveGuidanceUiState(activity, readyState, wideMode = false)

        delegate.onEnterNavigationReady(parent, readyState)
        delegate.onEnterActiveGuidance(parent, readyState, activeState)
        assertGeo(exitCount == 0)

        delegate.onLeaveActiveGuidance(parent, activeState, readyState)
        assertGeo(exitCount == 1)
    }
}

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

import android.content.Context
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintSet
import com.google.android.libraries.navigation.layoutcustomization.ActiveGuidanceUiState
import com.google.android.libraries.navigation.layoutcustomization.AutoHidingVerticalLayout
import com.google.android.libraries.navigation.layoutcustomization.NavigationLayoutDelegate
import com.google.android.libraries.navigation.layoutcustomization.NavigationReadyUiState
import com.google.android.libraries.navigation.layoutcustomization.NavigationUiButton
import com.google.android.libraries.navigation.layoutcustomization.NavigationUiButton.ButtonKnownType.COMPASS
import com.google.android.libraries.navigation.layoutcustomization.NavigationUiParent
import com.google.android.libraries.navigation.layoutcustomization.StyleValues.buttonVerticalPaddingDp
import com.google.android.libraries.navigation.layoutcustomization.StyleValues.headerNominalHeightDp
import com.google.android.libraries.navigation.layoutcustomization.UiState

/**
 * [NavigationLayoutDelegate] for [AgenticNavActivity] using the Navigation SDK Layout Customization
 * framework instead of legacy `setCustomControl`.
 *
 * Portrait: anchors `answerCardView` (height-capped) above `etaCard` / active prompt, keeps
 * Navigation SDK's `googleLogo` / Re-center button directly above `answerCardView` (so it sits
 * directly above `etaCard` / prompt when the card is `GONE` and never gets sandwiched), and places
 * the compact floating `micControlView` above `googleLogo` without pushing attribution into
 * `turnCard`. `viewport` and `buttonsContainer` anchor above `answerCardView` so they never shift
 * when `googleLogo` toggles to Re-center.
 *
 * Wide mode / landscape: left half holds Navigation SDK cards, prompts, and `googleLogo` /
 * Re-center; right half holds full-height `buttonsContainer` at the end edge, a compact-height
 * `answerCardView` (when visible), floating `micControlView`, and `viewport` spanning the full
 * end-half height when `answerCardView` is `GONE` (or above the capped card when visible).
 * Also hosts the stop-navigation confirmation overlay.
 */
class AgenticNavigationLayoutDelegate(
    private val micControlView: View,
    private val answerCardView: View,
    private val stopConfirmOverlay: View,
    private val onActiveGuidanceExited: () -> Unit = {},
) : NavigationLayoutDelegate() {

    private val layoutId = View.generateViewId()
    private val buttonsContainerId = View.generateViewId()
    private val halfGuidelineId = View.generateViewId()

    private var layout: ConstraintLayout? = null
    private var buttonsContainer: AutoHidingVerticalLayout? = null

    private var navigationReadyUiState: NavigationReadyUiState? = null
    private var activeGuidanceUiState: ActiveGuidanceUiState? = null
    private var activePrompt: View? = null
    private var isWideMode: Boolean = false
    private var navReadyTopBarHeightPx: Int = 0

    init {
        ensureViewId(micControlView)
        ensureViewId(answerCardView)
        ensureViewId(stopConfirmOverlay)
    }

    override fun onEnterNavigationReady(
        navigationUiParent: NavigationUiParent,
        newState: NavigationReadyUiState,
    ) {
        val context = navigationUiParent.viewContext
        navigationReadyUiState = newState
        activeGuidanceUiState = null
        activePrompt = null
        isWideMode = newState.isWideMode

        val currentLayout =
            layout
                ?: ConstraintLayout(context)
                    .apply {
                        id = layoutId
                        clipChildren = false
                        clipToPadding = false
                        layoutParams = ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
                    }
                    .also { layout = it }
        currentLayout.removeAllViews()

        // Viewport (REQUIRED): invisible bounding box used by Navigation SDK to frame the vehicle
        // chevron and route line in the unobscured map area.
        removeFromParentView(newState.viewport)
        currentLayout.addView(
            newState.viewport,
            ConstraintLayout.LayoutParams(
                ConstraintLayout.LayoutParams.MATCH_CONSTRAINT,
                ConstraintLayout.LayoutParams.MATCH_CONSTRAINT,
            ),
        )

        // Google logo / Re-center button (REQUIRED): displays the Google logo while following the
        // vehicle and transforms into the Re-center button when panned away.
        removeFromParentView(newState.googleLogo)
        currentLayout.addView(
            newState.googleLogo,
            ViewGroup.LayoutParams(MATCH_PARENT, WRAP_CONTENT),
        )

        val currentButtonsContainer =
            buttonsContainer
                ?: AutoHidingVerticalLayout(context)
                    .apply {
                        id = buttonsContainerId
                        childSpacing = dpToPx(buttonVerticalPaddingDp(), context)
                        setPadding(0, 0, 0, 0)
                    }
                    .also { buttonsContainer = it }
        currentButtonsContainer.removeAllViews()
        removeFromParentView(currentButtonsContainer)
        currentLayout.addView(
            currentButtonsContainer,
            ConstraintLayout.LayoutParams(
                WRAP_CONTENT,
                ConstraintLayout.LayoutParams.MATCH_CONSTRAINT,
            ),
        )
        addNavButtons(currentButtonsContainer, newState.navigationReadyButtons)

        attachAssistantViews(currentLayout)
        applyCurrentConstraints(context)

        navigationUiParent.removeNavigationLayout(currentLayout)
        navigationUiParent.setNavigationLayout(currentLayout)
    }

    override fun onLeaveNavigationReady(
        navigationUiParent: NavigationUiParent,
        oldState: NavigationReadyUiState,
    ) {
        buttonsContainer?.removeAllViews()
        layout?.removeAllViews()
        layout?.let { navigationUiParent.removeNavigationLayout(it) }
        navigationReadyUiState = null
        activeGuidanceUiState = null
        activePrompt = null
    }

    override fun onEnterActiveGuidance(
        navigationUiParent: NavigationUiParent,
        oldState: NavigationReadyUiState,
        newState: ActiveGuidanceUiState,
    ) {
        val context = navigationUiParent.viewContext
        val currentLayout = layout ?: return
        val currentButtonsContainer = buttonsContainer ?: return

        navigationReadyUiState = oldState
        activeGuidanceUiState = newState
        isWideMode = newState.isWideMode

        removeFromParentView(newState.turnCard)
        currentLayout.addView(newState.turnCard, ViewGroup.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))

        removeFromParentView(newState.etaCard)
        currentLayout.addView(newState.etaCard, ViewGroup.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))

        for (button in oldState.navigationReadyButtons) {
            removeFromParentView(button.view)
        }
        currentButtonsContainer.removeAllViews()
        addNavButtons(currentButtonsContainer, newState.activeGuidanceButtons)

        // Ensure assistant overlays stay above newly added turn/ETA cards.
        bringAssistantViewsToFront()
        applyCurrentConstraints(context)
    }

    override fun onLeaveActiveGuidance(
        navigationUiParent: NavigationUiParent,
        oldState: ActiveGuidanceUiState,
        newState: NavigationReadyUiState,
    ) {
        val currentLayout = layout ?: return
        val currentButtonsContainer = buttonsContainer ?: return

        removeFromParentView(oldState.turnCard)
        removeFromParentView(oldState.etaCard)
        removeFromParentView(activePrompt)
        activePrompt = null
        activeGuidanceUiState = null
        navigationReadyUiState = newState
        isWideMode = newState.isWideMode

        for (button in oldState.activeGuidanceButtons) {
            removeFromParentView(button.view)
        }
        currentButtonsContainer.removeAllViews()
        addNavButtons(currentButtonsContainer, newState.navigationReadyButtons)

        applyCurrentConstraints(navigationUiParent.viewContext)
        onActiveGuidanceExited()
    }

    override fun onShowPrompt(navigationUiParent: NavigationUiParent, newPrompt: View) {
        val currentLayout = layout ?: return
        removeFromParentView(activePrompt)
        removeFromParentView(newPrompt)
        ensureViewId(newPrompt)
        activePrompt = newPrompt
        currentLayout.addView(newPrompt)
        bringAssistantViewsToFront()
        applyCurrentConstraints(navigationUiParent.viewContext)
    }

    override fun onChangePrompt(
        navigationUiParent: NavigationUiParent,
        oldPrompt: View,
        newPrompt: View,
    ) {
        val currentLayout = layout ?: return
        removeFromParentView(oldPrompt)
        removeFromParentView(newPrompt)
        ensureViewId(newPrompt)
        activePrompt = newPrompt
        currentLayout.addView(newPrompt)
        bringAssistantViewsToFront()
        applyCurrentConstraints(navigationUiParent.viewContext)
    }

    override fun onHidePrompt(navigationUiParent: NavigationUiParent, oldPrompt: View) {
        removeFromParentView(oldPrompt)
        if (activePrompt === oldPrompt) {
            activePrompt = null
        }
        applyCurrentConstraints(navigationUiParent.viewContext)
    }

    override fun onSizeChanged(navigationUiParent: NavigationUiParent, state: UiState) {
        isWideMode = state.isWideMode
        applyCurrentConstraints(navigationUiParent.viewContext)
    }

    /** Brings the stop-navigation confirmation overlay to the front when displayed. */
    fun bringStopConfirmOverlayToFront() {
        stopConfirmOverlay.bringToFront()
    }

    /**
     * Updates the measured height (including any top display cutout) of the activity's
     * navigation-ready top control strip so `viewport`, `micControlView`, and `buttonsContainer`
     * clear it accurately.
     */
    fun setNavReadyTopBarHeightPx(heightPx: Int) {
        if (heightPx <= 0 || heightPx == navReadyTopBarHeightPx) return
        navReadyTopBarHeightPx = heightPx
        val currentLayout = layout ?: return
        if (activeGuidanceUiState == null && navigationReadyUiState != null) {
            applyCurrentConstraints(currentLayout.context)
        }
    }

    private fun attachAssistantViews(container: ConstraintLayout) {
        removeFromParentView(answerCardView)
        container.addView(
            answerCardView,
            ConstraintLayout.LayoutParams(
                ConstraintLayout.LayoutParams.MATCH_CONSTRAINT,
                WRAP_CONTENT,
            ),
        )

        removeFromParentView(micControlView)
        container.addView(
            micControlView,
            ConstraintLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT),
        )

        removeFromParentView(stopConfirmOverlay)
        container.addView(
            stopConfirmOverlay,
            ConstraintLayout.LayoutParams(
                ConstraintLayout.LayoutParams.MATCH_CONSTRAINT,
                ConstraintLayout.LayoutParams.MATCH_CONSTRAINT,
            ),
        )
    }

    private fun bringAssistantViewsToFront() {
        answerCardView.bringToFront()
        micControlView.bringToFront()
        stopConfirmOverlay.bringToFront()
    }

    private fun addNavButtons(
        container: AutoHidingVerticalLayout,
        buttons: List<NavigationUiButton>,
    ) {
        for (button in buttons) {
            removeFromParentView(button.view)
            val params = AutoHidingVerticalLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
            if (button.type == COMPASS) {
                params.isHighPriority = true
            }
            container.addView(button.view, params)
        }
    }

    private fun applyCurrentConstraints(context: Context) {
        val currentLayout = layout ?: return
        val guidanceState = activeGuidanceUiState
        val uiState: UiState = guidanceState ?: navigationReadyUiState ?: return
        val prompt = activePrompt

        val constraintSet = ConstraintSet()
        constraintSet.clone(currentLayout)

        // Preserve runtime visibility controlled by AgenticNavActivity across SDK state changes.
        constraintSet.setVisibilityMode(micControlView.id, ConstraintSet.VISIBILITY_MODE_IGNORE)
        constraintSet.setVisibilityMode(answerCardView.id, ConstraintSet.VISIBILITY_MODE_IGNORE)
        constraintSet.setVisibilityMode(stopConfirmOverlay.id, ConstraintSet.VISIBILITY_MODE_IGNORE)

        // Stop-navigation confirmation overlay always covers the full NavigationView.
        constraintSet.clearAnchors(stopConfirmOverlay.id)
        constraintSet.connect(
            stopConfirmOverlay.id,
            ConstraintSet.START,
            ConstraintSet.PARENT_ID,
            ConstraintSet.START,
        )
        constraintSet.connect(
            stopConfirmOverlay.id,
            ConstraintSet.TOP,
            ConstraintSet.PARENT_ID,
            ConstraintSet.TOP,
        )
        constraintSet.connect(
            stopConfirmOverlay.id,
            ConstraintSet.END,
            ConstraintSet.PARENT_ID,
            ConstraintSet.END,
        )
        constraintSet.connect(
            stopConfirmOverlay.id,
            ConstraintSet.BOTTOM,
            ConstraintSet.PARENT_ID,
            ConstraintSet.BOTTOM,
        )
        constraintSet.constrainWidth(stopConfirmOverlay.id, ConstraintSet.MATCH_CONSTRAINT)
        constraintSet.constrainHeight(stopConfirmOverlay.id, ConstraintSet.MATCH_CONSTRAINT)

        val viewportId = uiState.viewport.id
        val logoId = uiState.googleLogo.id
        val answerId = answerCardView.id
        val micId = micControlView.id
        val micReservePx = dpToPx(MIC_ROW_RESERVED_HEIGHT_DP, context)
        val logoReservePx = dpToPx(LOGO_RESERVED_HEIGHT_DP, context)
        val navReadyTopMarginPx =
            maxOf(dpToPx(NAV_READY_TOP_BAR_HEIGHT_DP, context), navReadyTopBarHeightPx)

        if (isWideMode) {
            // Wide mode / landscape: left half holds Navigation SDK cards, prompts, and googleLogo /
            // Re-center anchored directly at bottom-start; right half holds full-height side buttons
            // at the end edge, a compact height-capped assistant reply card (when visible), floating
            // mic row above it, and the camera viewport spanning the full height when the card is GONE.
            val topMarginPx = if (guidanceState == null) navReadyTopMarginPx else 0
            constraintSet.create(halfGuidelineId, ConstraintSet.VERTICAL_GUIDELINE)
            constraintSet.setGuidelinePercent(halfGuidelineId, 0.5f)

            if (guidanceState != null) {
                constraintSet.clearAnchors(guidanceState.turnCard.id)
                constraintSet.connect(
                    guidanceState.turnCard.id,
                    ConstraintSet.TOP,
                    ConstraintSet.PARENT_ID,
                    ConstraintSet.TOP,
                )
                constraintSet.connect(
                    guidanceState.turnCard.id,
                    ConstraintSet.START,
                    ConstraintSet.PARENT_ID,
                    ConstraintSet.START,
                )

                constraintSet.clearAnchors(guidanceState.etaCard.id)
                constraintSet.connect(
                    guidanceState.etaCard.id,
                    ConstraintSet.START,
                    ConstraintSet.PARENT_ID,
                    ConstraintSet.START,
                )
                constraintSet.connect(
                    guidanceState.etaCard.id,
                    ConstraintSet.BOTTOM,
                    ConstraintSet.PARENT_ID,
                    ConstraintSet.BOTTOM,
                )
            }

            if (prompt != null) {
                constraintSet.clearAnchors(prompt.id)
                constraintSet.connect(
                    prompt.id,
                    ConstraintSet.START,
                    ConstraintSet.PARENT_ID,
                    ConstraintSet.START,
                )
                constraintSet.connect(
                    prompt.id,
                    ConstraintSet.BOTTOM,
                    ConstraintSet.PARENT_ID,
                    ConstraintSet.BOTTOM,
                )
            }

            val bottomLogoAnchorId = prompt?.id ?: guidanceState?.etaCard?.id
            constraintSet.clearAnchors(logoId)
            constraintSet.connect(
                logoId,
                ConstraintSet.START,
                ConstraintSet.PARENT_ID,
                ConstraintSet.START,
            )
            if (bottomLogoAnchorId != null) {
                constraintSet.connect(logoId, ConstraintSet.BOTTOM, bottomLogoAnchorId, ConstraintSet.TOP)
            } else {
                constraintSet.connect(
                    logoId,
                    ConstraintSet.BOTTOM,
                    ConstraintSet.PARENT_ID,
                    ConstraintSet.BOTTOM,
                )
            }

            constraintSet.clearAnchors(buttonsContainerId)
            constraintSet.connect(
                buttonsContainerId,
                ConstraintSet.TOP,
                ConstraintSet.PARENT_ID,
                ConstraintSet.TOP,
                topMarginPx,
            )
            constraintSet.connect(
                buttonsContainerId,
                ConstraintSet.BOTTOM,
                ConstraintSet.PARENT_ID,
                ConstraintSet.BOTTOM,
            )
            constraintSet.connect(
                buttonsContainerId,
                ConstraintSet.END,
                ConstraintSet.PARENT_ID,
                ConstraintSet.END,
            )
            constraintSet.constrainWidth(buttonsContainerId, ConstraintSet.WRAP_CONTENT)
            constraintSet.constrainHeight(buttonsContainerId, ConstraintSet.MATCH_CONSTRAINT)
            constraintSet.constrainDefaultHeight(
                buttonsContainerId,
                ConstraintSet.MATCH_CONSTRAINT_WRAP,
            )
            constraintSet.setVerticalBias(buttonsContainerId, 1.0f)

            constraintSet.clearAnchors(answerId)
            constraintSet.connect(answerId, ConstraintSet.START, halfGuidelineId, ConstraintSet.START)
            constraintSet.connect(answerId, ConstraintSet.END, buttonsContainerId, ConstraintSet.START)
            constraintSet.connect(
                answerId,
                ConstraintSet.TOP,
                ConstraintSet.PARENT_ID,
                ConstraintSet.TOP,
                topMarginPx + micReservePx,
            )
            constraintSet.connect(
                answerId,
                ConstraintSet.BOTTOM,
                ConstraintSet.PARENT_ID,
                ConstraintSet.BOTTOM,
            )
            constraintSet.constrainWidth(answerId, ConstraintSet.MATCH_CONSTRAINT)
            constraintSet.constrainHeight(answerId, ConstraintSet.MATCH_CONSTRAINT)
            constraintSet.constrainDefaultHeight(answerId, ConstraintSet.MATCH_CONSTRAINT_WRAP)
            constraintSet.constrainMaxHeight(
                answerId,
                dpToPx(WIDE_MODE_ANSWER_CARD_MAX_HEIGHT_DP, context),
            )
            constraintSet.setVerticalBias(answerId, 1.0f)

            constraintSet.clearAnchors(micId)
            constraintSet.connect(micId, ConstraintSet.START, halfGuidelineId, ConstraintSet.START)
            constraintSet.connect(micId, ConstraintSet.END, buttonsContainerId, ConstraintSet.START)
            constraintSet.connect(
                micId,
                ConstraintSet.TOP,
                ConstraintSet.PARENT_ID,
                ConstraintSet.TOP,
                topMarginPx,
            )
            constraintSet.connect(micId, ConstraintSet.BOTTOM, answerId, ConstraintSet.TOP)
            constraintSet.constrainWidth(micId, ConstraintSet.MATCH_CONSTRAINT)
            constraintSet.constrainDefaultWidth(micId, ConstraintSet.MATCH_CONSTRAINT_WRAP)
            constraintSet.setHorizontalBias(micId, 0.0f)
            constraintSet.constrainHeight(micId, ConstraintSet.MATCH_CONSTRAINT)
            constraintSet.constrainDefaultHeight(micId, ConstraintSet.MATCH_CONSTRAINT_WRAP)
            constraintSet.setVerticalBias(micId, 1.0f)

            constraintSet.clearAnchors(viewportId)
            constraintSet.connect(
                viewportId,
                ConstraintSet.START,
                if (guidanceState != null) halfGuidelineId else ConstraintSet.PARENT_ID,
                ConstraintSet.START,
            )
            constraintSet.connect(
                viewportId,
                ConstraintSet.TOP,
                ConstraintSet.PARENT_ID,
                ConstraintSet.TOP,
                topMarginPx,
            )
            constraintSet.connect(viewportId, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)
            constraintSet.connect(viewportId, ConstraintSet.BOTTOM, answerId, ConstraintSet.TOP)
            constraintSet.constrainWidth(viewportId, ConstraintSet.MATCH_CONSTRAINT)
            constraintSet.constrainHeight(viewportId, ConstraintSet.MATCH_CONSTRAINT)
        } else {
            // Portrait (active guidance or navigation ready):
            // Bottom stack (bottom to top):
            //   1. ETA card / SDK prompt card (when active)
            //   2. Assistant companion answer card (when visible, height-capped below turn card + logo + mic)
            //   3. Google logo / Re-center button (above answer card, or directly above ETA/prompt when GONE)
            //   4. Compact floating mic button + Transcript pill (above Google logo, capped below turn card)
            // Note: viewport and buttonsContainer anchor to answerCardView.TOP (like BottomSheetLayoutDelegateKt)
            // so they do not shift when googleLogo toggles to Re-center.
            val topMarginPx =
                if (guidanceState != null) {
                    dpToPx(headerNominalHeightDp(), context)
                } else {
                    navReadyTopMarginPx
                }

            if (guidanceState != null) {
                constraintSet.clearAnchors(guidanceState.turnCard.id)
                constraintSet.connect(
                    guidanceState.turnCard.id,
                    ConstraintSet.TOP,
                    ConstraintSet.PARENT_ID,
                    ConstraintSet.TOP,
                )
                constraintSet.connect(
                    guidanceState.turnCard.id,
                    ConstraintSet.START,
                    ConstraintSet.PARENT_ID,
                    ConstraintSet.START,
                )

                constraintSet.clearAnchors(guidanceState.etaCard.id)
                constraintSet.connect(
                    guidanceState.etaCard.id,
                    ConstraintSet.START,
                    ConstraintSet.PARENT_ID,
                    ConstraintSet.START,
                )
                constraintSet.connect(
                    guidanceState.etaCard.id,
                    ConstraintSet.BOTTOM,
                    ConstraintSet.PARENT_ID,
                    ConstraintSet.BOTTOM,
                )
            }

            if (prompt != null) {
                constraintSet.clearAnchors(prompt.id)
                constraintSet.connect(
                    prompt.id,
                    ConstraintSet.START,
                    ConstraintSet.PARENT_ID,
                    ConstraintSet.START,
                )
                constraintSet.connect(
                    prompt.id,
                    ConstraintSet.BOTTOM,
                    ConstraintSet.PARENT_ID,
                    ConstraintSet.BOTTOM,
                )
            }

            val bottomAnswerAnchorId = prompt?.id ?: guidanceState?.etaCard?.id
            constraintSet.clearAnchors(answerId)
            constraintSet.connect(
                answerId,
                ConstraintSet.START,
                ConstraintSet.PARENT_ID,
                ConstraintSet.START,
            )
            constraintSet.connect(
                answerId,
                ConstraintSet.END,
                ConstraintSet.PARENT_ID,
                ConstraintSet.END,
            )
            constraintSet.connect(
                answerId,
                ConstraintSet.TOP,
                ConstraintSet.PARENT_ID,
                ConstraintSet.TOP,
                topMarginPx + micReservePx + logoReservePx,
            )
            if (bottomAnswerAnchorId != null) {
                constraintSet.connect(
                    answerId,
                    ConstraintSet.BOTTOM,
                    bottomAnswerAnchorId,
                    ConstraintSet.TOP,
                )
            } else {
                constraintSet.connect(
                    answerId,
                    ConstraintSet.BOTTOM,
                    ConstraintSet.PARENT_ID,
                    ConstraintSet.BOTTOM,
                )
            }
            constraintSet.constrainWidth(answerId, ConstraintSet.MATCH_CONSTRAINT)
            constraintSet.constrainHeight(answerId, ConstraintSet.MATCH_CONSTRAINT)
            constraintSet.constrainDefaultHeight(answerId, ConstraintSet.MATCH_CONSTRAINT_WRAP)
            constraintSet.constrainMaxHeight(answerId, ConstraintSet.UNSET)
            constraintSet.setVerticalBias(answerId, 1.0f)

            constraintSet.clearAnchors(logoId)
            constraintSet.connect(
                logoId,
                ConstraintSet.START,
                ConstraintSet.PARENT_ID,
                ConstraintSet.START,
            )
            constraintSet.connect(logoId, ConstraintSet.BOTTOM, answerId, ConstraintSet.TOP)

            constraintSet.clearAnchors(buttonsContainerId)
            if (guidanceState != null) {
                constraintSet.connect(
                    buttonsContainerId,
                    ConstraintSet.TOP,
                    guidanceState.turnCard.id,
                    ConstraintSet.BOTTOM,
                    dpToPx(8, context),
                )
            } else {
                constraintSet.connect(
                    buttonsContainerId,
                    ConstraintSet.TOP,
                    ConstraintSet.PARENT_ID,
                    ConstraintSet.TOP,
                    topMarginPx,
                )
            }
            constraintSet.connect(
                buttonsContainerId,
                ConstraintSet.BOTTOM,
                answerId,
                ConstraintSet.TOP,
            )
            constraintSet.connect(
                buttonsContainerId,
                ConstraintSet.END,
                ConstraintSet.PARENT_ID,
                ConstraintSet.END,
            )
            constraintSet.constrainWidth(buttonsContainerId, ConstraintSet.WRAP_CONTENT)
            constraintSet.constrainHeight(buttonsContainerId, ConstraintSet.MATCH_CONSTRAINT)
            constraintSet.constrainDefaultHeight(
                buttonsContainerId,
                ConstraintSet.MATCH_CONSTRAINT_WRAP,
            )
            constraintSet.setVerticalBias(buttonsContainerId, 1.0f)

            constraintSet.clearAnchors(micId)
            constraintSet.connect(
                micId,
                ConstraintSet.START,
                ConstraintSet.PARENT_ID,
                ConstraintSet.START,
            )
            constraintSet.connect(micId, ConstraintSet.END, buttonsContainerId, ConstraintSet.START)
            constraintSet.connect(
                micId,
                ConstraintSet.TOP,
                ConstraintSet.PARENT_ID,
                ConstraintSet.TOP,
                topMarginPx,
            )
            constraintSet.connect(micId, ConstraintSet.BOTTOM, logoId, ConstraintSet.TOP)
            constraintSet.constrainWidth(micId, ConstraintSet.MATCH_CONSTRAINT)
            constraintSet.constrainDefaultWidth(micId, ConstraintSet.MATCH_CONSTRAINT_WRAP)
            constraintSet.setHorizontalBias(micId, 0.0f)
            constraintSet.constrainHeight(micId, ConstraintSet.MATCH_CONSTRAINT)
            constraintSet.constrainDefaultHeight(micId, ConstraintSet.MATCH_CONSTRAINT_WRAP)
            constraintSet.setVerticalBias(micId, 1.0f)

            constraintSet.clearAnchors(viewportId)
            constraintSet.connect(
                viewportId,
                ConstraintSet.START,
                ConstraintSet.PARENT_ID,
                ConstraintSet.START,
            )
            constraintSet.connect(
                viewportId,
                ConstraintSet.TOP,
                ConstraintSet.PARENT_ID,
                ConstraintSet.TOP,
                topMarginPx,
            )
            constraintSet.connect(
                viewportId,
                ConstraintSet.END,
                ConstraintSet.PARENT_ID,
                ConstraintSet.END,
            )
            constraintSet.connect(viewportId, ConstraintSet.BOTTOM, answerId, ConstraintSet.TOP)
            constraintSet.constrainWidth(viewportId, ConstraintSet.MATCH_CONSTRAINT)
            constraintSet.constrainHeight(viewportId, ConstraintSet.MATCH_CONSTRAINT)
        }

        constraintSet.applyTo(currentLayout)
    }

    private fun ConstraintSet.clearAnchors(viewId: Int) {
        clear(viewId, ConstraintSet.START)
        clear(viewId, ConstraintSet.END)
        clear(viewId, ConstraintSet.TOP)
        clear(viewId, ConstraintSet.BOTTOM)
    }

    private fun ensureViewId(view: View) {
        if (view.id == View.NO_ID) {
            view.id = View.generateViewId()
        }
    }

    private fun removeFromParentView(view: View?) {
        (view?.parent as? ViewGroup)?.removeView(view)
    }

    private fun dpToPx(dp: Int, context: Context): Int =
        TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                dp.toFloat(),
                context.resources.displayMetrics,
            )
            .toInt()

    companion object {
        // 72dp pulse ring/button + 8dp vertical padding on top and bottom.
        internal const val MIC_ROW_RESERVED_HEIGHT_DP = 88
        // 40dp Re-center button + 24dp vertical padding when shown above the answer card.
        internal const val LOGO_RESERVED_HEIGHT_DP = 64
        // 48dp Material button + 24dp vertical padding + 4dp breathing room (augmented at runtime).
        internal const val NAV_READY_TOP_BAR_HEIGHT_DP = 76
        internal const val WIDE_MODE_ANSWER_CARD_MAX_HEIGHT_DP = 160
    }
}

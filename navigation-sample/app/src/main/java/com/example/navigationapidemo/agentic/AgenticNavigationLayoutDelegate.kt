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
 * Hosts the voice assistant mic row, companion reply card, and stop-navigation confirmation overlay
 * alongside Navigation SDK UI elements (`viewport`, `googleLogo` / Re-center button, `turnCard`,
 * `etaCard`, side buttons, and SDK prompts) so attribution, Re-center, and camera framing adjust
 * cleanly without overlap across screen sizes and orientations.
 */
class AgenticNavigationLayoutDelegate(
    private val micControlView: View,
    private val answerCardView: View,
    private val stopConfirmOverlay: View,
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

        if (guidanceState != null && isWideMode) {
            // Wide mode / landscape: left half holds cards & assistant controls; right half holds
            // the unobscured camera viewport and end-side navigation buttons.
            constraintSet.create(halfGuidelineId, ConstraintSet.VERTICAL_GUIDELINE)
            constraintSet.setGuidelinePercent(halfGuidelineId, 0.5f)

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

            val bottomAnchorId =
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
                    prompt.id
                } else {
                    guidanceState.etaCard.id
                }

            constraintSet.clearAnchors(answerId)
            constraintSet.connect(
                answerId,
                ConstraintSet.START,
                ConstraintSet.PARENT_ID,
                ConstraintSet.START,
            )
            constraintSet.connect(answerId, ConstraintSet.END, halfGuidelineId, ConstraintSet.START)
            constraintSet.connect(answerId, ConstraintSet.BOTTOM, bottomAnchorId, ConstraintSet.TOP)
            constraintSet.constrainWidth(answerId, ConstraintSet.MATCH_CONSTRAINT)
            constraintSet.constrainHeight(answerId, ConstraintSet.WRAP_CONTENT)

            constraintSet.clearAnchors(micId)
            constraintSet.connect(
                micId,
                ConstraintSet.START,
                ConstraintSet.PARENT_ID,
                ConstraintSet.START,
            )
            constraintSet.connect(micId, ConstraintSet.BOTTOM, answerId, ConstraintSet.TOP)
            constraintSet.constrainWidth(micId, ConstraintSet.WRAP_CONTENT)
            constraintSet.constrainHeight(micId, ConstraintSet.WRAP_CONTENT)

            constraintSet.clearAnchors(logoId)
            constraintSet.connect(
                logoId,
                ConstraintSet.START,
                ConstraintSet.PARENT_ID,
                ConstraintSet.START,
            )
            constraintSet.connect(logoId, ConstraintSet.BOTTOM, micId, ConstraintSet.TOP)

            constraintSet.clearAnchors(viewportId)
            constraintSet.connect(viewportId, ConstraintSet.START, halfGuidelineId, ConstraintSet.START)
            constraintSet.connect(viewportId, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)
            constraintSet.connect(viewportId, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)
            constraintSet.connect(
                viewportId,
                ConstraintSet.BOTTOM,
                ConstraintSet.PARENT_ID,
                ConstraintSet.BOTTOM,
            )
            constraintSet.constrainWidth(viewportId, ConstraintSet.MATCH_CONSTRAINT)
            constraintSet.constrainHeight(viewportId, ConstraintSet.MATCH_CONSTRAINT)

            constraintSet.clearAnchors(buttonsContainerId)
            constraintSet.connect(
                buttonsContainerId,
                ConstraintSet.TOP,
                ConstraintSet.PARENT_ID,
                ConstraintSet.TOP,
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
        } else {
            // Portrait (active guidance or navigation ready):
            // Bottom stack (bottom to top):
            //   1. ETA card / SDK prompt card (when active)
            //   2. Assistant companion answer card (when visible)
            //   3. Mic button + Transcript pill (when visible)
            //   4. Google logo / Re-center button (always sits cleanly above the mic row)
            val topMarginPx =
                if (guidanceState != null) dpToPx(headerNominalHeightDp(), context) else 0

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
            when {
                prompt != null ->
                    constraintSet.connect(answerId, ConstraintSet.BOTTOM, prompt.id, ConstraintSet.TOP)

                guidanceState != null ->
                    constraintSet.connect(
                        answerId,
                        ConstraintSet.BOTTOM,
                        guidanceState.etaCard.id,
                        ConstraintSet.TOP,
                    )

                else ->
                    constraintSet.connect(
                        answerId,
                        ConstraintSet.BOTTOM,
                        ConstraintSet.PARENT_ID,
                        ConstraintSet.BOTTOM,
                    )
            }
            constraintSet.constrainWidth(answerId, ConstraintSet.MATCH_CONSTRAINT)
            constraintSet.constrainHeight(answerId, ConstraintSet.WRAP_CONTENT)

            constraintSet.clearAnchors(micId)
            constraintSet.connect(
                micId,
                ConstraintSet.START,
                ConstraintSet.PARENT_ID,
                ConstraintSet.START,
            )
            constraintSet.connect(micId, ConstraintSet.BOTTOM, answerId, ConstraintSet.TOP)
            constraintSet.constrainWidth(micId, ConstraintSet.WRAP_CONTENT)
            constraintSet.constrainHeight(micId, ConstraintSet.WRAP_CONTENT)

            constraintSet.clearAnchors(logoId)
            constraintSet.connect(
                logoId,
                ConstraintSet.START,
                ConstraintSet.PARENT_ID,
                ConstraintSet.START,
            )
            constraintSet.connect(logoId, ConstraintSet.BOTTOM, micId, ConstraintSet.TOP)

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
}

package com.example.navigationapidemo.pickuprepro

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import com.example.navigationapidemo.R
import com.google.android.libraries.navigation.layoutcustomization.ActiveGuidanceUiState
import com.google.android.libraries.navigation.layoutcustomization.NavigationLayoutDelegate
import com.google.android.libraries.navigation.layoutcustomization.NavigationReadyUiState
import com.google.android.libraries.navigation.layoutcustomization.NavigationUiParent
import com.google.android.libraries.navigation.layoutcustomization.UiState

internal class OrderFlowNavigationLayoutDelegate(
    private val callbacks: Callbacks,
) : NavigationLayoutDelegate() {

    interface Callbacks {
        fun onRecenterClicked()
        fun onCallClicked()
    }

    private var root: View? = null
    private var viewportContainer: FrameLayout? = null
    private var googleLogoContainer: FrameLayout? = null
    private var turnCardContainer: FrameLayout? = null
    private var promptContainer: FrameLayout? = null
    private var speedWidgetContainer: FrameLayout? = null
    private var navigationBottomSheet: View? = null
    private var sheetTitle: TextView? = null
    private var sheetSubtitle: TextView? = null
    private var sheetCall: TextView? = null
    private var recenterButton: TextView? = null

    private var coveredHeightPx = 0
    private var topInsetPx = 0
    private var bottomInsetPx = 0
    private var sdkTurnCard: View? = null
    private var customTurnCard: View? = null

    override fun onEnterNavigationReady(
        navigationUiParent: NavigationUiParent,
        newState: NavigationReadyUiState,
    ) {
        ensureNavigationLayout(navigationUiParent, newState)
        turnCardContainer?.removeAllViews()
        sdkTurnCard = null
        applyCustomTurnCard()
        speedWidgetContainer?.removeAllViews()
        promptContainer?.removeAllViews()
    }

    override fun onLeaveNavigationReady(
        navigationUiParent: NavigationUiParent,
        oldState: NavigationReadyUiState,
    ) {
        root?.let(navigationUiParent::removeNavigationLayout)
        root = null
    }

    override fun onEnterActiveGuidance(
        navigationUiParent: NavigationUiParent,
        oldState: NavigationReadyUiState,
        newState: ActiveGuidanceUiState,
    ) {
        ensureNavigationLayout(navigationUiParent, newState)
        turnCardContainer?.let { attach(it, newState.turnCard) }
        sdkTurnCard = newState.turnCard
        applyCustomTurnCard()
        speedWidgetContainer?.let { attach(it, newState.speedWidget) }
    }

    override fun onLeaveActiveGuidance(
        navigationUiParent: NavigationUiParent,
        oldState: ActiveGuidanceUiState,
        newState: NavigationReadyUiState,
    ) {
        turnCardContainer?.removeAllViews()
        speedWidgetContainer?.removeAllViews()
        promptContainer?.removeAllViews()
        applyCustomTurnCard()
    }

    override fun onShowPrompt(navigationUiParent: NavigationUiParent, newPrompt: View) {
        promptContainer?.let { attach(it, newPrompt, matchWidth = true) }
    }

    override fun onChangePrompt(
        navigationUiParent: NavigationUiParent,
        oldPrompt: View,
        newPrompt: View,
    ) {
        promptContainer?.let { attach(it, newPrompt, matchWidth = true) }
    }

    override fun onHidePrompt(navigationUiParent: NavigationUiParent, oldPrompt: View) {
        promptContainer?.removeView(oldPrompt)
    }

    override fun onSizeChanged(navigationUiParent: NavigationUiParent, state: UiState) = Unit

    fun setCustomTurnCard(card: View?) {
        customTurnCard?.takeIf { it !== card }?.let(::removeFromParent)
        customTurnCard = card
        applyCustomTurnCard()
    }

    fun setSheetText(title: String?, subtitle: String?) {
        sheetTitle?.text = title
        sheetTitle?.isVisible = !title.isNullOrBlank()
        sheetSubtitle?.text = subtitle
        sheetSubtitle?.isVisible = !subtitle.isNullOrBlank()
    }

    fun setCallVisible(visible: Boolean) {
        sheetCall?.isVisible = visible
    }

    fun setRecenterVisible(visible: Boolean) {
        recenterButton?.isVisible = visible
    }

    fun viewportSize(): Pair<Int, Int>? {
        val container = viewportContainer ?: return null
        if (container.width <= 0 || container.height <= 0) return null
        return container.width to container.height
    }

    fun sheetCoveredHeightPx(): Int = coveredHeightPx

    private fun updateSheetBounds() {
        val sheet = navigationBottomSheet ?: return
        val covered = sheet.height
        if (covered <= 0 || covered == coveredHeightPx) return
        coveredHeightPx = covered
        val spaceOffset = Math.round(VIEWPORT_SPACE_OFFSET_DP * sheet.resources.displayMetrics.density)
        setViewportBottomMargin(viewportContainer, covered + spaceOffset)
        setViewportBottomMargin(promptContainer, covered)
    }

    private fun setViewportBottomMargin(view: View?, bottomMargin: Int) {
        val params = view?.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        if (params.bottomMargin == bottomMargin) return
        params.bottomMargin = bottomMargin
        view.layoutParams = params
    }

    private fun applyCustomTurnCard() {
        val container = turnCardContainer ?: return
        val custom = customTurnCard
        sdkTurnCard?.isVisible = custom == null
        if (custom == null || custom.parent === container) return
        removeFromParent(custom)
        container.addView(
            custom,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
    }

    private fun ensureNavigationLayout(navigationUiParent: NavigationUiParent, state: UiState) {
        val existing = root
        if (existing != null) {
            if (existing.parent == null) navigationUiParent.setNavigationLayout(existing)
            return
        }
        val inflated = LayoutInflater.from(navigationUiParent.viewContext)
            .inflate(R.layout.layout_pickup_repro_navigation, null)
        root = inflated
        viewportContainer = inflated.findViewById(R.id.viewport_container)
        googleLogoContainer = inflated.findViewById(R.id.google_logo_container)
        turnCardContainer = inflated.findViewById(R.id.turn_card_container)
        promptContainer = inflated.findViewById(R.id.prompt_container)
        speedWidgetContainer = inflated.findViewById(R.id.speed_widget_container)
        navigationBottomSheet = inflated.findViewById<View>(R.id.navigation_bottom_sheet).also { sheet ->
            sheet.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateSheetBounds() }
        }
        sheetTitle = inflated.findViewById(R.id.sheet_title)
        sheetSubtitle = inflated.findViewById(R.id.sheet_subtitle)
        sheetCall = inflated.findViewById<TextView>(R.id.sheet_call).also {
            it.setOnClickListener { callbacks.onCallClicked() }
        }
        recenterButton = inflated.findViewById<TextView>(R.id.recenter_button).also {
            it.setOnClickListener { callbacks.onRecenterClicked() }
        }
        attach(viewportContainer!!, state.viewport, matchWidth = true, matchHeight = true)
        attach(googleLogoContainer!!, state.googleLogo)
        applySystemBarInsets()
        navigationUiParent.setNavigationLayout(inflated)
        inflated.post { updateSheetBounds() }
    }

    fun setSystemBarInsets(top: Int, bottom: Int) {
        topInsetPx = top
        bottomInsetPx = bottom
        applySystemBarInsets()
    }

    private fun applySystemBarInsets() {
        val density = navigationBottomSheet?.resources?.displayMetrics?.density ?: return
        turnCardContainer?.updatePadding(top = topInsetPx)
        navigationBottomSheet?.updatePadding(bottom = Math.round(SHEET_BOTTOM_PADDING_DP * density) + bottomInsetPx)
    }

    private companion object {
        const val VIEWPORT_SPACE_OFFSET_DP = 24
        const val SHEET_BOTTOM_PADDING_DP = 16
    }

    private fun attach(
        container: ViewGroup,
        view: View,
        matchWidth: Boolean = false,
        matchHeight: Boolean = false,
    ) {
        removeFromParent(view)
        container.removeAllViews()
        container.addView(
            view,
            FrameLayout.LayoutParams(
                if (matchWidth) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT,
                if (matchHeight) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
    }

    private fun removeFromParent(view: View) {
        (view.parent as? ViewGroup)?.removeView(view)
    }
}

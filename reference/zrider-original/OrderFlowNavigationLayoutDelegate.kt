package com.zomato.zorderflow.navigation

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.annotation.StringRes
import androidx.core.app.ActivityCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.libraries.navigation.TimeAndDistance
import com.google.android.libraries.navigation.layoutcustomization.ActiveGuidanceUiState
import com.google.android.libraries.navigation.layoutcustomization.NavigationLayoutDelegate
import com.google.android.libraries.navigation.layoutcustomization.NavigationReadyUiState
import com.google.android.libraries.navigation.layoutcustomization.NavigationUiParent
import com.google.android.libraries.navigation.layoutcustomization.UiState
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.library.zomato.uikit.maps.InAppNavigationTracker
import com.library.zomato.uikit.views.slider.ZSlideToUnlock
import com.zomato.android.zcommons.utils.smoothScrollToPositionWithOffset
import com.zomato.commons.helpers.ResourceUtils
import com.zomato.driver.analytics.logging.ZCrashLogger
import com.zomato.sushilib.annotations.TagType
import com.zomato.sushilib.utils.theme.ResourceThemeResolver
import com.zomato.ui.atomiclib.annotations.ButtonSize
import com.zomato.ui.atomiclib.annotations.ButtonType
import com.zomato.ui.atomiclib.annotations.VariationType
import com.zomato.ui.atomiclib.annotations.ZTextViewType
import com.zomato.ui.atomiclib.atom.ZTag
import com.zomato.ui.atomiclib.atom.staticviews.StaticIconView
import com.zomato.ui.atomiclib.atom.staticviews.setIconData
import com.zomato.ui.atomiclib.atom.staticviews.setTextData
import com.zomato.ui.atomiclib.data.BucketData
import com.zomato.ui.atomiclib.data.ColorData
import com.zomato.ui.atomiclib.data.ColorToken
import com.zomato.ui.atomiclib.data.IconData
import com.zomato.ui.atomiclib.data.TagData
import com.zomato.ui.atomiclib.data.TagDataSize
import com.zomato.ui.atomiclib.data.button.ButtonData
import com.zomato.ui.atomiclib.data.text.TextData
import com.zomato.ui.atomiclib.data.text.ZIconData
import com.zomato.ui.atomiclib.data.text.ZTextData
import com.zomato.ui.atomiclib.utils.clipTopView
import com.zomato.ui.atomiclib.utils.dpToPX
import com.zomato.ui.atomiclib.utils.dpToPXFloat
import com.zomato.ui.atomiclib.utils.executeAfterAllRvAnimationsAreFinished
import com.zomato.ui.atomiclib.utils.getScreenHeight
import com.zomato.ui.atomiclib.utils.rv.adapter.UniversalAdapter
import com.zomato.ui.atomiclib.utils.setIconData
import com.zomato.ui.atomiclib.utils.setPartiallyRoundedRectangleBackgroundDrawableWithStroke
import com.zomato.ui.atomiclib.utils.setRoundedShape
import com.zomato.ui.atomiclib.utils.visible
import com.zomato.zorderflow.R
import com.zomato.zorderflow.ZOrderFlowSnippetCurator
import com.zomato.zorderflow.databinding.LayoutOrderFlowNavigationBinding
import java.lang.ref.WeakReference
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max

internal class OrderFlowNavigationLayoutDelegate(
    private val context: Context?,
    private val pageName: String,
    @StringRes private val workflowBadgeRes: Int,
    private val workflowBadgeColorToken: ColorToken,
    private val isOnDemandNavigationEnabled: Boolean,
    private val callbacks: Callbacks,
    private val alwaysShowMapControls: Boolean = false,
) : NavigationLayoutDelegate() {

    interface Callbacks {
        fun onVoiceGuidanceClicked()
        fun isVoiceGuidanceEnabled(): Boolean
        fun onRecenterClicked()

        fun onNavigationToggleClicked()

        fun onToolbarIconClicked(iconData: IconData)
        fun onCustomLayoutReady()
        fun onViewportChanged(widthPx: Int, heightPx: Int)
    }

    private var binding: LayoutOrderFlowNavigationBinding? = null

    private var navigationUiParentRef: WeakReference<NavigationUiParent>? = null
    private var bottomSheetBehavior: BottomSheetBehavior<LinearLayout>? = null

    private var peekHeightPx = 0

    private var isReleased = false

    private var isNavigationRunning = false

    private var isRecenterVisible = false

    private var pendingSheetState: Int? = null

    private var sheetCoveredHeightPx = 0

    private var sdkTurnCard: View? = null
    private var customTurnCard: View? = null

    private var adapter: UniversalAdapter? = null
    private var curator: ZOrderFlowSnippetCurator? = null
    val navigationTracker by lazy { InAppNavigationTracker(pageName) }

    fun setAdapter(adapter: UniversalAdapter, curator: ZOrderFlowSnippetCurator?) {
        this.adapter = adapter
        this.curator = curator
        bindRecyclerView()
    }

    fun updateEta(timeAndDistance: TimeAndDistance?) {
        timeAndDistance ?: return
        updateEta(timeAndDistance.seconds, timeAndDistance.meters)
    }

    fun updateEta(rawSeconds: Int, rawMeters: Int) {
        if (isEtaHidden) return
        val currentBinding = binding ?: return

        val seconds = max(0, rawSeconds)
        val meters = max(0, rawMeters)
        val minutes = max(1, ceil(seconds / 60.0).toInt())
        val distance = if (meters >= METERS_PER_KILOMETER) {
            String.format(Locale.getDefault(), "%.1f km", meters / METERS_PER_KILOMETER.toDouble())
        } else {
            "${
                max(
                    MINIMUM_DISTANCE_STEP_METERS,
                    meters / MINIMUM_DISTANCE_STEP_METERS * MINIMUM_DISTANCE_STEP_METERS
                )
            } m"
        }

        currentBinding.etaDuration.setTextData(
            ZTextData.create(
                textData = TextData("$minutes min", colorToken(ColorToken.COLOR_TEXT_DEFAULT)),
                textViewType = ZTextViewType.SEMIBOLD_800,
            )
        )
        currentBinding.etaDistance.setTextData(
            ZTextData.create(
                textData = TextData(
                    "• $distance",
                    colorToken(ColorToken.COLOR_TEXT_DEFAULT),
                ),
                textViewType = ZTextViewType.SEMIBOLD_800,
            )
        )
    }

    private var walkDetails: Triple<String?, String?, String?>? = null
    private var isSheetExpanded = false
    private var isEtaHidden = false
    private var isSheetLockedExpanded = false

    fun setSheetLockedExpanded(locked: Boolean) {
        isSheetLockedExpanded = locked
        bottomSheetBehavior?.isDraggable = !locked
        if (locked) setSheetExpanded(true)
    }

    fun setEtaVisible(visible: Boolean) {
        isEtaHidden = !visible
        applyEtaVisibility()
    }

    private fun applyEtaVisibility() {
        val currentBinding = binding ?: return
        currentBinding.etaDuration.isVisible = !isEtaHidden
        currentBinding.etaDistance.isVisible = !isEtaHidden
        if (isEtaHidden) {
            currentBinding.expandCollapseArrow.isVisible = false
        }
    }

    fun showWalkDetails(name: String?, address: String?, orderId: String?) {
        walkDetails = Triple(name, address, orderId)
        applyWalkDetails()
    }

    private fun applyWalkDetails() {
        val currentBinding = binding ?: return
        val (name, address, orderId) = walkDetails ?: return
        currentBinding.etaRow.isVisible = false
        currentBinding.walkDetailsContainer.isVisible = true
        currentBinding.walkName.setTextData(
            ZTextData.create(
                textData = name?.let { TextData(it, colorToken(ColorToken.COLOR_TEXT_DEFAULT)) },
                textViewType = ZTextViewType.MEDIUM_500,
            )
        )
        currentBinding.walkAddress.setTextData(
            ZTextData.create(
                textData = address?.let { TextData(it, colorToken(ColorToken.COLOR_TEXT_TERTIARY)) },
                textViewType = ZTextViewType.REGULAR_400,
            )
        )
        currentBinding.walkOrderId.isVisible = !isSheetExpanded
        currentBinding.walkOrderId.setTextData(
            ZTextData.create(
                textData = orderId?.let {
                    TextData(
                        String.format(ResourceUtils.getString(R.string.walk_pickup_order_id), it),
                        colorToken(ColorToken.COLOR_TEXT_DEFAULT),
                    )
                },
                textViewType = ZTextViewType.MEDIUM_400,
            )
        )
    }

    private var workflowTags: List<TagData>? = null


    fun setWorkflowTags(tags: List<TagData>?) {
        workflowTags = tags?.takeIf { it.isNotEmpty() }
        setWorkflowBadge()
    }

    private fun setWorkflowBadge() {
        val currentBinding = binding ?: return
        val container = currentBinding.workflowBadgeContainer
        val tags = workflowTags ?: listOf(defaultWorkflowTag(container.context))

        container.removeAllViews()
        tags.forEach { tagData ->
            val tagView = ZTag(container.context).apply {
                tagType = TagType.ROUNDED
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginEnd = WORKFLOW_TAG_SPACING.dpToPX() }
            }
            tagView.setTagDataWithSizeAndVisibility(tagData)
            container.addView(tagView)
        }
    }

    private fun defaultWorkflowTag(context: Context) = TagData(
        tagText = TextData(
            context.getString(workflowBadgeRes),
            colorToken(ColorToken.COLOR_TEXT_LIGHT),
        ),
        tagSize = TagDataSize.SIZE_MEDIUM,
        tagColorData = colorToken(workflowBadgeColorToken),
        cornerRadius = WORKFLOW_TAG_CORNER_RADIUS,
    )

    private fun colorToken(token: ColorToken) = ColorData(bucketData = BucketData(token))

    fun updateVoiceGuidanceControl() {
        val currentBinding = binding ?: return
        val enabled = callbacks.isVoiceGuidanceEnabled()
        currentBinding.voiceGuidanceButton.apply {
            setImageResource(
                if (enabled) {
                    com.zomato.ridersnippetkit.R.drawable.ic_navigation_voice_on
                } else {
                    com.zomato.ridersnippetkit.R.drawable.ic_navigation_voice_off
                }
            )
            isSelected = enabled
        }
    }


    fun prepareForNewView() {
        isReleased = false
    }

    fun setCustomTurnCard(card: View?) {
        customTurnCard?.takeIf { it !== card }?.let(::removeFromParent)
        customTurnCard = card
        applyCustomTurnCard()
    }

    private fun applyCustomTurnCard() {
        val container = binding?.turnCardContainer ?: return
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

    fun release() {
        isReleased = true
        customTurnCard = null
        sdkTurnCard = null
        binding?.let { currentBinding ->
            navigationUiParentRef?.get()?.removeNavigationLayout(currentBinding.root)
        }
        navigationUiParentRef = null
        binding = null
        bottomSheetBehavior = null
        peekHeightPx = 0
        pendingSheetState = null
        sheetCoveredHeightPx = 0
    }

    override fun onEnterNavigationReady(
        navigationUiParent: NavigationUiParent,
        newState: NavigationReadyUiState,
    ) {
        if (isReleased) return
        navigationTracker.trackOnEnterNavigationReady()
        val currentBinding = ensureNavigationLayout(navigationUiParent, newState)
        currentBinding.turnCardContainer.removeAllViews()
        sdkTurnCard = null
        applyCustomTurnCard()
        currentBinding.speedWidgetContainer.removeAllViews()
        currentBinding.promptContainer.removeAllViews()
        currentBinding.navigationBottomSheet.isVisible = true
        currentBinding.mapControlsContainer.isVisible = isOnDemandNavigationEnabled || alwaysShowMapControls
    }

    private fun ensureNavigationLayout(
        navigationUiParent: NavigationUiParent,
        state: UiState,
    ): LayoutOrderFlowNavigationBinding {
        binding?.let { existing ->
            if (existing.root.parent != null) return existing
            navigationUiParentRef = WeakReference(navigationUiParent)
            navigationUiParent.setNavigationLayout(existing.root)
            existing.root.post { updateSheetBounds() }
            return existing
        }

        val newBinding = LayoutOrderFlowNavigationBinding.inflate(
            LayoutInflater.from(navigationUiParent.viewContext)
        ).also {
            binding = it
            configureCustomViews(it)
        }
        attach(
            newBinding.viewportContainer,
            state.viewport,
            matchWidth = true,
            matchHeight = true,
        )
        attach(newBinding.googleLogoContainer, state.googleLogo)

        navigationUiParentRef = WeakReference(navigationUiParent)
        navigationUiParent.setNavigationLayout(newBinding.root)
        newBinding.root.post { updateSheetBounds() }
        return newBinding
    }

    override fun onLeaveNavigationReady(
        navigationUiParent: NavigationUiParent,
        oldState: NavigationReadyUiState,
    ) {
        if (isReleased) return
        navigationTracker.trackOnLeaveNavigationReady()
        val currentBinding = binding ?: return
        navigationUiParent.removeNavigationLayout(currentBinding.root)
        clearSdkViews(currentBinding)
        navigationUiParentRef = null
        binding = null
        bottomSheetBehavior = null
        peekHeightPx = 0
        pendingSheetState = null
        sheetCoveredHeightPx = 0
    }

    override fun onEnterActiveGuidance(
        navigationUiParent: NavigationUiParent,
        oldState: NavigationReadyUiState,
        newState: ActiveGuidanceUiState,
    ) {
        if (isReleased) return
        navigationTracker.trackOnEnterActiveGuidance()
        val currentBinding = ensureNavigationLayout(navigationUiParent, newState)
        attach(currentBinding.turnCardContainer, newState.turnCard)
        styleNavigationHeader(newState.turnCard)
        sdkTurnCard = newState.turnCard
        applyCustomTurnCard()
        currentBinding.mapControlsContainer.visible()
        attach(currentBinding.speedWidgetContainer, newState.speedWidget)
        currentBinding.navigationBottomSheet.isVisible = true
    }

    override fun onLeaveActiveGuidance(
        navigationUiParent: NavigationUiParent,
        oldState: ActiveGuidanceUiState,
        newState: NavigationReadyUiState,
    ) {
        if (isReleased) return
        navigationTracker.trackOnLeaveActiveGuidance()
        binding?.turnCardContainer?.removeAllViews()
        binding?.speedWidgetContainer?.removeAllViews()
        binding?.promptContainer?.removeAllViews()
        applyCustomTurnCard()
    }

    override fun onShowPrompt(navigationUiParent: NavigationUiParent, newPrompt: View) {
        if (isReleased) return
        navigationTracker.trackOnShowPrompt()
        binding?.promptContainer?.let { attach(it, newPrompt, matchWidth = true) }
    }

    override fun onChangePrompt(
        navigationUiParent: NavigationUiParent,
        oldPrompt: View,
        newPrompt: View,
    ) {
        if (isReleased) return
        navigationTracker.trackOnChangePrompt()
        binding?.promptContainer?.let { attach(it, newPrompt, matchWidth = true) }
    }

    override fun onHidePrompt(navigationUiParent: NavigationUiParent, oldPrompt: View) {
        if (isReleased) return
        navigationTracker.trackOnHidePrompt()
        binding?.promptContainer?.removeView(oldPrompt)
    }

    override fun onSizeChanged(navigationUiParent: NavigationUiParent, state: UiState) {
        if (isReleased) return
        val currentBinding = binding ?: return
        currentBinding.root.post { updateSheetBounds() }
    }

    private fun configureCustomViews(
        currentBinding: LayoutOrderFlowNavigationBinding
    ) {
        bindRecyclerView()
        clipTopView(currentBinding.navigationBottomSheet,
            ResourceUtils.getDimension(R.dimen.dimen_18dp))
        context?.let {
            binding?.navigationBottomSheet?.setBackgroundColor(
                ResourceThemeResolver.getThemedColorFromAttr(context = it,
                    R.attr.color_surface_default))
        }
        bottomSheetBehavior = BottomSheetBehavior.from(currentBinding.navigationBottomSheet).apply {
            isHideable = false
            isDraggable = !isSheetLockedExpanded
            isGestureInsetBottomIgnored = true
            addBottomSheetCallback(object : BottomSheetBehavior.BottomSheetCallback() {
                override fun onSlide(bottomSheet: View, slideOffset: Float) = Unit

                override fun onStateChanged(bottomSheet: View, newState: Int) {
                    when (newState) {
                        BottomSheetBehavior.STATE_COLLAPSED -> syncSheetUi(expanded = false)
                        BottomSheetBehavior.STATE_EXPANDED -> syncSheetUi(expanded = true)
                    }
                }
            })
            // Applied AFTER the callback is registered so the state change dispatches through it -
            // otherwise a state requested before this layout existed would move the sheet without
            // ever updating the viewport bounds or the chevron.
            state = pendingSheetState ?: BottomSheetBehavior.STATE_COLLAPSED
            pendingSheetState = null
        }
        currentBinding.bottomSheetHeader.setOnClickListener {
            navigationTracker.trackSheetHeaderClicked(bottomSheetBehavior?.state)
            toggleSheet()
        }
        currentBinding.voiceGuidanceButton.setOnClickListener {
            navigationTracker.trackVoiceGuidanceClicked(callbacks.isVoiceGuidanceEnabled())
            callbacks.onVoiceGuidanceClicked()
            updateVoiceGuidanceControl()
        }
        currentBinding.recenterButton.setOnClickListener {
            navigationTracker.trackRecenterClicked()
            callbacks.onRecenterClicked()
        }
        currentBinding.navigationToggleButton.setOnClickListener {
            navigationTracker.trackStartMapClicked()
            callbacks.onNavigationToggleClicked()
        }
        currentBinding.navigationExitButton.setOnClickListener {
            navigationTracker.trackExitMapClicked()
            callbacks.onNavigationToggleClicked()
        }
        styleRecenterPill(currentBinding)
        setRecenterVisible(isRecenterVisible)
        currentBinding.bottomSheetHeader.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateSheetBounds()
        }

        currentBinding.viewportContainer.addOnLayoutChangeListener { view, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) {
                callbacks.onViewportChanged(view.width, view.height)
            }
        }
        setWorkflowBadge()
        applyWalkDetails()
        currentBinding.googleLogoText.setTextData(ZTextData.create(
            textViewType = ZTextViewType.REGULAR_100,
            textData = TextData(text = ResourceUtils.getString(R.string.powered_by_google),
                color = ColorData(bucketData = BucketData(
                tokenData = ColorToken.COLOR_TEXT_TERTIARY
            )))
        ))
        // On demand, the trailing header slot carries Start Map / exit instead of the chevron, and
        // the sheet gets a handle so dragging is still discoverable.
        currentBinding.sheetHandle.isVisible = isOnDemandNavigationEnabled
        currentBinding.expandCollapseArrow.isVisible = !isOnDemandNavigationEnabled
        updateExpandCollapseArrow(expanded = false)
        applyEtaVisibility()
        setNavigationRunning(isNavigationRunning)
        updateVoiceGuidanceControl()
        callbacks.onCustomLayoutReady()
    }

    /**
     * Header control for on-demand navigation: Start Map while guidance is stopped, the exit icon
     * while it runs. A no-op when the feature is off, where guidance starts by itself and neither
     * control belongs on screen.
     *
     * The state is remembered so a layout rebuilt later comes back showing the right control.
     */
    fun setNavigationRunning(running: Boolean) {
        isNavigationRunning = running
        val currentBinding = binding ?: return
        if (!isOnDemandNavigationEnabled) {
            currentBinding.navigationToggleButton.isVisible = false
            currentBinding.navigationExitButton.isVisible = false
            return
        }
        currentBinding.navigationExitButton.isVisible = running
        if (running) {
            currentBinding.navigationToggleButton.isVisible = false
            currentBinding.navigationExitButton.apply {
                setIconData(
                    ZIconData.create(
                        iconData = IconData(
                            _code = ICON_NAVIGATION_EXIT,
                            fontSize = VariationType.VARIATION_900,
                            color = colorToken(ColorToken.COLOR_ICON_ERROR),
                        ),
                        size = ResourceUtils.getDimensionPixelSize(com.zomato.ridersnippetkit.R.dimen.dimen_48dp)
                    )
                )
                setGravity(Gravity.CENTER)
            }
            return
        }
        currentBinding.navigationToggleButton.setButtonDataWithVisibility(
            ButtonData().apply {
                text = ResourceUtils.getString(R.string.nav_start_map)
                type = ButtonType.SOLID
                size = ButtonSize.LARGE
                color = colorToken(ColorToken.COLOR_BUTTON_SECONDARY_LABEL)
                bgColor = colorToken(ColorToken.COLOR_BUTTON_SECONDARY_BACKGROUND)
                prefixIcon = IconData(
                    _code = ICON_RECENTER,
                    size = 18.dpToPX(),
                    color = colorToken(ColorToken.COLOR_BUTTON_SECONDARY_ICON),
                )
            }
        )
        currentBinding.navigationToggleButton.compoundDrawablePadding =
            ResourceUtils.getDimensionAsInt(R.dimen.dimen_8dp)
    }

    private fun styleRecenterPill(currentBinding: LayoutOrderFlowNavigationBinding) {
        val pillContext = currentBinding.root.context
        val radius = ResourceUtils.getDimension(R.dimen.dimen_28dp)
        currentBinding.recenterButton.apply {
            setPartiallyRoundedRectangleBackgroundDrawableWithStroke(
                backgroundColor = ResourceThemeResolver.getThemedColorFromAttr(
                    context = pillContext,
                    R.attr.color_surface_default,
                ),
                cornerRadii = FloatArray(RECT_CORNER_COUNT) { radius },
                strokeWidth = ResourceUtils.getDimensionAsInt(R.dimen.dimen_1dp),
                strokeColor = ResourceThemeResolver.getThemedColorFromAttr(
                    context = pillContext,
                    R.attr.color_border_moderate,
                ),
            )
            compoundDrawablePadding = ResourceUtils.getDimensionAsInt(R.dimen.dimen_4dp)
            setTextData(
                ZTextData.create(
                    textViewType = ZTextViewType.SEMIBOLD_400,
                    textData = TextData(
                        text = ResourceUtils.getString(R.string.nav_recenter),
                        color = colorToken(ColorToken.COLOR_TEXT_ACCENT_TEAL),
                        prefixIcon = IconData(
                            _code = ICON_RECENTER,
                            size = 18.dpToPX(),
                            color = colorToken(ColorToken.COLOR_ICON_ACCENT_TEAL),
                        ),
                    ),
                )
            )
        }
    }

    private fun updateExpandCollapseArrow(expanded: Boolean) {
        if (isOnDemandNavigationEnabled || isEtaHidden) return
        val currentBinding = binding ?: return
        currentBinding.expandCollapseArrow.setIconData(
            IconData(
                fontSize = VariationType.VARIATION_900,
                size = EXPAND_ARROW_SIZE_DP.dpToPX(),
                _code = if (expanded) ICON_CHEVRON_DOWN else ICON_CHEVRON_UP,
                color = colorToken(ColorToken.COLOR_ICON_DEFAULT),
            )
        )
    }


    fun setSheetExpanded(expanded: Boolean) {
        if (isSheetLockedExpanded && !expanded) return
        val target = if (expanded) {
            BottomSheetBehavior.STATE_EXPANDED
        } else {
            BottomSheetBehavior.STATE_COLLAPSED
        }
        val behavior = bottomSheetBehavior
        if (behavior == null) {
            pendingSheetState = target
            return
        }
        if (behavior.state == target) {
            syncSheetUi(expanded)
            return
        }
        behavior.state = target
    }


    private fun syncSheetUi(expanded: Boolean) {
        isSheetExpanded = expanded
        applySheetOffset(if (expanded) EXPANDED_OFFSET else COLLAPSED_OFFSET)
        updateExpandCollapseArrow(expanded)
        if (walkDetails != null) binding?.walkOrderId?.isVisible = !expanded
    }

    private fun toggleSheet() {
        if (isSheetLockedExpanded) return
        bottomSheetBehavior?.state = when (bottomSheetBehavior?.state) {
            BottomSheetBehavior.STATE_EXPANDED -> BottomSheetBehavior.STATE_COLLAPSED
            else -> BottomSheetBehavior.STATE_EXPANDED
        }
    }

    fun setRecenterVisible(visible: Boolean) {
        isRecenterVisible = visible
        val pill = binding?.recenterButton ?: return
        val target = if (visible) View.VISIBLE else View.GONE
        if (pill.visibility == target) return
        pill.post {
            pill.visibility = target
        }
    }

    fun getSliderView(): ZSlideToUnlock? = binding?.slideToUnlock

    fun getReachDropRv(): RecyclerView? = binding?.orderFlowRv

    fun scrollListTo(position: Int) {
        if (position < 0) return
        binding?.orderFlowRv?.executeAfterAllRvAnimationsAreFinished {
            it.smoothScrollToPositionWithOffset(position, 300)
        }
    }

    fun setToolbarIcons(icons: List<IconData>) {
        val container = binding?.backendFabContainer ?: return
        container.removeAllViews()
        val context = container.context
        val size = context.resources.getDimensionPixelSize(R.dimen.dimen_48dp)
        val gap = context.resources.getDimensionPixelSize(R.dimen.dimen_10dp)
        val elevation = context.resources.getDimension(R.dimen.dimen_2dp)

        icons.forEach { iconData ->
            val iconView = StaticIconView(context).apply {
                layoutParams = LinearLayout.LayoutParams(size, size).apply { bottomMargin = gap }
                setGravity(Gravity.CENTER)
                this.elevation = elevation
                setRoundedShape(
                    backgroundColor = ResourceThemeResolver.getThemedColorFromAttr(
                        context,
                        R.attr.color_surface_default,
                    ),
                    topRadius = iconData.border?.radius?.dpToPXFloat() ?: 0f,
                    bottomRadius = iconData.border?.radius?.dpToPXFloat() ?: 0f,
                )
                setIconData(iconData)
                setOnClickListener { callbacks.onToolbarIconClicked(iconData) }
            }
            container.addView(iconView)
        }
    }

    private fun bindRecyclerView() {
        val currentBinding = binding ?: return
        currentBinding.orderFlowRv.apply {
            layoutManager = LinearLayoutManager(context, LinearLayoutManager.VERTICAL, false)
            itemAnimator = null
            adapter = this@OrderFlowNavigationLayoutDelegate.adapter
            val decorationCount = itemDecorationCount
            repeat(decorationCount) {
                runCatching { removeItemDecorationAt(it) }
            }
            curator?.getRvDecorations(this@OrderFlowNavigationLayoutDelegate.adapter)?.forEach {
                addItemDecoration(it)
            }
        }
    }

    private fun styleNavigationHeader(turnCard: View) {
        try {
            turnCard.applyNavigationHeaderFont()
            turnCard.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
                view.applyNavigationHeaderFont()
            }
        } catch (t: Throwable) {
            ZCrashLogger.logAndPrintException(t)
        }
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

    private fun syncSheetGeometry() {
        val behavior = bottomSheetBehavior ?: return
        applySheetOffset(
            if (behavior.state == BottomSheetBehavior.STATE_EXPANDED) {
                EXPANDED_OFFSET
            } else {
                COLLAPSED_OFFSET
            }
        )
    }

    private fun updateSheetBounds() {
        val currentBinding = binding ?: return
        val behavior = bottomSheetBehavior ?: return
        var changed = false

        val maxHeight = (getScreenHeight() * MAX_EXPANDED_HEIGHT_RATIO).toInt()
        if (maxHeight > 0 && behavior.maxHeight != maxHeight) {
            behavior.maxHeight = maxHeight
            changed = true
        }

        // bottom is relative to the sheet, so it already covers the handle above the header.
        val peek = currentBinding.bottomSheetHeader.bottom
        if (peek > 0 && peek != peekHeightPx) {
            peekHeightPx = peek
            behavior.peekHeight = peek
            changed = true
        }

        if (changed) syncSheetGeometry()
    }

    private fun applySheetOffset(slideOffset: Float) {
        val currentBinding = binding ?: return
        val sheetHeight = currentBinding.navigationBottomSheet.height
        if (sheetHeight <= 0 || peekHeightPx <= 0) return

        val coveredHeight = peekHeightPx +
                ((sheetHeight - peekHeightPx).coerceAtLeast(0) * slideOffset).toInt()
        if (coveredHeight == sheetCoveredHeightPx) return
        sheetCoveredHeightPx = coveredHeight

        val spaceOffset = if (slideOffset == EXPANDED_OFFSET) {
            ResourceUtils.getDimensionAsInt(R.dimen.dimen_0dp)
        } else {
            ResourceUtils.getDimensionAsInt(R.dimen.dimen_24dp)
        }
        setViewportBottomMargin(
            currentBinding.viewportContainer, coveredHeight.plus(spaceOffset)
        )
        setViewportBottomMargin(currentBinding.promptContainer, coveredHeight)
    }


    fun viewportSize(): Pair<Int, Int>? = binding?.viewportContainer?.let { viewport ->
        if (viewport.width > 0 && viewport.height > 0) viewport.width to viewport.height else null
    }


    fun sheetCoveredHeight(): Int = sheetCoveredHeightPx

    private fun setViewportBottomMargin(view: View, bottomMargin: Int) {
        val params = view.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        if (params.bottomMargin == bottomMargin) return
        params.bottomMargin = bottomMargin
        view.layoutParams = params
    }

    private fun clearSdkViews(currentBinding: LayoutOrderFlowNavigationBinding) {
        currentBinding.viewportContainer.removeAllViews()
        currentBinding.turnCardContainer.removeAllViews()
        currentBinding.speedWidgetContainer.removeAllViews()
        currentBinding.promptContainer.removeAllViews()
        currentBinding.googleLogoContainer.removeAllViews()
    }

    private fun removeFromParent(view: View) {
        (view.parent as? ViewGroup)?.removeView(view)
    }

    fun checkFineAndCoarseLocationPermissionGranted(context: Context): Boolean {
        val fineLocation =
            ActivityCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
        val coarseLocation =
            ActivityCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION)

        val condition1 = fineLocation == PackageManager.PERMISSION_GRANTED
        val condition2 = coarseLocation == PackageManager.PERMISSION_GRANTED

        return condition1 && condition2
    }

    private companion object {
        const val WORKFLOW_TAG_CORNER_RADIUS = 6
        const val WORKFLOW_TAG_SPACING = 8
        const val EXPAND_ARROW_SIZE_DP = 40
        const val ICON_CHEVRON_UP = "e930"
        const val ICON_CHEVRON_DOWN = "e92d"
        const val RECT_CORNER_COUNT = 8
        const val ICON_NAVIGATION_EXIT = "e95a"

        /** Text size of the exit glyph, in dp - it is an icon-font character, not a drawable. */
        const val NAVIGATION_EXIT_ICON_SIZE_DP = 26
        const val ICON_RECENTER = "eaf2"
        const val MAX_EXPANDED_HEIGHT_RATIO = 0.6f
        const val COLLAPSED_OFFSET = 0f
        const val EXPANDED_OFFSET = 1f
        const val METERS_PER_KILOMETER = 1000
        const val MINIMUM_DISTANCE_STEP_METERS = 10
    }
}
package com.zomato.zorderflow.reachpickup

import android.location.Location
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.GoogleMap.OnCameraMoveStartedListener
import com.google.android.gms.maps.model.LatLng
import com.google.maps.android.PolyUtil
import com.google.maps.android.SphericalUtil
import com.google.android.gms.maps.model.Marker
import com.google.android.libraries.navigation.DisplayOptions
import com.google.android.libraries.navigation.ForceNightMode
import com.google.android.libraries.navigation.NavigationApi
import com.google.android.libraries.navigation.Navigator
import com.google.android.libraries.navigation.RoutingOptions
import com.google.android.libraries.navigation.SpeedAlertOptions
import com.google.android.libraries.navigation.SpeedAlertSeverity
import com.google.android.libraries.navigation.Waypoint
import com.library.zomato.uikit.data.RiderApiCallActionListener
import com.library.zomato.uikit.data.RiderMapActionData
import com.library.zomato.uikit.maps.InAppNavigationTracker
import com.library.zomato.uikit.snippets.orderv2.type3.ButtonContainerSnippetType3Data
import com.library.zomato.uikit.snippets.orderv2.type4.TitleIconHeaderSnippetType4Data
import com.library.zomato.uikit.views.gone
import com.library.zomato.uikit.views.slider.ZSlideToUnlock
import com.library.zomato.uikit.views.visible
import com.zomato.commons.helpers.ResourceUtils
import com.zomato.driver.analytics.logging.ZLogger
import com.zomato.zorderflow.navigation.WalkingDetector
import com.zomato.driver.core.data.action.RiderAPICallActionResponse
import com.zomato.driver.core.preferences.PreferenceDbHelper
import com.zomato.driver.core.remoteconfig.FirebaseRemoteConfigManager
import com.zomato.driver.network.utils.handleResourceState
import com.zomato.notificationkit.notifications.payload.NotificationFeatures
import com.zomato.ui.atomiclib.data.ColorToken
import com.zomato.ui.atomiclib.data.IconData
import com.zomato.ui.atomiclib.data.TagData
import com.zomato.ui.atomiclib.data.action.ActionItemData
import com.zomato.ui.atomiclib.data.action.ApiCallActionData
import com.zomato.ui.atomiclib.utils.rv.data.UniversalRvData
import com.zomato.zlocationkit.LocationKit
import com.zomato.zorderflow.IComponent
import com.zomato.zorderflow.IOrderFlowCommunicator
import com.zomato.zorderflow.OrderFlowModule
import com.zomato.zorderflow.R
import com.zomato.zorderflow.SliderComponent
import com.zomato.zorderflow.ZOrderFlowSnippetCurator
import com.zomato.zorderflow.ZOrderFlowViewModelFactory
import com.zomato.zorderflow.acceptorder.data.OrderPageBody
import com.zomato.zorderflow.aerobar.AerobarComponent
import com.zomato.ui.atomiclib.utils.rv.adapter.UniversalAdapter
import com.zomato.zorderflow.common.ZOrderRepoProvider
import com.zomato.zorderflow.data.FacadeImageData
import com.zomato.zorderflow.data.MarkerData
import com.zomato.zorderflow.data.OrderFlowScreen
import com.zomato.zorderflow.data.OrderPageResponse
import com.zomato.zorderflow.data.ToolbarResponseData
import com.zomato.zorderflow.databinding.FragmentReachPickupNavigationBinding
import com.zomato.zorderflow.initialaction.InitialActionData
import com.zomato.zorderflow.navigation.NavPhaseStore
import com.zomato.zorderflow.navigation.OrderFlowNavigationLayoutDelegate
import com.zomato.zorderflow.navigation.OrderFlowPathRenderer
import com.zomato.zorderflow.navigation.applyNavigationMapStyle
import com.zomato.zorderflow.navigation.OrderFlowTopCardController
import com.zomato.zorderflow.navigation.OrderFlowNavigationMapRenderer
import com.zomato.zorderflow.navigation.mapActionData
import com.zomato.zorderflow.navigation.withoutMapButton
import com.zomato.zorderflow.navigation.withoutTags
import com.zomato.zorderflow.notificaton.NotificationComponent
import com.zomato.zorderflow.reachpickup.components.ReachPickupInitialActionComponent
import com.zomato.zorderflow.reachpickup.components.ReachPickupNotificationComponent
import com.zomato.zorderflow.reachpickup.components.ReachPickupSliderComponent
import com.zomato.zorderflow.reachpickup.curator.ZReachPickupCurator
import com.zomato.zorderflow.reachpickup.data.ReachPickupPageData
import com.zomato.zorderflow.reachpickup.viewmodel.ZReachPickupViewmodel
import com.zomato.zorderflow.toolbar.ToolbarComponent
import com.zomato.zorderflow.toolbar.ToolbarOptions
import com.zomato.zorderflow.utils.OrderflowUtils
import com.zomato.zorderflow.views.ZOrderBaseFragment
import com.zomato.zorderflow.views.ZOrderFlowActivity
import com.zomato.zorderflow.walkpickup.WalkSheetData
import com.zomato.zorderflow.walkpickup.WalkSheetVR
import com.zomato.zorderflow.walkpickup.WalkSheetView
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Reach Pickup fragment with Google navigation SDK + layout customization API.
 */
internal class ReachPickupNavigationFragment :
    ZOrderBaseFragment<FragmentReachPickupNavigationBinding, ZReachPickupViewmodel>(),
    ZSlideToUnlock.ZSlideToUnlockInteraction {

    companion object {
        const val TRIP_ID = "trip_id"
        const val ORDER_IDS = "order_ids"
        private const val TAG = "ReachPickupNavigation"
        private const val VOICE_GUIDANCE_ENABLED = "voice_guidance_enabled"
        private const val DEFAULT_PICKUP_ZOOM = 15f

        /** Preview window: sheet expanded and all markers framed before guidance takes over. */
        private const val GUIDANCE_START_DELAY_MS = 5_000L
        private const val REMAINING_TIME_THRESHOLD_SECONDS = 5
        private const val REMAINING_DISTANCE_THRESHOLD_METERS = 20
        private const val MINOR_SPEED_THRESHOLD_PERCENT = 5f
        private const val MAJOR_SPEED_THRESHOLD_PERCENT = 10f
        private const val SPEED_ALERT_UPGRADE_SECONDS = 5.0

        private const val MIN_PATH_POINTS = 2
        private const val NO_ETA = -1
        const val REMAINING_ETA_ACTION = "remaining_eta_action"
        const val REMAINING_TIME = "remaining_time"
        const val REMAINING_DISTANCE = "remaining_distance"
        const val ETA_CALLBACK_TIME = "eta_callback_time"

        fun newInstance() = ReachPickupNavigationFragment().apply { arguments = Bundle() }
    }

    private lateinit var communicator: IOrderFlowCommunicator
    private var orderPageResponse: OrderPageResponse? = null
    private var navigator: Navigator? = null
    private var googleMap: GoogleMap? = null
    private var previewRiderLocation: LatLng? = null
    private var markerProvider: ReachPickupMarkerProvider? = null
    private val mapRenderer = OrderFlowNavigationMapRenderer()
    private val pathRenderer = OrderFlowPathRenderer()
    private var walkSheetAdapter: UniversalAdapter? = null
    private val walkSheetInteraction = object : WalkSheetView.Interaction {
        override fun onCallClicked() {
            val callAction = mapActionData()?.walkScreen?.callAction
            tracker.trackPageButtonClick(callAction, "call")
            handleOrderFlowClickActions(callAction)
        }

        override fun onOrderDetailsClicked() = Unit
    }
    private var parkingMarkerTrackedOrderId: String? = null

    private var stickyOrderId: String? = null
    private var stickyParkingMarker: MarkerData? = null
    private var stickyWalkPolyline: String? = null
    val navigationTracker by lazy { InAppNavigationTracker(getPageName()) }

    /** Route has been requested — guards against re-routing on every page refresh. */
    private var isRouteRequested = false

    /** The terms activity has been shown once, so a repeat TERMS_NOT_ACCEPTED cannot loop. */
    private var hasRequestedTerms = false

    /**
     * The proximity expand has already happened once on this screen. Never reset: a rider who
     * collapses the sheet afterwards must not have it reopened by the next ETA callback.
     */

    /** Guidance is actually running, i.e. the preview delay has elapsed. Gates camera handling. */
    private var isGuidanceStarted = false
    private var isWalkPhaseApplied = false

    private val walkingDetector = WalkingDetector { from, to ->
        SphericalUtil.computeDistanceBetween(
            LatLng(from.latitude, from.longitude),
            LatLng(to.latitude, to.longitude)
        ).toFloat()
    }
    private var guidanceStartJob: Job? = null
    /** Desired heads-up notification state; applied once the navigator exists. */
    private var isHeadsUpNotificationEnabled = true

    /**
     * The rider panned or zoomed the map while guidance was NOT running.
     *
     * From then on the camera is theirs: the preview stops re-framing itself and the re-centre
     * pill is offered instead. Cleared when they tap it, and whenever guidance starts or stops.
     */
    private var hasUserMovedPreviewCamera = false

    /** Latest markers from the page response, keyed on by [onMarkerClicked]. */
    private var mapMarkers: List<MarkerData> = emptyList()
    private var listenersRegistered = false
    private var navigationViewSavedState: Bundle? = null

    private val toolbarComponent by lazy { componentManager.getCurrentScreenToolbarComponent() }
    private val initialActionComponent by lazy { ReachPickupInitialActionComponent(communicator) }
    private val sliderComponent by lazy { ReachPickupSliderComponent(communicator) }
    private val notificationComponent by lazy { ReachPickupNotificationComponent(communicator) }
    private val aerobarComponent by lazy { AerobarComponent(communicator) }
    val navigationSdkConfig by lazy { FirebaseRemoteConfigManager.getNavigationSdkConfigData() }

    /**
     * On-demand navigation: the rider presses Start Map to begin guidance and the exit icon to
     * stop it, instead of guidance starting itself after the preview.
     */
    private val isOnDemandNavigationEnabled by lazy {
        OrderFlowModule.communicator.driverStateHelper()
            .getDriverFeatureList()
            .isNavSdkOnDemandNavigationEnabled()
    }

    private val layoutDelegate by lazy {
        OrderFlowNavigationLayoutDelegate(
            context = context,
            pageName = getPageName(),
            workflowBadgeRes = R.string.reach_pickup_badge,
            workflowBadgeColorToken = ColorToken.COLOR_TAG_PRIMARY_GREY,
            isOnDemandNavigationEnabled = isOnDemandNavigationEnabled,
            callbacks = object : OrderFlowNavigationLayoutDelegate.Callbacks {
                override fun onVoiceGuidanceClicked() {
                    val voiceGuidanceEnabled = PreferenceDbHelper.getNavSdkVoiceGuidanceEnabled()
                    PreferenceDbHelper.setNavSdkVoiceGuidanceEnabled(!voiceGuidanceEnabled)
                    applyAudioGuidancePreference()
                }

                override fun isVoiceGuidanceEnabled() = PreferenceDbHelper.getNavSdkVoiceGuidanceEnabled()

                override fun onRecenterClicked() = recenterOnRider()

                override fun onNavigationToggleClicked() = toggleNavigation()

                override fun onToolbarIconClicked(iconData: IconData) {
                    dispatchToolbarIcon(iconData)
                }

                override fun onViewportChanged(widthPx: Int, heightPx: Int) {
                    if (isGuidanceStarted) {
                        followRiderLocation()
                    } else {
                        applyPreviewCamera()
                    }
                }

                override fun onCustomLayoutReady() {
                    applySliderState()
                    renderToolbarDrivenFabs()
                }
            }
        )
    }

    private fun dispatchToolbarIcon(iconData: IconData) {
        toolbarComponent?.toolbarInteraction?.onRightIconClicked(iconData)
    }

    private fun recenterOnRider() {
        if (isGuidanceStarted) {
            followRiderLocation()
            return
        }
        // Hand the camera back to the preview and re-frame now; the pill has nothing left to do.
        hasUserMovedPreviewCamera = false
        layoutDelegate.setRecenterVisible(false)
        applyPreviewCamera()
    }

    private val reachPickupInteraction = object : ReachPickupInteraction {
        override fun onButtonClicked(
            clickAction: ActionItemData?,
            id: String?,
            secondaryClickAction: ActionItemData?,
            metaData: HashMap<String?, String?>?,
        ) {
            super.onButtonClicked(clickAction, id, secondaryClickAction, metaData)
            tracker.trackPageButtonClick(clickAction, id)
            handleOrderFlowClickActions(clickAction)
        }

        override fun onHeaderSnippetType4Click(data: TitleIconHeaderSnippetType4Data?) {
            data?.clickAction?.let { toolbarComponent?.resolveActionItemData(it) }
        }

        override fun onType4RightTitleClicked(data: ActionItemData?) {
            toolbarComponent?.resolveActionItemData(data)
        }
    }

    private val arrivalListener = Navigator.ArrivalListener { event ->
        navigationTracker.trackUserArrived()
        ZLogger.log(TAG, "User arrived at the pickup destination")
        if (walkParkingDestination() != null) {
            if (!NavPhaseStore.isWalking(activePickupOrderId())) startWalkPhase()
            return@ArrivalListener
        }
        if (event.isFinalDestination) {
            navigator?.stopGuidance()
        } else {
            navigator?.continueToNextDestination()
            navigator?.startGuidance()
        }
    }

    private val etaListener = Navigator.RemainingTimeOrDistanceChangedListener {
        val currentEta = navigator?.currentTimeAndDistance
        val secondsRemaining = currentEta?.seconds
        val distanceRemaining = currentEta?.meters
        context?.let { LocalBroadcastManager.getInstance(it) }?.sendBroadcast(
            Intent().apply {
                action = REMAINING_ETA_ACTION
                putExtra(REMAINING_TIME, secondsRemaining)
                putExtra(REMAINING_DISTANCE, distanceRemaining)
                putExtra(ETA_CALLBACK_TIME, System.currentTimeMillis())
            }
        )
        layoutDelegate.updateEta(navigator?.currentTimeAndDistance)
    }

    private val routeChangedListener = Navigator.RouteChangedListener {
        navigationTracker.trackRouteChanged()
        ZLogger.log(TAG, "Navigation route changed")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        navigationViewSavedState = savedInstanceState
        super.onCreate(savedInstanceState)
    }

    override fun getOrderPageViewModel(): ZReachPickupViewmodel = ViewModelProvider(
        this,
        ZOrderFlowViewModelFactory(),
    )[ZReachPickupViewmodel::class.java]

    override fun getComponentLists(communicator: IOrderFlowCommunicator): List<IComponent> {
        this.communicator = communicator
        return listOf(
            ToolbarComponent(communicator),
            initialActionComponent,
            sliderComponent,
            aerobarComponent,
            notificationComponent,
        )
    }

    override fun getOrderCurator(): ZOrderFlowSnippetCurator = ZReachPickupCurator(context)

    override fun getPageName() = OrderFlowScreen.REACH_PICKUP.value

    override fun getBaseVRList(): ArrayList<Any>? = (curator as? ZReachPickupCurator)?.getVrList(
        pickOrderInteraction = reachPickupInteraction,
    )

    override fun getOrderSliderView() = layoutDelegate.getSliderView()

    override fun initRecyclerView() {
        walkSheetAdapter?.let {
            layoutDelegate.setAdapter(it, null)
            return
        }
        adapter?.let { layoutDelegate.setAdapter(it, getOrderCurator()) }
    }

    override fun init() {
        super.init()
        markerProvider = ReachPickupMarkerProvider(viewLifecycleOwner, showParkingSpot = true)
        navigationTracker.trackNavigationScreenOpened()
        binding?.navigationView?.apply {
            isNavigationUiEnabled = true
            setRecenterButtonEnabled(false)
            setSpeedometerEnabled(true)
            setSpeedLimitIconEnabled(true)
            setTrafficPromptsEnabled(true)
            setForceNightMode(
                if (com.zomato.ui.atomiclib.utils.BaseThemeUtils.isDarkThemeEnabled()) {
                    ForceNightMode.FORCE_NIGHT
                } else {
                    ForceNightMode.FORCE_DAY
                }
            )
        }
        requireActivity().window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        initializeMap()
        startNavigatorSetup()
    }

    override fun initViews() {
        binding?.recyclerNoContentView?.setOnRefreshClickListener {
            tracker.trackNcvClick()
            refreshPageDataApi("reach_pickup_navigation_ncv_click")
        }
        refreshPageDataApi("reach_pickup_navigation_init")
    }

    override fun refreshPageDataApi(source: String) {
        val body = OrderPageBody(
            tripId = arguments?.getString(TRIP_ID),
            orderIds = OrderflowUtils.getOrderIdsList(arguments?.getString(ORDER_IDS)),
        )
        tracker.trackPageApiTriggered(body, source)
        viewModel?.getPageData(getPageName(), body = body)
    }

    override fun setObservers() {
        viewModel?.pageResponseLiveData?.observe(viewLifecycleOwner) { resource ->
            handleResourceState(
                resource,
                loading = { handleLoadingState() },
                success = { response ->
                    tracker.trackPageDataSuccess()
                    orderPageResponse = response
                    rememberParkingData(response)
                    handleSuccessState()
                    renderMarkers(withParkingMarker(response.mapData?.markers))
                    startNavigationIfReady()
                    handleInitialActions(
                        (response.pageData?.data as? ReachPickupPageData)?.initialActions
                    )
                },
                error = { message ->
                    tracker.trackPageDataFailure(message)
                    OrderFlowModule.communicator.handleNCVPageDataError(binding?.recyclerNoContentView)
                    handleErrorState(message)
                },
            )
        }
    }

    private fun handleInitialActions(initialActions: List<InitialActionData>?) {
        componentManager.getCurrentScreenInitialActionComponent()?.handleInitialActions(
            initialActions,
            zLifecycleObserver = zLifecycleObserver,
            orderIds = getOrderIds(),
        )
    }

    override fun handleLoadingState(data: UniversalRvData?) {
        if (!adapter?.getItems().isNullOrEmpty()) return
        binding?.loadingView?.showLoading()
        binding?.recyclerNoContentView?.gone()
        getOrderSliderView()?.gone()
    }

    override fun handleSuccessState() {
        super.handleSuccessState()
        binding?.navigationView?.visible()
        binding?.loadingView?.hideLoading()
        binding?.recyclerNoContentView?.gone()
        val tagSources = orderCardTagSources()
        renderWorkflowTags(tagSources)
        curator?.curatePageData(orderPageResponse).orEmpty()
            .mapNotNull { item ->
                when {
                    item is ButtonContainerSnippetType3Data -> item.withoutMapButton()
                    // Single order: the order's tags now live above the ETA card. Only tags that
                    // came from the order itself are dropped — see withoutTags.
                    isSingleOrder() -> item.withoutTags(tagSources)
                    else -> item
                }
            }
            .let { items ->
                adapter?.setItems(
                    items.toMutableList().apply { addAll(offlineStripItems()) }
                )
            }
        applySliderState()
        renderToolbarDrivenFabs()
    }

    override fun handleErrorState(message: String?) {
        binding?.navigationView?.gone()
        binding?.recyclerNoContentView?.visible()
        binding?.loadingView?.hideLoading()
        getOrderSliderView()?.gone()
    }

    override fun inflate(
        layoutInflator: LayoutInflater,
        container: ViewGroup?,
        attachToRoot: Boolean,
    ): FragmentReachPickupNavigationBinding = FragmentReachPickupNavigationBinding.inflate(
        layoutInflator,
        container,
        attachToRoot,
    ).also { newBinding ->
        layoutDelegate.prepareForNewView()
        newBinding.navigationView.setLayoutDelegate(layoutDelegate)
        newBinding.navigationView.onCreate(navigationViewSavedState)
    }

    private val termsAndConditionsResultLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            ZLogger.log(TAG, "Terms activity result: ${result.resultCode}")
            if (result.resultCode == Activity.RESULT_OK) {
                initializeNavigator()
            } else {
                fallbackToLegacyFlow("terms_declined")
            }
        }


    private fun startNavigatorSetup() {
        if (NavigationApi.areTermsAccepted(requireActivity().application)) {
            initializeNavigator()
        } else {
            launchTermsActivity()
        }
    }

    private fun launchTermsActivity() {
        hasRequestedTerms = true
        termsAndConditionsResultLauncher.launch(
            Intent(requireContext(), NavigationTermsActivity::class.java)
        )
    }

    private fun initializeNavigator() {
        NavigationApi.getNavigator(
            requireActivity().application,
            object : NavigationApi.NavigatorListener {
                override fun onNavigatorReady(readyNavigator: Navigator?) {
                    ZLogger.log(TAG, "onNavigatorReady")
                    if (!isFragmentAlive) return
                    navigationTracker.trackOnNavigatorReady()
                    navigator = readyNavigator
                    applyHeadsUpNotificationPreference()
                    startNavigationIfReady()
                }

                override fun onError(errorCode: Int) {
                    navigationTracker.trackOnNavigatorError(errorCode)
                    if (errorCode == NavigationApi.ErrorCode.TERMS_NOT_ACCEPTED) {
                        if (hasRequestedTerms) {
                            fallbackToLegacyFlow("terms_not_accepted_after_retry")
                            return
                        }
                        ZLogger.log(TAG, "Navigator reported TERMS_NOT_ACCEPTED, re-asking")
                        launchTermsActivity()
                    } else {
                        ZLogger.log(TAG, "Navigation SDK initialization failed: $errorCode")
                        fallbackToLegacyFlow("navigator_error_$errorCode")
                    }
                }
            }
        )
    }

    @SuppressLint("PotentialBehaviorOverride", "MissingPermission")
    private fun initializeMap() {
        binding?.navigationView?.getMapAsync { readyMap ->
            if (!isFragmentAlive) {
                ZLogger.log(TAG, "Map became ready after the view was destroyed, ignoring")
                return@getMapAsync
            }
            navigationTracker.trackOnMapReady()
            googleMap = readyMap

            readyMap.setOnFollowMyLocationCallback(
                object : GoogleMap.OnCameraFollowLocationCallback {
                    override fun onCameraStartedFollowingLocation() {
                        layoutDelegate.setRecenterVisible(false)
                    }

                    override fun onCameraStoppedFollowingLocation() {
                        // The preview's own bounds fit also counts as "stopped following", so the
                        // pill is offered only when the camera is genuinely off: during guidance,
                        // or after the rider moved it themselves in preview.
                        layoutDelegate.setRecenterVisible(isGuidanceStarted || hasUserMovedPreviewCamera)
                    }
                }
            )
            var isUserGesturing = false

            var lastZoomLevel = googleMap?.cameraPosition?.zoom ?: 0f

            googleMap?.setOnCameraMoveStartedListener { reason ->
                isUserGesturing = (reason == OnCameraMoveStartedListener.REASON_GESTURE)
                if (isUserGesturing && !isGuidanceStarted) {
                    // Before guidance the SDK camera is not following anything, so its
                    // follow-state callback cannot tell us the rider took over - this can.
                    hasUserMovedPreviewCamera = true
                    layoutDelegate.setRecenterVisible(true)
                }
            }

            googleMap?.setOnCameraIdleListener {
                val currentZoom = googleMap?.cameraPosition?.zoom ?: 0f

                if (isUserGesturing && currentZoom != lastZoomLevel) {
                    if (currentZoom > lastZoomLevel) {
                        navigationTracker.trackManualZoomIn()
                    } else {
                        navigationTracker.trackManualZoomOut()
                    }
                }
                isUserGesturing = false
                lastZoomLevel = currentZoom
            }

            readyMap.apply {
                uiSettings.isMyLocationButtonEnabled = false
                uiSettings.isMapToolbarEnabled = false
                uiSettings.isZoomControlsEnabled = false
                uiSettings.isZoomGesturesEnabled = true
                isBuildingsEnabled = false
                setOnMarkerClickListener(::onMarkerClicked)
                applyNavigationMapStyle(requireContext())
            }
            renderMarkers(withParkingMarker(orderPageResponse?.mapData?.markers))
            if (layoutDelegate.checkFineAndCoarseLocationPermissionGranted(requireActivity())
                    .not()
            ) return@getMapAsync
            readyMap.setOnMyLocationChangeListener { location ->
                val liveLocation = location
                    .takeIf { it.latitude != 0.0 || it.longitude != 0.0 }
                    ?.let { LatLng(it.latitude, it.longitude) }
                    ?: return@setOnMyLocationChangeListener

                binding?.navigationView?.post {
                    detectParking(location)
                    previewRiderLocation = liveLocation
                    applyPreviewCamera()
                }
            }
            readyMap.isMyLocationEnabled = true
        }
    }

    private fun isSingleOrder(): Boolean =
        ((orderPageResponse?.pageData?.data as? ReachPickupPageData)
            ?.sequenceDetails?.size ?: 0) <= 1

    private fun orderCardTagSources(): List<List<TagData>> {
        val pageData = orderPageResponse?.pageData?.data as? ReachPickupPageData
            ?: return emptyList()
        return listOfNotNull(pageData.transferOrderDetails?.tags) +
            pageData.sequenceDetails.orEmpty().mapNotNull { it.tags }
    }

    private fun renderWorkflowTags(tagSources: List<List<TagData>>) {
        if (!isSingleOrder()) {
            layoutDelegate.setWorkflowTags(null)
            return
        }
        layoutDelegate.setWorkflowTags(tagSources.firstOrNull { it.isNotEmpty() })
    }

    private fun offlineStripItems(): List<UniversalRvData> {
        val toolbarData = viewModel?.pageResponse?.toolbarData
        return curator?.buildOfflineStripItem(
            toolbarData = toolbarData,
            shouldAddTopDivider = true,
            leftIcon = toolbarComponent?.getToolbarData(toolbarData)
                ?.rightIcons
                ?.firstOrNull { it.id == ToolbarOptions.POST_TRIP.name },
        ).orEmpty()
    }

    private fun renderToolbarDrivenFabs() {
        val toolbarData = viewModel?.pageResponse?.toolbarData
        layoutDelegate.setToolbarIcons(toolbarComponent?.getFabIcons(toolbarData).orEmpty())
    }

    private fun applySliderState() {
        val slider = getOrderSliderView() ?: return
        slider.removeOnUnlockListener(this)
        slider.setOnUnlockListener(this)
        orderPageResponse?.sliderData?.let {
            slider.visible()
            slider.setData(it)
        } ?: slider.gone()
    }

    private fun renderMarkers(markers: List<MarkerData>?) {
        if (!isFragmentAlive) {
            ZLogger.log(TAG, "Skipping marker render, the view is gone")
            return
        }
        val map = googleMap ?: return
        // Kept so a marker tap can be resolved back to its data - see onMarkerClicked.
        mapMarkers = markers.orEmpty()
        lifecycleScope.launch {
            markerProvider?.createMarkers(context, markers?.toMutableList())
            mapRenderer.render(map, markerProvider, ::onMarkerClicked)
            renderParkingPath(map, markers)
            // Only while previewing: once guidance starts it owns the camera, and re-framing would
            // yank it away from the rider.
            applyPreviewCamera()
        }
    }

    private fun trackParkingMarkerShownOnce(parking: LatLng) {
        val orderId = activePickupOrderId() ?: return
        if (parkingMarkerTrackedOrderId == orderId) return
        parkingMarkerTrackedOrderId = orderId
        tracker.trackParkingMarkerShown(orderId, parking.latitude, parking.longitude)
    }

    private fun rememberParkingData(response: OrderPageResponse) {
        val orderId = activePickupOrderId()
        if (orderId != stickyOrderId) {
            stickyOrderId = orderId
            stickyParkingMarker = null
            stickyWalkPolyline = null
        }
        response.mapData?.markers?.firstOrNull { it.id == ReachPickupMarkerProvider.PARKING_SPOT }
            ?.let { stickyParkingMarker = it }
        val mapData = response.mapData ?: return
        val walkPolyline = mapData.parkingWalkPolyline?.takeIf { it.isNotBlank() }
        walkPolyline?.let { stickyWalkPolyline = it }
        orderId ?: return
        val navSdkPickupPolylineEnabled = mapData.navSdkPickupPolylineEnabled == true
        viewLifecycleOwner.lifecycleScope.launch {
            ZOrderRepoProvider.getTripRepo().savePickupWalkData(orderId, navSdkPickupPolylineEnabled, walkPolyline)
        }
    }

    private fun withParkingMarker(markers: List<MarkerData>?): List<MarkerData>? {
        val sticky = stickyParkingMarker ?: return markers
        if (markers.orEmpty().any { it.id == ReachPickupMarkerProvider.PARKING_SPOT }) return markers
        return markers.orEmpty() + sticky
    }

    private fun staticWalkPath(): List<LatLng>? = (orderPageResponse?.mapData?.parkingWalkPolyline?.takeIf { it.isNotBlank() } ?: stickyWalkPolyline)
        ?.takeIf { it.isNotBlank() }
        ?.let { runCatching { PolyUtil.decode(it) }.getOrNull() }
        ?.takeIf { it.size >= MIN_PATH_POINTS }

    private fun renderParkingPath(map: GoogleMap, markers: List<MarkerData>?) {
        pathRenderer.clear()
        val parking = markers.orEmpty().firstOrNull { it.id == ReachPickupMarkerProvider.PARKING_SPOT }
        parking ?: return
        val parkingPosition = LatLng(parking.latitude ?: return, parking.longitude ?: return)
        trackParkingMarkerShownOnce(parkingPosition)
        val currentContext = context ?: return
        staticWalkPath()?.let { path ->
            pathRenderer.render(currentContext, map, path, ColorToken.COLOR_BASE_BLUE_500, R.dimen.dimen_10dp, R.dimen.dimen_10dp)
        }
    }

    private fun refreshParkingPath() {
        val map = googleMap ?: return
        renderParkingPath(map, withParkingMarker(orderPageResponse?.mapData?.markers))
    }

    /**
     * Facade handling lives here now that the image card is gone: the marker itself is the entry
     * point, so the tap resolves the same `clickAction` the card used to carry.
     *
     * Returns true for a facade marker so the SDK does not also pop its own info window.
     */
    private fun onMarkerClicked(marker: Marker): Boolean {
        val markerId = marker.tag?.toString()
        tracker.trackMapMarkerClicked(markerId)
        if (markerId == ReachPickupMarkerProvider.PARKING_SPOT) return true
        val facadeData = mapMarkers.firstOrNull { it.id == markerId }
            ?.clickAction?.actionData as? FacadeImageData
            ?: return false
        handleFacadeNavigation(facadeData)
        return true
    }

    private fun startNavigationIfReady() {
        val readyNavigator = navigator ?: run {
            ZLogger.log(TAG, "startNavigationIfReady: no navigator yet")
            return
        }
        if (isWalkPhaseWithStaticPath()) {
            applyWalkPhaseWithoutRoute()
            return
        }
        val destinations = navigationDestinations()
        if (destinations.isEmpty()) {
            ZLogger.log(
                TAG,
                "startNavigationIfReady: no destinations." +
                        " pageResponse=${orderPageResponse != null}" +
                        " mapAction=${mapActionData() != null}",
            )
            return
        }
        if (isRouteRequested) {
            ZLogger.log(TAG, "startNavigationIfReady: route already requested")
            return
        }
        isRouteRequested = true
        ZLogger.log(TAG, "Requesting route with ${destinations.size} destination(s)")

        layoutDelegate.setSheetExpanded(true)
        applyPreviewCamera()

        val routingOptions = RoutingOptions().apply {
            travelMode(RoutingOptions.TravelMode.TWO_WHEELER)
            routingStrategy(navigationSdkConfig?.routingStrategy
                ?: RoutingOptions.RoutingStrategy.SHORTER)
        }
        val displayOptions = DisplayOptions().hideDestinationMarkers(true)
        readyNavigator.setDestinations(
            destinations,
            routingOptions,
            displayOptions,
        ).setOnResultListener { status ->
            navigationTracker.trackRouteStatusResult(status)
            ZLogger.log(TAG, "Route result: $status")
            when (status) {
                Navigator.RouteStatus.OK -> {
                    registerNavigationListeners()
                    applyAudioGuidancePreference()
                    readyNavigator.setSpeedAlertOptions(createSpeedAlertOptions())
                    layoutDelegate.updateEta(readyNavigator.currentTimeAndDistance)
                    applyPreviewCamera()
                    if (isOnDemandNavigationEnabled) {
                        // The rider decides when to start; the header shows Start Map.
                        layoutDelegate.setNavigationRunning(running = false)
                    } else {
                        scheduleGuidanceStart(readyNavigator)
                    }
                }
                Navigator.RouteStatus.ROUTE_CANCELED -> {
                    isRouteRequested = false
                    ZLogger.log(TAG, "Pickup route canceled")
                }
                else -> {
                    isRouteRequested = false
                    ZLogger.log(TAG, "Unable to start pickup guidance. Route status: $status")
                    fallbackToLegacyFlow("route_status_$status")
                }
            }
        }
    }


    private fun fallbackToLegacyFlow(reason: String) {
        // A swap that lands inside the preview window must not start guidance on a detached view.
        guidanceStartJob?.cancel()
        guidanceStartJob = null
        val host = activity as? ZOrderFlowActivity
        if (host == null) {
            ZLogger.log(TAG, "Fallback requested ($reason) but the host activity is gone")
            return
        }
        host.fallbackToLegacyOrderFlow(
            orderFlowScreen = OrderFlowScreen.REACH_PICKUP,
            fragmentArguments = arguments,
            reason = reason,
        )
    }

    /**
     * Ends the preview window and hands the route to the SDK. Runs in `viewLifecycleOwner`'s
     * scope, so a rider leaving the screen inside the delay cancels it rather than starting
     * guidance on a dead view.
     */
    /**
     * Start Map / exit, for on-demand navigation.
     *
     * Starting collapses the sheet and hands the camera to guidance; stopping returns the screen
     * to the preview it had before - sheet open, every marker framed - which is why the camera
     * work is split either side of [isGuidanceStarted].
     */
    private fun toggleNavigation() {
        val readyNavigator = navigator ?: return
        if (isGuidanceStarted) {
            isGuidanceStarted = false
            readyNavigator.stopGuidance()
            layoutDelegate.setNavigationRunning(running = false)
            layoutDelegate.setSheetExpanded(true)
            // Back to a fresh preview: the camera is ours again until the rider moves it.
            hasUserMovedPreviewCamera = false
            layoutDelegate.setRecenterVisible(false)
            applyPreviewCamera()
            return
        }
        if (!isRouteRequested) {
            // No route yet (page data or navigator still pending). Build it; the control comes
            // back as soon as the ETA resolves.
            startNavigationIfReady()
            return
        }
        isGuidanceStarted = true
        hasUserMovedPreviewCamera = false
        readyNavigator.startGuidance()
        layoutDelegate.setNavigationRunning(running = true)
        layoutDelegate.setSheetExpanded(false)
        followRiderLocation()
    }

    private fun scheduleGuidanceStart(readyNavigator: Navigator) {
        if (!isFragmentAlive) return
        guidanceStartJob?.cancel()
        guidanceStartJob = viewLifecycleOwner.lifecycleScope.launch {
            delay(GUIDANCE_START_DELAY_MS)
            isGuidanceStarted = true
            readyNavigator.startGuidance()
            layoutDelegate.setSheetExpanded(false)
            followRiderLocation()
        }
    }


    private fun setHeadsUpNotificationEnabled(enabled: Boolean) {
        isHeadsUpNotificationEnabled = enabled
        applyHeadsUpNotificationPreference()
    }

    private fun applyHeadsUpNotificationPreference() {
        val readyNavigator = navigator
        readyNavigator ?: return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            readyNavigator.setHeadsUpNotificationEnabled(isHeadsUpNotificationEnabled)
            return
        }
        Handler(Looper.getMainLooper()).post {
            readyNavigator.setHeadsUpNotificationEnabled(isHeadsUpNotificationEnabled)
        }
    }

    @SuppressLint("MissingPermission")
    private fun followRiderLocation() {
        val map = googleMap ?: return
        if (!layoutDelegate.checkFineAndCoarseLocationPermissionGranted(requireActivity())) return
        map.followMyLocation(GoogleMap.CameraPerspective.TILTED)
    }

    private fun detectParking(location: Location) {
        val pickupKey = activePickupOrderId() ?: return
        if (!NavPhaseStore.isWalking(pickupKey) || NavPhaseStore.isParked(pickupKey)) return
        val isWalkingPace = walkingDetector.add(
            WalkingDetector.Ping(
                latitude = location.latitude,
                longitude = location.longitude,
                timeMs = location.time,
                speedMps = location.speed.takeIf { location.hasSpeed() },
            )
        )
        if (isWalkingPace) onParkingDone(pickupKey)
    }

    private fun onParkingDone(pickupKey: String) {
        viewLifecycleOwner.lifecycleScope.launch {
            val tripRepo = ZOrderRepoProvider.getTripRepo()
            val orders = tripRepo.getTripDetails()?.orderData.orEmpty()
            val pickupUserId = orders.firstOrNull { it.id == pickupKey }?.pickupData?.userId
            val groupOrderIds = orders
                .filter { pickupUserId != null && it.pickupData?.userId == pickupUserId }
                .mapNotNull { it.id }
            (listOf(pickupKey) + groupOrderIds).distinct().forEach {
                NavPhaseStore.markParked(it)
                tripRepo.savePickupParkingDone(it)
            }
            applyWalkCard()
        }
        NavPhaseStore.markParked(pickupKey)
    }

    private fun applyWalkPhaseWithoutRoute() {
        if (isWalkPhaseApplied) return
        isWalkPhaseApplied = true
        applyWalkCard()
        applyStaticWalkSheet()
        refreshParkingPath()
    }

    private fun isWalkPhaseWithStaticPath() = NavPhaseStore.isWalking(activePickupOrderId()) && staticWalkPath() != null

    private fun applyPreviewCamera() {
        if (isGuidanceStarted) return
        // The rider moved the map; every location update used to drag it back to the marker fit.
        // Leave it alone until they ask for a re-centre.
        if (hasUserMovedPreviewCamera) return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            binding?.navigationView?.post(::applyPreviewCamera)
            return
        }

        if (isWalkPhaseWithStaticPath()) {
            followRiderLocation()
            return
        }
        fitCameraToMarkers()
    }

    private fun fitCameraToMarkers() {
        val map = googleMap ?: return
        val (visibleWidth, visibleHeight) = layoutDelegate.viewportSize() ?: return
        mapRenderer.fitToMarkers(
            map = map,
            provider = markerProvider,
            visibleWidthPx = visibleWidth,
            visibleHeightPx = visibleHeight,
            maxBoundsPaddingPx = ResourceUtils.getDimensionAsInt(R.dimen.dimen_72dp),
            fallbackZoom = DEFAULT_PICKUP_ZOOM,
            coveredHeightPx = layoutDelegate.sheetCoveredHeight(),
            extraPoints = listOfNotNull(riderLocation()),
            allowSinglePointFallback = false,
        )
    }

    private fun riderLocation(): LatLng? {
        previewRiderLocation?.let { return it }
        return LocationKit.getLatestZLocation()
            .takeIf { it.latitude != 0.0 || it.longitude != 0.0 }
            ?.let { LatLng(it.latitude, it.longitude) }
    }

    private fun walkParkingDestination(): Waypoint? {
        if (staticWalkPath() == null) return null
        val parking = withParkingMarker(orderPageResponse?.mapData?.markers).orEmpty()
            .firstOrNull { it.id == ReachPickupMarkerProvider.PARKING_SPOT } ?: return null
        return toWaypoint(parking.latitude, parking.longitude)
    }

    private fun distanceToParkingMeters(): Int? {
        val parking = withParkingMarker(orderPageResponse?.mapData?.markers).orEmpty()
            .firstOrNull { it.id == ReachPickupMarkerProvider.PARKING_SPOT } ?: return null
        return distanceFromRiderMeters(parking.latitude, parking.longitude)
    }

    private fun distanceFromRiderMeters(latitude: Double?, longitude: Double?): Int? {
        val rider = riderLocation() ?: return null
        latitude ?: return null
        longitude ?: return null
        return SphericalUtil.computeDistanceBetween(rider, LatLng(latitude, longitude)).toInt()
    }

    private fun navigationDestinations(): List<Waypoint> {
        val mapAction = mapActionData() ?: return emptyList()
        walkParkingDestination()?.let { return listOf(it) }
        val includeWaypoints = mapAction.hasEnteredWaypointGeofence.not()
        val waypoints = if (includeWaypoints) mapAction.waypoints.orEmpty() else emptyList()

        return waypoints.mapNotNull { toWaypoint(it.latitude, it.longitude, it.title) } +
                listOfNotNull(toWaypoint(mapAction.latitude, mapAction.longitude))
    }

    private fun activePickupOrderId(): String? = OrderflowUtils.getActiveInternalOrderId(
        (orderPageResponse?.pageData?.data as? ReachPickupPageData)?.sequenceDetails
    )

    private fun startWalkPhase() {
        val pickupKey = activePickupOrderId()
        pickupKey ?: return
        if (walkParkingDestination() == null) return
        if (!NavPhaseStore.markWalking(pickupKey)) {
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val tripRepo = ZOrderRepoProvider.getTripRepo()
            val orders = tripRepo.getTripDetails()?.orderData.orEmpty()
            val pickupUserId = orders.firstOrNull { it.id == pickupKey }?.pickupData?.userId
            val groupOrderIds = orders
                .filter { pickupUserId != null && it.pickupData?.userId == pickupUserId }
                .mapNotNull { it.id }
            (listOf(pickupKey) + groupOrderIds).distinct().forEach {
                NavPhaseStore.markWalking(it)
                tripRepo.savePickupWalkStarted(it)
            }
        }
        val rider = riderLocation()
        tracker.trackBikeToWalkSwitch(pickupKey, rider?.latitude, rider?.longitude, distanceToParkingMeters())
        applyWalkPhaseWithoutRoute()
        clearRemainingEta()
    }

    private fun applyStaticWalkSheet() {
        val sheetAdapter = UniversalAdapter(arrayListOf<Any>(WalkSheetVR(walkSheetInteraction)))
        sheetAdapter.setItems(
            mutableListOf(
                WalkSheetData(
                    restaurantName = null,
                    address = null,
                    orderId = null,
                    showCall = mapActionData()?.walkScreen?.callAction != null,
                    showDetails = false,
                    showOrderDetails = false,
                )
            )
        )
        walkSheetAdapter = sheetAdapter
        layoutDelegate.setAdapter(sheetAdapter, null)
        viewLifecycleOwner.lifecycleScope.launch {
            val order = ZOrderRepoProvider.getTripRepo().getTripDetails()
                ?.orderData
                ?.firstOrNull { it.pickupData?.isActive == true }
            layoutDelegate.showWalkDetails(order?.pickupData?.name, order?.pickupData?.address, order?.externalOrderId)
        }
    }

    private fun clearRemainingEta() {
        context?.let { LocalBroadcastManager.getInstance(it) }?.sendBroadcast(
            Intent().apply {
                action = REMAINING_ETA_ACTION
                putExtra(REMAINING_TIME, NO_ETA)
                putExtra(REMAINING_DISTANCE, NO_ETA)
                putExtra(ETA_CALLBACK_TIME, System.currentTimeMillis())
            }
        )
    }

    private fun applyWalkCard() {
        val walkScreen = mapActionData()?.walkScreen
        val pickupKey = activePickupOrderId()
        val subtitle = walkScreen?.subtitle.takeUnless { NavPhaseStore.isParked(pickupKey) }
        val card = context?.let { OrderFlowTopCardController(it).createCard(walkScreen?.title, subtitle) }
        layoutDelegate.setCustomTurnCard(card)
        if (subtitle == null || pickupKey == null) return
        viewLifecycleOwner.lifecycleScope.launch {
            if (ZOrderRepoProvider.getTripRepo().isPickupParkingDone(pickupKey)) {
                NavPhaseStore.markParked(pickupKey)
                applyWalkCard()
            }
        }
    }

    private fun mapActionData(): RiderMapActionData? {
        val pageData = orderPageResponse?.pageData?.data as? ReachPickupPageData ?: return null
        return pageData.sequenceDetails.orEmpty()
            .firstNotNullOfOrNull { it.actionButtons.mapActionData() }
            ?: pageData.transferOrderDetails?.actionButtons.mapActionData()
    }

    private fun toWaypoint(
        latitude: Double?,
        longitude: Double?,
        title: String? = null
    ): Waypoint? {
        if (latitude == null || longitude == null) return null
        if (latitude == 0.0 && longitude == 0.0) return null
        return Waypoint.builder()
            .setLatLng(latitude, longitude)
            .apply { title?.takeIf { it.isNotBlank() }?.let(::setTitle) }
            .build()
    }

    private fun registerNavigationListeners() {
        if (listenersRegistered) return
        listenersRegistered = true
        navigator?.addArrivalListener(arrivalListener)
        navigator?.addRemainingTimeOrDistanceChangedListener(
            navigationSdkConfig?.remainingTimeThreshold ?: REMAINING_TIME_THRESHOLD_SECONDS,
            navigationSdkConfig?.remainingDistanceThreshold ?: REMAINING_DISTANCE_THRESHOLD_METERS,
            etaListener,
        )
        navigator?.addRouteChangedListener(routeChangedListener)
    }

    private fun createSpeedAlertOptions(): SpeedAlertOptions = SpeedAlertOptions.Builder()
        .setSpeedAlertThresholdPercentage(SpeedAlertSeverity.MINOR, MINOR_SPEED_THRESHOLD_PERCENT)
        .setSpeedAlertThresholdPercentage(SpeedAlertSeverity.MAJOR, MAJOR_SPEED_THRESHOLD_PERCENT)
        .setSeverityUpgradeDurationSeconds(SPEED_ALERT_UPGRADE_SECONDS)
        .build()

    @Suppress("DEPRECATION")
    private fun applyAudioGuidancePreference() {
        val mode = if (PreferenceDbHelper.getNavSdkVoiceGuidanceEnabled()) {
            Navigator.AudioGuidance.VOICE_ALERTS_AND_GUIDANCE or
                    Navigator.AudioGuidance.BLUETOOTH_AUDIO
        } else {
            Navigator.AudioGuidance.VIBRATION
        }
        navigator?.setAudioGuidance(mode)
        layoutDelegate.updateVoiceGuidanceControl()
    }

    override fun onUnlock() {
        context?.let {
            viewLifecycleOwner.lifecycleScope.launch {
                OrderFlowModule.communicator.getBatteryApiData()?.let { batteryData ->
                    viewModel?.updateBatteryInfo(batteryData)
                }
            }
        }
        tracker.trackSwipeReachPickup(orderPageResponse?.sliderData?.clickAction)
        sliderComponent.handleSlideAction(
            orderPageResponse?.sliderData?.clickAction,
            object : RiderApiCallActionListener {
                override fun onSuccess(
                    apiCallActionData: ApiCallActionData?,
                    response: RiderAPICallActionResponse?,
                ) {
                    if (apiCallActionData?.id != SliderComponent.MARK_REACH_PICKUP) return
                    getOrderSliderView()?.resetSlider()
                    tracker.sliderReset()
                    if (response?.status?.code == 200) {
                        OrderFlowModule.communicator.runSanityChecks("swipe_reach_pickup_navigation")
                    }
                }

                override fun onFailure(apiCallActionData: ApiCallActionData?) {
                    if (apiCallActionData?.id == SliderComponent.MARK_REACH_PICKUP) {
                        getOrderSliderView()?.resetSlider()
                        tracker.sliderReset()
                    }
                }
            },
        )
    }

    override fun triggerNotifications() {
        lifecycleScope.launch {
            OrderFlowModule.communicator.deleteNotificationByFeature(
                NotificationFeatures.CUSTOMER_ADDRESS_CHANGE.value
            )
            OrderFlowModule.communicator.triggerNotifications(
                context,
                NotificationComponent.REACH_PICKUP_TRIGGER,
            )
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(VOICE_GUIDANCE_ENABLED,
            PreferenceDbHelper.getNavSdkVoiceGuidanceEnabled())
        binding?.navigationView?.onSaveInstanceState(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        binding?.navigationView?.onStart()
        setHeadsUpNotificationEnabled(false)
    }

    override fun onResume() {
        super.onResume()
        binding?.navigationView?.onResume()
        setHeadsUpNotificationEnabled(false)
    }

    override fun onPause() {
        binding?.navigationView?.onPause()
        super.onPause()
    }

    override fun onStop() {
        setHeadsUpNotificationEnabled(true)
        binding?.navigationView?.onStop()
        super.onStop()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        binding?.navigationView?.onConfigurationChanged(newConfig)
    }

    override fun onLowMemory() {
        binding?.navigationView?.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
        super.onLowMemory()
    }

    @Suppress("DEPRECATION")
    override fun onDestroyView() {
        getOrderSliderView()?.removeOnUnlockListener(this)
        // Leave navigation mode before teardown detaches the logo checked by the SDK's posted callback.
        binding?.navigationView?.isNavigationUiEnabled = false
        guidanceStartJob?.cancel()
        guidanceStartJob = null
        pathRenderer.clear()
        mapRenderer.clear()
        googleMap?.setOnMyLocationChangeListener(null)
        googleMap = null
        previewRiderLocation = null
        navigator?.apply {
            stopGuidance()
            clearDestinations()
            if (listenersRegistered) {
                removeArrivalListener(arrivalListener)
                removeRemainingTimeOrDistanceChangedListener(etaListener)
                removeRouteChangedListener(routeChangedListener)
            }
            cleanup()
        }
        listenersRegistered = false
        navigator = null
        isRouteRequested = false
        isWalkPhaseApplied = false
        isGuidanceStarted = false
        layoutDelegate.release()
        binding?.navigationView?.onDestroy()
        activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        binding = null
        super.onDestroyView()
    }
}

package com.example.navigationapidemo.pickuprepro

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.location.Location
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.WindowManager
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.navigationapidemo.R
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.Marker
import com.google.android.libraries.navigation.DisplayOptions
import com.google.android.libraries.navigation.ForceNightMode
import com.google.android.libraries.navigation.NavigationApi
import com.google.android.libraries.navigation.NavigationView
import com.google.android.libraries.navigation.Navigator
import com.google.android.libraries.navigation.RoutingOptions
import com.google.android.libraries.navigation.Waypoint
import com.google.maps.android.PolyUtil
import com.google.maps.android.SphericalUtil

private const val TAG = "PickupRepro"

class PickupReproActivity : AppCompatActivity(), OrderFlowNavigationLayoutDelegate.Callbacks {

    private lateinit var navigationView: NavigationView
    private lateinit var layoutDelegate: OrderFlowNavigationLayoutDelegate
    private val handler = Handler(Looper.getMainLooper())

    private val mapRenderer = OrderFlowNavigationMapRenderer()
    private val pathRenderer = OrderFlowPathRenderer()
    private val markerProvider = ReachPickupMarkerProvider(showParkingSpot = true)
    private val simulator = PickupSimulator()
    private val walkingDetector = WalkingDetector { from, to ->
        SphericalUtil.computeDistanceBetween(
            LatLng(from.latitude, from.longitude),
            LatLng(to.latitude, to.longitude),
        ).toFloat()
    }

    private var orderPageResponse: OrderPageResponse? = null
    private var navigator: Navigator? = null
    private var googleMap: GoogleMap? = null

    private var isRouteRequested = false
    private var isGuidanceStarted = false
    private var listenersRegistered = false
    private var isWalkPhaseApplied = false
    private var hasUserMovedPreviewCamera = false
    private var previewRiderLocation: LatLng? = null

    @SuppressLint("MissingPermission")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_pickup_repro)
        NavPhaseStore.reset()
        orderPageResponse = ReproOrder.build()
        layoutDelegate = OrderFlowNavigationLayoutDelegate(this)

        navigationView = findViewById(R.id.pickup_repro_navigation_view)
        navigationView.setLayoutDelegate(layoutDelegate)
        navigationView.onCreate(savedInstanceState)
        navigationView.apply {
            isNavigationUiEnabled = true
            setRecenterButtonEnabled(false)
            setSpeedometerEnabled(true)
            setSpeedLimitIconEnabled(true)
            setTrafficPromptsEnabled(true)
            setForceNightMode(ForceNightMode.FORCE_DAY)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(android.R.id.content)) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            layoutDelegate.setSystemBarInsets(bars.top, bars.bottom)
            insets
        }
        initializeMap()
        startNavigatorSetup()
    }

    @SuppressLint("MissingPermission")
    private fun initializeMap() {
        navigationView.getMapAsync { readyMap ->
            googleMap = readyMap
            readyMap.setOnFollowMyLocationCallback(
                object : GoogleMap.OnCameraFollowLocationCallback {
                    override fun onCameraStartedFollowingLocation() {
                        layoutDelegate.setRecenterVisible(false)
                    }

                    override fun onCameraStoppedFollowingLocation() {
                        layoutDelegate.setRecenterVisible(isGuidanceStarted || hasUserMovedPreviewCamera)
                    }
                }
            )
            readyMap.setOnCameraMoveStartedListener { reason ->
                val isUserGesturing = reason == GoogleMap.OnCameraMoveStartedListener.REASON_GESTURE
                if (isUserGesturing && !isGuidanceStarted) {
                    hasUserMovedPreviewCamera = true
                    layoutDelegate.setRecenterVisible(true)
                }
            }
            readyMap.apply {
                uiSettings.isMyLocationButtonEnabled = false
                uiSettings.isMapToolbarEnabled = false
                uiSettings.isZoomControlsEnabled = false
                uiSettings.isZoomGesturesEnabled = true
                isBuildingsEnabled = false
                setOnMarkerClickListener(::onMarkerClicked)
            }
            renderMarkers(withParkingMarker(orderPageResponse?.mapData?.markers))
            if (!isLocationPermissionGranted()) return@getMapAsync
            readyMap.setOnMyLocationChangeListener { location ->
                val liveLocation = location
                    .takeIf { it.latitude != 0.0 || it.longitude != 0.0 }
                    ?.let { LatLng(it.latitude, it.longitude) }
                    ?: return@setOnMyLocationChangeListener
                navigationView.post {
                    detectParking(location)
                    previewRiderLocation = liveLocation
                    applyPreviewCamera()
                }
            }
            readyMap.isMyLocationEnabled = true
        }
    }

    private fun startNavigatorSetup() {
        NavigationApi.getNavigator(
            this,
            object : NavigationApi.NavigatorListener {
                override fun onNavigatorReady(readyNavigator: Navigator) {
                    navigator = readyNavigator
                    startNavigationIfReady(readyNavigator)
                }

                override fun onError(errorCode: Int) {
                    Log.e(TAG, "Navigator error $errorCode")
                }
            },
        )
    }

    private fun startNavigationIfReady(readyNavigator: Navigator) {
        val destinations = navigationDestinations()
        if (destinations.isEmpty()) return
        if (isWalkPhaseWithStaticPath()) return
        if (isRouteRequested) {
            Log.i(TAG, "startNavigationIfReady: route already requested")
            return
        }
        isRouteRequested = true
        Log.i(TAG, "Requesting route with ${destinations.size} destination(s)")

        layoutDelegate.setSheetText("Pickup", "Riding to the parking spot")
        applyPreviewCamera()
        ReproOrder.parking.let { simulator.placeStart(readyNavigator, it) }

        val routingOptions = RoutingOptions().apply {
            travelMode(RoutingOptions.TravelMode.TWO_WHEELER)
        }
        val displayOptions = DisplayOptions().hideDestinationMarkers(true)
        readyNavigator.setDestinations(
            destinations,
            routingOptions,
            displayOptions,
        ).setOnResultListener { status ->
            Log.i(TAG, "Route result: $status")
            when (status) {
                Navigator.RouteStatus.OK -> {
                    registerNavigationListeners()
                    applyAudioGuidancePreference()
                    applyPreviewCamera()
                    scheduleGuidanceStart(readyNavigator)
                }
                Navigator.RouteStatus.ROUTE_CANCELED -> {
                    isRouteRequested = false
                    Log.i(TAG, "Pickup route canceled")
                }
                else -> {
                    isRouteRequested = false
                    Log.i(TAG, "Unable to start pickup guidance. Route status: $status")
                }
            }
        }
    }

    private fun scheduleGuidanceStart(readyNavigator: Navigator) {
        handler.postDelayed(
            {
                isGuidanceStarted = true
                readyNavigator.startGuidance()
                simulator.drive(readyNavigator)
                followRiderLocation()
            },
            GUIDANCE_START_DELAY_MS,
        )
    }

    private fun registerNavigationListeners() {
        if (listenersRegistered) return
        listenersRegistered = true
        navigator?.addArrivalListener(arrivalListener)
    }

    private val arrivalListener = Navigator.ArrivalListener { event ->
        Log.i(TAG, "User arrived at the pickup destination, isFinal=${event.isFinalDestination}")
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

    @Suppress("DEPRECATION")
    private fun applyAudioGuidancePreference() {
        navigator?.setAudioGuidance(Navigator.AudioGuidance.VIBRATION)
    }

    private fun staticWalkPath(): List<LatLng>? =
        orderPageResponse?.mapData?.parkingWalkPolyline
            ?.takeIf { it.isNotBlank() }
            ?.let(PolyUtil::decode)
            ?.takeIf { it.size >= 2 }

    private fun withParkingMarker(markers: List<MarkerData>?): List<MarkerData>? = markers

    private fun walkParkingDestination(): Waypoint? {
        if (staticWalkPath() == null) return null
        val parking = withParkingMarker(orderPageResponse?.mapData?.markers).orEmpty()
            .firstOrNull { it.id == ReachPickupMarkerProvider.PARKING_SPOT } ?: return null
        return toWaypoint(parking.latitude, parking.longitude)
    }

    private fun navigationDestinations(): List<Waypoint> =
        listOfNotNull(walkParkingDestination())

    private fun activePickupOrderId(): String? = orderPageResponse?.orderId

    private fun toWaypoint(latitude: Double?, longitude: Double?): Waypoint? {
        if (latitude == null || longitude == null) return null
        return Waypoint.builder().setLatLng(latitude, longitude).build()
    }

    private fun isWalkPhaseWithStaticPath() =
        NavPhaseStore.isWalking(activePickupOrderId()) && staticWalkPath() != null

    private fun startWalkPhase() {
        val pickupKey = activePickupOrderId()
        pickupKey ?: return
        if (walkParkingDestination() == null) return
        if (!NavPhaseStore.markWalking(pickupKey)) return
        applyWalkPhaseWithoutRoute()
        simulator.walk(navigator, staticWalkPath())
    }

    private fun applyWalkPhaseWithoutRoute() {
        if (isWalkPhaseApplied) return
        isWalkPhaseApplied = true
        applyWalkCard()
        applyStaticWalkSheet()
        refreshParkingPath()
        followRiderLocation()
    }

    private fun applyWalkCard() {
        val walkScreen = orderPageResponse?.walkScreen
        val pickupKey = activePickupOrderId()
        val subtitle = walkScreen?.subtitle.takeUnless { NavPhaseStore.isParked(pickupKey) }
        val card = OrderFlowTopCardController(this).createCard(walkScreen?.title, subtitle)
        layoutDelegate.setCustomTurnCard(card)
    }

    private fun applyStaticWalkSheet() {
        layoutDelegate.setSheetText(null, null)
        layoutDelegate.setCallVisible(true)
    }

    private fun refreshParkingPath() {
        val map = googleMap ?: return
        renderParkingPath(map, withParkingMarker(orderPageResponse?.mapData?.markers))
    }

    private fun renderParkingPath(map: GoogleMap, markers: List<MarkerData>?) {
        pathRenderer.clear()
        markers.orEmpty().firstOrNull { it.id == ReachPickupMarkerProvider.PARKING_SPOT } ?: return
        staticWalkPath()?.let { path ->
            pathRenderer.render(this, map, path, ReproColors.BASE_BLUE_500, PATH_WIDTH_DP, PATH_GAP_DP)
        }
    }

    private fun renderMarkers(markers: List<MarkerData>?) {
        val map = googleMap ?: return
        markerProvider.createMarkers(this, markers)
        mapRenderer.render(map, markerProvider, ::onMarkerClicked)
        renderParkingPath(map, markers)
        applyPreviewCamera()
    }

    @Suppress("UNUSED_PARAMETER")
    private fun onMarkerClicked(marker: Marker): Boolean = true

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
        Log.i(TAG, "Parking done for $pickupKey")
        NavPhaseStore.markParked(pickupKey)
        applyWalkCard()
    }

    private fun applyPreviewCamera() {
        if (isGuidanceStarted) return
        if (hasUserMovedPreviewCamera) return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            navigationView.post(::applyPreviewCamera)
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
            maxBoundsPaddingPx = MAX_BOUNDS_PADDING_PX,
            fallbackZoom = FALLBACK_ZOOM,
            coveredHeightPx = layoutDelegate.sheetCoveredHeightPx(),
            extraPoints = listOfNotNull(previewRiderLocation),
        )
    }

    @SuppressLint("MissingPermission")
    private fun followRiderLocation() {
        val map = googleMap ?: return
        if (!isLocationPermissionGranted()) return
        map.followMyLocation(GoogleMap.CameraPerspective.TILTED)
    }

    private fun isLocationPermissionGranted() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    override fun onRecenterClicked() {
        hasUserMovedPreviewCamera = false
        if (isGuidanceStarted || isWalkPhaseWithStaticPath()) followRiderLocation() else applyPreviewCamera()
    }

    override fun onCallClicked() {
        Toast.makeText(this, "Call", Toast.LENGTH_SHORT).show()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        navigationView.onSaveInstanceState(outState)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        navigationView.onTrimMemory(level)
    }

    override fun onStart() {
        super.onStart()
        navigationView.onStart()
    }

    override fun onResume() {
        super.onResume()
        navigationView.onResume()
    }

    override fun onPause() {
        navigationView.onPause()
        super.onPause()
    }

    override fun onStop() {
        navigationView.onStop()
        super.onStop()
    }

    override fun onConfigurationChanged(configuration: Configuration) {
        super.onConfigurationChanged(configuration)
        navigationView.onConfigurationChanged(configuration)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        simulator.stop()
        googleMap?.setOnMyLocationChangeListener(null)
        mapRenderer.clear()
        pathRenderer.clear()
        navigator?.apply {
            removeArrivalListener(arrivalListener)
            simulator?.unsetUserLocation()
            stopGuidance()
            clearDestinations()
        }
        navigationView.onDestroy()
        super.onDestroy()
    }

    private companion object {
        const val GUIDANCE_START_DELAY_MS = 1500L
        const val PATH_WIDTH_DP = 10
        const val PATH_GAP_DP = 10
        const val MAX_BOUNDS_PADDING_PX = 200
        const val FALLBACK_ZOOM = 16f
    }
}

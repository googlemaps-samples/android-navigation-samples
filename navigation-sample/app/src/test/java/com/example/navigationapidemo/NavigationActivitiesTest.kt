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

package com.example.navigationapidemo

import android.app.Activity.RESULT_OK
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.View
import android.view.ViewGroup.MarginLayoutParams
import android.widget.FrameLayout
import android.widget.ListView
import android.widget.ToggleButton
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import com.example.navigationapidemo.EdgeToEdgeUtil.EdgeToEdgeMarginConfig
import com.example.navigationapidemo.agentic.AgenticNavActivity
import com.example.navtesting.NavMapsRobolectricTest
import com.example.navtesting.NavShadowNavigationApi
import com.example.navtesting.NavShadowNavigationFragment
import com.example.navtesting.NavShadowNavigationView
import com.google.android.gms.maps.SupportMapFragment
import com.google.android.gms.maps.model.LatLng
import com.google.android.libraries.navigation.ListenableResultFuture
import com.google.android.libraries.navigation.NavigationApi
import com.google.android.libraries.navigation.NavigationFragment
import com.google.android.libraries.navigation.NavigationView
import com.google.android.libraries.navigation.Navigator
import com.google.android.libraries.navigation.Navigator.ArrivalListener
import com.google.android.libraries.navigation.Navigator.RouteChangedListener
import com.google.android.libraries.navigation.Navigator.RouteStatus
import com.google.android.libraries.navigation.Simulator
import com.google.android.libraries.navigation.Waypoint
import com.google.android.libraries.places.api.Places
import com.google.android.libraries.places.api.model.Place
import com.google.common.truth.Truth.assertThat
import com.google.maps.android.robolectric.powerassert.assertGeo
import com.google.maps.android.robolectric.powerassert.assertMap
import com.google.maps.android.robolectric.powerassert.isCenteredOn
import com.google.maps.android.robolectric.powerassert.meters
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/**
 * Headless JVM Robolectric unit tests for `navigation-sample` activities, application startup,
 * `PlacePickerActivity`, `InitializedNavScope`/`InitializedMapScope`, and [EdgeToEdgeUtil].
 */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
class NavigationActivitiesTest : NavMapsRobolectricTest() {

  @Before
  fun setUp() {
    NavShadowNavigationApi.reset()
  }

  @After
  fun tearDown() {
    NavShadowNavigationApi.reset()
    Places.deinitialize()
  }

  @Test
  fun edgeToEdgeUtil_appliesSystemBarInsetsSelectivelyPreservingUnconfiguredInitialMargins() {
    val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
    val firstView =
      View(activity).apply {
        layoutParams = MarginLayoutParams(100, 100).apply { setMargins(5, 6, 7, 8) }
      }
    val secondView =
      View(activity).apply {
        layoutParams = MarginLayoutParams(100, 100).apply { setMargins(1, 2, 3, 4) }
      }
    val parent =
      FrameLayout(activity).apply {
        addView(firstView)
        addView(secondView)
      }

    // Single-config overload: apply only top and left; preserve initial right=7 and bottom=8.
    EdgeToEdgeUtil.setMarginForEdgeToEdgeSupport(
      EdgeToEdgeMarginConfig(
        view = firstView,
        shouldSetTopMargin = true,
        shouldSetBottomMargin = false,
        shouldSetLeftMargin = true,
        shouldSetRightMargin = false,
      )
    )

    // List overload: apply only right and bottom; preserve initial left=1 and top=2.
    EdgeToEdgeUtil.setMarginForEdgeToEdgeSupport(
      listOf(
        EdgeToEdgeMarginConfig(
          view = secondView,
          shouldSetTopMargin = false,
          shouldSetBottomMargin = true,
          shouldSetLeftMargin = false,
          shouldSetRightMargin = true,
        )
      )
    )

    val windowInsets =
      WindowInsetsCompat.Builder()
        .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(12, 24, 36, 48))
        .build()
    ViewCompat.dispatchApplyWindowInsets(parent, windowInsets)

    val firstMlp = firstView.layoutParams as MarginLayoutParams
    assertGeo(
      firstMlp.leftMargin == 12 &&
        firstMlp.topMargin == 24 &&
        firstMlp.rightMargin == 7 &&
        firstMlp.bottomMargin == 8
    )

    val secondMlp = secondView.layoutParams as MarginLayoutParams
    assertGeo(
      secondMlp.leftMargin == 1 &&
        secondMlp.topMargin == 2 &&
        secondMlp.rightMargin == 36 &&
        secondMlp.bottomMargin == 48
    )
  }

  @Test
  fun mainActivity_populatesDemoListAndLaunchesSelectedDemoActivity() {
    val activity = Robolectric.buildActivity(MainActivity::class.java).create().start().resume().get()
    val listView = activity.findViewById<ListView>(R.id.list_view)
    assertGeo(listView.adapter.count == 4)

    val expectedActivities =
      mapOf(
        "NavViewActivity" to NavViewActivity::class.java.name,
        "NavFragmentActivity" to NavFragmentActivity::class.java.name,
        "SwappingMapAndNavActivity" to SwappingMapAndNavActivity::class.java.name,
        "AgenticNavActivity" to AgenticNavActivity::class.java.name,
      )

    for (i in 0 until listView.adapter.count) {
      val itemName = listView.adapter.getItem(i) as String
      listView.performItemClick(listView.adapter.getView(i, null, listView), i, i.toLong())
      val nextIntent = shadowOf(activity).nextStartedActivity
      assertGeo(nextIntent != null && nextIntent.component?.className == expectedActivities[itemName])
    }
  }

  @Test
  fun navViewActivity_executesPendingNavigatorActionsForwardsLifecycleAndUnregistersListeners() {
    val mockNavigator = mock(Navigator::class.java)
    NavShadowNavigationApi.configuredNavigator = mockNavigator

    val controller = Robolectric.buildActivity(NavViewActivity::class.java).create().start().resume()
    val activity = controller.get()
    ShadowLooper.idleMainLooper()

    val navView = activity.findViewById<NavigationView>(R.id.navigation_view)
    val shadowNavView = Shadow.extract<NavShadowNavigationView>(navView)
    assertGeo(
      shadowNavView.isOnCreateCalled &&
        shadowNavView.isOnStartCalled &&
        shadowNavView.isOnResumeCalled &&
        activity.navigatorScope?.navigator === mockNavigator &&
        activity.pendingNavActions.isEmpty()
    )
    verify(mockNavigator).setTaskRemovedBehavior(Navigator.TaskRemovedBehavior.QUIT_SERVICE)

    val arrivalCaptor = ArgumentCaptor.forClass(ArrivalListener::class.java)
    val routeChangedCaptor = ArgumentCaptor.forClass(RouteChangedListener::class.java)
    verify(mockNavigator).addArrivalListener(arrivalCaptor.capture())
    verify(mockNavigator).addRouteChangedListener(routeChangedCaptor.capture())

    // Verify withMapAsync executes real map actions on NavViewActivity.
    activity.moveCameraToMelbourne(null)
    ShadowLooper.idleMainLooper()
    val map = checkNotNull(shadowNavView.googleMap)
    with(map) {
      assertMap(isCenteredOn(LatLng(-37.813, 144.962), expectedZoom = 10f, tolerance = 5.meters))
    }

    controller.saveInstanceState(Bundle()).pause().stop().destroy()
    assertGeo(
      shadowNavView.isOnSaveInstanceStateCalled &&
        shadowNavView.isOnPauseCalled &&
        shadowNavView.isOnStopCalled &&
        shadowNavView.isOnDestroyCalled
    )
    verify(mockNavigator).removeArrivalListener(arrivalCaptor.value)
    verify(mockNavigator).removeRouteChangedListener(routeChangedCaptor.value)
    verify(mockNavigator).cleanup()
  }

  @Test
  fun navViewActivity_displaysExpectedErrorToastWhenNavigationApiFailsAuthorization() {
    NavShadowNavigationApi.configuredErrorCode = NavigationApi.ErrorCode.NOT_AUTHORIZED

    Robolectric.buildActivity(NavViewActivity::class.java).create().start().resume()
    ShadowLooper.idleMainLooper()

    assertThat(ShadowToast.getTextOfLatestToast())
      .contains("Your API key is invalid or not authorized")
  }

  @Test
  fun navFragmentActivity_initializesNavigationFragmentAndUnregistersListenersOnDestroy() {
    val mockNavigator = mock(Navigator::class.java)
    val mockSimulator = mock(Simulator::class.java)
    `when`(mockNavigator.simulator).thenReturn(mockSimulator)
    NavShadowNavigationApi.configuredNavigator = mockNavigator

    val controller =
      Robolectric.buildActivity(NavFragmentActivity::class.java).create().start().resume()
    val activity = controller.get()
    ShadowLooper.idleMainLooper()

    val arrivalCaptor = ArgumentCaptor.forClass(ArrivalListener::class.java)
    val routeChangedCaptor = ArgumentCaptor.forClass(RouteChangedListener::class.java)
    verify(mockNavigator).addArrivalListener(arrivalCaptor.capture())
    verify(mockNavigator).addRouteChangedListener(routeChangedCaptor.capture())

    val navFragment =
      activity.supportFragmentManager.findFragmentById(R.id.navigation_fragment)
        as NavigationFragment
    val shadowNavFragment = Shadow.extract<NavShadowNavigationFragment>(navFragment)

    // Verify NavFragmentActivity.withMapAsync executes camera movement and location toggle.
    activity.moveCameraToMelbourne(null)
    activity.findViewById<ToggleButton>(R.id.btn_set_my_location_enabled).isChecked = true
    activity.toggleSetMyLocationEnabled(null)
    ShadowLooper.idleMainLooper()
    val map = checkNotNull(shadowNavFragment.googleMap)
    with(map) {
      assertMap(isCenteredOn(LatLng(-37.813, 144.962), expectedZoom = 10f, tolerance = 5.meters))
    }
    assertGeo(map.isMyLocationEnabled)

    controller.destroy()
    verify(mockNavigator).removeArrivalListener(arrivalCaptor.value)
    verify(mockNavigator).removeRouteChangedListener(routeChangedCaptor.value)
    verify(mockSimulator).unsetUserLocation()
    verify(mockNavigator).cleanup()
  }

  @Test
  fun swappingMapAndNavActivity_swapsBetweenMapAndNavigationFragmentsAndCleansUp() {
    val mockNavigator = mock(Navigator::class.java)
    val mockSimulator = mock(Simulator::class.java)
    `when`(mockNavigator.simulator).thenReturn(mockSimulator)

    @Suppress("UNCHECKED_CAST")
    val mockPendingRoute = mock(ListenableResultFuture::class.java) as ListenableResultFuture<RouteStatus>
    doAnswer { invocation ->
        val listener =
          invocation.getArgument<ListenableResultFuture.OnResultListener<RouteStatus>>(0)
        listener.onResult(RouteStatus.OK)
        null
      }
      .`when`(mockPendingRoute)
      .setOnResultListener(any())
    `when`(mockNavigator.setDestination(any(Waypoint::class.java))).thenReturn(mockPendingRoute)
    NavShadowNavigationApi.configuredNavigator = mockNavigator

    val controller =
      Robolectric.buildActivity(SwappingMapAndNavActivity::class.java).create().start().resume()
    val activity = controller.get()
    ShadowLooper.idleMainLooper()

    val arrivalCaptor = ArgumentCaptor.forClass(ArrivalListener::class.java)
    verify(mockNavigator).addArrivalListener(arrivalCaptor.capture())

    // Starts with SupportMapFragment.
    assertGeo(activity.supportFragmentManager.findFragmentById(R.id.container) is SupportMapFragment)

    // Receiving a selected Place triggers setDestination -> RouteStatus.OK -> swaps to NavigationFragment.
    val destination =
      Place.builder()
        .setId("ChIJN1t_tDeuEmsRUsoyG83frY4")
        .setDisplayName("Google Sydney")
        .setLocation(LatLng(-33.8666, 151.1957))
        .build()
    val resultIntent = Intent().putExtra("PLACE", destination)
    ReflectionHelpers.callInstanceMethod<Unit>(
      activity,
      "onActivityResult",
      ClassParameter.from(Int::class.javaPrimitiveType, 1),
      ClassParameter.from(Int::class.javaPrimitiveType, RESULT_OK),
      ClassParameter.from(Intent::class.java, resultIntent),
    )
    ShadowLooper.idleMainLooper()

    verify(mockNavigator).startGuidance()
    assertGeo(
      activity.supportFragmentManager.findFragmentById(R.id.container) is NavigationFragment
    )

    // Stopping the trip clears destinations and swaps back to SupportMapFragment.
    activity.stopTripAndShowMapFragment(null)
    ShadowLooper.idleMainLooper()
    verify(mockNavigator).clearDestinations()
    assertGeo(activity.supportFragmentManager.findFragmentById(R.id.container) is SupportMapFragment)

    controller.destroy()
    verify(mockNavigator).removeArrivalListener(arrivalCaptor.value)
    verify(mockSimulator).unsetUserLocation()
    verify(mockNavigator).cleanup()
  }

  @Test
  fun navigationSampleApplication_skipsPlacesInitOnDefaultKeyAndInitializesOnValidKey() {
    Places.deinitialize()
    val app = ApplicationProvider.getApplicationContext<NavigationSampleApplication>()
    val packageInfo =
      app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_META_DATA)
    val appInfo = checkNotNull(packageInfo.applicationInfo)
    if (appInfo.metaData == null) {
      appInfo.metaData = Bundle()
    }

    try {
      for (placeholder in listOf("DEFAULT_API_KEY", "YOUR_API_KEY")) {
        appInfo.metaData.putString("com.google.android.geo.API_KEY", placeholder)
        shadowOf(app.packageManager).installPackage(packageInfo)
        app.onCreate()
        assertGeo(!Places.isInitialized())
      }

      appInfo.metaData.putString("com.google.android.geo.API_KEY", "AIzaSyTestUnitTestingKey123456")
      shadowOf(app.packageManager).installPackage(packageInfo)
      app.onCreate()
      assertGeo(Places.isInitialized())
    } finally {
      Places.deinitialize()
    }
  }

  @Test
  fun initializedScopes_queueAndExecutePendingNavigatorAndMapActions() {
    val mockNavigator = mock(Navigator::class.java)
    NavShadowNavigationApi.autoDeliverResult = false

    val activity = Robolectric.buildActivity(NavViewActivity::class.java).create().get()
    var executedNavigator: Navigator? = null
    val navRunnable: InitializedNavRunnable = { executedNavigator = navigator }
    activity.pendingNavActions.add(navRunnable)
    assertGeo(activity.navigatorScope == null && activity.pendingNavActions.contains(navRunnable))

    checkNotNull(NavShadowNavigationApi.lastListener).onNavigatorReady(mockNavigator)
    assertGeo(
      executedNavigator === mockNavigator &&
        activity.navigatorScope?.navigator === mockNavigator &&
        activity.pendingNavActions.isEmpty()
    )

    // Verify NavViewActivity.withMapAsync delivers the real shadowed GoogleMap asynchronously.
    val navView = activity.findViewById<NavigationView>(R.id.navigation_view)
    val shadowNavView = Shadow.extract<NavShadowNavigationView>(navView)
    activity.findViewById<ToggleButton>(R.id.btn_set_my_location_enabled).isChecked = true
    activity.toggleSetMyLocationEnabled(null)
    ShadowLooper.idleMainLooper()
    val map = checkNotNull(shadowNavView.googleMap)
    assertGeo(map.isMyLocationEnabled)
  }

  @Test
  fun placePickerActivity_handlesUninitializedAndInitializedStatesAndExtractsPlaceExtra() {
    Places.deinitialize()
    val uninitialized = Robolectric.buildActivity(PlacePickerActivity::class.java).create().get()
    assertGeo(uninitialized.isFinishing)
    assertThat(ShadowToast.getTextOfLatestToast()).contains("Places SDK is not initialized")

    val appContext = ApplicationProvider.getApplicationContext<Context>()
    try {
      Places.initializeWithNewPlacesApiEnabled(appContext, "AIzaSyTestUnitTestingKey123456")
      val initialized = Robolectric.buildActivity(PlacePickerActivity::class.java).create().get()
      assertGeo(!initialized.isFinishing && shadowOf(initialized).nextStartedActivityForResult != null)
    } finally {
      Places.deinitialize()
    }

    val expectedPlace =
      Place.builder()
        .setId("place_sydney_opera_house")
        .setDisplayName("Sydney Opera House")
        .setLocation(LatLng(-33.8568, 151.2153))
        .build()
    val extracted = PlacePickerActivity.getPlace(Intent().putExtra("PLACE", expectedPlace))
    assertGeo(
      extracted.id == "place_sydney_opera_house" &&
        extracted.displayName == "Sydney Opera House" &&
        extracted.location == LatLng(-33.8568, 151.2153)
    )
    assertThrows(IllegalArgumentException::class.java) { PlacePickerActivity.getPlace(Intent()) }
  }
}

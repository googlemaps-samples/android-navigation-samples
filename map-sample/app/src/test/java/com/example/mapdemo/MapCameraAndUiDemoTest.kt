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

package com.example.mapdemo

import android.app.Activity
import android.content.Intent
import android.os.Looper
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView
import android.widget.ToggleButton
import androidx.test.core.app.ApplicationProvider
import com.example.navtesting.NavMapsRobolectricTest
import com.example.navtesting.NavShadowSupportNavigationFragment
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.SupportMapFragment
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.PointOfInterest
import com.google.android.libraries.navigation.SupportNavigationFragment
import com.google.common.truth.Truth.assertThat
import com.google.maps.android.robolectric.cameraBearing
import com.google.maps.android.robolectric.cameraTarget
import com.google.maps.android.robolectric.cameraTilt
import com.google.maps.android.robolectric.cameraZoom
import com.google.maps.android.robolectric.findMarker
import com.google.maps.android.robolectric.markers
import com.google.maps.android.robolectric.polygons
import com.google.maps.android.robolectric.polylines
import com.google.maps.android.robolectric.shadow
import com.google.maps.android.robolectric.powerassert.assertGeo
import com.google.maps.android.robolectric.powerassert.assertMap
import com.google.maps.android.robolectric.powerassert.assertMarker
import com.google.maps.android.robolectric.powerassert.contains
import com.google.maps.android.robolectric.powerassert.hasMarker
import com.google.maps.android.robolectric.powerassert.isCenteredOn
import com.google.maps.android.robolectric.powerassert.isNear
import com.google.maps.android.robolectric.powerassert.kilometers
import com.google.maps.android.robolectric.powerassert.meters
import java.time.Duration
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast

/**
 * Headless Robolectric tests for `map-sample` launcher, camera, UI settings, events, POI click,
 * toolbar, programmatic fragment, and snapshot demos using Kotlin Power-Assert.
 */
@RunWith(RobolectricTestRunner::class)
class MapCameraAndUiDemoTest : NavMapsRobolectricTest() {

  @Test
  fun mainActivity_togglesFlavorAndLaunchesSelectedDemo() {
    val mainActivity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
    val flavorToggle = mainActivity.findViewById<ToggleButton>(R.id.view_source_toggle_btn)
    val demoListView = mainActivity.findViewById<ListView>(R.id.demoListView)
    assertGeo(!flavorToggle.isChecked && demoListView.adapter.count == DemoDetailsList.DEMOS.size)

    flavorToggle.isChecked = true
    demoListView.performItemClick(demoListView.adapter.getView(0, null, demoListView), 0, 0L)
    val launchedIntent = shadowOf(mainActivity as Activity).nextStartedActivity
    assertGeo(
      launchedIntent != null &&
        launchedIntent.component?.className == BasicMapDemoActivity::class.java.name &&
        launchedIntent.getBooleanExtra(
          ActivityIntents.EXTRA_SHOULD_USE_NAVIGATION_FLAVOR_FOR_DEMO,
          false,
        )
    )
  }

  @Test
  fun basicMapDemoActivity_addsMarkerAtOriginInBothFlavors() {
    for (useNavFlavor in listOf(false, true)) {
      val (activity, map) = launchMapDemo<BasicMapDemoActivity>(useNavFlavor)
      val fragment = activity.supportFragmentManager.findFragmentById(R.id.map)
      assertGeo(if (useNavFlavor) fragment is SupportNavigationFragment else fragment is SupportMapFragment)

      with(map) {
        assertMap(markers.size == 1 && hasMarker(title = "Marker", near = LatLng(0.0, 0.0)))
      }
      val marker = checkNotNull(map.findMarker(title = "Marker"))
      marker.assertMarker(
        marker.title == "Marker" && marker.position.isNear(LatLng(0.0, 0.0), 1.meters)
      )
    }
  }

  @Test
  fun cameraDemoActivity_movesBetweenBondiAndSydney() {
    val bondi = LatLng(-33.891614, 151.276417)
    val sydney = LatLng(-33.87365, 151.20689)
    val (activity, map) = launchMapDemo<CameraDemoActivity>(useNavFlavor = true)

    with(map) {
      assertMap(isCenteredOn(sydney, expectedZoom = 10f, tolerance = 5.meters))
    }

    activity.onGoToBondi(null)
    with(map) {
      assertMap(
        isCenteredOn(bondi, expectedZoom = 15.5f, tolerance = 5.meters) &&
          cameraBearing == 300f &&
          cameraTilt == 50f
      )
    }

    activity.onGoToSydney(null)
    with(map) {
      assertMap(
        isCenteredOn(sydney, expectedZoom = 15.5f, tolerance = 5.meters) &&
          cameraBearing == 0f &&
          cameraTilt == 25f
      )
    }
  }

  @Test
  fun cameraDemoActivity_zoomsScrollsTiltsAndTracesCameraPath() {
    val (activity, map) = launchMapDemo<CameraDemoActivity>(useNavFlavor = false)

    val zoomBefore = map.cameraZoom
    activity.onZoomIn(null)
    assertGeo(map.cameraZoom == zoomBefore + 1.0f)
    activity.onZoomOut(null)
    assertGeo(map.cameraZoom == zoomBefore)

    val targetBeforeScroll = map.cameraTarget
    activity.onScrollUp(null)
    val latAfterScrollUp = map.cameraTarget.latitude
    assertGeo(latAfterScrollUp > targetBeforeScroll.latitude)
    activity.onScrollDown(null)
    assertGeo(map.cameraTarget.latitude < latAfterScrollUp)

    val lngBeforeScrollLeft = map.cameraTarget.longitude
    activity.onScrollLeft(null)
    val lngAfterScrollLeft = map.cameraTarget.longitude
    assertGeo(lngAfterScrollLeft < lngBeforeScrollLeft)
    activity.onScrollRight(null)
    assertGeo(map.cameraTarget.longitude > lngAfterScrollLeft)

    // Verify tilt-more / tilt-less stepping and clamping at [0, 90].
    assertGeo(map.cameraTilt == 0f)
    activity.onTiltLess(null)
    assertGeo(map.cameraTilt == 0f)
    activity.onTiltMore(null)
    assertGeo(map.cameraTilt == 10f)
    repeat(10) { activity.onTiltMore(null) }
    assertGeo(map.cameraTilt == 90f)
    repeat(10) { activity.onTiltLess(null) }
    assertGeo(map.cameraTilt == 0f)

    map.shadow.simulateGestureCameraMove(
      CameraUpdateFactory.newLatLngZoom(LatLng(-33.85, 151.22), 11f)
    )
    assertGeo(map.polylines.isNotEmpty())
  }

  @Test
  fun cameraClampingDemoActivity_clampsBoundsAndZoomPreferences() {
    val adelaide = LatLng(-34.92873, 138.59995)
    val (activity, map) = launchMapDemo<CameraClampingDemoActivity>(useNavFlavor = false)

    activity.onClampToAdelaide(null)
    with(map) {
      assertMap(
        isCenteredOn(adelaide, expectedZoom = 20.0f, tolerance = 5.meters) &&
          adelaide in checkNotNull(shadow.latLngBoundsForCameraTarget)
      )
    }

    activity.onClampToPacific(null)
    assertGeo(map.cameraZoom == 4.0f && map.shadow.latLngBoundsForCameraTarget != null)

    activity.onLatLngClampReset(null)
    assertGeo(map.shadow.latLngBoundsForCameraTarget == null)

    activity.onSetMinZoomClamp(null)
    activity.onSetMaxZoomClamp(null)
    assertGeo(map.minZoomLevel == 4.0f && map.maxZoomLevel == 20.0f)

    activity.onMinMaxZoomClampReset(null)
    assertGeo(map.minZoomLevel == 2.0f && map.maxZoomLevel == 21.0f)

    map.shadow.simulateGestureCameraMove(CameraUpdateFactory.newLatLngZoom(adelaide, 12f))
    val cameraText = activity.findViewById<TextView>(R.id.camera_text).text.toString()
    assertGeo(cameraText.contains("REASON_GESTURE"))
  }

  @Test
  fun uiSettingsDemoActivity_synchronizesGestureAndControlToggles() {
    val (activity, map) = launchMapDemo<UiSettingsDemoActivity>(useNavFlavor = true)
    val uiSettings = map.uiSettings

    val zoomButtons = activity.findViewById<CheckBox>(R.id.zoom_buttons_toggle)
    val compass = activity.findViewById<CheckBox>(R.id.compass_toggle)
    val scroll = activity.findViewById<CheckBox>(R.id.scroll_toggle)
    val zoomGestures = activity.findViewById<CheckBox>(R.id.zoom_gestures_toggle)
    val tilt = activity.findViewById<CheckBox>(R.id.tilt_toggle)
    val rotate = activity.findViewById<CheckBox>(R.id.rotate_toggle)
    val scrollOnRotateOrZoom =
      activity.findViewById<CheckBox>(R.id.scroll_on_rotate_or_zoom_toggle)

    for (enabled in listOf(false, true)) {
      zoomButtons.isChecked = enabled
      activity.setZoomButtonsEnabled(zoomButtons)
      compass.isChecked = enabled
      activity.setCompassEnabled(compass)
      scroll.isChecked = enabled
      activity.setScrollGesturesEnabled(scroll)
      zoomGestures.isChecked = enabled
      activity.setZoomGesturesEnabled(zoomGestures)
      tilt.isChecked = enabled
      activity.setTiltGesturesEnabled(tilt)
      rotate.isChecked = enabled
      activity.setRotateGesturesEnabled(rotate)
      scrollOnRotateOrZoom.isChecked = enabled
      activity.setScrollGesturesEnabledDuringRotateOrZoom(scrollOnRotateOrZoom)

      assertGeo(
        uiSettings.isZoomControlsEnabled == enabled &&
          uiSettings.isCompassEnabled == enabled &&
          uiSettings.isScrollGesturesEnabled == enabled &&
          uiSettings.isZoomGesturesEnabled == enabled &&
          uiSettings.isTiltGesturesEnabled == enabled &&
          uiSettings.isRotateGesturesEnabled == enabled &&
          uiSettings.isScrollGesturesEnabledDuringRotateOrZoom == enabled
      )
    }
  }

  @Test
  fun visibleRegionDemoActivity_disablesNavCardsMovesBetweenLandmarksAndAnimatesPadding() {
    val sfo = LatLng(37.614631, -122.385153)
    val operaHouse = LatLng(-33.85704, 151.21522)
    val ausCenter = LatLng(-27.0, 133.5)
    val (activity, map) = launchMapDemo<VisibleRegionDemoActivity>(useNavFlavor = true)

    val navFragment =
      activity.supportFragmentManager.findFragmentById(R.id.map) as SupportNavigationFragment
    val shadowNav = Shadow.extract<NavShadowSupportNavigationFragment>(navFragment)
    assertGeo(!shadowNav.isHeaderEnabledState && !shadowNav.isEtaCardEnabledState)

    with(map) {
      assertMap(
        isCenteredOn(sfo, expectedZoom = 18f, tolerance = 5.meters) &&
          hasMarker(title = "Sydney Opera House", near = operaHouse) &&
          shadow.paddingLeft == 150
      )
    }

    activity.moveToOperaHouse(null)
    with(map) { assertMap(isCenteredOn(operaHouse, expectedZoom = 16f, tolerance = 5.meters)) }

    activity.moveToAUS(null)
    assertGeo(map.cameraTarget.isNear(ausCenter, 50.kilometers))

    activity.moveToSFO(null)
    with(map) { assertMap(isCenteredOn(sfo, expectedZoom = 18f, tolerance = 5.meters)) }

    val mapView = checkNotNull(navFragment.view)
    mapView.layout(0, 0, 900, 800)
    activity.setMorePadding(null)
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1200))
    assertGeo(
      map.shadow.paddingLeft == 150 &&
        map.shadow.paddingRight == 300 &&
        map.shadow.paddingBottom == 200
    )

    activity.setNoPadding(null)
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1200))
    assertGeo(
      map.shadow.paddingLeft == 150 &&
        map.shadow.paddingRight == 0 &&
        map.shadow.paddingBottom == 0
    )
  }

  @Test
  fun eventsDemoActivity_recordsMapClickAndLongClickCoordinates() {
    val (activity, map) = launchMapDemo<EventsDemoActivity>(useNavFlavor = false)
    val clickPoint = LatLng(37.422, -122.084)
    val tapText = activity.findViewById<TextView>(R.id.tap_text)

    map.shadow.clickMap(clickPoint)
    assertGeo(tapText.text.toString().contains(clickPoint.toString()))

    map.shadow.longClickMap(clickPoint)
    assertGeo(tapText.text.toString().contains("long pressed"))
  }

  @Test
  fun onPoiClickDemoActivity_centersOnSydneyAndShowsPoiToast() {
    val (_, map) = launchMapDemo<OnPoiClickDemoActivity>(useNavFlavor = true)
    with(map) {
      assertMap(isCenteredOn(LatLng(-33.87365, 151.20689), expectedZoom = 16f, tolerance = 5.meters))
    }

    val poi = PointOfInterest(LatLng(-33.87365, 151.20689), "place_id_123", "Queen Victoria Building")
    map.shadow.clickPoi(poi)
    val toastText = ShadowToast.getTextOfLatestToast()
    assertThat(toastText).contains("Queen Victoria Building")
    assertThat(toastText).contains("place_id_123")
  }

  @Test
  fun programmaticDemoActivity_attachesFragmentAndAddsMarkerInBothFlavors() {
    val (mapsActivity, mapsMap) = launchMapDemo<ProgrammaticDemoActivity>(useNavFlavor = false)
    assertGeo(
      mapsActivity.supportFragmentManager.findFragmentByTag("map") is SupportMapFragment &&
        mapsMap.markers.size == 1
    )

    val (navActivity, navMap) = launchMapDemo<ProgrammaticDemoActivity>(useNavFlavor = true)
    assertGeo(
      navActivity.supportFragmentManager.findFragmentByTag("map") is SupportNavigationFragment &&
        navMap.markers.size == 1
    )
  }

  @Test
  fun toolbarDemoActivity_addsOverlaysTogglesToolbarAndCreatesMarkerOnLongClick() {
    val (activity, map) = launchMapDemo<ToolbarDemoActivity>(useNavFlavor = false)
    with(map) {
      assertMap(markers.isEmpty() && polygons.size == 1 && polylines.size == 1)
    }

    val toolbarToggle = activity.findViewById<CheckBox>(R.id.enable_toolbar_globally)
    toolbarToggle.isChecked = true
    toolbarToggle.performClick()
    assertGeo(!toolbarToggle.isChecked && !map.uiSettings.isMapToolbarEnabled)

    toolbarToggle.performClick()
    assertGeo(toolbarToggle.isChecked && map.uiSettings.isMapToolbarEnabled)

    map.shadow.longClickMap(LatLng(-30.0, 140.0))
    assertGeo(map.markers.size == 1)
  }

  @Test
  fun snapshotDemoActivity_capturesAndClearsSnapshotBitmap() {
    val intent = Intent(ApplicationProvider.getApplicationContext(), SnapshotDemoActivity::class.java)
    val activity = Robolectric.buildActivity(SnapshotDemoActivity::class.java, intent).setup().get()
    ShadowLooper.idleMainLooper()
    val snapshotHolder = activity.findViewById<ImageView>(R.id.snapshot_holder)

    assertGeo(snapshotHolder.drawable == null)
    activity.onScreenshot(null)
    ShadowLooper.idleMainLooper()
    assertGeo(snapshotHolder.drawable != null)
    activity.onClearScreenshot(null)
    assertGeo(snapshotHolder.drawable == null)
  }
}

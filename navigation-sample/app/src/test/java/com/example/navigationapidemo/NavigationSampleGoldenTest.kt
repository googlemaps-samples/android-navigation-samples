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

import android.view.View
import com.example.navtesting.NavMapsRobolectricTest
import com.example.navtesting.NavShadowNavigationApi
import com.example.navtesting.NavShadowNavigationFragment
import com.example.navtesting.NavShadowNavigationView
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.model.LatLng
import com.google.android.libraries.navigation.NavigationFragment
import com.google.android.libraries.navigation.NavigationView
import com.google.android.libraries.navigation.Navigator
import com.google.android.libraries.navigation.Simulator
import com.google.maps.android.robolectric.powerassert.assertGeo
import com.google.maps.android.robolectric.powerassert.assertMap
import com.google.maps.android.robolectric.powerassert.isCenteredOn
import com.google.maps.android.robolectric.powerassert.meters
import com.google.maps.android.testing.golden.GoldenTileStrategy
import com.google.maps.android.testing.golden.assertMatchesGolden
import com.google.maps.android.testing.golden.enableGoldenTesting
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowLooper

/**
 * Deterministic offline golden screenshot tests for `navigation-sample` activities
 * ([NavFragmentActivity] and [NavViewActivity]) using `com.google.maps.android:maps-testing-golden`
 * against committed baselines under `src/test/resources/goldens/`.
 */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
class NavigationSampleGoldenTest : NavMapsRobolectricTest() {

  private fun configureMockNavigator() {
    val mockNavigator = mock(Navigator::class.java)
    `when`(mockNavigator.simulator).thenReturn(mock(Simulator::class.java))
    NavShadowNavigationApi.configuredNavigator = mockNavigator
  }

  @Test
  fun navFragmentActivity_melbourneCameraViewMatchesCommittedGoldenBaseline() = runTest {
    configureMockNavigator()
    val controller =
      Robolectric.buildActivity(NavFragmentActivity::class.java).create().start().resume()
    try {
      val activity = controller.get()
      ShadowLooper.idleMainLooper()

      val navFragment =
        activity.supportFragmentManager.findFragmentById(R.id.navigation_fragment)
          as NavigationFragment
      val shadowNavFragment = Shadow.extract<NavShadowNavigationFragment>(navFragment)
      val mapView = checkNotNull(shadowNavFragment.mapView)
      mapView.measure(
        View.MeasureSpec.makeMeasureSpec(256, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(256, View.MeasureSpec.EXACTLY),
      )
      mapView.layout(0, 0, 256, 256)

      var readyMap: GoogleMap? = null
      mapView.getMapAsync { readyMap = it }
      ShadowLooper.idleMainLooper()
      val map = checkNotNull(readyMap)

      val melbourne = LatLng(-37.813, 144.962)
      assertGeo(!map.isCenteredOn(melbourne, tolerance = 500.meters))

      map.enableGoldenTesting(strategy = GoldenTileStrategy.SolidColorHash())
      activity.moveCameraToMelbourne(null)
      ShadowLooper.idleMainLooper()

      map.assertMap(
        map.isCenteredOn(melbourne, tolerance = 500.meters) && map.cameraPosition.zoom == 10f
      )

      map.assertMatchesGolden(
        goldenFile = File("src/test/resources/goldens/nav_fragment_melbourne_grid.png"),
        maxDiffPercentage = 0.0,
        message =
          "NavFragmentActivity Melbourne camera view must match committed golden baseline PNG",
      )
    } finally {
      controller.pause().stop().destroy()
    }
  }

  @Test
  fun navViewActivity_melbourneCameraViewMatchesCommittedGoldenBaseline() = runTest {
    configureMockNavigator()
    val controller =
      Robolectric.buildActivity(NavViewActivity::class.java).create().start().resume()
    try {
      val activity = controller.get()
      ShadowLooper.idleMainLooper()

      val navView = activity.findViewById<NavigationView>(R.id.navigation_view)
      val shadowNavView = Shadow.extract<NavShadowNavigationView>(navView)
      val mapView = checkNotNull(shadowNavView.mapView)
      mapView.measure(
        View.MeasureSpec.makeMeasureSpec(256, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(256, View.MeasureSpec.EXACTLY),
      )
      mapView.layout(0, 0, 256, 256)

      val map = checkNotNull(shadowNavView.googleMap)
      val melbourne = LatLng(-37.813, 144.962)
      assertGeo(!map.isCenteredOn(melbourne, tolerance = 500.meters))

      map.enableGoldenTesting(strategy = GoldenTileStrategy.SolidColorHash())
      activity.moveCameraToMelbourne(null)
      ShadowLooper.idleMainLooper()

      map.assertMap(
        map.isCenteredOn(melbourne, tolerance = 500.meters) && map.cameraPosition.zoom == 10f
      )

      map.assertMatchesGolden(
        goldenFile = File("src/test/resources/goldens/nav_view_melbourne.png"),
        maxDiffPercentage = 0.0,
        message = "NavViewActivity Melbourne camera view must match committed golden baseline PNG",
      )
    } finally {
      controller.pause().stop().destroy()
    }
  }
}

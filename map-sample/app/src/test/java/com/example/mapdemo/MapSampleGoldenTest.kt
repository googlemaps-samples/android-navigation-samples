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

import android.content.Intent
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.test.core.app.ApplicationProvider
import com.example.navtesting.NavDelegateReflection
import com.example.navtesting.NavMapsRobolectricTest
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.SupportMapFragment
import com.google.android.gms.maps.model.LatLng
import com.google.android.libraries.navigation.SupportNavigationFragment
import com.google.maps.android.robolectric.polygons
import com.google.maps.android.robolectric.powerassert.assertGeo
import com.google.maps.android.robolectric.powerassert.hasOverlayPixelAt
import com.google.maps.android.testing.golden.GoldenTileStrategy
import com.google.maps.android.testing.golden.assertMatchesGolden
import com.google.maps.android.testing.golden.enableGoldenTesting
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController

/**
 * Deterministic offline golden screenshot tests for `map-sample` demo activities using
 * `com.google.maps.android:maps-testing-golden` (`enableGoldenTesting`, `assertMatchesGolden`) and
 * committed `.png` baseline images under `src/test/resources/goldens/`.
 *
 * Sits above fast unit/Robolectric tests in the testing pyramid to verify pixel-deterministic
 * rendering of actual sample activities ([CircleDemoActivity], [PolygonDemoActivity], and
 * [TileCoordinateDemoActivity]). Pass `-Dmaps.golden.record=true` to record or update baselines.
 */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
class MapSampleGoldenTest : NavMapsRobolectricTest() {

  private inline fun <reified T : AppCompatActivity> withSizedMapActivity(
    useNavFlavor: Boolean = false,
    block: (T, GoogleMap) -> Unit,
  ) {
    val intent =
      Intent(ApplicationProvider.getApplicationContext(), T::class.java).apply {
        putExtra(ActivityIntents.EXTRA_SHOULD_USE_NAVIGATION_FLAVOR_FOR_DEMO, useNavFlavor)
      }
    val controller: ActivityController<T> = Robolectric.buildActivity(T::class.java, intent).setup()
    try {
      val activity = controller.get()
      val fragment = activity.supportFragmentManager.findFragmentById(R.id.map)
      val fragmentView =
        when (fragment) {
          is SupportNavigationFragment -> checkNotNull(fragment.view)
          is SupportMapFragment -> checkNotNull(fragment.view)
          else -> error("Unexpected map fragment type: $fragment")
        }
      fragmentView.measure(
        View.MeasureSpec.makeMeasureSpec(256, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(256, View.MeasureSpec.EXACTLY),
      )
      fragmentView.layout(0, 0, 256, 256)
      val map = NavDelegateReflection.extractActivityMap(fragment)
      block(activity, map)
    } finally {
      controller.pause().stop().destroy()
    }
  }

  @Test
  fun circleDemoActivity_rendersSydneyDraggableCircleMatchingCommittedGolden() = runTest {
    val sydney = LatLng(-33.87365, 151.20689)
    withSizedMapActivity<CircleDemoActivity>(useNavFlavor = false) { _, map ->
      map.enableGoldenTesting(strategy = GoldenTileStrategy.SolidColorHash())

      assertGeo(map.hasOverlayPixelAt(sydney))

      map.assertMatchesGolden(
        goldenFile = File("src/test/resources/goldens/circle_demo_sydney.png"),
        maxDiffPercentage = 0.0,
        message = "CircleDemoActivity rendered map must match committed golden baseline PNG",
      )
    }
  }

  @Test
  fun circleDemoActivity_navigationFlavorMatchesMapsFlavorGolden() = runTest {
    val sydney = LatLng(-33.87365, 151.20689)
    withSizedMapActivity<CircleDemoActivity>(useNavFlavor = true) { _, map ->
      map.enableGoldenTesting(strategy = GoldenTileStrategy.SolidColorHash())

      assertGeo(map.hasOverlayPixelAt(sydney))

      map.assertMatchesGolden(
        goldenFile = File("src/test/resources/goldens/circle_demo_sydney.png"),
        maxDiffPercentage = 0.0,
        message = "CircleDemoActivity Navigation flavor must match Maps flavor golden PNG",
      )
    }
  }

  @Test
  fun polygonDemoActivity_rendersAustralianPolygonsMatchingCommittedGolden() = runTest {
    withSizedMapActivity<PolygonDemoActivity> { _, map ->
      map.enableGoldenTesting(strategy = GoldenTileStrategy.SolidColorHash())
      // Zoom into Australia so all 4 polygons and holes render clearly above sub-pixel scale.
      map.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(-25.0, 134.0), 3.5f))

      assertGeo(map.polygons.size == 4)
      assertGeo(map.polygons.any { it.holes.isNotEmpty() })

      map.assertMatchesGolden(
        goldenFile = File("src/test/resources/goldens/polygon_demo_australia.png"),
        maxDiffPercentage = 0.0,
        message = "PolygonDemoActivity rendered map must match committed golden baseline PNG",
      )
    }
  }

  @Test
  fun tileCoordinateDemoActivity_rendersCustomTileOverlayMatchingCommittedGolden() = runTest {
    withSizedMapActivity<TileCoordinateDemoActivity> { _, map ->
      // Zoom to level 2 so multiple (x, y) coordinate tiles are rendered across the viewport.
      map.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(0.0, 0.0), 2f))

      map.assertMatchesGolden(
        goldenFile = File("src/test/resources/goldens/tile_coordinate_demo.png"),
        // Allow 0.5% tolerance for cross-OS Skia/FreeType anti-aliased text in TileCoordsTileProvider.
        maxDiffPercentage = 0.005,
        message = "TileCoordinateDemoActivity custom tile overlay must match committed golden PNG",
      )
    }
  }
}

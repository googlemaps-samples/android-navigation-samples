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

import android.graphics.Color
import android.os.Looper
import android.widget.CheckBox
import android.widget.EditText
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.TextView
import com.example.navtesting.NavMapsRobolectricTest
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.StyleSpan
import com.google.maps.android.robolectric.circles
import com.google.maps.android.robolectric.groundOverlays
import com.google.maps.android.robolectric.markers
import com.google.maps.android.robolectric.polygons
import com.google.maps.android.robolectric.polylines
import com.google.maps.android.robolectric.shadow
import com.google.maps.android.robolectric.tileOverlays
import com.google.maps.android.robolectric.powerassert.assertGeo
import com.google.maps.android.robolectric.powerassert.assertMap
import com.google.maps.android.robolectric.powerassert.connects
import com.google.maps.android.robolectric.powerassert.contains
import com.google.maps.android.robolectric.powerassert.hasVertexNear
import com.google.maps.android.robolectric.powerassert.isCenteredOn
import com.google.maps.android.robolectric.powerassert.isNear
import com.google.maps.android.robolectric.powerassert.meters
import java.time.Duration
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * Headless Robolectric tests for `map-sample` vector and raster overlay demos (circles, polygons,
 * polylines, tile overlays, and z-index management) using Kotlin Power-Assert.
 */
@RunWith(RobolectricTestRunner::class)
class MapOverlaysDemoTest : NavMapsRobolectricTest() {

  @Test
  fun circleDemoActivity_createsDraggableCircleAndHandlesStyleAndDrag() {
    val sydney = LatLng(-33.87365, 151.20689)
    val (activity, map) = launchMapDemo<CircleDemoActivity>(useNavFlavor = true)

    with(map) {
      assertMap(
        circles.size == 1 &&
          markers.size == 2 &&
          polylines.size == 1 &&
          isCenteredOn(sydney, expectedZoom = 4.0f, tolerance = 5.meters)
      )
    }

    val circle = map.circles.first()
    assertGeo(circle.center.isNear(sydney, 5.meters) && circle.radius == 1_000_000.0 && sydney in circle)

    val widthSeekBar = activity.findViewById<SeekBar>(R.id.widthSeekBar)
    widthSeekBar.progress = 35
    activity.onProgressChanged(widthSeekBar, 35, true)
    assertGeo(circle.strokeWidth == 35f)

    // Clickability starts false: clicking the circle must not mutate its stroke color.
    val clickCheckbox = activity.findViewById<CheckBox>(R.id.toggleClickability)
    clickCheckbox.isChecked = false
    activity.toggleClickability(clickCheckbox)
    val colorWhileUnclickable = circle.strokeColor
    map.shadow.clickCircle(circle)
    assertGeo(!circle.isClickable && circle.strokeColor == colorWhileUnclickable)

    // Enabling clickability allows clicks to flip the RGB stroke color.
    clickCheckbox.isChecked = true
    activity.toggleClickability(clickCheckbox)
    val colorBeforeClick = circle.strokeColor
    map.shadow.clickCircle(circle)
    assertGeo(circle.isClickable && circle.strokeColor == (colorBeforeClick xor 0x00ffffff))

    val centerMarker = map.markers.first { it.position.isNear(sydney, 5.meters) }
    val radiusMarker = map.markers.first { it != centerMarker }
    val newCenter = LatLng(-30.0, 150.0)
    map.shadow.dragMarkerEnd(centerMarker, newCenter)
    assertGeo(circle.center.isNear(newCenter, 5.meters))

    // Dragging the radius handle resizes the circle's radius.
    val radiusBeforeResize = circle.radius
    val newRadiusHandle = LatLng(-30.0, 155.0)
    map.shadow.dragMarkerEnd(radiusMarker, newRadiusHandle)
    assertGeo(circle.radius != radiusBeforeResize && circle.radius > 400_000.0 && circle.radius < 600_000.0)

    map.shadow.longClickMap(LatLng(-25.0, 135.0))
    assertGeo(map.circles.size == 2)
  }

  @Test
  fun dayNightCircleDemoActivity_rotatesTerminatorAndStopsAfterDestroy() {
    val handle = buildMapDemoController<DayNightCircleDemoActivity>(useNavFlavor = false)
    val map = handle.map
    assertGeo(map.circles.size == 1)

    val terminatorCircle = map.circles.first()
    val initialLongitude = terminatorCircle.center.longitude
    assertGeo(terminatorCircle.radius > 10_000_000.0 && initialLongitude > 0.0)

    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
    val longitudeAfterAnimation = terminatorCircle.center.longitude
    assertGeo(longitudeAfterAnimation > initialLongitude)

    handle.controller.pause().stop().destroy()
    // Drain any single frame queued right before onDestroy(); no further frames should be posted.
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
    val longitudeAfterDestroy = terminatorCircle.center.longitude
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
    assertGeo(terminatorCircle.center.longitude == longitudeAfterDestroy)
  }

  @Test
  fun polygonDemoActivity_addsFourPolygonsAndFlipsStrokeOnClick() {
    val sydney = LatLng(-33.87365, 151.20689)
    val (activity, map) = launchMapDemo<PolygonDemoActivity>(useNavFlavor = false)

    with(map) {
      assertMap(polygons.size == 4 && isCenteredOn(sydney, tolerance = 5.meters))
    }

    val northwestPolygon = map.polygons[0]
    val southeastPolygon = map.polygons[1]
    val worldWrappedPolygon = map.polygons[3]
    assertGeo(
      northwestPolygon.holes.size == 2 &&
        northwestPolygon.fillColor == Color.CYAN &&
        northwestPolygon.strokeColor == Color.BLUE &&
        northwestPolygon.isClickable &&
        northwestPolygon.hasVertexNear(LatLng(-25.0, 125.0), 10.meters)
    )
    assertGeo(
      southeastPolygon.strokeColor == Color.RED &&
        !southeastPolygon.isClickable &&
        worldWrappedPolygon.points.size == 24 &&
        worldWrappedPolygon.strokeColor == Color.CYAN &&
        !worldWrappedPolygon.isClickable
    )

    val originalStroke = northwestPolygon.strokeColor
    map.shadow.clickPolygon(northwestPolygon)
    assertGeo(northwestPolygon.strokeColor == (originalStroke xor 0x00ffffff))

    val radioGroup = activity.findViewById<RadioGroup>(R.id.polygon_radio)
    radioGroup.check(R.id.polygon_radio_southeast)
    assertGeo(radioGroup.checkedRadioButtonId == R.id.polygon_radio_southeast)
    val southeastOriginalStroke = southeastPolygon.strokeColor
    map.shadow.clickPolygon(southeastPolygon)
    assertGeo(southeastPolygon.strokeColor == southeastOriginalStroke)
    southeastPolygon.isClickable = true
    map.shadow.clickPolygon(southeastPolygon)
    assertGeo(southeastPolygon.strokeColor == (southeastOriginalStroke xor 0x00ffffff))

    radioGroup.check(R.id.polygon_radio_world_wrapped)
    assertGeo(radioGroup.checkedRadioButtonId == R.id.polygon_radio_world_wrapped)
    val worldOriginalStroke = worldWrappedPolygon.strokeColor
    worldWrappedPolygon.isClickable = true
    map.shadow.clickPolygon(worldWrappedPolygon)
    assertGeo(worldWrappedPolygon.strokeColor == (worldOriginalStroke xor 0x00ffffff))
  }

  @Test
  fun polylineDemoActivity_addsFourPolylinesFlipsColorAndClearsSpansOnClick() {
    val perth = LatLng(-31.95285, 115.85734)
    val melbourne = LatLng(-37.81319, 144.96298)
    val london = LatLng(51.471547, -0.460052)
    val (_, map) = launchMapDemo<PolylineDemoActivity>(useNavFlavor = true)

    with(map) { assertMap(polylines.size == 4) }

    val australiaPolyline = map.polylines[0]
    val worldPolyline = map.polylines[1]
    assertGeo(
      australiaPolyline.connects(perth, melbourne, tolerance = 5.meters) &&
        australiaPolyline.color == Color.MAGENTA &&
        australiaPolyline.zIndex == 1.0f &&
        worldPolyline.points.size == 5 &&
        worldPolyline.connects(london, london, tolerance = 5.meters) &&
        worldPolyline.isGeodesic &&
        worldPolyline.isClickable
    )

    worldPolyline.spans = listOf(StyleSpan(Color.RED))
    assertGeo(worldPolyline.spans.size == 1)

    val initialColor = worldPolyline.color
    map.shadow.clickPolyline(worldPolyline)
    assertGeo(worldPolyline.color == (initialColor xor 0x00ffffff) && worldPolyline.spans.isEmpty())
  }

  @Test
  fun tileOverlayDemoActivity_configuresMoonTilesFadeInAndTransparency() {
    val (activity, map) = launchMapDemo<TileOverlayDemoActivity>(useNavFlavor = false)
    with(map) { assertMap(mapType == GoogleMap.MAP_TYPE_NONE && tileOverlays.size == 1) }

    val moonOverlay = map.tileOverlays.first()
    val fadeInBox = activity.findViewById<CheckBox>(R.id.fade_in_toggle)
    assertGeo(fadeInBox != null && fadeInBox.isChecked)

    fadeInBox.isChecked = false
    activity.setFadeIn(fadeInBox)
    assertGeo(!moonOverlay.fadeIn)

    fadeInBox.isChecked = true
    activity.setFadeIn(fadeInBox)
    val transparencyBar = activity.findViewById<SeekBar>(R.id.transparencySeekBar)
    activity.onProgressChanged(transparencyBar, 50, true)
    assertGeo(moonOverlay.fadeIn && moonOverlay.transparency == 0.5f)
    activity.clearCache(null)
  }

  @Test
  fun tileOverlayOnStyledMapDemoActivity_appliesStyleAndMoonOverlayControls() {
    val (activity, map) = launchMapDemo<TileOverlayOnStyledMapDemoActivity>(useNavFlavor = true)
    assertGeo(map.shadow.mapStyle != null && map.tileOverlays.size == 1)

    val moonOverlay = map.tileOverlays.first()
    val transparencySeek = activity.findViewById<SeekBar>(R.id.transparencySeekBar)
    activity.onProgressChanged(transparencySeek, 40, true)
    val fadeCheck = activity.findViewById<CheckBox>(R.id.fade_in_toggle)
    assertGeo(fadeCheck != null)
    fadeCheck.isChecked = false
    activity.setFadeIn(fadeCheck)
    assertGeo(moonOverlay.transparency == 0.4f && !moonOverlay.fadeIn)
    activity.clearCache(null)
  }

  @Test
  fun zIndexDemoActivity_updatesZIndexVisibilityClickabilityRadioOptionsAndTapLog() {
    val (activity, map) = launchMapDemo<ZIndexDemoActivity>(useNavFlavor = false)
    with(map) {
      assertMap(tileOverlays.size == 2 && circles.size == 1 && groundOverlays.size == 1)
      assertMap(markers.size == 2 && polygons.size == 1 && polylines.size == 1)
    }

    val radioGroup = activity.findViewById<RadioGroup>(R.id.object_radio_group)
    val zIndexPicker = activity.findViewById<EditText>(R.id.z_index_picker)
    val visibilityBox = activity.findViewById<CheckBox>(R.id.visibility_box)
    val clickabilityBox = activity.findViewById<CheckBox>(R.id.clickability_box)
    val tapLog = activity.findViewById<TextView>(R.id.tap_log)

    zIndexPicker.setText("42.5")
    activity.onEditorAction(zIndexPicker, 0, null)
    assertGeo(map.circles.first().zIndex == 42.5f)

    zIndexPicker.setText("not-a-float")
    activity.onEditorAction(zIndexPicker, 0, null)
    assertGeo(tapLog.text.toString().contains("invalid float"))

    visibilityBox.isChecked = false
    activity.onVisibilityCheckboxClicked(visibilityBox)
    clickabilityBox.isChecked = false
    activity.onClickabilityCheckboxClicked(clickabilityBox)
    assertGeo(!map.circles.first().isVisible && !map.circles.first().isClickable)

    // Re-enable circle visibility & clickability so shadow click dispatch invokes listener.
    visibilityBox.isChecked = true
    activity.onVisibilityCheckboxClicked(visibilityBox)
    clickabilityBox.isChecked = true
    activity.onClickabilityCheckboxClicked(clickabilityBox)

    // Selecting a Marker radio option disables clickabilityBox (markers follow visibility).
    val markerBlueRadioId = radioGroup.getChildAt(2).id
    radioGroup.check(markerBlueRadioId)
    assertGeo(!clickabilityBox.isEnabled && clickabilityBox.isChecked)
    zIndexPicker.setText("11.0")
    activity.onEditorAction(zIndexPicker, 0, null)
    assertGeo(map.markers.first().zIndex == 11.0f)

    // Selecting a TileOverlay radio option disables and unchecks clickabilityBox.
    val tileOverlayCoordsRadioId = radioGroup.getChildAt(6).id
    radioGroup.check(tileOverlayCoordsRadioId)
    assertGeo(!clickabilityBox.isEnabled && !clickabilityBox.isChecked)
    zIndexPicker.setText("3.5")
    activity.onEditorAction(zIndexPicker, 0, null)
    assertGeo(map.tileOverlays.any { it.zIndex == 3.5f })

    map.shadow.clickCircle(map.circles.first())
    map.shadow.clickGroundOverlay(map.groundOverlays.first())
    map.shadow.clickMarker(map.markers.first())
    map.shadow.clickPolygon(map.polygons.first())
    map.shadow.clickPolyline(map.polylines.first())
    val logContent = tapLog.text.toString()
    assertGeo(
      logContent.contains("Circle was clicked") &&
        logContent.contains("GroundOverlay was clicked") &&
        logContent.contains("Marker was clicked") &&
        logContent.contains("Polygon was clicked") &&
        logContent.contains("Polyline was clicked")
    )
  }
}

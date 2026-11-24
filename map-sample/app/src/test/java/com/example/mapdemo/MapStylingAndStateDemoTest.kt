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

import android.os.Bundle
import android.widget.CheckBox
import android.widget.Spinner
import com.example.navtesting.NavMapsRobolectricTest
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.model.LatLng
import com.google.maps.android.robolectric.markers
import com.google.maps.android.robolectric.shadow
import com.google.maps.android.robolectric.powerassert.assertGeo
import com.google.maps.android.robolectric.powerassert.assertMap
import com.google.maps.android.robolectric.powerassert.hasMarker
import com.google.maps.android.robolectric.powerassert.isCenteredOn
import com.google.maps.android.robolectric.powerassert.isNear
import com.google.maps.android.robolectric.powerassert.meters
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Headless Robolectric tests for `map-sample` styling, background color, layers, and saved-state
 * demos using Kotlin Power-Assert.
 */
@RunWith(RobolectricTestRunner::class)
class MapStylingAndStateDemoTest : NavMapsRobolectricTest() {

  @Test
  fun backgroundColorCustomizationDemoActivity_togglesMapTypeBetweenNoneAndNormal() {
    for (useNavFlavor in listOf(false, true)) {
      val (activity, map) = launchMapDemo<BackgroundColorCustomizationDemoActivity>(useNavFlavor)
      val checkbox = activity.findViewById<CheckBox>(R.id.map_type_toggle)

      with(map) {
        assertMap(
          mapType == GoogleMap.MAP_TYPE_NONE &&
            !checkbox.isChecked &&
            hasMarker(title = "Marker", near = LatLng(0.0, 0.0))
        )
      }

      checkbox.isChecked = true
      assertGeo(map.mapType == GoogleMap.MAP_TYPE_NORMAL)

      checkbox.isChecked = false
      assertGeo(map.mapType == GoogleMap.MAP_TYPE_NONE)
    }
  }

  @Test
  fun layersDemoActivity_togglesLayersAndRestoresSavedInstanceState() {
    val handle = buildMapDemoController<LayersDemoActivity>(useNavFlavor = true)
    val activity = handle.activity
    val map = handle.map

    val trafficBox = activity.findViewById<CheckBox>(R.id.traffic)
    val buildingsBox = activity.findViewById<CheckBox>(R.id.buildings)
    val styledBox = activity.findViewById<CheckBox>(R.id.styled_map)

    assertGeo(!map.isTrafficEnabled && map.isBuildingsEnabled && map.shadow.mapStyle == null)

    trafficBox.isChecked = true
    activity.onTrafficToggled(trafficBox)
    // buildingsBox starts checked (true); toggle to false to exercise state mutation.
    buildingsBox.isChecked = false
    activity.onBuildingsToggled(buildingsBox)
    styledBox.isChecked = true
    activity.onStyleMapToggled(styledBox)
    assertGeo(map.isTrafficEnabled && !map.isBuildingsEnabled && map.shadow.mapStyle != null)

    // Untoggling styledBox must clear the custom map style back to null.
    styledBox.isChecked = false
    activity.onStyleMapToggled(styledBox)
    assertGeo(map.shadow.mapStyle == null)

    styledBox.isChecked = true
    activity.onStyleMapToggled(styledBox)

    val savedState = Bundle()
    handle.controller.saveInstanceState(savedState)
    assertGeo(
      savedState.getBoolean("traffic") &&
        !savedState.getBoolean("building") &&
        savedState.getBoolean("style_map")
    )

    // Recreate the activity from savedState and verify both checkboxes and map flags restore.
    val restoredHandle =
      buildMapDemoController<LayersDemoActivity>(
        useNavFlavor = true,
        savedInstanceState = savedState,
      )
    val restoredActivity = restoredHandle.activity
    val restoredMap = restoredHandle.map
    assertGeo(
      restoredActivity.findViewById<CheckBox>(R.id.traffic).isChecked &&
        !restoredActivity.findViewById<CheckBox>(R.id.buildings).isChecked &&
        restoredActivity.findViewById<CheckBox>(R.id.styled_map).isChecked &&
        restoredMap.isTrafficEnabled &&
        !restoredMap.isBuildingsEnabled &&
        restoredMap.shadow.mapStyle != null
    )
  }

  @Test
  fun mapStylingDemoActivity_switchesRawStylesAndMovesCamera() {
    val (activity, map) = launchMapDemo<MapStylingDemoActivity>(useNavFlavor = false)
    val initialStyleJson = extractMapStyleJson(map.shadow.mapStyle)
    assertGeo(initialStyleJson != null && initialStyleJson.isNotBlank())

    activity.showAdelaide(null)
    with(map) {
      assertMap(isCenteredOn(LatLng(-34.92873, 138.59995), expectedZoom = 10f, tolerance = 5.meters))
    }

    activity.showAustralia(null)
    with(map) { assertMap(isCenteredOn(LatLng(-26.0, 134.0), expectedZoom = 4f, tolerance = 5.meters)) }

    activity.showSouthChinaSea(null)
    with(map) {
      assertMap(isCenteredOn(LatLng(13.870237, 111.470760), expectedZoom = 4f, tolerance = 5.meters))
    }

    activity.setMapStyleTextOutline(null)
    val textOutlineStyleJson = extractMapStyleJson(map.shadow.mapStyle)
    assertGeo(
      textOutlineStyleJson != null &&
        textOutlineStyleJson.isNotBlank() &&
        textOutlineStyleJson != initialStyleJson
    )

    activity.setMapStyleNoStyle(null)
    assertGeo(map.shadow.mapStyle == null)
  }

  @Test
  fun topStylesDemoActivity_appliesSelectedStyleResetsToNoStyleAndTogglesTraffic() {
    val (activity, map) = launchMapDemo<TopStylesDemoActivity>(useNavFlavor = false)
    val stylesSpinner = activity.findViewById<Spinner>(R.id.styles_spinner)

    stylesSpinner.setSelection(1)
    activity.onItemSelected(stylesSpinner, null, 1, 1L)
    assertGeo(map.shadow.mapStyle != null)

    // Selecting "No style" (index 0) resets mapStyle back to null.
    stylesSpinner.setSelection(0)
    activity.onItemSelected(stylesSpinner, null, 0, 0L)
    assertGeo(map.shadow.mapStyle == null)

    val trafficBox = activity.findViewById<CheckBox>(R.id.traffic)
    trafficBox.isChecked = true
    activity.onTrafficToggled(trafficBox)
    assertGeo(map.isTrafficEnabled)
  }

  @Suppress("DEPRECATION")
  @Test
  fun saveStateDemoActivity_persistsAndRestoresMarkerPositionAndHueInBothFlavors() {
    val paris = LatLng(48.858179, 2.294576)
    val draggedPos = LatLng(48.860, 2.300)

    for (useNavFlavor in listOf(false, true)) {
      val handle = buildMapDemoController<SaveStateDemoActivity>(useNavFlavor)
      val activity = handle.activity
      val map = handle.map
      val fragment = checkNotNull(activity.supportFragmentManager.findFragmentById(R.id.map))
      assertGeo(
        if (useNavFlavor) fragment is SaveStateDemoActivity.SaveStateNavFragment
        else fragment is SaveStateDemoActivity.SaveStateMapFragment
      )
      with(map) { assertMap(markers.size == 1 && isCenteredOn(paris, tolerance = 5.meters)) }

      val saveMarker = map.markers.first()
      map.shadow.dragMarkerEnd(saveMarker, draggedPos)
      assertGeo(map.shadow.clickMarker(saveMarker))

      val fragmentBeforeSave = Bundle()
      fragment.onSaveInstanceState(fragmentBeforeSave)
      val expectedHue =
        checkNotNull(fragmentBeforeSave.getParcelable<SaveStateDemoActivity.MarkerInfo>("markerInfo"))
          .hue

      val savedState = Bundle()
      handle.controller.saveInstanceState(savedState)

      // Recreate activity from savedState and verify marker position & hue were restored.
      val restoredHandle =
        buildMapDemoController<SaveStateDemoActivity>(
          useNavFlavor = useNavFlavor,
          savedInstanceState = savedState,
        )
      val restoredMap = restoredHandle.map
      val restoredFragment =
        checkNotNull(restoredHandle.activity.supportFragmentManager.findFragmentById(R.id.map))
      assertGeo(
        restoredMap.markers.size == 1 &&
          restoredMap.markers.first().position.isNear(draggedPos, 1.meters)
      )

      val restoredBundle = Bundle()
      restoredFragment.onSaveInstanceState(restoredBundle)
      val restoredHue =
        checkNotNull(restoredBundle.getParcelable<SaveStateDemoActivity.MarkerInfo>("markerInfo"))
          .hue
      assertGeo(restoredHue == expectedHue)
    }
  }
}

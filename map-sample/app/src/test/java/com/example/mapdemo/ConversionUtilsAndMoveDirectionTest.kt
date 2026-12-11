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

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.Parcel
import androidx.test.core.app.ApplicationProvider
import com.example.navtesting.NavMapsRobolectricTest
import com.google.android.gms.maps.GoogleMap.OnCameraMoveStartedListener
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import com.google.android.gms.maps.model.LatLng
import com.google.maps.android.robolectric.powerassert.assertGeo
import com.google.maps.android.robolectric.powerassert.distanceTo
import com.google.maps.android.robolectric.powerassert.meters
import java.io.File
import java.net.URL
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Fast base-of-pyramid unit tests for `map-sample` utilities, coordinate/tile math, parcelables,
 * and demo catalog integrity using **Kotlin Power-Assert** (`assert`, `assertGeo`).
 *
 * Verifies:
 * 1. [ConversionUtils.toAnimationReasonString] across all [OnCameraMoveStartedListener] constants
 *    and unknown reason codes.
 * 2. [MoveDirection] step distances (`UP`, `DOWN`, `LEFT`, `RIGHT`) and coordinate list/nested-list
 *    translations, including edge cases and input immutability.
 * 3. [SaveStateDemoActivity.MarkerInfo] `Parcel` and `Bundle` `Parcelable` round-trip
 *    serialization.
 * 4. [MoonTileProvider] reversed-Y lunar tile URL calculation and 256x256 tile dimensions.
 * 5. [TileCoordsTileProvider.getTile] non-blank PNG raster tile generation, coordinate
 *    distinctness, and density scaling.
 * 6. [DemoDetailsList.DEMOS] registry completeness and `AndroidManifest.xml` registration.
 */
@RunWith(RobolectricTestRunner::class)
class ConversionUtilsAndMoveDirectionTest : NavMapsRobolectricTest() {

  @Test
  fun toAnimationReasonString_mapsAllKnownReasonsAndFallback() {
    assert(
      ConversionUtils.toAnimationReasonString(OnCameraMoveStartedListener.REASON_GESTURE) ==
        "REASON_GESTURE"
    )
    assert(
      ConversionUtils.toAnimationReasonString(OnCameraMoveStartedListener.REASON_API_ANIMATION) ==
        "REASON_API_ANIMATION"
    )
    assert(
      ConversionUtils.toAnimationReasonString(
        OnCameraMoveStartedListener.REASON_DEVELOPER_ANIMATION
      ) == "REASON_DEVELOPER_ANIMATION"
    )
    assert(ConversionUtils.toAnimationReasonString(0) == "Unknown")
    assert(ConversionUtils.toAnimationReasonString(4) == "Unknown")
    assert(ConversionUtils.toAnimationReasonString(-999) == "Unknown")
    assert(ConversionUtils.toAnimationReasonString(Int.MIN_VALUE) == "Unknown")
  }

  @Test
  fun moveDirection_calculatesStepDistancesAndTranslatesPointListsAndNestedLists() {
    val stepSize = 2.5
    assertGeo(
      MoveDirection.UP.getLatDistance(stepSize) == 2.5 &&
        MoveDirection.UP.getLngDistance(stepSize) == 0.0
    )
    assertGeo(
      MoveDirection.DOWN.getLatDistance(stepSize) == -2.5 &&
        MoveDirection.DOWN.getLngDistance(stepSize) == 0.0
    )
    assertGeo(
      MoveDirection.LEFT.getLatDistance(stepSize) == 0.0 &&
        MoveDirection.LEFT.getLngDistance(stepSize) == -2.5
    )
    assertGeo(
      MoveDirection.RIGHT.getLatDistance(stepSize) == 0.0 &&
        MoveDirection.RIGHT.getLngDistance(stepSize) == 2.5
    )

    // Zero step produces zero deltas in every direction.
    for (direction in MoveDirection.values()) {
      assertGeo(direction.getLatDistance(0.0) == 0.0 && direction.getLngDistance(0.0) == 0.0)
    }

    val origin = LatLng(-33.0, 151.0)
    val second = LatLng(-34.0, 152.0)
    val inputList = mutableListOf(origin, second)
    val movedList =
      MoveDirection.movePointsInList(
        inputList,
        MoveDirection.UP.getLatDistance(1.0),
        MoveDirection.RIGHT.getLngDistance(2.0),
      )

    assertGeo(movedList.size == 2)
    assertGeo(movedList[0] == LatLng(-32.0, 153.0) && movedList[1] == LatLng(-33.0, 154.0))
    assertGeo(origin.distanceTo(movedList[0]) > 100.meters)
    // Input list must not be mutated.
    assertGeo(inputList == listOf(origin, second))

    // Empty list and zero-delta translation.
    assertGeo(MoveDirection.movePointsInList(emptyList(), 1.0, 1.0).isEmpty())
    assertGeo(MoveDirection.movePointsInList(inputList, 0.0, 0.0) == listOf(origin, second))

    val nestedInput = mutableListOf(mutableListOf(origin), mutableListOf(second))
    val nestedMoved =
      MoveDirection.movePointsInNestedList(
        nestedInput,
        MoveDirection.DOWN.getLatDistance(0.5),
        MoveDirection.LEFT.getLngDistance(0.5),
      )
    assertGeo(nestedMoved.size == 2)
    assertGeo(
      nestedMoved[0][0] == LatLng(-33.5, 150.5) && nestedMoved[1][0] == LatLng(-34.5, 151.5)
    )
    // Nested input lists must not be mutated.
    assertGeo(nestedInput[0] == listOf(origin) && nestedInput[1] == listOf(second))

    // Empty nested list and nested list containing an empty inner list.
    assertGeo(MoveDirection.movePointsInNestedList(emptyList(), 1.0, 1.0).isEmpty())
    val nestedWithEmpty = MoveDirection.movePointsInNestedList(listOf(emptyList()), 1.0, 1.0)
    assertGeo(nestedWithEmpty.size == 1 && nestedWithEmpty[0].isEmpty())
  }

  @Test
  fun markerInfo_parcelableRoundTripPreservesHue() {
    val original = SaveStateDemoActivity.MarkerInfo(BitmapDescriptorFactory.HUE_AZURE)
    val parcel = Parcel.obtain()
    try {
      original.writeToParcel(parcel, 0)
      parcel.setDataPosition(0)

      val restored = SaveStateDemoActivity.MarkerInfo.CREATOR.createFromParcel(parcel)
      assert(restored.hue == BitmapDescriptorFactory.HUE_AZURE)
      assert(restored.describeContents() == 0)

      val array = SaveStateDemoActivity.MarkerInfo.CREATOR.newArray(3)
      assert(array.size == 3)
    } finally {
      parcel.recycle()
    }

    // Bundle round-trip via Parcel to verify classloader / Parcelable contract.
    val bundleParcel = Parcel.obtain()
    try {
      val outBundle = Bundle().apply { putParcelable("marker_info", original) }
      bundleParcel.writeBundle(outBundle)
      bundleParcel.setDataPosition(0)

      val inBundle = bundleParcel.readBundle(SaveStateDemoActivity.MarkerInfo::class.java.classLoader)
      @Suppress("DEPRECATION")
      val restoredFromBundle = inBundle?.getParcelable<SaveStateDemoActivity.MarkerInfo>("marker_info")
      assert(restoredFromBundle != null)
      assert(restoredFromBundle!!.hue == BitmapDescriptorFactory.HUE_AZURE)
    } finally {
      bundleParcel.recycle()
    }
  }

  @Test
  fun moonTileProvider_reversesYCoordinateAcrossZoomLevelsAndUses256TileSize() {
    val provider = MoonTileProvider()

    // At zoom = 0: reversedY = (1 << 0) - 0 - 1 = 0
    val urlZoom0 = provider.getTileUrl(0, 0, 0)
    assert(
      urlZoom0.toString() == "http://mw1.google.com/mw-planetary/lunar/lunarmaps_v1/clem_bw/0/0/0.jpg"
    )

    // At zoom = 2, x = 1, y = 0: reversedY = (1 << 2) - 0 - 1 = 3
    val urlZoom2 = provider.getTileUrl(1, 0, 2)
    assert(
      urlZoom2.toString() == "http://mw1.google.com/mw-planetary/lunar/lunarmaps_v1/clem_bw/2/1/3.jpg"
    )

    // At zoom = 4, x = 5, y = 10: reversedY = 16 - 10 - 1 = 5
    val urlZoom4 = provider.getTileUrl(5, 10, 4)
    assert(
      urlZoom4.toString() == "http://mw1.google.com/mw-planetary/lunar/lunarmaps_v1/clem_bw/4/5/5.jpg"
    )

    // Verify UrlTileProvider dimensions configured by MoonTileProvider's super(256, 256) call.
    val dummyTileFile =
      File.createTempFile("moon-tile-test", ".jpg").apply {
        writeBytes(byteArrayOf(0x01, 0x02, 0x03))
        deleteOnExit()
      }
    val localMoonProvider =
      object : MoonTileProvider() {
        override fun getTileUrl(x: Int, y: Int, zoom: Int): URL = dummyTileFile.toURI().toURL()
      }
    val tile = localMoonProvider.getTile(0, 0, 0)
    assert(tile != null)
    assert(tile!!.width == 256)
    assert(tile.height == 256)
  }

  @Test
  fun tileCoordsTileProvider_generatesDistinctNonBlankPngTilesAcrossDensities() {
    for (density in listOf(1.0f, 2.0f, 3.0f)) {
      val provider = TileCoordsTileProvider(density)
      val tileOrigin = provider.getTile(0, 0, 0)
      val tileOffset = provider.getTile(3, 7, 5)

      val expectedDimension = (256 * density * 0.6f).toInt()
      assert(tileOrigin.width == expectedDimension && tileOrigin.height == expectedDimension)
      assert(tileOffset.width == expectedDimension && tileOffset.height == expectedDimension)
      assert(tileOrigin.data != null && tileOrigin.data!!.isNotEmpty())
      assert(tileOffset.data != null && tileOffset.data!!.isNotEmpty())

      // Distinct tile coordinates must render distinct PNG payloads.
      assert(!tileOrigin.data!!.contentEquals(tileOffset.data!!))

      val bitmapOrigin = BitmapFactory.decodeByteArray(tileOrigin.data, 0, tileOrigin.data!!.size)
      val bitmapOffset = BitmapFactory.decodeByteArray(tileOffset.data, 0, tileOffset.data!!.size)
      assert(bitmapOrigin != null && bitmapOffset != null)
      assert(bitmapOrigin.width == expectedDimension && bitmapOrigin.height == expectedDimension)
      assert(bitmapOffset.width == expectedDimension && bitmapOffset.height == expectedDimension)

      // Both bitmaps must contain drawn (non-blank) pixels, and differ from each other.
      assert(hasNonZeroPixel(bitmapOrigin))
      assert(hasNonZeroPixel(bitmapOffset))
      assert(!bitmapOrigin.sameAs(bitmapOffset))
    }
  }

  @Test
  fun demoDetailsList_allDemosHaveValidResourcesAndAreRegisteredInManifest() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val packageInfo =
      context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_ACTIVITIES)
    val manifestActivities =
      packageInfo.activities?.map { activityInfo -> activityInfo.name }?.toSet().orEmpty()

    val demos = DemoDetailsList.DEMOS
    assert(demos.isNotEmpty())

    val uniqueClasses = demos.map { demo -> demo.activityClass }.toSet()
    assert(uniqueClasses.size == demos.size)

    for (demo in demos) {
      val title = context.getString(demo.titleId)
      val description = context.getString(demo.descriptionId)
      assert(title.isNotBlank())
      assert(description.isNotBlank())
      assert(manifestActivities.contains(demo.activityClass.name))
    }
  }

  private fun hasNonZeroPixel(bitmap: Bitmap): Boolean {
    val pixels = IntArray(bitmap.width * bitmap.height)
    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    return pixels.any { pixel -> pixel != 0 }
  }
}

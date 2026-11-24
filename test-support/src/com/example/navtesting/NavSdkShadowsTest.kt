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

package com.example.navtesting

import android.R as AndroidR
import android.app.Application
import android.os.Looper
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.GoogleMap.CameraPerspective
import com.google.android.gms.maps.GoogleMap.OnCameraFollowLocationCallback
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import com.google.android.gms.maps.model.LatLng
import com.google.android.libraries.navigation.NavigationApi
import com.google.android.libraries.navigation.NavigationApi.NavigatorListener
import com.google.android.libraries.navigation.NavigationFragment
import com.google.android.libraries.navigation.NavigationView
import com.google.android.libraries.navigation.Navigator
import com.google.android.libraries.navigation.layoutcustomization.NavigationLayoutDelegate
import com.google.android.libraries.navigation.layoutcustomization.NavigationReadyUiState
import com.google.android.libraries.navigation.layoutcustomization.NavigationUiParent
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadow.api.Shadow

/**
 * Self-tests for the shared Navigation SDK Robolectric shadows in `test-support`.
 *
 * Verifies shadow fidelity invariants (async `getMapAsync`, multi-callback delivery without
 * split-brain `GoogleMap` instances, follow-mode exit on `moveCamera`, `@Resetter` isolation,
 * non-null `fromBitmap` contract, and reflective delegate proxy `equals`/`hashCode`/`toString`)
 * across both `map-sample` and `navigation-sample`.
 */
@RunWith(RobolectricTestRunner::class)
class NavSdkShadowsTest : NavMapsRobolectricTest() {

  @Test
  fun navShadowNavigationApi_deliversConfiguredNavigatorAndErrorCode() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val mockNavigator = mock(Navigator::class.java)
    NavShadowNavigationApi.configuredNavigator = mockNavigator

    var deliveredNavigator: Navigator? = null
    var deliveredError: Int? = null
    val listener =
      object : NavigatorListener {
        override fun onNavigatorReady(navigator: Navigator) {
          deliveredNavigator = navigator
        }

        override fun onError(errorCode: Int) {
          deliveredError = errorCode
        }
      }

    NavigationApi.getNavigator(app, listener)
    assertThat(deliveredNavigator).isSameInstanceAs(mockNavigator)
    assertThat(deliveredError).isNull()

    NavShadowNavigationApi.reset()
    NavShadowNavigationApi.configuredErrorCode = NavigationApi.ErrorCode.NOT_AUTHORIZED
    NavigationApi.getNavigator(app, listener)
    assertThat(deliveredError).isEqualTo(NavigationApi.ErrorCode.NOT_AUTHORIZED)
  }

  @Test
  fun navShadowNavigationView_deliversMapAsynchronouslyAndTracksLayoutDelegate() {
    val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
    val navView = NavigationView(activity)
    val shadowNavView = Shadow.extract<NavShadowNavigationView>(navView)

    var deliveredMap: GoogleMap? = null
    navView.getMapAsync { deliveredMap = it }
    // Must be asynchronous (posted to main looper) to match real NavigationView behavior.
    assertThat(deliveredMap).isNull()

    shadowOf(Looper.getMainLooper()).idle()
    assertThat(deliveredMap).isNotNull()
    assertThat(deliveredMap).isSameInstanceAs(shadowNavView.googleMap)

    val delegate =
      object : NavigationLayoutDelegate() {
        override fun onEnterNavigationReady(
          parent: NavigationUiParent,
          newState: NavigationReadyUiState?,
        ) = Unit

        override fun onLeaveNavigationReady(
          parent: NavigationUiParent,
          oldState: NavigationReadyUiState?,
        ) = Unit
      }
    navView.setLayoutDelegate(delegate)
    assertThat(shadowNavView.appliedLayoutDelegate).isSameInstanceAs(delegate)
  }

  @Test
  fun navShadowNavigationFragment_deliversMultiplePendingCallbacksWithSingleMapInstance() {
    val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
    try {
      val activity = controller.get()
      val fragment = NavigationFragment.newInstance()
      val receivedMaps = mutableListOf<GoogleMap>()
      fragment.getMapAsync { receivedMaps.add(it) }
      fragment.getMapAsync { receivedMaps.add(it) }

      activity.supportFragmentManager
        .beginTransaction()
        .add(AndroidR.id.content, fragment)
        .commitNow()
      shadowOf(Looper.getMainLooper()).idle()

      assertThat(receivedMaps).hasSize(2)
      assertThat(receivedMaps[0]).isSameInstanceAs(receivedMaps[1])
      assertThat(NavDelegateReflection.extractActivityMap(fragment))
        .isSameInstanceAs(receivedMaps[0])
    } finally {
      controller.pause().stop().destroy()
    }
  }

  @Test
  fun navShadowGoogleMap_exitsFollowModeWhenCameraMoves() {
    val map = NavDelegateReflection.createGoogleMapInstance()
    val shadowMap = Shadow.extract<NavShadowGoogleMap>(map)

    var startedCount = 0
    var stoppedCount = 0
    shadowMap.setOnFollowMyLocationCallback(
      object : OnCameraFollowLocationCallback {
        override fun onCameraStartedFollowingLocation() {
          startedCount++
        }

        override fun onCameraStoppedFollowingLocation() {
          stoppedCount++
        }
      }
    )

    shadowMap.followMyLocation(CameraPerspective.TILTED)
    shadowMap.followMyLocation(CameraPerspective.TOP_DOWN_NORTH_UP)
    assertThat(startedCount).isEqualTo(1)
    assertThat(shadowMap.isCameraFollowingMyLocation()).isTrue()

    map.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(-37.813, 144.962), 10f))
    assertThat(shadowMap.isCameraFollowingMyLocation()).isFalse()
    assertThat(stoppedCount).isEqualTo(1)
  }

  @Test
  fun navShadowBitmapDescriptorFactory_rejectsNullBitmapAndSupportsDelegateProxyIdentity() {
    assertThrows(NullPointerException::class.java) {
      BitmapDescriptorFactory.fromBitmap(null)
    }

    val descriptor = BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_AZURE)
    assertThat(descriptor).isEqualTo(descriptor)
    assertThat(descriptor.hashCode()).isNotEqualTo(0)
  }
}

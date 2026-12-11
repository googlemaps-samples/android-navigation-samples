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

import android.content.Intent
import android.os.Bundle
import android.os.HandlerThread
import android.os.Message
import android.os.Messenger
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.MutableLiveData
import com.google.android.libraries.mapsplatform.turnbyturn.TurnByTurnManager
import com.google.android.libraries.mapsplatform.turnbyturn.model.DrivingSide
import com.google.android.libraries.mapsplatform.turnbyturn.model.Maneuver
import com.google.android.libraries.mapsplatform.turnbyturn.model.NavInfo
import com.google.android.libraries.mapsplatform.turnbyturn.model.NavState
import com.google.android.libraries.mapsplatform.turnbyturn.model.StepInfo
import com.google.android.libraries.navigation.Navigator
import com.google.common.truth.Truth.assertThat
import com.google.maps.android.robolectric.powerassert.assertGeo
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers

/**
 * Headless Robolectric unit tests for [NavInfoReceivingService] lifecycle/threading and
 * [NavForwardingManager] service registration and fragment transactions.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class NavForwardingAndServiceTest {

  private lateinit var hostActivity: AppCompatActivity
  private lateinit var liveData: MutableLiveData<NavInfo?>

  @Before
  fun setUp() {
    hostActivity = Robolectric.buildActivity(AppCompatActivity::class.java).create().start().resume().get()
    hostActivity.setContentView(FrameLayout(hostActivity).apply { id = R.id.nav_info_frame })
    liveData = ReflectionHelpers.getStaticField(NavInfoReceivingService::class.java, "navInfoMutableLiveData")
    liveData.value = null
  }

  @After
  fun tearDown() {
    liveData.value = null
  }

  @Test
  fun navInfoReceivingService_handlesMessengerMessagesClearsLiveDataOnUnbindAndTerminatesThreadOnDestroy() {
    val serviceController = Robolectric.buildService(NavInfoReceivingService::class.java).create()
    var destroyed = false
    try {
      val service = serviceController.get()
      val intent = Intent(hostActivity, NavInfoReceivingService::class.java)

      val binder = service.onBind(intent)
      assertThat(binder).isNotNull()

      val workerThread =
        checkNotNull(ReflectionHelpers.getField<HandlerThread?>(service, "handlerThread"))
      assertGeo(workerThread.isAlive)

      val messenger = Messenger(binder)
      val turnByTurnManager = TurnByTurnManager.createInstance()

      // (a) Valid MSG_NAV_INFO bundle updates navInfoLiveData.
      val step =
        StepInfo.builder()
          .setStepNumber(0)
          .setFullRoadName("Amphitheatre Pkwy")
          .setSimpleRoadName("Amphitheatre Pkwy")
          .setFullInstructionText("Turn right onto Amphitheatre Pkwy")
          .setManeuver(Maneuver.TURN_RIGHT)
          .setDrivingSide(DrivingSide.RIGHT)
          .setRoundaboutTurnNumber(0)
          .setDistanceFromPrevStepMeters(250)
          .setTimeFromPrevStepSeconds(30)
          .build()
      val expectedNavInfo =
        NavInfo.builder()
          .setNavState(NavState.ENROUTE)
          .setCurrentStep(step)
          .setRemainingSteps(emptyArray())
          .setDistanceToCurrentStepMeters(250)
          .setTimeToCurrentStepSeconds(30)
          .build()
      val validMsg =
        Message.obtain(null, TurnByTurnManager.MSG_NAV_INFO).apply {
          data = turnByTurnManager.writeNavInfoToBundle(expectedNavInfo)
        }
      messenger.send(validMsg)
      shadowOf(workerThread.looper).idle()
      ShadowLooper.idleMainLooper()
      val received = NavInfoReceivingService.navInfoLiveData.value
      assertGeo(
        received != null &&
          received.navState == NavState.ENROUTE &&
          received.currentStep?.fullRoadName == "Amphitheatre Pkwy"
      )

      // (b) Unrelated msg.what leaves navInfoLiveData untouched.
      val unrelatedMsg =
        Message.obtain(null, TurnByTurnManager.MSG_NAV_INFO + 99).apply {
          data = Bundle().apply { putString("ignored", "payload") }
        }
      messenger.send(unrelatedMsg)
      shadowOf(workerThread.looper).idle()
      ShadowLooper.idleMainLooper()
      assertGeo(NavInfoReceivingService.navInfoLiveData.value === received)

      // (c) Empty and malformed bundles for MSG_NAV_INFO do not crash the worker thread.
      val emptyBundleMsg =
        Message.obtain(null, TurnByTurnManager.MSG_NAV_INFO).apply { data = Bundle() }
      val malformedBundleMsg =
        Message.obtain(null, TurnByTurnManager.MSG_NAV_INFO).apply {
          data = Bundle().apply { putString("corrupt_key", "not_a_nav_info") }
        }
      messenger.send(emptyBundleMsg)
      messenger.send(malformedBundleMsg)
      shadowOf(workerThread.looper).idle()
      ShadowLooper.idleMainLooper()
      assertGeo(workerThread.isAlive)

      // Unbind clears navInfoLiveData.
      liveData.value = expectedNavInfo
      assertGeo(NavInfoReceivingService.navInfoLiveData.value != null)
      service.onUnbind(intent)
      ShadowLooper.idleMainLooper()
      assertGeo(NavInfoReceivingService.navInfoLiveData.value == null)

      // Destroy quits the HandlerThread and actually terminates it.
      serviceController.destroy()
      destroyed = true
      workerThread.join(1_000)
      assertGeo(
        !workerThread.isAlive &&
          ReflectionHelpers.getField<HandlerThread?>(service, "handlerThread") == null
      )
    } finally {
      if (!destroyed) {
        serviceController.destroy()
      }
    }
  }

  @Test
  fun navForwardingManager_registersAndUnregistersServiceAndManagesDisplayFragment() {
    val mockNavigator = mock(Navigator::class.java)
    `when`(
        mockNavigator.registerServiceForNavUpdates(
          hostActivity.packageName,
          NavInfoReceivingService::class.java.name,
          Int.MAX_VALUE,
        )
      )
      .thenReturn(true)
    `when`(mockNavigator.unregisterServiceForNavUpdates()).thenReturn(true)

    val addedFragment =
      NavForwardingManager.startNavForwarding(
        navigator = mockNavigator,
        context = hostActivity,
        fragmentManager = hostActivity.supportFragmentManager,
      )
    ShadowLooper.idleMainLooper()

    assertGeo(addedFragment is NavInfoDisplayFragment && addedFragment.isAdded)
    assertThat(ShadowToast.getTextOfLatestToast())
      .isEqualTo("Successfully registered service for nav updates")
    verify(mockNavigator)
      .registerServiceForNavUpdates(
        hostActivity.packageName,
        NavInfoReceivingService::class.java.name,
        Int.MAX_VALUE,
      )

    NavForwardingManager.stopNavForwarding(
      navigator = mockNavigator,
      context = hostActivity,
      fragmentManager = hostActivity.supportFragmentManager,
      navInfoFragment = addedFragment,
    )
    ShadowLooper.idleMainLooper()

    assertGeo(!addedFragment.isAdded)
    assertThat(ShadowToast.getTextOfLatestToast()).isEqualTo("Unregistered service for nav updates")
    verify(mockNavigator).unregisterServiceForNavUpdates()
  }

  @Test
  fun navForwardingManager_showsFailureToastsWhenServiceRegistrationOrUnregistrationFails() {
    val mockNavigator = mock(Navigator::class.java)
    `when`(
        mockNavigator.registerServiceForNavUpdates(
          hostActivity.packageName,
          NavInfoReceivingService::class.java.name,
          Int.MAX_VALUE,
        )
      )
      .thenReturn(false)
    `when`(mockNavigator.unregisterServiceForNavUpdates()).thenReturn(false)

    val addedFragment =
      NavForwardingManager.startNavForwarding(
        navigator = mockNavigator,
        context = hostActivity,
        fragmentManager = hostActivity.supportFragmentManager,
      )
    ShadowLooper.idleMainLooper()
    assertGeo(addedFragment is NavInfoDisplayFragment && addedFragment.isAdded)
    assertThat(ShadowToast.getTextOfLatestToast())
      .isEqualTo("Failed to register service for nav updates")

    NavForwardingManager.stopNavForwarding(
      navigator = mockNavigator,
      context = hostActivity,
      fragmentManager = hostActivity.supportFragmentManager,
      navInfoFragment = addedFragment,
    )
    ShadowLooper.idleMainLooper()
    assertGeo(!addedFragment.isAdded)
    assertThat(ShadowToast.getTextOfLatestToast())
      .isEqualTo("Failed to unregister service for nav updates")
  }
}

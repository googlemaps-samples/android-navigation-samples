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

package com.example.mapdemo;

import static com.google.common.truth.Truth.assertThat;

import android.Manifest;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.pm.PackageManager;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup.MarginLayoutParams;
import android.widget.FrameLayout;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.test.core.app.ApplicationProvider;
import com.example.mapdemo.EdgeToEdgeUtil.EdgeToEdgeMarginConfig;
import com.example.navtesting.NavDelegateReflection;
import com.example.navtesting.NavMapsRobolectricTest;
import com.google.android.gms.maps.GoogleMap;
import com.google.android.gms.maps.OnMapReadyCallback;
import com.google.android.gms.maps.SupportMapFragment;
import com.google.android.libraries.navigation.SupportNavigationFragment;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;

/**
 * Java unit tests for {@code map-sample} utility and infrastructure classes using <b>Google
 * Truth</b>.
 *
 * <p>Covers:
 *
 * <ul>
 *   <li>{@link EdgeToEdgeUtil} and {@link EdgeToEdgeMarginConfig} AutoValue builder defaults and
 *       system-bar window inset margin application.
 *   <li>{@link FeatureView} custom widget inflation and title/description binding.
 *   <li>{@link AnimationManager} frame scheduling, start/stop idempotency, FPS guards, and
 *       resumption.
 *   <li>{@link OnMapAndViewReadyListener} synchronization between layout completion and {@code
 *       getMapAsync} for both {@link SupportMapFragment} and {@link SupportNavigationFragment}.
 *   <li>{@link PermissionUtils} grant evaluation and dialog lifecycle behavior.
 *   <li>{@link PolylineControlFragmentPagerAdapter} and {@link PolygonControlFragmentPagerAdapter}.
 * </ul>
 */
@RunWith(RobolectricTestRunner.class)
public class MapUtilitiesJavaTest extends NavMapsRobolectricTest {

  /** Test double for {@link SupportMapFragment} that captures the {@link OnMapReadyCallback}. */
  private static class FakeSupportMapFragment extends SupportMapFragment {
    private final View fragmentView;
    private OnMapReadyCallback capturedCallback;

    FakeSupportMapFragment(View fragmentView) {
      this.fragmentView = fragmentView;
    }

    @Override
    public View getView() {
      return fragmentView;
    }

    @Override
    public void getMapAsync(OnMapReadyCallback callback) {
      this.capturedCallback = callback;
    }

    OnMapReadyCallback getCapturedCallback() {
      return capturedCallback;
    }
  }

  /**
   * Test double for {@link SupportNavigationFragment} that captures the {@link OnMapReadyCallback}.
   */
  private static class FakeSupportNavigationFragment extends SupportNavigationFragment {
    private final View fragmentView;
    private OnMapReadyCallback capturedCallback;

    FakeSupportNavigationFragment(View fragmentView) {
      this.fragmentView = fragmentView;
    }

    @Override
    public View getView() {
      return fragmentView;
    }

    @Override
    public void getMapAsync(OnMapReadyCallback callback) {
      this.capturedCallback = callback;
    }

    OnMapReadyCallback getCapturedCallback() {
      return capturedCallback;
    }
  }

  @Test
  public void edgeToEdgeMarginConfig_defaultsAllMarginsToTrueAndAppliesSelectedInsets() {
    Context context = ApplicationProvider.getApplicationContext();

    // Verify single-config overload and AutoValue builder defaults (all margins true).
    View defaultView = new View(context);
    MarginLayoutParams defaultParams = new MarginLayoutParams(200, 200);
    defaultParams.setMargins(5, 6, 7, 8);
    defaultView.setLayoutParams(defaultParams);

    EdgeToEdgeMarginConfig defaultConfig =
        EdgeToEdgeMarginConfig.builder().setView(defaultView).build();
    assertThat(defaultConfig.view()).isSameInstanceAs(defaultView);
    assertThat(defaultConfig.shouldSetTopMargin()).isTrue();
    assertThat(defaultConfig.shouldSetBottomMargin()).isTrue();
    assertThat(defaultConfig.shouldSetLeftMargin()).isTrue();
    assertThat(defaultConfig.shouldSetRightMargin()).isTrue();

    EdgeToEdgeUtil.setMarginForEdgeToEdgeSupport(defaultConfig);

    WindowInsetsCompat windowInsets =
        new WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(12, 24, 36, 48))
            .build();
    WindowInsetsCompat returnedDefault = ViewCompat.onApplyWindowInsets(defaultView, windowInsets);
    assertThat(returnedDefault.isConsumed()).isFalse();
    assertThat(returnedDefault).isNotEqualTo(WindowInsetsCompat.CONSUMED);
    MarginLayoutParams updatedDefault = (MarginLayoutParams) defaultView.getLayoutParams();
    assertThat(updatedDefault.leftMargin).isEqualTo(12);
    assertThat(updatedDefault.topMargin).isEqualTo(24);
    assertThat(updatedDefault.rightMargin).isEqualTo(36);
    assertThat(updatedDefault.bottomMargin).isEqualTo(48);

    // Verify List<EdgeToEdgeMarginConfig> overload with non-zero initial margins (5, 6, 7, 8)
    // exercising both true and false for all 4 edges across two views.
    View leftTopView = new View(context);
    MarginLayoutParams leftTopParams = new MarginLayoutParams(200, 200);
    leftTopParams.setMargins(5, 6, 7, 8);
    leftTopView.setLayoutParams(leftTopParams);

    View rightBottomView = new View(context);
    MarginLayoutParams rightBottomParams = new MarginLayoutParams(200, 200);
    rightBottomParams.setMargins(5, 6, 7, 8);
    rightBottomView.setLayoutParams(rightBottomParams);

    EdgeToEdgeMarginConfig leftTopConfig =
        EdgeToEdgeMarginConfig.builder()
            .setView(leftTopView)
            .setShouldSetLeftMargin(true)
            .setShouldSetTopMargin(true)
            .setShouldSetRightMargin(false)
            .setShouldSetBottomMargin(false)
            .build();
    EdgeToEdgeMarginConfig rightBottomConfig =
        EdgeToEdgeMarginConfig.builder()
            .setView(rightBottomView)
            .setShouldSetLeftMargin(false)
            .setShouldSetTopMargin(false)
            .setShouldSetRightMargin(true)
            .setShouldSetBottomMargin(true)
            .build();
    EdgeToEdgeUtil.setMarginForEdgeToEdgeSupport(Arrays.asList(leftTopConfig, rightBottomConfig));

    WindowInsetsCompat returnedLeftTop = ViewCompat.onApplyWindowInsets(leftTopView, windowInsets);
    WindowInsetsCompat returnedRightBottom =
        ViewCompat.onApplyWindowInsets(rightBottomView, windowInsets);
    assertThat(returnedLeftTop.isConsumed()).isFalse();
    assertThat(returnedLeftTop).isNotEqualTo(WindowInsetsCompat.CONSUMED);
    assertThat(returnedRightBottom.isConsumed()).isFalse();
    assertThat(returnedRightBottom).isNotEqualTo(WindowInsetsCompat.CONSUMED);

    MarginLayoutParams updatedLeftTop = (MarginLayoutParams) leftTopView.getLayoutParams();
    assertThat(updatedLeftTop.leftMargin).isEqualTo(12);
    assertThat(updatedLeftTop.topMargin).isEqualTo(24);
    assertThat(updatedLeftTop.rightMargin).isEqualTo(7);
    assertThat(updatedLeftTop.bottomMargin).isEqualTo(8);

    MarginLayoutParams updatedRightBottom = (MarginLayoutParams) rightBottomView.getLayoutParams();
    assertThat(updatedRightBottom.leftMargin).isEqualTo(5);
    assertThat(updatedRightBottom.topMargin).isEqualTo(6);
    assertThat(updatedRightBottom.rightMargin).isEqualTo(36);
    assertThat(updatedRightBottom.bottomMargin).isEqualTo(48);
  }

  @Test
  public void featureView_inflatesLayoutAndUpdatesTitleAndDescriptionText() {
    Context context = ApplicationProvider.getApplicationContext();
    FeatureView featureView = new FeatureView(context);

    featureView.setTitleId(R.string.basic_map_demo_label);
    featureView.setDescriptionId(R.string.basic_map_demo_description);

    TextView titleView = featureView.findViewById(R.id.title);
    TextView descriptionView = featureView.findViewById(R.id.description);

    assertThat(titleView).isNotNull();
    assertThat(descriptionView).isNotNull();
    assertThat(titleView.getText().toString())
        .isEqualTo(context.getString(R.string.basic_map_demo_label));
    assertThat(descriptionView.getText().toString())
        .isEqualTo(context.getString(R.string.basic_map_demo_description));
  }

  @Test
  public void animationManager_schedulesExactFramesStopsResumesAndGuardsNonPositiveFps() {
    AtomicInteger frameCount = new AtomicInteger(0);
    AnimationManager manager = new AnimationManager(frameCount::incrementAndGet);

    assertThat(manager.getFrameRateFps()).isEqualTo(60.0);
    // At 20 FPS, delay is 50ms per frame.
    manager.setFrameRateFps(20.0);
    assertThat(manager.getFrameRateFps()).isEqualTo(20.0);

    manager.startAnimation();
    // Starting an already running animation is a no-op (must not schedule a duplicate frame chain).
    manager.startAnimation();

    // 160ms at 50ms/frame fires at 50ms, 100ms, and 150ms -> exact count of 3.
    Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(160));
    assertThat(frameCount.get()).isEqualTo(3);

    manager.stopAnimation();
    Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200));
    assertThat(frameCount.get()).isEqualTo(3);

    // Resuming after stop schedules frames again (50ms and 100ms -> +2 frames = 5).
    manager.startAnimation();
    Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(110));
    assertThat(frameCount.get()).isEqualTo(5);
    manager.stopAnimation();

    // Non-positive frame rates must not schedule any frames.
    AtomicInteger zeroFpsCount = new AtomicInteger(0);
    AnimationManager zeroFpsManager = new AnimationManager(zeroFpsCount::incrementAndGet);
    zeroFpsManager.setFrameRateFps(0.0);
    zeroFpsManager.startAnimation();
    Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200));
    assertThat(zeroFpsCount.get()).isEqualTo(0);
    zeroFpsManager.stopAnimation();

    zeroFpsManager.setFrameRateFps(-10.0);
    zeroFpsManager.startAnimation();
    Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200));
    assertThat(zeroFpsCount.get()).isEqualTo(0);
    zeroFpsManager.stopAnimation();
  }

  @Test
  public void onMapAndViewReadyListener_waitsForBothEventsInEitherOrderAndFiresOnce() {
    Context context = ApplicationProvider.getApplicationContext();
    GoogleMap expectedMap = NavDelegateReflection.createGoogleMapInstance();

    // Order 1: onMapReady arrives before onGlobalLayout on a 0x0 view.
    FrameLayout viewOrder1 = new FrameLayout(context);
    FakeSupportMapFragment fragmentOrder1 = new FakeSupportMapFragment(viewOrder1);
    AtomicInteger countOrder1 = new AtomicInteger(0);
    AtomicReference<GoogleMap> mapOrder1 = new AtomicReference<>();
    new OnMapAndViewReadyListener(
        fragmentOrder1,
        (OnMapAndViewReadyListener.OnGlobalLayoutAndMapReadyListener)
            map -> {
              countOrder1.incrementAndGet();
              mapOrder1.set(map);
            });
    assertThat(fragmentOrder1.getCapturedCallback()).isNotNull();

    fragmentOrder1.getCapturedCallback().onMapReady(expectedMap);
    assertThat(countOrder1.get()).isEqualTo(0);
    assertThat(mapOrder1.get()).isNull();

    viewOrder1.getViewTreeObserver().dispatchOnGlobalLayout();
    assertThat(countOrder1.get()).isEqualTo(1);
    assertThat(mapOrder1.get()).isSameInstanceAs(expectedMap);

    // Subsequent layout pass must not re-fire because the listener removed itself.
    viewOrder1.getViewTreeObserver().dispatchOnGlobalLayout();
    assertThat(countOrder1.get()).isEqualTo(1);

    // Order 2: onGlobalLayout arrives before onMapReady.
    FrameLayout viewOrder2 = new FrameLayout(context);
    FakeSupportMapFragment fragmentOrder2 = new FakeSupportMapFragment(viewOrder2);
    AtomicInteger countOrder2 = new AtomicInteger(0);
    AtomicReference<GoogleMap> mapOrder2 = new AtomicReference<>();
    new OnMapAndViewReadyListener(
        fragmentOrder2,
        (OnMapReadyCallback)
            map -> {
              countOrder2.incrementAndGet();
              mapOrder2.set(map);
            });
    assertThat(fragmentOrder2.getCapturedCallback()).isNotNull();

    viewOrder2.getViewTreeObserver().dispatchOnGlobalLayout();
    assertThat(countOrder2.get()).isEqualTo(0);
    assertThat(mapOrder2.get()).isNull();

    fragmentOrder2.getCapturedCallback().onMapReady(expectedMap);
    assertThat(countOrder2.get()).isEqualTo(1);
    assertThat(mapOrder2.get()).isSameInstanceAs(expectedMap);

    // Partial zero dimensions (400x0 and 0x400) must still wait for global layout.
    for (int[] dims : new int[][] {{400, 0}, {0, 400}}) {
      FrameLayout partialView = new FrameLayout(context);
      partialView.layout(0, 0, dims[0], dims[1]);
      FakeSupportMapFragment partialFragment = new FakeSupportMapFragment(partialView);
      AtomicInteger partialCount = new AtomicInteger(0);
      new OnMapAndViewReadyListener(
          partialFragment, (OnMapReadyCallback) map -> partialCount.incrementAndGet());

      partialFragment.getCapturedCallback().onMapReady(expectedMap);
      assertThat(partialCount.get()).isEqualTo(0);

      partialView.getViewTreeObserver().dispatchOnGlobalLayout();
      assertThat(partialCount.get()).isEqualTo(1);
    }
  }

  @Test
  public void onMapAndViewReadyListener_firesImmediatelyWhenNavigationFragmentViewAlreadyLaidOut() {
    Context context = ApplicationProvider.getApplicationContext();
    FrameLayout laidOutView = new FrameLayout(context);
    laidOutView.layout(0, 0, 400, 400);
    FakeSupportNavigationFragment navFragment = new FakeSupportNavigationFragment(laidOutView);

    AtomicInteger invokeCount = new AtomicInteger(0);
    AtomicReference<GoogleMap> receivedMap = new AtomicReference<>();
    new OnMapAndViewReadyListener(
        navFragment,
        (OnMapReadyCallback)
            map -> {
              invokeCount.incrementAndGet();
              receivedMap.set(map);
            });
    assertThat(navFragment.getCapturedCallback()).isNotNull();

    GoogleMap expectedMap = NavDelegateReflection.createGoogleMapInstance();
    navFragment.getCapturedCallback().onMapReady(expectedMap);
    assertThat(invokeCount.get()).isEqualTo(1);
    assertThat(receivedMap.get()).isSameInstanceAs(expectedMap);
  }

  @Test
  public void permissionUtils_evaluatesGrantResultsAndHostsDialogsInActivity() {
    String fineLocation = Manifest.permission.ACCESS_FINE_LOCATION;
    String coarseLocation = Manifest.permission.ACCESS_COARSE_LOCATION;

    assertThat(
            PermissionUtils.isPermissionGranted(
                new String[] {coarseLocation, fineLocation},
                new int[] {PackageManager.PERMISSION_DENIED, PackageManager.PERMISSION_GRANTED},
                fineLocation))
        .isTrue();

    assertThat(
            PermissionUtils.isPermissionGranted(
                new String[] {fineLocation},
                new int[] {PackageManager.PERMISSION_DENIED},
                fineLocation))
        .isFalse();

    assertThat(
            PermissionUtils.isPermissionGranted(
                new String[] {coarseLocation},
                new int[] {PackageManager.PERMISSION_GRANTED},
                fineLocation))
        .isFalse();

    // PermissionDeniedDialog with finishActivity = true finishes host activity on dismiss.
    AppCompatActivity deniedFinishActivity =
        Robolectric.buildActivity(AppCompatActivity.class).setup().get();
    PermissionUtils.PermissionDeniedDialog deniedFinishDialog =
        PermissionUtils.PermissionDeniedDialog.newInstance(true);
    deniedFinishDialog.show(deniedFinishActivity.getSupportFragmentManager(), "denied_finish");
    deniedFinishActivity.getSupportFragmentManager().executePendingTransactions();
    AlertDialog deniedFinishAlert = (AlertDialog) deniedFinishDialog.getDialog();
    assertThat(deniedFinishAlert).isNotNull();
    assertThat(deniedFinishAlert.isShowing()).isTrue();
    deniedFinishAlert.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
    Shadows.shadowOf(Looper.getMainLooper()).idle();
    assertThat(deniedFinishActivity.isFinishing()).isTrue();

    // PermissionDeniedDialog with finishActivity = false keeps host activity alive on dismiss.
    AppCompatActivity deniedKeepActivity =
        Robolectric.buildActivity(AppCompatActivity.class).setup().get();
    PermissionUtils.PermissionDeniedDialog deniedKeepDialog =
        PermissionUtils.PermissionDeniedDialog.newInstance(false);
    deniedKeepDialog.show(deniedKeepActivity.getSupportFragmentManager(), "denied_keep");
    deniedKeepActivity.getSupportFragmentManager().executePendingTransactions();
    AlertDialog deniedKeepAlert = (AlertDialog) deniedKeepDialog.getDialog();
    assertThat(deniedKeepAlert).isNotNull();
    deniedKeepAlert.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
    Shadows.shadowOf(Looper.getMainLooper()).idle();
    assertThat(deniedKeepActivity.isFinishing()).isFalse();

    // RationaleDialog with finishActivity = true finishes host activity when dismissed via cancel.
    AppCompatActivity rationaleCancelActivity =
        Robolectric.buildActivity(AppCompatActivity.class).setup().get();
    PermissionUtils.RationaleDialog rationaleCancelDialog =
        PermissionUtils.RationaleDialog.newInstance(42, true);
    rationaleCancelDialog.show(
        rationaleCancelActivity.getSupportFragmentManager(), "rationale_cancel");
    rationaleCancelActivity.getSupportFragmentManager().executePendingTransactions();
    AlertDialog rationaleCancelAlert = (AlertDialog) rationaleCancelDialog.getDialog();
    assertThat(rationaleCancelAlert).isNotNull();
    rationaleCancelAlert.getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
    Shadows.shadowOf(Looper.getMainLooper()).idle();
    assertThat(rationaleCancelActivity.isFinishing()).isTrue();

    // RationaleDialog with finishActivity = true does NOT finish when user clicks OK to request.
    AppCompatActivity rationaleOkActivity =
        Robolectric.buildActivity(AppCompatActivity.class).setup().get();
    PermissionUtils.RationaleDialog rationaleOkDialog =
        PermissionUtils.RationaleDialog.newInstance(42, true);
    rationaleOkDialog.show(rationaleOkActivity.getSupportFragmentManager(), "rationale_ok");
    rationaleOkActivity.getSupportFragmentManager().executePendingTransactions();
    AlertDialog rationaleOkAlert = (AlertDialog) rationaleOkDialog.getDialog();
    assertThat(rationaleOkAlert).isNotNull();
    rationaleOkAlert.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
    Shadows.shadowOf(Looper.getMainLooper()).idle();
    assertThat(rationaleOkActivity.isFinishing()).isFalse();

    // RationaleDialog with finishActivity = false does NOT finish on cancel.
    AppCompatActivity rationaleKeepActivity =
        Robolectric.buildActivity(AppCompatActivity.class).setup().get();
    PermissionUtils.RationaleDialog rationaleKeepDialog =
        PermissionUtils.RationaleDialog.newInstance(7, false);
    rationaleKeepDialog.show(rationaleKeepActivity.getSupportFragmentManager(), "rationale_keep");
    rationaleKeepActivity.getSupportFragmentManager().executePendingTransactions();
    AlertDialog rationaleKeepAlert = (AlertDialog) rationaleKeepDialog.getDialog();
    assertThat(rationaleKeepAlert).isNotNull();
    rationaleKeepAlert.getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
    Shadows.shadowOf(Looper.getMainLooper()).idle();
    assertThat(rationaleKeepActivity.isFinishing()).isFalse();
  }

  @Test
  public void polygonAndPolylinePagerAdapters_instantiateAllControlFragmentsAndHandleOutOfBounds() {
    AppCompatActivity activity = Robolectric.buildActivity(AppCompatActivity.class).setup().get();

    PolylineControlFragmentPagerAdapter polylineAdapter =
        new PolylineControlFragmentPagerAdapter(activity.getSupportFragmentManager());
    assertThat(polylineAdapter.getCount()).isEqualTo(8);
    String[] expectedPolylineTitles = {
      "Color", "Width", "Cap", "Joint", "Pattern", "Points", "Spans", "Other Options"
    };
    Class<?>[] expectedPolylineClasses = {
      PolylineColorControlFragment.class,
      PolylineWidthControlFragment.class,
      PolylineCapControlFragment.class,
      PolylineJointControlFragment.class,
      PolylinePatternControlFragment.class,
      PolylinePointsControlFragment.class,
      PolylineSpansControlFragment.class,
      PolylineOtherOptionsControlFragment.class
    };
    for (int i = 0; i < polylineAdapter.getCount(); i++) {
      assertThat(polylineAdapter.getPageTitle(i).toString()).isEqualTo(expectedPolylineTitles[i]);
      assertThat(polylineAdapter.getItem(i)).isInstanceOf(expectedPolylineClasses[i]);
    }
    assertThat(polylineAdapter.getItem(-1)).isNull();
    assertThat(polylineAdapter.getItem(polylineAdapter.getCount())).isNull();
    assertThat(polylineAdapter.getPageTitle(-1)).isNull();
    assertThat(polylineAdapter.getPageTitle(polylineAdapter.getCount())).isNull();

    PolygonControlFragmentPagerAdapter polygonAdapter =
        new PolygonControlFragmentPagerAdapter(activity.getSupportFragmentManager());
    assertThat(polygonAdapter.getCount()).isEqualTo(6);
    String[] expectedPolygonTitles = {
      "Stroke/fill color",
      "Stroke width",
      "Stroke joint",
      "Stroke pattern",
      "Points",
      "Other Options"
    };
    Class<?>[] expectedPolygonClasses = {
      PolygonColorControlFragment.class,
      PolygonWidthControlFragment.class,
      PolygonJointControlFragment.class,
      PolygonPatternControlFragment.class,
      PolygonPointsControlFragment.class,
      PolygonOtherOptionsControlFragment.class
    };
    for (int i = 0; i < polygonAdapter.getCount(); i++) {
      assertThat(polygonAdapter.getPageTitle(i).toString()).isEqualTo(expectedPolygonTitles[i]);
      assertThat(polygonAdapter.getItem(i)).isInstanceOf(expectedPolygonClasses[i]);
    }
    assertThat(polygonAdapter.getItem(-1)).isNull();
    assertThat(polygonAdapter.getItem(polygonAdapter.getCount())).isNull();
    assertThat(polygonAdapter.getPageTitle(-1)).isNull();
    assertThat(polygonAdapter.getPageTitle(polygonAdapter.getCount())).isNull();
  }
}

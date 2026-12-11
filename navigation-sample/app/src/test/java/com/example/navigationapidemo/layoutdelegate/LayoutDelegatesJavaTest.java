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

package com.example.navigationapidemo.layoutdelegate;

import static com.example.navigationapidemo.layoutdelegate.FakeLayoutDelegateFixturesKt.findBottomSheet;
import static com.example.navigationapidemo.layoutdelegate.FakeLayoutDelegateFixturesKt.findHalfwayGuideline;
import static com.google.common.truth.Truth.assertThat;

import android.app.Activity;
import android.content.res.Configuration;
import android.view.View;
import android.view.ViewGroup;
import androidx.constraintlayout.widget.ConstraintLayout;
import androidx.constraintlayout.widget.Guideline;
import com.google.android.libraries.navigation.layoutcustomization.AutoHidingVerticalLayout;
import com.google.android.libraries.navigation.layoutcustomization.NavigationLayoutDelegate;
import com.google.android.libraries.navigation.layoutcustomization.NavigationUiButton;
import com.google.android.libraries.navigation.layoutcustomization.NavigationUiButton.ButtonKnownType;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

/**
 * Headless JVM Robolectric unit tests for the Java {@link NavigationLayoutDelegate} implementations
 * ({@link StandardUiElementsLayoutDelegate}, {@link AllUiElementsLayoutDelegate}, {@link
 * BottomSheetLayoutDelegate}, and {@link BottomSheetLandscapeLayoutDelegate}).
 *
 * <p>Uses <b>Google Truth</b> ({@code assertThat}) to verify Java layout delegate contracts, view
 * hierarchy transitions, constraint geometry, and button prioritization.
 */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = {34})
public class LayoutDelegatesJavaTest {

  private Activity activity;

  @Before
  public void setUp() {
    activity = Robolectric.buildActivity(Activity.class).create().get();
  }

  private void assertDelegateStateMachine(NavigationLayoutDelegate delegate, boolean wideMode) {
    FakeNavigationUiParent parent = new FakeNavigationUiParent(activity);
    FakeNavigationReadyUiState readyState = new FakeNavigationReadyUiState(activity, wideMode);
    FakeActiveGuidanceUiState activeState =
        new FakeActiveGuidanceUiState(activity, readyState, wideMode);

    // 1. Navigation Ready
    delegate.onEnterNavigationReady(parent, readyState);
    assertThat(parent.getCurrentLayout()).isInstanceOf(ConstraintLayout.class);
    ConstraintLayout root = (ConstraintLayout) parent.getCurrentLayout();
    assertThat(readyState.getViewport().getParent()).isSameInstanceAs(root);
    assertThat(readyState.getGoogleLogo().getParent()).isSameInstanceAs(root);

    for (NavigationUiButton button : readyState.getNavigationReadyButtons()) {
      assertThat(button.getView().getParent()).isNotNull();
    }

    // 2. Active Guidance
    delegate.onEnterActiveGuidance(parent, readyState, activeState);
    assertThat(activeState.getTurnCard().getParent()).isSameInstanceAs(root);
    for (NavigationUiButton button : readyState.getNavigationReadyButtons()) {
      assertThat(button.getView().getParent()).isNull();
    }
    for (NavigationUiButton button : activeState.getActiveGuidanceButtons()) {
      assertThat(button.getView().getParent()).isNotNull();
      ViewGroup.LayoutParams lp = button.getView().getLayoutParams();
      assertThat(lp).isInstanceOf(AutoHidingVerticalLayout.LayoutParams.class);
      boolean isCompass = button.getType() == ButtonKnownType.COMPASS;
      assertThat(((AutoHidingVerticalLayout.LayoutParams) lp).isHighPriority).isEqualTo(isCompass);
    }

    // 3. Prompt lifecycle
    View prompt1 = new View(activity);
    prompt1.setId(View.generateViewId());
    View prompt2 = new View(activity);
    prompt2.setId(View.generateViewId());

    delegate.onShowPrompt(parent, prompt1);
    assertThat(prompt1.getParent()).isSameInstanceAs(root);

    delegate.onChangePrompt(parent, prompt1, prompt2);
    assertThat(prompt1.getParent()).isNull();
    assertThat(prompt2.getParent()).isSameInstanceAs(root);

    delegate.onHidePrompt(parent, prompt2);
    assertThat(prompt2.getParent()).isNull();

    // 4. Size change & exit Active Guidance
    delegate.onSizeChanged(parent, activeState);
    assertThat(activeState.getTurnCard().getParent()).isSameInstanceAs(root);

    delegate.onLeaveActiveGuidance(parent, activeState, readyState);
    assertThat(activeState.getTurnCard().getParent()).isNull();
    assertThat(activeState.getEtaCard().getParent()).isNull();
    assertThat(activeState.getTripProgressBar().getParent()).isNull();
    assertThat(activeState.getSpeedWidget().getParent()).isNull();
    if (delegate instanceof BottomSheetLayoutDelegate) {
      // BottomSheetLayoutDelegate intentionally keeps its bottom sheet attached in NavigationReady.
      assertThat(findBottomSheet(root)).isNotNull();
    } else {
      assertThat(findBottomSheet(root)).isNull();
    }
    for (NavigationUiButton button : activeState.getActiveGuidanceButtons()) {
      assertThat(button.getView().getParent()).isNull();
    }
    for (NavigationUiButton button : readyState.getNavigationReadyButtons()) {
      assertThat(button.getView().getParent()).isNotNull();
    }

    // 5. Exit Navigation Ready
    delegate.onLeaveNavigationReady(parent, readyState);
    assertThat(parent.getCurrentLayout()).isNull();
    assertThat(root.getChildCount()).isEqualTo(0);
  }

  @Test
  public void standardUiElementsLayoutDelegate_transitionsCleanlyAcrossAllStates() {
    assertDelegateStateMachine(new StandardUiElementsLayoutDelegate(), /* wideMode= */ false);
  }

  @Test
  public void allUiElementsLayoutDelegate_attachesAllWidgetsAndAdaptsPortraitToWideMode() {
    AllUiElementsLayoutDelegate delegate = new AllUiElementsLayoutDelegate();
    FakeNavigationUiParent parent = new FakeNavigationUiParent(activity);
    FakeNavigationReadyUiState readyState = new FakeNavigationReadyUiState(activity, false);
    FakeActiveGuidanceUiState activePortrait =
        new FakeActiveGuidanceUiState(activity, readyState, false);

    delegate.onEnterNavigationReady(parent, readyState);
    delegate.onEnterActiveGuidance(parent, readyState, activePortrait);

    ConstraintLayout root = (ConstraintLayout) parent.getCurrentLayout();
    assertThat(root).isNotNull();
    assertThat(activePortrait.getEtaCard().getParent()).isSameInstanceAs(root);
    assertThat(activePortrait.getTripProgressBar().getParent()).isNotNull();
    assertThat(activePortrait.getSpeedWidget().getParent()).isNotNull();

    ConstraintLayout.LayoutParams portraitViewportLp =
        (ConstraintLayout.LayoutParams) activePortrait.getViewport().getLayoutParams();
    assertThat(portraitViewportLp.startToStart).isEqualTo(ConstraintLayout.LayoutParams.PARENT_ID);
    assertThat(portraitViewportLp.bottomToTop).isEqualTo(activePortrait.getEtaCard().getId());

    // Portrait -> wide mode via onSizeChanged using the same attached state views
    activePortrait.setWideMode(true);
    delegate.onSizeChanged(parent, activePortrait);
    Guideline guideline = findHalfwayGuideline(root);
    assertThat(guideline).isNotNull();
    ConstraintLayout.LayoutParams wideViewportLp =
        (ConstraintLayout.LayoutParams) activePortrait.getViewport().getLayoutParams();
    assertThat(wideViewportLp.startToStart).isEqualTo(guideline.getId());
    assertThat(wideViewportLp.bottomToBottom).isEqualTo(ConstraintLayout.LayoutParams.PARENT_ID);
    activePortrait.setWideMode(false);

    delegate.onLeaveActiveGuidance(parent, activePortrait, readyState);
    assertThat(activePortrait.getEtaCard().getParent()).isNull();
    assertThat(activePortrait.getTripProgressBar().getParent()).isNull();
    assertThat(activePortrait.getSpeedWidget().getParent()).isNull();

    assertDelegateStateMachine(new AllUiElementsLayoutDelegate(), /* wideMode= */ false);
    assertDelegateStateMachine(new AllUiElementsLayoutDelegate(), /* wideMode= */ true);
  }

  @Test
  public void bottomSheetLayoutDelegate_expandsAndCollapsesBottomSheetOnClick() {
    BottomSheetLayoutDelegate delegate = new BottomSheetLayoutDelegate();
    FakeNavigationUiParent parent = new FakeNavigationUiParent(activity);
    FakeNavigationReadyUiState readyState = new FakeNavigationReadyUiState(activity, false);
    FakeActiveGuidanceUiState activeState =
        new FakeActiveGuidanceUiState(activity, readyState, false);

    delegate.onEnterNavigationReady(parent, readyState);
    delegate.onEnterActiveGuidance(parent, readyState, activeState);

    ConstraintLayout root = (ConstraintLayout) parent.getCurrentLayout();
    assertThat(root).isNotNull();

    View bottomSheet = findBottomSheet(root);
    assertThat(bottomSheet).isNotNull();
    int collapsedHeight = bottomSheet.getLayoutParams().height;
    assertThat(collapsedHeight).isGreaterThan(0);

    // First click expands bottom sheet
    bottomSheet.performClick();
    assertThat(bottomSheet.getLayoutParams().height).isGreaterThan(collapsedHeight);

    // Second click collapses bottom sheet back to original height
    bottomSheet.performClick();
    assertThat(bottomSheet.getLayoutParams().height).isEqualTo(collapsedHeight);

    assertDelegateStateMachine(new BottomSheetLayoutDelegate(), /* wideMode= */ false);
  }

  @Test
  public void bottomSheetLandscapeLayoutDelegate_adaptsBottomSheetAndPromptInLandscape() {
    assertDelegateStateMachine(new BottomSheetLandscapeLayoutDelegate(), /* wideMode= */ false);

    int originalOrientation = activity.getResources().getConfiguration().orientation;
    activity.getResources().getConfiguration().orientation = Configuration.ORIENTATION_LANDSCAPE;
    try {
      BottomSheetLandscapeLayoutDelegate delegate = new BottomSheetLandscapeLayoutDelegate();
      FakeNavigationUiParent parent = new FakeNavigationUiParent(activity);
      FakeNavigationReadyUiState readyState = new FakeNavigationReadyUiState(activity, true);
      FakeActiveGuidanceUiState activeState =
          new FakeActiveGuidanceUiState(activity, readyState, true);

      delegate.onEnterNavigationReady(parent, readyState);
      delegate.onEnterActiveGuidance(parent, readyState, activeState);

      ConstraintLayout root = (ConstraintLayout) parent.getCurrentLayout();
      assertThat(root).isNotNull();
      View bottomSheet = findBottomSheet(root);
      assertThat(bottomSheet).isNotNull();
      int collapsedHeight = bottomSheet.getLayoutParams().height;

      View prompt = new View(activity);
      prompt.setId(View.generateViewId());
      delegate.onShowPrompt(parent, prompt);

      // Collapsed landscape: prompt anchored above bottom sheet
      ConstraintLayout.LayoutParams collapsedPromptLp =
          (ConstraintLayout.LayoutParams) prompt.getLayoutParams();
      assertThat(collapsedPromptLp.bottomToTop).isEqualTo(bottomSheet.getId());

      // First click expands bottom sheet to turn card top and anchors prompt to PARENT_ID
      bottomSheet.performClick();
      ConstraintLayout.LayoutParams expandedSheetLp =
          (ConstraintLayout.LayoutParams) bottomSheet.getLayoutParams();
      ConstraintLayout.LayoutParams expandedPromptLp =
          (ConstraintLayout.LayoutParams) prompt.getLayoutParams();
      assertThat(expandedSheetLp.topToTop).isEqualTo(activeState.getTurnCard().getId());
      assertThat(expandedSheetLp.height).isEqualTo(ConstraintLayout.LayoutParams.MATCH_CONSTRAINT);
      assertThat(expandedPromptLp.bottomToBottom)
          .isEqualTo(ConstraintLayout.LayoutParams.PARENT_ID);

      // Second click collapses bottom sheet and re-anchors prompt above bottom sheet
      bottomSheet.performClick();
      ConstraintLayout.LayoutParams recollapsedSheetLp =
          (ConstraintLayout.LayoutParams) bottomSheet.getLayoutParams();
      ConstraintLayout.LayoutParams recollapsedPromptLp =
          (ConstraintLayout.LayoutParams) prompt.getLayoutParams();
      assertThat(recollapsedSheetLp.topToTop).isEqualTo(ConstraintLayout.LayoutParams.UNSET);
      assertThat(recollapsedSheetLp.height).isEqualTo(collapsedHeight);
      assertThat(recollapsedPromptLp.bottomToTop).isEqualTo(bottomSheet.getId());

      delegate.onHidePrompt(parent, prompt);
      assertThat(prompt.getParent()).isNull();
    } finally {
      activity.getResources().getConfiguration().orientation = originalOrientation;
    }

    assertDelegateStateMachine(new BottomSheetLandscapeLayoutDelegate(), /* wideMode= */ true);
  }
}

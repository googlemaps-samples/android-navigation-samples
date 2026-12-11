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
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import com.example.navtesting.NavDelegateReflection
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.model.MapStyleOptions
import java.lang.reflect.Modifier
import org.robolectric.Robolectric
import org.robolectric.android.controller.ActivityController

/** Lifecycle handle returned by [buildMapDemoController] for Robolectric activity tests. */
internal data class MapDemoHandle<T : FragmentActivity>(
  val controller: ActivityController<T>,
  val activity: T,
  val map: GoogleMap,
)

/**
 * Builds and sets up a `map-sample` demo activity, returning its [ActivityController], activity
 * instance, and extracted [GoogleMap] so tests can drive lifecycle transitions cleanly.
 */
internal inline fun <reified T : FragmentActivity> buildMapDemoController(
  useNavFlavor: Boolean,
  savedInstanceState: Bundle? = null,
): MapDemoHandle<T> = buildMapDemoController(T::class.java, useNavFlavor, savedInstanceState)

internal fun <T : FragmentActivity> buildMapDemoController(
  activityClass: Class<T>,
  useNavFlavor: Boolean,
  savedInstanceState: Bundle? = null,
): MapDemoHandle<T> {
  val intent =
    Intent(ApplicationProvider.getApplicationContext(), activityClass).apply {
      putExtra(ActivityIntents.EXTRA_SHOULD_USE_NAVIGATION_FLAVOR_FOR_DEMO, useNavFlavor)
    }
  val controller = Robolectric.buildActivity(activityClass, intent)
  if (savedInstanceState != null) {
    controller.setup(savedInstanceState)
  } else {
    controller.setup()
  }
  val activity = controller.get()
  val fragment =
    activity.supportFragmentManager.findFragmentById(R.id.map)
      ?: activity.supportFragmentManager.findFragmentByTag("map")
  val map = NavDelegateReflection.extractActivityMap(fragment)
  return MapDemoHandle(controller, activity, map)
}

/** Launches a `map-sample` demo activity in either Maps (`false`) or Navigation (`true`) flavor. */
internal inline fun <reified T : FragmentActivity> launchMapDemo(
  useNavFlavor: Boolean
): Pair<T, GoogleMap> = launchMapDemo(T::class.java, useNavFlavor)

internal fun <T : FragmentActivity> launchMapDemo(
  activityClass: Class<T>,
  useNavFlavor: Boolean,
): Pair<T, GoogleMap> {
  val handle = buildMapDemoController(activityClass, useNavFlavor)
  return handle.activity to handle.map
}

/** Extracts the raw JSON string held inside a [MapStyleOptions] instance for exact comparison. */
internal fun extractMapStyleJson(options: MapStyleOptions?): String? {
  if (options == null) return null
  val jsonField =
    MapStyleOptions::class.java.declaredFields.first { field ->
      field.type == String::class.java && !Modifier.isStatic(field.modifiers)
    }
  jsonField.isAccessible = true
  return jsonField.get(options) as? String
}

/*
 * Copyright 2024 Google LLC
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

// Top-level build file where you can add configuration options common to all sub-projects/modules.

plugins {
    alias(libs.plugins.android.application) apply false
    // Required on the root classpath so AGP 9.2's built-in Kotlin support uses Kotlin 2.4.21
    // (which can read Kotlin 2.4 metadata in Places SDK 6.0.2) instead of AGP's bundled Kotlin 2.2.10.
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.kotlin.power.assert) apply false
    alias(libs.plugins.maps.secrets) apply false
}

allprojects {
    // Required: you must exclude the Google Play services Maps SDK from
    // your transitive dependencies. This ensures there won't be
    // multiple copies of Google Maps SDK in your binary, as Navigation SDK
    // already bundles the Google Maps SDK.
    configurations.matching { it.name == "implementation" }.configureEach {
        exclude(group = "com.google.android.gms", module = "play-services-maps")
    }
}

tasks.register<Delete>("clean") {
    delete(layout.buildDirectory)
}

package com.example.navigationapidemo.pickuprepro

import android.os.Handler
import android.os.Looper
import com.google.android.gms.maps.model.LatLng
import com.google.android.libraries.navigation.Navigator
import com.google.android.libraries.navigation.SimulationOptions
import com.google.maps.android.SphericalUtil

internal class PickupSimulator {

    private val handler = Handler(Looper.getMainLooper())
    private var walkGeneration = 0

    fun placeStart(navigator: Navigator, parking: LatLng) {
        walkGeneration++
        navigator.simulator.setUserLocation(
            SphericalUtil.computeOffset(parking, START_DISTANCE_METERS, START_HEADING_SOUTH)
        )
    }

    fun drive(navigator: Navigator) {
        navigator.simulator.simulateLocationsAlongExistingRoute(
            SimulationOptions().speedMultiplier(RIDE_SPEED_MULTIPLIER)
        )
    }

    fun walk(navigator: Navigator?, path: List<LatLng>?) {
        if (navigator == null || path.isNullOrEmpty()) return
        val generation = ++walkGeneration
        val total = SphericalUtil.computeLength(path)
        var walkedMeters = 0.0
        val step = object : Runnable {
            override fun run() {
                if (generation != walkGeneration) return
                navigator.simulator.setUserLocation(pointAt(path, walkedMeters))
                if (walkedMeters >= total) return
                walkedMeters += if (walkedMeters < WALKING_PACE_METERS) WALKING_PACE_STEP_METERS else FAST_STEP_METERS
                handler.postDelayed(this, WALK_STEP_MS)
            }
        }
        handler.post(step)
    }

    fun stop() {
        walkGeneration++
        handler.removeCallbacksAndMessages(null)
    }

    private fun pointAt(path: List<LatLng>, meters: Double): LatLng {
        var remaining = meters
        path.zipWithNext().forEach { (from, to) ->
            val length = SphericalUtil.computeDistanceBetween(from, to)
            if (remaining < length) return SphericalUtil.interpolate(from, to, remaining / length)
            remaining -= length
        }
        return path.last()
    }

    private companion object {
        const val START_DISTANCE_METERS = 300.0
        const val START_HEADING_SOUTH = 180.0
        const val RIDE_SPEED_MULTIPLIER = 2f
        const val WALKING_PACE_STEP_METERS = 0.5
        const val FAST_STEP_METERS = 1.5
        const val WALKING_PACE_METERS = 30.0
        const val WALK_STEP_MS = 400L
    }
}

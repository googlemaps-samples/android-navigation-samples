package com.example.navigationapidemo.pickuprepro

import android.content.Context
import android.util.Log
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.model.Dot
import com.google.android.gms.maps.model.Gap
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.Polyline
import com.google.android.gms.maps.model.PolylineOptions
import com.google.android.gms.maps.model.RoundCap

internal class OrderFlowPathRenderer {

    private var polyline: Polyline? = null

    fun render(
        context: Context,
        map: GoogleMap,
        points: List<LatLng>,
        color: Int = ReproColors.SURFACE_DARK_INTENSE,
        widthDp: Int = 4,
        gapDp: Int = 8,
    ) {
        clear()
        if (points.size < MIN_POINTS) return
        val density = context.resources.displayMetrics.density
        polyline = runCatching {
            map.addPolyline(
                PolylineOptions()
                    .addAll(points)
                    .color(color)
                    .width(widthDp * density)
                    .startCap(RoundCap())
                    .endCap(RoundCap())
                    .pattern(listOf(Dot(), Gap(gapDp * density)))
            )
        }.onFailure { Log.e(TAG, "Unable to draw path", it) }.getOrNull()
    }

    fun clear() {
        polyline?.remove()
        polyline = null
    }

    private companion object {
        const val TAG = "OrderFlowPathRenderer"
        const val MIN_POINTS = 2
    }
}

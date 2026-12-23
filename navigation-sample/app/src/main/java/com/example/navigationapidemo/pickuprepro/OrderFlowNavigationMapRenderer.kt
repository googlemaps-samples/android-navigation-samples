package com.example.navigationapidemo.pickuprepro

import android.util.Log
import com.google.android.gms.maps.CameraUpdate
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.LatLngBounds
import com.google.android.gms.maps.model.Marker
import com.google.android.gms.maps.model.MarkerOptions

internal class OrderFlowNavigationMapRenderer {

    private val markers = mutableListOf<Marker>()

    fun render(
        map: GoogleMap,
        provider: ReachPickupMarkerProvider?,
        onMarkerClick: (Marker) -> Boolean,
    ) {
        clear()
        provider?.getMapMarkers().orEmpty().forEach { markerData ->
            val position = markerData.position ?: return@forEach
            val bitmap = markerData.bitmap ?: return@forEach
            val options = MarkerOptions()
                .position(position)
                .title(markerData.title)
                .anchor(MARKER_ANCHOR_U, MARKER_ANCHOR_V)
                .rotation(markerData.rotation ?: 0f)
                .icon(BitmapDescriptorFactory.fromBitmap(bitmap))
            options.zIndex(markerData.zIndex ?: DEFAULT_MARKER_Z_INDEX)
            runCatching { map.addMarker(options) }
                .getOrNull()
                ?.also {
                    it.tag = markerData.id
                    markers.add(it)
                }
        }
        map.setOnMarkerClickListener(onMarkerClick)
    }

    fun fitToMarkers(
        map: GoogleMap,
        provider: ReachPickupMarkerProvider?,
        visibleWidthPx: Int,
        visibleHeightPx: Int,
        maxBoundsPaddingPx: Int,
        fallbackZoom: Float,
        coveredHeightPx: Int = 0,
        extraPoints: List<LatLng> = emptyList(),
        allowSinglePointFallback: Boolean = true,
    ) {
        val points = (provider?.getMapMarkers().orEmpty().mapNotNull { it.position } + extraPoints)
            .distinctBy { it.latitude to it.longitude }
        if (points.isEmpty()) return
        if (points.size == 1) {
            if (!allowSinglePointFallback) return
            moveIntoVisibleStrip(map, CameraUpdateFactory.newLatLngZoom(points.first(), fallbackZoom), coveredHeightPx)
            return
        }
        val requiredDim = minOf(visibleHeightPx, visibleWidthPx)
        val boundsPadding = if (requiredDim > 0) {
            minOf(maxBoundsPaddingPx, (requiredDim * BOUNDS_PADDING_RATIO).toInt())
        } else {
            0
        }
        val bounds = LatLngBounds.Builder().apply { points.forEach(::include) }.build()
        runCatching {
            moveIntoVisibleStrip(
                map,
                CameraUpdateFactory.newLatLngBounds(bounds, visibleWidthPx, visibleHeightPx, boundsPadding.coerceAtLeast(0)),
                coveredHeightPx,
            )
        }.onFailure { error ->
            Log.i(TAG, "Bounds fit failed (${error.message}); falling back to a fixed zoom")
            runCatching {
                moveIntoVisibleStrip(map, CameraUpdateFactory.newLatLngZoom(points.first(), fallbackZoom), coveredHeightPx)
            }
        }
    }

    private fun moveIntoVisibleStrip(map: GoogleMap, update: CameraUpdate, coveredHeightPx: Int) {
        map.moveCamera(update)
        if (coveredHeightPx <= 0) return
        map.moveCamera(CameraUpdateFactory.scrollBy(0f, coveredHeightPx / CENTRE_DIVISOR))
    }

    fun clear() {
        markers.forEach(Marker::remove)
        markers.clear()
    }

    private companion object {
        const val TAG = "OrderFlowNavMapRenderer"
        const val BOUNDS_PADDING_RATIO = 0.2f
        const val CENTRE_DIVISOR = 2f
        const val MARKER_ANCHOR_U = 0.5f
        const val MARKER_ANCHOR_V = 1f
        const val DEFAULT_MARKER_Z_INDEX = 2f
    }
}

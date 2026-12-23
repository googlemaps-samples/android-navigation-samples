package com.example.navigationapidemo.pickuprepro

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.example.navigationapidemo.R
import com.google.android.gms.maps.model.LatLng

data class ZMapMarkerData(
    val id: String?,
    val position: LatLng?,
    val bitmap: Bitmap?,
    val zIndex: Float? = null,
    val title: String? = null,
    val rotation: Float? = null,
)

class ReachPickupMarkerProvider(
    private val showParkingSpot: Boolean = false,
) {

    private val markersList = arrayListOf<ZMapMarkerData>()
    private var hasParkingSpot = false

    companion object {
        const val ACTIVE_PICKUP = "active_pickup"
        const val PARKING_SPOT = "parking_spot"
        private const val PARKING_SPOT_Z_INDEX = 3f
        private const val DEFAULT_CIRCLE_SIZE_DP = 40
        private const val DEFAULT_TIP_SIZE_DP = 20
        private const val RESTAURANT_CIRCLE_SIZE_DP = 54
        private const val RESTAURANT_ICON_BOOST = 1.3f
        private const val DEFAULT_ICON_SP = 18f

        fun shouldRenderMarker(markerId: String?, showParkingSpot: Boolean) =
            showParkingSpot || markerId != PARKING_SPOT
    }

    fun createMarkers(context: Context, markers: List<MarkerData>?) {
        markersList.clear()
        hasParkingSpot = markers?.any { it.id == PARKING_SPOT } == true
        markers?.filter {
            it.latitude != null && it.longitude != null && shouldRenderMarker(it.id, showParkingSpot)
        }?.forEach { markerData ->
            val view = createMarkerView(context, markerData)
            markersList.add(
                ZMapMarkerData(
                    id = markerData.id,
                    position = LatLng(markerData.latitude ?: 0.0, markerData.longitude ?: 0.0),
                    bitmap = createDefaultBitmapForMarker(view),
                    zIndex = if (markerData.id == PARKING_SPOT) PARKING_SPOT_Z_INDEX else null,
                )
            )
        }
    }

    private fun isParkingRestaurant(markerId: String?) = hasParkingSpot && markerId == ACTIVE_PICKUP

    private fun createMarkerView(context: Context, markerData: MarkerData): View {
        val view = LayoutInflater.from(context).inflate(R.layout.item_order_marker, null, false)
        val circleFrame = view.findViewById<FrameLayout>(R.id.circle_layout)
        val tipFrame = view.findViewById<FrameLayout>(R.id.tip_layout)
        val markerScale = if (isParkingRestaurant(markerData.id)) {
            RESTAURANT_CIRCLE_SIZE_DP.toFloat() / DEFAULT_CIRCLE_SIZE_DP
        } else {
            1f
        }
        if (markerScale != 1f) {
            circleFrame.resize(context.dp(Math.round(DEFAULT_CIRCLE_SIZE_DP * markerScale)))
            tipFrame.resize(context.dp(Math.round(DEFAULT_TIP_SIZE_DP * markerScale)))
        }
        view.findViewById<TextView>(R.id.marker_icon).apply {
            text = markerData.glyph
            setTextSize(
                TypedValue.COMPLEX_UNIT_SP,
                DEFAULT_ICON_SP * markerScale * if (markerScale != 1f) RESTAURANT_ICON_BOOST else 1f,
            )
        }
        return view
    }

    private fun View.resize(sizePx: Int) {
        layoutParams = (layoutParams as LinearLayout.LayoutParams).apply {
            width = sizePx
            height = sizePx
        }
    }

    private fun Context.dp(value: Int) = Math.round(value * resources.displayMetrics.density)

    private fun createDefaultBitmapForMarker(view: View): Bitmap {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        val bitmap = Bitmap.createBitmap(view.measuredWidth, view.measuredHeight, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        return bitmap
    }

    fun getMapMarkers(): MutableList<ZMapMarkerData> = markersList
}

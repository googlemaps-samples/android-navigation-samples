package com.example.navigationapidemo.pickuprepro

import com.google.android.gms.maps.model.LatLng
import com.google.maps.android.PolyUtil
import com.google.maps.android.SphericalUtil

data class MarkerData(
    val id: String?,
    val latitude: Double?,
    val longitude: Double?,
    val glyph: String,
)

data class OrderMapData(
    val markers: List<MarkerData>,
    val parkingWalkPolyline: String?,
)

data class WalkScreenData(
    val title: String?,
    val subtitle: String?,
)

data class OrderPageResponse(
    val orderId: String,
    val mapData: OrderMapData,
    val walkScreen: WalkScreenData,
)

internal object ReproOrder {

    private const val RESTAURANT_LAT = 12.97322
    private const val RESTAURANT_LNG = 77.64116
    private const val PARKING_DISTANCE_METERS = 300.0
    private const val PARKING_HEADING = 45.0
    const val ORDER_ID = "repro_order_1"

    val restaurant = LatLng(RESTAURANT_LAT, RESTAURANT_LNG)
    val parking: LatLng = SphericalUtil.computeOffset(restaurant, PARKING_DISTANCE_METERS, PARKING_HEADING)

    fun build(): OrderPageResponse {
        val walkPath = listOf(parking, SphericalUtil.interpolate(parking, restaurant, 0.5), restaurant)
        return OrderPageResponse(
            orderId = ORDER_ID,
            mapData = OrderMapData(
                markers = listOf(
                    MarkerData(ReachPickupMarkerProvider.ACTIVE_PICKUP, restaurant.latitude, restaurant.longitude, "\uD83C\uDF74"),
                    MarkerData(ReachPickupMarkerProvider.PARKING_SPOT, parking.latitude, parking.longitude, "\uD83D\uDEF5"),
                ),
                parkingWalkPolyline = PolyUtil.encode(walkPath),
            ),
            walkScreen = WalkScreenData(
                title = "Walk to the restaurant",
                subtitle = "Park your bike and walk to the restaurant",
            ),
        )
    }
}

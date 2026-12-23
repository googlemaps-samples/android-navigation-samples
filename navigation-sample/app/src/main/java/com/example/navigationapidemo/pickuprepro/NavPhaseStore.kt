package com.example.navigationapidemo.pickuprepro

internal object NavPhaseStore {

    private val walkingPickupKeys = hashSetOf<String>()

    fun isWalking(pickupKey: String?): Boolean = pickupKey != null && walkingPickupKeys.contains(pickupKey)

    fun markWalking(pickupKey: String): Boolean = walkingPickupKeys.add(pickupKey)

    fun clear(pickupKey: String): Boolean = walkingPickupKeys.remove(pickupKey)

    private val parkedPickupKeys = hashSetOf<String>()

    fun isParked(pickupKey: String?): Boolean = pickupKey != null && parkedPickupKeys.contains(pickupKey)

    fun markParked(pickupKey: String): Boolean = parkedPickupKeys.add(pickupKey)

    fun reset() {
        walkingPickupKeys.clear()
        parkedPickupKeys.clear()
    }
}

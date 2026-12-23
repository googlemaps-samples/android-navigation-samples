package com.example.navigationapidemo.pickuprepro

internal class WalkingDetector(
    private val distanceMeters: (from: Ping, to: Ping) -> Float
) {

    data class Ping(
        val latitude: Double,
        val longitude: Double,
        val timeMs: Long,
        val speedMps: Float?,
    )

    private var previous: Ping? = null
    private var walkingSinceMs: Long? = null

    fun add(ping: Ping): Boolean {
        val last = previous
        if (last != null && ping.timeMs <= last.timeMs) return false
        previous = ping
        val speed = ping.speedMps?.takeIf { it > 0f } ?: derivedSpeed(last, ping)
        if (speed == null || speed < MIN_WALKING_SPEED_MPS || speed > MAX_WALKING_SPEED_MPS) {
            walkingSinceMs = null
            return false
        }
        val since = walkingSinceMs
            ?.takeIf { last != null && ping.timeMs - last.timeMs <= MAX_PING_GAP_MS }
            ?: ping.timeMs
        walkingSinceMs = since
        return ping.timeMs - since >= REQUIRED_WALKING_MS
    }

    fun reset() {
        previous = null
        walkingSinceMs = null
    }

    private fun derivedSpeed(last: Ping?, ping: Ping): Float? {
        if (last == null) return null
        return distanceMeters(last, ping) / ((ping.timeMs - last.timeMs) / MILLIS_PER_SECOND)
    }

    private companion object {
        const val REQUIRED_WALKING_MS = 3_000L
        const val MAX_PING_GAP_MS = 3_000L
        const val MIN_WALKING_SPEED_MPS = 0.5f
        const val MAX_WALKING_SPEED_MPS = 2.0f
        const val MILLIS_PER_SECOND = 1000f
    }
}

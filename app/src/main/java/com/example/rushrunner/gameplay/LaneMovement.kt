package com.example.rushrunner.gameplay

import kotlin.math.abs
import kotlin.math.exp

internal enum class LaneDirection(val step: Int) {
    LEFT(-1),
    RIGHT(1),
}

internal class LaneMovement {
    var targetLane: Int = CENTER_LANE
        private set

    var currentX: Float = 0f
        private set

    var velocityX: Float = 0f
        private set

    val targetX: Float
        get() = targetLane * LANE_WIDTH_METERS

    val bankFactor: Float
        get() = (velocityX / PEAK_LATERAL_SPEED_MPS).coerceIn(-1f, 1f)

    val isSwitching: Boolean
        get() = currentX != targetX || velocityX != 0f

    fun requestMove(direction: LaneDirection): Boolean {
        val nextLane = (targetLane + direction.step).coerceIn(MIN_LANE, MAX_LANE)
        if (nextLane == targetLane) return false

        targetLane = nextLane
        val d0 = currentX.toDouble() - targetX.toDouble()
        val v0 = velocityX.toDouble()
        // If already moving rapidly toward the new target, clamp speed so the spring never overshoots.
        if (d0 * v0 < 0.0 && abs(v0) > SPRING_OMEGA * abs(d0)) {
            val maxSpeed = SPRING_OMEGA * abs(d0)
            velocityX = (if (d0 < 0.0) maxSpeed else -maxSpeed).toFloat()
        }
        return true
    }

    fun advance(elapsedNanos: Long) {
        if (elapsedNanos <= 0L || !isSwitching) return

        val dtSeconds = elapsedNanos.toDouble() / NANOS_PER_SECOND
        if (dtSeconds >= INSTANT_SETTLE_SECONDS) {
            currentX = targetX
            velocityX = 0f
            return
        }

        val target = targetX.toDouble()
        val d0 = currentX.toDouble() - target
        val v0 = velocityX.toDouble()
        val c1 = v0 + SPRING_OMEGA * d0
        val decay = exp(-SPRING_OMEGA * dtSeconds)
        val nextD = (d0 + c1 * dtSeconds) * decay
        val nextV = (v0 - SPRING_OMEGA * c1 * dtSeconds) * decay

        if (abs(nextD) <= SETTLE_DISTANCE_METERS && abs(nextV) <= SETTLE_VELOCITY_MPS) {
            currentX = targetX
            velocityX = 0f
            return
        }

        val minX = MIN_LANE * LANE_WIDTH_METERS
        val maxX = MAX_LANE * LANE_WIDTH_METERS
        currentX = (target + nextD).toFloat().coerceIn(minX, maxX)
        velocityX = nextV.toFloat()
    }

    fun reset() {
        targetLane = CENTER_LANE
        currentX = 0f
        velocityX = 0f
    }

    companion object {
        const val MIN_LANE = -1
        const val CENTER_LANE = 0
        const val MAX_LANE = 1
        const val LANE_COUNT = EndlessTrack.LANE_COUNT
        const val LANE_WIDTH_METERS = EndlessTrack.LANE_WIDTH_METERS
        const val SPRING_OMEGA = 22.0
        const val PEAK_LATERAL_SPEED_MPS = (LANE_WIDTH_METERS * SPRING_OMEGA / Math.E).toFloat()

        private const val NANOS_PER_SECOND = 1_000_000_000.0
        private const val SETTLE_DISTANCE_METERS = 0.002
        private const val SETTLE_VELOCITY_MPS = 0.02
        private const val INSTANT_SETTLE_SECONDS = 2.0
    }
}

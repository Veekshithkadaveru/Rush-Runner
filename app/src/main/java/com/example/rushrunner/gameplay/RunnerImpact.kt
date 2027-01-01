package com.example.rushrunner.gameplay

import kotlin.math.roundToLong
import kotlin.math.sqrt

/** Motion after a collision, timed independently of the frozen course. */
internal class RunnerImpact(
    val obstacle: ObstacleInstance,
    private val contactHeightMeters: Float,
    verticalSpeedMetersPerSecond: Double,
) {
    // The hit breaks takeoff momentum. A runner already dropping keeps that speed.
    private val fallSpeed = (-verticalSpeedMetersPerSecond).coerceAtLeast(MIN_FALL_SPEED)
    private val gravity = JumpMovement.GRAVITY_METERS_PER_SECOND_SQUARED
    private val fallSeconds = 2.0 * contactHeightMeters /
        (fallSpeed + sqrt(fallSpeed * fallSpeed + 2.0 * gravity * contactHeightMeters))
    val fallDurationNanos = (fallSeconds * NANOS_PER_SECOND).roundToLong()

    var elapsedNanos = 0L
        private set

    val wasAirborne: Boolean
        get() = fallDurationNanos > 0L

    val hasLanded: Boolean
        get() = elapsedNanos >= fallDurationNanos

    val groundedNanos: Long
        get() = (elapsedNanos - fallDurationNanos).coerceAtLeast(0L)

    val fallProgress: Double
        get() = if (hasLanded) 1.0 else elapsedNanos.toDouble() / fallDurationNanos

    val heightMeters: Float
        get() {
            if (hasLanded) return 0f
            val seconds = elapsedNanos / NANOS_PER_SECOND
            return (contactHeightMeters - fallSpeed * seconds - 0.5 * gravity * seconds * seconds)
                .toFloat().coerceAtLeast(0f)
        }

    fun advance(elapsedNanos: Long) {
        this.elapsedNanos += elapsedNanos.coerceIn(0L, RunnerMovement.MAX_FRAME_NANOS)
    }

    private companion object {
        const val MIN_FALL_SPEED = 1.0
        const val NANOS_PER_SECOND = 1_000_000_000.0
    }
}

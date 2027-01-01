package com.example.rushrunner.gameplay

import kotlin.math.sqrt

internal class JumpMovement {
    var isAirborne = false
        private set

    var landingRemainderNanos = 0L
        private set

    private var flightNanos = 0L
    private var stepHeightMeters = 0.0
    private var stepSpeedMetersPerSecond = 0.0

    private val secondsSinceStep: Double
        get() = (flightNanos % STEP_NANOS) / NANOS_PER_SECOND

    val verticalSpeedMetersPerSecond: Double
        get() = stepSpeedMetersPerSecond - GRAVITY_METERS_PER_SECOND_SQUARED * secondsSinceStep

    val heightMeters: Float
        get() {
            if (!isAirborne) return 0f
            // Sample the remainder of the current step without advancing the simulation.
            return heightAfter(secondsSinceStep).coerceAtLeast(0.0).toFloat()
        }

    val flightProgress: Float
        get() = flightNanos.toFloat() / FLIGHT_DURATION_NANOS

    fun requestJump(): Boolean {
        if (isAirborne) return false

        isAirborne = true
        flightNanos = 0L
        stepHeightMeters = 0.0
        stepSpeedMetersPerSecond = TAKEOFF_SPEED_METERS_PER_SECOND
        landingRemainderNanos = 0L
        return true
    }

    /** Reports contact once and leaves the unused frame time available for the landing pose. */
    fun advance(elapsedNanos: Long): Boolean {
        landingRemainderNanos = 0L
        if (!isAirborne || elapsedNanos <= 0L) return false

        val frameNanos = elapsedNanos.coerceAtMost(MAX_ADVANCE_NANOS)
        val nanosUntilContact = FLIGHT_DURATION_NANOS - flightNanos
        if (frameNanos >= nanosUntilContact) {
            flightNanos = FLIGHT_DURATION_NANOS
            stepHeightMeters = 0.0
            stepSpeedMetersPerSecond = 0.0
            isAirborne = false
            landingRemainderNanos = frameNanos - nanosUntilContact
            return true
        }

        val previousStep = flightNanos / STEP_NANOS
        flightNanos += frameNanos
        val steps = (flightNanos / STEP_NANOS - previousStep).toInt()
        repeat(steps) {
            stepHeightMeters = heightAfter(STEP_SECONDS)
            stepSpeedMetersPerSecond -= GRAVITY_METERS_PER_SECOND_SQUARED * STEP_SECONDS
        }
        return false
    }

    fun reset() {
        isAirborne = false
        landingRemainderNanos = 0L
        flightNanos = 0L
        stepHeightMeters = 0.0
        stepSpeedMetersPerSecond = 0.0
    }

    private fun heightAfter(seconds: Double): Double =
        stepHeightMeters + stepSpeedMetersPerSecond * seconds -
            0.5 * GRAVITY_METERS_PER_SECOND_SQUARED * seconds * seconds

    companion object {
        private const val NANOS_PER_SECOND = 1_000_000_000.0
        private const val STEP_NANOS = 5_000_000L
        private const val STEP_SECONDS = STEP_NANOS / NANOS_PER_SECOND
        private const val MAX_ADVANCE_NANOS = 50_000_000L

        private const val APEX_HEIGHT_METERS = 1.45
        const val FLIGHT_DURATION_NANOS = 800_000_000L
        private const val APEX_TIME_SECONDS = FLIGHT_DURATION_NANOS / (2 * NANOS_PER_SECOND)

        // At the apex the height is half of gravity times the ascent time squared.
        const val GRAVITY_METERS_PER_SECOND_SQUARED =
            2 * APEX_HEIGHT_METERS / (APEX_TIME_SECONDS * APEX_TIME_SECONDS)
        private const val TAKEOFF_SPEED_METERS_PER_SECOND = GRAVITY_METERS_PER_SECOND_SQUARED * APEX_TIME_SECONDS

        /** The first time the current jump arc reaches a height, if it reaches it at all. */
        fun secondsToRiseTo(heightMeters: Double): Double? {
            if (heightMeters > APEX_HEIGHT_METERS) return null
            return APEX_TIME_SECONDS * (1.0 - sqrt(1.0 - heightMeters / APEX_HEIGHT_METERS))
        }
    }
}

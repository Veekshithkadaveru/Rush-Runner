package com.example.rushrunner.gameplay

internal class EndlessTrack {
    var sectionLengthsTravelled = 0L
        private set

    var speedMetersPerSecond: Double = SPEED_METERS_PER_SECOND.toDouble()
        private set

    private var progressNanos = 0L
    private var progressMeters = 0.0
    private var usingVariableSpeed = false
    private var lastFrameNanos = 0L
    private var hasFrameTime = false

    val distanceMeters: Double
        get() = sectionLengthsTravelled * SECTION_LENGTH_METERS.toDouble() + sectionProgressMeters

    private val sectionProgressMeters: Double
        get() = if (usingVariableSpeed) progressMeters else progressNanos.toDouble() / NANOS_PER_METER

    fun setSpeedMetersPerSecond(speed: Double) {
        require(speed.isFinite() && speed > 0.0) { "Invalid track speed: $speed" }
        if (!usingVariableSpeed && speed != SPEED_METERS_PER_SECOND.toDouble()) {
            progressMeters = progressNanos.toDouble() / NANOS_PER_METER
            usingVariableSpeed = true
        }
        speedMetersPerSecond = speed
    }

    fun advance(elapsedNanos: Long) {
        if (elapsedNanos <= 0L) return

        if (!usingVariableSpeed) {
            // Keep the phase of the current section exact even after long runs or large updates.
            progressNanos += elapsedNanos % SECTION_DURATION_NANOS
            sectionLengthsTravelled += elapsedNanos / SECTION_DURATION_NANOS + progressNanos / SECTION_DURATION_NANOS
            progressNanos %= SECTION_DURATION_NANOS
            return
        }

        progressMeters += (elapsedNanos.toDouble() / NANOS_PER_SECOND) * speedMetersPerSecond
        val wraps = (progressMeters / SECTION_LENGTH_METERS).toLong()
        if (wraps > 0L) {
            sectionLengthsTravelled += wraps
            progressMeters -= wraps * SECTION_LENGTH_METERS.toDouble()
        }
    }

    fun resetFrameClock() {
        hasFrameTime = false
    }

    fun reset() {
        sectionLengthsTravelled = 0L
        speedMetersPerSecond = SPEED_METERS_PER_SECOND.toDouble()
        progressNanos = 0L
        progressMeters = 0.0
        usingVariableSpeed = false
        resetFrameClock()
    }

    fun advanceFrame(frameTimeNanos: Long): Long {
        val elapsedNanos = if (hasFrameTime) {
            (frameTimeNanos - lastFrameNanos).coerceIn(0L, MAX_FRAME_NANOS)
        } else {
            0L
        }
        lastFrameNanos = frameTimeNanos
        hasFrameTime = true
        advance(elapsedNanos)
        return elapsedNanos
    }

    // Sections span local Z = [-30, 0]. Recycle the closest slot once its far edge reaches +8 m.
    fun sectionZ(index: Int): Float {
        require(index in 0 until SECTION_COUNT)
        val nearestSlot = (sectionLengthsTravelled % SECTION_COUNT).toInt()
        val offset = (index - nearestSlot + SECTION_COUNT) % SECTION_COUNT
        return (RECYCLE_Z_METERS + sectionProgressMeters - offset * SECTION_LENGTH_METERS).toFloat()
    }

    companion object {
        const val LANE_COUNT = 3
        const val LANE_WIDTH_METERS = 3f
        const val ROAD_WIDTH_METERS = LANE_COUNT * LANE_WIDTH_METERS
        const val SECTION_COUNT = 6
        const val SECTION_LENGTH_METERS = 30f

        const val RECYCLE_Z_METERS = 8f
        const val SPEED_METERS_PER_SECOND = 10L
        private const val NANOS_PER_SECOND = 1_000_000_000.0
        private const val NANOS_PER_METER = 1_000_000_000L / SPEED_METERS_PER_SECOND
        private const val SECTION_DURATION_NANOS = SECTION_LENGTH_METERS.toLong() * NANOS_PER_METER
        private const val MAX_FRAME_NANOS = 50_000_000L
    }
}

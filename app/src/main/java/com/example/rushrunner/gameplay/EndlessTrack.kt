package com.example.rushrunner.gameplay

internal class EndlessTrack {
    var sectionLengthsTravelled = 0L
        private set

    private var progressNanos = 0L
    private var lastFrameNanos = 0L
    private var hasFrameTime = false

    val distanceMeters: Double
        get() = sectionLengthsTravelled * SECTION_LENGTH_METERS.toDouble() + sectionProgressMeters

    private val sectionProgressMeters: Double
        get() = progressNanos.toDouble() / NANOS_PER_METER

    fun advance(elapsedNanos: Long) {
        if (elapsedNanos <= 0L) return

        // Keep the phase of the current section exact even after long runs or large updates.
        progressNanos += elapsedNanos % SECTION_DURATION_NANOS
        sectionLengthsTravelled += elapsedNanos / SECTION_DURATION_NANOS + progressNanos / SECTION_DURATION_NANOS
        progressNanos %= SECTION_DURATION_NANOS
    }

    fun resetFrameClock() {
        hasFrameTime = false
    }

    fun reset() {
        sectionLengthsTravelled = 0L
        progressNanos = 0L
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
        private const val NANOS_PER_METER = 1_000_000_000L / SPEED_METERS_PER_SECOND
        private const val SECTION_DURATION_NANOS = SECTION_LENGTH_METERS.toLong() * NANOS_PER_METER
        private const val MAX_FRAME_NANOS = 50_000_000L
    }
}

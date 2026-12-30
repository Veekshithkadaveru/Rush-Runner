package com.example.rushrunner.gameplay

internal interface DistanceRecordStore {
    fun readBestDistanceMeters(): Long
    fun writeBestDistanceMeters(bestDistanceMeters: Long)
}

internal class InMemoryDistanceRecordStore(initialBestDistanceMeters: Long = 0L) : DistanceRecordStore {
    private var storedBest = initialBestDistanceMeters.coerceAtLeast(0L)

    var writeCount: Int = 0
        private set

    override fun readBestDistanceMeters(): Long = storedBest

    override fun writeBestDistanceMeters(bestDistanceMeters: Long) {
        storedBest = bestDistanceMeters.coerceAtLeast(0L)
        writeCount++
    }
}

internal class BestDistanceTracker(private val store: DistanceRecordStore) {
    var bestDistanceMeters: Long = store.readBestDistanceMeters().coerceAtLeast(0L)
        private set

    /** Records a finished run's whole-metre distance. Only strictly higher values update the store. */
    fun record(distanceMeters: Double): Boolean {
        val wholeMeters = wholeMetersOf(distanceMeters)
        if (wholeMeters <= bestDistanceMeters) return false
        bestDistanceMeters = wholeMeters
        store.writeBestDistanceMeters(wholeMeters)
        return true
    }

    fun reload() {
        bestDistanceMeters = store.readBestDistanceMeters().coerceAtLeast(0L)
    }

    companion object {
        fun wholeMetersOf(distanceMeters: Double): Long =
            if (distanceMeters.isFinite() && distanceMeters > 0.0) distanceMeters.toLong() else 0L
    }
}

internal object RunDifficulty {
    const val BASE_SPEED_METERS_PER_SECOND = EndlessTrack.SPEED_METERS_PER_SECOND.toDouble()
    const val MAX_SPEED_METERS_PER_SECOND = 16.0
    const val RAMP_DISTANCE_METERS = 1_200.0

    /** Gradual linear speed increase from 10 m/s to a 16 m/s cap reached at 1,200 m. */
    fun speedAtDistance(distanceMeters: Double): Double {
        if (!distanceMeters.isFinite() || distanceMeters <= 0.0) return BASE_SPEED_METERS_PER_SECOND
        val progress = (distanceMeters / RAMP_DISTANCE_METERS).coerceIn(0.0, 1.0)
        return BASE_SPEED_METERS_PER_SECOND +
            progress * (MAX_SPEED_METERS_PER_SECOND - BASE_SPEED_METERS_PER_SECOND)
    }
}

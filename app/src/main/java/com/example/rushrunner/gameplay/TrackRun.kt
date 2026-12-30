package com.example.rushrunner.gameplay

internal data class RunResult(
    val distanceMeters: Double,
    val obstacleType: ObstacleType,
    val coinsCollected: Int = 0,
    val bestDistanceMeters: Long = BestDistanceTracker.wholeMetersOf(distanceMeters),
    val isNewBest: Boolean = false,
)

/** The moving track and runner state for one run, frozen at the first collision. */
internal class TrackRun(
    private val patterns: TrackObstaclePatterns = TrackObstaclePatterns(),
    private val coinPlacements: TrackCoinPlacements = TrackCoinPlacements(),
    recordStore: DistanceRecordStore = InMemoryDistanceRecordStore(),
) {
    val track = EndlessTrack()
    val laneMovement = LaneMovement()
    val runnerMovement = RunnerMovement()
    private val collisionChecker = ObstacleCollisionChecker()
    private val coinCollector = CoinCollector()
    private val bestDistanceTracker = BestDistanceTracker(recordStore)

    val obstacles: List<ObstacleInstance>
        get() = patterns.obstacles

    val coins: List<CoinInstance>
        get() = coinPlacements.coins

    val wholeDistanceMeters: Long
        get() = BestDistanceTracker.wholeMetersOf(track.distanceMeters)

    val bestDistanceMeters: Long
        get() = bestDistanceTracker.bestDistanceMeters

    val currentSpeedMetersPerSecond: Double
        get() = track.speedMetersPerSecond

    val runnerHeightMeters: Float
        get() = impact?.heightMeters ?: runnerMovement.heightMeters

    var coinCount: Int = 0
        private set

    var movementTransition = RunnerMovement.Transition.NONE
        private set
    var result: RunResult? = null
        private set
    var impact: RunnerImpact? = null
        private set

    init {
        patterns.reachabilitySpeedProvider = RunDifficulty::speedAtDistance
        patterns.sectionListener = { section, rows ->
            coinPlacements.populateSection(section, rows, track.distanceMeters)
        }
    }

    fun reset() {
        coinCount = 0
        bestDistanceTracker.reload()
        track.reset()
        patterns.trackSpeedMetersPerSecond = RunDifficulty.BASE_SPEED_METERS_PER_SECOND
        laneMovement.reset()
        runnerMovement.reset()
        coinPlacements.clear()
        patterns.reset(track)
        movementTransition = RunnerMovement.Transition.NONE
        impact = null
        result = null
    }

    fun resetFrameClock() {
        track.resetFrameClock()
        runnerMovement.clearPendingInput()
    }

    fun advanceFrame(frameTimeNanos: Long): Long {
        if (result != null) return 0L

        val nextSpeed = RunDifficulty.speedAtDistance(track.distanceMeters)
        track.setSpeedMetersPerSecond(nextSpeed)
        patterns.trackSpeedMetersPerSecond = nextSpeed

        val elapsedNanos = track.advanceFrame(frameTimeNanos)
        laneMovement.advance(elapsedNanos)
        movementTransition = runnerMovement.advance(elapsedNanos)
        patterns.advance(track)
        coinPlacements.advance(track)
        if (elapsedNanos > 0L) {
            val hit = collisionChecker.firstHit(obstacles, laneMovement, runnerMovement)
            if (hit != null) {
                impact = RunnerImpact(hit, runnerMovement.heightMeters, runnerMovement.verticalSpeedMetersPerSecond)
                val isNewBest = bestDistanceTracker.record(track.distanceMeters)
                result = RunResult(
                    distanceMeters = track.distanceMeters,
                    obstacleType = hit.type,
                    coinsCollected = coinCount,
                    bestDistanceMeters = bestDistanceTracker.bestDistanceMeters,
                    isNewBest = isNewBest,
                )
                return elapsedNanos
            }
            coinCount += coinCollector.collectAll(coins, laneMovement, runnerMovement)
        }
        patterns.recycle(track)
        coinPlacements.recycle(track)
        return elapsedNanos
    }

    fun requestLaneMove(direction: LaneDirection): Boolean =
        result == null && laneMovement.requestMove(direction)

    fun requestJump(): Boolean = result == null && runnerMovement.requestJump()

    fun requestSlide(): Boolean = result == null && runnerMovement.requestSlide()

    fun poolSize(type: ObstacleType): Int = patterns.poolSize(type)

    fun coinPoolSize(): Int = coinPlacements.coins.size

    fun writeRunnerBounds(out: Aabb) {
        collisionChecker.writeRunnerBounds(
            laneMovement.currentX, runnerHeightMeters, runnerMovement.collisionHeightMeters, out,
        )
    }
}

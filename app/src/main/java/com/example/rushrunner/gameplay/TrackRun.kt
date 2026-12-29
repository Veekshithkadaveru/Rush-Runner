package com.example.rushrunner.gameplay

internal data class RunResult(
    val distanceMeters: Double,
    val obstacleType: ObstacleType,
)

/** The moving track and runner state for one run, frozen at the first collision. */
internal class TrackRun(private val patterns: TrackObstaclePatterns = TrackObstaclePatterns()) {
    val track = EndlessTrack()
    val laneMovement = LaneMovement()
    val runnerMovement = RunnerMovement()
    private val collisionChecker = ObstacleCollisionChecker()

    val obstacles: List<ObstacleInstance>
        get() = patterns.obstacles

    var movementTransition = RunnerMovement.Transition.NONE
        private set
    var result: RunResult? = null
        private set

    fun reset() {
        track.reset()
        laneMovement.reset()
        runnerMovement.reset()
        patterns.reset(track)
        movementTransition = RunnerMovement.Transition.NONE
        result = null
    }

    fun resetFrameClock() {
        track.resetFrameClock()
        runnerMovement.clearPendingInput()
    }

    fun advanceFrame(frameTimeNanos: Long): Long {
        if (result != null) return 0L

        val elapsedNanos = track.advanceFrame(frameTimeNanos)
        laneMovement.advance(elapsedNanos)
        movementTransition = runnerMovement.advance(elapsedNanos)
        patterns.advance(track)
        if (elapsedNanos > 0L) {
            val hit = collisionChecker.firstHit(obstacles, laneMovement, runnerMovement)
            if (hit != null) {
                result = RunResult(track.distanceMeters, hit.type)
                return elapsedNanos
            }
        }
        patterns.recycle(track)
        return elapsedNanos
    }

    fun requestLaneMove(direction: LaneDirection): Boolean =
        result == null && laneMovement.requestMove(direction)

    fun requestJump(): Boolean = result == null && runnerMovement.requestJump()

    fun requestSlide(): Boolean = result == null && runnerMovement.requestSlide()

    fun poolSize(type: ObstacleType): Int = patterns.poolSize(type)

    fun writeRunnerBounds(out: Aabb) {
        collisionChecker.writeRunnerBounds(
            laneMovement.currentX, runnerMovement.heightMeters, runnerMovement.collisionHeightMeters, out,
        )
    }
}

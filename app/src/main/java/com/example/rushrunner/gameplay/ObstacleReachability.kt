package com.example.rushrunner.gameplay

import kotlin.math.abs

internal data class PatternObstacle(val lane: Int, val type: ObstacleType) {
    init {
        require(lane in LaneMovement.MIN_LANE..LaneMovement.MAX_LANE) { "Invalid obstacle lane: $lane" }
    }
}

/** Distance traveled by the runner when the centers of these obstacles reach Z = 0. */
internal data class ObstacleRow(val distanceMeters: Double, val obstacles: List<PatternObstacle>) {
    init {
        require(distanceMeters.isFinite() && distanceMeters >= 0.0) { "Invalid row distance: $distanceMeters" }
        require(obstacles.distinctBy { it.lane }.size == obstacles.size) { "A row can place one obstacle per lane" }
    }
}

/** Finds a route that visits settled lanes and clears the swept contact window of every row. */
internal object ObstacleReachability {
    private const val NANOS_PER_SECOND = 1_000_000_000.0
    private const val REACTION_SECONDS = 0.30
    private const val FRAME_SECONDS = RunnerMovement.MAX_FRAME_NANOS / NANOS_PER_SECOND
    // The current spring settles one lane in 500 ms. Budget another frame to sample that pose.
    private const val LANE_CHANGE_SECONDS = 0.50 + FRAME_SECONDS
    private const val TIMING_MARGIN_SECONDS = 0.01
    private const val HEIGHT_MARGIN_METERS = 0.01
    private const val JUMP_SECONDS = JumpMovement.FLIGHT_DURATION_NANOS / NANOS_PER_SECOND
    private const val SLIDE_LOW_SECONDS = RunnerMovement.SLIDE_LOW_DURATION_NANOS / NANOS_PER_SECOND
    private const val SLIDE_SECONDS = RunnerMovement.SLIDE_DURATION_NANOS / NANOS_PER_SECOND

    // Future rows only need the earliest time a new jump or slide can start in each settled lane.
    class Frontier internal constructor(
        internal val rowClearAtSeconds: Double,
        private val actionReadyAtSeconds: DoubleArray,
    ) {
        internal fun actionReadyTime(laneIndex: Int): Double = actionReadyAtSeconds[laneIndex]
    }

    fun start(): Frontier = Frontier(
        rowClearAtSeconds = 0.0,
        actionReadyAtSeconds = DoubleArray(LaneMovement.LANE_COUNT) { laneIndex ->
            if (laneIndex + LaneMovement.MIN_LANE == LaneMovement.CENTER_LANE) 0.0 else Double.POSITIVE_INFINITY
        },
    )

    /** Extends a previously accepted prefix with rows in encounter order at the same run speed. */
    fun extend(frontier: Frontier, rows: List<ObstacleRow>, speedMetersPerSecond: Double): Frontier? {
        require(speedMetersPerSecond.isFinite() && speedMetersPerSecond > 0.0) {
            "Invalid track speed: $speedMetersPerSecond"
        }
        var reachable = frontier
        for (row in rows) {
            if (row.obstacles.isEmpty()) continue
            reachable = crossRow(reachable, row, speedMetersPerSecond) ?: return null
        }
        return reachable
    }

    private fun crossRow(frontier: Frontier, row: ObstacleRow, speed: Double): Frontier? {
        val encounterSeconds = row.distanceMeters / speed
        val contacts = arrayOfNulls<Contact>(LaneMovement.LANE_COUNT)
        for (obstacle in row.obstacles) {
            val approachSpeed = speed + obstacle.type.oncomingSpeedMetersPerSecond
            val combinedHalfDepth = obstacle.type.halfDepthMeters.toDouble() +
                ObstacleCollisionChecker.RUNNER_HALF_DEPTH_METERS
            val halfContactSeconds = combinedHalfDepth / approachSpeed
            contacts[obstacle.lane - LaneMovement.MIN_LANE] = Contact(
                type = obstacle.type,
                enterAtSeconds = encounterSeconds - halfContactSeconds,
                // The swept checker may still use the last overlapping Z on the next frame.
                clearAtSeconds = encounterSeconds + halfContactSeconds + FRAME_SECONDS,
            )
        }

        val occupiedLanes = contacts.filterNotNull()
        val rowEnterAtSeconds = occupiedLanes.minOf { it.enterAtSeconds }
        val rowClearAtSeconds = occupiedLanes.maxOf { it.clearAtSeconds }
        if (!rowClearAtSeconds.isFinite() || rowEnterAtSeconds < frontier.rowClearAtSeconds) return null

        val readyAt = DoubleArray(contacts.size) { destination ->
            val contact = contacts[destination]
            val earliest = earliestInputTime(frontier, destination, rowEnterAtSeconds, needsAction = contact != null)
            contact?.readyAfterCrossing(earliest) ?: earliest
        }
        if (readyAt.none { it.isFinite() }) return null
        return Frontier(rowClearAtSeconds, readyAt)
    }

    private fun earliestInputTime(
        frontier: Frontier,
        destination: Int,
        rowEnterAtSeconds: Double,
        needsAction: Boolean,
    ): Double {
        val reactionEndsAt = frontier.rowClearAtSeconds + REACTION_SECONDS
        var earliest = Double.POSITIVE_INFINITY
        for (source in 0 until LaneMovement.LANE_COUNT) {
            val laneChanges = abs(destination - source)
            val settledAt = if (laneChanges == 0) {
                frontier.rowClearAtSeconds
            } else {
                reactionEndsAt + laneChanges * LANE_CHANGE_SECONDS
            }
            if (settledAt > rowEnterAtSeconds) continue

            val previousActionReadyAt = frontier.actionReadyTime(source)
            val inputAt = if (needsAction) {
                maxOf(previousActionReadyAt, settledAt, reactionEndsAt)
            } else {
                previousActionReadyAt
            }
            earliest = minOf(earliest, inputAt)
        }
        return earliest
    }

    private data class Contact(
        val type: ObstacleType,
        val enterAtSeconds: Double,
        val clearAtSeconds: Double,
    ) {
        fun readyAfterCrossing(earliestInput: Double): Double {
            val riseSeconds = JumpMovement.secondsToRiseTo(type.maxYMeters + HEIGHT_MARGIN_METERS)
            val jumpReady = if (riseSeconds == null) {
                Double.POSITIVE_INFINITY
            } else {
                readyAfterAction(
                    earliestInput = earliestInput,
                    firstSafeOffset = riseSeconds + FRAME_SECONDS,
                    lastSafeOffset = JUMP_SECONDS - riseSeconds,
                    durationSeconds = JUMP_SECONDS,
                )
            }

            val slideReady = if (RunnerMovement.SLIDE_COLLISION_HEIGHT_METERS + HEIGHT_MARGIN_METERS > type.minYMeters) {
                Double.POSITIVE_INFINITY
            } else {
                readyAfterAction(
                    earliestInput = earliestInput,
                    firstSafeOffset = 0.0,
                    lastSafeOffset = SLIDE_LOW_SECONDS,
                    durationSeconds = SLIDE_SECONDS,
                )
            }
            return minOf(jumpReady, slideReady)
        }

        private fun readyAfterAction(
            earliestInput: Double,
            firstSafeOffset: Double,
            lastSafeOffset: Double,
            durationSeconds: Double,
        ): Double {
            val requestAt = maxOf(earliestInput, clearAtSeconds - lastSafeOffset + TIMING_MARGIN_SECONDS)
            val latestRequest = enterAtSeconds - firstSafeOffset - TIMING_MARGIN_SECONDS
            if (requestAt > latestRequest) return Double.POSITIVE_INFINITY

            // Allow one frame to commit the input and one to sample the end of its recovery.
            return requestAt + durationSeconds + 2 * FRAME_SECONDS
        }
    }
}

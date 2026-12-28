package com.example.rushrunner.gameplay

import kotlin.math.ceil

internal enum class ObstacleType(
    val assetName: String,
    val halfWidthMeters: Float,
    val minYMeters: Float,
    val maxYMeters: Float,
    val halfDepthMeters: Float,
    val oncomingSpeedMetersPerSecond: Float = 0f,
) {
    BLOCKER("blocker", 1.05f, 0.00f, 2.40f, 0.40f),
    HURDLE("hurdle", 1.05f, 0.00f, 0.85f, 0.18f),
    OVERHEAD_BAR("overhead_bar", 1.05f, 1.38f, 2.30f, 0.22f),
    CAR_SEDAN("car_sedan", 0.94f, 0.00f, 1.62f, 2.05f, oncomingSpeedMetersPerSecond = 8.0f),
    CAR_SUV("car_suv", 0.98f, 0.00f, 1.88f, 2.25f, oncomingSpeedMetersPerSecond = 6.5f),
}

internal data class Aabb(
    var minX: Float = 0f,
    var minY: Float = 0f,
    var minZ: Float = 0f,
    var maxX: Float = 0f,
    var maxY: Float = 0f,
    var maxZ: Float = 0f,
) {
    fun set(
        minX: Float,
        minY: Float,
        minZ: Float,
        maxX: Float,
        maxY: Float,
        maxZ: Float,
    ) {
        this.minX = minX
        this.minY = minY
        this.minZ = minZ
        this.maxX = maxX
        this.maxY = maxY
        this.maxZ = maxZ
    }

    fun setObstacleBounds(
        type: ObstacleType,
        centerX: Float,
        minZ: Float,
        maxZ: Float,
    ) {
        set(
            minX = centerX - type.halfWidthMeters,
            minY = type.minYMeters,
            minZ = minZ,
            maxX = centerX + type.halfWidthMeters,
            maxY = type.maxYMeters,
            maxZ = maxZ,
        )
    }

    // Strict open-interior overlap: exact boundary contact escapes, positive penetration hits.
    fun overlaps(other: Aabb): Boolean =
        minX < other.maxX &&
            maxX > other.minX &&
            minY < other.maxY &&
            maxY > other.minY &&
            minZ < other.maxZ &&
            maxZ > other.minZ
}

internal class ObstacleInstance(
    val id: Int,
    type: ObstacleType,
    lane: Int = LaneMovement.CENTER_LANE,
    z: Float = 0f,
) {
    var type: ObstacleType = type
    var lane: Int = lane

    val laneX: Float
        get() = lane * LaneMovement.LANE_WIDTH_METERS

    var previousZ: Float = z
        private set

    var z: Float = z
        private set

    var active: Boolean = true

    var hitEmitted: Boolean = false
        internal set

    init {
        require(lane in LaneMovement.MIN_LANE..LaneMovement.MAX_LANE) {
            "Lane out of range: $lane"
        }
        require(z.isFinite()) { "Obstacle z must be finite: $z" }
    }

    fun place(
        type: ObstacleType,
        lane: Int,
        z: Float,
        active: Boolean = true,
    ) {
        require(lane in LaneMovement.MIN_LANE..LaneMovement.MAX_LANE) {
            "Lane out of range: $lane"
        }
        require(z.isFinite()) { "Obstacle z must be finite: $z" }
        this.type = type
        this.lane = lane
        previousZ = z
        this.z = z
        this.active = active
        hitEmitted = false
    }

    fun advanceBy(deltaZ: Float) {
        if (!deltaZ.isFinite() || deltaZ <= 0f) {
            previousZ = z
            return
        }
        val nextZ = z + deltaZ
        if (!nextZ.isFinite()) {
            previousZ = z
            return
        }
        previousZ = z
        z = nextZ
    }

    fun writeBounds(out: Aabb, swept: Boolean = false) {
        val minZ = if (swept) {
            minOf(previousZ, z) - type.halfDepthMeters
        } else {
            z - type.halfDepthMeters
        }
        val maxZ = if (swept) {
            maxOf(previousZ, z) + type.halfDepthMeters
        } else {
            z + type.halfDepthMeters
        }
        out.setObstacleBounds(type, laneX, minZ, maxZ)
    }

    fun clearHit() {
        hitEmitted = false
    }

    fun reset(z: Float) {
        require(z.isFinite()) { "Obstacle z must be finite: $z" }
        previousZ = z
        this.z = z
        hitEmitted = false
        active = true
    }
}

internal class ObstacleCollisionChecker(
    val runnerHalfWidthMeters: Float = RUNNER_HALF_WIDTH_METERS,
    val runnerHalfDepthMeters: Float = RUNNER_HALF_DEPTH_METERS,
) {
    private val runnerBounds = Aabb()
    private val obstacleBounds = Aabb()

    init {
        require(runnerHalfWidthMeters.isFinite() && runnerHalfWidthMeters >= 0f) {
            "runnerHalfWidthMeters must be finite and non-negative: $runnerHalfWidthMeters"
        }
        require(runnerHalfDepthMeters.isFinite() && runnerHalfDepthMeters >= 0f) {
            "runnerHalfDepthMeters must be finite and non-negative: $runnerHalfDepthMeters"
        }
    }

    fun writeRunnerBounds(
        currentX: Float,
        heightMeters: Float,
        collisionHeightMeters: Float,
        out: Aabb,
    ) {
        out.set(
            minX = currentX - runnerHalfWidthMeters,
            minY = heightMeters,
            minZ = -runnerHalfDepthMeters,
            maxX = currentX + runnerHalfWidthMeters,
            maxY = heightMeters + collisionHeightMeters,
            maxZ = runnerHalfDepthMeters,
        )
    }

    fun checkHit(
        obstacle: ObstacleInstance,
        runnerX: Float,
        runnerHeightMeters: Float,
        runnerCollisionHeightMeters: Float,
    ): Boolean {
        if (!obstacle.active || obstacle.hitEmitted) return false
        if (
            !runnerX.isFinite() ||
            !runnerHeightMeters.isFinite() ||
            !runnerCollisionHeightMeters.isFinite() ||
            runnerCollisionHeightMeters <= 0f ||
            !obstacle.previousZ.isFinite() ||
            !obstacle.z.isFinite()
        ) {
            return false
        }

        writeRunnerBounds(
            currentX = runnerX,
            heightMeters = runnerHeightMeters,
            collisionHeightMeters = runnerCollisionHeightMeters,
            out = runnerBounds,
        )
        obstacle.writeBounds(obstacleBounds, swept = true)
        if (!runnerBounds.overlaps(obstacleBounds)) return false

        obstacle.hitEmitted = true
        return true
    }

    fun checkAll(
        obstacles: List<ObstacleInstance>,
        runnerX: Float,
        runnerHeightMeters: Float,
        runnerCollisionHeightMeters: Float,
        onHit: (ObstacleType, Int, Float) -> Unit,
    ): Int {
        var hits = 0
        for (index in obstacles.indices) {
            val obstacle = obstacles[index]
            if (checkHit(obstacle, runnerX, runnerHeightMeters, runnerCollisionHeightMeters)) {
                hits++
                onHit(obstacle.type, obstacle.id, obstacle.z)
            }
        }
        return hits
    }

    fun checkAll(
        obstacles: List<ObstacleInstance>,
        laneMovement: LaneMovement,
        runnerMovement: RunnerMovement,
        onHit: (ObstacleType, Int, Float) -> Unit,
    ): Int = checkAll(
        obstacles = obstacles,
        runnerX = laneMovement.currentX,
        runnerHeightMeters = runnerMovement.heightMeters,
        runnerCollisionHeightMeters = runnerMovement.collisionHeightMeters,
        onHit = onHit,
    )

    companion object {
        const val RUNNER_HALF_WIDTH_METERS = 0.35f
        const val RUNNER_HALF_DEPTH_METERS = 0.25f
    }
}

internal class ObstacleShowcase {
    private var recycleLaneCursor = 0

    val obstacles: List<ObstacleInstance> = listOf(
        ObstacleInstance(
            id = 0,
            type = ObstacleType.HURDLE,
            lane = LaneMovement.MIN_LANE,
            z = -24f,
        ),
        ObstacleInstance(
            id = 1,
            type = ObstacleType.CAR_SEDAN,
            lane = LaneMovement.MAX_LANE,
            z = -46f,
        ),
        ObstacleInstance(
            id = 2,
            type = ObstacleType.OVERHEAD_BAR,
            lane = LaneMovement.CENTER_LANE,
            z = -50f,
        ),
        ObstacleInstance(
            id = 3,
            type = ObstacleType.BLOCKER,
            lane = LaneMovement.MIN_LANE,
            z = -72f,
        ),
        ObstacleInstance(
            id = 4,
            type = ObstacleType.HURDLE,
            lane = LaneMovement.MAX_LANE,
            z = -84f,
        ),
        ObstacleInstance(
            id = 5,
            type = ObstacleType.CAR_SUV,
            lane = LaneMovement.CENTER_LANE,
            z = -92f,
        ),
    )

    /**
     * Advances all obstacles and moving oncoming vehicles.
     * Call collision checks before [recyclePassed].
     */
    fun advance(deltaZ: Float, elapsedSeconds: Float = 0f) {
        val dt = if (elapsedSeconds.isFinite() && elapsedSeconds > 0f) elapsedSeconds else 0f
        for (index in obstacles.indices) {
            val obstacle = obstacles[index]
            val ownDeltaZ = obstacle.type.oncomingSpeedMetersPerSecond * dt
            obstacle.advanceBy(deltaZ + ownDeltaZ)
        }
    }

    /**
     * Wraps passed obstacles back behind the horizon into (-100 m, 8 m], rotating across all
     * three lanes and picking a lane/Z free of same-lane overlaps with oncoming traffic.
     */
    fun recyclePassed() {
        val recycleZ = RECYCLE_Z_METERS.toDouble()
        val loopLength = LOOP_LENGTH_METERS.toDouble()
        for (index in obstacles.indices) {
            val obstacle = obstacles[index]
            val currentZ = obstacle.z.toDouble()
            if (currentZ > recycleZ) {
                val excess = currentZ - recycleZ
                val wraps = ceil(excess / loopLength)
                var wrappedZ = (currentZ - wraps * loopLength).toFloat()
                if (wrappedZ > RECYCLE_Z_METERS) {
                    wrappedZ -= LOOP_LENGTH_METERS
                }
                val startLaneIndex = recycleLaneCursor % LaneMovement.LANE_COUNT
                recycleLaneCursor++
                var chosenLane = LANES[startLaneIndex]
                var chosenZ = wrappedZ
                var placed = false
                for (attempt in 0..5) {
                    val candidateZ = wrappedZ - attempt * NUDGE_BACK_METERS
                    for (offset in 0 until LaneMovement.LANE_COUNT) {
                        val lane = LANES[(startLaneIndex + offset) % LaneMovement.LANE_COUNT]
                        if (isLaneClearForApproach(obstacle, lane, candidateZ)) {
                            chosenLane = lane
                            chosenZ = candidateZ
                            placed = true
                            break
                        }
                    }
                    if (placed) break
                }
                obstacle.place(obstacle.type, chosenLane, chosenZ)
            }
        }
    }

    private fun isLaneClearForApproach(candidate: ObstacleInstance, lane: Int, candidateZ: Float): Boolean {
        val v1 = TRACK_SPEED_MPS + candidate.type.oncomingSpeedMetersPerSecond.toDouble()
        val arrival1 = (RECYCLE_Z_METERS - candidateZ) / v1
        for (index in obstacles.indices) {
            val other = obstacles[index]
            if (other === candidate || !other.active || other.lane != lane) continue
            val v2 = TRACK_SPEED_MPS + other.type.oncomingSpeedMetersPerSecond.toDouble()
            val arrival2 = (RECYCLE_Z_METERS - other.z) / v2
            val maxTime = maxOf(0.0, minOf(arrival1, arrival2))
            val dz0 = candidateZ.toDouble() - other.z.toDouble()
            val dv = v1 - v2
            val tClosest = if (dv == 0.0) 0.0 else (-dz0 / dv).coerceIn(0.0, maxTime)
            val separation = kotlin.math.abs(dz0 + dv * tClosest)
            val minClearance = candidate.type.halfDepthMeters + other.type.halfDepthMeters + SAME_LANE_CLEARANCE_METERS
            if (separation < minClearance) return false
        }
        return true
    }

    fun reset() {
        recycleLaneCursor = 0
        obstacles[0].place(ObstacleType.HURDLE, LaneMovement.MIN_LANE, -24f)
        obstacles[1].place(ObstacleType.CAR_SEDAN, LaneMovement.MAX_LANE, -46f)
        obstacles[2].place(ObstacleType.OVERHEAD_BAR, LaneMovement.CENTER_LANE, -50f)
        obstacles[3].place(ObstacleType.BLOCKER, LaneMovement.MIN_LANE, -72f)
        obstacles[4].place(ObstacleType.HURDLE, LaneMovement.MAX_LANE, -84f)
        obstacles[5].place(ObstacleType.CAR_SUV, LaneMovement.CENTER_LANE, -92f)
    }

    companion object {
        const val LOOP_LENGTH_METERS = 108f
        const val RECYCLE_Z_METERS = 8f
        private const val TRACK_SPEED_MPS = 10.0
        private const val SAME_LANE_CLEARANCE_METERS = 6.0
        private const val NUDGE_BACK_METERS = 16f
        private val LANES = intArrayOf(
            LaneMovement.MIN_LANE,
            LaneMovement.CENTER_LANE,
            LaneMovement.MAX_LANE,
        )
    }
}

package com.example.rushrunner.gameplay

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
        advanceTo(if (deltaZ > 0f) z + deltaZ else z)
    }

    fun advanceTo(nextZ: Float) {
        previousZ = z
        if (nextZ.isFinite()) z = nextZ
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

    fun firstHit(
        obstacles: List<ObstacleInstance>,
        laneMovement: LaneMovement,
        runnerMovement: RunnerMovement,
    ): ObstacleInstance? {
        for (index in obstacles.indices) {
            val obstacle = obstacles[index]
            if (checkHit(obstacle, laneMovement.currentX, runnerMovement.heightMeters, runnerMovement.collisionHeightMeters)) {
                return obstacle
            }
        }
        return null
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

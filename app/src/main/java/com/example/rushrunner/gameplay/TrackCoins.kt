package com.example.rushrunner.gameplay

import java.util.Random
import kotlin.math.abs

internal class CoinInstance(
    val id: Int,
    lane: Int = LaneMovement.CENTER_LANE,
    y: Float = TrackCoinPlacements.GROUND_Y_METERS,
    z: Float = 0f,
) {
    var lane: Int = lane
        private set

    val laneX: Float
        get() = lane * LaneMovement.LANE_WIDTH_METERS

    var y: Float = y
        private set

    var previousZ: Float = z
        private set

    var z: Float = z
        private set

    var active: Boolean = false

    var collected: Boolean = false
        internal set

    init {
        require(lane in LaneMovement.MIN_LANE..LaneMovement.MAX_LANE) {
            "Coin lane out of range: $lane"
        }
        require(y.isFinite() && y >= 0f) { "Coin y must be finite and non-negative: $y" }
        require(z.isFinite()) { "Coin z must be finite: $z" }
    }

    fun place(
        lane: Int,
        y: Float,
        z: Float,
        active: Boolean = true,
    ) {
        require(lane in LaneMovement.MIN_LANE..LaneMovement.MAX_LANE) {
            "Coin lane out of range: $lane"
        }
        require(y.isFinite() && y >= 0f) { "Coin y must be finite and non-negative: $y" }
        require(z.isFinite()) { "Coin z must be finite: $z" }
        this.lane = lane
        this.y = y
        previousZ = z
        this.z = z
        this.active = active
        collected = false
    }

    fun advanceTo(nextZ: Float) {
        previousZ = z
        if (nextZ.isFinite()) z = nextZ
    }

    fun writeBounds(out: Aabb, swept: Boolean = false) {
        val minZ = if (swept) {
            minOf(previousZ, z) - CoinCollector.COIN_HALF_DEPTH_METERS
        } else {
            z - CoinCollector.COIN_HALF_DEPTH_METERS
        }
        val maxZ = if (swept) {
            maxOf(previousZ, z) + CoinCollector.COIN_HALF_DEPTH_METERS
        } else {
            z + CoinCollector.COIN_HALF_DEPTH_METERS
        }
        out.set(
            minX = laneX - CoinCollector.COIN_HALF_WIDTH_METERS,
            minY = y - CoinCollector.COIN_HALF_HEIGHT_METERS,
            minZ = minZ,
            maxX = laneX + CoinCollector.COIN_HALF_WIDTH_METERS,
            maxY = y + CoinCollector.COIN_HALF_HEIGHT_METERS,
            maxZ = maxZ,
        )
    }

    fun markCollected() {
        collected = true
        active = false
    }

    fun clear() {
        active = false
        collected = false
    }
}

internal class CoinCollector(
    private val runnerHalfWidthMeters: Float = ObstacleCollisionChecker.RUNNER_HALF_WIDTH_METERS,
    private val runnerHalfDepthMeters: Float = ObstacleCollisionChecker.RUNNER_HALF_DEPTH_METERS,
) {
    private val runnerBounds = Aabb()
    private val coinBounds = Aabb()

    fun collectAll(
        coins: List<CoinInstance>,
        laneMovement: LaneMovement,
        runnerMovement: RunnerMovement,
    ): Int = collectAll(
        coins = coins,
        runnerX = laneMovement.currentX,
        runnerHeightMeters = runnerMovement.heightMeters,
        runnerCollisionHeightMeters = runnerMovement.collisionHeightMeters,
    )

    fun collectAll(
        coins: List<CoinInstance>,
        runnerX: Float,
        runnerHeightMeters: Float,
        runnerCollisionHeightMeters: Float,
    ): Int {
        if (
            !runnerX.isFinite() ||
            !runnerHeightMeters.isFinite() ||
            !runnerCollisionHeightMeters.isFinite() ||
            runnerCollisionHeightMeters <= 0f
        ) {
            return 0
        }
        runnerBounds.set(
            minX = runnerX - runnerHalfWidthMeters,
            minY = runnerHeightMeters,
            minZ = -runnerHalfDepthMeters,
            maxX = runnerX + runnerHalfWidthMeters,
            maxY = runnerHeightMeters + runnerCollisionHeightMeters,
            maxZ = runnerHalfDepthMeters,
        )
        var picked = 0
        for (index in coins.indices) {
            val coin = coins[index]
            if (!coin.active || coin.collected) continue
            if (!coin.previousZ.isFinite() || !coin.z.isFinite()) continue
            coin.writeBounds(coinBounds, swept = true)
            if (!runnerBounds.overlaps(coinBounds)) continue
            coin.markCollected()
            picked++
        }
        return picked
    }

    companion object {
        const val COIN_HALF_WIDTH_METERS = 0.45f
        const val COIN_HALF_HEIGHT_METERS = 0.45f
        const val COIN_HALF_DEPTH_METERS = 0.35f
    }
}

/**
 * Generates pooled, deterministic coin formations aligned to each road section's accepted
 * obstacles. Coins reuse fixed slots per section and reset cleanly on reuse or retry.
 */
internal class TrackCoinPlacements(
    private val seed: Long = DEFAULT_SEED,
) {
    private val random = Random(seed)

    val coins: List<CoinInstance> = List(POOL_SIZE) { id -> CoinInstance(id) }
    private val encounterDistances = DoubleArray(POOL_SIZE) { Double.NaN }
    private val laneScratch = IntArray(LaneMovement.LANE_COUNT)

    fun clear() {
        encounterDistances.fill(Double.NaN)
        for (coin in coins) coin.clear()
    }

    fun advance(track: EndlessTrack) {
        val distance = track.distanceMeters
        for (index in coins.indices) {
            val encounter = encounterDistances[index]
            val coin = coins[index]
            if (encounter.isNaN() || coin.collected || coin.z > EndlessTrack.RECYCLE_Z_METERS) continue
            coin.advanceTo((distance - encounter).toFloat())
        }
    }

    fun recycle(track: EndlessTrack) {
        for (index in coins.indices) {
            val coin = coins[index]
            if (coin.z > EndlessTrack.RECYCLE_Z_METERS) {
                coin.active = false
                encounterDistances[index] = Double.NaN
            }
        }
    }

    fun populateSection(section: Long, rows: List<ObstacleRow>, currentDistanceMeters: Double) {
        val sectionSlot = (section % EndlessTrack.SECTION_COUNT).toInt()
        val firstSlot = sectionSlot * COINS_PER_SECTION
        val endSlot = firstSlot + COINS_PER_SECTION
        for (index in firstSlot until endSlot) {
            encounterDistances[index] = Double.NaN
            coins[index].clear()
        }

        if (section == 0L) {
            var slot = firstSlot
            repeat(STARTER_COIN_COUNT) { step ->
                val encounter = STARTER_START_METERS + step * GROUND_SPACING_METERS
                placeCoin(slot++, LaneMovement.CENTER_LANE, GROUND_Y_METERS, encounter, currentDistanceMeters)
            }
            return
        }

        random.setSeed(seed xor (section * SECTION_SEED_STRIDE))
        val sectionStart = section * EndlessTrack.SECTION_LENGTH_METERS.toDouble() - EndlessTrack.RECYCLE_Z_METERS
        var slot = firstSlot

        // Place jump arcs over hurdles and low slide lines under overhead bars first so they
        // guide the player directly along the reachable action route.
        for (row in rows) {
            for (obstacle in row.obstacles) {
                if (slot >= endSlot) break
                when (obstacle.type) {
                    ObstacleType.HURDLE -> {
                        if (endSlot - slot >= ARC_OFFSETS_METERS.size) {
                            slot = tryPlaceArc(
                                slot, endSlot, obstacle.lane, row.distanceMeters, rows, currentDistanceMeters,
                            )
                        }
                    }
                    ObstacleType.OVERHEAD_BAR -> {
                        if (endSlot - slot >= LOW_OFFSETS_METERS.size) {
                            slot = tryPlaceLowLine(
                                slot, endSlot, obstacle.lane, row.distanceMeters, rows, currentDistanceMeters,
                            )
                        }
                    }
                    ObstacleType.BLOCKER, ObstacleType.CAR_SEDAN, ObstacleType.CAR_SUV -> Unit
                }
            }
        }

        // Fill remaining capacity with a ground coin line in a safe open lane.
        if (endSlot - slot >= GROUND_LINE_COUNT) {
            val safeLane = chooseSafeLane(rows)
            if (safeLane != null) {
                val centerEncounter = sectionStart + EndlessTrack.SECTION_LENGTH_METERS * 0.5
                val startOffset = -((GROUND_LINE_COUNT - 1) * 0.5) * GROUND_SPACING_METERS
                for (step in 0 until GROUND_LINE_COUNT) {
                    if (slot >= endSlot) break
                    val encounter = centerEncounter + startOffset + step * GROUND_SPACING_METERS
                    if (isClearOfObstacles(safeLane, GROUND_Y_METERS, encounter, rows)) {
                        placeCoin(slot++, safeLane, GROUND_Y_METERS, encounter, currentDistanceMeters)
                    }
                }
            }
        }
    }

    private fun tryPlaceArc(
        startSlot: Int,
        endSlot: Int,
        lane: Int,
        centerEncounter: Double,
        rows: List<ObstacleRow>,
        currentDistanceMeters: Double,
    ): Int {
        var slot = startSlot
        for (index in ARC_OFFSETS_METERS.indices) {
            if (slot >= endSlot) break
            val encounter = centerEncounter + ARC_OFFSETS_METERS[index]
            val y = ARC_HEIGHTS_METERS[index]
            if (isClearOfObstacles(lane, y, encounter, rows)) {
                placeCoin(slot++, lane, y, encounter, currentDistanceMeters)
            }
        }
        return slot
    }

    private fun tryPlaceLowLine(
        startSlot: Int,
        endSlot: Int,
        lane: Int,
        centerEncounter: Double,
        rows: List<ObstacleRow>,
        currentDistanceMeters: Double,
    ): Int {
        var slot = startSlot
        for (offset in LOW_OFFSETS_METERS) {
            if (slot >= endSlot) break
            val encounter = centerEncounter + offset
            if (isClearOfObstacles(lane, LOW_Y_METERS, encounter, rows)) {
                placeCoin(slot++, lane, LOW_Y_METERS, encounter, currentDistanceMeters)
            }
        }
        return slot
    }

    private fun chooseSafeLane(rows: List<ObstacleRow>): Int? {
        var count = 0
        for (lane in LaneMovement.MIN_LANE..LaneMovement.MAX_LANE) {
            val occupied = rows.any { row ->
                row.obstacles.any { it.lane == lane }
            }
            if (!occupied) laneScratch[count++] = lane
        }
        if (count == 0) return null
        return laneScratch[random.nextInt(count)]
    }

    private fun isClearOfObstacles(
        lane: Int,
        coinY: Float,
        encounter: Double,
        rows: List<ObstacleRow>,
    ): Boolean {
        val coinMinY = coinY - CoinCollector.COIN_HALF_HEIGHT_METERS
        val coinMaxY = coinY + CoinCollector.COIN_HALF_HEIGHT_METERS
        for (row in rows) {
            for (obstacle in row.obstacles) {
                if (obstacle.lane != lane) continue
                val type = obstacle.type
                // Never spawn coins in front of or inside oncoming traffic within the section.
                if (type.oncomingSpeedMetersPerSecond > 0f) return false
                val zGap = abs(encounter - row.distanceMeters)
                val minZClearance = type.halfDepthMeters + CoinCollector.COIN_HALF_DEPTH_METERS + OBSTACLE_Z_CLEARANCE_METERS
                if (zGap >= minZClearance) continue
                if (coinMaxY > type.minYMeters && coinMinY < type.maxYMeters) return false
            }
        }
        return true
    }

    private fun placeCoin(
        slot: Int,
        lane: Int,
        y: Float,
        encounter: Double,
        currentDistanceMeters: Double,
    ) {
        val z = (currentDistanceMeters - encounter).toFloat()
        val active = z <= EndlessTrack.RECYCLE_Z_METERS
        encounterDistances[slot] = encounter
        coins[slot].place(lane, y, z, active = active)
    }

    companion object {
        const val DEFAULT_SEED = 20261230L
        const val COINS_PER_SECTION = 10
        const val POOL_SIZE = EndlessTrack.SECTION_COUNT * COINS_PER_SECTION

        const val GROUND_Y_METERS = 0.95f
        const val LOW_Y_METERS = 0.55f
        const val ARC_PEAK_Y_METERS = 2.38f

        private const val SECTION_SEED_STRIDE = -4618459073452019283L
        private const val STARTER_COIN_COUNT = 5
        private const val STARTER_START_METERS = 8.0
        private const val GROUND_LINE_COUNT = 5
        private const val GROUND_SPACING_METERS = 2.2
        private const val OBSTACLE_Z_CLEARANCE_METERS = 0.35

        // Jump arc over a hurdle follows JumpMovement's 0.80 s / 1.45 m parabola at 10 m/s.
        // Center coin at 2.38 m strictly requires jumping (coin bottom 1.93 m > 1.85 m upright height).
        private val ARC_OFFSETS_METERS = doubleArrayOf(-3.0, -1.5, 0.0, 1.5, 3.0)
        private val ARC_HEIGHTS_METERS = floatArrayOf(1.60f, 2.18f, ARC_PEAK_Y_METERS, 2.18f, 1.60f)
        private val LOW_OFFSETS_METERS = doubleArrayOf(-1.6, 0.0, 1.6)
    }
}

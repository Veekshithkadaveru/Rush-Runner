package com.example.rushrunner.gameplay

import com.example.rushrunner.gameplay.ObstacleType.BLOCKER
import com.example.rushrunner.gameplay.ObstacleType.CAR_SEDAN
import com.example.rushrunner.gameplay.ObstacleType.CAR_SUV
import com.example.rushrunner.gameplay.ObstacleType.HURDLE
import com.example.rushrunner.gameplay.ObstacleType.OVERHEAD_BAR
import java.util.Random
import kotlin.math.abs

internal data class ObstaclePatternRow(
    val offsetMeters: Double,
    val obstacles: List<PatternObstacle>,
)

internal class TrackObstaclePatterns(
    private val seed: Long = DEFAULT_SEED,
    private val patterns: List<List<ObstaclePatternRow>> = AUTHORED_PATTERNS,
) {
    internal var sectionListener: ((section: Long, rows: List<ObstacleRow>) -> Unit)? = null
    internal var trackSpeedMetersPerSecond: Double = EndlessTrack.SPEED_METERS_PER_SECOND.toDouble()
    internal var reachabilitySpeedProvider: (sectionEndDistance: Double) -> Double = { trackSpeedMetersPerSecond }

    private val random = Random(seed)
    private val candidateOrder = IntArray(patterns.size)
    private val includesTraffic = patterns.map { rows ->
        rows.any { row -> row.obstacles.any { it.type.oncomingSpeedMetersPerSecond > 0f } }
    }
    private val slotsPerSection = patterns.maxOfOrNull { rows ->
        rows.sumOf { it.obstacles.size }
    } ?: 0
    private val poolSizesByType = IntArray(ObstacleType.entries.size) { ordinal ->
        val type = ObstacleType.entries[ordinal]
        val copiesPerSection = patterns.maxOfOrNull { rows ->
            rows.sumOf { row -> row.obstacles.count { it.type == type } }
        } ?: 0
        EndlessTrack.SECTION_COUNT * copiesPerSection
    }

    val obstacles: List<ObstacleInstance> =
        List(EndlessTrack.SECTION_COUNT * slotsPerSection) { id ->
            ObstacleInstance(id, BLOCKER).also { it.active = false }
        }

    // Track exact positions for oncoming cars in Double so stepped and variable-speed runs stay precise.
    private val encounterDistances = DoubleArray(obstacles.size) { Double.NaN }
    private val oncomingWorldZ = DoubleArray(obstacles.size) { Double.NaN }
    private var newestSection = -1L
    private var latestTrafficSection = -TRAFFIC_SECTION_SPACING
    private var frontier = ObstacleReachability.start()
    private var lastAdvanceDistance = 0.0
    private var hasSeenVariableSpeed = false

    init {
        require(patterns.all { rows ->
            rows.all { it.offsetMeters >= 0.0 && it.offsetMeters < EndlessTrack.SECTION_LENGTH_METERS }
        }) { "Obstacle rows must lie inside their road section" }
    }

    fun poolSize(type: ObstacleType): Int = poolSizesByType[type.ordinal]

    fun reset(track: EndlessTrack) {
        newestSection = -1L
        latestTrafficSection = -TRAFFIC_SECTION_SPACING
        frontier = ObstacleReachability.start()
        lastAdvanceDistance = track.distanceMeters
        hasSeenVariableSpeed = false
        encounterDistances.fill(Double.NaN)
        oncomingWorldZ.fill(Double.NaN)
        for (obstacle in obstacles) {
            obstacle.active = false
            obstacle.clearHit()
        }
        recycle(track)
    }

    /** Advances the old placements before the frame's swept collision checks. */
    fun advance(track: EndlessTrack) {
        val distance = track.distanceMeters
        val speed = track.speedMetersPerSecond
        if (speed != EndlessTrack.SPEED_METERS_PER_SECOND.toDouble()) {
            hasSeenVariableSpeed = true
        }
        val deltaDistance = (distance - lastAdvanceDistance).coerceAtLeast(0.0)
        val elapsedSeconds = if (speed > 0.0) deltaDistance / speed else 0.0
        lastAdvanceDistance = distance
        for (index in obstacles.indices) {
            val encounter = encounterDistances[index]
            val obstacle = obstacles[index]
            if (encounter.isNaN() || obstacle.z > EndlessTrack.RECYCLE_Z_METERS) continue

            val nextZ = if (obstacle.type.oncomingSpeedMetersPerSecond > 0f) {
                if (!hasSeenVariableSpeed) {
                    worldZ(distance, encounter, obstacle.type, speed)
                } else {
                    val accumulated = oncomingWorldZ[index] + deltaDistance +
                        obstacle.type.oncomingSpeedMetersPerSecond * elapsedSeconds
                    oncomingWorldZ[index] = accumulated
                    accumulated
                }
            } else {
                distance - encounter
            }
            obstacle.advanceTo(nextZ.toFloat())
            if (obstacle.z >= firstVisibleZ(obstacle.type)) obstacle.active = true
        }
    }

    /** Populates the newly recycled road slots after collisions for the frame have been checked. */
    fun recycle(track: EndlessTrack) {
        val newestVisibleSection = track.sectionLengthsTravelled + EndlessTrack.SECTION_COUNT - 1L
        while (newestSection < newestVisibleSection) {
            newestSection++
            populateSection(newestSection, track.distanceMeters)
        }
        for (index in obstacles.indices) {
            val obstacle = obstacles[index]
            if (obstacle.z > EndlessTrack.RECYCLE_Z_METERS) obstacle.active = false
        }
    }

    private fun populateSection(section: Long, distance: Double) {
        val sectionSlot = (section % EndlessTrack.SECTION_COUNT).toInt()
        var slot = sectionSlot * slotsPerSection
        for (index in slot until slot + slotsPerSection) {
            encounterDistances[index] = Double.NaN
            oncomingWorldZ[index] = Double.NaN
            obstacles[index].active = false
        }
        if (section == 0L) {
            sectionListener?.invoke(section, emptyList())
            return
        }

        val chosenRows = chooseRows(section)
        for (row in chosenRows) {
            for (placement in row.obstacles) {
                val exactZ = worldZ(distance, row.distanceMeters, placement.type, trackSpeedMetersPerSecond)
                val z = exactZ.toFloat()
                val active = z >= firstVisibleZ(placement.type) && z <= EndlessTrack.RECYCLE_Z_METERS
                encounterDistances[slot] = row.distanceMeters
                oncomingWorldZ[slot] = exactZ
                obstacles[slot].place(placement.type, placement.lane, z, active = active)
                slot++
            }
        }
        sectionListener?.invoke(section, chosenRows)
    }

    private fun chooseRows(section: Long): List<ObstacleRow> {
        random.setSeed(seed xor (section * SECTION_SEED_STRIDE))
        for (index in candidateOrder.indices) candidateOrder[index] = index
        for (index in candidateOrder.lastIndex downTo 1) {
            val other = random.nextInt(index + 1)
            val choice = candidateOrder[index]
            candidateOrder[index] = candidateOrder[other]
            candidateOrder[other] = choice
        }

        val sectionStartDistance = section * EndlessTrack.SECTION_LENGTH_METERS.toDouble()
        val sectionEndDistance = sectionStartDistance + EndlessTrack.SECTION_LENGTH_METERS.toDouble()
        val reachabilitySpeed = maxOf(trackSpeedMetersPerSecond, reachabilitySpeedProvider(sectionEndDistance))
        // Use the scheduled recycle distance so the same seed agrees after multi-section updates.
        val spawnDistance = (section - EndlessTrack.SECTION_COUNT + 1)
            .coerceAtLeast(0L) * EndlessTrack.SECTION_LENGTH_METERS.toDouble()
        for (candidate in candidateOrder) {
            val hasTraffic = includesTraffic[candidate]
            if (hasTraffic && section - latestTrafficSection < TRAFFIC_SECTION_SPACING) continue

            val rows = patterns[candidate].map { row ->
                val encounter = sectionStartDistance + row.offsetMeters - EndlessTrack.RECYCLE_Z_METERS
                ObstacleRow(encounter, row.obstacles)
            }
            val next = ObstacleReachability.extend(frontier, rows, reachabilitySpeed)
                ?: continue
            if (!keepsTrafficClear(rows, spawnDistance, reachabilitySpeed)) continue
            frontier = next
            if (hasTraffic) latestTrafficSection = section
            return rows
        }
        // A quiet section preserves the routes that reached the last accepted row.
        return emptyList()
    }

    private fun keepsTrafficClear(
        rows: List<ObstacleRow>,
        spawnDistance: Double,
        speedMetersPerSecond: Double,
    ): Boolean {
        for (rowIndex in rows.indices) {
            val row = rows[rowIndex]
            for (placement in row.obstacles) {
                for (index in obstacles.indices) {
                    val encounter = encounterDistances[index]
                    if (encounter.isNaN()) continue
                    val other = obstacles[index]
                    if (placement.lane == other.lane &&
                        conflicts(placement.type, row.distanceMeters, other.type, encounter, spawnDistance, speedMetersPerSecond)
                    ) return false
                }
                for (earlierIndex in 0 until rowIndex) {
                    val earlierRow = rows[earlierIndex]
                    for (other in earlierRow.obstacles) {
                        if (placement.lane == other.lane &&
                            conflicts(
                                placement.type, row.distanceMeters,
                                other.type, earlierRow.distanceMeters, spawnDistance, speedMetersPerSecond,
                            )
                        ) return false
                    }
                }
            }
        }
        return true
    }

    private fun conflicts(
        type: ObstacleType,
        encounter: Double,
        otherType: ObstacleType,
        otherEncounter: Double,
        spawnDistance: Double,
        speedMetersPerSecond: Double,
    ): Boolean {
        if (type.oncomingSpeedMetersPerSecond == 0f && otherType.oncomingSpeedMetersPerSecond == 0f) return false

        val rate = approachRate(type, speedMetersPerSecond)
        val otherRate = approachRate(otherType, speedMetersPerSecond)
        val firstVisible = maxOf(
            spawnDistance,
            encounter + firstVisibleZ(type) / rate,
            otherEncounter + firstVisibleZ(otherType) / otherRate,
        )
        val firstPassed = minOf(
            encounter + EndlessTrack.RECYCLE_Z_METERS / rate,
            otherEncounter + EndlessTrack.RECYCLE_Z_METERS / otherRate,
        )
        if (firstPassed < firstVisible) return false

        // Relative motion is linear. Oncoming traffic can overtake a farther hazard in its lane.
        val separationStart = (firstVisible - encounter) * rate - (firstVisible - otherEncounter) * otherRate
        val separationEnd = (firstPassed - encounter) * rate - (firstPassed - otherEncounter) * otherRate
        val clearance = type.halfDepthMeters + otherType.halfDepthMeters + SAME_LANE_CLEARANCE_METERS
        return separationStart * separationEnd <= 0.0 ||
            minOf(abs(separationStart), abs(separationEnd)) < clearance
    }

    companion object {
        const val DEFAULT_SEED = 20261228L

        private const val TRACK_SPEED_METERS_PER_SECOND = EndlessTrack.SPEED_METERS_PER_SECOND.toDouble()
        private const val SECTION_SEED_STRIDE = -7046029254386353131L
        // Six road sections always extend past this point, even immediately before a wrap.
        private const val ONCOMING_FIRST_VISIBLE_Z = -140f
        private const val SAME_LANE_CLEARANCE_METERS = 6.0
        // Leave room for full-width stationary rows after vehicles clear their approach lanes.
        private const val TRAFFIC_SECTION_SPACING = 3L

        private val AUTHORED_PATTERNS = listOf(
            listOf(row(6.0, null, BLOCKER, BLOCKER), row(23.0, HURDLE, null, null)),
            listOf(row(6.0, BLOCKER, BLOCKER, null), row(23.0, null, null, HURDLE)),
            listOf(row(5.0, BLOCKER, HURDLE, BLOCKER), row(22.0, null, null, OVERHEAD_BAR)),
            listOf(row(7.0, BLOCKER, OVERHEAD_BAR, BLOCKER), row(22.0, null, HURDLE, null)),
            listOf(row(6.0, null, OVERHEAD_BAR, CAR_SEDAN), row(22.0, BLOCKER, null, null)),
            listOf(row(7.0, CAR_SUV, HURDLE, null), row(22.0, null, null, OVERHEAD_BAR)),
            listOf(row(6.0, null, CAR_SEDAN, null), row(23.0, OVERHEAD_BAR, null, HURDLE)),
            listOf(row(6.0, null, CAR_SUV, null), row(23.0, HURDLE, null, OVERHEAD_BAR)),
            listOf(row(8.0, BLOCKER, null, null), row(21.0, null, BLOCKER, null)),
            listOf(row(8.0, null, null, BLOCKER), row(21.0, null, HURDLE, null)),
            listOf(row(7.0, HURDLE, null, BLOCKER), row(22.0, BLOCKER, null, OVERHEAD_BAR)),
            listOf(row(8.0, null, null, OVERHEAD_BAR), row(21.0, HURDLE, null, null)),
        )

        private fun row(offsetMeters: Double, vararg types: ObstacleType?): ObstaclePatternRow =
            ObstaclePatternRow(offsetMeters, types.mapIndexedNotNull { index, type ->
                type?.let { PatternObstacle(index + LaneMovement.MIN_LANE, it) }
            })

        private fun approachRate(type: ObstacleType, speedMetersPerSecond: Double): Double =
            1.0 + type.oncomingSpeedMetersPerSecond / speedMetersPerSecond

        private fun worldZ(
            distance: Double,
            encounter: Double,
            type: ObstacleType,
            speedMetersPerSecond: Double,
        ): Double = (distance - encounter) * approachRate(type, speedMetersPerSecond)

        private fun firstVisibleZ(type: ObstacleType): Float =
            if (type.oncomingSpeedMetersPerSecond > 0f) ONCOMING_FIRST_VISIBLE_Z else Float.NEGATIVE_INFINITY
    }
}

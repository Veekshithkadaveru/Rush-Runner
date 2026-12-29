package com.example.rushrunner.gameplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToLong

class TrackObstaclePatternsTest {
    @Test
    fun openingIsClearAndStationaryPlacementsFollowTheirReusedRoadSlots() {
        val track = EndlessTrack()
        val patterns = TrackObstaclePatterns(patterns = listOf(listOf(
            row(6.0, -1 to ObstacleType.BLOCKER),
            row(23.0, 1 to ObstacleType.HURDLE),
        )))
        patterns.reset(track)
        val originalSlots = patterns.obstacles.toList()

        assertTrue(sectionPlacements(patterns, 0L).isEmpty())
        assertTrue(patterns.obstacles.filter { it.active }.all { it.z <= -28f })

        repeat(18) {
            val section = track.sectionLengthsTravelled + 2
            val roadSlot = (section % EndlessTrack.SECTION_COUNT).toInt()
            val placements = sectionPlacements(patterns, section)
            assertEquals(2, placements.size)
            assertEquals(track.sectionZ(roadSlot) - 6f, placements[0].z, 0.00001f)
            assertEquals(track.sectionZ(roadSlot) - 23f, placements[1].z, 0.00001f)
            advance(track, patterns, SECTION_NANOS + 27_123_456L)
        }
        for (index in originalSlots.indices) {
            assertSame(originalSlots[index], patterns.obstacles[index])
        }
    }

    @Test
    fun sameSeedReplaysAfterBatchedRoadWrapsAndReset() {
        val seed = 42L
        val stepped = EndlessTrack()
        val batched = EndlessTrack()
        val first = TrackObstaclePatterns(seed)
        val replay = TrackObstaclePatterns(seed)
        first.reset(stepped)
        replay.reset(batched)
        val opening = activePlacements(first)
        assertEquals("seed=$seed", opening, activePlacements(replay))

        repeat(5) {
            repeat(7) { advance(stepped, first, SECTION_NANOS) }
            advance(batched, replay, 7 * SECTION_NANOS)
            assertEquals(
                "seed=$seed section=${stepped.sectionLengthsTravelled}",
                activePlacements(first),
                activePlacements(replay),
            )
        }

        replay.reset(EndlessTrack())
        assertEquals("seed=$seed reset", opening, activePlacements(replay))
        val otherSeed = TrackObstaclePatterns(seed + 1).also { it.reset(EndlessTrack()) }
        assertNotEquals("distinct seeds should vary the opening patterns", opening, activePlacements(otherSeed))
    }

    @Test
    fun safeEmptySectionsSeparateARepeatedImpossibleJoin() {
        val seed = 123L
        val track = EndlessTrack()
        val patterns = TrackObstaclePatterns(seed, patterns = listOf(listOf(
            row(2.0, 0 to ObstacleType.BLOCKER, 1 to ObstacleType.BLOCKER),
            row(28.0, -1 to ObstacleType.BLOCKER, 0 to ObstacleType.BLOCKER),
        )))
        patterns.reset(track)

        // A section is passable by moving from far left to far right. Directly repeating it
        // would require the reverse two-lane move in the 4 m gap at the join.
        for (section in 1L..9L) {
            advance(track, patterns, SECTION_NANOS)
            val populated = sectionPlacements(patterns, section).isNotEmpty()
            assertEquals("seed=$seed section=$section", section % 2L == 1L, populated)
        }
    }

    @Test
    fun noPassingCandidateKeepsTheTrackEmpty() {
        val seed = 81L
        val track = EndlessTrack()
        val patterns = TrackObstaclePatterns(seed, patterns = listOf(
            listOf(row(6.0, -1 to ObstacleType.BLOCKER, 0 to ObstacleType.BLOCKER, 1 to ObstacleType.BLOCKER)),
            listOf(row(6.0, 0 to ObstacleType.CAR_SEDAN), row(22.0, 0 to ObstacleType.HURDLE)),
        ))
        patterns.reset(track)

        // One candidate blocks all lanes. The other would let the player pass but its car
        // intersects the farther hurdle on its approach.
        repeat(18) {
            assertFalse("seed=$seed section=$it", patterns.obstacles.any { it.active })
            advance(track, patterns, SECTION_NANOS)
        }
    }

    @Test
    fun oncomingCarsAdvanceAtTheirCombinedSpeedAndPreserveTheCollisionSweep() {
        val track = EndlessTrack()
        val patterns = TrackObstaclePatterns(patterns = listOf(listOf(
            row(6.0, 0 to ObstacleType.CAR_SEDAN),
        )))
        patterns.reset(track)
        val car = sectionPlacements(patterns, 1L).single()
        assertEquals(-50.4f, car.z, 0.0001f)

        advance(track, patterns, 500_000_000L)
        assertEquals(-50.4f, car.previousZ, 0.0001f)
        assertEquals(-41.4f, car.z, 0.0001f)

        track.advance(3_000_000_000L)
        patterns.advance(track)
        assertTrue(car.active)
        assertTrue(ObstacleCollisionChecker().checkHit(car, 0f, 0f, 1.85f))
        patterns.recycle(track)
        assertFalse(car.active)
    }

    @Test
    fun seededCoursesKeepReachableRoutesThroughSuccessiveJoins() {
        val speed = EndlessTrack.SPEED_METERS_PER_SECOND.toDouble()
        val seeds = (0L..63L).toList() + listOf(-1L, Long.MIN_VALUE, Long.MAX_VALUE, TrackObstaclePatterns.DEFAULT_SEED)
        val seenTypes = mutableSetOf<ObstacleType>()
        var steadyTrafficSections = 0
        var steadyJumpRows = 0
        var steadySlideRows = 0
        for (seed in seeds) {
            val track = EndlessTrack()
            val patterns = TrackObstaclePatterns(seed)
            patterns.reset(track)
            var reachable = ObstacleReachability.start()
            for (section in 0L..71L) {
                val rows = sectionPlacements(patterns, section).groupBy { obstacle ->
                    val rate = 1.0 + obstacle.type.oncomingSpeedMetersPerSecond / speed
                    (track.distanceMeters - obstacle.z / rate).roundToLong()
                }.toSortedMap().map { (encounter, obstacles) ->
                    ObstacleRow(encounter.toDouble(), obstacles.map { obstacle ->
                        seenTypes += obstacle.type
                        PatternObstacle(obstacle.lane, obstacle.type)
                    })
                }
                val context = "seed=$seed section=$section rows=$rows"
                reachable = checkNotNull(ObstacleReachability.extend(reachable, rows, speed)) { context }
                for (type in ObstacleType.entries) {
                    assertTrue(context, patterns.obstacles.count { it.active && it.type == type } <= patterns.poolSize(type))
                }
                if (section >= 24L) {
                    val hazards = rows.flatMap { it.obstacles }
                    if (hazards.any { it.type.oncomingSpeedMetersPerSecond > 0f }) steadyTrafficSections++
                    for (row in rows.filter { it.obstacles.size == LaneMovement.LANE_COUNT }) {
                        if (row.obstacles.any { it.type == ObstacleType.HURDLE }) steadyJumpRows++
                        if (row.obstacles.any { it.type == ObstacleType.OVERHEAD_BAR }) steadySlideRows++
                    }
                }
                advance(track, patterns, SECTION_NANOS)
            }
        }
        assertEquals(ObstacleType.entries.toSet(), seenTypes)
        assertTrue("steady traffic sections=$steadyTrafficSections", steadyTrafficSections >= seeds.size)
        assertTrue("steady mandatory jump rows=$steadyJumpRows", steadyJumpRows >= seeds.size)
        assertTrue("steady mandatory slide rows=$steadySlideRows", steadySlideRows >= seeds.size)
    }

    private fun row(offset: Double, vararg entries: Pair<Int, ObstacleType>): ObstaclePatternRow =
        ObstaclePatternRow(offset, entries.map { (lane, type) -> PatternObstacle(lane, type) })

    private fun sectionPlacements(patterns: TrackObstaclePatterns, section: Long): List<ObstacleInstance> {
        val slotsPerSection = patterns.obstacles.size / EndlessTrack.SECTION_COUNT
        val sectionSlot = (section % EndlessTrack.SECTION_COUNT).toInt()
        val firstIndex = sectionSlot * slotsPerSection
        return patterns.obstacles.subList(firstIndex, firstIndex + slotsPerSection).filter { it.active }
    }

    private fun activePlacements(patterns: TrackObstaclePatterns): List<Placement> =
        patterns.obstacles.filter { it.active }.map { Placement(it.id, it.type, it.lane, it.z) }

    private fun advance(track: EndlessTrack, patterns: TrackObstaclePatterns, elapsedNanos: Long) {
        track.advance(elapsedNanos)
        patterns.advance(track)
        patterns.recycle(track)
    }

    private data class Placement(val id: Int, val type: ObstacleType, val lane: Int, val z: Float)

    private companion object {
        const val SECTION_NANOS = 3_000_000_000L
    }
}

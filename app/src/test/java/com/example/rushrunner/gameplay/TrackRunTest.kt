package com.example.rushrunner.gameplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackRunTest {
    @Test
    fun fiveRetriesFreezeTheResultAndRestoreTheOpeningWithTheSamePools() {
        val run = TrackRun()
        run.reset()
        val slots = run.obstacles.toList()
        val opening = placements(run)
        val startingRoad = roadPositions(run)
        var now = 0L

        repeat(5) { cycle ->
            assertNull(run.result)
            assertEquals(0.0, run.track.distanceMeters, 0.0)
            assertEquals(0L, run.track.sectionLengthsTravelled)
            assertEquals(startingRoad, roadPositions(run))
            assertEquals(LaneMovement.CENTER_LANE, run.laneMovement.targetLane)
            assertEquals(0f, run.laneMovement.currentX, 0f)
            assertFalse(run.laneMovement.isSwitching)
            assertEquals(0f, run.runnerMovement.heightMeters, 0f)
            assertEquals(1.85f, run.runnerMovement.collisionHeightMeters, 0f)
            assertTrue(run.obstacles.none { it.hitEmitted })
            assertEquals(opening, placements(run))
            for (slot in slots.indices) assertSame(slots[slot], run.obstacles[slot])

            now += 2_000_000_000L
            assertEquals(0L, run.advanceFrame(now))
            if (cycle % 2 == 0) assertTrue(run.requestJump()) else assertTrue(run.requestSlide())
            repeat(400) {
                if (run.result == null) {
                    now += FRAME_NANOS
                    run.advanceFrame(now)
                }
            }

            val result = checkNotNull(run.result) { "No crash on cycle ${cycle + 1}" }
            val frozenRoad = roadPositions(run)
            val frozenObstacles = placements(run)
            assertEquals(1, run.obstacles.count { it.hitEmitted })
            assertFalse(run.requestLaneMove(LaneDirection.RIGHT))
            assertFalse(run.requestJump())
            assertFalse(run.requestSlide())

            run.resetFrameClock()
            now += 30_000_000_000L
            repeat(20) {
                now += FRAME_NANOS
                assertEquals(0L, run.advanceFrame(now))
            }
            assertSame(result, run.result)
            assertEquals(result.distanceMeters, run.track.distanceMeters, 0.0)
            assertEquals(frozenRoad, roadPositions(run))
            assertEquals(frozenObstacles, placements(run))
            run.reset()
        }
    }

    @Test
    fun aCrashDuringALaneChangeFreezesTheInterpolatedPositionUntilRetry() {
        val pattern = listOf(ObstaclePatternRow(8.0, listOf(PatternObstacle(1, ObstacleType.BLOCKER))))
        val run = TrackRun(TrackObstaclePatterns(patterns = listOf(pattern)))
        run.reset()
        val movementStart = 2_880_000_000L
        for (time in 0L..movementStart step FRAME_NANOS) run.advanceFrame(time)
        assertTrue(run.requestLaneMove(LaneDirection.RIGHT))

        for (time in movementStart + FRAME_NANOS..3_200_000_000L step FRAME_NANOS) run.advanceFrame(time)
        val result = checkNotNull(run.result)
        val collisionX = run.laneMovement.currentX
        assertEquals(ObstacleType.BLOCKER, result.obstacleType)
        assertTrue(run.laneMovement.isSwitching)
        assertTrue(collisionX > 1.6f && collisionX < LaneMovement.LANE_WIDTH_METERS)

        run.advanceFrame(7_000_000_000L)
        assertEquals(collisionX, run.laneMovement.currentX, 0f)
        assertEquals(result.distanceMeters, run.track.distanceMeters, 0.0)

        run.reset()
        assertEquals(0f, run.laneMovement.currentX, 0f)
        assertEquals(0f, run.laneMovement.velocityX, 0f)
        assertEquals(LaneMovement.CENTER_LANE, run.laneMovement.targetLane)
        assertTrue(run.requestLaneMove(LaneDirection.LEFT))
    }

    @Test
    fun clippingAHurdleOnEitherSideOfTheApexDropsTheRunnerWhileTheCourseStaysFrozen() {
        val run = TrackRun()
        for (framesSinceTakeoff in listOf(4, 35)) {
            run.reset()
            run.advanceFrame(0L)
            assertTrue(run.requestJump())
            var now = FRAME_NANOS
            run.advanceFrame(now)
            repeat(framesSinceTakeoff) {
                now += FRAME_NANOS
                run.advanceFrame(now)
            }
            val hurdle = run.obstacles.first()
            hurdle.place(ObstacleType.HURDLE, lane = LaneMovement.CENTER_LANE, z = -0.1f)
            now += FRAME_NANOS
            run.advanceFrame(now)

            val impact = checkNotNull(run.impact)
            val result = checkNotNull(run.result)
            assertSame(hurdle, impact.obstacle)
            assertEquals(ObstacleType.HURDLE, result.obstacleType)
            assertTrue(impact.wasAirborne)
            assertFalse(impact.hasLanded)
            var previousHeight = run.runnerHeightMeters
            assertEquals(run.runnerMovement.heightMeters, previousHeight, 0f)
            assertTrue(previousHeight in 0.1f..0.85f)
            assertFalse(run.requestJump())
            assertFalse(run.requestLaneMove(LaneDirection.RIGHT))

            val bounds = Aabb()
            repeat(20) {
                now += FRAME_NANOS
                assertEquals(0L, run.advanceFrame(now))
                impact.advance(FRAME_NANOS)
                val height = run.runnerHeightMeters
                if (previousHeight > 0f) assertTrue(height < previousHeight)
                run.writeRunnerBounds(bounds)
                assertEquals(height, bounds.minY, 0f)
                previousHeight = height
            }
            assertTrue(impact.hasLanded)
            assertEquals(0f, run.runnerHeightMeters, 0f)
            assertEquals(-0.1f, hurdle.z, 0f)
            assertSame(result, run.result)
            assertEquals(result.distanceMeters, run.track.distanceMeters, 0.0)

            run.reset()
            assertNull(run.impact)
            assertEquals(0f, run.runnerHeightMeters, 0f)
        }
    }

    private fun placements(run: TrackRun): List<Placement> =
        run.obstacles.filter { it.active }.map { Placement(it.id, it.lane, it.type, it.z, it.previousZ) }

    private fun roadPositions(run: TrackRun): List<Float> =
        List(EndlessTrack.SECTION_COUNT, run.track::sectionZ)

    private data class Placement(val id: Int, val lane: Int, val type: ObstacleType, val z: Float, val previousZ: Float)

    private companion object {
        const val FRAME_NANOS = 20_000_000L
    }
}

package com.example.rushrunner.gameplay

import com.example.rushrunner.gameplay.RunnerMovement.Transition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ObstacleCollisionTest {
    private val checker = ObstacleCollisionChecker()

    @Test
    fun blockerHitsCenterJumpAndSlideButEscapesOnAdjacentLanes() {
        val center = ObstacleInstance(id = 1, type = ObstacleType.BLOCKER, lane = 0, z = 0f)
        assertTrue(checker.checkHit(center, runnerX = 0f, runnerHeightMeters = 0f, runnerCollisionHeightMeters = UPRIGHT_HEIGHT))

        // Jump apex (1.05 m) still hits a 2.40 m blocker.
        center.clearHit()
        assertTrue(checker.checkHit(center, runnerX = 0f, runnerHeightMeters = 1.05f, runnerCollisionHeightMeters = UPRIGHT_HEIGHT))

        // Slide (1.20 m) still hits a ground-level blocker.
        center.clearHit()
        assertTrue(checker.checkHit(center, runnerX = 0f, runnerHeightMeters = 0f, runnerCollisionHeightMeters = SLIDE_HEIGHT))

        // Adjacent lanes escape cleanly.
        center.clearHit()
        assertFalse(checker.checkHit(center, runnerX = -LaneMovement.LANE_WIDTH_METERS, runnerHeightMeters = 0f, runnerCollisionHeightMeters = UPRIGHT_HEIGHT))
        assertFalse(checker.checkHit(center, runnerX = LaneMovement.LANE_WIDTH_METERS, runnerHeightMeters = 0f, runnerCollisionHeightMeters = UPRIGHT_HEIGHT))
    }

    @Test
    fun hurdleHitsUprightAndSlideAndEscapesAtJumpApexOrAdjacentLane() {
        val hurdle = ObstacleInstance(id = 0, type = ObstacleType.HURDLE, lane = 0, z = 0f)
        assertTrue(checker.checkHit(hurdle, runnerX = 0f, runnerHeightMeters = 0f, runnerCollisionHeightMeters = UPRIGHT_HEIGHT))

        hurdle.clearHit()
        assertTrue(checker.checkHit(hurdle, runnerX = 0f, runnerHeightMeters = 0f, runnerCollisionHeightMeters = SLIDE_HEIGHT))

        // Apex height 1.05 m clears hurdle maxY 0.85 m by 0.20 m.
        hurdle.clearHit()
        assertFalse(checker.checkHit(hurdle, runnerX = 0f, runnerHeightMeters = 1.05f, runnerCollisionHeightMeters = UPRIGHT_HEIGHT))
        assertFalse(hurdle.hitEmitted)

        assertFalse(checker.checkHit(hurdle, runnerX = -LaneMovement.LANE_WIDTH_METERS, runnerHeightMeters = 0f, runnerCollisionHeightMeters = UPRIGHT_HEIGHT))
        assertFalse(checker.checkHit(hurdle, runnerX = LaneMovement.LANE_WIDTH_METERS, runnerHeightMeters = 0f, runnerCollisionHeightMeters = UPRIGHT_HEIGHT))
    }

    @Test
    fun realRunnerMovementJumpArcClearsHurdleAtApexAndHitsWhenEarlyOrLate() {
        assertEquals(0, runJumpAgainstHurdle(startZ = -4.0f))
        assertEquals(1, runJumpAgainstHurdle(startZ = -7.6f))
        assertEquals(1, runJumpAgainstHurdle(startZ = -0.8f))
    }

    @Test
    fun overheadBarHitsUprightAndJumpAndEscapesWhenSlidingOrInAdjacentLane() {
        val bar = ObstacleInstance(id = 1, type = ObstacleType.OVERHEAD_BAR, lane = 0, z = 0f)
        assertTrue(checker.checkHit(bar, runnerX = 0f, runnerHeightMeters = 0f, runnerCollisionHeightMeters = UPRIGHT_HEIGHT))

        // Jump puts runner even higher into the bar.
        bar.clearHit()
        assertTrue(checker.checkHit(bar, runnerX = 0f, runnerHeightMeters = 1.05f, runnerCollisionHeightMeters = UPRIGHT_HEIGHT))

        // Slide collider height 1.20 m clears minY 1.38 m by 0.18 m.
        bar.clearHit()
        assertFalse(checker.checkHit(bar, runnerX = 0f, runnerHeightMeters = 0f, runnerCollisionHeightMeters = SLIDE_HEIGHT))
        assertFalse(bar.hitEmitted)

        assertFalse(checker.checkHit(bar, runnerX = -LaneMovement.LANE_WIDTH_METERS, runnerHeightMeters = 0f, runnerCollisionHeightMeters = UPRIGHT_HEIGHT))
        assertFalse(checker.checkHit(bar, runnerX = LaneMovement.LANE_WIDTH_METERS, runnerHeightMeters = 0f, runnerCollisionHeightMeters = UPRIGHT_HEIGHT))
    }

    @Test
    fun movingCarsHitUprightJumpApexAndSlideAndEscapeInAdjacentLanes() {
        for (carType in listOf(ObstacleType.CAR_SEDAN, ObstacleType.CAR_SUV)) {
            val car = ObstacleInstance(id = 10, type = carType, lane = 0, z = 0f)
            assertTrue(carType.oncomingSpeedMetersPerSecond > 0f)
            assertTrue(checker.checkHit(car, runnerX = 0f, runnerHeightMeters = 0f, runnerCollisionHeightMeters = UPRIGHT_HEIGHT))

            // Even at the raised 1.45 m jump apex, runner hits sedan (1.62 m) and SUV (1.88 m).
            car.clearHit()
            assertTrue(checker.checkHit(car, runnerX = 0f, runnerHeightMeters = 1.45f, runnerCollisionHeightMeters = UPRIGHT_HEIGHT))

            car.clearHit()
            assertTrue(checker.checkHit(car, runnerX = 0f, runnerHeightMeters = 0f, runnerCollisionHeightMeters = SLIDE_HEIGHT))

            car.clearHit()
            assertFalse(checker.checkHit(car, runnerX = -LaneMovement.LANE_WIDTH_METERS, runnerHeightMeters = 0f, runnerCollisionHeightMeters = UPRIGHT_HEIGHT))
            assertFalse(checker.checkHit(car, runnerX = LaneMovement.LANE_WIDTH_METERS, runnerHeightMeters = 0f, runnerCollisionHeightMeters = UPRIGHT_HEIGHT))
        }
    }

    @Test
    fun earlySlideRecoveryHitsOverheadBarAtExact1100msBoundary() {
        val runner = RunnerMovement()
        val lane = LaneMovement()
        val bar = ObstacleInstance(id = 1, type = ObstacleType.OVERHEAD_BAR, lane = 0, z = 0f)
        val obstacles = listOf(bar)
        val hits = mutableListOf<Triple<ObstacleType, Int, Float>>()

        assertTrue(runner.requestSlide())
        assertEquals(Transition.SLIDE_START, runner.advance(50_000_000L))
        repeat(21) { assertEquals(Transition.NONE, runner.advance(50_000_000L)) }
        assertEquals(Transition.NONE, runner.advance(49_999_999L))
        assertEquals(SLIDE_HEIGHT, runner.collisionHeightMeters, 0f)

        val beforeRecovery = checker.checkAll(obstacles, lane, runner) { type, id, z ->
            hits.add(Triple(type, id, z))
        }
        assertEquals(0, beforeRecovery)
        assertFalse(bar.hitEmitted)

        // +1 ns crosses 1100 ms recovery boundary: collision height snaps to 1.85 m.
        assertEquals(Transition.NONE, runner.advance(1L))
        assertEquals(UPRIGHT_HEIGHT, runner.collisionHeightMeters, 0f)
        val atRecovery = checker.checkAll(obstacles, lane, runner) { type, id, z ->
            hits.add(Triple(type, id, z))
        }
        assertEquals(1, atRecovery)
        assertEquals(listOf(Triple(ObstacleType.OVERHEAD_BAR, 1, 0f)), hits)
    }

    @Test
    fun recoveringMidOverheadBarEmitsSingleHit() {
        val runner = RunnerMovement()
        val lane = LaneMovement()
        val bar = ObstacleInstance(id = 1, type = ObstacleType.OVERHEAD_BAR, lane = 0, z = -0.35f)
        val obstacles = listOf(bar)
        var hitCount = 0

        assertTrue(runner.requestSlide())
        assertEquals(Transition.SLIDE_START, runner.advance(0L))
        repeat(21) { runner.advance(50_000_000L) }
        runner.advance(49_000_000L)

        // Still sliding while entering the overhead bar.
        assertEquals(0, checker.checkAll(obstacles, lane, runner) { _, _, _ -> hitCount++ })

        // Recover mid-bar (2 ms later) and keep advancing through exit.
        runner.advance(2_000_000L)
        assertEquals(UPRIGHT_HEIGHT, runner.collisionHeightMeters, 0f)
        bar.advanceBy(0.20f)
        assertEquals(1, checker.checkAll(obstacles, lane, runner) { _, _, _ -> hitCount++ })

        repeat(10) {
            bar.advanceBy(0.10f)
            assertEquals(0, checker.checkAll(obstacles, lane, runner) { _, _, _ -> hitCount++ })
        }
        assertEquals(1, hitCount)
    }

    @Test
    fun laneMovementTransitionAcrossObstacleEdgeHitsBelow140AndEscapesAtOrBeyond140() {
        val blocker = ObstacleInstance(id = 2, type = ObstacleType.BLOCKER, lane = 0, z = 0f)
        assertTrue(checker.checkHit(blocker, runnerX = 1.39f, runnerHeightMeters = 0f, runnerCollisionHeightMeters = UPRIGHT_HEIGHT))
        blocker.clearHit()
        assertFalse(checker.checkHit(blocker, runnerX = 1.40f, runnerHeightMeters = 0f, runnerCollisionHeightMeters = UPRIGHT_HEIGHT))
        assertFalse(checker.checkHit(blocker, runnerX = 1.41f, runnerHeightMeters = 0f, runnerCollisionHeightMeters = UPRIGHT_HEIGHT))

        // Drive real LaneMovement rightward across the edge.
        val rightLane = LaneMovement()
        assertTrue(rightLane.requestMove(LaneDirection.RIGHT))
        var sawHitBeforeEdge = false
        var sawEscapeAfterEdge = false
        var previousX = rightLane.currentX
        repeat(300) {
            rightLane.advance(1_000_000L)
            blocker.clearHit()
            val hit = checker.checkHit(blocker, rightLane.currentX, 0f, UPRIGHT_HEIGHT)
            if (rightLane.currentX < 1.40f) {
                assertTrue("Expected hit at x=${rightLane.currentX}", hit)
                sawHitBeforeEdge = true
            } else {
                assertFalse("Expected escape at x=${rightLane.currentX}", hit)
                sawEscapeAfterEdge = true
            }
            assertTrue(rightLane.currentX >= previousX)
            previousX = rightLane.currentX
        }
        assertTrue(sawHitBeforeEdge)
        assertTrue(sawEscapeAfterEdge)

        // Drive real LaneMovement leftward across the symmetric edge.
        val leftLane = LaneMovement()
        assertTrue(leftLane.requestMove(LaneDirection.LEFT))
        var sawLeftHit = false
        var sawLeftEscape = false
        repeat(300) {
            leftLane.advance(1_000_000L)
            blocker.clearHit()
            val hit = checker.checkHit(blocker, leftLane.currentX, 0f, UPRIGHT_HEIGHT)
            if (leftLane.currentX > -1.40f) {
                assertTrue("Expected hit at x=${leftLane.currentX}", hit)
                sawLeftHit = true
            } else {
                assertFalse("Expected escape at x=${leftLane.currentX}", hit)
                sawLeftEscape = true
            }
        }
        assertTrue(sawLeftHit)
        assertTrue(sawLeftEscape)
    }

    @Test
    fun exactBoundaryTouchEscapesWhileTinyPenetrationHitsOnAllAxes() {
        val hurdle = ObstacleInstance(id = 0, type = ObstacleType.HURDLE, lane = 0, z = 0f)
        val bar = ObstacleInstance(id = 1, type = ObstacleType.OVERHEAD_BAR, lane = 0, z = 0f)

        // X axis: 1.05 + 0.35 = 1.40
        assertFalse(checker.checkHit(hurdle, runnerX = 1.40f, runnerHeightMeters = 0f, runnerCollisionHeightMeters = UPRIGHT_HEIGHT))
        assertTrue(checker.checkHit(hurdle, runnerX = 1.399f, runnerHeightMeters = 0f, runnerCollisionHeightMeters = UPRIGHT_HEIGHT))
        hurdle.clearHit()
        assertFalse(checker.checkHit(hurdle, runnerX = -1.40f, runnerHeightMeters = 0f, runnerCollisionHeightMeters = UPRIGHT_HEIGHT))
        assertTrue(checker.checkHit(hurdle, runnerX = -1.399f, runnerHeightMeters = 0f, runnerCollisionHeightMeters = UPRIGHT_HEIGHT))

        // Y axis bottom face (runnerMinY == hurdleMaxY = 0.85)
        hurdle.clearHit()
        assertFalse(checker.checkHit(hurdle, runnerX = 0f, runnerHeightMeters = 0.85f, runnerCollisionHeightMeters = UPRIGHT_HEIGHT))
        assertTrue(checker.checkHit(hurdle, runnerX = 0f, runnerHeightMeters = 0.849f, runnerCollisionHeightMeters = UPRIGHT_HEIGHT))

        // Y axis top face (runnerMaxY == barMinY = 1.38)
        assertFalse(checker.checkHit(bar, runnerX = 0f, runnerHeightMeters = 0f, runnerCollisionHeightMeters = 1.38f))
        assertTrue(checker.checkHit(bar, runnerX = 0f, runnerHeightMeters = 0f, runnerCollisionHeightMeters = 1.381f))

        // Z axis: hurdle halfDepth 0.18 + runner halfDepth 0.25 = 0.43
        hurdle.reset(-0.43f)
        assertFalse(checker.checkHit(hurdle, runnerX = 0f, runnerHeightMeters = 0f, runnerCollisionHeightMeters = UPRIGHT_HEIGHT))
        hurdle.reset(-0.429f)
        assertTrue(checker.checkHit(hurdle, runnerX = 0f, runnerHeightMeters = 0f, runnerCollisionHeightMeters = UPRIGHT_HEIGHT))

        hurdle.reset(0.43f)
        assertFalse(checker.checkHit(hurdle, runnerX = 0f, runnerHeightMeters = 0f, runnerCollisionHeightMeters = UPRIGHT_HEIGHT))
        hurdle.reset(0.429f)
        assertTrue(checker.checkHit(hurdle, runnerX = 0f, runnerHeightMeters = 0f, runnerCollisionHeightMeters = UPRIGHT_HEIGHT))

        // Direct Aabb open-interior boundary check.
        val a = Aabb(0f, 0f, 0f, 1f, 1f, 1f)
        assertFalse(a.overlaps(Aabb(1f, 0f, 0f, 2f, 1f, 1f)))
        assertFalse(a.overlaps(Aabb(0f, 1f, 0f, 1f, 2f, 1f)))
        assertFalse(a.overlaps(Aabb(0f, 0f, 1f, 1f, 1f, 2f)))
        assertTrue(a.overlaps(Aabb(0.999f, 0.999f, 0.999f, 2f, 2f, 2f)))
    }

    @Test
    fun largeStepSweptZPreventsTunneling() {
        val blocker = ObstacleInstance(id = 2, type = ObstacleType.BLOCKER, lane = 0, z = -10f)
        blocker.advanceBy(20f)
        assertEquals(-10f, blocker.previousZ, 0f)
        assertEquals(10f, blocker.z, 0f)

        val runnerBounds = Aabb()
        val instantaneousBounds = Aabb()
        val sweptBounds = Aabb()
        checker.writeRunnerBounds(0f, 0f, UPRIGHT_HEIGHT, runnerBounds)
        blocker.writeBounds(instantaneousBounds, swept = false)
        blocker.writeBounds(sweptBounds, swept = true)

        assertFalse(runnerBounds.overlaps(instantaneousBounds))
        assertTrue(runnerBounds.overlaps(sweptBounds))
        assertTrue(checker.checkHit(blocker, runnerX = 0f, runnerHeightMeters = 0f, runnerCollisionHeightMeters = UPRIGHT_HEIGHT))
    }

    @Test
    fun showcaseUsesAllThreeLanesIncludesMovingCarsAndAvoidsOverlaps() {
        val showcase = ObstacleShowcase()
        assertEquals(6, showcase.obstacles.size)
        val lanes = showcase.obstacles.map { it.lane }.toSet()
        assertEquals(setOf(LaneMovement.MIN_LANE, LaneMovement.CENTER_LANE, LaneMovement.MAX_LANE), lanes)
        val hurdleLanes = showcase.obstacles.filter { it.type == ObstacleType.HURDLE }.map { it.lane }.toSet()
        assertTrue(LaneMovement.MIN_LANE in hurdleLanes && LaneMovement.MAX_LANE in hurdleLanes)
        assertTrue(showcase.obstacles.any { it.type == ObstacleType.CAR_SEDAN })
        assertTrue(showcase.obstacles.any { it.type == ObstacleType.CAR_SUV })

        val sedanBefore = showcase.obstacles.first { it.type == ObstacleType.CAR_SEDAN }.z
        val hurdleBefore = showcase.obstacles.first { it.type == ObstacleType.HURDLE }.z
        showcase.advance(deltaZ = 10f, elapsedSeconds = 1f)
        val sedanAfter = showcase.obstacles.first { it.type == ObstacleType.CAR_SEDAN }.z
        val hurdleAfter = showcase.obstacles.first { it.type == ObstacleType.HURDLE }.z
        assertEquals(18f, sedanAfter - sedanBefore, 0.001f)
        assertEquals(10f, hurdleAfter - hurdleBefore, 0.001f)

        // Simulate 120 s in 100 ms steps: verify zero same-lane overlaps on screen and clean bounds.
        showcase.reset()
        repeat(1_200) {
            showcase.advance(deltaZ = 1.0f, elapsedSeconds = 0.1f)
            showcase.recyclePassed()
            for (i in showcase.obstacles.indices) {
                val a = showcase.obstacles[i]
                assertTrue("z=${a.z} out of range", a.z <= ObstacleShowcase.RECYCLE_Z_METERS)
                for (j in i + 1 until showcase.obstacles.size) {
                    val b = showcase.obstacles[j]
                    if (a.lane != b.lane) continue
                    if (a.z < -95f || b.z < -95f) continue
                    val dist = kotlin.math.abs(a.z - b.z)
                    val minDist = a.type.halfDepthMeters + b.type.halfDepthMeters
                    assertTrue(
                        "Same-lane overlap between ${a.type}@${a.z} and ${b.type}@${b.z} in lane ${a.lane}",
                        dist >= minDist,
                    )
                }
            }
        }
    }

    @Test
    fun showcaseAdvancesChecksBeforeRecycleAndWrapsLargeStepsCleanly() {
        val showcase = ObstacleShowcase()
        // Giant step sweeps all six obstacles across z = 0 (-92 -> 8.1 wraps too).
        showcase.advance(100.1f)
        val hits = checker.checkAll(showcase.obstacles, LaneMovement.CENTER_LANE * LaneMovement.LANE_WIDTH_METERS, 0f, UPRIGHT_HEIGHT) { _, _, _ -> }
        // Only center-lane items (overhead bar + SUV) hit the center runner.
        assertEquals(2, hits)

        showcase.recyclePassed()
        for (obstacle in showcase.obstacles) {
            assertTrue("Expected z <= 8 but got ${obstacle.z}", obstacle.z <= ObstacleShowcase.RECYCLE_Z_METERS)
            assertEquals(obstacle.z, obstacle.previousZ, 0f)
            assertFalse(obstacle.hitEmitted)
            assertTrue(obstacle.active)
        }

        showcase.advance(10_000f)
        showcase.recyclePassed()
        for (obstacle in showcase.obstacles) {
            assertTrue("Expected z <= 8 but got ${obstacle.z}", obstacle.z <= ObstacleShowcase.RECYCLE_Z_METERS)
            assertFalse(obstacle.hitEmitted)
        }
    }

    @Test
    fun emitsExactlyOneHitPerCollisionAndReArmsAfterClearResetOrRecycle() {
        val blocker = ObstacleInstance(id = 2, type = ObstacleType.BLOCKER, lane = 0, z = -2f)
        val obstacles = listOf(blocker)
        var hitCount = 0

        repeat(80) {
            blocker.advanceBy(0.05f)
            checker.checkAll(obstacles, 0f, 0f, UPRIGHT_HEIGHT) { _, _, _ -> hitCount++ }
        }
        assertEquals(1, hitCount)
        assertTrue(blocker.hitEmitted)

        // Reset back to -2f and pass again -> second hit emitted.
        blocker.reset(-2f)
        assertFalse(blocker.hitEmitted)
        repeat(80) {
            blocker.advanceBy(0.05f)
            checker.checkAll(obstacles, 0f, 0f, UPRIGHT_HEIGHT) { _, _, _ -> hitCount++ }
        }
        assertEquals(2, hitCount)

        // Clearing while still overlapping re-arms immediately.
        blocker.reset(0f)
        assertEquals(1, checker.checkAll(obstacles, 0f, 0f, UPRIGHT_HEIGHT) { _, _, _ -> hitCount++ })
        assertEquals(0, checker.checkAll(obstacles, 0f, 0f, UPRIGHT_HEIGHT) { _, _, _ -> hitCount++ })
        blocker.clearHit()
        assertEquals(1, checker.checkAll(obstacles, 0f, 0f, UPRIGHT_HEIGHT) { _, _, _ -> hitCount++ })
        assertEquals(4, hitCount)
    }

    @Test
    fun ignoresInactiveObstaclesNonPositiveDeltaNonFiniteInputsAndResetsShowcase() {
        val obstacle = ObstacleInstance(id = 0, type = ObstacleType.BLOCKER, lane = 0, z = 0f)
        obstacle.active = false
        assertFalse(checker.checkHit(obstacle, 0f, 0f, UPRIGHT_HEIGHT))
        assertFalse(obstacle.hitEmitted)

        obstacle.active = true
        obstacle.reset(-5f)
        obstacle.advanceBy(0f)
        assertEquals(-5f, obstacle.z, 0f)
        assertEquals(-5f, obstacle.previousZ, 0f)
        obstacle.advanceBy(-2f)
        assertEquals(-5f, obstacle.z, 0f)
        assertEquals(-5f, obstacle.previousZ, 0f)
        obstacle.advanceBy(Float.NaN)
        assertEquals(-5f, obstacle.z, 0f)
        obstacle.advanceBy(Float.POSITIVE_INFINITY)
        assertEquals(-5f, obstacle.z, 0f)
        obstacle.advanceBy(Float.NEGATIVE_INFINITY)
        assertEquals(-5f, obstacle.z, 0f)
        obstacle.reset(Float.MAX_VALUE)
        obstacle.advanceBy(Float.MAX_VALUE)
        assertEquals(Float.MAX_VALUE, obstacle.z, 0f)
        assertEquals(Float.MAX_VALUE, obstacle.previousZ, 0f)

        obstacle.reset(0f)
        assertFalse(checker.checkHit(obstacle, Float.NaN, 0f, UPRIGHT_HEIGHT))
        assertFalse(checker.checkHit(obstacle, 0f, Float.POSITIVE_INFINITY, UPRIGHT_HEIGHT))
        assertFalse(checker.checkHit(obstacle, 0f, 0f, Float.NaN))
        assertFalse(checker.checkHit(obstacle, 0f, 0f, 0f))
        assertFalse(checker.checkHit(obstacle, 0f, 0f, -1f))
        assertFalse(obstacle.hitEmitted)

        val showcase = ObstacleShowcase()
        showcase.advance(52f)
        assertEquals(1, checker.checkAll(showcase.obstacles, 0f, 0f, UPRIGHT_HEIGHT) { _, _, _ -> })
        showcase.obstacles[2].place(ObstacleType.HURDLE, lane = 1, z = -3f, active = false)

        showcase.reset()
        assertEquals(ObstacleType.HURDLE, showcase.obstacles[0].type)
        assertEquals(LaneMovement.MIN_LANE, showcase.obstacles[0].lane)
        assertEquals(-24f, showcase.obstacles[0].z, 0f)
        assertEquals(ObstacleType.CAR_SEDAN, showcase.obstacles[1].type)
        assertEquals(LaneMovement.MAX_LANE, showcase.obstacles[1].lane)
        assertEquals(ObstacleType.OVERHEAD_BAR, showcase.obstacles[2].type)
        assertEquals(LaneMovement.CENTER_LANE, showcase.obstacles[2].lane)
        assertEquals(-50f, showcase.obstacles[2].z, 0f)
        assertEquals(ObstacleType.BLOCKER, showcase.obstacles[3].type)
        assertEquals(ObstacleType.HURDLE, showcase.obstacles[4].type)
        assertEquals(ObstacleType.CAR_SUV, showcase.obstacles[5].type)
        for (item in showcase.obstacles) {
            assertEquals(item.z, item.previousZ, 0f)
            assertTrue(item.active)
            assertFalse(item.hitEmitted)
        }
    }

    @Test
    fun writesExpectedRunnerAndObstacleBounds() {
        val bounds = Aabb()
        checker.writeRunnerBounds(currentX = 1.5f, heightMeters = 0.5f, collisionHeightMeters = SLIDE_HEIGHT, out = bounds)
        assertEquals(1.15f, bounds.minX, 0.0001f)
        assertEquals(1.85f, bounds.maxX, 0.0001f)
        assertEquals(0.5f, bounds.minY, 0.0001f)
        assertEquals(1.7f, bounds.maxY, 0.0001f)
        assertEquals(-0.25f, bounds.minZ, 0.0001f)
        assertEquals(0.25f, bounds.maxZ, 0.0001f)

        val bar = ObstacleInstance(id = 1, type = ObstacleType.OVERHEAD_BAR, lane = -1, z = -5f)
        bar.advanceBy(2f)
        bar.writeBounds(bounds, swept = false)
        assertEquals(-4.05f, bounds.minX, 0.0001f)
        assertEquals(-1.95f, bounds.maxX, 0.0001f)
        assertEquals(1.38f, bounds.minY, 0.0001f)
        assertEquals(2.30f, bounds.maxY, 0.0001f)
        assertEquals(-3.22f, bounds.minZ, 0.0001f)
        assertEquals(-2.78f, bounds.maxZ, 0.0001f)

        bar.writeBounds(bounds, swept = true)
        assertEquals(-5.22f, bounds.minZ, 0.0001f)
        assertEquals(-2.78f, bounds.maxZ, 0.0001f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsLaneBelowMin() {
        ObstacleInstance(id = 0, type = ObstacleType.HURDLE, lane = -2, z = 0f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsLaneAboveMax() {
        ObstacleInstance(id = 0, type = ObstacleType.HURDLE, lane = 2, z = 0f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonFiniteZ() {
        ObstacleInstance(id = 0, type = ObstacleType.HURDLE, lane = 0, z = Float.NaN)
    }

    private fun runJumpAgainstHurdle(startZ: Float): Int {
        val runner = RunnerMovement()
        val lane = LaneMovement()
        val hurdle = ObstacleInstance(id = 0, type = ObstacleType.HURDLE, lane = 0, z = startZ)
        val obstacles = listOf(hurdle)
        var hitCount = 0

        assertTrue(runner.requestJump())
        assertEquals(Transition.JUMP, runner.advance(0L))

        val frameNanos = 10_000_000L
        val deltaZ = 0.10f // 10 m/s * 0.01 s
        repeat(90) {
            runner.advance(frameNanos)
            hurdle.advanceBy(deltaZ)
            checker.checkAll(obstacles, lane, runner) { _, _, _ -> hitCount++ }
        }
        return hitCount
    }

    private companion object {
        const val UPRIGHT_HEIGHT = 1.85f
        const val SLIDE_HEIGHT = 1.20f
    }
}

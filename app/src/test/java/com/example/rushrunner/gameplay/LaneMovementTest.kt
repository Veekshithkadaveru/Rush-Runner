package com.example.rushrunner.gameplay

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LaneMovementTest {
    @Test
    fun startsCenteredAndIdle() {
        val movement = LaneMovement()

        assertEquals(3, LaneMovement.LANE_COUNT)
        assertEquals(LaneMovement.CENTER_LANE, movement.targetLane)
        assertEquals(0f, movement.currentX, 0f)
        assertEquals(0f, movement.targetX, 0f)
        assertEquals(0f, movement.velocityX, 0f)
        assertEquals(0f, movement.bankFactor, 0f)
        assertFalse(movement.isSwitching)
    }

    @Test
    fun singleMoveLeftAndRightProgressSmoothlyAndSettleWithoutOvershoot() {
        for (direction in LaneDirection.entries) {
            val movement = LaneMovement()
            val expectedTargetX = direction.step * LaneMovement.LANE_WIDTH_METERS

            assertTrue(movement.requestMove(direction))
            assertEquals(direction.step, movement.targetLane)
            assertEquals(expectedTargetX, movement.targetX, 0f)
            assertTrue(movement.isSwitching)

            var previousX = movement.currentX
            var peakBank = 0f
            repeat(16) {
                movement.advance(10_000_000L)
                if (direction == LaneDirection.LEFT) {
                    assertTrue(movement.currentX < previousX)
                    assertTrue(movement.currentX >= expectedTargetX)
                    assertTrue(movement.bankFactor <= 0f)
                } else {
                    assertTrue(movement.currentX > previousX)
                    assertTrue(movement.currentX <= expectedTargetX)
                    assertTrue(movement.bankFactor >= 0f)
                }
                peakBank = maxOf(peakBank, abs(movement.bankFactor))
                previousX = movement.currentX
            }
            // By 160 ms the spring covers most of the lane smoothly while banking cleanly near peak.
            assertTrue(abs(movement.currentX) > 2.5f)
            assertTrue(peakBank > 0.9f)
            assertTrue(peakBank <= 1.0f)

            movement.advance(400_000_000L)
            assertFalse(movement.isSwitching)
            assertEquals(expectedTargetX, movement.currentX, 0f)
            assertEquals(0f, movement.velocityX, 0f)
            assertEquals(0f, movement.bankFactor, 0f)
            assertEquals(direction.step, movement.targetLane)
        }
    }

    @Test
    fun edgeRequestsAreRejectedAndPreserveActiveEdgeTransition() {
        for (direction in LaneDirection.entries) {
            val movement = LaneMovement()
            val edgeX = direction.step * LaneMovement.LANE_WIDTH_METERS

            assertTrue(movement.requestMove(direction))
            movement.advance(40_000_000L)
            val midTransitionX = movement.currentX
            val midTransitionV = movement.velocityX

            assertFalse(movement.requestMove(direction))
            assertEquals(direction.step, movement.targetLane)
            assertEquals(edgeX, movement.targetX, 0f)
            assertEquals(midTransitionX, movement.currentX, 0f)
            assertEquals(midTransitionV, movement.velocityX, 0f)
            assertTrue(movement.isSwitching)

            movement.advance(500_000_000L)
            assertFalse(movement.isSwitching)
            assertEquals(edgeX, movement.currentX, 0f)
            assertEquals(0f, movement.velocityX, 0f)

            assertFalse(movement.requestMove(direction))
            assertFalse(movement.isSwitching)
            assertEquals(direction.step, movement.targetLane)
            assertEquals(edgeX, movement.currentX, 0f)
        }
    }

    @Test
    fun midTransitionReversalKeepsMomentumAndSettlesWithoutOvershootingTarget() {
        val movement = LaneMovement()

        assertTrue(movement.requestMove(LaneDirection.LEFT))
        movement.advance(50_000_000L)
        val reversalStartX = movement.currentX
        val reversalStartV = movement.velocityX
        assertTrue(reversalStartX < -0.5f)
        assertTrue(reversalStartV < 0f)

        assertTrue(movement.requestMove(LaneDirection.RIGHT))
        assertEquals(LaneMovement.CENTER_LANE, movement.targetLane)
        assertEquals(0f, movement.targetX, 0f)
        assertEquals(reversalStartX, movement.currentX, 0f)
        // Velocity stays continuous across the reversal instead of snapping to zero.
        assertEquals(reversalStartV, movement.velocityX, 0f)
        assertTrue(movement.isSwitching)

        repeat(60) {
            movement.advance(10_000_000L)
            assertTrue(movement.currentX >= -LaneMovement.LANE_WIDTH_METERS)
            assertTrue(movement.currentX <= 0f)
        }
        assertFalse(movement.isSwitching)
        assertEquals(0f, movement.currentX, 0f)
        assertEquals(0f, movement.velocityX, 0f)
        assertEquals(0f, movement.bankFactor, 0f)
    }

    @Test
    fun sequentialSwipesReachExactTargetWithoutOvershoot() {
        val movement = LaneMovement()

        assertTrue(movement.requestMove(LaneDirection.LEFT))
        movement.advance(500_000_000L)
        assertEquals(-3f, movement.currentX, 0f)
        assertFalse(movement.isSwitching)

        assertTrue(movement.requestMove(LaneDirection.RIGHT))
        movement.advance(500_000_000L)
        assertEquals(0f, movement.currentX, 0f)
        assertFalse(movement.isSwitching)

        assertTrue(movement.requestMove(LaneDirection.RIGHT))
        movement.advance(500_000_000L)
        assertEquals(3f, movement.currentX, 0f)
        assertEquals(LaneMovement.MAX_LANE, movement.targetLane)
        assertFalse(movement.isSwitching)
    }

    @Test
    fun midFlightSameDirectionSwipeCarriesMomentumWithoutOvershoot() {
        val movement = LaneMovement()

        assertTrue(movement.requestMove(LaneDirection.LEFT))
        movement.advance(500_000_000L)
        assertEquals(-3f, movement.currentX, 0f)

        assertTrue(movement.requestMove(LaneDirection.RIGHT))
        movement.advance(60_000_000L)
        val beforeSecondX = movement.currentX
        val beforeSecondV = movement.velocityX
        assertTrue(beforeSecondX > -3f && beforeSecondX < 0f)
        assertTrue(beforeSecondV > 0f)

        assertTrue(movement.requestMove(LaneDirection.RIGHT))
        assertEquals(LaneMovement.MAX_LANE, movement.targetLane)
        assertEquals(3f, movement.targetX, 0f)
        assertEquals(beforeSecondX, movement.currentX, 0f)
        assertEquals(beforeSecondV, movement.velocityX, 0f)

        var previousX = movement.currentX
        repeat(60) {
            movement.advance(10_000_000L)
            assertTrue(movement.currentX >= previousX)
            assertTrue(movement.currentX <= 3f)
            previousX = movement.currentX
        }
        assertFalse(movement.isSwitching)
        assertEquals(3f, movement.currentX, 0f)
        assertEquals(0f, movement.velocityX, 0f)
    }

    @Test
    fun progressionMatchesAcrossFrameRatesUnevenStepsAndHugeDeltas() {
        val sampleAt100Ms = mutableListOf<Float>()
        for (updatesPerSecond in listOf(30, 60, 120)) {
            val movement = LaneMovement()
            assertTrue(movement.requestMove(LaneDirection.LEFT))
            var previousTimeNanos = 0L
            for (frame in 1..updatesPerSecond) {
                val frameTimeNanos = frame * 1_000_000_000L / updatesPerSecond
                movement.advance(frameTimeNanos - previousTimeNanos)
                previousTimeNanos = frameTimeNanos

                val reference = LaneMovement()
                reference.requestMove(LaneDirection.LEFT)
                reference.advance(frameTimeNanos)
                assertEquals(reference.currentX, movement.currentX, 1e-4f)
                assertEquals(reference.velocityX, movement.velocityX, 1e-3f)

                if (frameTimeNanos == 100_000_000L) {
                    sampleAt100Ms += movement.currentX
                }
            }
            assertEquals(-3f, movement.currentX, 0f)
            assertFalse(movement.isSwitching)
        }
        assertEquals(3, sampleAt100Ms.size)
        assertEquals(sampleAt100Ms[0], sampleAt100Ms[1], 1e-4f)
        assertEquals(sampleAt100Ms[1], sampleAt100Ms[2], 1e-4f)

        val uneven = LaneMovement()
        val singleStep = LaneMovement()
        assertTrue(uneven.requestMove(LaneDirection.RIGHT))
        assertTrue(singleStep.requestMove(LaneDirection.RIGHT))
        for (delta in listOf(17_000_000L, 41_000_000L, 7_000_000L, 15_000_000L)) {
            uneven.advance(delta)
        }
        singleStep.advance(80_000_000L)
        assertEquals(singleStep.currentX, uneven.currentX, 1e-4f)
        assertEquals(singleStep.velocityX, uneven.velocityX, 1e-3f)

        val overflowGuard = LaneMovement()
        assertTrue(overflowGuard.requestMove(LaneDirection.LEFT))
        overflowGuard.advance(1L)
        overflowGuard.advance(Long.MAX_VALUE)
        assertFalse(overflowGuard.isSwitching)
        assertEquals(-3f, overflowGuard.currentX, 0f)
        assertEquals(0f, overflowGuard.velocityX, 0f)
    }

    @Test
    fun ignoresNonPositiveStepsAndResetRestoresCenterMidTransition() {
        val movement = LaneMovement()

        assertTrue(movement.requestMove(LaneDirection.RIGHT))
        movement.advance(40_000_000L)
        val midX = movement.currentX
        val midV = movement.velocityX

        movement.advance(0L)
        movement.advance(-10_000_000L)
        movement.advance(Long.MIN_VALUE)
        assertEquals(midX, movement.currentX, 0f)
        assertEquals(midV, movement.velocityX, 0f)
        assertTrue(movement.isSwitching)

        movement.reset()
        assertEquals(LaneMovement.CENTER_LANE, movement.targetLane)
        assertEquals(0f, movement.currentX, 0f)
        assertEquals(0f, movement.targetX, 0f)
        assertEquals(0f, movement.velocityX, 0f)
        assertEquals(0f, movement.bankFactor, 0f)
        assertFalse(movement.isSwitching)

        movement.advance(500_000_000L)
        assertEquals(0f, movement.currentX, 0f)
        assertFalse(movement.isSwitching)
    }
}

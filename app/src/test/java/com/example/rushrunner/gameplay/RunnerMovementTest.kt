package com.example.rushrunner.gameplay

import com.example.rushrunner.gameplay.RunnerMovement.Transition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RunnerMovementTest {
    @Test
    fun slideLowersImmediatelyAndRecoversAtTheSameTimeAcrossUpdateRates() {
        for (updatesPerSecond in listOf(30, 60, 120)) {
            val runner = RunnerMovement()
            assertEquals(1.85f, runner.collisionHeightMeters, 0f)
            assertTrue(runner.requestSlide())
            assertEquals(1.20f, runner.collisionHeightMeters, 0f)
            assertEquals(Transition.SLIDE_START, runner.advance(50_000_000L))
            assertEquals(0L, runner.poseStepNanos)

            var lastTimeNanos = 0L
            var recoveryCount = 0
            var previousHeight = runner.collisionHeightMeters
            for (frame in 1..(updatesPerSecond * 2)) {
                val timeNanos = frame * 1_000_000_000L / updatesPerSecond
                val transition = runner.advance(timeNanos - lastTimeNanos)
                val expectedHeight = if (timeNanos < 800_000_000L) 1.20f else 1.85f
                assertEquals(expectedHeight, runner.collisionHeightMeters, 0f)
                if (runner.collisionHeightMeters != previousHeight) recoveryCount++
                val expectedProgress = ((timeNanos - 800_000_000L) / 150_000_000.0).coerceIn(0.0, 1.0)
                assertEquals(expectedProgress.toFloat(), runner.slideRecoveryProgress, 0.000001f)
                val crossedEnd = lastTimeNanos < 950_000_000L && timeNanos >= 950_000_000L
                val expectedTransition = if (crossedEnd) Transition.SLIDE_END else Transition.NONE
                assertEquals(expectedTransition, transition)
                if (crossedEnd) assertEquals(timeNanos - 950_000_000L, runner.poseStepNanos)
                assertEquals(0f, runner.heightMeters, 0f)
                previousHeight = runner.collisionHeightMeters
                lastTimeNanos = timeNanos
            }
            assertEquals(1, recoveryCount)
        }
    }

    @Test
    fun repeatedDownAndUpRequestsDoNotRestartOrQueueDuringSlideAndRecovery() {
        val runner = RunnerMovement()
        assertTrue(runner.requestSlide())
        assertFalse(runner.requestSlide())
        assertFalse(runner.requestJump())
        assertEquals(Transition.SLIDE_START, runner.advance(0L))

        repeat(15) { assertEquals(Transition.NONE, runner.advance(50_000_000L)) }
        assertEquals(Transition.NONE, runner.advance(49_999_999L))
        assertEquals(1.20f, runner.collisionHeightMeters, 0f)
        assertFalse(runner.requestSlide())
        assertFalse(runner.requestJump())

        assertEquals(Transition.NONE, runner.advance(1L))
        assertEquals(1.85f, runner.collisionHeightMeters, 0f)
        assertFalse(runner.requestSlide())
        assertFalse(runner.requestJump())

        repeat(2) { assertEquals(Transition.NONE, runner.advance(50_000_000L)) }
        assertEquals(Transition.NONE, runner.advance(41_000_000L))
        assertEquals(Transition.SLIDE_END, runner.advance(20_000_000L))
        assertEquals(11_000_000L, runner.poseStepNanos)
        assertEquals(Transition.NONE, runner.advance(16_000_000L))
        assertEquals(16_000_000L, runner.poseStepNanos)
        assertEquals(1.85f, runner.collisionHeightMeters, 0f)

        assertTrue(runner.requestJump())
        assertEquals(Transition.JUMP, runner.advance(16_000_000L))
        assertEquals(0L, runner.poseStepNanos)
    }

    @Test
    fun slideRequestsDuringTakeoffAndFlightDoNotChangeTheJumpOrQueueASlide() {
        val runner = RunnerMovement()
        assertTrue(runner.requestJump())
        assertFalse(runner.requestSlide())
        assertEquals(Transition.JUMP, runner.advance(50_000_000L))

        repeat(15) {
            assertEquals(Transition.NONE, runner.advance(50_000_000L))
            assertEquals(1.85f, runner.collisionHeightMeters, 0f)
            assertFalse(runner.requestSlide())
        }
        assertEquals(Transition.NONE, runner.advance(41_000_000L))
        assertTrue(runner.heightMeters > 0f)
        assertFalse(runner.requestSlide())
        assertEquals(Transition.LAND, runner.advance(20_000_000L))
        assertEquals(11_000_000L, runner.poseStepNanos)
        assertEquals(0f, runner.heightMeters, 0f)
        assertEquals(1f, runner.flightProgress, 0f)
        assertEquals(Transition.NONE, runner.advance(16_000_000L))
        assertEquals(1.85f, runner.collisionHeightMeters, 0f)

        assertTrue(runner.requestSlide())
        assertEquals(Transition.SLIDE_START, runner.advance(16_000_000L))
        assertEquals(1.20f, runner.collisionHeightMeters, 0f)
    }

    @Test
    fun frameClockResetPreservesAnAcceptedSlideAndSkipsPausedTime() {
        val track = EndlessTrack()
        val runner = RunnerMovement()
        track.advanceFrame(0L)
        assertTrue(runner.requestSlide())

        runner.clearPendingInput()
        track.resetFrameClock()
        val firstResumeNanos = 10_000_000_000L
        assertEquals(Transition.SLIDE_START, runner.advance(track.advanceFrame(firstResumeNanos)))
        assertEquals(1.20f, runner.collisionHeightMeters, 0f)

        for (frame in 1..15) runner.advance(track.advanceFrame(firstResumeNanos + frame * 50_000_000L))
        runner.advance(track.advanceFrame(firstResumeNanos + 799_999_999L))
        runner.clearPendingInput()
        track.resetFrameClock()
        val secondResumeNanos = 20_000_000_000L
        assertEquals(Transition.NONE, runner.advance(track.advanceFrame(secondResumeNanos)))
        assertEquals(1.20f, runner.collisionHeightMeters, 0f)
        assertEquals(Transition.NONE, runner.advance(track.advanceFrame(secondResumeNanos + 1L)))
        assertEquals(1.85f, runner.collisionHeightMeters, 0f)
        assertEquals(0f, runner.slideRecoveryProgress, 0f)
    }

    @Test
    fun boundsLargeUpdatesAndClearsPendingOrActiveActionsWhenReset() {
        val runner = RunnerMovement()
        assertTrue(runner.requestJump())
        runner.clearPendingInput()
        assertEquals(Transition.NONE, runner.advance(0L))

        assertTrue(runner.requestSlide())
        assertEquals(Transition.SLIDE_START, runner.advance(0L))
        assertEquals(Transition.NONE, runner.advance(Long.MIN_VALUE))
        assertEquals(0L, runner.poseStepNanos)
        assertEquals(Transition.NONE, runner.advance(Long.MAX_VALUE))
        assertEquals(50_000_000L, runner.poseStepNanos)
        assertEquals(1.20f, runner.collisionHeightMeters, 0f)

        runner.reset()
        assertEquals(1.85f, runner.collisionHeightMeters, 0f)
        assertEquals(1f, runner.slideRecoveryProgress, 0f)
        assertEquals(0L, runner.poseStepNanos)
        assertTrue(runner.requestSlide())
        runner.reset()
        assertEquals(Transition.NONE, runner.advance(16_000_000L))
        assertEquals(1.85f, runner.collisionHeightMeters, 0f)
    }
}

package com.example.rushrunner.gameplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JumpMovementTest {
    @Test
    fun apexAirtimeAndTouchdownMatchAt30_60And120Hz() {
        for (updatesPerSecond in listOf(30, 60, 120)) {
            val jump = JumpMovement()
            assertTrue(jump.requestJump())

            var previousTimeNanos = 0L
            var contactTimeNanos = -1L
            var peakHeight = 0f
            var peakTimeNanos = 0L
            for (frame in 1..updatesPerSecond) {
                val frameTimeNanos = frame * 1_000_000_000L / updatesPerSecond
                if (jump.advance(frameTimeNanos - previousTimeNanos)) {
                    assertEquals(-1L, contactTimeNanos)
                    contactTimeNanos = frameTimeNanos - jump.landingRemainderNanos
                }

                val height = jump.heightMeters
                if (height > peakHeight) {
                    peakHeight = height
                    peakTimeNanos = frameTimeNanos
                }
                val progress = frameTimeNanos / 600_000_000.0
                val expectedHeight = (4.0 * 1.05 * progress * (1.0 - progress)).coerceAtLeast(0.0)
                assertEquals(expectedHeight.toFloat(), height, 0.00001f)
                assertEquals(frameTimeNanos < 600_000_000L, jump.isAirborne)
                previousTimeNanos = frameTimeNanos
            }
            assertEquals(1.05f, peakHeight, 0.00001f)
            assertEquals(300_000_000L, peakTimeNanos)
            assertEquals(600_000_000L, contactTimeNanos)
            assertEquals(0f, jump.heightMeters, 0f)
            assertEquals(1f, jump.flightProgress, 0f)
        }
    }

    @Test
    fun extraFlightTimeIsAvailableToLandingExactlyOnce() {
        val jump = JumpMovement()
        jump.requestJump()
        repeat(11) { assertFalse(jump.advance(50_000_000L)) }
        assertFalse(jump.advance(41_000_000L))

        assertTrue(jump.advance(20_000_000L))
        assertFalse(jump.isAirborne)
        assertEquals(0f, jump.heightMeters, 0f)
        assertEquals(11_000_000L, jump.landingRemainderNanos)
        assertFalse(jump.advance(16_000_000L))
        assertEquals(0L, jump.landingRemainderNanos)
    }

    @Test
    fun repeatedRequestsDuringTakeoffAndFlightDoNotQueueAnotherJump() {
        val jump = JumpMovement()
        assertFalse(jump.isAirborne)
        assertEquals(0f, jump.heightMeters, 0f)
        assertEquals(0f, jump.flightProgress, 0f)
        assertTrue(jump.requestJump())
        assertTrue(jump.isAirborne)
        assertEquals(0f, jump.heightMeters, 0f)
        assertFalse(jump.requestJump())

        repeat(11) {
            assertFalse(jump.advance(50_000_000L))
            assertFalse(jump.requestJump())
        }
        assertTrue(jump.advance(50_000_000L))
        assertFalse(jump.advance(30_000_000L))
        assertFalse(jump.isAirborne)
        assertTrue(jump.requestJump())
        assertEquals(0f, jump.flightProgress, 0f)
        assertFalse(jump.advance(50_000_000L))
        assertEquals(0.320833f, jump.heightMeters, 0.00001f)
    }

    @Test
    fun laneChangeContinuesDuringFlightAndAfterTouchdown() {
        val jump = JumpMovement()
        val lanes = LaneMovement()
        jump.requestJump()
        repeat(4) { jump.advance(50_000_000L) }

        assertTrue(lanes.requestMove(LaneDirection.LEFT))
        repeat(4) {
            jump.advance(50_000_000L)
            lanes.advance(50_000_000L)
        }
        assertTrue(jump.isAirborne)
        assertEquals(0.933333f, jump.heightMeters, 0.00001f)
        assertTrue(lanes.currentX < -2.5f)

        repeat(8) {
            jump.advance(50_000_000L)
            lanes.advance(50_000_000L)
        }
        assertFalse(jump.isAirborne)
        assertEquals(0f, jump.heightMeters, 0f)
        assertEquals(-LaneMovement.LANE_WIDTH_METERS, lanes.currentX, 0f)
    }

    @Test
    fun resumingNearTheApexSkipsPausedTime() {
        val track = EndlessTrack()
        val jump = JumpMovement()
        track.advanceFrame(0L)
        jump.requestJump()
        for (frame in 1..5) jump.advance(track.advanceFrame(frame * 50_000_000L))
        jump.advance(track.advanceFrame(297_000_000L))
        val heightAtPause = jump.heightMeters
        val progressAtPause = jump.flightProgress

        track.resetFrameClock()
        assertFalse(jump.advance(track.advanceFrame(10_000_000_000L)))
        assertTrue(jump.isAirborne)
        assertEquals(heightAtPause, jump.heightMeters, 0f)
        assertEquals(progressAtPause, jump.flightProgress, 0f)

        jump.advance(track.advanceFrame(10_006_000_000L))
        assertEquals(heightAtPause, jump.heightMeters, 0.00001f)
        assertTrue(jump.flightProgress > 0.5f)
        jump.advance(track.advanceFrame(10_046_000_000L))
        assertTrue(jump.heightMeters < heightAtPause)
    }

    @Test
    fun hitchesAreBoundedAndResetClearsAnUnfinishedJump() {
        val jump = JumpMovement()
        jump.requestJump()
        assertFalse(jump.advance(0L))
        assertFalse(jump.advance(Long.MIN_VALUE))
        assertEquals(0f, jump.heightMeters, 0f)

        assertFalse(jump.advance(Long.MAX_VALUE))
        assertTrue(jump.isAirborne)
        assertEquals(0.320833f, jump.heightMeters, 0.00001f)
        assertEquals(1f / 12f, jump.flightProgress, 0.00001f)

        jump.reset()
        assertFalse(jump.isAirborne)
        assertEquals(0f, jump.heightMeters, 0f)
        assertEquals(0f, jump.flightProgress, 0f)
        assertEquals(0L, jump.landingRemainderNanos)
        assertTrue(jump.requestJump())
        assertFalse(jump.advance(50_000_000L))
        assertEquals(0.320833f, jump.heightMeters, 0.00001f)
    }
}

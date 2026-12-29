package com.example.rushrunner.gameplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EndlessTrackTest {
    @Test
    fun twoMinuteRunsKeepDistanceAndSectionSpacingAtEachFrameRate() {
        for (updatesPerSecond in listOf(30, 60, 120)) {
            val track = EndlessTrack()
            assertEquals(6, EndlessTrack.SECTION_COUNT)
            for (frame in 0..120 * updatesPerSecond) {
                track.advanceFrame(frame * 1_000_000_000L / updatesPerSecond)
                val positions = positionsOf(track).sorted()
                assertTrue(positions.first() >= -142f)
                assertTrue(positions.last() in 8f..38f)
                for (index in 1 until positions.size) {
                    assertEquals(30f, positions[index] - positions[index - 1], 0.00002f)
                }
            }
            assertEquals(1_200.0, track.distanceMeters, 0.0)
            assertEquals(40L, track.sectionLengthsTravelled)
        }
    }

    @Test
    fun closestSectionMovesBehindTheCameraBeforeRecycling() {
        val track = EndlessTrack()
        assertEquals(listOf(8f, -22f, -52f, -82f, -112f, -142f), positionsOf(track))

        track.advance(2_900_000_000L)
        assertEquals(listOf(37f, 7f, -23f, -53f, -83f, -113f), positionsOf(track))
        assertEquals(0L, track.sectionLengthsTravelled)

        track.advance(100_000_000L)
        assertEquals(listOf(-142f, 8f, -22f, -52f, -82f, -112f), positionsOf(track))
        assertEquals(1L, track.sectionLengthsTravelled)
    }

    @Test
    fun multipleCrossingsPreserveOvershootAndSlotOrder() {
        val track = EndlessTrack()
        track.advance(2_750_000_000L)
        track.advance(19_750_000_000L)

        assertEquals(225.0, track.distanceMeters, 0.0)
        assertEquals(7L, track.sectionLengthsTravelled)
        assertEquals(listOf(-127f, 23f, -7f, -37f, -67f, -97f), positionsOf(track))
    }

    @Test
    fun resettingTheClockSkipsPausedTimeAndCapsLongFrames() {
        val track = EndlessTrack()
        assertEquals(0L, track.advanceFrame(0L))
        assertEquals(20_000_000L, track.advanceFrame(20_000_000L))
        val beforePause = positionsOf(track)

        track.resetFrameClock()
        assertEquals(0L, track.advanceFrame(10_000_000_000L))
        assertEquals(0.2, track.distanceMeters, 0.0)
        assertEquals(beforePause, positionsOf(track))

        assertEquals(20_000_000L, track.advanceFrame(10_020_000_000L))
        assertEquals(50_000_000L, track.advanceFrame(11_000_000_000L))
        assertEquals(0.9, track.distanceMeters, 0.0)
    }

    @Test
    fun restartingTrackResetsDistanceRoadSlotsAndFrameClock() {
        val track = EndlessTrack()
        val initialPositions = positionsOf(track)
        track.advance(4_500_000_000L)
        track.advanceFrame(5_000_000_000L)

        track.reset()

        assertEquals(0L, track.sectionLengthsTravelled)
        assertEquals(0.0, track.distanceMeters, 0.0)
        assertEquals(initialPositions, positionsOf(track))
        assertEquals(0L, track.advanceFrame(6_000_000_000L))
        assertEquals(0.0, track.distanceMeters, 0.0)
    }

    private fun positionsOf(track: EndlessTrack) = List(EndlessTrack.SECTION_COUNT, track::sectionZ)
}

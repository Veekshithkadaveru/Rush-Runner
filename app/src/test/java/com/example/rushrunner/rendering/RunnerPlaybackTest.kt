package com.example.rushrunner.rendering

import com.example.rushrunner.gameplay.ObstacleInstance
import com.example.rushrunner.gameplay.ObstacleType
import com.example.rushrunner.gameplay.RunnerImpact
import com.example.rushrunner.gameplay.RunnerMovement
import com.example.rushrunner.gameplay.RunnerMovement.Transition
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RunnerPlaybackTest {
    @Test
    fun resolvesAllClipsByExactNameRegardlessOfOrder() {
        val names = listOf(
            "Idle", "run", "Backflip", "HeadphoneAdjust", "Victory", "Run", "Land", "LookAround", "Stretch", "Jump",
            "Slide", "Hit", "AirCrash", "HurdleHit", "HurdleAirHit", "HurdleHitLeft",
        )
        val playback = RunnerPlayback(names.size, names::get, { 2f })
        val indexByClip = listOf(
            RunnerClip.IDLE to 0,
            RunnerClip.RUN to 5,
            RunnerClip.HEADPHONE_ADJUST to 3,
            RunnerClip.LOOK_AROUND to 7,
            RunnerClip.STRETCH to 8,
            RunnerClip.BACKFLIP to 2,
            RunnerClip.VICTORY to 4,
            RunnerClip.JUMP to 9,
            RunnerClip.LAND to 6,
            RunnerClip.SLIDE to 10,
            RunnerClip.HIT to 11,
            RunnerClip.AIR_CRASH to 12,
            RunnerClip.HURDLE_HIT to 13,
            RunnerClip.HURDLE_AIR_HIT to 14,
            RunnerClip.HURDLE_HIT_LEFT to 15,
        )
        for ((clip, index) in indexByClip) {
            playback.reset(clip)
            assertEquals(clip, playback.activeClip)
            assertEquals(index, playback.indexAt(0))
        }
    }

    @Test
    fun idleAndRunLoopAndEveryOneShotReturnsToIdleOnce() {
        val playback = samplePlayback()
        for (clip in listOf(RunnerClip.IDLE, RunnerClip.RUN)) {
            playback.reset(clip)
            val duration = durationOf(clip)
            playback.advanceFor(duration + 150_000_000L)
            assertEquals(clip, playback.activeClip)
            assertEquals(150_000_000L, playback.timeAt(0))
            assertEquals(1, playback.sampleCount)
        }
        for (clip in RunnerClip.entries.filterNot(RunnerClip::looping)) {
            playback.reset(clip)
            val duration = durationOf(clip)
            playback.advanceFor(duration - 1)
            assertEquals(clip, playback.activeClip)
            playback.advance(1)
            assertEquals(RunnerClip.IDLE, playback.activeClip)
            assertEquals(clip, playback.clipAt(0))
            assertEquals(duration, playback.timeAt(0))
            assertEquals(0L, playback.timeAt(1))
            playback.advanceFor(270_000_000L)
            assertEquals(1, playback.sampleCount)
            assertEquals(270_000_000L, playback.timeAt(0))
            playback.advance(25_000_000L)
            assertEquals(RunnerClip.IDLE, playback.activeClip)
            assertEquals(295_000_000L, playback.timeAt(0))
        }
    }

    @Test
    fun aFadeAdvancesBothClipsAndInterruptionsKeepTheCurrentMix() {
        val playback = samplePlayback()
        playback.advanceFor(500_000_000L)
        playback.select(RunnerClip.RUN)
        assertEquals(1f, playback.weightAt(0), 0f)
        assertEquals(0f, playback.weightAt(1), 0f)
        playback.advanceFor(135_000_000L)
        assertEquals(635_000_000L, playback.timeAt(0))
        assertEquals(135_000_000L, playback.timeAt(1))
        assertEquals(0.5f, playback.weightAt(0), 1e-6f)
        assertEquals(0.5f, playback.weightAt(1), 1e-6f)

        playback.select(RunnerClip.BACKFLIP)
        assertEquals(RunnerClip.BACKFLIP, playback.activeClip)
        assertEquals(3, playback.sampleCount)
        assertEquals(0.5f, playback.weightAt(0), 1e-6f)
        assertEquals(0.5f, playback.weightAt(1), 1e-6f)
        assertEquals(0f, playback.weightAt(2), 0f)
        playback.advanceFor(100_000_000L)
        assertEquals(0.25f, playback.weightAt(0), 1e-6f)
        assertEquals(0.25f, playback.weightAt(1), 1e-6f)
        assertEquals(0.5f, playback.weightAt(2), 1e-6f)
        assertEquals(735_000_000L, playback.timeAt(0))
        assertEquals(235_000_000L, playback.timeAt(1))
        playback.advanceFor(100_000_000L)
        assertEquals(1, playback.sampleCount)
        assertEquals(RunnerClip.BACKFLIP, playback.activeClip)
        assertEquals(200_000_000L, playback.timeAt(0))
    }

    @Test
    fun rapidRequestsPreserveTheCurrentPoseAndKeepTheLastSelection() {
        val playback = samplePlayback()
        playback.select(RunnerClip.RUN)
        playback.select(RunnerClip.VICTORY)
        assertEquals(2, playback.sampleCount)
        assertEquals(RunnerClip.VICTORY, playback.activeClip)
        assertEquals(1f, playback.weightAt(0), 0f)
        repeat(20) { tap ->
            playback.advance(5_000_000L)
            playback.select(if (tap % 2 == 0) RunnerClip.RUN else RunnerClip.BACKFLIP)
            assertEquals(1f, (0 until playback.sampleCount).sumOf { playback.weightAt(it).toDouble() }.toFloat(), 1e-5f)
        }
        playback.select(RunnerClip.STRETCH)
        playback.advanceFor(400_000_000L)
        assertEquals(1, playback.sampleCount)
        assertEquals(RunnerClip.STRETCH, playback.activeClip)
    }

    @Test
    fun randomSecondaryIdlesTriggerEveryFiveSecondsAndExcludeRunAndBackflip() {
        val playback = samplePlayback()
        val pool = setOf(
            RunnerClip.HEADPHONE_ADJUST,
            RunnerClip.LOOK_AROUND,
            RunnerClip.STRETCH,
            RunnerClip.VICTORY,
        )
        val seen = mutableSetOf<RunnerClip>()
        var previous: RunnerClip? = null
        repeat(1_200) {
            val delay = playback.idleRemainingNanos
            assertEquals(5_000_000_000L, delay)
            playback.advanceFor(delay - 1)
            assertEquals(RunnerClip.IDLE, playback.activeClip)
            playback.advance(1)
            val current = checkNotNull(playback.activeClip)
            assertTrue(current in pool)
            assertFalse(current == RunnerClip.RUN || current == RunnerClip.BACKFLIP)
            assertFalse(current == previous)
            seen.add(current)
            previous = current
            playback.advanceFor(durationOf(current))
            playback.advanceFor(270_000_000L)
            assertEquals(RunnerClip.IDLE, playback.activeClip)
        }
        assertEquals(pool, seen)
    }

    @Test
    fun speedScalesPlayheadsAndFadesAndLeavesTheIdleDelayOnRealTime() {
        for (speed in PreviewSpeed.entries) {
            val playback = samplePlayback()
            playback.speed = speed
            val delay = playback.idleRemainingNanos
            playback.advanceFor(100_000_000L)
            assertEquals(delay - 100_000_000L, playback.idleRemainingNanos)
            assertEquals((100_000_000L * speed.multiplier).toLong(), playback.timeAt(0))
            playback.select(RunnerClip.RUN)
            val halfway = (135_000_000L / speed.multiplier).toLong()
            playback.advanceFor(halfway)
            assertEquals(135_000_000L, playback.timeAt(1))
            assertEquals(0.5f, playback.weightAt(1), 1e-6f)
            playback.advanceFor(halfway)
            assertEquals(1, playback.sampleCount)
            playback.reset(RunnerClip.VICTORY)
            val end = (durationOf(RunnerClip.VICTORY) / speed.multiplier).toLong()
            playback.advanceFor(end - 10L)
            assertEquals(RunnerClip.VICTORY, playback.activeClip)
            playback.advance(20L)
            assertEquals(RunnerClip.IDLE, playback.activeClip)
        }
    }

    @Test
    fun pauseFreezesSchedulingAndBlendsAndLargeFramesAreClampedBeforeSpeedScaling() {
        val playback = samplePlayback()
        val delay = playback.idleRemainingNanos
        playback.paused = true
        playback.advance(Long.MAX_VALUE)
        assertEquals(delay, playback.idleRemainingNanos)
        assertEquals(0L, playback.timeAt(0))
        playback.paused = false
        playback.advance(-1)
        assertEquals(delay, playback.idleRemainingNanos)
        playback.advance(Long.MAX_VALUE)
        assertEquals(delay - 50_000_000L, playback.idleRemainingNanos)
        assertEquals(50_000_000L, playback.timeAt(0))
        playback.select(RunnerClip.RUN)
        playback.speed = PreviewSpeed.DOUBLE
        playback.advance(Long.MAX_VALUE)
        assertEquals(150_000_000L, playback.timeAt(0))
        assertEquals(100_000_000L, playback.timeAt(1))
        val blend = playback.weightAt(1)
        playback.paused = true
        playback.advance(Long.MAX_VALUE)
        assertEquals(100_000_000L, playback.timeAt(1))
        assertEquals(blend, playback.weightAt(1), 0f)
    }

    @Test
    fun manualSelectionAndResetClearThePriorIdleCountdown() {
        val playback = samplePlayback()
        playback.advanceFor(playback.idleRemainingNanos - 10_000_000L)
        playback.select(RunnerClip.RUN)
        assertEquals(0L, playback.idleRemainingNanos)
        playback.advanceFor(500_000_000L)
        assertEquals(RunnerClip.RUN, playback.activeClip)
        playback.select(RunnerClip.IDLE)
        assertEquals(5_000_000_000L, playback.idleRemainingNanos)
        playback.advanceFor(1_500_000_000L)
        playback.reset()
        assertEquals(5_000_000_000L, playback.idleRemainingNanos)
        assertEquals(1, playback.sampleCount)
        assertEquals(0L, playback.timeAt(0))
    }

    @Test
    fun missingOrInvalidClipsFallBackToIdleOrRest() {
        val names = listOf("Idle", "HeadphoneAdjust", "run", "Backflip", "Victory")
        val durations = listOf(4f, 2.6f, .8f, Float.NaN, 0f)
        val playback = RunnerPlayback(names.size, names::get, durations::get, Random(16))
        for (missing in listOf(RunnerClip.RUN, RunnerClip.STRETCH, RunnerClip.BACKFLIP, RunnerClip.VICTORY)) {
            playback.select(missing)
            assertEquals(RunnerClip.IDLE, playback.activeClip)
        }
        playback.reset()
        repeat(3) {
            playback.advanceFor(playback.idleRemainingNanos)
            assertEquals(RunnerClip.HEADPHONE_ADJUST, playback.activeClip)
            playback.advanceFor(3_000_000_000L)
            assertEquals(RunnerClip.IDLE, playback.activeClip)
        }

        val noIdle = RunnerPlayback(1, { "Run" }, { 0.8f })
        assertNull(noIdle.activeClip)
        noIdle.select(RunnerClip.RUN)
        assertEquals(RunnerClip.RUN, noIdle.activeClip)
        noIdle.select(RunnerClip.VICTORY)
        assertNull(noIdle.activeClip)
        assertEquals(0, noIdle.sampleCount)
    }

    @Test
    fun trackJumpFollowsFlightProgressAndWaitsForTouchdown() {
        val playback = samplePlayback(defaultClip = RunnerClip.RUN)
        playback.advanceTrack(0L, 0f, Transition.JUMP)
        assertEquals(RunnerClip.JUMP, playback.activeClip)
        assertEquals(0f, playback.weightAt(1), 0f)

        val duration = durationOf(RunnerClip.JUMP)
        playback.advanceTrack(40_000_000L, 0.25f)
        assertEquals(0.5f, playback.weightAt(1), 1e-6f)
        assertEquals(duration / 4, playback.timeAt(1))
        playback.advanceTrack(40_000_000L, 0.5f)
        assertEquals(1, playback.sampleCount)
        assertEquals(duration / 2, playback.timeAt(0))

        playback.paused = true
        playback.advanceTrack(50_000_000L, 1f)
        assertEquals(duration / 2, playback.timeAt(0))
        playback.paused = false
        repeat(20) { playback.advanceTrack(50_000_000L, 1f) }
        assertEquals(RunnerClip.JUMP, playback.activeClip)
        assertEquals(duration, playback.timeAt(0))
    }

    @Test
    fun trackLandingReturnsToMatchingRunPoseAndCarriesRemainder() {
        val playback = samplePlayback(defaultClip = RunnerClip.RUN)
        playback.advanceTrack(0L, 1f, Transition.LAND)
        repeat(3) { playback.advanceTrack(50_000_000L, 1f) }
        playback.advanceTrack(20_000_000L, 1f)
        assertEquals(RunnerClip.LAND, playback.activeClip)
        val endOfLand = durationOf(RunnerClip.LAND) - playback.timeAt(0)
        val remainder = 7_000_000L
        playback.advanceTrack(endOfLand + remainder, 1f)
        assertEquals(RunnerClip.RUN, playback.activeClip)
        assertEquals(1, playback.sampleCount)
        assertEquals(366_666_667L + remainder, playback.timeAt(0))

        // A takeoff can also interrupt a landing once the runner is grounded.
        playback.advanceTrack(45_000_000L, 1f, Transition.LAND)
        playback.advanceTrack(0L, 0f, Transition.JUMP)
        assertEquals(RunnerClip.LAND, playback.clipAt(0))
        assertEquals(RunnerClip.JUMP, playback.activeClip)
    }

    @Test
    fun trackSlideSamplesTheLoweredPoseAndReturnsToTheMatchingRunContact() {
        val movement = RunnerMovement()
        val playback = samplePlayback(defaultClip = RunnerClip.RUN)

        fun advance(elapsedNanos: Long) {
            val transition = movement.advance(elapsedNanos)
            playback.advanceTrack(
                movement.poseStepNanos,
                movement.flightProgress,
                transition,
                movement.activeSlideElapsedNanos,
            )
        }

        advance(30_000_000L)
        assertTrue(movement.requestSlide())
        advance(30_000_000L)
        assertEquals(RunnerClip.SLIDE, playback.activeClip)
        assertEquals(1, playback.sampleCount)
        assertEquals(0L, playback.timeAt(0))
        assertEquals(1.20f, movement.collisionHeightMeters, 0f)

        repeat(12) { advance(50_000_000L) }
        assertEquals(RunnerClip.SLIDE, playback.activeClip)
        // Tuned slide keeps the character low through 800 ms, past the 600 ms clip low end.
        assertEquals(1.20f, movement.collisionHeightMeters, 0f)
        assertTrue(playback.timeAt(0) < 600_000_000L)

        repeat(3) { advance(50_000_000L) }
        advance(49_999_999L)
        assertEquals(RunnerClip.SLIDE, playback.activeClip)
        val clipLowEnd = (durationOf(RunnerClip.SLIDE) * 3L) / 4L
        assertEquals(1.20f, movement.collisionHeightMeters, 0f)
        assertTrue(playback.timeAt(0) <= clipLowEnd)

        advance(1L)
        assertEquals(RunnerClip.SLIDE, playback.activeClip)
        assertEquals(clipLowEnd, playback.timeAt(0))
        assertEquals(1.85f, movement.collisionHeightMeters, 0f)

        playback.paused = true
        playback.advanceTrack(50_000_000L, movement.flightProgress, slideElapsedNanos = movement.activeSlideElapsedNanos)
        assertEquals(clipLowEnd, playback.timeAt(0))
        playback.paused = false
        advance(0L)
        repeat(2) { advance(50_000_000L) }
        advance(30_000_000L)
        assertEquals(RunnerClip.SLIDE, playback.activeClip)
        assertEquals(773_333_333.0, playback.timeAt(0).toDouble(), 20.0)

        advance(27_000_000L)
        assertEquals(RunnerClip.RUN, playback.activeClip)
        assertEquals(1, playback.sampleCount)
        assertEquals(373_666_667L, playback.timeAt(0))
    }

    @Test
    fun trackKeepsRunWhenAGameplayClipIsMissing() {
        val names = listOf("Idle", "Run")
        val playback = RunnerPlayback(names.size, names::get, { 1f }, defaultClip = RunnerClip.RUN)
        playback.advanceTrack(0L, 0f, Transition.JUMP)
        assertEquals(RunnerClip.RUN, playback.activeClip)
        playback.advanceTrack(0L, 1f, Transition.LAND)
        assertEquals(RunnerClip.RUN, playback.activeClip)
        playback.advanceTrack(0L, 1f, Transition.SLIDE_START)
        playback.advanceTrack(25_000_000L, 1f)
        playback.advanceTrack(10_000_000L, 1f, Transition.SLIDE_END)
        assertEquals(RunnerClip.RUN, playback.activeClip)
        assertEquals(35_000_000L, playback.timeAt(0))
    }

    @Test
    fun trackHitIgnoresMovementTransitionsAndHoldsItsLastPoseUntilRetry() {
        val playback = samplePlayback(defaultClip = RunnerClip.RUN)
        val impact = RunnerImpact(ObstacleInstance(0, ObstacleType.BLOCKER), 0f, 0.0)
        playback.advanceTrack(20_000_000L, 0f, Transition.JUMP)
        playback.startTrackHit(impact)
        assertEquals(RunnerClip.HIT, playback.activeClip)
        assertFalse(playback.stepImpact(impact, 1_000_000_000L))
        val hitSample = playback.sampleIdAt(playback.sampleCount - 1)
        assertEquals(MAX_FRAME_NANOS, playback.timeAt(playback.sampleCount - 1))

        playback.paused = true
        assertFalse(playback.advanceTrackHit(impact))
        assertEquals(MAX_FRAME_NANOS, playback.timeAt(playback.sampleCount - 1))
        playback.paused = false
        playback.startTrackHit(impact)
        playback.advanceTrack(MAX_FRAME_NANOS, 1f, Transition.LAND)
        assertEquals(hitSample, playback.sampleIdAt(playback.sampleCount - 1))
        assertEquals(MAX_FRAME_NANOS, playback.timeAt(playback.sampleCount - 1))

        val duration = durationOf(RunnerClip.HIT)
        var remaining = duration - MAX_FRAME_NANOS
        while (remaining > 1L) {
            val step = minOf(MAX_FRAME_NANOS, remaining - 1L)
            assertFalse(playback.stepImpact(impact, step))
            remaining -= step
        }
        assertTrue(playback.stepImpact(impact, 1L))
        assertTrue(playback.stepImpact(impact, MAX_FRAME_NANOS))
        assertEquals(1, playback.sampleCount)
        assertEquals(RunnerClip.HIT, playback.activeClip)
        assertEquals(duration, playback.timeAt(0))

        playback.reset(RunnerClip.RUN)
        assertEquals(RunnerClip.RUN, playback.activeClip)
        assertEquals(0L, playback.timeAt(0))
    }

    @Test
    fun hurdleHitsMatchTheStrideAndFinishOnlyAfterTheFallSettles() {
        val playback = samplePlayback(defaultClip = RunnerClip.RUN)
        val hurdle = ObstacleInstance(0, ObstacleType.HURDLE)

        fun assertCompletesAfterHold(impact: RunnerImpact, clip: RunnerClip) {
            val duration = durationOf(clip)
            val settledTime = duration - 200_000_000L
            val contactTime = if (impact.wasAirborne) 266_666_667L else 0L
            val fastMotionTime = (settledTime - contactTime + 1L) / 2L
            var remaining = impact.fallDurationNanos + fastMotionTime - impact.elapsedNanos
            while (remaining > 0L) {
                val step = minOf(remaining, MAX_FRAME_NANOS)
                assertFalse(playback.stepImpact(impact, step))
                remaining -= step
            }
            assertEquals(settledTime, playback.timeAt(0))
            repeat(3) { assertFalse(playback.stepImpact(impact, MAX_FRAME_NANOS)) }
            assertFalse(playback.stepImpact(impact, MAX_FRAME_NANOS - 1L))
            assertTrue(playback.stepImpact(impact, 1L))
            assertEquals(duration, playback.timeAt(0))
        }

        for ((runTime, clip) in listOf(35_000_000L to RunnerClip.HURDLE_HIT_LEFT, 490_000_000L to RunnerClip.HURDLE_HIT)) {
            val groundedHit = RunnerImpact(hurdle, 0f, 0.0)
            playback.reset(RunnerClip.RUN)
            playback.advanceFor(runTime)
            playback.startTrackHit(groundedHit)
            assertEquals(clip, playback.activeClip)
            assertFalse(playback.stepImpact(groundedHit, MAX_FRAME_NANOS))
            assertEquals(2L * MAX_FRAME_NANOS, playback.timeAt(playback.sampleCount - 1))
            assertCompletesAfterHold(groundedHit, clip)
        }

        playback.reset(RunnerClip.JUMP)
        playback.advanceTrack(0L, 0.15f)
        val jumpPose = playback.timeAt(0)
        val airHit = RunnerImpact(hurdle, .65f, 5.0)
        playback.startTrackHit(airHit)
        assertEquals(RunnerClip.HURDLE_AIR_HIT, playback.activeClip)
        assertEquals(1f, playback.weightAt(0), 0f)
        assertFalse(playback.stepImpact(airHit, 20_000_000L))
        assertEquals(jumpPose, playback.timeAt(0))

        val touchdownTime = 266_666_667L
        while (!airHit.hasLanded) {
            assertTrue(playback.timeAt(playback.sampleCount - 1) < touchdownTime)
            assertFalse(playback.stepImpact(airHit, 20_000_000L))
        }
        assertEquals(touchdownTime + 2L * airHit.groundedNanos, playback.timeAt(0))
        assertCompletesAfterHold(airHit, RunnerClip.HURDLE_AIR_HIT)
    }

    @Test
    fun solidObstaclesPlayTheFullKnockdownBeforeResults() {
        val playback = samplePlayback(defaultClip = RunnerClip.RUN)
        for (type in ObstacleType.entries.filterNot { it == ObstacleType.HURDLE }) {
            for (height in listOf(0f, 0.72f)) {
                val impact = RunnerImpact(ObstacleInstance(0, type), height, 0.0)
                val clip = if (impact.wasAirborne) RunnerClip.AIR_CRASH else RunnerClip.HIT
                playback.reset(if (impact.wasAirborne) RunnerClip.JUMP else RunnerClip.RUN)
                playback.startTrackHit(impact)
                assertEquals(clip, playback.activeClip)

                val contactTime = if (impact.wasAirborne) 266_666_667L else 0L
                var remaining = impact.fallDurationNanos + durationOf(clip) - contactTime - 1L
                while (remaining > 0L) {
                    val step = minOf(remaining, MAX_FRAME_NANOS)
                    assertFalse(playback.stepImpact(impact, step))
                    remaining -= step
                }
                assertTrue(playback.stepImpact(impact, 1L))
                assertEquals(durationOf(clip), playback.timeAt(0))
            }
        }
    }

    @Test
    fun trackHitWithoutAnAssetClipStillWaitsForGroundContact() {
        val playback = RunnerPlayback(1, { "Run" }, { 0.8f }, defaultClip = RunnerClip.RUN)
        val impact = RunnerImpact(ObstacleInstance(0, ObstacleType.HURDLE), .6f, 1.0)
        playback.startTrackHit(impact)
        assertFalse(playback.advanceTrackHit(impact))
        repeat(10) { impact.advance(MAX_FRAME_NANOS) }
        assertTrue(playback.advanceTrackHit(impact))
        assertEquals(RunnerClip.RUN, playback.activeClip)
    }

    private fun RunnerPlayback.stepImpact(impact: RunnerImpact, step: Long): Boolean {
        impact.advance(step)
        return advanceTrackHit(impact)
    }

    private fun samplePlayback(defaultClip: RunnerClip = RunnerClip.IDLE): RunnerPlayback {
        val clips = RunnerClip.entries
        return RunnerPlayback(clips.size, { clips[it].gltfName }, { durationSeconds[it] }, Random(37), defaultClip)
    }

    private fun durationOf(clip: RunnerClip): Long = animationDurationNanos(durationSeconds[clip.ordinal])

    private fun RunnerPlayback.advanceFor(durationNanos: Long) {
        var remaining = durationNanos
        while (remaining > 0L) {
            val step = minOf(remaining, 50_000_000L)
            advance(step)
            remaining -= step
        }
    }

    private companion object {
        val durationSeconds = listOf(
            4.0f, 0.8f, 2.6f, 3.4f, 3.6f, 1.5f, 2.0f, 0.60f, 0.20f, 0.80f, 32f / 30f, 40f / 30f, 35f / 30f,
            40f / 30f, 43f / 30f,
        )
    }
}

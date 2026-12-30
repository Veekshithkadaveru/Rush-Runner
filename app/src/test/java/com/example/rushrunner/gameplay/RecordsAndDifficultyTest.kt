package com.example.rushrunner.gameplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToLong

class RecordsAndDifficultyTest {
    @Test
    fun savesAndRestoresBestWholeMetresAcrossColdStarts() {
        val store = InMemoryDistanceRecordStore()
        val firstSession = BestDistanceTracker(store)
        assertEquals(0L, firstSession.bestDistanceMeters)
        assertEquals(0, store.writeCount)

        assertTrue(firstSession.record(125.9))
        assertEquals(125L, firstSession.bestDistanceMeters)
        assertEquals(125L, store.readBestDistanceMeters())
        assertEquals(1, store.writeCount)

        // Simulate cold start with a brand-new tracker backed by the same store.
        val coldStartSession = BestDistanceTracker(store)
        assertEquals(125L, coldStartSession.bestDistanceMeters)
        assertEquals(1, store.writeCount)
    }

    @Test
    fun tiedAndShorterRunsPreserveHigherRecordWithoutOverwriting() {
        val store = InMemoryDistanceRecordStore(initialBestDistanceMeters = 200L)
        val tracker = BestDistanceTracker(store)

        // Tied whole-metre records (including fractional differences) do not overwrite.
        assertFalse(tracker.record(200.0))
        assertFalse(tracker.record(200.99))
        assertEquals(200L, tracker.bestDistanceMeters)
        assertEquals(0, store.writeCount)

        // Shorter runs and invalid values preserve the record.
        assertFalse(tracker.record(199.9))
        assertFalse(tracker.record(0.0))
        assertFalse(tracker.record(-50.0))
        assertFalse(tracker.record(Double.NaN))
        assertFalse(tracker.record(Double.POSITIVE_INFINITY))
        assertEquals(200L, tracker.bestDistanceMeters)
        assertEquals(0, store.writeCount)

        // A strictly higher run saves once.
        assertTrue(tracker.record(201.0))
        assertEquals(201L, tracker.bestDistanceMeters)
        assertEquals(201L, store.readBestDistanceMeters())
        assertEquals(1, store.writeCount)
    }

    @Test
    fun speedRampsGraduallyAndClampsAtConfiguredUpperLimit() {
        val base = RunDifficulty.BASE_SPEED_METERS_PER_SECOND
        val max = RunDifficulty.MAX_SPEED_METERS_PER_SECOND

        assertEquals(base, RunDifficulty.speedAtDistance(Double.NaN), 0.0)
        assertEquals(base, RunDifficulty.speedAtDistance(-10.0), 0.0)
        assertEquals(base, RunDifficulty.speedAtDistance(0.0), 0.0)

        var previous = base
        for (distance in 100..1_200 step 100) {
            val speed = RunDifficulty.speedAtDistance(distance.toDouble())
            assertTrue("Expected speed increase at $distance m ($previous -> $speed)", speed > previous)
            assertTrue("Expected speed <= $max at $distance m", speed <= max)
            previous = speed
        }
        assertEquals(max, RunDifficulty.speedAtDistance(RunDifficulty.RAMP_DISTANCE_METERS), 0.0)
        assertEquals(max, RunDifficulty.speedAtDistance(10_000.0), 0.0)
        assertEquals(base, RunDifficulty.speedAtDistance(Double.POSITIVE_INFINITY), 0.0)
    }

    @Test
    fun retryResetsSpeedAndDifficultyWhileKeepingSavedBestDistance() {
        val store = InMemoryDistanceRecordStore()
        // Keep the blocker in lane +1 while running straight in lane 0 to reach max speed.
        val sideLaneBlocker = listOf(ObstaclePatternRow(25.0, listOf(PatternObstacle(1, ObstacleType.BLOCKER))))
        val run = TrackRun(
            patterns = TrackObstaclePatterns(patterns = listOf(sideLaneBlocker)),
            recordStore = store,
        )
        run.reset()
        assertEquals(RunDifficulty.BASE_SPEED_METERS_PER_SECOND, run.currentSpeedMetersPerSecond, 0.0)

        // Advance well past 1,200 m so speed hits the cap.
        var now = 0L
        run.advanceFrame(now)
        repeat(2_000) {
            now += 50_000_000L
            run.advanceFrame(now)
        }
        assertTrue("Expected distance > 1200 m, got ${run.track.distanceMeters}", run.track.distanceMeters > 1_200.0)
        assertEquals(RunDifficulty.MAX_SPEED_METERS_PER_SECOND, run.currentSpeedMetersPerSecond, 0.0)

        // Record a hit and confirm best distance is persisted.
        run.obstacles.first().place(ObstacleType.BLOCKER, lane = 0, z = 0f, active = true)
        now += 20_000_000L
        run.advanceFrame(now)
        val firstResult = checkNotNull(run.result)
        assertTrue(firstResult.isNewBest)
        assertEquals(firstResult.bestDistanceMeters, store.readBestDistanceMeters())
        val savedBest = firstResult.bestDistanceMeters

        // Retry resets speed, distance, and coins while keeping saved best.
        run.reset()
        assertEquals(null, run.result)
        assertEquals(0.0, run.track.distanceMeters, 0.0)
        assertEquals(0L, run.wholeDistanceMeters)
        assertEquals(0, run.coinCount)
        assertEquals(RunDifficulty.BASE_SPEED_METERS_PER_SECOND, run.currentSpeedMetersPerSecond, 0.0)
        assertEquals(savedBest, run.bestDistanceMeters)
    }

    @Test
    fun resultsStopChangingAfterGameOverEvenWhenAdvancingWithCoinsAndTime() {
        val store = InMemoryDistanceRecordStore()
        val pattern = listOf(ObstaclePatternRow(10.0, listOf(PatternObstacle(0, ObstacleType.BLOCKER))))
        val run = TrackRun(
            patterns = TrackObstaclePatterns(patterns = listOf(pattern)),
            recordStore = store,
        )
        run.reset()

        var now = 0L
        run.advanceFrame(now)
        repeat(250) {
            if (run.result == null) {
                now += 20_000_000L
                run.advanceFrame(now)
            }
        }
        val finalResult = checkNotNull(run.result)
        val finalDistance = run.track.distanceMeters
        val finalWhole = run.wholeDistanceMeters
        val finalCoins = run.coinCount
        val finalBest = run.bestDistanceMeters
        val writesAtGameOver = store.writeCount

        assertEquals(finalWhole, finalResult.bestDistanceMeters)
        assertEquals(finalCoins, finalResult.coinsCollected)
        assertTrue(finalResult.isNewBest)

        // Try to advance time and place an overlapping coin after game over.
        run.coins[0].place(lane = 0, y = TrackCoinPlacements.GROUND_Y_METERS, z = 0f, active = true)
        repeat(50) {
            now += 50_000_000L
            assertEquals(0L, run.advanceFrame(now))
        }
        assertSame(finalResult, run.result)
        assertEquals(finalDistance, run.track.distanceMeters, 0.0)
        assertEquals(finalWhole, run.wholeDistanceMeters)
        assertEquals(finalCoins, run.coinCount)
        assertEquals(finalBest, run.bestDistanceMeters)
        assertEquals(writesAtGameOver, store.writeCount)
    }

    @Test
    fun shorterAndTiedSecondRunsDoNotOverwritePersistedRecord() {
        val store = InMemoryDistanceRecordStore()
        val blockerAtTen = listOf(ObstaclePatternRow(10.0, listOf(PatternObstacle(0, ObstacleType.BLOCKER))))
        val run = TrackRun(
            patterns = TrackObstaclePatterns(patterns = listOf(blockerAtTen)),
            recordStore = store,
        )

        // First run sets the record at the blocker.
        val first = runUntilHit(run)
        assertTrue(first.isNewBest)
        val record = first.bestDistanceMeters
        assertEquals(1, store.writeCount)

        // Tied second run does not mark new best or overwrite.
        val tied = runUntilHit(run)
        assertFalse(tied.isNewBest)
        assertEquals(record, tied.bestDistanceMeters)
        assertEquals(1, store.writeCount)

        // Shorter run with a closer blocker preserves the higher record.
        val shorterRun = TrackRun(
            patterns = TrackObstaclePatterns(
                patterns = listOf(listOf(ObstaclePatternRow(4.0, listOf(PatternObstacle(0, ObstacleType.BLOCKER))))),
            ),
            recordStore = store,
        )
        val shorter = runUntilHit(shorterRun)
        assertTrue(BestDistanceTracker.wholeMetersOf(shorter.distanceMeters) < record)
        assertFalse(shorter.isNewBest)
        assertEquals(record, shorter.bestDistanceMeters)
        assertEquals(record, store.readBestDistanceMeters())
        assertEquals(1, store.writeCount)
    }

    @Test
    fun seededPatternsStayReachableAcrossRampingAndMaximumSpeeds() {
        val seeds = (0L..63L).toList() + listOf(-1L, Long.MIN_VALUE, Long.MAX_VALUE, TrackObstaclePatterns.DEFAULT_SEED)
        val speeds = listOf(12.0, 14.0, RunDifficulty.MAX_SPEED_METERS_PER_SECOND)
        for (speed in speeds) {
            for (seed in seeds) {
                val track = EndlessTrack().apply { setSpeedMetersPerSecond(speed) }
                val patterns = TrackObstaclePatterns(seed).apply {
                    trackSpeedMetersPerSecond = speed
                }
                patterns.reset(track)
                var reachable = ObstacleReachability.start()
                val sectionDurationNanos = ((EndlessTrack.SECTION_LENGTH_METERS / speed) * 1_000_000_000.0).roundToLong()

                for (section in 0L..48L) {
                    val rows = sectionPlacements(patterns, section).groupBy { obstacle ->
                        val rate = 1.0 + obstacle.type.oncomingSpeedMetersPerSecond / speed
                        (track.distanceMeters - obstacle.z / rate).roundToLong()
                    }.toSortedMap().map { (encounter, obstacles) ->
                        ObstacleRow(encounter.toDouble(), obstacles.map { PatternObstacle(it.lane, it.type) })
                    }
                    val context = "speed=$speed seed=$seed section=$section rows=$rows"
                    reachable = checkNotNull(ObstacleReachability.extend(reachable, rows, speed)) { context }
                    track.advance(sectionDurationNanos)
                    patterns.advance(track)
                    patterns.recycle(track)
                }
            }
        }
    }

    private fun runUntilHit(run: TrackRun): RunResult {
        run.reset()
        var now = 0L
        run.advanceFrame(now)
        repeat(400) {
            if (run.result == null) {
                now += 20_000_000L
                run.advanceFrame(now)
            }
        }
        return checkNotNull(run.result)
    }

    private fun sectionPlacements(patterns: TrackObstaclePatterns, section: Long): List<ObstacleInstance> {
        val slotsPerSection = patterns.obstacles.size / EndlessTrack.SECTION_COUNT
        val sectionSlot = (section % EndlessTrack.SECTION_COUNT).toInt()
        val firstIndex = sectionSlot * slotsPerSection
        return patterns.obstacles.subList(firstIndex, firstIndex + slotsPerSection).filter { it.active }
    }
}

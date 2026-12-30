package com.example.rushrunner.gameplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackCoinsTest {
    private val collector = CoinCollector()

    @Test
    fun overlappingFramesAwardEachCoinOnceAndHideItImmediately() {
        val coin = CoinInstance(id = 0, lane = 0, y = TrackCoinPlacements.GROUND_Y_METERS, z = -0.2f).apply {
            active = true
        }
        val coins = listOf(coin)
        val lane = LaneMovement()
        val runner = RunnerMovement()
        var total = 0

        repeat(20) {
            coin.advanceTo(coin.z + 0.02f)
            total += collector.collectAll(coins, lane, runner)
        }

        assertEquals(1, total)
        assertTrue(coin.collected)
        assertFalse(coin.active)

        // Even if someone forces active back on without resetting collected, it cannot award twice.
        coin.active = true
        assertEquals(0, collector.collectAll(coins, lane, runner))
    }

    @Test
    fun sweptZCollectsACoinThatCrossesTheRunnerInOneStep() {
        val coin = CoinInstance(id = 1, lane = 0, y = TrackCoinPlacements.GROUND_Y_METERS, z = -4.0f).apply {
            active = true
        }
        coin.advanceTo(4.0f)

        val picked = collector.collectAll(listOf(coin), runnerX = 0f, runnerHeightMeters = 0f, runnerCollisionHeightMeters = 1.85f)
        assertEquals(1, picked)
        assertTrue(coin.collected)
        assertFalse(coin.active)
    }

    @Test
    fun missedCoinsInAdjacentLanesOrOutOfReachStayUncollected() {
        val left = CoinInstance(id = 0, lane = -1, y = TrackCoinPlacements.GROUND_Y_METERS, z = 0f).apply { active = true }
        val right = CoinInstance(id = 1, lane = 1, y = TrackCoinPlacements.GROUND_Y_METERS, z = 0f).apply { active = true }
        val behind = CoinInstance(id = 2, lane = 0, y = TrackCoinPlacements.GROUND_Y_METERS, z = 2.0f).apply { active = true }
        val ahead = CoinInstance(id = 3, lane = 0, y = TrackCoinPlacements.GROUND_Y_METERS, z = -2.0f).apply { active = true }
        val inactive = CoinInstance(id = 4, lane = 0, y = TrackCoinPlacements.GROUND_Y_METERS, z = 0f)
        val coins = listOf(left, right, behind, ahead, inactive)

        assertEquals(0, collector.collectAll(coins, LaneMovement(), RunnerMovement()))
        assertTrue(coins.none { it.collected })
    }

    @Test
    fun airbornePeakCoinMissesUprightAndSlideAndCollectsDuringJump() {
        val peakCoin = CoinInstance(id = 0, lane = 0, y = TrackCoinPlacements.ARC_PEAK_Y_METERS, z = 0f).apply { active = true }
        val upright = RunnerMovement()
        assertEquals(0, collector.collectAll(listOf(peakCoin), LaneMovement(), upright))
        assertFalse(peakCoin.collected)

        val sliding = RunnerMovement().apply {
            assertTrue(requestSlide())
            advance(0L)
        }
        assertEquals(0, collector.collectAll(listOf(peakCoin), LaneMovement(), sliding))
        assertFalse(peakCoin.collected)

        val jumping = RunnerMovement()
        assertTrue(jumping.requestJump())
        assertEquals(RunnerMovement.Transition.JUMP, jumping.advance(0L))
        var picked = 0
        repeat(40) {
            jumping.advance(20_000_000L)
            picked += collector.collectAll(listOf(peakCoin), LaneMovement(), jumping)
        }
        assertEquals(1, picked)
        assertTrue(peakCoin.collected)
        assertFalse(peakCoin.active)
    }

    @Test
    fun lowSlideCoinsUnderOverheadBarCollectCleanlyWithoutHittingBar() {
        val pattern = listOf(
            ObstaclePatternRow(20.0, listOf(PatternObstacle(0, ObstacleType.OVERHEAD_BAR))),
        )
        val run = TrackRun(TrackObstaclePatterns(patterns = listOf(pattern)))
        run.reset()
        var now = 0L
        run.advanceFrame(now)

        // Slide well before the overhead bar at Z = -12.0 m (section 1: 30 + 20 - 8 = 42 m encounter).
        val slideAtNanos = 3_900_000_000L
        var slid = false
        while (now < 5_000_000_000L) {
            now += 20_000_000L
            if (!slid && now >= slideAtNanos) {
                assertTrue(run.requestSlide())
                slid = true
            }
            run.advanceFrame(now)
        }

        // Collected 5 starter coins + 3 low slide coins under the overhead bar.
        assertEquals(null, run.result)
        assertEquals(8, run.coinCount)
    }

    @Test
    fun segmentReuseResetsCollectedCoinsWithSamePooledInstances() {
        val track = EndlessTrack()
        val placements = TrackCoinPlacements(seed = 77L)
        val originalSlots = placements.coins.toList()
        val emptyRows = emptyList<ObstacleRow>()

        placements.populateSection(0L, emptyRows, track.distanceMeters)
        val starter = placements.coins.take(TrackCoinPlacements.COINS_PER_SECTION)
        assertEquals(5, starter.count { it.active })

        // Mark all starter coins collected.
        starter.filter { it.active }.forEach { it.markCollected() }
        assertTrue(starter.none { it.active })

        // Wrap around so section slot 0 is reused by section 6.
        track.advance(6L * 3_000_000_000L)
        placements.populateSection(6L, emptyRows, track.distanceMeters)

        assertEquals(TrackCoinPlacements.POOL_SIZE, placements.coins.size)
        for (index in originalSlots.indices) {
            assertSame(originalSlots[index], placements.coins[index])
        }
        val reused = placements.coins.take(TrackCoinPlacements.COINS_PER_SECTION)
        assertTrue(reused.none { it.collected })
        assertTrue(reused.any { it.active })
    }

    @Test
    fun ignoresPickupsWhilePausedOnFatalFrameAndAfterRunEnds() {
        val blockerPattern = listOf(
            ObstaclePatternRow(2.0, listOf(PatternObstacle(0, ObstacleType.BLOCKER))),
        )
        val run = TrackRun(TrackObstaclePatterns(patterns = listOf(blockerPattern)))
        run.reset()
        // Place a bonus coin right at the blocker so the fatal frame overlaps both.
        val bonusCoin = run.coins[9]
        bonusCoin.place(lane = 0, y = TrackCoinPlacements.GROUND_Y_METERS, z = -0.1f, active = true)

        // First frame after clock reset has elapsedNanos == 0: ignores coin overlapping runner.
        run.coins[8].place(lane = 0, y = TrackCoinPlacements.GROUND_Y_METERS, z = 0f, active = true)
        assertEquals(0L, run.advanceFrame(0L))
        assertEquals(0, run.coinCount)
        assertFalse(run.coins[8].collected)

        // Pause/resume clock reset ignores elapsed time and awards nothing.
        run.resetFrameClock()
        assertEquals(0L, run.advanceFrame(10_000_000_000L))
        assertEquals(0, run.coinCount)

        // Hit the blocker while overlapping a coin on the same frame: hit wins, coin NOT counted.
        val now = 10_000_000_000L
        run.coins[8].clear()
        run.obstacles.first().place(ObstacleType.BLOCKER, lane = 0, z = -0.1f, active = true)
        run.advanceFrame(now + 20_000_000L)
        val result = checkNotNull(run.result)
        assertEquals(ObstacleType.BLOCKER, result.obstacleType)
        assertEquals(0, result.coinsCollected)
        assertEquals(result.coinsCollected, run.coinCount)
        assertFalse(bonusCoin.collected)

        // Post-crash frames ignore additional overlapping coins.
        run.coins[7].place(lane = 0, y = TrackCoinPlacements.GROUND_Y_METERS, z = 0f, active = true)
        assertEquals(0L, run.advanceFrame(now + 40_000_000L))
        assertEquals(0, run.coinCount)
        assertFalse(run.coins[7].collected)
    }

    @Test
    fun retryResetsCoinCountAndRestoresExactStarterFormationWithSamePool() {
        val run = TrackRun()
        run.reset()
        val originalSlots = run.coins.toList()
        val initialStarter = run.coins.take(TrackCoinPlacements.COINS_PER_SECTION)
            .filter { it.active }
            .map { Triple(it.id, it.lane, it.z) }
        assertEquals(5, initialStarter.size)

        var now = 0L
        run.advanceFrame(now)
        // Run straight through all 5 starter coins in the center lane.
        repeat(100) {
            now += 20_000_000L
            run.advanceFrame(now)
        }
        assertTrue("Expected starter coins collected, got ${run.coinCount}", run.coinCount >= 5)
        val countBeforeReset = run.coinCount

        // Retry resets count, clears collected flags, and restores the exact same slots.
        run.reset()
        assertEquals(0, run.coinCount)
        assertEquals(null, run.result)
        for (index in originalSlots.indices) {
            assertSame(originalSlots[index], run.coins[index])
        }
        assertTrue(run.coins.none { it.collected })
        val resetStarter = run.coins.take(TrackCoinPlacements.COINS_PER_SECTION)
            .filter { it.active }
            .map { Triple(it.id, it.lane, it.z) }
        assertEquals(initialStarter, resetStarter)
        assertTrue(countBeforeReset >= 5)
    }

    @Test
    fun seededFormationsNeverOverlapBlockersOrTrafficAndStayBounded() {
        val seeds = listOf(0L, 1L, 42L, 20261228L, 999999L)
        for (seed in seeds) {
            val track = EndlessTrack()
            val coinPlacements = TrackCoinPlacements(seed)
            val patterns = TrackObstaclePatterns(seed)
            patterns.sectionListener = { section, rows ->
                coinPlacements.populateSection(section, rows, track.distanceMeters)
                val sectionSlot = (section % EndlessTrack.SECTION_COUNT).toInt()
                val first = sectionSlot * TrackCoinPlacements.COINS_PER_SECTION
                val placed = coinPlacements.coins.subList(first, first + TrackCoinPlacements.COINS_PER_SECTION)
                    .filter { it.active }
                for (coin in placed) {
                    val coinBounds = Aabb().also { coin.writeBounds(it, swept = false) }
                    for (row in rows) {
                        for (obstacle in row.obstacles) {
                            if (obstacle.lane != coin.lane) continue
                            assertEquals(
                                "seed=$seed section=$section coin overlapped oncoming traffic lane",
                                0f,
                                obstacle.type.oncomingSpeedMetersPerSecond,
                            )
                            val obstacleZ = (track.distanceMeters - row.distanceMeters).toFloat()
                            val obstacleBounds = Aabb().apply {
                                setObstacleBounds(
                                    obstacle.type,
                                    obstacle.lane * LaneMovement.LANE_WIDTH_METERS,
                                    obstacleZ - obstacle.type.halfDepthMeters,
                                    obstacleZ + obstacle.type.halfDepthMeters,
                                )
                            }
                            assertFalse(
                                "seed=$seed section=$section coin=$coinBounds overlapped $obstacle at $obstacleBounds",
                                coinBounds.overlaps(obstacleBounds),
                            )
                        }
                    }
                }
            }
            patterns.reset(track)
            repeat(24) {
                track.advance(3_000_000_000L)
                patterns.advance(track)
                coinPlacements.advance(track)
                patterns.recycle(track)
                coinPlacements.recycle(track)
                assertEquals(TrackCoinPlacements.POOL_SIZE, coinPlacements.coins.size)
            }
        }
    }
}

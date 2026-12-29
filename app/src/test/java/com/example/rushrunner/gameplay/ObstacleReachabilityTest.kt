package com.example.rushrunner.gameplay

import com.example.rushrunner.gameplay.ObstacleType.BLOCKER
import com.example.rushrunner.gameplay.ObstacleType.CAR_SEDAN
import com.example.rushrunner.gameplay.ObstacleType.CAR_SUV
import com.example.rushrunner.gameplay.ObstacleType.HURDLE
import com.example.rushrunner.gameplay.ObstacleType.OVERHEAD_BAR
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ObstacleReachabilityTest {
    @Test
    fun rejectsACompletelyBlockedRow() {
        assertNull(reach(row(30.0, left = BLOCKER, center = CAR_SEDAN, right = CAR_SUV)))
    }

    @Test
    fun openingAllowsTimeToReactAndSettleIntoAnotherLane() {
        assertNull(reach(row(8.0, center = BLOCKER)))
        assertNotNull(reach(row(9.5, center = BLOCKER)))
    }

    @Test
    fun carriesReachableLanesAcrossSegmentJoinsAndPastAnEmptyFallback() {
        val leftOnly = row(24.0, center = BLOCKER, right = BLOCKER)
        val rightOnly = row(30.5, left = BLOCKER, center = BLOCKER)
        val prefix = checkNotNull(reach(leftOnly))
        assertNotNull(reach(rightOnly))

        assertNull(ObstacleReachability.extend(prefix, listOf(rightOnly), SPEED))
        assertSame(prefix, ObstacleReachability.extend(prefix, emptyList(), SPEED))
        assertNotNull(ObstacleReachability.extend(prefix, listOf(rightOnly.copy(distanceMeters = 40.0)), SPEED))
    }

    @Test
    fun keepsBothRoutesWhenThePriorRowCanBeClearedInEitherOutsideLane() {
        val bothOutsideLanes = row(24.0, center = BLOCKER)
        val rightOnly = row(28.0, left = BLOCKER, center = BLOCKER)
        val leftOnly = row(28.0, center = BLOCKER, right = BLOCKER)
        val prefix = checkNotNull(reach(bothOutsideLanes))

        assertNotNull(ObstacleReachability.extend(prefix, listOf(rightOnly), SPEED))
        assertNotNull(ObstacleReachability.extend(prefix, listOf(leftOnly), SPEED))
    }

    @Test
    fun countsMovingTrafficContactUsingItsApproachSpeed() {
        val rightOnly = row(20.0, left = BLOCKER, center = CAR_SUV)
        val centerOnly = row(31.4, left = BLOCKER, right = BLOCKER)
        assertNull(reach(rightOnly, centerOnly.copy(distanceMeters = 31.0)))
        assertNotNull(reach(rightOnly, centerOnly))
    }

    @Test
    fun jumpMustClearTheEntireHurdleAndLandBeforeTheNextJump() {
        val first = centerOnly(30.0, HURDLE)
        assertNotNull(reach(first))
        assertNull(ObstacleReachability.extend(ObstacleReachability.start(), listOf(first), speedMetersPerSecond = 1.0))

        val lateTakeoff = centerOnly(23.2)
        assertNotNull(reach(lateTakeoff, first))
        assertNull(reach(lateTakeoff, first, centerOnly(38.0, HURDLE)))
        assertNotNull(reach(lateTakeoff, first, centerOnly(40.0, HURDLE)))
    }

    @Test
    fun slideMustStayLowAcrossTheBarAndFinishRecoveryBeforeTheNextJump() {
        val bar = centerOnly(30.0, OVERHEAD_BAR)
        assertNotNull(reach(bar))
        assertNull(ObstacleReachability.extend(ObstacleReachability.start(), listOf(bar), speedMetersPerSecond = 0.8))

        val lateSlide = centerOnly(25.0)
        val prefix = checkNotNull(reach(lateSlide, bar))
        assertNull(ObstacleReachability.extend(prefix, listOf(centerOnly(44.0, HURDLE)), SPEED))
        assertNotNull(ObstacleReachability.extend(prefix, listOf(centerOnly(47.0, HURDLE)), SPEED))
    }

    @Test
    fun acceptedRouteCanBeDrivenThroughSweptCollisionsAtDifferentFrameRates() {
        val rows = listOf(
            row(20.0, left = BLOCKER, center = CAR_SEDAN),
            centerOnly(40.0, HURDLE),
            centerOnly(54.0, OVERHEAD_BAR),
            row(70.0, center = BLOCKER, right = CAR_SUV),
        )
        assertNotNull(reach(*rows.toTypedArray()))

        val inputs = listOf(
            TimedSwipe(850_000_000L, SwipeDirection.RIGHT),
            TimedSwipe(2_500_000_000L, SwipeDirection.LEFT),
            TimedSwipe(3_600_000_000L, SwipeDirection.UP),
            TimedSwipe(4_700_000_000L, SwipeDirection.DOWN),
            TimedSwipe(6_100_000_000L, SwipeDirection.LEFT),
        )
        for (updatesPerSecond in listOf(20, 30, 60, 120)) {
            val lane = LaneMovement()
            val runner = RunnerMovement()
            val checker = ObstacleCollisionChecker()
            val obstacles = instances(rows)
            var previousNanos = 0L
            var input = 0

            for (frame in 1..8 * updatesPerSecond) {
                val frameNanos = frame * 1_000_000_000L / updatesPerSecond
                if (input < inputs.size && inputs[input].nanos <= frameNanos) {
                    val accepted = when (inputs[input].direction) {
                        SwipeDirection.LEFT -> lane.requestMove(LaneDirection.LEFT)
                        SwipeDirection.RIGHT -> lane.requestMove(LaneDirection.RIGHT)
                        SwipeDirection.UP -> runner.requestJump()
                        SwipeDirection.DOWN -> runner.requestSlide()
                    }
                    assertTrue("Input $input at $updatesPerSecond Hz", accepted)
                    input++
                }
                val elapsedNanos = frameNanos - previousNanos
                lane.advance(elapsedNanos)
                runner.advance(elapsedNanos)
                for (obstacle in obstacles) {
                    val approachSpeed = SPEED + obstacle.type.oncomingSpeedMetersPerSecond
                    obstacle.advanceBy((approachSpeed * elapsedNanos / 1_000_000_000.0).toFloat())
                }
                assertEquals(
                    "Collision at $frameNanos ns at $updatesPerSecond Hz",
                    0,
                    checker.checkAll(obstacles, lane, runner) { _, _, _ -> },
                )
                previousNanos = frameNanos
            }
            assertEquals(inputs.size, input)
            assertEquals(-LaneMovement.LANE_WIDTH_METERS, lane.currentX, 0f)
        }
    }

    private fun reach(vararg rows: ObstacleRow): ObstacleReachability.Frontier? =
        ObstacleReachability.extend(ObstacleReachability.start(), rows.asList(), SPEED)

    private fun centerOnly(distance: Double, center: ObstacleType? = null): ObstacleRow =
        row(distance, left = BLOCKER, center = center, right = BLOCKER)

    private fun row(
        distance: Double,
        left: ObstacleType? = null,
        center: ObstacleType? = null,
        right: ObstacleType? = null,
    ): ObstacleRow = ObstacleRow(
        distance,
        listOf(left, center, right).mapIndexedNotNull { index, type ->
            type?.let { PatternObstacle(index + LaneMovement.MIN_LANE, it) }
        },
    )

    private fun instances(rows: List<ObstacleRow>): List<ObstacleInstance> {
        val obstacles = mutableListOf<ObstacleInstance>()
        for (row in rows) {
            for (obstacle in row.obstacles) {
                val approachSpeed = SPEED + obstacle.type.oncomingSpeedMetersPerSecond
                val startZ = -row.distanceMeters * approachSpeed / SPEED
                obstacles += ObstacleInstance(obstacles.size, obstacle.type, obstacle.lane, startZ.toFloat())
            }
        }
        return obstacles
    }

    private data class TimedSwipe(val nanos: Long, val direction: SwipeDirection)

    companion object {
        private const val SPEED = 10.0
    }
}

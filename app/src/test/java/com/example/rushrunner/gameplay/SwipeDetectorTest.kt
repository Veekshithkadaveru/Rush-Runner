package com.example.rushrunner.gameplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class SwipeDetectorTest {
    @Test
    fun thresholdScalesWithDensityAndUpdatesDynamically() {
        for (density in listOf(1f, 2f, 3f)) {
            val detector = SwipeDetector(density = density)
            assertEquals(SwipeDetector.DEFAULT_THRESHOLD_DP * density, detector.thresholdPx, 0f)

            detector.onDown(1L, 0f, 0f)
            assertNull(detector.onMove(1L, 39.9f * density, 0f))
            assertEquals(SwipeDirection.RIGHT, detector.onMove(1L, 40f * density, 0f))
            assertNull(detector.onUp(1L, 40f * density, 0f))
        }

        val detector = SwipeDetector(density = 1f)
        detector.density = 3f
        assertEquals(120f, detector.thresholdPx, 0f)
        detector.onDown(1L, 0f, 0f)
        assertNull(detector.onMove(1L, 80f, 0f))
        assertEquals(SwipeDirection.RIGHT, detector.onMove(1L, 120f, 0f))
        assertNull(detector.onUp(1L, 120f, 0f))

        detector.onDown(2L, 0f, 0f)
        assertNull(detector.onMove(2L, 60f, 0f))
        detector.density = 1.5f
        assertEquals(60f, detector.thresholdPx, 0f)
        assertEquals(SwipeDirection.RIGHT, detector.onMove(2L, 60f, 0f))
        assertNull(detector.onUp(2L, 60f, 0f))
    }

    @Test
    fun detectsLeftAndRightOnMoveAndOnDirectUp() {
        val detector = SwipeDetector(density = 2f)

        detector.onDown(1L, 100f, 200f)
        assertEquals(SwipeDirection.LEFT, detector.onMove(1L, 20f, 200f))
        assertNull(detector.onUp(1L, 20f, 200f))

        detector.onDown(2L, 100f, 200f)
        assertEquals(SwipeDirection.RIGHT, detector.onMove(2L, 180f, 200f))
        assertNull(detector.onUp(2L, 180f, 200f))

        detector.onDown(3L, 100f, 200f)
        assertEquals(SwipeDirection.LEFT, detector.onUp(3L, 20f, 200f))

        detector.onDown(4L, 100f, 200f)
        assertEquals(SwipeDirection.RIGHT, detector.onUp(4L, 180f, 200f))
    }

    @Test
    fun detectsVerticalSwipesAtTheScaledThreshold() {
        for (density in listOf(1f, 2f, 3f)) {
            val detector = SwipeDetector(density = density)

            detector.onDown(1L, 0f, 0f)
            assertNull(detector.onMove(1L, 0f, -39.9f * density))
            assertEquals(SwipeDirection.UP, detector.onMove(1L, 32f * density, -40f * density))
            assertNull(detector.onUp(1L, 32f * density, -40f * density))

            detector.onDown(1L, 0f, 0f)
            assertEquals(SwipeDirection.UP, detector.onUp(1L, -32f * density, -40f * density))

            detector.onDown(1L, 0f, 0f)
            assertNull(detector.onMove(1L, 0f, 39.9f * density))
            assertNull(detector.onMove(1L, 32f * density, 40f * density))
            assertNull(detector.onMove(1L, 0f, 100f * density))
            assertEquals(SwipeDirection.DOWN, detector.onUp(1L, 32f * density, 40f * density))
            assertNull(detector.onUp(1L, 32f * density, 40f * density))

            detector.onDown(1L, 0f, 0f)
            assertEquals(SwipeDirection.DOWN, detector.onUp(1L, -32f * density, 40f * density))
        }
    }

    @Test
    fun emitsStrictlyOncePerGestureEvenWhenContinuingOrReversing() {
        val detector = SwipeDetector(density = 1f)

        detector.onDown(1L, 100f, 0f)
        assertEquals(SwipeDirection.RIGHT, detector.onMove(1L, 140f, 0f))
        assertNull(detector.onMove(1L, 300f, 0f))
        assertNull(detector.onMove(1L, -100f, 0f))
        assertNull(detector.onUp(1L, -200f, 0f))

        detector.onDown(2L, 100f, 0f)
        assertEquals(SwipeDirection.LEFT, detector.onMove(2L, 60f, 0f))
        assertNull(detector.onMove(2L, -100f, 0f))
        assertNull(detector.onMove(2L, 300f, 0f))
        assertNull(detector.onUp(2L, 300f, 0f))
    }

    @Test
    fun twoSeparateSwipesBackToBackEachEmitOnce() {
        val detector = SwipeDetector(density = 2f)

        detector.onDown(1L, 0f, 0f)
        assertEquals(SwipeDirection.RIGHT, detector.onMove(1L, 80f, 0f))
        assertNull(detector.onUp(1L, 90f, 0f))

        detector.onDown(1L, 90f, 0f)
        assertEquals(SwipeDirection.LEFT, detector.onMove(1L, 10f, 0f))
        assertNull(detector.onUp(1L, 0f, 0f))
    }

    @Test
    fun emitsUpOnceAndRecognizesFollowingLaneAndUpSwipes() {
        val detector = SwipeDetector(density = 1f)

        detector.onDown(1L, 0f, 0f)
        assertEquals(SwipeDirection.UP, detector.onMove(1L, 0f, -40f))
        assertNull(detector.onMove(1L, 0f, -200f))
        assertNull(detector.onMove(1L, 150f, -40f))
        assertNull(detector.onUp(1L, 200f, -40f))

        detector.onDown(1L, 0f, 0f)
        assertEquals(SwipeDirection.RIGHT, detector.onUp(1L, 40f, 0f))

        detector.onDown(1L, 0f, 0f)
        assertEquals(SwipeDirection.UP, detector.onUp(1L, 0f, -40f))
    }

    @Test
    fun rejectsAmbiguousDiagonalsAndLocksAcceptedVerticalGestures() {
        val detector = SwipeDetector(density = 1f)

        detector.onDown(1L, 0f, 0f)
        assertNull(detector.onMove(1L, 33f, 40f))
        assertNull(detector.onUp(1L, 0f, 120f))

        // Upward displacement reaches the threshold, but the axis is still ambiguous.
        detector.onDown(2L, 0f, 0f)
        assertNull(detector.onMove(2L, 33f, -40f))
        assertNull(detector.onUp(2L, 150f, -40f))

        // Exact 45-degree diagonal drags
        for ((dx, dy) in listOf(40f to 40f, -40f to 40f, 60f to -60f, -60f to -60f)) {
            detector.onDown(3L, 0f, 0f)
            assertNull(detector.onMove(3L, dx, dy))
            assertNull(detector.onUp(3L, dx * 2f, dy))
        }

        // The accepted downward swipe locks out later sideways motion.
        detector.onDown(4L, 0f, 0f)
        assertNull(detector.onMove(4L, 5f, 45f))
        assertNull(detector.onMove(4L, 150f, 45f))
        assertEquals(SwipeDirection.DOWN, detector.onUp(4L, 200f, 45f))
    }

    @Test
    fun allowsSlightVerticalDriftWithinAxisRatioAndHoldsWhenAmbiguous() {
        val detector = SwipeDetector(density = 1f)

        // Exactly at axis ratio boundary: 40 >= 32 * 1.25
        detector.onDown(1L, 0f, 0f)
        assertEquals(SwipeDirection.RIGHT, detector.onMove(1L, 40f, 32f))
        assertNull(detector.onUp(1L, 40f, 32f))

        detector.onDown(2L, 0f, 0f)
        assertEquals(SwipeDirection.LEFT, detector.onMove(2L, -40f, -32f))
        assertNull(detector.onUp(2L, -40f, -32f))

        // Slightly steeper than 1.25: undecided at 40, resolves once horizontal dominates
        detector.onDown(3L, 0f, 0f)
        assertNull(detector.onMove(3L, 40f, 33f))
        assertEquals(SwipeDirection.RIGHT, detector.onMove(3L, 42f, 33f))
        assertNull(detector.onUp(3L, 42f, 33f))
    }

    @Test
    fun tapsAndShortSlowDragsReturnNull() {
        val detector = SwipeDetector(density = 2f)

        detector.onDown(1L, 50f, 50f)
        assertNull(detector.onUp(1L, 50f, 50f))

        detector.onDown(2L, 50f, 50f)
        for (step in 1..79) {
            assertNull(detector.onMove(2L, 50f + step, 50f))
        }
        assertNull(detector.onUp(2L, 129f, 50f))
    }

    @Test
    fun slowDragCrossingThresholdEmitsStrictlyOnce() {
        val detector = SwipeDetector(density = 2f)
        val emitted = mutableListOf<SwipeDirection>()

        detector.onDown(1L, 0f, 0f)
        for (step in 1..200) {
            detector.onMove(1L, step.toFloat(), 0f)?.let(emitted::add)
        }
        detector.onUp(1L, 200f, 0f)?.let(emitted::add)

        assertEquals(listOf(SwipeDirection.RIGHT), emitted)
    }

    @Test
    fun cancelResetsGestureBeforeOrAfterFiring() {
        val detector = SwipeDetector(density = 1f)

        // Cancel before threshold
        detector.onDown(1L, 0f, 0f)
        assertNull(detector.onMove(1L, 25f, 0f))
        detector.onCancel(1L)
        assertNull(detector.onMove(1L, 100f, 0f))
        assertNull(detector.onUp(1L, 100f, 0f))

        // Next valid gesture works
        detector.onDown(2L, 0f, 0f)
        assertEquals(SwipeDirection.LEFT, detector.onMove(2L, -40f, 0f))
        detector.onCancel(2L)
        assertNull(detector.onMove(2L, -100f, 0f))
        assertNull(detector.onUp(2L, -100f, 0f))

        // Next valid gesture after canceling an already-fired gesture also works
        detector.onDown(3L, 0f, 0f)
        assertEquals(SwipeDirection.RIGHT, detector.onUp(3L, 45f, 0f))
    }

    @Test
    fun extraPointersAreIgnoredWhilePrimaryIsActiveAndAfterPrimaryLifts() {
        val detector = SwipeDetector(density = 1f)

        detector.onDown(1L, 0f, 0f)
        detector.onDown(2L, 0f, 0f)
        assertNull(detector.onMove(2L, 200f, 0f))
        assertNull(detector.onMove(2L, 0f, -200f))
        assertNull(detector.onMove(2L, 0f, 200f))
        detector.onCancel(2L)
        assertNull(detector.onUp(2L, 200f, 0f))

        assertEquals(SwipeDirection.LEFT, detector.onMove(1L, -40f, 0f))
        assertNull(detector.onUp(1L, -60f, 0f))

        // Stale events from the extra pointer after primary lifted remain ignored
        assertNull(detector.onMove(2L, 300f, 0f))
        assertNull(detector.onUp(2L, 300f, 0f))
    }

    @Test
    fun resetMidGestureClearsActiveState() {
        val detector = SwipeDetector(density = 1f)

        detector.onDown(1L, 0f, 0f)
        assertNull(detector.onMove(1L, 20f, 0f))
        detector.reset()
        assertNull(detector.onMove(1L, 100f, 0f))
        assertNull(detector.onUp(1L, 100f, 0f))

        detector.onDown(1L, 0f, 0f)
        assertEquals(SwipeDirection.RIGHT, detector.onMove(1L, 40f, 0f))
        assertNull(detector.onUp(1L, 40f, 0f))
    }

    @Test
    fun cancelAndResetDiscardPendingVerticalSwipes() {
        val detector = SwipeDetector(density = 1f)

        for ((sign, direction) in listOf(-1f to SwipeDirection.UP, 1f to SwipeDirection.DOWN)) {
            detector.onDown(1L, 0f, 0f)
            assertNull(detector.onMove(1L, 0f, sign * 20f))
            detector.onCancel(1L)
            assertNull(detector.onMove(1L, 0f, sign * 100f))
            assertNull(detector.onUp(1L, 0f, sign * 100f))

            detector.onDown(1L, 0f, 0f)
            assertNull(detector.onMove(1L, 0f, sign * 20f))
            detector.reset()
            assertNull(detector.onUp(1L, 0f, sign * 100f))

            detector.onDown(1L, 0f, 0f)
            assertEquals(direction, detector.onUp(1L, 0f, sign * 40f))
        }
    }

    @Test
    fun downRequiresItsOwnValidReleaseEvenAfterCrossingTheThreshold() {
        val detector = SwipeDetector(density = 1f)

        detector.onDown(1L, 0f, 0f)
        assertNull(detector.onMove(1L, 0f, 41f))
        detector.onCancel(1L)
        assertNull(detector.onUp(1L, 0f, 100f))

        detector.onDown(2L, 0f, 0f)
        assertNull(detector.onMove(2L, 0f, 41f))
        detector.reset()
        assertNull(detector.onUp(2L, 0f, 100f))

        detector.onDown(3L, 0f, 0f)
        assertNull(detector.onMove(3L, 0f, 41f))
        assertNull(detector.onUp(3L, 0f, Float.NaN))

        detector.onDown(4L, 0f, 0f)
        assertNull(detector.onMove(4L, 0f, 41f))
        assertNull(detector.onUp(5L, 0f, 100f))
        assertEquals(SwipeDirection.DOWN, detector.onUp(4L, 0f, 100f))
    }

    @Test
    fun supportsNegativeOnePointerId() {
        val detector = SwipeDetector(density = 1f)

        detector.onDown(-1L, 100f, 0f)
        detector.onDown(0L, 0f, 0f)
        assertNull(detector.onMove(0L, 200f, 0f))
        assertEquals(SwipeDirection.LEFT, detector.onMove(-1L, 60f, 0f))
        assertNull(detector.onUp(-1L, 60f, 0f))
    }

    @Test
    fun rejectsInvalidConfigurationValues() {
        val invalidDensities = listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)
        for (value in invalidDensities) {
            assertThrowsIllegalArgument { SwipeDetector(density = value) }
        }

        val detector = SwipeDetector(density = 2f)
        for (value in invalidDensities) {
            assertThrowsIllegalArgument { detector.density = value }
            assertEquals(2f, detector.density, 0f)
        }

        val invalidThresholds = listOf(0f, -10f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)
        for (value in invalidThresholds) {
            assertThrowsIllegalArgument { SwipeDetector(density = 1f, thresholdDp = value) }
        }

        val invalidRatios = listOf(0.99f, 0f, -1f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)
        for (value in invalidRatios) {
            assertThrowsIllegalArgument { SwipeDetector(density = 1f, axisRatio = value) }
        }
    }

    @Test
    fun handlesNonFiniteCoordinatesSafely() {
        val detector = SwipeDetector(density = 1f)

        // Non-finite down is ignored and leaves detector idle
        detector.onDown(1L, Float.NaN, 0f)
        detector.onDown(2L, 0f, Float.POSITIVE_INFINITY)
        assertNull(detector.onMove(1L, 100f, 0f))
        assertNull(detector.onUp(2L, 100f, 0f))

        // Valid gesture still starts normally afterward
        detector.onDown(3L, 0f, 0f)
        assertEquals(SwipeDirection.RIGHT, detector.onMove(3L, 40f, 0f))
        assertNull(detector.onUp(3L, 40f, 0f))

        // Non-finite move locks active gesture
        detector.onDown(4L, 0f, 0f)
        assertNull(detector.onMove(4L, Float.NaN, 0f))
        assertNull(detector.onMove(4L, 100f, 0f))
        assertNull(detector.onUp(4L, 100f, 0f))

        // Non-finite subtraction overflow locks active gesture
        detector.onDown(5L, -Float.MAX_VALUE, 0f)
        assertNull(detector.onMove(5L, Float.MAX_VALUE, 0f))
        assertNull(detector.onUp(5L, -Float.MAX_VALUE + 100f, 0f))

        // Non-finite up returns null and resets cleanly
        detector.onDown(6L, 0f, 0f)
        assertNull(detector.onUp(6L, Float.NEGATIVE_INFINITY, 0f))

        detector.onDown(7L, 0f, 0f)
        assertEquals(SwipeDirection.LEFT, detector.onUp(7L, -40f, 0f))
    }

    private fun assertThrowsIllegalArgument(block: () -> Unit) {
        try {
            block()
            fail("Expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
            // Expected
        }
    }
}

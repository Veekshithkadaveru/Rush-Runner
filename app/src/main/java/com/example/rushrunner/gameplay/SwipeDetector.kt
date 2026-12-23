package com.example.rushrunner.gameplay

import kotlin.math.abs

internal enum class SwipeDirection {
    LEFT,
    RIGHT,
    UP,
    DOWN,
}

internal class SwipeDetector(
    density: Float,
    private val thresholdDp: Float = DEFAULT_THRESHOLD_DP,
    private val axisRatio: Float = DEFAULT_AXIS_RATIO,
) {
    var density: Float = validatePositiveFinite(density, "density")
        set(value) {
            field = validatePositiveFinite(value, "density")
        }

    val thresholdPx: Float
        get() = thresholdDp * density

    private var hasActivePointer = false
    private var activePointerId = 0L
    private var startX = 0f
    private var startY = 0f
    private var locked = false
    private var commitDownOnRelease = false

    init {
        validatePositiveFinite(thresholdDp, "thresholdDp")
        require(axisRatio.isFinite() && axisRatio >= 1f) { "axisRatio must be finite and >= 1" }
    }

    fun onDown(pointerId: Long, xPx: Float, yPx: Float) {
        if (hasActivePointer || !xPx.isFinite() || !yPx.isFinite()) return
        activePointerId = pointerId
        hasActivePointer = true
        startX = xPx
        startY = yPx
        locked = false
    }

    fun onMove(pointerId: Long, xPx: Float, yPx: Float): SwipeDirection? {
        if (!hasActivePointer || pointerId != activePointerId || locked) return null
        val direction = evaluate(xPx, yPx)
        if (direction == SwipeDirection.DOWN) {
            // Defer the slide until release so a canceled downward gesture has no effect.
            commitDownOnRelease = true
            return null
        }
        return direction
    }

    fun onUp(pointerId: Long, xPx: Float, yPx: Float): SwipeDirection? {
        if (!hasActivePointer || pointerId != activePointerId) return null
        val direction = when {
            !locked -> evaluate(xPx, yPx)
            commitDownOnRelease && (xPx - startX).isFinite() && (yPx - startY).isFinite() -> SwipeDirection.DOWN
            else -> null
        }
        reset()
        return direction
    }

    fun onCancel(pointerId: Long) {
        if (hasActivePointer && pointerId == activePointerId) {
            reset()
        }
    }

    fun reset() {
        hasActivePointer = false
        activePointerId = 0L
        startX = 0f
        startY = 0f
        locked = false
        commitDownOnRelease = false
    }

    private fun evaluate(xPx: Float, yPx: Float): SwipeDirection? {
        val dx = xPx - startX
        val dy = yPx - startY
        if (!dx.isFinite() || !dy.isFinite()) {
            locked = true
            return null
        }

        val absDx = abs(dx)
        val absDy = abs(dy)
        val threshold = thresholdPx

        if (absDy >= threshold && absDy >= absDx) {
            // Lock ambiguous vertical drags so they cannot turn into a lane change later.
            locked = true
            if (absDy <= absDx || absDy < absDx * axisRatio) return null
            return if (dy < 0f) SwipeDirection.UP else SwipeDirection.DOWN
        }
        if (absDx >= threshold && absDx >= absDy * axisRatio) {
            locked = true
            return if (dx < 0f) SwipeDirection.LEFT else SwipeDirection.RIGHT
        }
        return null
    }

    companion object {
        const val DEFAULT_THRESHOLD_DP = 40f
        const val DEFAULT_AXIS_RATIO = 1.25f
    }
}

private fun validatePositiveFinite(value: Float, name: String): Float {
    require(value.isFinite() && value > 0f) { "$name must be finite and > 0" }
    return value
}

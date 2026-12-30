package com.example.rushrunner.gameplay

internal class RunnerMovement {
    enum class Transition { NONE, JUMP, LAND, SLIDE_START, SLIDE_END }

    private enum class Action { JUMP, SLIDE }

    private val jump = JumpMovement()
    private var pendingAction: Action? = null
    private var slideElapsedNanos = SLIDE_DURATION_NANOS

    val heightMeters: Float
        get() = jump.heightMeters

    val flightProgress: Float
        get() = jump.flightProgress

    val verticalSpeedMetersPerSecond: Double
        get() = jump.verticalSpeedMetersPerSecond

    val activeSlideElapsedNanos: Long
        get() = slideElapsedNanos

    val collisionHeightMeters: Float
        get() = if (slideElapsedNanos < RECOVERY_START_NANOS) {
            SLIDE_COLLISION_HEIGHT_METERS
        } else {
            UPRIGHT_COLLISION_HEIGHT_METERS
        }

    val slideRecoveryProgress: Float
        get() = (slideElapsedNanos - RECOVERY_START_NANOS).coerceAtLeast(0L).toFloat() /
            (SLIDE_DURATION_NANOS - RECOVERY_START_NANOS)

    var poseStepNanos = 0L
        private set

    private val canStartAction: Boolean
        get() = pendingAction == null && !jump.isAirborne && slideElapsedNanos == SLIDE_DURATION_NANOS

    fun requestJump(): Boolean {
        if (!canStartAction) return false
        pendingAction = Action.JUMP
        return true
    }

    fun requestSlide(): Boolean {
        if (!canStartAction) return false
        slideElapsedNanos = 0L
        pendingAction = Action.SLIDE
        return true
    }

    fun advance(elapsedNanos: Long): Transition {
        val action = pendingAction
        if (action != null) {
            // The previous frame's elapsed time came before this action's first pose.
            pendingAction = null
            poseStepNanos = 0L
            return when (action) {
                Action.JUMP -> {
                    jump.requestJump()
                    Transition.JUMP
                }
                Action.SLIDE -> Transition.SLIDE_START
            }
        }

        poseStepNanos = elapsedNanos.coerceIn(0L, MAX_FRAME_NANOS)
        if (slideElapsedNanos < SLIDE_DURATION_NANOS) {
            val nextElapsedNanos = slideElapsedNanos + poseStepNanos
            slideElapsedNanos = nextElapsedNanos.coerceAtMost(SLIDE_DURATION_NANOS)
            if (nextElapsedNanos >= SLIDE_DURATION_NANOS) {
                poseStepNanos = nextElapsedNanos - SLIDE_DURATION_NANOS
                return Transition.SLIDE_END
            }
        } else if (jump.advance(poseStepNanos)) {
            poseStepNanos = jump.landingRemainderNanos
            return Transition.LAND
        }
        return Transition.NONE
    }

    fun clearPendingInput() {
        // An accepted slide already changed the collider and needs its first pose on resume.
        if (pendingAction == Action.JUMP) pendingAction = null
    }

    fun reset() {
        jump.reset()
        pendingAction = null
        slideElapsedNanos = SLIDE_DURATION_NANOS
        poseStepNanos = 0L
    }

    companion object {
        const val SLIDE_LOW_DURATION_NANOS = 800_000_000L
        const val SLIDE_RECOVERY_DURATION_NANOS = 150_000_000L
        const val SLIDE_DURATION_NANOS = SLIDE_LOW_DURATION_NANOS + SLIDE_RECOVERY_DURATION_NANOS

        const val MAX_FRAME_NANOS = 50_000_000L
        const val SLIDE_COLLISION_HEIGHT_METERS = 1.20f

        private const val RECOVERY_START_NANOS = SLIDE_LOW_DURATION_NANOS
        private const val UPRIGHT_COLLISION_HEIGHT_METERS = 1.85f
    }
}

package com.example.rushrunner.gameplay

internal enum class FeedbackCue {
    JUMP,
    PICKUP,
    IMPACT,
}

internal data class FeedbackSettings(
    val soundEnabled: Boolean = true,
    val vibrationEnabled: Boolean = true,
)

internal interface FeedbackSettingsStore {
    fun readSettings(): FeedbackSettings
    fun writeSettings(settings: FeedbackSettings)
}

internal class InMemoryFeedbackSettingsStore(
    initial: FeedbackSettings = FeedbackSettings(),
) : FeedbackSettingsStore {
    private var stored = initial

    var writeCount: Int = 0
        private set

    override fun readSettings(): FeedbackSettings = stored

    override fun writeSettings(settings: FeedbackSettings) {
        stored = settings
        writeCount++
    }
}

internal class FeedbackSettingsTracker(private val store: FeedbackSettingsStore) {
    var settings: FeedbackSettings = store.readSettings()
        private set

    val soundEnabled: Boolean
        get() = settings.soundEnabled

    val vibrationEnabled: Boolean
        get() = settings.vibrationEnabled

    fun setSoundEnabled(enabled: Boolean) {
        if (settings.soundEnabled == enabled) return
        settings = settings.copy(soundEnabled = enabled)
        store.writeSettings(settings)
    }

    fun setVibrationEnabled(enabled: Boolean) {
        if (settings.vibrationEnabled == enabled) return
        settings = settings.copy(vibrationEnabled = enabled)
        store.writeSettings(settings)
    }

    fun reload() {
        settings = store.readSettings()
    }
}

internal interface FeedbackSink {
    fun playSound(cue: FeedbackCue)
    fun playHaptic(cue: FeedbackCue)
    fun suspend()
    fun release()
}

/**
 * Coordinates restrained sound and haptic cues with independent persistence,
 * pause suspension, single-shot deduplication, and rapid-pickup coalescing.
 */
internal class FeedbackDispatcher(
    private val settingsTracker: FeedbackSettingsTracker,
    private val sink: FeedbackSink,
) {
    var suspended: Boolean = true
        private set

    private var released = false
    private var impactEmitted = false
    private var lastJumpNanos = Long.MIN_VALUE
    private var lastPickupNanos = Long.MIN_VALUE

    fun setSuspended(value: Boolean) {
        if (released) return
        if (suspended == value) return
        suspended = value
        if (value) sink.suspend()
    }

    fun emitJump(eventTimeNanos: Long): Boolean {
        if (!canEmit()) return false
        if (isWithinCooldown(eventTimeNanos, lastJumpNanos, JUMP_COOLDOWN_NANOS)) return false
        lastJumpNanos = eventTimeNanos
        return dispatch(FeedbackCue.JUMP)
    }

    fun emitPickup(eventTimeNanos: Long): Boolean {
        if (!canEmit()) return false
        if (isWithinCooldown(eventTimeNanos, lastPickupNanos, PICKUP_COOLDOWN_NANOS)) return false
        lastPickupNanos = eventTimeNanos
        return dispatch(FeedbackCue.PICKUP)
    }

    fun emitImpact(): Boolean {
        if (!canEmit() || impactEmitted) return false
        impactEmitted = true
        return dispatch(FeedbackCue.IMPACT)
    }

    fun resetRun() {
        impactEmitted = false
        lastJumpNanos = Long.MIN_VALUE
        lastPickupNanos = Long.MIN_VALUE
    }

    fun release() {
        if (released) return
        released = true
        suspended = true
        sink.release()
    }

    private fun canEmit(): Boolean = !released && !suspended

    private fun dispatch(cue: FeedbackCue): Boolean {
        var emitted = false
        if (settingsTracker.soundEnabled) {
            sink.playSound(cue)
            emitted = true
        }
        if (settingsTracker.vibrationEnabled) {
            sink.playHaptic(cue)
            emitted = true
        }
        return emitted
    }

    private fun isWithinCooldown(nowNanos: Long, lastNanos: Long, cooldownNanos: Long): Boolean {
        if (lastNanos == Long.MIN_VALUE) return false
        val delta = nowNanos - lastNanos
        return delta in 0L until cooldownNanos
    }

    companion object {
        const val JUMP_COOLDOWN_NANOS = 150_000_000L
        const val PICKUP_COOLDOWN_NANOS = 60_000_000L
    }
}

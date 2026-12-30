package com.example.rushrunner.gameplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedbackTest {
    @Test
    fun persistsSeparateSoundAndVibrationSettingsAcrossColdRestart() {
        val store = InMemoryFeedbackSettingsStore()
        val tracker = FeedbackSettingsTracker(store)
        assertEquals(FeedbackSettings(soundEnabled = true, vibrationEnabled = true), tracker.settings)
        assertEquals(0, store.writeCount)

        // Setting the same value does not write.
        tracker.setSoundEnabled(true)
        assertEquals(0, store.writeCount)

        // Toggle sound off independently.
        tracker.setSoundEnabled(false)
        assertFalse(tracker.soundEnabled)
        assertTrue(tracker.vibrationEnabled)
        assertEquals(1, store.writeCount)

        // Cold restart restores exact independent values.
        val coldStart = FeedbackSettingsTracker(store)
        assertFalse(coldStart.soundEnabled)
        assertTrue(coldStart.vibrationEnabled)

        // Toggle vibration off independently and verify cold restart again.
        coldStart.setVibrationEnabled(false)
        assertEquals(2, store.writeCount)
        val secondRestart = FeedbackSettingsTracker(store)
        assertFalse(secondRestart.soundEnabled)
        assertFalse(secondRestart.vibrationEnabled)

        // Re-enabling sound leaves vibration off.
        secondRestart.setSoundEnabled(true)
        assertTrue(secondRestart.soundEnabled)
        assertFalse(secondRestart.vibrationEnabled)
        assertEquals(3, store.writeCount)
    }

    @Test
    fun mutedPlaySkipsSoundWhileKeepingHapticsActive() {
        val store = InMemoryFeedbackSettingsStore(FeedbackSettings(soundEnabled = false, vibrationEnabled = true))
        val sink = RecordingFeedbackSink()
        val dispatcher = FeedbackDispatcher(FeedbackSettingsTracker(store), sink)
        dispatcher.setSuspended(false)

        assertTrue(dispatcher.emitJump(0L))
        assertTrue(dispatcher.emitPickup(100_000_000L))
        assertTrue(dispatcher.emitImpact())

        assertTrue(sink.sounds.isEmpty())
        assertEquals(listOf(FeedbackCue.JUMP, FeedbackCue.PICKUP, FeedbackCue.IMPACT), sink.haptics)
    }

    @Test
    fun disabledVibrationSkipsHapticsWhileKeepingSoundActive() {
        val store = InMemoryFeedbackSettingsStore(FeedbackSettings(soundEnabled = true, vibrationEnabled = false))
        val sink = RecordingFeedbackSink()
        val dispatcher = FeedbackDispatcher(FeedbackSettingsTracker(store), sink)
        dispatcher.setSuspended(false)

        assertTrue(dispatcher.emitJump(0L))
        assertTrue(dispatcher.emitPickup(100_000_000L))
        assertTrue(dispatcher.emitImpact())

        assertEquals(listOf(FeedbackCue.JUMP, FeedbackCue.PICKUP, FeedbackCue.IMPACT), sink.sounds)
        assertTrue(sink.haptics.isEmpty())
    }

    @Test
    fun bothDisabledEmitsNoAudioOrHapticCues() {
        val store = InMemoryFeedbackSettingsStore(FeedbackSettings(soundEnabled = false, vibrationEnabled = false))
        val sink = RecordingFeedbackSink()
        val dispatcher = FeedbackDispatcher(FeedbackSettingsTracker(store), sink)
        dispatcher.setSuspended(false)

        assertFalse(dispatcher.emitJump(0L))
        assertFalse(dispatcher.emitPickup(100_000_000L))
        assertFalse(dispatcher.emitImpact())
        assertTrue(sink.sounds.isEmpty())
        assertTrue(sink.haptics.isEmpty())
    }

    @Test
    fun deduplicatesImpactAndCoalescesRapidPickupsAndJumps() {
        val sink = RecordingFeedbackSink()
        val dispatcher = FeedbackDispatcher(FeedbackSettingsTracker(InMemoryFeedbackSettingsStore()), sink)
        dispatcher.setSuspended(false)

        // Rapid pickups inside 60 ms cooldown collapse into one cue.
        assertTrue(dispatcher.emitPickup(1_000_000_000L))
        assertFalse(dispatcher.emitPickup(1_020_000_000L))
        assertFalse(dispatcher.emitPickup(1_059_999_999L))
        assertTrue(dispatcher.emitPickup(1_060_000_000L))
        assertEquals(2, sink.sounds.count { it == FeedbackCue.PICKUP })
        assertEquals(2, sink.haptics.count { it == FeedbackCue.PICKUP })

        // Repeated jump events inside 150 ms cooldown collapse into one cue.
        assertTrue(dispatcher.emitJump(2_000_000_000L))
        assertFalse(dispatcher.emitJump(2_100_000_000L))
        assertTrue(dispatcher.emitJump(2_150_000_000L))
        assertEquals(2, sink.sounds.count { it == FeedbackCue.JUMP })

        // Impact emits strictly once per run until resetRun().
        assertTrue(dispatcher.emitImpact())
        assertFalse(dispatcher.emitImpact())
        assertFalse(dispatcher.emitImpact())
        assertEquals(1, sink.sounds.count { it == FeedbackCue.IMPACT })

        dispatcher.resetRun()
        assertTrue(dispatcher.emitImpact())
        assertEquals(2, sink.sounds.count { it == FeedbackCue.IMPACT })
    }

    @Test
    fun suspendStopsPlaybackAndBlocksCuesWhilePausedOrBackgrounded() {
        val sink = RecordingFeedbackSink()
        val dispatcher = FeedbackDispatcher(FeedbackSettingsTracker(InMemoryFeedbackSettingsStore()), sink)

        // Starts suspended by default.
        assertTrue(dispatcher.suspended)
        assertFalse(dispatcher.emitJump(0L))
        assertFalse(dispatcher.emitPickup(0L))
        assertFalse(dispatcher.emitImpact())
        assertTrue(sink.sounds.isEmpty())
        assertEquals(0, sink.suspendCount)

        dispatcher.setSuspended(false)
        assertTrue(dispatcher.emitPickup(1_000_000_000L))

        // Backgrounding/pausing suspends sink once and drops cues cleanly.
        dispatcher.setSuspended(true)
        dispatcher.setSuspended(true)
        assertEquals(1, sink.suspendCount)
        assertFalse(dispatcher.emitJump(2_000_000_000L))
        assertFalse(dispatcher.emitPickup(2_000_000_000L))
        assertFalse(dispatcher.emitImpact())

        // Resuming emits only new events (no queued stale cues).
        dispatcher.setSuspended(false)
        assertEquals(listOf(FeedbackCue.PICKUP), sink.sounds)
        assertTrue(dispatcher.emitJump(3_000_000_000L))
        assertEquals(listOf(FeedbackCue.PICKUP, FeedbackCue.JUMP), sink.sounds)
    }

    @Test
    fun releaseHappensOnceAndPreventsFurtherPlayback() {
        val sink = RecordingFeedbackSink()
        val dispatcher = FeedbackDispatcher(FeedbackSettingsTracker(InMemoryFeedbackSettingsStore()), sink)
        dispatcher.setSuspended(false)

        dispatcher.release()
        dispatcher.release()
        assertEquals(1, sink.releaseCount)
        assertTrue(dispatcher.suspended)

        dispatcher.setSuspended(false)
        assertFalse(dispatcher.emitJump(0L))
        assertFalse(dispatcher.emitPickup(0L))
        assertFalse(dispatcher.emitImpact())
        assertTrue(sink.sounds.isEmpty())
        assertTrue(sink.haptics.isEmpty())
    }

    private class RecordingFeedbackSink : FeedbackSink {
        val sounds = mutableListOf<FeedbackCue>()
        val haptics = mutableListOf<FeedbackCue>()
        var suspendCount = 0
        var releaseCount = 0

        override fun playSound(cue: FeedbackCue) {
            sounds += cue
        }

        override fun playHaptic(cue: FeedbackCue) {
            haptics += cue
        }

        override fun suspend() {
            suspendCount++
        }

        override fun release() {
            releaseCount++
        }
    }
}

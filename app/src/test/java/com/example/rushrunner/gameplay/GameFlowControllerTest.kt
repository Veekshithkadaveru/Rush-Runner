package com.example.rushrunner.gameplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GameFlowControllerTest {
    @Test
    fun fullPlayPauseResumeResultsRetryAndMenuLoop() {
        val flow = GameFlowController(debugToolsEnabled = false)
        assertEquals(GameScreen.START, flow.screen)
        assertTrue(flow.isTrackVisible)
        assertTrue(flow.isTrackSimulationFrozen)
        assertFalse(flow.allowsGameplayInput)
        assertFalse(flow.handlesBack())

        assertEquals(GameScreen.PLAYING, flow.onEvent(GameFlowEvent.PLAY))
        assertTrue(flow.isGameplayActive)
        assertFalse(flow.isTrackSimulationFrozen)
        assertTrue(flow.allowsGameplayInput)
        assertTrue(flow.handlesBack())

        assertEquals(GameScreen.PAUSED, flow.onEvent(GameFlowEvent.PAUSE))
        assertFalse(flow.isGameplayActive)
        assertTrue(flow.isTrackSimulationFrozen)
        assertFalse(flow.allowsGameplayInput)

        assertEquals(GameScreen.PLAYING, flow.onEvent(GameFlowEvent.RESUME))
        assertEquals(GameScreen.RESULTS, flow.onEvent(GameFlowEvent.RUN_ENDED))
        assertTrue(flow.isTrackSimulationFrozen)
        assertFalse(flow.allowsGameplayInput)

        assertEquals(GameScreen.PLAYING, flow.onEvent(GameFlowEvent.RETRY))
        assertEquals(GameScreen.PAUSED, flow.onEvent(GameFlowEvent.PAUSE))
        assertEquals(GameScreen.PLAYING, flow.onEvent(GameFlowEvent.RESTART))
        assertEquals(GameScreen.PAUSED, flow.onEvent(GameFlowEvent.PAUSE))
        assertEquals(GameScreen.START, flow.onEvent(GameFlowEvent.OPEN_MENU))
    }

    @Test
    fun lifecyclePauseAndFocusLossRequireDeliberateResumableAction() {
        val flow = GameFlowController(debugToolsEnabled = false)
        flow.onEvent(GameFlowEvent.PLAY)

        assertEquals(GameScreen.PAUSED, flow.onEvent(GameFlowEvent.LIFECYCLE_PAUSED))
        // Cannot resume while backgrounded or unfocused.
        assertEquals(GameScreen.PAUSED, flow.onEvent(GameFlowEvent.RESUME, canResume = false))
        assertEquals(GameScreen.PAUSED, flow.onEvent(GameFlowEvent.RESTART, canResume = false))
        // Even regaining focus/resume does not auto-resume; explicit RESUME event is required.
        assertEquals(GameScreen.PLAYING, flow.onEvent(GameFlowEvent.RESUME, canResume = true))

        assertEquals(GameScreen.PAUSED, flow.onEvent(GameFlowEvent.FOCUS_LOST))
        assertFalse(flow.allowsGameplayInput)
        assertEquals(GameScreen.PLAYING, flow.onEvent(GameFlowEvent.RESUME, canResume = true))

        // Pause and focus loss are harmless on non-playing screens.
        val menuFlow = GameFlowController(debugToolsEnabled = false, initialScreen = GameScreen.START)
        assertEquals(GameScreen.START, menuFlow.onEvent(GameFlowEvent.LIFECYCLE_PAUSED))
        assertEquals(GameScreen.START, menuFlow.onEvent(GameFlowEvent.FOCUS_LOST))
        menuFlow.onEvent(GameFlowEvent.PLAY)
        menuFlow.onEvent(GameFlowEvent.RUN_ENDED)
        assertEquals(GameScreen.RESULTS, menuFlow.onEvent(GameFlowEvent.LIFECYCLE_PAUSED))
        assertEquals(GameScreen.RESULTS, menuFlow.onEvent(GameFlowEvent.FOCUS_LOST))
        assertEquals(GameScreen.RESULTS, menuFlow.onEvent(GameFlowEvent.RETRY, canResume = false))
    }

    @Test
    fun backNavigationStepsCleanlyAcrossAllScreens() {
        val flow = GameFlowController(debugToolsEnabled = true)
        assertFalse(flow.handlesBack())
        assertEquals(GameScreen.START, flow.onEvent(GameFlowEvent.BACK))

        flow.onEvent(GameFlowEvent.PLAY)
        assertEquals(GameScreen.PAUSED, flow.onEvent(GameFlowEvent.BACK))
        assertEquals(GameScreen.START, flow.onEvent(GameFlowEvent.BACK))

        flow.onEvent(GameFlowEvent.PLAY)
        flow.onEvent(GameFlowEvent.RUN_ENDED)
        assertEquals(GameScreen.START, flow.onEvent(GameFlowEvent.BACK))

        assertEquals(GameScreen.DEBUG_RUNNER_PREVIEW, flow.onEvent(GameFlowEvent.OPEN_DEBUG_RUNNER_PREVIEW))
        assertEquals(GameScreen.DEBUG_COIN_DEMO, flow.onEvent(GameFlowEvent.OPEN_DEBUG_COIN_DEMO))
        assertEquals(GameScreen.DEBUG_RUNNER_PREVIEW, flow.onEvent(GameFlowEvent.BACK))
        assertEquals(GameScreen.START, flow.onEvent(GameFlowEvent.BACK))
    }

    @Test
    fun debugPreviewToolsAreBlockedWhenDisabled() {
        val releaseFlow = GameFlowController(debugToolsEnabled = false)
        assertEquals(GameScreen.START, releaseFlow.onEvent(GameFlowEvent.OPEN_DEBUG_RUNNER_PREVIEW))
        assertEquals(GameScreen.START, releaseFlow.onEvent(GameFlowEvent.OPEN_DEBUG_COIN_DEMO))

        val sanitized = GameFlowController(
            debugToolsEnabled = false,
            initialScreen = GameScreen.DEBUG_RUNNER_PREVIEW,
        )
        assertEquals(GameScreen.START, sanitized.screen)
        assertEquals(
            GameScreen.START,
            GameFlowController.restoreScreen(GameScreen.DEBUG_COIN_DEMO, hasSavedResult = false, debugToolsEnabled = false),
        )
        assertEquals(
            GameScreen.START,
            GameFlowController.restoreScreen(GameScreen.DEBUG_RUNNER_PREVIEW, hasSavedResult = false, debugToolsEnabled = false),
        )
    }

    @Test
    fun restoreScreenHandlesResultsAndActiveRunsSafely() {
        assertEquals(
            GameScreen.RESULTS,
            GameFlowController.restoreScreen(GameScreen.RESULTS, hasSavedResult = true, debugToolsEnabled = false),
        )
        assertEquals(
            GameScreen.START,
            GameFlowController.restoreScreen(GameScreen.RESULTS, hasSavedResult = false, debugToolsEnabled = false),
        )
        assertEquals(
            GameScreen.START,
            GameFlowController.restoreScreen(GameScreen.PLAYING, hasSavedResult = false, debugToolsEnabled = false),
        )
        assertEquals(
            GameScreen.START,
            GameFlowController.restoreScreen(GameScreen.PAUSED, hasSavedResult = false, debugToolsEnabled = false),
        )
        assertEquals(
            GameScreen.DEBUG_RUNNER_PREVIEW,
            GameFlowController.restoreScreen(GameScreen.DEBUG_RUNNER_PREVIEW, hasSavedResult = false, debugToolsEnabled = true),
        )
    }

    @Test
    fun repeatedPauseResumeDuringJumpPreservesApexWithoutCatchUpOrDuplicateCoins() {
        val flow = GameFlowController(debugToolsEnabled = false)
        val sideLaneBlocker = listOf(ObstaclePatternRow(25.0, listOf(PatternObstacle(1, ObstacleType.BLOCKER))))
        val run = TrackRun(patterns = TrackObstaclePatterns(patterns = listOf(sideLaneBlocker)))
        run.reset()
        flow.onEvent(GameFlowEvent.PLAY)

        var now = 0L
        run.advanceFrame(now)
        // Run forward to collect starter coins first, then jump to apex.
        repeat(60) {
            now += 20_000_000L
            run.advanceFrame(now)
        }
        assertTrue("Expected starter coins collected before jump", run.coinCount > 0)

        assertTrue(run.requestJump())
        // Advance 400 ms to jump apex (1.45 m).
        now += 20_000_000L
        run.advanceFrame(now)
        repeat(20) {
            now += 20_000_000L
            run.advanceFrame(now)
        }
        val heightAtApex = run.runnerMovement.heightMeters
        val distanceAtApex = run.track.distanceMeters
        val coinsAtApex = run.coinCount
        assertTrue("Expected airborne height near apex, got $heightAtApex", heightAtApex > 1.35f)

        // Repeatedly pause/resume across long background gaps.
        repeat(3) {
            assertEquals(GameScreen.PAUSED, flow.onEvent(GameFlowEvent.LIFECYCLE_PAUSED))
            assertFalse(flow.allowsGameplayInput)
            run.resetFrameClock()
            now += 30_000_000_000L

            assertEquals(GameScreen.PLAYING, flow.onEvent(GameFlowEvent.RESUME))
            // First resumed frame has zero elapsed time and no catch-up or duplicate awards.
            assertEquals(0L, run.advanceFrame(now))
            assertEquals(heightAtApex, run.runnerMovement.heightMeters, 0f)
            assertEquals(distanceAtApex, run.track.distanceMeters, 0.0)
            assertEquals(coinsAtApex, run.coinCount)
        }

        // Complete the descent back to ground cleanly.
        repeat(30) {
            now += 20_000_000L
            run.advanceFrame(now)
        }
        assertEquals(0f, run.runnerMovement.heightMeters, 0f)
    }

    @Test
    fun runEndedIgnoredWhenNotActivelyPlaying() {
        val flow = GameFlowController(debugToolsEnabled = false)
        assertEquals(GameScreen.START, flow.onEvent(GameFlowEvent.RUN_ENDED))
        flow.onEvent(GameFlowEvent.PLAY)
        flow.onEvent(GameFlowEvent.PAUSE)
        assertEquals(GameScreen.PAUSED, flow.onEvent(GameFlowEvent.RUN_ENDED))
    }
}

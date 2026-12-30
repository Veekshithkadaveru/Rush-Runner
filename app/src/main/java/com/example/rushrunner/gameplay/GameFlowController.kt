package com.example.rushrunner.gameplay

internal enum class GameScreen {
    START,
    PLAYING,
    PAUSED,
    RESULTS,
    DEBUG_RUNNER_PREVIEW,
    DEBUG_COIN_DEMO,
}

internal enum class GameFlowEvent {
    PLAY,
    PAUSE,
    LIFECYCLE_PAUSED,
    FOCUS_LOST,
    RESUME,
    RESTART,
    RETRY,
    RUN_ENDED,
    OPEN_MENU,
    BACK,
    OPEN_DEBUG_RUNNER_PREVIEW,
    OPEN_DEBUG_COIN_DEMO,
}

/**
 * Pure-Kotlin screen and pause state machine for Phase F1.
 *
 * Keeps ordinary play separate from debug preview tools, freezes gameplay on pause
 * or focus loss, and requires a deliberate [GameFlowEvent.RESUME] to continue.
 */
internal class GameFlowController(
    private val debugToolsEnabled: Boolean,
    initialScreen: GameScreen = GameScreen.START,
) {
    var screen: GameScreen = sanitize(initialScreen, debugToolsEnabled)
        private set

    val isGameplayActive: Boolean
        get() = screen == GameScreen.PLAYING

    val isTrackVisible: Boolean
        get() = screen == GameScreen.START ||
            screen == GameScreen.PLAYING ||
            screen == GameScreen.PAUSED ||
            screen == GameScreen.RESULTS

    val isTrackSimulationFrozen: Boolean
        get() = screen != GameScreen.PLAYING

    val allowsGameplayInput: Boolean
        get() = screen == GameScreen.PLAYING

    /**
     * Applies [event] and returns the resulting [GameScreen].
     * When [canResume] is false (activity not resumed or missing window focus),
     * [GameFlowEvent.RESUME] is ignored so the run cannot resume behind an overlay.
     */
    fun onEvent(event: GameFlowEvent, canResume: Boolean = true): GameScreen {
        screen = when (event) {
            GameFlowEvent.PLAY -> when (screen) {
                GameScreen.START -> if (canResume) GameScreen.PLAYING else GameScreen.START
                else -> screen
            }
            GameFlowEvent.PAUSE,
            GameFlowEvent.LIFECYCLE_PAUSED,
            GameFlowEvent.FOCUS_LOST -> when (screen) {
                GameScreen.PLAYING -> GameScreen.PAUSED
                else -> screen
            }
            GameFlowEvent.RESUME -> when (screen) {
                GameScreen.PAUSED -> if (canResume) GameScreen.PLAYING else GameScreen.PAUSED
                else -> screen
            }
            GameFlowEvent.RESTART -> when (screen) {
                GameScreen.PAUSED -> if (canResume) GameScreen.PLAYING else GameScreen.PAUSED
                else -> screen
            }
            GameFlowEvent.RETRY -> when (screen) {
                GameScreen.RESULTS -> if (canResume) GameScreen.PLAYING else GameScreen.RESULTS
                else -> screen
            }
            GameFlowEvent.RUN_ENDED -> when (screen) {
                GameScreen.PLAYING -> GameScreen.RESULTS
                else -> screen
            }
            GameFlowEvent.OPEN_MENU -> when (screen) {
                GameScreen.PAUSED,
                GameScreen.RESULTS,
                GameScreen.DEBUG_RUNNER_PREVIEW,
                GameScreen.DEBUG_COIN_DEMO -> GameScreen.START
                else -> screen
            }
            GameFlowEvent.BACK -> when (screen) {
                GameScreen.START -> GameScreen.START
                GameScreen.PLAYING -> GameScreen.PAUSED
                GameScreen.PAUSED -> GameScreen.START
                GameScreen.RESULTS -> GameScreen.START
                GameScreen.DEBUG_RUNNER_PREVIEW -> GameScreen.START
                GameScreen.DEBUG_COIN_DEMO -> GameScreen.DEBUG_RUNNER_PREVIEW
            }
            GameFlowEvent.OPEN_DEBUG_RUNNER_PREVIEW -> when {
                !debugToolsEnabled -> screen
                screen == GameScreen.START || screen == GameScreen.DEBUG_COIN_DEMO -> GameScreen.DEBUG_RUNNER_PREVIEW
                else -> screen
            }
            GameFlowEvent.OPEN_DEBUG_COIN_DEMO -> when {
                !debugToolsEnabled -> screen
                screen == GameScreen.DEBUG_RUNNER_PREVIEW -> GameScreen.DEBUG_COIN_DEMO
                else -> screen
            }
        }
        return screen
    }

    /** Whether system back should be intercepted instead of exiting the activity. */
    fun handlesBack(): Boolean = screen != GameScreen.START

    companion object {
        fun restoreScreen(
            saved: GameScreen?,
            hasSavedResult: Boolean,
            debugToolsEnabled: Boolean,
        ): GameScreen = when (saved) {
            GameScreen.RESULTS -> if (hasSavedResult) GameScreen.RESULTS else GameScreen.START
            GameScreen.DEBUG_RUNNER_PREVIEW ->
                if (debugToolsEnabled) GameScreen.DEBUG_RUNNER_PREVIEW else GameScreen.START
            GameScreen.DEBUG_COIN_DEMO ->
                if (debugToolsEnabled) GameScreen.DEBUG_COIN_DEMO else GameScreen.START
            else -> GameScreen.START
        }

        private fun sanitize(screen: GameScreen, debugToolsEnabled: Boolean): GameScreen =
            if (!debugToolsEnabled && (screen == GameScreen.DEBUG_RUNNER_PREVIEW || screen == GameScreen.DEBUG_COIN_DEMO)) {
                GameScreen.START
            } else {
                screen
            }
    }
}

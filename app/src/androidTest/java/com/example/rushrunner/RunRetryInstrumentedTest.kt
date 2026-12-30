package com.example.rushrunner

import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RunRetryInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val automation by lazy { instrumentation.uiAutomation }

    @Test
    fun fiveCrashesCanBeRetriedAndResultsSurviveBackgrounding() {
        val retryLabel = context.getString(R.string.retry_run)
        val controls = context.getString(R.string.track_controls_hint)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            tap(awaitText(context.getString(R.string.run_track)).bounds)
            awaitText(controls)

            // The default seed begins with a right-lane blocker and then a center-lane hurdle.
            swipeIntoRightLane()

            repeat(5) { cycle ->
                awaitText(retryLabel)
                val obstacleLabel = context.getString(
                    if (cycle == 0) R.string.obstacle_blocker else R.string.obstacle_hurdle,
                )
                val summary = awaitText("result for $obstacleLabel") { text ->
                    text.contains(" m · ") && text.endsWith(" · $obstacleLabel")
                }.text
                if (cycle == 1) {
                    scenario.moveToState(Lifecycle.State.CREATED)
                    SystemClock.sleep(750L)
                    scenario.moveToState(Lifecycle.State.RESUMED)
                    awaitText(summary)
                }
                if (cycle == 4) {
                    scenario.recreate()
                    awaitText(summary)
                }

                tap(awaitText(retryLabel).bounds)
                awaitText(controls)
                assertNull("Retry should close result ${cycle + 1}", visibleText { it == retryLabel })
            }
        }
    }

    private fun awaitText(label: String, matches: (String) -> Boolean = { it == label }): VisibleText {
        val deadline = SystemClock.uptimeMillis() + 30_000L
        do {
            visibleText(matches)?.let { return it }
            SystemClock.sleep(50L)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Timed out waiting for $label")
    }

    @Suppress("DEPRECATION") // Android versions before API 33 pool accessibility nodes.
    private fun visibleText(matches: (String) -> Boolean): VisibleText? {
        val root = automation.rootInActiveWindow ?: return null
        return try {
            if (root.packageName?.toString() == context.packageName) findText(root, matches) else null
        } finally {
            root.recycle()
        }
    }

    @Suppress("DEPRECATION")
    private fun findText(node: AccessibilityNodeInfo, matches: (String) -> Boolean): VisibleText? {
        val text = node.text?.toString()
        if (node.isVisibleToUser && text != null && matches(text)) {
            return VisibleText(text, Rect().also(node::getBoundsInScreen))
        }
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            try {
                findText(child, matches)?.let { return it }
            } finally {
                child.recycle()
            }
        }
        return null
    }

    private fun tap(bounds: Rect) {
        val startTime = SystemClock.uptimeMillis()
        touch(MotionEvent.ACTION_DOWN, startTime, bounds.exactCenterX(), bounds.exactCenterY())
        touch(MotionEvent.ACTION_UP, startTime, bounds.exactCenterX(), bounds.exactCenterY())
    }

    @Suppress("DEPRECATION")
    private fun swipeIntoRightLane() {
        val root = checkNotNull(automation.rootInActiveWindow) { "Game window is unavailable" }
        val bounds = try {
            Rect().also(root::getBoundsInScreen)
        } finally {
            root.recycle()
        }
        val startTime = SystemClock.uptimeMillis()
        val startX = bounds.left + bounds.width() * 0.25f
        val distance = bounds.width() * 0.5f
        val y = bounds.exactCenterY()
        touch(MotionEvent.ACTION_DOWN, startTime, startX, y)
        for (step in 1..5) {
            SystemClock.sleep(16L)
            touch(MotionEvent.ACTION_MOVE, startTime, startX + distance * step / 5, y)
        }
        touch(MotionEvent.ACTION_UP, startTime, startX + distance, y)
    }

    private fun touch(action: Int, startTime: Long, x: Float, y: Float) {
        val event = MotionEvent.obtain(startTime, SystemClock.uptimeMillis(), action, x, y, 0)
        try {
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            assertTrue("Failed to send touch action $action", automation.injectInputEvent(event, true))
        } finally {
            event.recycle()
        }
    }

    private data class VisibleText(val text: String, val bounds: Rect)
}

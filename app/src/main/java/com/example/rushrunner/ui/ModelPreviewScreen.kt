package com.example.rushrunner.ui

import android.content.Context
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.example.rushrunner.BuildConfig
import com.example.rushrunner.R
import com.example.rushrunner.rendering.ModelPreviewRenderer
import com.example.rushrunner.rendering.PreviewModel
import com.example.rushrunner.rendering.PreviewSpeed
import com.example.rushrunner.rendering.RunnerClip

private val PreviewNavy = Color(0xFF040916)
private val PreviewText = Color(0xFFF3F6FC)
private val SecondaryText = Color(0xFF9BAEC5)
private val Accent = Color(0xFF89E7D7)

@Composable
internal fun ModelPreviewScreen(lifecycle: Lifecycle) {
    var showCoin by rememberSaveable { mutableStateOf(false) }
    var runnerYaw by rememberSaveable { mutableFloatStateOf(0f) }
    var activeClip by rememberSaveable { mutableStateOf<RunnerClip?>(RunnerClip.IDLE) }
    var requestedClip by remember { mutableStateOf(RunnerClip.IDLE) }
    var clipRequest by remember { mutableIntStateOf(0) }
    var fps by remember { mutableStateOf<Int?>(null) }
    val selectClip: (RunnerClip) -> Unit = {
        requestedClip = it
        clipRequest++
    }
    val model = if (showCoin) PreviewModel.COIN else PreviewModel.RIGGED_RUNNER
    val isRunner = model.isRunner

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(PreviewNavy)
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        val isLandscape = maxWidth > maxHeight
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            PreviewHeader(isRunner, fps, compact = isLandscape) {
                showCoin = !showCoin
            }

            Box(Modifier.weight(1f).fillMaxWidth()) {
                AndroidView(
                    factory = { context ->
                        PreviewSurfaceView(
                            context, lifecycle, activeClip,
                            onFpsChanged = { fps = it },
                            onActiveClipChanged = { activeClip = it },
                        )
                    },
                    modifier = Modifier.matchParentSize(),
                    onRelease = PreviewSurfaceView::release,
                    update = { it.show(model, runnerYaw, requestedClip, clipRequest, PreviewSpeed.NORMAL) },
                )
                if (isRunner) {
                    Box(
                        Modifier
                            .matchParentSize()
                            .pointerInput(Unit) {
                                detectHorizontalDragGestures { _, dragAmount ->
                                    val angle = runnerYaw + 360f * dragAmount / size.width.coerceAtLeast(1)
                                    runnerYaw = (angle % 360f + 360f) % 360f
                                }
                            }
                            .pointerInput(Unit) {
                                detectTapGestures(onDoubleTap = { selectClip(RunnerClip.BACKFLIP) })
                            },
                    )
                }
            }

            if (isRunner) {
                Text(
                    text = stringResource(R.string.drag_and_double_tap_hint),
                    modifier = Modifier.padding(bottom = if (isLandscape) 8.dp else 16.dp),
                    color = SecondaryText,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun PreviewHeader(
    isRunner: Boolean,
    fps: Int?,
    compact: Boolean,
    onSwitchModel: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = 24.dp,
                top = if (compact) 0.dp else 12.dp,
                end = 20.dp,
                bottom = if (compact) 0.dp else 8.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = stringResource(if (isRunner) R.string.runner_preview else R.string.coin_demo),
                color = PreviewText,
                style = MaterialTheme.typography.headlineSmall,
            )
            Text(
                text = fps?.let { stringResource(R.string.fps_counter, it) }
                    ?: stringResource(R.string.fps_pending),
                modifier = Modifier.padding(top = 4.dp),
                color = SecondaryText,
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.labelMedium,
            )
        }
        if (BuildConfig.DEBUG) {
            OutlinedButton(
                onClick = onSwitchModel,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Accent),
            ) {
                Text(stringResource(if (isRunner) R.string.coin_demo else R.string.view_runner))
            }
        }
    }
}

private class PreviewSurfaceView(
    context: Context,
    private val lifecycle: Lifecycle,
    initialClip: RunnerClip?,
    onFpsChanged: (Int?) -> Unit,
    onActiveClipChanged: (RunnerClip?) -> Unit,
) : SurfaceView(context), DefaultLifecycleObserver {
    private val renderer = ModelPreviewRenderer(this, initialClip, onFpsChanged, onActiveClipChanged)

    init {
        lifecycle.addObserver(this)
    }

    override fun onResume(owner: LifecycleOwner) = renderer.resume()

    override fun onPause(owner: LifecycleOwner) = renderer.pause()

    override fun onDestroy(owner: LifecycleOwner) = release()

    fun show(model: PreviewModel, yaw: Float, clip: RunnerClip, clipRequest: Int, speed: PreviewSpeed) =
        renderer.show(model, yaw, clip, clipRequest, speed)

    fun release() {
        lifecycle.removeObserver(this)
        renderer.close()
    }
}

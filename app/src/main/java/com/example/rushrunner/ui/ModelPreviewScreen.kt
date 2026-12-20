package com.example.rushrunner.ui

import android.content.Context
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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

private val PreviewNavy = Color(0xFF040916)
private val PreviewText = Color(0xFFF3F6FC)
private val SecondaryText = Color(0xFF9BAEC5)
private val Accent = Color(0xFF89E7D7)

@Composable
internal fun ModelPreviewScreen(lifecycle: Lifecycle) {
    var model by rememberSaveable { mutableStateOf(PreviewModel.RUNNER) }
    var runnerYaw by rememberSaveable { mutableFloatStateOf(0f) }
    var fps by remember { mutableStateOf<Int?>(null) }
    val isRunner = model == PreviewModel.RUNNER

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(PreviewNavy)
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        val sideControls = maxWidth >= 640.dp && maxWidth >= maxHeight * 1.6f
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            PreviewHeader(isRunner, fps) {
                model = if (isRunner) PreviewModel.COIN else PreviewModel.RUNNER
            }

            Box(Modifier.fillMaxWidth().weight(1f)) {
                AndroidView(
                    factory = { context -> PreviewSurfaceView(context, lifecycle) { fps = it } },
                    modifier = Modifier.matchParentSize(),
                    onRelease = PreviewSurfaceView::release,
                    update = { it.show(model, runnerYaw) },
                )
                if (isRunner) {
                    Box(
                        Modifier.matchParentSize().pointerInput(Unit) {
                            detectHorizontalDragGestures { _, dragAmount ->
                                val angle = runnerYaw + 360f * dragAmount / size.width.coerceAtLeast(1)
                                runnerYaw = (angle % 360f + 360f) % 360f
                            }
                        },
                    )
                    if (sideControls) {
                        RunnerViewControls(
                            yaw = runnerYaw,
                            onSelect = { runnerYaw = it },
                            modifier = Modifier.align(Alignment.CenterEnd).padding(end = 24.dp).width(200.dp),
                        )
                    }
                }
            }

            if (isRunner && !sideControls) {
                RunnerViewControls(
                    yaw = runnerYaw,
                    onSelect = { runnerYaw = it },
                    modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 18.dp),
                )
            }
        }
    }
}

@Composable
private fun PreviewHeader(isRunner: Boolean, fps: Int?, onSwitchModel: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 24.dp, top = 12.dp, end = 20.dp, bottom = 8.dp),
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

@Composable
private fun RunnerViewControls(yaw: Float, onSelect: (Float) -> Unit, modifier: Modifier) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val colors = SegmentedButtonDefaults.colors(
            activeContainerColor = Color(0xFF183B3E),
            activeContentColor = Accent,
            activeBorderColor = Color(0xFF508A84),
            inactiveContainerColor = PreviewNavy,
            inactiveContentColor = PreviewText,
            inactiveBorderColor = Color(0xFF42526B),
        )
        SingleChoiceSegmentedButtonRow(Modifier.widthIn(max = 280.dp).fillMaxWidth()) {
            SegmentedButton(
                selected = yaw == 0f,
                onClick = { onSelect(0f) },
                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                colors = colors,
                icon = {},
            ) { Text(stringResource(R.string.front_view)) }
            SegmentedButton(
                selected = yaw == 180f,
                onClick = { onSelect(180f) },
                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                colors = colors,
                icon = {},
            ) { Text(stringResource(R.string.back_view)) }
        }
        Text(
            text = stringResource(R.string.drag_to_rotate),
            modifier = Modifier.padding(top = 8.dp),
            color = SecondaryText,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

private class PreviewSurfaceView(
    context: Context,
    private val lifecycle: Lifecycle,
    onFpsChanged: (Int?) -> Unit,
) : SurfaceView(context), DefaultLifecycleObserver {
    private val renderer = ModelPreviewRenderer(this, onFpsChanged)

    init {
        lifecycle.addObserver(this)
    }

    override fun onResume(owner: LifecycleOwner) = renderer.resume()

    override fun onPause(owner: LifecycleOwner) = renderer.pause()

    override fun onDestroy(owner: LifecycleOwner) = release()

    fun show(model: PreviewModel, yaw: Float) = renderer.show(model, yaw)

    fun release() {
        lifecycle.removeObserver(this)
        renderer.close()
    }
}

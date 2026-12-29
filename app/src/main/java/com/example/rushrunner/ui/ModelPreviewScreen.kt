package com.example.rushrunner.ui

import android.content.Context
import android.view.MotionEvent
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.example.rushrunner.BuildConfig
import com.example.rushrunner.R
import com.example.rushrunner.gameplay.BestDistanceTracker
import com.example.rushrunner.gameplay.LaneDirection
import com.example.rushrunner.gameplay.ObstacleType
import com.example.rushrunner.gameplay.RunResult
import com.example.rushrunner.gameplay.SwipeDetector
import com.example.rushrunner.gameplay.SwipeDirection
import com.example.rushrunner.rendering.ModelPreviewRenderer
import com.example.rushrunner.rendering.PreviewModel
import com.example.rushrunner.rendering.PreviewSpeed
import com.example.rushrunner.rendering.RunnerClip
import com.example.rushrunner.storage.SharedPreferencesDistanceRecordStore

private val PreviewNavy = Color(0xFF040916)
private val PreviewText = Color(0xFFF3F6FC)
private val SecondaryText = Color(0xFF9BAEC5)
private val Accent = Color(0xFF89E7D7)
private val CoinGold = Color(0xFFFFCC39)

private val RunResultSaver = listSaver<RunResult?, Any>(
    save = { result ->
        result?.let {
            listOf(it.distanceMeters, it.obstacleType.name, it.coinsCollected, it.bestDistanceMeters, it.isNewBest)
        }.orEmpty()
    },
    restore = { saved ->
        if (saved.size < 2) return@listSaver null
        val distance = saved[0] as? Double ?: return@listSaver null
        val obstacleName = saved[1] as? String ?: return@listSaver null
        val coins = saved.getOrNull(2) as? Int ?: 0
        val best = saved.getOrNull(3) as? Long ?: BestDistanceTracker.wholeMetersOf(distance)
        val isNewBest = saved.getOrNull(4) as? Boolean ?: false
        ObstacleType.entries.firstOrNull { it.name == obstacleName }?.let {
            RunResult(distance, it, coins, best, isNewBest)
        }
    },
)

private enum class PreviewMode(val title: Int) {
    INSPECTION(R.string.runner_preview),
    TRACK(R.string.track_preview),
    COIN(R.string.coin_demo),
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun ModelPreviewScreen(lifecycle: Lifecycle) {
    var mode by rememberSaveable { mutableStateOf(PreviewMode.INSPECTION) }
    var runnerYaw by rememberSaveable { mutableFloatStateOf(0f) }
    var activeClip by rememberSaveable { mutableStateOf<RunnerClip?>(RunnerClip.IDLE) }
    var requestedClip by remember { mutableStateOf(RunnerClip.IDLE) }
    var clipRequest by remember { mutableIntStateOf(0) }
    var fps by remember { mutableStateOf<Int?>(null) }
    var debugBounds by rememberSaveable { mutableStateOf(false) }
    var hitCount by remember { mutableIntStateOf(0) }
    var lastHitType by remember { mutableStateOf<ObstacleType?>(null) }
    val context = LocalContext.current
    var distanceMeters by remember { mutableStateOf(0L) }
    var bestDistanceMeters by remember {
        mutableStateOf(SharedPreferencesDistanceRecordStore(context).readBestDistanceMeters())
    }
    var coinCount by remember { mutableIntStateOf(0) }
    var runResult by rememberSaveable(stateSaver = RunResultSaver) { mutableStateOf<RunResult?>(null) }
    var hasLiveResult by remember { mutableStateOf(false) }
    // A recreated activity can show the saved result before it needs a new track scene.
    val showSavedResultOnly = runResult != null && !hasLiveResult
    val density = LocalDensity.current.density
    val swipeDetector = remember { SwipeDetector(density) }
    val surfaceRef = remember { SurfaceRef() }
    SideEffect { swipeDetector.density = density }
    DisposableEffect(lifecycle, mode, swipeDetector) {
        swipeDetector.reset()
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                swipeDetector.reset()
            }
        }
        if (mode == PreviewMode.TRACK) {
            lifecycle.addObserver(observer)
        }
        onDispose {
            if (mode == PreviewMode.TRACK) {
                lifecycle.removeObserver(observer)
            }
            swipeDetector.reset()
        }
    }
    val selectClip: (RunnerClip) -> Unit = {
        requestedClip = it
        clipRequest++
    }
    val changeMode: (PreviewMode) -> Unit = {
        runResult = null
        hasLiveResult = false
        distanceMeters = 0L
        coinCount = 0
        mode = it
    }
    BackHandler(enabled = mode != PreviewMode.INSPECTION) { changeMode(PreviewMode.INSPECTION) }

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
            PreviewHeader(mode, fps, compact = isLandscape, showFps = runResult == null) {
                changeMode(if (mode == PreviewMode.INSPECTION) PreviewMode.COIN else PreviewMode.INSPECTION)
            }

            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (!showSavedResultOnly) {
                    AndroidView(
                        factory = { context ->
                            PreviewSurfaceView(
                                context, lifecycle, activeClip,
                                onFpsChanged = { fps = it },
                                onActiveClipChanged = { activeClip = it },
                                onObstacleHitChanged = { count, type ->
                                    hitCount = count
                                    lastHitType = type
                                    if (count > 0) swipeDetector.reset()
                                },
                                onDistanceChanged = { meters -> distanceMeters = meters },
                                onBestDistanceChanged = { best -> bestDistanceMeters = best },
                                onCoinCountChanged = { count -> coinCount = count },
                                onRunEnded = { result ->
                                    if (mode == PreviewMode.TRACK) {
                                        swipeDetector.reset()
                                        distanceMeters = BestDistanceTracker.wholeMetersOf(result.distanceMeters)
                                        bestDistanceMeters = result.bestDistanceMeters
                                        coinCount = result.coinsCollected
                                        hasLiveResult = true
                                        runResult = result
                                    }
                                },
                            ).also { surfaceRef.view = it }
                        },
                        modifier = Modifier.matchParentSize(),
                        onRelease = { surface ->
                            if (surfaceRef.view === surface) surfaceRef.view = null
                            surface.release()
                        },
                        update = { surface ->
                            surfaceRef.view = surface
                            when (mode) {
                                PreviewMode.TRACK -> {
                                    surface.showRun()
                                    if (BuildConfig.DEBUG) {
                                        surface.setDebugCollisionBoundsEnabled(debugBounds)
                                    }
                                }
                                PreviewMode.INSPECTION -> {
                                    if (BuildConfig.DEBUG) {
                                        surface.setDebugCollisionBoundsEnabled(false)
                                    }
                                    surface.show(
                                        PreviewModel.RIGGED_RUNNER, runnerYaw, requestedClip, clipRequest, PreviewSpeed.NORMAL,
                                    )
                                }
                                PreviewMode.COIN -> {
                                    if (BuildConfig.DEBUG) {
                                        surface.setDebugCollisionBoundsEnabled(false)
                                    }
                                    surface.show(
                                        PreviewModel.COIN, 0f, RunnerClip.IDLE, 0, PreviewSpeed.NORMAL,
                                    )
                                }
                            }
                        },
                    )
                }
                if (mode == PreviewMode.INSPECTION) {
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
                } else if (mode == PreviewMode.TRACK && runResult == null) {
                    Box(
                        Modifier
                            .matchParentSize()
                            .pointerInteropFilter { event ->
                                if (hitCount > 0 || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                                    swipeDetector.reset()
                                    return@pointerInteropFilter false
                                }
                                when (event.actionMasked) {
                                    MotionEvent.ACTION_DOWN -> {
                                        val index = event.actionIndex
                                        swipeDetector.onDown(
                                            event.getPointerId(index).toLong(),
                                            event.getX(index),
                                            event.getY(index),
                                        )
                                        true
                                    }
                                    MotionEvent.ACTION_POINTER_DOWN -> true
                                    MotionEvent.ACTION_MOVE -> {
                                        for (index in 0 until event.pointerCount) {
                                            swipeDetector.onMove(
                                                event.getPointerId(index).toLong(),
                                                event.getX(index),
                                                event.getY(index),
                                            )?.let { direction ->
                                                surfaceRef.view?.dispatchSwipe(direction)
                                            }
                                        }
                                        true
                                    }
                                    MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                                        val index = event.actionIndex
                                        val pointerId = event.getPointerId(index).toLong()
                                        if ((event.flags and MotionEvent.FLAG_CANCELED) != 0) {
                                            swipeDetector.onCancel(pointerId)
                                        } else {
                                            swipeDetector.onUp(pointerId, event.getX(index), event.getY(index))
                                                ?.let { direction -> surfaceRef.view?.dispatchSwipe(direction) }
                                        }
                                        true
                                    }
                                    MotionEvent.ACTION_CANCEL -> {
                                        swipeDetector.reset()
                                        true
                                    }
                                    else -> false
                                }
                            },
                    )
                }

                if (mode == PreviewMode.TRACK && runResult == null) {
                    DistanceHudBadge(
                        distanceMeters = distanceMeters,
                        bestDistanceMeters = bestDistanceMeters,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                    )
                    CoinHudBadge(
                        count = coinCount,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                    )
                }

                runResult?.let { result ->
                    val alignment = when {
                        showSavedResultOnly -> Alignment.Center
                        isLandscape -> Alignment.BottomEnd
                        else -> Alignment.BottomCenter
                    }
                    RunResultPanel(result, Modifier.align(alignment)) {
                        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                            (showSavedResultOnly || surfaceRef.view?.retryRun() == true)
                        ) {
                            swipeDetector.reset()
                            distanceMeters = 0L
                            coinCount = 0
                            runResult = null
                            hasLiveResult = false
                        }
                    }
                }
            }

            if (mode == PreviewMode.INSPECTION) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(
                        start = 24.dp, end = 20.dp, top = 4.dp, bottom = if (isLandscape) 0.dp else 8.dp,
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.drag_and_double_tap_hint),
                        modifier = Modifier.weight(1f).padding(end = 12.dp),
                        color = SecondaryText,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Button(
                        onClick = { changeMode(PreviewMode.TRACK) },
                        colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = PreviewNavy),
                    ) {
                        Text(stringResource(R.string.run_track))
                    }
                }
            } else if (mode == PreviewMode.TRACK && !showSavedResultOnly) {
                if (BuildConfig.DEBUG) {
                    val hitText = lastHitType?.let { type ->
                        stringResource(R.string.debug_hit_count_with_type, hitCount, stringResource(type.labelRes()))
                    } ?: stringResource(R.string.debug_hit_count, hitCount)
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(
                            start = 24.dp, end = 20.dp, top = 4.dp, bottom = if (isLandscape) 0.dp else 8.dp,
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            if (runResult == null) {
                                Text(
                                    text = stringResource(R.string.track_controls_hint),
                                    color = SecondaryText,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            Text(
                                text = hitText,
                                modifier = Modifier.padding(top = 2.dp),
                                color = if (hitCount > 0) Accent else SecondaryText,
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                        OutlinedButton(
                            onClick = { debugBounds = !debugBounds },
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Accent),
                        ) {
                            Text(
                                stringResource(
                                    if (debugBounds) R.string.debug_hide_bounds else R.string.debug_show_bounds,
                                ),
                            )
                        }
                    }
                } else if (runResult == null) {
                    Text(
                        text = stringResource(R.string.track_controls_hint),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                start = 24.dp, end = 20.dp, top = 4.dp, bottom = if (isLandscape) 0.dp else 8.dp,
                            ),
                        color = SecondaryText,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

@Composable
private fun DistanceHudBadge(
    distanceMeters: Long,
    bestDistanceMeters: Long,
    modifier: Modifier = Modifier,
) {
    val description = if (bestDistanceMeters > 0L) {
        stringResource(R.string.distance_hud_with_best_description, distanceMeters, bestDistanceMeters)
    } else {
        stringResource(R.string.distance_hud_description, distanceMeters)
    }
    Surface(
        modifier = modifier.semantics {
            contentDescription = description
        },
        color = PreviewNavy.copy(alpha = 0.82f),
        shape = RoundedCornerShape(14.dp),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) {
            Text(
                text = stringResource(R.string.distance_hud_value, distanceMeters),
                color = PreviewText,
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.titleMedium,
            )
            if (bestDistanceMeters > 0L) {
                Text(
                    text = stringResource(R.string.best_distance_hud, bestDistanceMeters),
                    color = Accent,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}

@Composable
private fun CoinHudBadge(count: Int, modifier: Modifier = Modifier) {
    val description = stringResource(R.string.coin_hud_description, count)
    Surface(
        modifier = modifier.semantics {
            contentDescription = description
        },
        color = PreviewNavy.copy(alpha = 0.82f),
        shape = RoundedCornerShape(999.dp),
    ) {
        Text(
            text = stringResource(R.string.coin_hud_count, count),
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
            color = CoinGold,
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.titleMedium,
        )
    }
}

@Composable
private fun RunResultPanel(result: RunResult, modifier: Modifier = Modifier, onRetry: () -> Unit) {
    Surface(
        modifier = modifier
            .padding(horizontal = 24.dp, vertical = 12.dp)
            .widthIn(max = 380.dp)
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        color = PreviewNavy.copy(alpha = 0.94f),
        shape = RoundedCornerShape(16.dp),
    ) {
        Row(
            Modifier.padding(start = 20.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text(
                    text = stringResource(R.string.run_ended),
                    modifier = Modifier.semantics { heading() },
                    color = PreviewText,
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = stringResource(
                        R.string.run_result_summary,
                        BestDistanceTracker.wholeMetersOf(result.distanceMeters),
                        result.coinsCollected,
                        stringResource(result.obstacleType.labelRes()),
                    ),
                    color = SecondaryText,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = if (result.isNewBest) {
                        stringResource(R.string.run_result_new_best, result.bestDistanceMeters)
                    } else {
                        stringResource(R.string.run_result_best, result.bestDistanceMeters)
                    },
                    color = if (result.isNewBest) CoinGold else Accent,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            Button(
                onClick = onRetry,
                colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = PreviewNavy),
            ) {
                Text(stringResource(R.string.retry_run))
            }
        }
    }
}

@Composable
private fun PreviewHeader(
    mode: PreviewMode,
    fps: Int?,
    compact: Boolean,
    showFps: Boolean,
    onNavigate: () -> Unit,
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
                text = stringResource(mode.title),
                color = PreviewText,
                style = MaterialTheme.typography.headlineSmall,
            )
            if (showFps) {
                Text(
                    text = fps?.let { stringResource(R.string.fps_counter, it) }
                        ?: stringResource(R.string.fps_pending),
                    modifier = Modifier.padding(top = 4.dp),
                    color = SecondaryText,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
        if (mode == PreviewMode.TRACK || BuildConfig.DEBUG) {
            OutlinedButton(
                onClick = onNavigate,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Accent),
            ) {
                Text(stringResource(if (mode == PreviewMode.INSPECTION) R.string.coin_demo else R.string.view_runner))
            }
        }
    }
}

private fun ObstacleType.labelRes(): Int = when (this) {
    ObstacleType.BLOCKER -> R.string.obstacle_blocker
    ObstacleType.HURDLE -> R.string.obstacle_hurdle
    ObstacleType.OVERHEAD_BAR -> R.string.obstacle_overhead_bar
    ObstacleType.CAR_SEDAN -> R.string.obstacle_car_sedan
    ObstacleType.CAR_SUV -> R.string.obstacle_car_suv
}

private class SurfaceRef(var view: PreviewSurfaceView? = null)

private class PreviewSurfaceView(
    context: Context,
    private val lifecycle: Lifecycle,
    initialClip: RunnerClip?,
    onFpsChanged: (Int?) -> Unit,
    onActiveClipChanged: (RunnerClip?) -> Unit,
    onObstacleHitChanged: (Int, ObstacleType?) -> Unit,
    onDistanceChanged: (Long) -> Unit,
    onBestDistanceChanged: (Long) -> Unit,
    onCoinCountChanged: (Int) -> Unit,
    onRunEnded: (RunResult) -> Unit,
) : SurfaceView(context), DefaultLifecycleObserver {
    private val renderer = ModelPreviewRenderer(
        this,
        initialClip,
        onFpsChanged,
        onActiveClipChanged,
        onObstacleHitChanged,
        onDistanceChanged,
        onBestDistanceChanged,
        onCoinCountChanged,
        onRunEnded,
    )

    init {
        lifecycle.addObserver(this)
    }

    override fun onResume(owner: LifecycleOwner) = renderer.resume()

    override fun onPause(owner: LifecycleOwner) = renderer.pause()

    override fun onDestroy(owner: LifecycleOwner) = release()

    fun show(model: PreviewModel, yaw: Float, clip: RunnerClip, clipRequest: Int, speed: PreviewSpeed) =
        renderer.show(model, yaw, clip, clipRequest, speed)

    fun showRun() = renderer.showRun()

    fun retryRun(): Boolean = renderer.retryRun()

    fun setDebugCollisionBoundsEnabled(enabled: Boolean) = renderer.setDebugCollisionBoundsEnabled(enabled)

    fun dispatchSwipe(direction: SwipeDirection) {
        when (direction) {
            SwipeDirection.LEFT -> renderer.requestLaneMove(LaneDirection.LEFT)
            SwipeDirection.RIGHT -> renderer.requestLaneMove(LaneDirection.RIGHT)
            SwipeDirection.UP -> renderer.requestJump()
            SwipeDirection.DOWN -> renderer.requestSlide()
        }
    }

    fun release() {
        lifecycle.removeObserver(this)
        renderer.close()
    }
}

package com.example.rushrunner.ui

import android.content.Context
import android.view.MotionEvent
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.example.rushrunner.BuildConfig
import com.example.rushrunner.R
import com.example.rushrunner.feedback.AndroidFeedbackSink
import com.example.rushrunner.gameplay.BestDistanceTracker
import com.example.rushrunner.gameplay.FeedbackDispatcher
import com.example.rushrunner.gameplay.FeedbackSettingsTracker
import com.example.rushrunner.gameplay.GameFlowController
import com.example.rushrunner.gameplay.GameFlowEvent
import com.example.rushrunner.gameplay.GameScreen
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
import com.example.rushrunner.storage.SharedPreferencesFeedbackSettingsStore

private val PreviewNavy = Color(0xFF040916)
private val PreviewText = Color(0xFFF3F6FC)
private val SecondaryText = Color(0xFF9BAEC5)
private val Accent = Color(0xFF89E7D7)
private val CoinGold = Color(0xFFFFCC39)
private val ImpactFlash = Color(0xFFFF5A3D)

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

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun ModelPreviewScreen(
    lifecycle: Lifecycle,
    hasWindowFocus: Boolean = true,
) {
    val context = LocalContext.current
    val recordStore = remember(context) { SharedPreferencesDistanceRecordStore(context) }
    val feedbackSettingsTracker = remember(context) {
        FeedbackSettingsTracker(SharedPreferencesFeedbackSettingsStore(context))
    }
    val feedbackSink = remember(context) { AndroidFeedbackSink(context) }
    val feedbackDispatcher = remember(feedbackSettingsTracker, feedbackSink) {
        FeedbackDispatcher(feedbackSettingsTracker, feedbackSink)
    }
    var soundEnabled by remember { mutableStateOf(feedbackSettingsTracker.soundEnabled) }
    var vibrationEnabled by remember { mutableStateOf(feedbackSettingsTracker.vibrationEnabled) }
    var jumpPulseTick by remember { mutableIntStateOf(0) }
    var pickupPulseTick by remember { mutableIntStateOf(0) }
    var impactFlashTick by remember { mutableIntStateOf(0) }
    val jumpPulse = remember { Animatable(0f) }
    val pickupPulse = remember { Animatable(0f) }
    val impactFlash = remember { Animatable(0f) }
    var runResult by rememberSaveable(stateSaver = RunResultSaver) { mutableStateOf<RunResult?>(null) }
    var savedScreenName by rememberSaveable { mutableStateOf(GameScreen.START.name) }
    val flow = remember {
        val restored = GameScreen.entries.firstOrNull { it.name == savedScreenName }
        GameFlowController(
            debugToolsEnabled = BuildConfig.DEBUG,
            initialScreen = GameFlowController.restoreScreen(
                saved = restored,
                hasSavedResult = runResult != null,
                debugToolsEnabled = BuildConfig.DEBUG,
            ),
        )
    }
    var screen by remember { mutableStateOf(flow.screen) }
    var runnerYaw by rememberSaveable { mutableFloatStateOf(0f) }
    var activeClip by rememberSaveable { mutableStateOf<RunnerClip?>(RunnerClip.IDLE) }
    var requestedClip by remember { mutableStateOf(RunnerClip.IDLE) }
    var clipRequest by remember { mutableIntStateOf(0) }
    var fps by remember { mutableStateOf<Int?>(null) }
    var debugBounds by rememberSaveable { mutableStateOf(false) }
    var hitCount by remember { mutableIntStateOf(0) }
    var lastHitType by remember { mutableStateOf<ObstacleType?>(null) }
    var distanceMeters by remember { mutableStateOf(0L) }
    var bestDistanceMeters by remember { mutableStateOf(recordStore.readBestDistanceMeters()) }
    var coinCount by remember { mutableIntStateOf(0) }
    var hasLiveResult by remember { mutableStateOf(false) }
    // A recreated activity can show the saved result before it needs a new track scene.
    val showSavedResultOnly = screen == GameScreen.RESULTS && runResult != null && !hasLiveResult
    val isDebugPreview = screen == GameScreen.DEBUG_RUNNER_PREVIEW || screen == GameScreen.DEBUG_COIN_DEMO
    val density = LocalDensity.current.density
    val swipeDetector = remember { SwipeDetector(density) }
    val surfaceRef = remember { SurfaceRef() }
    SideEffect { swipeDetector.density = density }

    val canResumeNow: () -> Boolean = {
        lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && hasWindowFocus
    }
    val dispatchFlow: (GameFlowEvent) -> GameScreen = { event ->
        val next = flow.onEvent(event, canResume = canResumeNow())
        if (next != screen) {
            if (next != GameScreen.PLAYING) swipeDetector.reset()
            screen = next
            savedScreenName = next.name
        }
        next
    }
    val resetRunUiState: () -> Unit = {
        swipeDetector.reset()
        feedbackDispatcher.resetRun()
        distanceMeters = 0L
        coinCount = 0
        hitCount = 0
        lastHitType = null
        runResult = null
        hasLiveResult = false
        bestDistanceMeters = recordStore.readBestDistanceMeters()
    }
    val toggleSound: () -> Unit = {
        val next = !soundEnabled
        feedbackSettingsTracker.setSoundEnabled(next)
        soundEnabled = next
    }
    val toggleVibration: () -> Unit = {
        val next = !vibrationEnabled
        feedbackSettingsTracker.setVibrationEnabled(next)
        vibrationEnabled = next
    }

    LaunchedEffect(jumpPulseTick) {
        if (jumpPulseTick == 0) return@LaunchedEffect
        jumpPulse.snapTo(1f)
        jumpPulse.animateTo(0f, animationSpec = tween(durationMillis = 180))
    }
    LaunchedEffect(pickupPulseTick) {
        if (pickupPulseTick == 0) return@LaunchedEffect
        pickupPulse.snapTo(1f)
        pickupPulse.animateTo(0f, animationSpec = tween(durationMillis = 200))
    }
    LaunchedEffect(impactFlashTick) {
        if (impactFlashTick == 0) return@LaunchedEffect
        impactFlash.snapTo(1f)
        impactFlash.animateTo(0f, animationSpec = tween(durationMillis = 280))
    }

    LaunchedEffect(screen, hasWindowFocus) {
        val canEmit = screen == GameScreen.PLAYING &&
            hasWindowFocus &&
            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        feedbackDispatcher.setSuspended(!canEmit)
        if (!hasWindowFocus && flow.screen == GameScreen.PLAYING) {
            swipeDetector.reset()
            surfaceRef.view?.setGameplayPaused(true)
            dispatchFlow(GameFlowEvent.FOCUS_LOST)
        }
    }

    DisposableEffect(lifecycle, swipeDetector, feedbackDispatcher) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    swipeDetector.reset()
                    feedbackDispatcher.setSuspended(true)
                    if (flow.screen == GameScreen.PLAYING) {
                        surfaceRef.view?.setGameplayPaused(true)
                        dispatchFlow(GameFlowEvent.LIFECYCLE_PAUSED)
                    }
                }
                Lifecycle.Event.ON_RESUME -> {
                    val canEmit = flow.screen == GameScreen.PLAYING && hasWindowFocus
                    feedbackDispatcher.setSuspended(!canEmit)
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            swipeDetector.reset()
            feedbackDispatcher.release()
        }
    }

    val selectClip: (RunnerClip) -> Unit = {
        requestedClip = it
        clipRequest++
    }
    val returnToMenu: () -> Unit = {
        resetRunUiState()
        dispatchFlow(GameFlowEvent.OPEN_MENU)
    }

    BackHandler(enabled = flow.handlesBack()) {
        val previous = flow.screen
        val next = dispatchFlow(GameFlowEvent.BACK)
        when {
            previous == GameScreen.PLAYING && next == GameScreen.PAUSED -> {
                surfaceRef.view?.setGameplayPaused(true)
            }
            next == GameScreen.START -> {
                resetRunUiState()
            }
        }
    }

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
            if (isDebugPreview && BuildConfig.DEBUG) {
                DebugPreviewHeader(
                    isCoinDemo = screen == GameScreen.DEBUG_COIN_DEMO,
                    fps = fps,
                    compact = isLandscape,
                    onToggleCoin = {
                        dispatchFlow(
                            if (screen == GameScreen.DEBUG_RUNNER_PREVIEW) {
                                GameFlowEvent.OPEN_DEBUG_COIN_DEMO
                            } else {
                                GameFlowEvent.OPEN_DEBUG_RUNNER_PREVIEW
                            },
                        )
                    },
                    onBack = { dispatchFlow(GameFlowEvent.BACK) },
                )
            }

            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (!showSavedResultOnly) {
                    AndroidView(
                        factory = { viewContext ->
                            PreviewSurfaceView(
                                viewContext, lifecycle, activeClip,
                                onFpsChanged = { fps = it },
                                onActiveClipChanged = { activeClip = it },
                                onObstacleHitChanged = { count, type ->
                                    hitCount = count
                                    lastHitType = type
                                    if (count > 0) swipeDetector.reset()
                                },
                                onDistanceChanged = { meters -> distanceMeters = meters },
                                onBestDistanceChanged = { best -> bestDistanceMeters = best },
                                onCoinCountChanged = { count ->
                                    if (count > coinCount && flow.screen == GameScreen.PLAYING) {
                                        pickupPulseTick++
                                        feedbackDispatcher.emitPickup(System.nanoTime())
                                    }
                                    coinCount = count
                                },
                                onJumpTriggered = {
                                    if (flow.screen == GameScreen.PLAYING) {
                                        jumpPulseTick++
                                        feedbackDispatcher.emitJump(System.nanoTime())
                                    }
                                },
                                onImpactTriggered = {
                                    if (flow.screen == GameScreen.PLAYING) {
                                        impactFlashTick++
                                        feedbackDispatcher.emitImpact()
                                    }
                                },
                                onRunEnded = { result ->
                                    if (flow.screen == GameScreen.PLAYING) {
                                        swipeDetector.reset()
                                        distanceMeters = BestDistanceTracker.wholeMetersOf(result.distanceMeters)
                                        bestDistanceMeters = result.bestDistanceMeters
                                        coinCount = result.coinsCollected
                                        hasLiveResult = true
                                        runResult = result
                                        dispatchFlow(GameFlowEvent.RUN_ENDED)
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
                            when (screen) {
                                GameScreen.START -> {
                                    if (BuildConfig.DEBUG) surface.setDebugCollisionBoundsEnabled(false)
                                    surface.showTrackMenu()
                                }
                                GameScreen.PLAYING -> {
                                    surface.showRun(paused = false)
                                    if (BuildConfig.DEBUG) surface.setDebugCollisionBoundsEnabled(debugBounds)
                                }
                                GameScreen.PAUSED -> {
                                    surface.showRun(paused = true)
                                    if (BuildConfig.DEBUG) surface.setDebugCollisionBoundsEnabled(debugBounds)
                                }
                                GameScreen.RESULTS -> {
                                    surface.showRun(paused = true)
                                    if (BuildConfig.DEBUG) surface.setDebugCollisionBoundsEnabled(debugBounds)
                                }
                                GameScreen.DEBUG_RUNNER_PREVIEW -> {
                                    if (BuildConfig.DEBUG) surface.setDebugCollisionBoundsEnabled(false)
                                    surface.show(
                                        PreviewModel.RIGGED_RUNNER,
                                        runnerYaw,
                                        requestedClip,
                                        clipRequest,
                                        PreviewSpeed.NORMAL,
                                    )
                                }
                                GameScreen.DEBUG_COIN_DEMO -> {
                                    if (BuildConfig.DEBUG) surface.setDebugCollisionBoundsEnabled(false)
                                    surface.show(
                                        PreviewModel.COIN,
                                        0f,
                                        RunnerClip.IDLE,
                                        0,
                                        PreviewSpeed.NORMAL,
                                    )
                                }
                            }
                        },
                    )
                }

                when (screen) {
                    GameScreen.DEBUG_RUNNER_PREVIEW -> {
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
                    GameScreen.PLAYING -> {
                        Box(
                            Modifier
                                .matchParentSize()
                                .pointerInteropFilter { event ->
                                    if (hitCount > 0 || !canResumeNow() || !flow.allowsGameplayInput) {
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
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .align(Alignment.TopCenter)
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            DistanceHudBadge(
                                distanceMeters = distanceMeters,
                                bestDistanceMeters = bestDistanceMeters,
                                pulse = jumpPulse.value,
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                CoinHudBadge(
                                    count = coinCount,
                                    pulse = pickupPulse.value,
                                )
                                PauseHudButton(
                                    onClick = {
                                        swipeDetector.reset()
                                        feedbackDispatcher.setSuspended(true)
                                        surfaceRef.view?.setGameplayPaused(true)
                                        dispatchFlow(GameFlowEvent.PAUSE)
                                    },
                                )
                            }
                        }
                    }
                    GameScreen.START -> {
                        StartMenuOverlay(
                            bestDistanceMeters = bestDistanceMeters,
                            soundEnabled = soundEnabled,
                            vibrationEnabled = vibrationEnabled,
                            compact = isLandscape,
                            showDebugPreview = BuildConfig.DEBUG,
                            onToggleSound = toggleSound,
                            onToggleVibration = toggleVibration,
                            onPlay = {
                                if (canResumeNow() && surfaceRef.view?.startNewRun() == true) {
                                    resetRunUiState()
                                    feedbackDispatcher.setSuspended(false)
                                    dispatchFlow(GameFlowEvent.PLAY)
                                }
                            },
                            onOpenDebugPreview = {
                                dispatchFlow(GameFlowEvent.OPEN_DEBUG_RUNNER_PREVIEW)
                            },
                        )
                    }
                    GameScreen.PAUSED -> {
                        PauseMenuOverlay(
                            distanceMeters = distanceMeters,
                            coinCount = coinCount,
                            soundEnabled = soundEnabled,
                            vibrationEnabled = vibrationEnabled,
                            compact = isLandscape,
                            onToggleSound = toggleSound,
                            onToggleVibration = toggleVibration,
                            onResume = {
                                if (canResumeNow()) {
                                    swipeDetector.reset()
                                    surfaceRef.view?.setGameplayPaused(false)
                                    feedbackDispatcher.setSuspended(false)
                                    dispatchFlow(GameFlowEvent.RESUME)
                                }
                            },
                            onRestart = {
                                if (canResumeNow() && surfaceRef.view?.startNewRun() == true) {
                                    resetRunUiState()
                                    feedbackDispatcher.setSuspended(false)
                                    dispatchFlow(GameFlowEvent.RESTART)
                                }
                            },
                            onMenu = returnToMenu,
                        )
                    }
                    GameScreen.RESULTS -> {
                        runResult?.let { result ->
                            Box(
                                modifier = Modifier
                                    .matchParentSize()
                                    .background(PreviewNavy.copy(alpha = if (showSavedResultOnly) 0f else 0.35f)),
                            ) {
                                val alignment = when {
                                    showSavedResultOnly -> Alignment.Center
                                    isLandscape -> Alignment.BottomEnd
                                    else -> Alignment.BottomCenter
                                }
                                RunResultPanel(
                                    result = result,
                                    modifier = Modifier.align(alignment),
                                    onRetry = {
                                        if (canResumeNow() &&
                                            (showSavedResultOnly || surfaceRef.view?.retryRun() == true)
                                        ) {
                                            resetRunUiState()
                                            feedbackDispatcher.setSuspended(false)
                                            dispatchFlow(GameFlowEvent.RETRY)
                                        }
                                    },
                                    onMenu = returnToMenu,
                                )
                            }
                        }
                    }
                    GameScreen.DEBUG_COIN_DEMO -> Unit
                }

                if (jumpPulse.value > 0f && screen == GameScreen.PLAYING) {
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .background(Accent.copy(alpha = jumpPulse.value * 0.08f)),
                    )
                }
                if (impactFlash.value > 0f && (screen == GameScreen.PLAYING || screen == GameScreen.RESULTS)) {
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .background(ImpactFlash.copy(alpha = impactFlash.value * 0.26f)),
                    )
                }
            }

            if (BuildConfig.DEBUG && screen == GameScreen.DEBUG_RUNNER_PREVIEW) {
                Text(
                    text = stringResource(R.string.drag_and_double_tap_hint),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = if (isLandscape) 4.dp else 8.dp),
                    color = SecondaryText,
                    style = MaterialTheme.typography.bodySmall,
                )
            } else if (BuildConfig.DEBUG && (screen == GameScreen.PLAYING || screen == GameScreen.PAUSED)) {
                val hitText = lastHitType?.let { type ->
                    stringResource(R.string.debug_hit_count_with_type, hitCount, stringResource(type.labelRes()))
                } ?: stringResource(R.string.debug_hit_count, hitCount)
                val fpsText = fps?.let { stringResource(R.string.fps_counter, it) }
                    ?: stringResource(R.string.fps_pending)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 16.dp, top = 4.dp, bottom = if (isLandscape) 2.dp else 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "$fpsText · $hitText",
                        modifier = Modifier.weight(1f).padding(end = 12.dp),
                        color = if (hitCount > 0) Accent else SecondaryText,
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.labelSmall,
                    )
                    OutlinedButton(
                        onClick = { debugBounds = !debugBounds },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Accent),
                    ) {
                        Text(
                            text = stringResource(
                                if (debugBounds) R.string.debug_hide_bounds else R.string.debug_show_bounds,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StartMenuOverlay(
    bestDistanceMeters: Long,
    soundEnabled: Boolean,
    vibrationEnabled: Boolean,
    compact: Boolean,
    showDebugPreview: Boolean,
    onToggleSound: () -> Unit,
    onToggleVibration: () -> Unit,
    onPlay: () -> Unit,
    onOpenDebugPreview: () -> Unit,
) {
    // Open-window vertical gradient keeps the sunlit city street & runner clearly visible in the middle.
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colorStops = arrayOf(
                        0.0f to ArcadeColors.DeepNavy.copy(alpha = 0.56f),
                        0.32f to ArcadeColors.DeepNavy.copy(alpha = 0.14f),
                        0.60f to ArcadeColors.DeepNavy.copy(alpha = 0.14f),
                        1.0f to ArcadeColors.DeepNavy.copy(alpha = 0.72f),
                    ),
                ),
            ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = if (compact) 12.dp else 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier.padding(top = if (compact) 2.dp else 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ArcadeTitleLogo(compact = compact)
                if (bestDistanceMeters > 0L) {
                    Spacer(Modifier.height(if (compact) 6.dp else 12.dp))
                    BestDistanceTrophyPill(bestDistanceMeters = bestDistanceMeters)
                }
            }

            Spacer(Modifier.height(if (compact) 8.dp else 24.dp))

            Column(
                modifier = Modifier.widthIn(max = 360.dp).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                ) {
                    GestureHintPill(
                        kind = GestureIconKind.LANES,
                        label = stringResource(R.string.gesture_pill_lanes),
                        modifier = Modifier.weight(1f),
                    )
                    GestureHintPill(
                        kind = GestureIconKind.JUMP,
                        label = stringResource(R.string.gesture_pill_jump),
                        modifier = Modifier.weight(1f),
                    )
                    GestureHintPill(
                        kind = GestureIconKind.SLIDE,
                        label = stringResource(R.string.gesture_pill_slide),
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(if (compact) 8.dp else 12.dp))
                FeedbackSettingsRow(
                    soundEnabled = soundEnabled,
                    vibrationEnabled = vibrationEnabled,
                    onToggleSound = onToggleSound,
                    onToggleVibration = onToggleVibration,
                )
                Spacer(Modifier.height(if (compact) 10.dp else 14.dp))
                ArcadeActionButton(
                    text = stringResource(R.string.play_game),
                    style = ArcadeButtonStyle.PRIMARY_PLAY,
                    onClick = onPlay,
                    modifier = Modifier.fillMaxWidth(),
                    minHeight = if (compact) 48.dp else 56.dp,
                    fontSize = if (compact) 18.sp else 20.sp,
                    leadingIcon = { PlayTriangleIcon(modifier = Modifier.size(18.dp)) },
                )
                if (showDebugPreview) {
                    Spacer(Modifier.height(2.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(
                            onClick = onOpenDebugPreview,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                            colors = ButtonDefaults.textButtonColors(
                                contentColor = ArcadeColors.TextSecondary.copy(alpha = 0.85f),
                            ),
                        ) {
                            Text(
                                text = stringResource(R.string.debug_preview_button),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PauseMenuOverlay(
    distanceMeters: Long,
    coinCount: Int,
    soundEnabled: Boolean,
    vibrationEnabled: Boolean,
    compact: Boolean,
    onToggleSound: () -> Unit,
    onToggleVibration: () -> Unit,
    onResume: () -> Unit,
    onRestart: () -> Unit,
    onMenu: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ArcadeColors.DeepNavy.copy(alpha = 0.64f)),
        contentAlignment = Alignment.Center,
    ) {
        ArcadeGlassPanel(
            modifier = Modifier
                .padding(horizontal = 24.dp, vertical = 12.dp)
                .widthIn(max = 340.dp)
                .fillMaxWidth()
                .semantics { liveRegion = LiveRegionMode.Polite },
            accentBorder = ArcadeColors.MintMain.copy(alpha = 0.68f),
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 22.dp, vertical = if (compact) 16.dp else 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ArcadeStrokedText(
                    text = stringResource(R.string.paused_title).uppercase(),
                    fillBrush = Brush.verticalGradient(listOf(Color.White, ArcadeColors.MintLight)),
                    strokeColor = ArcadeColors.DeepNavy,
                    fontSize = if (compact) 26.sp else 30.sp,
                    strokeWidthPx = 9f,
                    shadowOffset = 3.dp,
                    letterSpacing = 2.5.sp,
                    modifier = Modifier.semantics { heading() },
                )
                Spacer(Modifier.height(if (compact) 12.dp else 16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ArcadeStatTile(
                        label = stringResource(R.string.stat_distance),
                        value = stringResource(R.string.distance_hud_value, distanceMeters),
                        valueColor = ArcadeColors.TextPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    ArcadeStatTile(
                        label = stringResource(R.string.stat_coins),
                        value = coinCount.toString(),
                        valueColor = ArcadeColors.GoldLight,
                        accentColor = ArcadeColors.GoldMain.copy(alpha = 0.45f),
                        icon = { LightningCoinIcon(modifier = Modifier.size(13.dp)) },
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(if (compact) 10.dp else 14.dp))
                FeedbackSettingsRow(
                    soundEnabled = soundEnabled,
                    vibrationEnabled = vibrationEnabled,
                    onToggleSound = onToggleSound,
                    onToggleVibration = onToggleVibration,
                )
                Spacer(Modifier.height(if (compact) 12.dp else 18.dp))
                ArcadeActionButton(
                    text = stringResource(R.string.resume_game),
                    style = ArcadeButtonStyle.PRIMARY_MINT,
                    onClick = onResume,
                    modifier = Modifier.fillMaxWidth(),
                    minHeight = if (compact) 46.dp else 52.dp,
                    leadingIcon = { PlayTriangleIcon(tint = ArcadeColors.DeepNavy, modifier = Modifier.size(15.dp)) },
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ArcadeActionButton(
                        text = stringResource(R.string.restart_run),
                        style = ArcadeButtonStyle.SECONDARY_AMBER,
                        onClick = onRestart,
                        modifier = Modifier.weight(1f),
                        minHeight = 44.dp,
                        fontSize = 13.sp,
                    )
                    ArcadeActionButton(
                        text = stringResource(R.string.main_menu),
                        style = ArcadeButtonStyle.SECONDARY_SLATE,
                        onClick = onMenu,
                        modifier = Modifier.weight(1f),
                        minHeight = 44.dp,
                        fontSize = 13.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun PauseHudButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val description = stringResource(R.string.pause_game)
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale = if (pressed) 0.92f else 1f
    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .shadow(elevation = 6.dp, shape = CircleShape)
            .size(48.dp)
            .clip(CircleShape)
            .background(ArcadeColors.SlateBevel)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = 3.dp)
                .clip(CircleShape)
                .background(
                    Brush.verticalGradient(listOf(Color(0xEE1D3358), Color(0xEE0C1830))),
                )
                .border(BorderStroke(1.5.dp, ArcadeColors.MintMain.copy(alpha = 0.72f)), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            PauseBarsIcon(tint = ArcadeColors.TextPrimary, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun FeedbackSettingsRow(
    soundEnabled: Boolean,
    vibrationEnabled: Boolean,
    onToggleSound: () -> Unit,
    onToggleVibration: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ArcadeToggleChip(
            label = stringResource(if (soundEnabled) R.string.sound_on else R.string.sound_off),
            enabled = soundEnabled,
            onClick = onToggleSound,
            modifier = Modifier.weight(1f),
        )
        ArcadeToggleChip(
            label = stringResource(if (vibrationEnabled) R.string.vibration_on else R.string.vibration_off),
            enabled = vibrationEnabled,
            onClick = onToggleVibration,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun ArcadeToggleChip(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale = if (pressed) 0.95f else 1f
    val shape = RoundedCornerShape(12.dp)
    val borderColor = if (enabled) ArcadeColors.MintMain.copy(alpha = 0.78f) else ArcadeColors.HudBorder.copy(alpha = 0.45f)
    val bgTop = if (enabled) Color(0xDD143449) else Color(0xCC0D182D)
    val bgBottom = if (enabled) Color(0xDD0B2133) else Color(0xCC081020)
    val dotColor = if (enabled) ArcadeColors.MintLight else ArcadeColors.TextSecondary.copy(alpha = 0.45f)
    val textColor = if (enabled) ArcadeColors.MintLight else ArcadeColors.TextSecondary

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .sizeIn(minHeight = 40.dp)
            .clip(shape)
            .background(Brush.verticalGradient(listOf(bgTop, bgBottom)))
            .border(BorderStroke(1.2.dp, borderColor), shape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Switch,
                onClick = onClick,
            )
            .padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Text(
                text = label.uppercase(),
                color = textColor,
                fontSize = 10.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 0.7.sp,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun DistanceHudBadge(
    distanceMeters: Long,
    bestDistanceMeters: Long,
    pulse: Float = 0f,
    modifier: Modifier = Modifier,
) {
    val description = if (bestDistanceMeters > 0L) {
        stringResource(R.string.distance_hud_with_best_description, distanceMeters, bestDistanceMeters)
    } else {
        stringResource(R.string.distance_hud_description, distanceMeters)
    }
    val shape = RoundedCornerShape(16.dp)
    Surface(
        modifier = modifier
            .graphicsLayer {
                val scale = 1f + pulse * 0.08f
                scaleX = scale
                scaleY = scale
            }
            .shadow(elevation = 6.dp, shape = shape)
            .border(
                BorderStroke(
                    width = if (pulse > 0f) 2.dp else 1.5.dp,
                    color = if (pulse > 0f) ArcadeColors.MintLight else ArcadeColors.MintMain.copy(alpha = 0.58f),
                ),
                shape,
            )
            .semantics { contentDescription = description },
        color = ArcadeColors.HudBackdrop,
        shape = shape,
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) {
            Text(
                text = stringResource(R.string.distance_hud_value, distanceMeters),
                color = ArcadeColors.TextPrimary,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Black,
                fontSize = 18.sp,
            )
            if (bestDistanceMeters > 0L) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TrophyIcon(tint = ArcadeColors.GoldMain, modifier = Modifier.size(11.dp))
                    Text(
                        text = stringResource(R.string.best_distance_upper, bestDistanceMeters),
                        color = ArcadeColors.MintLight,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp,
                        letterSpacing = 0.4.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun CoinHudBadge(
    count: Int,
    pulse: Float = 0f,
    modifier: Modifier = Modifier,
) {
    val description = stringResource(R.string.coin_hud_description, count)
    val shape = RoundedCornerShape(999.dp)
    Surface(
        modifier = modifier
            .graphicsLayer {
                val scale = 1f + pulse * 0.22f
                scaleX = scale
                scaleY = scale
            }
            .shadow(elevation = 6.dp, shape = shape)
            .border(
                BorderStroke(
                    width = if (pulse > 0f) 2.dp else 1.5.dp,
                    color = if (pulse > 0f) ArcadeColors.GoldLight else ArcadeColors.GoldMain.copy(alpha = 0.80f),
                ),
                shape,
            )
            .semantics { contentDescription = description },
        color = ArcadeColors.HudBackdrop,
        shape = shape,
    ) {
        Row(
            modifier = Modifier.padding(start = 8.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            LightningCoinIcon(modifier = Modifier.size(22.dp))
            Text(
                text = count.toString(),
                color = ArcadeColors.GoldLight,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Black,
                fontSize = 18.sp,
            )
        }
    }
}

@Composable
private fun RunResultPanel(
    result: RunResult,
    modifier: Modifier = Modifier,
    onRetry: () -> Unit,
    onMenu: () -> Unit,
) {
    val accentColor = if (result.isNewBest) ArcadeColors.GoldMain else ArcadeColors.MintMain.copy(alpha = 0.65f)
    val headerBrush = if (result.isNewBest) {
        Brush.verticalGradient(listOf(ArcadeColors.GoldLight, ArcadeColors.GoldMain, ArcadeColors.OrangeMain))
    } else {
        Brush.verticalGradient(listOf(Color.White, ArcadeColors.TextSecondary))
    }
    ArcadeGlassPanel(
        modifier = modifier
            .padding(horizontal = 20.dp, vertical = 14.dp)
            .widthIn(max = 400.dp)
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        accentBorder = accentColor,
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (result.isNewBest) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(ArcadeColors.GoldMain.copy(alpha = 0.18f))
                        .border(BorderStroke(1.dp, ArcadeColors.GoldMain.copy(alpha = 0.85f)), RoundedCornerShape(999.dp))
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    TrophyIcon(tint = ArcadeColors.GoldLight, modifier = Modifier.size(13.dp))
                    Text(
                        text = stringResource(R.string.run_ended).uppercase(),
                        color = ArcadeColors.GoldLight,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 1.sp,
                    )
                }
                Spacer(Modifier.height(6.dp))
            }
            ArcadeStrokedText(
                text = if (result.isNewBest) {
                    stringResource(R.string.new_best_badge).uppercase()
                } else {
                    stringResource(R.string.run_ended).uppercase()
                },
                fillBrush = headerBrush,
                strokeColor = ArcadeColors.DeepNavy,
                fontSize = 28.sp,
                strokeWidthPx = 9f,
                shadowOffset = 3.dp,
                letterSpacing = 2.sp,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ArcadeStatTile(
                    label = stringResource(R.string.stat_distance),
                    value = stringResource(R.string.distance_hud_value, BestDistanceTracker.wholeMetersOf(result.distanceMeters)),
                    valueColor = ArcadeColors.TextPrimary,
                    modifier = Modifier.weight(1f),
                )
                ArcadeStatTile(
                    label = stringResource(R.string.stat_coins),
                    value = result.coinsCollected.toString(),
                    valueColor = ArcadeColors.GoldLight,
                    accentColor = ArcadeColors.GoldMain.copy(alpha = 0.45f),
                    icon = { LightningCoinIcon(modifier = Modifier.size(13.dp)) },
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ArcadeStatTile(
                    label = stringResource(R.string.stat_best),
                    value = stringResource(R.string.distance_hud_value, result.bestDistanceMeters),
                    valueColor = if (result.isNewBest) ArcadeColors.GoldLight else ArcadeColors.MintLight,
                    accentColor = if (result.isNewBest) ArcadeColors.GoldMain.copy(alpha = 0.85f) else ArcadeColors.TileBorder,
                    icon = {
                        TrophyIcon(
                            tint = if (result.isNewBest) ArcadeColors.GoldLight else ArcadeColors.MintLight,
                            modifier = Modifier.size(12.dp),
                        )
                    },
                    modifier = Modifier.weight(1f),
                )
                ArcadeStatTile(
                    label = stringResource(R.string.stat_obstacle),
                    value = stringResource(result.obstacleType.labelRes()),
                    valueColor = ArcadeColors.HazardCoral,
                    accentColor = ArcadeColors.HazardCoral.copy(alpha = 0.45f),
                    icon = { HazardTriangleIcon(modifier = Modifier.size(12.dp)) },
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ArcadeActionButton(
                    text = stringResource(R.string.main_menu),
                    style = ArcadeButtonStyle.SECONDARY_SLATE,
                    onClick = onMenu,
                    modifier = Modifier.weight(1f),
                    minHeight = 48.dp,
                    fontSize = 14.sp,
                )
                ArcadeActionButton(
                    text = stringResource(R.string.retry_run),
                    style = if (result.isNewBest) ArcadeButtonStyle.PRIMARY_GOLD else ArcadeButtonStyle.PRIMARY_MINT,
                    onClick = onRetry,
                    modifier = Modifier.weight(1.25f),
                    minHeight = 48.dp,
                    fontSize = 15.sp,
                    leadingIcon = {
                        PlayTriangleIcon(
                            tint = if (result.isNewBest) Color(0xFF231300) else ArcadeColors.DeepNavy,
                            modifier = Modifier.size(14.dp),
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun DebugPreviewHeader(
    isCoinDemo: Boolean,
    fps: Int?,
    compact: Boolean,
    onToggleCoin: () -> Unit,
    onBack: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = 20.dp,
                top = if (compact) 0.dp else 10.dp,
                end = 16.dp,
                bottom = if (compact) 0.dp else 6.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = stringResource(if (isCoinDemo) R.string.coin_demo else R.string.runner_preview),
                color = PreviewText,
                style = MaterialTheme.typography.headlineSmall,
            )
            Text(
                text = fps?.let { stringResource(R.string.fps_counter, it) }
                    ?: stringResource(R.string.fps_pending),
                modifier = Modifier.padding(top = 2.dp),
                color = SecondaryText,
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.labelMedium,
            )
        }
        OutlinedButton(
            onClick = onToggleCoin,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = Accent),
        ) {
            Text(stringResource(if (isCoinDemo) R.string.view_runner else R.string.coin_demo))
        }
        Spacer(Modifier.width(8.dp))
        OutlinedButton(
            onClick = onBack,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = SecondaryText),
        ) {
            Text(stringResource(R.string.back_to_menu))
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
    onJumpTriggered: () -> Unit,
    onImpactTriggered: () -> Unit,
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
        onJumpTriggered,
        onImpactTriggered,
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

    fun showTrackMenu() = renderer.showTrackMenu()

    fun showRun(paused: Boolean = false) = renderer.showRun(paused)

    fun startNewRun(): Boolean = renderer.startNewRun()

    fun setGameplayPaused(paused: Boolean) = renderer.setGameplayPaused(paused)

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

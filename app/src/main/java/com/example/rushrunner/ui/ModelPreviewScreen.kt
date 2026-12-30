package com.example.rushrunner.ui

import android.content.Context
import android.view.MotionEvent
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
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
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(PreviewNavy.copy(alpha = 0.44f)),
    ) {
        Surface(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 24.dp, vertical = 12.dp)
                .widthIn(max = 360.dp)
                .fillMaxWidth(),
            color = PreviewNavy.copy(alpha = 0.88f),
            shape = RoundedCornerShape(24.dp),
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = if (compact) 16.dp else 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = stringResource(R.string.app_name),
                    modifier = Modifier.semantics { heading() },
                    color = PreviewText,
                    fontWeight = FontWeight.Bold,
                    style = if (compact) {
                        MaterialTheme.typography.headlineSmall
                    } else {
                        MaterialTheme.typography.headlineMedium
                    },
                )
                if (bestDistanceMeters > 0L) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.best_distance_hud, bestDistanceMeters),
                        color = CoinGold,
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                Spacer(Modifier.height(if (compact) 10.dp else 16.dp))
                GestureGuideRow(stringResource(R.string.gesture_guide_lanes))
                GestureGuideRow(stringResource(R.string.gesture_guide_jump))
                GestureGuideRow(stringResource(R.string.gesture_guide_slide))
                Spacer(Modifier.height(if (compact) 10.dp else 14.dp))
                FeedbackSettingsRow(
                    soundEnabled = soundEnabled,
                    vibrationEnabled = vibrationEnabled,
                    onToggleSound = onToggleSound,
                    onToggleVibration = onToggleVibration,
                )
                Spacer(Modifier.height(if (compact) 12.dp else 18.dp))
                Button(
                    onClick = onPlay,
                    modifier = Modifier.fillMaxWidth().sizeIn(minHeight = 48.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = PreviewNavy),
                ) {
                    Text(
                        text = stringResource(R.string.play_game),
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            }
        }
        if (showDebugPreview) {
            TextButton(
                onClick = onOpenDebugPreview,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = SecondaryText),
            ) {
                Text(
                    text = stringResource(R.string.debug_preview_button),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

@Composable
private fun GestureGuideRow(text: String) {
    Text(
        text = text,
        modifier = Modifier.padding(vertical = 2.dp),
        color = SecondaryText,
        style = MaterialTheme.typography.bodySmall,
    )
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
            .background(PreviewNavy.copy(alpha = 0.58f)),
    ) {
        Surface(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 24.dp, vertical = 12.dp)
                .widthIn(max = 320.dp)
                .fillMaxWidth()
                .semantics { liveRegion = LiveRegionMode.Polite },
            color = PreviewNavy.copy(alpha = 0.94f),
            shape = RoundedCornerShape(20.dp),
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = if (compact) 16.dp else 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = stringResource(R.string.paused_title),
                    modifier = Modifier.semantics { heading() },
                    color = PreviewText,
                    style = MaterialTheme.typography.headlineSmall,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.pause_stats_summary, distanceMeters, coinCount),
                    color = CoinGold,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(if (compact) 8.dp else 12.dp))
                FeedbackSettingsRow(
                    soundEnabled = soundEnabled,
                    vibrationEnabled = vibrationEnabled,
                    onToggleSound = onToggleSound,
                    onToggleVibration = onToggleVibration,
                )
                Spacer(Modifier.height(if (compact) 10.dp else 16.dp))
                Button(
                    onClick = onResume,
                    modifier = Modifier.fillMaxWidth().sizeIn(minHeight = 48.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = PreviewNavy),
                ) {
                    Text(stringResource(R.string.resume_game))
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onRestart,
                        modifier = Modifier.weight(1f).sizeIn(minHeight = 44.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Accent),
                    ) {
                        Text(stringResource(R.string.restart_run))
                    }
                    OutlinedButton(
                        onClick = onMenu,
                        modifier = Modifier.weight(1f).sizeIn(minHeight = 44.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = SecondaryText),
                    ) {
                        Text(stringResource(R.string.main_menu))
                    }
                }
            }
        }
    }
}

@Composable
private fun PauseHudButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val description = stringResource(R.string.pause_game)
    Surface(
        onClick = onClick,
        modifier = modifier
            .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
            .semantics { contentDescription = description },
        color = PreviewNavy.copy(alpha = 0.82f),
        shape = CircleShape,
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Text(
                text = stringResource(R.string.pause_symbol),
                color = PreviewText,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleMedium,
            )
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
        OutlinedButton(
            onClick = onToggleSound,
            modifier = Modifier.weight(1f).sizeIn(minHeight = 40.dp),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            border = BorderStroke(1.dp, if (soundEnabled) Accent.copy(alpha = 0.7f) else SecondaryText.copy(alpha = 0.4f)),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = if (soundEnabled) Accent else SecondaryText),
        ) {
            Text(
                text = stringResource(if (soundEnabled) R.string.sound_on else R.string.sound_off),
                style = MaterialTheme.typography.labelSmall,
            )
        }
        OutlinedButton(
            onClick = onToggleVibration,
            modifier = Modifier.weight(1f).sizeIn(minHeight = 40.dp),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            border = BorderStroke(
                1.dp,
                if (vibrationEnabled) Accent.copy(alpha = 0.7f) else SecondaryText.copy(alpha = 0.4f),
            ),
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = if (vibrationEnabled) Accent else SecondaryText,
            ),
        ) {
            Text(
                text = stringResource(if (vibrationEnabled) R.string.vibration_on else R.string.vibration_off),
                style = MaterialTheme.typography.labelSmall,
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
    Surface(
        modifier = modifier
            .graphicsLayer {
                val scale = 1f + pulse * 0.08f
                scaleX = scale
                scaleY = scale
            }
            .semantics {
                contentDescription = description
            },
        color = PreviewNavy.copy(alpha = 0.82f),
        border = if (pulse > 0f) BorderStroke(1.dp, Accent.copy(alpha = pulse * 0.85f)) else null,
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
private fun CoinHudBadge(
    count: Int,
    pulse: Float = 0f,
    modifier: Modifier = Modifier,
) {
    val description = stringResource(R.string.coin_hud_description, count)
    Surface(
        modifier = modifier
            .graphicsLayer {
                val scale = 1f + pulse * 0.22f
                scaleX = scale
                scaleY = scale
            }
            .semantics {
                contentDescription = description
            },
        color = PreviewNavy.copy(alpha = 0.82f),
        border = if (pulse > 0f) BorderStroke(1.5.dp, CoinGold.copy(alpha = pulse)) else null,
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
private fun RunResultPanel(
    result: RunResult,
    modifier: Modifier = Modifier,
    onRetry: () -> Unit,
    onMenu: () -> Unit,
) {
    Surface(
        modifier = modifier
            .padding(horizontal = 24.dp, vertical = 16.dp)
            .widthIn(max = 380.dp)
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        color = PreviewNavy.copy(alpha = 0.94f),
        shape = RoundedCornerShape(20.dp),
    ) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp)) {
            Text(
                text = stringResource(R.string.run_ended),
                modifier = Modifier.semantics { heading() },
                color = PreviewText,
                style = MaterialTheme.typography.titleLarge,
            )
            Spacer(Modifier.height(4.dp))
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
            Spacer(Modifier.height(2.dp))
            Text(
                text = if (result.isNewBest) {
                    stringResource(R.string.run_result_new_best, result.bestDistanceMeters)
                } else {
                    stringResource(R.string.run_result_best, result.bestDistanceMeters)
                },
                color = if (result.isNewBest) CoinGold else Accent,
                style = MaterialTheme.typography.labelLarge,
            )
            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onMenu,
                    modifier = Modifier.weight(1f).sizeIn(minHeight = 46.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = SecondaryText),
                ) {
                    Text(stringResource(R.string.main_menu))
                }
                Button(
                    onClick = onRetry,
                    modifier = Modifier.weight(1f).sizeIn(minHeight = 46.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = PreviewNavy),
                ) {
                    Text(stringResource(R.string.retry_run))
                }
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

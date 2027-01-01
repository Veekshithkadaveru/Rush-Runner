package com.example.rushrunner.rendering

import android.opengl.Matrix
import android.view.Choreographer
import android.view.Surface
import android.view.SurfaceView
import androidx.annotation.MainThread
import com.example.rushrunner.BuildConfig
import com.example.rushrunner.gameplay.Aabb
import com.example.rushrunner.gameplay.BestDistanceTracker
import com.example.rushrunner.gameplay.LaneDirection
import com.example.rushrunner.gameplay.ObstacleType
import com.example.rushrunner.gameplay.RunResult
import com.example.rushrunner.gameplay.TrackRun
import com.example.rushrunner.storage.SharedPreferencesDistanceRecordStore
import com.google.android.filament.Box
import com.google.android.filament.Camera
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.IndirectLight
import com.google.android.filament.LightManager
import com.google.android.filament.Skybox
import com.google.android.filament.SwapChain
import com.google.android.filament.Texture
import com.google.android.filament.View
import com.google.android.filament.Viewport
import com.google.android.filament.android.DisplayHelper
import com.google.android.filament.android.UiHelper
import com.google.android.filament.gltfio.Animator
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.ResourceLoader
import com.google.android.filament.gltfio.UbershaderProvider
import com.google.android.filament.utils.KTX1Loader
import com.google.android.filament.utils.Utils
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tan

internal enum class PreviewModel(val assetPath: String, val isRunner: Boolean) {
    RIGGED_RUNNER("models/runner_animated.glb", isRunner = true),
    STATIC_RUNNER("models/runner.glb", isRunner = true),
    COIN("models/coin.glb", isRunner = false),
}

@MainThread
internal class ModelPreviewRenderer(
    surfaceView: SurfaceView,
    private val initialRunnerClip: RunnerClip?,
    private val onFpsChanged: (Int?) -> Unit,
    private val onActiveClipChanged: (RunnerClip?) -> Unit,
    private val onObstacleHitChanged: (Int, ObstacleType?) -> Unit = { _, _ -> },
    private val onDistanceChanged: (Long) -> Unit = {},
    private val onBestDistanceChanged: (Long) -> Unit = {},
    private val onCoinCountChanged: (Int) -> Unit = {},
    private val onRunEnded: (RunResult) -> Unit = {},
) : AutoCloseable {
    private val choreographer = Choreographer.getInstance()
    private val engine = Engine.create()
    private val entities = EntityManager.get()
    private val renderer = engine.createRenderer()
    private val scene = engine.createScene()
    private val cameraEntity = entities.create()
    private val camera = engine.createCamera(cameraEntity)
    private val view = engine.createView()
    private val transforms = engine.transformManager
    private val runnerPivot = entities.create().also { transforms.create(it) }
    private val runnerMatrix = FloatArray(16)
    private val runnerLeanMatrix = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    private val shadowMatrix = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    private val assets = surfaceView.context.assets
    private val materials = UbershaderProvider(engine)
    private val assetLoader = AssetLoader(engine, materials, entities)
    private val resourceLoader = ResourceLoader(engine)
    private val displayHelper = DisplayHelper(surfaceView.context)
    private val uiHelper = UiHelper(UiHelper.ContextErrorPolicy.DONT_CHECK)
    private val trackRun = TrackRun(
        recordStore = SharedPreferencesDistanceRecordStore(surfaceView.context),
    )
    private val runnerBounds = Aabb()
    private val trackFog = View.FogOptions().apply {
        distance = 33f
        // All pooled scenery fits inside this distance. The sky has its own haze.
        cutOffDistance = 250f
        density = 0.038f
        heightFalloff = 0f
        color = floatArrayOf(0.27f, 0.43f, 0.55f)
    }

    private var swapChain: SwapChain? = null
    private val loadedAssets = mutableListOf<FilamentAsset>()
    private val models = mutableMapOf<PreviewModel, LoadedModel>()
    private var runnerShadow: FilamentAsset? = null
    private var riggedRunnerRoot = 0
    private var visibleModel: LoadedModel? = null
    private var previewModel: PreviewModel? = null
    private var trackRoad: TrackRoad? = null
    private var trackCity: TrackCity? = null
    private var trackObstacles: TrackObstacles? = null
    private var trackCoins: TrackCoins? = null
    private var collisionDebugOverlay: CollisionDebugOverlay? = null
    private var trackAnimation: RunnerPosePlayer? = null
    private var showingTrack = false
    private var showingMenuAtStart = false
    private var gameplayPaused = false
    private var renderStaticFrameOnce = false
    private var trackTransformsDirty = false
    private var resultReady = false
    private var debugBoundsEnabled = false
    private var reportedHit: ObstacleType? = null
    private var reportedDistanceMeters = -1L
    private var reportedBestDistanceMeters = -1L
    private var reportedCoinCount = 0
    private var selectedClipRequest = -1
    private var reportedActiveClip = initialRunnerClip
    private var appliedYaw = Float.NaN
    private var appliedX = Float.NaN
    private var appliedZ = Float.NaN
    private var appliedBankDeg = Float.NaN
    private var appliedTurnDeg = Float.NaN
    private var appliedHeight = Float.NaN
    private var cameraX = 0f
    private var appliedCameraX = Float.NaN
    private var appliedImpactNanos = -1L
    private var previewSkybox: Skybox? = null
    private var trackSkybox: Skybox? = null
    private var trackSkyTexture: Texture? = null
    private var ambientLight: IndirectLight? = null
    private val previewLights = mutableListOf<Int>()
    private var citySun = 0

    private var active = false
    private var closed = false
    private var viewportAspect = 0.0
    private var framePosted = false
    private val frameCallback = Choreographer.FrameCallback(::renderFrame)
    private var lastFrameNanos = 0L
    private var fpsSampleStartNanos = 0L
    private var submittedFrames = 0

    private val currentRunnerAnimation: RunnerPosePlayer?
        get() = if (showingTrack) trackAnimation else visibleModel?.runnerAnimation

    init {
        try {
            view.scene = scene
            view.camera = camera
            view.antiAliasing = View.AntiAliasing.FXAA
            view.setShadowingEnabled(false)
            camera.setExposure(8.0f, 1.0f / 125.0f, 100.0f)
            lightScene()
            uiHelper.renderCallback = object : UiHelper.RendererCallback {
                override fun onNativeWindowChanged(surface: Surface) {
                    releaseSurface()
                    swapChain = engine.createSwapChain(surface, uiHelper.swapChainFlags)
                    surfaceView.display?.let { displayHelper.attach(renderer, it) }
                }

                override fun onResized(width: Int, height: Int) {
                    if (width <= 0 || height <= 0) {
                        viewportAspect = 0.0
                        stopFrames()
                        return
                    }

                    // Drain pending work before rendering into the resized surface.
                    engine.flushAndWait()
                    view.viewport = Viewport(0, 0, width, height)
                    viewportAspect = width.toDouble() / height
                    fitCamera()
                    if (showingTrack && (gameplayPaused || resultReady)) {
                        renderStaticFrameOnce = true
                    }
                    postFrame()
                }

                override fun onDetachedFromSurface() = releaseSurface()
            }
            uiHelper.attachTo(surfaceView)
        } catch (exception: Exception) {
            close()
            throw exception
        }
    }

    fun show(model: PreviewModel, yaw: Float, clip: RunnerClip, clipRequest: Int, speed: PreviewSpeed) {
        if (closed) return
        val newPreviewModel = previewModel != model
        val sceneChanged = showingTrack || newPreviewModel
        if (sceneChanged) {
            val next = showModel(model)
            if (showingTrack) {
                showingMenuAtStart = false
                gameplayPaused = false
                renderStaticFrameOnce = false
                collisionDebugOverlay?.hide()
                trackCoins?.hide()
                trackObstacles?.hide()
                trackCity?.hide()
                trackRoad?.hide()
                setTrackEnvironment(false)
                reportObstacleHit(null)
                reportCoinCount(0)
            }
            if (newPreviewModel) {
                val startClip = if (previewModel == null) initialRunnerClip ?: RunnerClip.IDLE else RunnerClip.IDLE
                next.runnerAnimation?.reset(startClip, paused = !active)
                next.coinAnimation?.reset()
                selectedClipRequest = clipRequest
                previewModel = model
            }
        }
        visibleModel?.runnerAnimation?.playback?.let { playback ->
            playback.paused = !active
            playback.speed = speed
            if (selectedClipRequest != clipRequest) {
                playback.select(clip)
                selectedClipRequest = clipRequest
            }
        }
        if (model.isRunner) positionRunner(yaw)
        if (sceneChanged) restartFrames()
    }

    fun showTrackMenu() {
        if (closed) return
        val enteredTrack = !showingTrack
        ensureTrackScene()
        if (!enteredTrack && showingMenuAtStart) return
        showingMenuAtStart = true
        gameplayPaused = true
        resetRun(startClip = RunnerClip.IDLE, paused = true)
        renderStaticFrameOnce = true
        postFrame()
    }

    fun showRun(paused: Boolean = false) {
        if (closed) return
        if (showingTrack) {
            showingMenuAtStart = false
            setGameplayPaused(paused)
            return
        }
        showingMenuAtStart = false
        ensureTrackScene()
        gameplayPaused = paused
        resetRun(startClip = if (paused) RunnerClip.IDLE else RunnerClip.RUN, paused = paused)
        if (paused) {
            renderStaticFrameOnce = true
            postFrame()
        }
    }

    private fun ensureTrackScene() {
        if (showingTrack) return
        val road = trackRoad ?: TrackRoad(engine, scene, assets, assetLoader, resourceLoader).also {
            trackRoad = it
        }
        val city = trackCity ?: TrackCity(engine, scene, assets, assetLoader, resourceLoader).also {
            trackCity = it
        }
        val obstacles = trackObstacles ?: TrackObstacles(
            engine, scene, assets, assetLoader, resourceLoader, trackRun::poolSize,
        ).also {
            trackObstacles = it
        }
        val coins = trackCoins ?: TrackCoins(
            engine, scene, assets, assetLoader, resourceLoader, trackRun.coinPoolSize(),
        ).also {
            trackCoins = it
        }
        showModel(PreviewModel.RIGGED_RUNNER)
        setTrackEnvironment(true)
        road.show()
        city.show()
        obstacles.show()
        coins.show()
    }

    fun startNewRun(): Boolean {
        if (closed || !showingTrack || !active) return false
        showingMenuAtStart = false
        gameplayPaused = false
        renderStaticFrameOnce = false
        resetRun(startClip = RunnerClip.RUN, paused = false)
        return true
    }

    fun setGameplayPaused(paused: Boolean) {
        if (closed || !showingTrack) return
        if (gameplayPaused == paused) return
        gameplayPaused = paused
        if (paused) {
            trackAnimation?.playback?.paused = true
            stopFrames()
            renderStaticFrameOnce = true
            postFrame()
        } else if (!resultReady) {
            renderStaticFrameOnce = false
            resetFrameClocks()
            trackAnimation?.playback?.paused = !active
            postFrame()
        }
    }

    fun retryRun(): Boolean {
        if (!resultReady) return false
        return startNewRun()
    }

    private fun resetRun(startClip: RunnerClip = RunnerClip.RUN, paused: Boolean = !active) {
        trackRun.reset()
        trackCoins?.reset()
        resultReady = false
        reportObstacleHit(null)
        reportDistance(0L)
        reportBestDistance(trackRun.bestDistanceMeters)
        reportCoinCount(0)
        cameraX = 0f
        appliedCameraX = Float.NaN
        if (debugBoundsEnabled) {
            ensureCollisionDebugOverlay()
        }
        updateTrackTransforms()
        if (debugBoundsEnabled) collisionDebugOverlay?.show()
        trackAnimation?.reset(startClip, paused = paused || !active)
        if (paused) {
            stopFrames()
        } else {
            restartFrames()
        }
    }

    fun setDebugCollisionBoundsEnabled(enabled: Boolean) {
        if (closed) return
        val effective = BuildConfig.DEBUG && enabled
        if (debugBoundsEnabled == effective) return
        debugBoundsEnabled = effective
        if (effective && showingTrack) {
            val overlay = ensureCollisionDebugOverlay()
            updateDebugOverlay()
            overlay.show()
        } else {
            collisionDebugOverlay?.hide()
        }
        if (showingTrack) postFrame()
    }

    fun requestLaneMove(direction: LaneDirection): Boolean {
        if (closed || !showingTrack || !active || gameplayPaused || resultReady) return false
        return trackRun.requestLaneMove(direction)
    }

    fun requestJump(): Boolean {
        if (closed || !showingTrack || !active || gameplayPaused || resultReady) return false
        return trackRun.requestJump()
    }

    fun requestSlide(): Boolean {
        if (closed || !showingTrack || !active || gameplayPaused || resultReady) return false
        return trackRun.requestSlide()
    }

    fun resume() {
        if (closed) return
        active = true
        if (showingTrack && (gameplayPaused || resultReady)) {
            renderStaticFrameOnce = true
        } else {
            currentRunnerAnimation?.playback?.paused = false
        }
        postFrame()
    }

    fun pause() {
        active = false
        currentRunnerAnimation?.playback?.paused = true
        stopFrames()
    }

    override fun close() {
        if (closed) return
        closed = true
        pause()
        uiHelper.detach()
        uiHelper.renderCallback = null
        releaseSurface()

        visibleModel?.let { scene.removeEntities(it.entities) }
        collisionDebugOverlay?.close()
        trackCoins?.close()
        trackObstacles?.close()
        trackCity?.close()
        trackRoad?.close()
        loadedAssets.forEach(assetLoader::destroyAsset)
        engine.destroyEntity(runnerPivot)
        entities.destroy(runnerPivot)
        resourceLoader.destroy()
        assetLoader.destroy()
        materials.destroyMaterials()
        materials.destroy()

        scene.skybox = null
        scene.indirectLight = null
        previewSkybox?.let(engine::destroySkybox)
        trackSkybox?.let(engine::destroySkybox)
        trackSkyTexture?.let(engine::destroyTexture)
        ambientLight?.let(engine::destroyIndirectLight)
        previewLights.forEach(::destroyLight)
        if (citySun != 0) destroyLight(citySun)
        engine.destroyRenderer(renderer)
        engine.destroyView(view)
        engine.destroyScene(scene)
        engine.destroyCameraComponent(cameraEntity)
        entities.destroy(cameraEntity)
        engine.destroy()
    }

    private fun lightScene() {
        previewSkybox = Skybox.Builder().color(PREVIEW_SKY_RED, PREVIEW_SKY_GREEN, PREVIEW_SKY_BLUE, 1f).build(engine)
        scene.skybox = previewSkybox
        ambientLight = IndirectLight.Builder()
            .irradiance(1, floatArrayOf(1.0f, 0.96f, 0.9f))
            .intensity(PREVIEW_AMBIENT_INTENSITY)
            .build(engine)
        scene.indirectLight = ambientLight

        // A warm key, a softer front fill, and a backlight to catch the milled edge.
        addPreviewLight(
            LightManager.Builder(LightManager.Type.DIRECTIONAL)
                .direction(0.42f, -0.58f, -1.0f)
                .color(1.0f, 0.93f, 0.79f)
                .intensity(32_000.0f),
        )
        addPreviewLight(
            LightManager.Builder(LightManager.Type.POINT)
                .position(2.0f, -0.6f, 2.0f)
                .falloff(7.0f)
                .color(0.86f, 0.93f, 1.0f)
                .intensityCandela(34_000.0f),
        )
        addPreviewLight(
            LightManager.Builder(LightManager.Type.POINT)
                .position(-2.0f, 1.6f, -2.0f)
                .falloff(7.0f)
                .color(1.0f, 0.85f, 0.64f)
                .intensityCandela(58_000.0f),
        )

        citySun = entities.create()
        val cityShadows = LightManager.ShadowOptions().apply {
            mapSize = 1024
            shadowFar = 42f
            stable = true
        }
        LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .direction(0.28f, -0.85f, -0.53f)
            .color(1.0f, 0.97f, 0.90f)
            .intensity(28_000.0f)
            .castShadows(true)
            .shadowOptions(cityShadows)
            .build(engine, citySun)
    }

    private fun loadTrackSkybox(): Skybox {
        trackSkybox?.let { return it }
        val bytes = assets.open("models/city/daylight.ktx").use { it.readBytes() }
        val buffer = ByteBuffer.allocateDirect(bytes.size)
        buffer.put(bytes)
        buffer.flip()
        val texture = KTX1Loader.createTexture(engine, buffer)
        trackSkyTexture = texture
        return Skybox.Builder().environment(texture).build(engine).also { trackSkybox = it }
    }

    private fun addPreviewLight(builder: LightManager.Builder) {
        val light = entities.create()
        previewLights.add(light)
        builder.build(engine, light)
        scene.addEntity(light)
    }

    private fun destroyLight(light: Int) {
        scene.removeEntity(light)
        engine.destroyEntity(light)
        entities.destroy(light)
    }

    private fun loadAsset(path: String): FilamentAsset {
        val buffer = assets.open(path).use {
            ByteBuffer.wrap(it.readBytes())
        }
        val asset = checkNotNull(assetLoader.createAsset(buffer)) { "Could not load $path" }
        loadedAssets.add(asset)
        resourceLoader.loadResources(asset)
        // The runner has an authored ground shadow shared by inspection and gameplay.
        val renderables = engine.renderableManager
        for (entity in asset.renderableEntities) {
            renderables.setCastShadows(renderables.getInstance(entity), false)
        }
        return asset
    }

    private fun showModel(model: PreviewModel): LoadedModel {
        val previous = visibleModel
        if (previous?.kind == model) return previous
        val next = models.getOrPut(model) { loadModel(model) }
        previous?.let { scene.removeEntities(it.entities) }
        scene.addEntities(next.entities)
        visibleModel = next
        return next
    }

    private fun loadModel(model: PreviewModel): LoadedModel {
        val asset = loadAsset(model.assetPath)
        val instance = asset.instance
        val animator = instance.animator
        val coinAnimation = if (model == PreviewModel.COIN && animator.animationCount > 0) {
            val duration = animationDurationNanos(animator.getAnimationDuration(0))
            if (duration > 0) CoinAnimation(animator, duration) else null
        } else {
            null
        }
        val runnerAnimation = if (model == PreviewModel.RIGGED_RUNNER && instance.skinCount > 0) {
            riggedRunnerRoot = asset.root
            val pelvis = transforms.getInstance(asset.getFirstEntityByName("pelvis"))
            // Keep both playheads while sharing the same rig, skin and native animator.
            trackAnimation = RunnerPosePlayer(animator, transforms, pelvis, defaultClip = RunnerClip.RUN)
            RunnerPosePlayer(animator, transforms, pelvis)
        } else {
            null
        }
        val bounds = asset.boundingBox
        val modelEntities = if (model.isRunner) {
            transforms.setParent(transforms.getInstance(asset.root), transforms.getInstance(runnerPivot))
            asset.entities + loadRunnerShadow().entities
        } else {
            asset.entities
        }
        asset.releaseSourceData()
        return LoadedModel(model, modelEntities, bounds, coinAnimation, runnerAnimation)
    }

    private fun loadRunnerShadow(): FilamentAsset = runnerShadow ?: loadAsset("models/runner_shadow.glb").also {
        transforms.setParent(transforms.getInstance(it.root), transforms.getInstance(runnerPivot))
        it.releaseSourceData()
        runnerShadow = it
    }

    private fun setTrackEnvironment(enabled: Boolean) {
        showingTrack = enabled
        scene.skybox = if (enabled) loadTrackSkybox() else previewSkybox
        if (enabled) {
            previewLights.forEach(scene::removeEntity)
            scene.addEntity(citySun)
        } else {
            scene.removeEntity(citySun)
            previewLights.forEach(scene::addEntity)
        }
        ambientLight?.intensity = if (enabled) CITY_AMBIENT_INTENSITY else PREVIEW_AMBIENT_INTENSITY
        view.setShadowingEnabled(enabled)
        trackFog.enabled = enabled
        view.fogOptions = trackFog

        val shadow = runnerShadow ?: return
        // The preview shadow is authored just below the soles. Lift it clear of the asphalt.
        shadowMatrix[13] = if (enabled) RUN_SHADOW_LIFT - RUN_SOLE_LIFT else 0f
        transforms.setTransform(transforms.getInstance(shadow.root), shadowMatrix)
    }

    private fun positionRunner(yaw: Float) {
        val laneMovement = trackRun.laneMovement
        val runnerMovement = trackRun.runnerMovement
        val impact = trackRun.impact.takeIf { showingTrack }
        // This lift clears the small sole dip between the Run clip's baked contact poses.
        val x = if (showingTrack) laneMovement.currentX else 0f
        val lift = if (showingTrack) RUN_SOLE_LIFT else 0f
        val z = impact?.let(::impactRecoil) ?: 0f
        if (appliedYaw != yaw || appliedX != x || appliedZ != z || runnerMatrix[13] != lift) {
            Matrix.setRotateM(runnerMatrix, 0, yaw, 0f, 1f, 0f)
            runnerMatrix[12] = x
            runnerMatrix[13] = lift
            runnerMatrix[14] = z
            transforms.setTransform(transforms.getInstance(runnerPivot), runnerMatrix)
            appliedYaw = yaw
            appliedX = x
            appliedZ = z
        }

        // Height and lean affect the runner mesh. The shadow follows X on the ground.
        // Keep the low pose on the road while sliding and restore lane lean as the runner rises.
        val bankFade = 1f - impactEase(impact?.elapsedNanos ?: 0L, 120_000_000L)
        val bankFactor = if (showingTrack) {
            laneMovement.bankFactor * runnerMovement.slideRecoveryProgress * bankFade
        } else {
            0f
        }
        val bankDeg = bankFactor * MAX_LANE_BANK_DEGREES
        val turnDeg = -bankFactor * MAX_LANE_TURN_DEGREES
        val height = if (showingTrack) trackRun.runnerHeightMeters else 0f
        if (riggedRunnerRoot != 0 && (appliedBankDeg != bankDeg || appliedTurnDeg != turnDeg || appliedHeight != height)) {
            Matrix.setIdentityM(runnerLeanMatrix, 0)
            runnerLeanMatrix[13] = height
            if (bankDeg != 0f || turnDeg != 0f) {
                val bankRad = Math.toRadians(bankDeg.toDouble())
                runnerLeanMatrix[13] += (abs(sin(bankRad)) * BANK_SOLE_CLEARANCE_METERS).toFloat()
                Matrix.rotateM(runnerLeanMatrix, 0, turnDeg, 0f, 1f, 0f)
                Matrix.rotateM(runnerLeanMatrix, 0, bankDeg, 0f, 0f, 1f)
            }
            transforms.setTransform(transforms.getInstance(riggedRunnerRoot), runnerLeanMatrix)
            appliedBankDeg = bankDeg
            appliedTurnDeg = turnDeg
            appliedHeight = height
        }
    }

    private fun updateChaseCamera() {
        if (!showingTrack) return
        val impact = trackRun.impact
        val impactNanos = impact?.elapsedNanos ?: 0L
        if (appliedCameraX == cameraX && appliedImpactNanos == impactNanos) return
        val kick = impactCameraKick(impactNanos)
        val pushIn = impactEase(impactNanos, 420_000_000L)
        val landingKick = if (impact?.wasAirborne == true) impactCameraKick(impact.groundedNanos) else 0.0
        val orbit = impactEase(impactNanos - 80_000_000L, 420_000_000L)
        val hurdle = impact?.obstacle?.type == ObstacleType.HURDLE
        // Favor the side of the fall and make room when the runner is knocked toward the camera.
        val side = if (trackAnimation?.playback?.activeClip == RunnerClip.HURDLE_HIT_LEFT) -1.0 else 1.0
        val offsetX = side * (if (hurdle) 1.55 else 0.90) * orbit
        val recoil = impact?.let(::impactRecoil) ?: 0f
        val crashFollow = if (hurdle) 0f else 0.55f * orbit
        val eyeX = cameraX.toDouble() + (trackRun.laneMovement.currentX - cameraX) * crashFollow
        val eyeZ = 4.6 - 0.44 * pushIn - 0.45 * orbit + 0.12 * kick + 0.65 * recoil
        val aimZ = -6.0 + 1.4 * pushIn
        val aimY = 1.55 - 0.25 * pushIn - 1.15 * crashFollow
        camera.lookAt(
            eyeX + offsetX + 0.07 * kick,
            2.75 - 0.24 * pushIn - 0.22 * orbit + 0.035 * kick - 0.10 * landingKick,
            eyeZ,
            eyeX + offsetX * aimZ / eyeZ, aimY, aimZ, 0.0, 1.0, 0.0,
        )
        appliedCameraX = cameraX
        appliedImpactNanos = impactNanos
    }

    private fun restartFrames() {
        fitCamera()
        stopFrames()
        postFrame()
    }

    private fun fitCamera() {
        val model = visibleModel ?: return
        val aspect = viewportAspect
        if (aspect <= 0.0) return

        if (showingTrack) {
            appliedCameraX = Float.NaN
            updateChaseCamera()
            // Portrait needs a minimum width for the outside lanes. Landscape keeps headroom.
            val halfHeight = maxOf(CHASE_HALF_HEIGHT, CHASE_HALF_WIDTH / aspect)
            val verticalFov = Math.toDegrees(2.0 * atan(halfHeight))
            camera.setProjection(verticalFov, aspect, 0.1, 200.0, Camera.Fov.VERTICAL)
            return
        }

        if (model.kind == PreviewModel.COIN) {
            camera.lookAt(0.0, 0.24, 4.2, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0)
            val fovAxis = if (aspect < 1.0) Camera.Fov.HORIZONTAL else Camera.Fov.VERTICAL
            camera.setProjection(52.0, aspect, 0.1, 20.0, fovAxis)
            return
        }

        val (centerX, centerY, centerZ) = model.bounds.center
        val (halfX, halfY, halfZ) = model.bounds.halfExtent
        val restRadius = hypot((halfX + abs(centerX)).toDouble(), (halfZ + abs(centerZ)).toDouble())
        val elevation = Math.toRadians(RUNNER_CAMERA_ELEVATION)
        val cosElevation = cos(elevation)
        val sinElevation = sin(elevation)
        val restCenter = centerY * cosElevation
        val restHalfHeight = halfY * cosElevation + restRadius * sinElevation
        val restBottom = restCenter - restHalfHeight
        val restTop = restCenter + restHalfHeight

        // Fit the full animation sweep once so playback and inspection share a fixed scale.
        val rigged = model.kind == PreviewModel.RIGGED_RUNNER
        val turnRadius = if (rigged) maxOf(restRadius, ANIMATED_RUNNER_RADIUS) else restRadius
        val bottom = if (rigged) minOf(restBottom, ANIMATED_RUNNER_PROJECTED_BOTTOM) else restBottom
        val top = if (rigged) maxOf(restTop, ANIMATED_RUNNER_PROJECTED_TOP) else restTop
        val margin = if (rigged) 1.10 else 1.18
        val halfHeight = maxOf((top - bottom) * 0.5, turnRadius / aspect) * margin
        val halfWidth = halfHeight * aspect
        val targetY = (top + bottom) * 0.5 / cosElevation
        camera.lookAt(
            0.0, targetY + 4.0 * sinElevation, 4.0 * cosElevation,
            0.0, targetY, 0.0, 0.0, 1.0, 0.0,
        )
        camera.setProjection(Camera.Projection.ORTHO, -halfWidth, halfWidth, -halfHeight, halfHeight, 0.1, 20.0)
    }

    private fun postFrame() {
        if (!active || swapChain == null || viewportAspect <= 0.0 || visibleModel == null || framePosted) return
        if (showingTrack && gameplayPaused && !renderStaticFrameOnce) return
        framePosted = true
        choreographer.postFrameCallback(frameCallback)
    }

    private fun renderFrame(frameTimeNanos: Long) {
        framePosted = false
        val surface = swapChain ?: return
        val model = visibleModel ?: return
        if (!active || viewportAspect <= 0.0) return
        val staticOnly = showingTrack && gameplayPaused
        if (staticOnly) {
            renderStaticFrameOnce = false
        } else {
            postFrame()
        }
        if (!uiHelper.isReadyToRender) {
            resetFrameClocks()
            return
        }

        val runner = currentRunnerAnimation
        if (staticOnly) {
            val submitted = renderer.beginFrame(surface, frameTimeNanos)
            if (submitted) {
                if (trackTransformsDirty) updateTrackTransforms()
                runner?.apply()
                renderer.render(view)
                renderer.endFrame()
            }
            return
        }

        val elapsedNanos = if (lastFrameNanos == 0L) 0L else frameTimeNanos - lastFrameNanos
        lastFrameNanos = frameTimeNanos
        val impactComplete = if (showingTrack) {
            advanceTrackFrame(frameTimeNanos, elapsedNanos)
        } else {
            runner?.playback?.advance(elapsedNanos)
            false
        }
        model.coinAnimation?.advance(elapsedNanos)

        val submitted = renderer.beginFrame(surface, frameTimeNanos)
        if (submitted) {
            if (showingTrack) {
                if (trackTransformsDirty) updateTrackTransforms()
                else if (trackRun.impact != null) updateRunnerAndObstacles()
            }
            runner?.apply()
            model.coinAnimation?.apply()
            renderer.render(view)
            renderer.endFrame()
        }
        if (!showingTrack) {
            val clip = runner?.playback?.activeClip
            if (reportedActiveClip != clip) {
                reportedActiveClip = clip
                onActiveClipChanged(clip)
            }
        }
        updateFps(frameTimeNanos, submitted)
        if (impactComplete && submitted) {
            stopFrames()
            if (!resultReady) {
                resultReady = true
                onRunEnded(checkNotNull(trackRun.result))
            }
        }
    }

    private fun advanceTrackFrame(frameTimeNanos: Long, elapsedNanos: Long): Boolean {
        val playback = trackAnimation?.playback
        val impact = trackRun.impact
        if (impact != null) {
            if (!resultReady) impact.advance(elapsedNanos)
            return playback?.advanceTrackHit(impact) ?: impact.hasLanded
        }

        val trackStep = trackRun.advanceFrame(frameTimeNanos)
        trackCoins?.advance(trackStep)
        val runnerMovement = trackRun.runnerMovement
        playback?.advanceTrack(
            runnerMovement.poseStepNanos,
            runnerMovement.flightProgress,
            trackRun.movementTransition,
            runnerMovement.activeSlideElapsedNanos,
        )
        if (trackStep > 0L) {
            val targetCameraX = trackRun.laneMovement.currentX * CAMERA_FOLLOW_FACTOR
            val alpha = 1.0 - exp(-CAMERA_FOLLOW_RATE * trackStep / NANOS_PER_SECOND)
            cameraX += ((targetCameraX - cameraX) * alpha).toFloat()
        }
        reportDistance(trackRun.wholeDistanceMeters)
        reportCoinCount(trackRun.coinCount)
        trackTransformsDirty = true

        val result = trackRun.result ?: return false
        reportDistance(BestDistanceTracker.wholeMetersOf(result.distanceMeters))
        reportBestDistance(result.bestDistanceMeters)
        reportCoinCount(result.coinsCollected)
        reportObstacleHit(result.obstacleType)
        playback?.startTrackHit(checkNotNull(trackRun.impact))
        return false
    }

    private fun updateTrackTransforms() {
        trackRoad?.update(trackRun.track)
        trackCity?.update(trackRun.track)
        trackCoins?.update(trackRun.coins)
        updateRunnerAndObstacles()
        trackTransformsDirty = false
    }

    private fun updateRunnerAndObstacles() {
        trackObstacles?.update(trackRun.obstacles, trackRun.impact)
        if (debugBoundsEnabled) updateDebugOverlay()
        positionRunner(180f)
        updateChaseCamera()
    }

    private fun ensureCollisionDebugOverlay(): CollisionDebugOverlay =
        collisionDebugOverlay ?: CollisionDebugOverlay(
            engine, scene, materials, trackRun.obstacles.size,
        ).also {
            collisionDebugOverlay = it
        }

    private fun updateDebugOverlay() {
        val overlay = collisionDebugOverlay ?: return
        trackRun.writeRunnerBounds(runnerBounds)
        overlay.update(runnerBounds, trackRun.result != null, trackRun.obstacles)
    }

    private fun reportObstacleHit(type: ObstacleType?) {
        if (reportedHit == type) return
        reportedHit = type
        onObstacleHitChanged(if (type == null) 0 else 1, type)
    }

    private fun reportCoinCount(count: Int) {
        if (reportedCoinCount == count) return
        reportedCoinCount = count
        onCoinCountChanged(count)
    }

    private fun reportDistance(wholeMeters: Long) {
        if (reportedDistanceMeters == wholeMeters) return
        reportedDistanceMeters = wholeMeters
        onDistanceChanged(wholeMeters)
    }

    private fun reportBestDistance(wholeMeters: Long) {
        if (reportedBestDistanceMeters == wholeMeters) return
        reportedBestDistanceMeters = wholeMeters
        onBestDistanceChanged(wholeMeters)
    }

    private fun updateFps(frameTimeNanos: Long, submitted: Boolean) {
        if (fpsSampleStartNanos == 0L) {
            if (submitted) fpsSampleStartNanos = frameTimeNanos
            return
        }
        if (submitted) submittedFrames++
        val elapsedNanos = frameTimeNanos - fpsSampleStartNanos
        if (elapsedNanos >= FPS_SAMPLE_NANOS) {
            onFpsChanged((submittedFrames * NANOS_PER_SECOND / elapsedNanos).roundToInt())
            fpsSampleStartNanos = frameTimeNanos
            submittedFrames = 0
        }
    }

    private fun releaseSurface() {
        viewportAspect = 0.0
        stopFrames()
        displayHelper.detach()
        swapChain?.let {
            engine.destroySwapChain(it)
            // Android can release the native Surface as soon as this callback returns.
            engine.flushAndWait()
            swapChain = null
        }
    }

    private fun stopFrames() {
        choreographer.removeFrameCallback(frameCallback)
        framePosted = false
        resetFrameClocks()
        if (fpsSampleStartNanos != 0L) onFpsChanged(null)
        fpsSampleStartNanos = 0L
        submittedFrames = 0
    }

    private fun resetFrameClocks() {
        lastFrameNanos = 0L
        trackRun.resetFrameClock()
    }

    private class LoadedModel(
        val kind: PreviewModel,
        val entities: IntArray,
        val bounds: Box,
        val coinAnimation: CoinAnimation?,
        val runnerAnimation: RunnerPosePlayer?,
    )

    private class CoinAnimation(
        private val animator: Animator,
        private val durationNanos: Long,
    ) {
        private var playheadNanos = 0L

        fun reset() {
            playheadNanos = 0L
        }

        fun advance(elapsedNanos: Long) {
            playheadNanos = advanceLoop(playheadNanos, elapsedNanos, durationNanos)
        }

        fun apply() {
            animator.applyAnimation(0, (playheadNanos / NANOS_PER_SECOND).toFloat())
        }
    }

    private companion object {
        const val FPS_SAMPLE_NANOS = 500_000_000L
        const val RUNNER_CAMERA_ELEVATION = 10.0
        const val RUN_SOLE_LIFT = 0.004f
        const val RUN_SHADOW_LIFT = 0.006f
        const val MAX_LANE_BANK_DEGREES = 14f
        const val MAX_LANE_TURN_DEGREES = 20f
        const val BANK_SOLE_CLEARANCE_METERS = 0.22f
        const val CAMERA_FOLLOW_FACTOR = 0.70f
        const val CAMERA_FOLLOW_RATE = 14.0
        const val PREVIEW_SKY_RED = 0.004f
        const val PREVIEW_SKY_GREEN = 0.008f
        const val PREVIEW_SKY_BLUE = 0.018f
        const val PREVIEW_AMBIENT_INTENSITY = 8_000.0f
        const val CITY_AMBIENT_INTENSITY = 8_300.0f
        val CHASE_HALF_WIDTH = tan(Math.toRadians(58.0) * 0.5)
        val CHASE_HALF_HEIGHT = tan(Math.toRadians(55.0) * 0.5)

        // Bounds in meters over the full turn, measured from the skinned clips, jump blends,
        // and ground shadow. The vertical bounds are projected at RUNNER_CAMERA_ELEVATION.
        const val ANIMATED_RUNNER_RADIUS = 1.17
        const val ANIMATED_RUNNER_PROJECTED_BOTTOM = -0.09
        const val ANIMATED_RUNNER_PROJECTED_TOP = 2.08

        init {
            Utils.init()
        }
    }
}

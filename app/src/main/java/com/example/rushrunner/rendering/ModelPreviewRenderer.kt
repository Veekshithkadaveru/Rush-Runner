package com.example.rushrunner.rendering

import android.opengl.Matrix
import android.view.Choreographer
import android.view.Surface
import android.view.SurfaceView
import androidx.annotation.MainThread
import com.google.android.filament.Box
import com.google.android.filament.Camera
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.IndirectLight
import com.google.android.filament.LightManager
import com.google.android.filament.Skybox
import com.google.android.filament.SwapChain
import com.google.android.filament.View
import com.google.android.filament.Viewport
import com.google.android.filament.android.DisplayHelper
import com.google.android.filament.android.UiHelper
import com.google.android.filament.gltfio.Animator
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.ResourceLoader
import com.google.android.filament.gltfio.UbershaderProvider
import com.google.android.filament.utils.Utils
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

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
    private val yawMatrix = FloatArray(16)
    private val assets = surfaceView.context.assets
    private val materials = UbershaderProvider(engine)
    private val assetLoader = AssetLoader(engine, materials, entities)
    private val resourceLoader = ResourceLoader(engine)
    private val displayHelper = DisplayHelper(surfaceView.context)
    private val uiHelper = UiHelper(UiHelper.ContextErrorPolicy.DONT_CHECK)

    private var swapChain: SwapChain? = null
    private val loadedAssets = mutableListOf<FilamentAsset>()
    private val models = mutableMapOf<PreviewModel, LoadedModel>()
    private var runnerShadow: FilamentAsset? = null
    private var visibleModel: LoadedModel? = null
    private var selectedClipRequest = -1
    private var reportedActiveClip = initialRunnerClip
    private var appliedYaw = Float.NaN
    private var skybox: Skybox? = null
    private var ambientLight: IndirectLight? = null
    private val lights = mutableListOf<Int>()

    private var active = false
    private var closed = false
    private var viewportAspect = 0.0
    private var framePosted = false
    private val frameCallback = Choreographer.FrameCallback(::renderFrame)
    private var lastFrameNanos = 0L
    private var fpsSampleStartNanos = 0L
    private var submittedFrames = 0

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
        val previous = visibleModel
        if (previous?.kind != model) {
            val next = models.getOrPut(model) { loadModel(model) }
            previous?.let { scene.removeEntities(it.entities) }
            scene.addEntities(next.entities)
            visibleModel = next
            val startClip = if (previous == null) initialRunnerClip ?: RunnerClip.IDLE else RunnerClip.IDLE
            next.runnerAnimation?.reset(startClip, paused = !active)
            next.coinAnimation?.reset()
            selectedClipRequest = clipRequest
            fitCamera()
            stopFrames()
            postFrame()
        }
        visibleModel?.runnerAnimation?.playback?.let { playback ->
            playback.speed = speed
            if (selectedClipRequest != clipRequest) {
                playback.select(clip)
                selectedClipRequest = clipRequest
            }
        }
        if (model.isRunner && appliedYaw != yaw) {
            Matrix.setRotateM(yawMatrix, 0, yaw, 0f, 1f, 0f)
            transforms.setTransform(transforms.getInstance(runnerPivot), yawMatrix)
            appliedYaw = yaw
        }
    }

    fun resume() {
        if (closed) return
        active = true
        visibleModel?.runnerAnimation?.playback?.paused = false
        postFrame()
    }

    fun pause() {
        active = false
        visibleModel?.runnerAnimation?.playback?.paused = true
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
        loadedAssets.forEach(assetLoader::destroyAsset)
        engine.destroyEntity(runnerPivot)
        entities.destroy(runnerPivot)
        resourceLoader.destroy()
        assetLoader.destroy()
        materials.destroyMaterials()
        materials.destroy()

        scene.skybox = null
        scene.indirectLight = null
        skybox?.let(engine::destroySkybox)
        ambientLight?.let(engine::destroyIndirectLight)
        for (light in lights) {
            scene.removeEntity(light)
            engine.destroyEntity(light)
            entities.destroy(light)
        }
        engine.destroyRenderer(renderer)
        engine.destroyView(view)
        engine.destroyScene(scene)
        engine.destroyCameraComponent(cameraEntity)
        entities.destroy(cameraEntity)
        engine.destroy()
    }

    private fun lightScene() {
        skybox = Skybox.Builder().color(0.004f, 0.008f, 0.018f, 1.0f).build(engine)
        scene.skybox = skybox
        ambientLight = IndirectLight.Builder()
            .irradiance(1, floatArrayOf(1.0f, 0.96f, 0.9f))
            .intensity(8_000.0f)
            .build(engine)
        scene.indirectLight = ambientLight

        // A warm key, a softer front fill, and a backlight to catch the milled edge.
        addLight(
            LightManager.Builder(LightManager.Type.DIRECTIONAL)
                .direction(0.42f, -0.58f, -1.0f)
                .color(1.0f, 0.93f, 0.79f)
                .intensity(32_000.0f),
        )
        addLight(
            LightManager.Builder(LightManager.Type.POINT)
                .position(2.0f, -0.6f, 2.0f)
                .falloff(7.0f)
                .color(0.86f, 0.93f, 1.0f)
                .intensityCandela(34_000.0f),
        )
        addLight(
            LightManager.Builder(LightManager.Type.POINT)
                .position(-2.0f, 1.6f, -2.0f)
                .falloff(7.0f)
                .color(1.0f, 0.85f, 0.64f)
                .intensityCandela(58_000.0f),
        )
    }

    private fun addLight(builder: LightManager.Builder) {
        val light = entities.create()
        lights.add(light)
        builder.build(engine, light)
        scene.addEntity(light)
    }

    private fun loadAsset(path: String): FilamentAsset {
        val buffer = assets.open(path).use {
            ByteBuffer.wrap(it.readBytes())
        }
        val asset = checkNotNull(assetLoader.createAsset(buffer)) { "Could not load $path" }
        loadedAssets.add(asset)
        resourceLoader.loadResources(asset)
        return asset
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
            val pelvis = transforms.getInstance(asset.getFirstEntityByName("pelvis"))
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

    private fun fitCamera() {
        val model = visibleModel ?: return
        val aspect = viewportAspect
        if (aspect <= 0.0) return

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
        framePosted = true
        choreographer.postFrameCallback(frameCallback)
    }

    private fun renderFrame(frameTimeNanos: Long) {
        framePosted = false
        val surface = swapChain ?: return
        val model = visibleModel ?: return
        if (!active || viewportAspect <= 0.0) return
        postFrame()
        if (!uiHelper.isReadyToRender) return

        val elapsedNanos = if (lastFrameNanos == 0L) 0L else frameTimeNanos - lastFrameNanos
        lastFrameNanos = frameTimeNanos
        val runner = model.runnerAnimation
        runner?.playback?.advance(elapsedNanos)
        model.coinAnimation?.advance(elapsedNanos)

        val submitted = renderer.beginFrame(surface, frameTimeNanos)
        if (submitted) {
            runner?.apply()
            model.coinAnimation?.apply()
            renderer.render(view)
            renderer.endFrame()
        }
        val clip = runner?.playback?.activeClip
        if (reportedActiveClip != clip) {
            reportedActiveClip = clip
            onActiveClipChanged(clip)
        }
        updateFps(frameTimeNanos, submitted)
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
        lastFrameNanos = 0L
        if (fpsSampleStartNanos != 0L) onFpsChanged(null)
        fpsSampleStartNanos = 0L
        submittedFrames = 0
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

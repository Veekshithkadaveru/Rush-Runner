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
import kotlin.math.roundToLong
import kotlin.math.sin

internal enum class PreviewModel(val assetPath: String, val isRunner: Boolean) {
    RIGGED_RUNNER("models/runner_animated.glb", isRunner = true),
    STATIC_RUNNER("models/runner.glb", isRunner = true),
    COIN("models/coin.glb", isRunner = false),
}

@MainThread
internal class ModelPreviewRenderer(
    surfaceView: SurfaceView,
    private val onFpsChanged: (Int?) -> Unit,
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

    fun show(model: PreviewModel, yaw: Float) {
        if (closed) return
        if (visibleModel?.kind != model) {
            val next = models.getOrPut(model) { loadModel(model) }
            visibleModel?.let { scene.removeEntities(it.entities) }
            scene.addEntities(next.entities)
            visibleModel = next
            fitCamera()
            stopFrames()
            postFrame()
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
        postFrame()
    }

    fun pause() {
        active = false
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
        val animator = asset.instance.animator
        val duration = if (model == PreviewModel.COIN && animator.animationCount > 0) {
            animator.getAnimationDuration(0)
        } else {
            0f
        }
        val durationNanos = if (duration.isFinite()) (duration * NANOS_PER_SECOND).roundToLong() else 0L
        val animation = if (durationNanos > 0) AnimationLoop(animator, durationNanos) else null
        val bounds = asset.boundingBox
        val modelEntities = if (model.isRunner) {
            transforms.setParent(transforms.getInstance(asset.root), transforms.getInstance(runnerPivot))
            // A skinned runner holds its rest pose until clips drive the skeleton. Bone
            // matrices are relative to the mesh, so turning the pivot needs no update.
            if (asset.instance.skinCount > 0) animator.updateBoneMatrices()
            asset.entities + loadRunnerShadow().entities
        } else {
            asset.entities
        }
        asset.releaseSourceData()
        return LoadedModel(model, modelEntities, bounds, animation)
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
        val turnRadius = hypot((halfX + abs(centerX)).toDouble(), (halfZ + abs(centerZ)).toDouble())
        val elevation = Math.toRadians(10.0)
        // Fit the projected bounds over the entire turn so the camera stays fixed during drag.
        val projectedHalfHeight = halfY * cos(elevation) + turnRadius * sin(elevation)
        val halfHeight = maxOf(projectedHalfHeight, turnRadius / aspect) * 1.18
        val halfWidth = halfHeight * aspect
        val targetY = centerY.toDouble()
        camera.lookAt(
            0.0, targetY + 4.0 * sin(elevation), 4.0 * cos(elevation),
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
        model.animation?.advance(elapsedNanos)

        val submitted = renderer.beginFrame(surface, frameTimeNanos)
        if (submitted) {
            model.animation?.apply()
            renderer.render(view)
            renderer.endFrame()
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
        val animation: AnimationLoop?,
    )

    private class AnimationLoop(private val animator: Animator, private val durationNanos: Long) {
        private var playheadNanos = 0L

        fun advance(elapsedNanos: Long) {
            playheadNanos = (playheadNanos + elapsedNanos) % durationNanos
        }

        fun apply() {
            animator.applyAnimation(0, (playheadNanos / NANOS_PER_SECOND).toFloat())
        }
    }

    private companion object {
        const val NANOS_PER_SECOND = 1_000_000_000.0
        const val FPS_SAMPLE_NANOS = 500_000_000L

        init {
            Utils.init()
        }
    }
}

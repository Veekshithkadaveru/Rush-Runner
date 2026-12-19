package com.example.rushrunner.rendering

import android.view.Choreographer
import android.view.Surface
import android.view.SurfaceView
import androidx.annotation.MainThread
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
import kotlin.math.roundToInt
import kotlin.math.roundToLong

@MainThread
internal class CoinRenderer(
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
    private val materials = UbershaderProvider(engine)
    private val assetLoader = AssetLoader(engine, materials, entities)
    private val resourceLoader = ResourceLoader(engine)
    private val displayHelper = DisplayHelper(surfaceView.context)
    private val uiHelper = UiHelper(UiHelper.ContextErrorPolicy.DONT_CHECK)

    private var swapChain: SwapChain? = null
    private var coin: FilamentAsset? = null
    private lateinit var animator: Animator
    private var animationDurationNanos = 0L
    private var skybox: Skybox? = null
    private var ambientLight: IndirectLight? = null
    private val lights = mutableListOf<Int>()

    private var active = false
    private var closed = false
    private var viewportReady = false
    private var framePosted = false
    private val frameCallback = Choreographer.FrameCallback(::renderFrame)
    private var lastFrameNanos = 0L
    private var playheadNanos = 0L
    private var fpsSampleStartNanos = 0L
    private var renderedFrames = 0

    init {
        try {
            view.scene = scene
            view.camera = camera
            view.antiAliasing = View.AntiAliasing.FXAA
            view.setShadowingEnabled(false)
            camera.lookAt(0.0, 0.24, 4.2, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0)
            camera.setExposure(8.0f, 1.0f / 125.0f, 100.0f)
            lightScene()
            loadCoin(surfaceView)
            uiHelper.renderCallback = object : UiHelper.RendererCallback {
                override fun onNativeWindowChanged(surface: Surface) {
                    releaseSurface()
                    swapChain = engine.createSwapChain(surface)
                    surfaceView.display?.let { displayHelper.attach(renderer, it) }
                }

                override fun onResized(width: Int, height: Int) {
                    if (width <= 0 || height <= 0) {
                        viewportReady = false
                        stopFrames()
                        return
                    }

                    // Drain pending work before rendering into the resized surface.
                    engine.flushAndWait()
                    view.viewport = Viewport(0, 0, width, height)
                    // Frame the coin against the shorter screen edge in either orientation.
                    val fovAxis = if (width < height) Camera.Fov.HORIZONTAL else Camera.Fov.VERTICAL
                    camera.setProjection(52.0, width.toDouble() / height, 0.1, 20.0, fovAxis)
                    viewportReady = true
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

        coin?.let {
            scene.removeEntities(it.entities)
            assetLoader.destroyAsset(it)
        }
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

    private fun loadCoin(surfaceView: SurfaceView) {
        val buffer = surfaceView.context.assets.open("models/coin.glb").use {
            ByteBuffer.wrap(it.readBytes())
        }
        val asset = checkNotNull(assetLoader.createAsset(buffer)) { "Could not load the coin GLB" }
        coin = asset
        resourceLoader.loadResources(asset)
        animator = asset.instance.animator
        check(animator.animationCount > 0) { "The coin GLB is missing its rotation animation" }
        animationDurationNanos = (animator.getAnimationDuration(0) * NANOS_PER_SECOND).roundToLong()
        check(animationDurationNanos > 0) { "The coin rotation animation has no duration" }
        asset.releaseSourceData()
        scene.addEntities(asset.entities)
    }

    private fun postFrame() {
        if (!active || swapChain == null || !viewportReady || framePosted) return
        framePosted = true
        choreographer.postFrameCallback(frameCallback)
    }

    private fun renderFrame(frameTimeNanos: Long) {
        framePosted = false
        val surface = swapChain ?: return
        if (!active || !viewportReady) return
        postFrame()
        if (!uiHelper.isReadyToRender) return

        if (lastFrameNanos != 0L) {
            val elapsedNanos = frameTimeNanos - lastFrameNanos
            playheadNanos = (playheadNanos + elapsedNanos) % animationDurationNanos
        }
        lastFrameNanos = frameTimeNanos

        val rendered = renderer.beginFrame(surface, frameTimeNanos)
        if (rendered) {
            animator.applyAnimation(0, (playheadNanos / NANOS_PER_SECOND).toFloat())
            renderer.render(view)
            renderer.endFrame()
        }
        updateFps(frameTimeNanos, rendered)
    }

    private fun updateFps(frameTimeNanos: Long, rendered: Boolean) {
        if (fpsSampleStartNanos == 0L) {
            if (rendered) fpsSampleStartNanos = frameTimeNanos
            return
        }
        if (rendered) renderedFrames++
        val elapsedNanos = frameTimeNanos - fpsSampleStartNanos
        if (elapsedNanos >= FPS_SAMPLE_NANOS) {
            onFpsChanged((renderedFrames * NANOS_PER_SECOND / elapsedNanos).roundToInt())
            fpsSampleStartNanos = frameTimeNanos
            renderedFrames = 0
        }
    }

    private fun releaseSurface() {
        viewportReady = false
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
        renderedFrames = 0
    }

    private companion object {
        const val NANOS_PER_SECOND = 1_000_000_000.0
        const val FPS_SAMPLE_NANOS = 500_000_000L

        init {
            Utils.init()
        }
    }
}

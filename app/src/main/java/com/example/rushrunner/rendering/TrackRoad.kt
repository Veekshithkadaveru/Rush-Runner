package com.example.rushrunner.rendering

import android.content.res.AssetManager
import android.opengl.Matrix
import com.example.rushrunner.gameplay.EndlessTrack
import com.google.android.filament.Engine
import com.google.android.filament.Scene
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.FilamentInstance
import com.google.android.filament.gltfio.ResourceLoader
import java.nio.ByteBuffer

internal class TrackRoad(
    engine: Engine,
    private val scene: Scene,
    assets: AssetManager,
    private val assetLoader: AssetLoader,
    resourceLoader: ResourceLoader,
) : AutoCloseable {
    private val transforms = engine.transformManager
    private val translation = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    private val roots: IntArray
    private val renderables: IntArray
    private var asset: FilamentAsset?
    private var visible = false

    init {
        val instances = arrayOfNulls<FilamentInstance>(EndlessTrack.SECTION_COUNT)
        val buffer = assets.open(ASSET_PATH).use { ByteBuffer.wrap(it.readBytes()) }
        val road = checkNotNull(assetLoader.createInstancedAsset(buffer, instances)) {
            "Could not load $ASSET_PATH"
        }
        try {
            resourceLoader.loadResources(road)
            val renderableManager = engine.renderableManager
            roots = IntArray(instances.size)
            renderables = IntArray(instances.size) { index ->
                val instance = checkNotNull(instances[index]) { "Missing road section $index" }
                roots[index] = instance.root
                val entity = checkNotNull(instance.entities.singleOrNull(renderableManager::hasComponent)) {
                    "Expected one renderable for road section $index"
                }
                val renderable = renderableManager.getInstance(entity)
                renderableManager.setCastShadows(renderable, false)
                renderableManager.setReceiveShadows(renderable, true)
                entity
            }
            check(renderables.toSet().size == EndlessTrack.SECTION_COUNT) {
                "Road sections must have distinct renderables"
            }
            road.releaseSourceData()
        } catch (exception: Exception) {
            assetLoader.destroyAsset(road)
            throw exception
        }
        asset = road
    }

    fun show() {
        if (asset == null || visible) return
        scene.addEntities(renderables)
        visible = true
    }

    fun hide() {
        if (!visible) return
        scene.removeEntities(renderables)
        visible = false
    }

    fun update(track: EndlessTrack) {
        if (asset == null) return
        for (index in roots.indices) {
            translation[14] = track.sectionZ(index)
            transforms.setTransform(transforms.getInstance(roots[index]), translation)
        }
    }

    override fun close() {
        val road = asset ?: return
        hide()
        asset = null
        assetLoader.destroyAsset(road)
    }

    private companion object {
        const val ASSET_PATH = "models/track_road.glb"
    }
}

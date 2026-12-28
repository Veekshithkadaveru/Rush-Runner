package com.example.rushrunner.rendering

import android.content.res.AssetManager
import android.opengl.Matrix
import com.example.rushrunner.gameplay.ObstacleInstance
import com.example.rushrunner.gameplay.ObstacleType
import com.google.android.filament.Engine
import com.google.android.filament.Scene
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.FilamentInstance
import com.google.android.filament.gltfio.ResourceLoader
import java.nio.ByteBuffer

internal class TrackObstacles(
    engine: Engine,
    private val scene: Scene,
    assets: AssetManager,
    private val assetLoader: AssetLoader,
    resourceLoader: ResourceLoader,
    obstacles: List<ObstacleInstance>,
) : AutoCloseable {
    private val transforms = engine.transformManager
    private val types = ObstacleType.entries.toTypedArray()
    private val loadedAssets = ArrayList<FilamentAsset>(types.size)
    private val rootsByType = Array(types.size) { IntArray(0) }
    private val renderablesByType = Array(types.size) { IntArray(0) }
    private val activeByType = Array(types.size) { BooleanArray(0) }
    private val usedCounts = IntArray(types.size)
    private val placementMatrix = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    private var visible = false
    private var closed = false

    init {
        try {
            val renderableManager = engine.renderableManager
            val seenRenderables = HashSet<Int>()
            for (type in types) {
                val typeOrdinal = type.ordinal
                var count = 0
                for (index in obstacles.indices) {
                    if (obstacles[index].type == type) count++
                }
                val poolSize = maxOf(1, count)
                val path = "models/obstacles/${type.assetName}.glb"
                val instances = arrayOfNulls<FilamentInstance>(poolSize)
                val buffer = assets.open(path).use { ByteBuffer.wrap(it.readBytes()) }
                val asset = checkNotNull(assetLoader.createInstancedAsset(buffer, instances)) {
                    "Could not load $path"
                }
                loadedAssets.add(asset)
                resourceLoader.loadResources(asset)

                val roots = IntArray(poolSize)
                val renderables = IntArray(poolSize)
                for (index in instances.indices) {
                    val instance = checkNotNull(instances[index]) {
                        "Missing instance $index of $path"
                    }
                    roots[index] = instance.root
                    val entity = checkNotNull(instance.entities.singleOrNull(renderableManager::hasComponent)) {
                        "Expected one renderable for instance $index of $path"
                    }
                    check(seenRenderables.add(entity)) {
                        "Obstacle instances must have distinct renderables"
                    }
                    val renderable = renderableManager.getInstance(entity)
                    renderableManager.setCastShadows(renderable, true)
                    renderableManager.setReceiveShadows(renderable, true)
                    renderables[index] = entity
                }
                rootsByType[typeOrdinal] = roots
                renderablesByType[typeOrdinal] = renderables
                activeByType[typeOrdinal] = BooleanArray(poolSize)
                asset.releaseSourceData()
            }
            update(obstacles)
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    fun show() {
        if (closed || visible) return
        for (typeOrdinal in renderablesByType.indices) {
            val renderables = renderablesByType[typeOrdinal]
            val active = activeByType[typeOrdinal]
            for (slot in renderables.indices) {
                if (active[slot]) scene.addEntity(renderables[slot])
            }
        }
        visible = true
    }

    fun hide() {
        if (!visible) return
        for (typeOrdinal in renderablesByType.indices) {
            val renderables = renderablesByType[typeOrdinal]
            val active = activeByType[typeOrdinal]
            for (slot in renderables.indices) {
                if (active[slot]) scene.removeEntity(renderables[slot])
            }
        }
        visible = false
    }

    fun update(obstacles: List<ObstacleInstance>) {
        if (closed) return
        usedCounts.fill(0)
        transforms.openLocalTransformTransaction()
        try {
            for (index in obstacles.indices) {
                val obstacle = obstacles[index]
                val typeOrdinal = obstacle.type.ordinal
                val slot = usedCounts[typeOrdinal]
                val roots = rootsByType[typeOrdinal]
                check(slot < roots.size) {
                    "Not enough pooled instances for ${obstacle.type}: need ${slot + 1}, have ${roots.size}"
                }
                usedCounts[typeOrdinal] = slot + 1
                if (obstacle.active) {
                    placementMatrix[12] = obstacle.laneX
                    placementMatrix[13] = 0f
                    placementMatrix[14] = obstacle.z
                    transforms.setTransform(transforms.getInstance(roots[slot]), placementMatrix)
                    setSlotActive(typeOrdinal, slot, true)
                } else {
                    setSlotActive(typeOrdinal, slot, false)
                }
            }
            for (typeOrdinal in rootsByType.indices) {
                val roots = rootsByType[typeOrdinal]
                for (slot in usedCounts[typeOrdinal] until roots.size) {
                    setSlotActive(typeOrdinal, slot, false)
                }
            }
        } finally {
            transforms.commitLocalTransformTransaction()
        }
    }

    private fun setSlotActive(typeOrdinal: Int, slot: Int, active: Boolean) {
        val flags = activeByType[typeOrdinal]
        if (flags[slot] == active) return
        flags[slot] = active
        if (!visible) return
        val entity = renderablesByType[typeOrdinal][slot]
        if (active) scene.addEntity(entity) else scene.removeEntity(entity)
    }

    override fun close() {
        if (closed) return
        hide()
        closed = true
        loadedAssets.forEach(assetLoader::destroyAsset)
        loadedAssets.clear()
    }
}

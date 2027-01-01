package com.example.rushrunner.rendering

import android.content.res.AssetManager
import android.opengl.Matrix
import com.example.rushrunner.gameplay.ObstacleInstance
import com.example.rushrunner.gameplay.ObstacleType
import com.example.rushrunner.gameplay.RunnerImpact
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
    poolSize: (ObstacleType) -> Int,
) : AutoCloseable {
    private val transforms = engine.transformManager
    private val types = ObstacleType.entries
    private val loadedAssets = ArrayList<FilamentAsset>(types.size)
    private val rootsByType = Array(types.size) { IntArray(0) }
    private val renderablesByType = Array(types.size) { IntArray(0) }
    private val activeCounts = IntArray(types.size)
    private val usedCounts = IntArray(types.size)
    private val placementMatrix = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    private val tippedMatrix = FloatArray(16)
    private var visible = false
    private var closed = false

    init {
        try {
            val renderableManager = engine.renderableManager
            val seenRenderables = HashSet<Int>()
            for (type in types) {
                val typeOrdinal = type.ordinal
                val count = poolSize(type)
                require(count >= 0) { "Negative pool size for $type: $count" }
                if (count == 0) continue
                val path = "models/obstacles/${type.assetName}.glb"
                val instances = arrayOfNulls<FilamentInstance>(count)
                val buffer = assets.open(path).use { ByteBuffer.wrap(it.readBytes()) }
                val asset = checkNotNull(assetLoader.createInstancedAsset(buffer, instances)) {
                    "Could not load $path"
                }
                loadedAssets.add(asset)
                resourceLoader.loadResources(asset)

                val roots = IntArray(count)
                val renderables = IntArray(count)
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
                asset.releaseSourceData()
            }
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    fun show() {
        if (closed || visible) return
        for (typeOrdinal in renderablesByType.indices) {
            val renderables = renderablesByType[typeOrdinal]
            for (slot in 0 until activeCounts[typeOrdinal]) {
                scene.addEntity(renderables[slot])
            }
        }
        visible = true
    }

    fun hide() {
        if (!visible) return
        for (typeOrdinal in renderablesByType.indices) {
            val renderables = renderablesByType[typeOrdinal]
            for (slot in 0 until activeCounts[typeOrdinal]) {
                scene.removeEntity(renderables[slot])
            }
        }
        visible = false
    }

    fun update(obstacles: List<ObstacleInstance>, impact: RunnerImpact? = null) {
        if (closed) return
        usedCounts.fill(0)
        transforms.openLocalTransformTransaction()
        try {
            for (index in obstacles.indices) {
                val obstacle = obstacles[index]
                if (!obstacle.active) continue
                val typeOrdinal = obstacle.type.ordinal
                val slot = usedCounts[typeOrdinal]
                val roots = rootsByType[typeOrdinal]
                check(slot < roots.size) {
                    "Not enough pooled instances for ${obstacle.type}: need ${slot + 1}, have ${roots.size}"
                }
                usedCounts[typeOrdinal] = slot + 1
                val matrix = if (impact != null && obstacle === impact.obstacle && obstacle.type == ObstacleType.HURDLE) {
                    tipHurdle(obstacle, impact.elapsedNanos)
                } else {
                    placementMatrix[12] = obstacle.laneX
                    placementMatrix[14] = obstacle.z
                    placementMatrix
                }
                transforms.setTransform(transforms.getInstance(roots[slot]), matrix)
            }
        } finally {
            transforms.commitLocalTransformTransaction()
        }

        // Each type occupies a prefix of its pool. Only the changed tail enters or leaves the scene.
        for (typeOrdinal in renderablesByType.indices) {
            val previous = activeCounts[typeOrdinal]
            val current = usedCounts[typeOrdinal]
            if (visible) {
                val renderables = renderablesByType[typeOrdinal]
                for (slot in previous until current) scene.addEntity(renderables[slot])
                for (slot in current until previous) scene.removeEntity(renderables[slot])
            }
            activeCounts[typeOrdinal] = current
        }
    }

    private fun tipHurdle(obstacle: ObstacleInstance, elapsedNanos: Long): FloatArray {
        val tip = impactEase(elapsedNanos, 290_000_000L)
        val bounce = impactEase(elapsedNanos - 290_000_000L, 70_000_000L) *
            (1f - impactEase(elapsedNanos - 360_000_000L, 150_000_000L))
        val edge = obstacle.type.halfDepthMeters
        // Pivot on the foot furthest down the road so the frame can hit the asphalt flat.
        Matrix.setRotateM(tippedMatrix, 0, -90f * tip + 8f * bounce, 1f, 0f, 0f)
        tippedMatrix[12] = obstacle.laneX
        tippedMatrix[14] = obstacle.z - edge - 0.32f * tip
        Matrix.translateM(tippedMatrix, 0, 0f, 0f, edge)
        return tippedMatrix
    }

    override fun close() {
        if (closed) return
        hide()
        closed = true
        loadedAssets.forEach(assetLoader::destroyAsset)
        loadedAssets.clear()
    }
}

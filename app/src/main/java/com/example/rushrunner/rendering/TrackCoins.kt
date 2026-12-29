package com.example.rushrunner.rendering

import android.content.res.AssetManager
import android.opengl.Matrix
import com.example.rushrunner.gameplay.CoinInstance
import com.google.android.filament.Engine
import com.google.android.filament.Scene
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.FilamentInstance
import com.google.android.filament.gltfio.ResourceLoader
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Renders pooled lightning coins using a single instanced load of `models/coin.glb`.
 * All instances share GPU geometry and gold materials with zero per-coin asset loads.
 */
internal class TrackCoins(
    engine: Engine,
    private val scene: Scene,
    assets: AssetManager,
    private val assetLoader: AssetLoader,
    resourceLoader: ResourceLoader,
    poolSize: Int,
) : AutoCloseable {
    private val transforms = engine.transformManager
    private val roots: IntArray
    private val renderablesBySlot: Array<IntArray>
    private val placementMatrix = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    private var asset: FilamentAsset?
    private var spinPhaseNanos = 0L
    private var activeCount = 0
    private var visible = false
    private var closed = false

    init {
        require(poolSize >= 0) { "Negative coin pool size: $poolSize" }
        val instances = arrayOfNulls<FilamentInstance>(poolSize)
        val buffer = assets.open(ASSET_PATH).use { ByteBuffer.wrap(it.readBytes()) }
        val loaded = checkNotNull(assetLoader.createInstancedAsset(buffer, instances)) {
            "Could not load $ASSET_PATH"
        }
        try {
            resourceLoader.loadResources(loaded)
            val renderableManager = engine.renderableManager
            val seenRenderables = HashSet<Int>()
            roots = IntArray(poolSize)
            renderablesBySlot = Array(poolSize) { index ->
                val instance = checkNotNull(instances[index]) {
                    "Missing coin instance $index of $ASSET_PATH"
                }
                roots[index] = instance.root
                val entities = instance.entities.filter(renderableManager::hasComponent).toIntArray()
                check(entities.isNotEmpty()) {
                    "Expected at least one renderable for coin instance $index of $ASSET_PATH"
                }
                for (entity in entities) {
                    check(seenRenderables.add(entity)) {
                        "Coin instances must have distinct renderables"
                    }
                    val renderable = renderableManager.getInstance(entity)
                    renderableManager.setCastShadows(renderable, true)
                    // Keep the recessed lightning bolt crisp even when passing beneath overhead bars.
                    renderableManager.setReceiveShadows(renderable, false)
                }
                entities
            }
            loaded.releaseSourceData()
        } catch (failure: Throwable) {
            assetLoader.destroyAsset(loaded)
            throw failure
        }
        asset = loaded
    }

    fun show() {
        if (closed || visible) return
        for (slot in 0 until activeCount) {
            scene.addEntities(renderablesBySlot[slot])
        }
        visible = true
    }

    fun hide() {
        if (!visible) return
        for (slot in 0 until activeCount) {
            scene.removeEntities(renderablesBySlot[slot])
        }
        visible = false
    }

    fun reset() {
        spinPhaseNanos = 0L
    }

    fun advance(elapsedNanos: Long) {
        if (closed || elapsedNanos <= 0L) return
        spinPhaseNanos = advanceLoop(spinPhaseNanos, elapsedNanos, SPIN_PERIOD_NANOS)
    }

    fun update(coins: List<CoinInstance>) {
        if (closed || asset == null) return
        val baseAngleRad = (spinPhaseNanos.toDouble() / SPIN_PERIOD_NANOS) * TWO_PI
        var usedCount = 0
        transforms.openLocalTransformTransaction()
        try {
            for (index in coins.indices) {
                val coin = coins[index]
                if (!coin.active || coin.collected) continue
                check(usedCount < roots.size) {
                    "Not enough pooled coin instances: need ${usedCount + 1}, have ${roots.size}"
                }
                val phase = baseAngleRad + coin.id * STAGGER_RADIANS
                val cosY = cos(phase).toFloat()
                val sinY = sin(phase).toFloat()
                val bob = (sin(phase * BOB_CYCLES_PER_SPIN) * BOB_AMPLITUDE_METERS).toFloat()

                // Uniform scale + Y-axis spin + translation in column-major order.
                placementMatrix[0] = COIN_SCALE * cosY
                placementMatrix[2] = -COIN_SCALE * sinY
                placementMatrix[5] = COIN_SCALE
                placementMatrix[8] = COIN_SCALE * sinY
                placementMatrix[10] = COIN_SCALE * cosY
                placementMatrix[12] = coin.laneX
                placementMatrix[13] = coin.y + bob
                placementMatrix[14] = coin.z

                transforms.setTransform(transforms.getInstance(roots[usedCount]), placementMatrix)
                usedCount++
            }
        } finally {
            transforms.commitLocalTransformTransaction()
        }

        if (visible) {
            for (slot in activeCount until usedCount) {
                scene.addEntities(renderablesBySlot[slot])
            }
            for (slot in usedCount until activeCount) {
                scene.removeEntities(renderablesBySlot[slot])
            }
        }
        activeCount = usedCount
    }

    override fun close() {
        if (closed) return
        hide()
        closed = true
        val loaded = asset ?: return
        asset = null
        assetLoader.destroyAsset(loaded)
    }

    private companion object {
        const val ASSET_PATH = "models/coin.glb"
        // coin.glb has radius 1.0 m; 0.42 scale gives an 0.84 m diameter with a crisp lightning bolt.
        const val COIN_SCALE = 0.42f
        const val SPIN_PERIOD_NANOS = 2_000_000_000L
        const val TWO_PI = 2.0 * PI
        const val STAGGER_RADIANS = 0.28
        const val BOB_AMPLITUDE_METERS = 0.05
        const val BOB_CYCLES_PER_SPIN = 1.0
    }
}

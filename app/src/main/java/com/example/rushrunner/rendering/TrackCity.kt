package com.example.rushrunner.rendering

import android.content.res.AssetManager
import android.opengl.Matrix
import com.example.rushrunner.gameplay.CityLayout
import com.example.rushrunner.gameplay.CityModule
import com.example.rushrunner.gameplay.EndlessTrack
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.Scene
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.FilamentInstance
import com.google.android.filament.gltfio.ResourceLoader
import java.nio.ByteBuffer

internal class TrackCity(
    engine: Engine,
    private val scene: Scene,
    assets: AssetManager,
    private val assetLoader: AssetLoader,
    resourceLoader: ResourceLoader,
) : AutoCloseable {
    private val entities = EntityManager.get()
    private val transforms = engine.transformManager
    private val modules = CityModule.entries.toTypedArray()
    private val loadedAssets = ArrayList<FilamentAsset>(modules.size)
    private val sectionRoots = IntArray(EndlessTrack.SECTION_COUNT)
    private val moduleRoots = Array(modules.size) { index ->
        IntArray(sectionRoots.size * modules[index].copiesPerSection)
    }
    private val renderables = IntArray(sectionRoots.size * CityLayout.PLACEMENTS_PER_SECTION)
    private val layout = CityLayout()
    private val sectionIds = LongArray(sectionRoots.size) { -1L }
    private val sectionMatrix = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    private val placementMatrix = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    private var placedThrough = -1L
    private var visible = false
    private var closed = false

    init {
        try {
            for (slot in sectionRoots.indices) {
                val entity = entities.create()
                sectionRoots[slot] = entity
                transforms.create(entity)
            }

            val renderableManager = engine.renderableManager
            var renderableIndex = 0
            for (module in modules) {
                val path = "models/city/${module.name.lowercase()}.glb"
                val roots = moduleRoots[module.ordinal]
                val instances = arrayOfNulls<FilamentInstance>(roots.size)
                val buffer = assets.open(path).use { ByteBuffer.wrap(it.readBytes()) }
                val asset = checkNotNull(assetLoader.createInstancedAsset(buffer, instances)) { "Could not load $path" }
                loadedAssets.add(asset)
                resourceLoader.loadResources(asset)
                for (index in instances.indices) {
                    val instance = checkNotNull(instances[index]) { "Missing instance $index of $path" }
                    val sectionRoot = sectionRoots[index / module.copiesPerSection]
                    roots[index] = instance.root
                    transforms.setParent(transforms.getInstance(roots[index]), transforms.getInstance(sectionRoot))
                    val entity = checkNotNull(instance.entities.singleOrNull(renderableManager::hasComponent)) {
                        "Expected one renderable for instance $index of $path"
                    }
                    val renderable = renderableManager.getInstance(entity)
                    renderableManager.setCastShadows(renderable, module != CityModule.SIDEWALK)
                    renderableManager.setReceiveShadows(renderable, true)
                    renderables[renderableIndex++] = entity
                }
                asset.releaseSourceData()
            }
            check(renderables.toSet().size == renderables.size) { "City instances must have distinct renderables" }
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    fun show() {
        if (closed || visible) return
        scene.addEntities(renderables)
        visible = true
    }

    fun hide() {
        if (!visible) return
        scene.removeEntities(renderables)
        visible = false
    }

    fun update(track: EndlessTrack) {
        if (closed) return
        val travelledSections = track.sectionLengthsTravelled
        val layoutChanged = travelledSections != placedThrough
        transforms.openLocalTransformTransaction()
        try {
            for (slot in sectionRoots.indices) {
                sectionMatrix[14] = track.sectionZ(slot)
                transforms.setTransform(transforms.getInstance(sectionRoots[slot]), sectionMatrix)
                if (layoutChanged) {
                    val sectionId = CityLayout.sectionIdAt(slot, travelledSections)
                    if (sectionIds[slot] != sectionId) {
                        placeSection(slot, sectionId)
                        sectionIds[slot] = sectionId
                    }
                }
            }
            placedThrough = travelledSections
        } finally {
            transforms.commitLocalTransformTransaction()
        }
    }

    private fun placeSection(slot: Int, sectionId: Long) {
        layout.setSection(sectionId)
        for (module in modules) {
            if (module == CityModule.SIDEWALK) continue
            val roots = moduleRoots[module.ordinal]
            val placements = layout[module]
            val startIndex = slot * module.copiesPerSection
            for (index in placements.indices) {
                val placement = placements[index]
                // A half-turn around Y reverses the X and Z axes.
                val facing = if (placement.halfTurn) -1f else 1f
                placementMatrix[0] = facing
                placementMatrix[10] = facing
                placementMatrix[12] = placement.x
                placementMatrix[13] = placement.y
                placementMatrix[14] = placement.z
                transforms.setTransform(transforms.getInstance(roots[startIndex + index]), placementMatrix)
            }
        }
    }

    override fun close() {
        if (closed) return
        hide()
        closed = true
        loadedAssets.forEach(assetLoader::destroyAsset)
        loadedAssets.clear()
        for (entity in sectionRoots) {
            if (entity == 0) continue
            transforms.destroy(entity)
            entities.destroy(entity)
        }
    }
}

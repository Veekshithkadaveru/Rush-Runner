package com.example.rushrunner

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.ResourceLoader
import com.google.android.filament.gltfio.UbershaderProvider
import com.google.android.filament.utils.Utils
import java.nio.ByteBuffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Loads the packaged runner models with the same Filament loader as the preview. */
@RunWith(AndroidJUnit4::class)
class RunnerAssetInstrumentedTest {
    private lateinit var engine: Engine
    private lateinit var materials: UbershaderProvider
    private lateinit var loader: AssetLoader
    private lateinit var resources: ResourceLoader
    private val loaded = mutableListOf<FilamentAsset>()

    @Before
    fun createEngine() {
        Utils.init()
        engine = Engine.create()
        materials = UbershaderProvider(engine)
        loader = AssetLoader(engine, materials, EntityManager.get())
        resources = ResourceLoader(engine)
    }

    @After
    fun destroyEngine() {
        loaded.forEach(loader::destroyAsset)
        resources.destroy()
        loader.destroy()
        materials.destroyMaterials()
        materials.destroy()
        engine.destroy()
    }

    @Test
    fun riggedRunnerHasTheSkeletonAndTheStaticRestPose() {
        val static = load("models/runner.glb")
        val rigged = load("models/runner_animated.glb")

        assertEquals(0, static.instance.skinCount)
        assertEquals(1, rigged.instance.skinCount)
        assertEquals(JOINTS.size, rigged.instance.getJointCountAt(0))
        assertEquals(JOINTS, rigged.instance.getJointsAt(0).map(rigged::getName).toSet())
        assertEquals(0, rigged.instance.animator.animationCount)
        rigged.instance.animator.updateBoneMatrices()

        assertEquals(static.renderableEntities.size, rigged.renderableEntities.size)
        assertArrayEquals(static.boundingBox.center, rigged.boundingBox.center, 1e-4f)
        assertArrayEquals(static.boundingBox.halfExtent, rigged.boundingBox.halfExtent, 1e-4f)
    }

    private fun load(path: String): FilamentAsset {
        val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
        val buffer = assets.open(path).use { ByteBuffer.wrap(it.readBytes()) }
        val asset = checkNotNull(loader.createAsset(buffer)) { "Could not load $path" }
        loaded.add(asset)
        resources.loadResources(asset)
        return asset
    }

    private companion object {
        val JOINTS = setOf("root", "pelvis", "spine", "chest", "neck", "head") +
            listOf("L", "R").flatMap { side ->
                listOf("upper_arm", "forearm", "hand", "thigh", "shin", "foot").map { "$it.$side" }
            }
    }
}

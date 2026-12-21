package com.example.rushrunner

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.rushrunner.gameplay.CityLayout
import com.example.rushrunner.gameplay.EndlessTrack
import com.example.rushrunner.rendering.TrackCity
import com.example.rushrunner.rendering.TrackRoad
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.Scene
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.ResourceLoader
import com.google.android.filament.gltfio.UbershaderProvider
import com.google.android.filament.utils.Utils
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrackCityInstrumentedTest {
    @Test
    fun roadAndCityKeepFixedRenderablePoolsOverTwoMinutes() {
        Utils.init()
        val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
        val engine = Engine.create()
        val scene = engine.createScene()
        val renderableManager = engine.renderableManager
        val materials = UbershaderProvider(engine)
        val assetLoader = AssetLoader(engine, materials, EntityManager.get())
        val resourceLoader = ResourceLoader(engine)

        try {
            val roadEntities = TrackRoad(engine, scene, assets, assetLoader, resourceLoader).use { road ->
                val baseline = EndlessTrack()
                road.update(baseline)
                road.show()
                val roadEntities = scene.entities.sortedArray()
                assertEquals(EndlessTrack.SECTION_COUNT, roadEntities.size)
                comparePoolOverRun(scene, baseline, roadEntities, road::update)

                val cityEntities = TrackCity(engine, scene, assets, assetLoader, resourceLoader).use { city ->
                    val decorated = EndlessTrack()
                    road.update(decorated)
                    city.update(decorated)
                    city.show()
                    val allEntities = scene.entities.sortedArray()
                    assertEquals(EndlessTrack.SECTION_COUNT * (CityLayout.PLACEMENTS_PER_SECTION + 1), allEntities.size)
                    comparePoolOverRun(scene, decorated, allEntities) { track ->
                        road.update(track)
                        city.update(track)
                    }

                    city.hide()
                    assertArrayEquals(roadEntities, scene.entities.sortedArray())
                    decorated.advance(22_500_000_000L)
                    road.update(decorated)
                    city.update(decorated)
                    city.show()
                    assertArrayEquals(allEntities, scene.entities.sortedArray())
                    allEntities.filterNot { it in roadEntities }
                }

                assertArrayEquals(roadEntities, scene.entities.sortedArray())
                assertEquals(roadEntities.size, scene.renderableCount)
                for (entity in cityEntities) assertFalse(renderableManager.hasComponent(entity))
                roadEntities
            }
            assertEquals(0, scene.entityCount)
            assertEquals(0, scene.renderableCount)
            for (entity in roadEntities) assertFalse(renderableManager.hasComponent(entity))
        } finally {
            engine.destroyScene(scene)
            resourceLoader.destroy()
            assetLoader.destroy()
            materials.destroyMaterials()
            materials.destroy()
            engine.destroy()
        }
    }

    private fun comparePoolOverRun(scene: Scene, track: EndlessTrack, entities: IntArray, update: (EndlessTrack) -> Unit) {
        repeat(40) {
            track.advance(3_000_000_000L)
            update(track)
            assertEquals(entities.size, scene.renderableCount)
            assertArrayEquals(entities, scene.entities.sortedArray())
        }
        assertEquals(1_200.0, track.distanceMeters, 0.0)
    }
}

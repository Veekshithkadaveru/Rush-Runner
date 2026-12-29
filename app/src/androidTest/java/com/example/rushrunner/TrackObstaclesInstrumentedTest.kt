package com.example.rushrunner

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.rushrunner.gameplay.Aabb
import com.example.rushrunner.gameplay.EndlessTrack
import com.example.rushrunner.gameplay.ObstacleCollisionChecker
import com.example.rushrunner.gameplay.ObstacleInstance
import com.example.rushrunner.gameplay.ObstacleType
import com.example.rushrunner.gameplay.TrackObstaclePatterns
import com.example.rushrunner.rendering.CollisionDebugOverlay
import com.example.rushrunner.rendering.TrackObstacles
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.ResourceLoader
import com.google.android.filament.gltfio.UbershaderProvider
import com.google.android.filament.utils.Utils
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrackObstaclesInstrumentedTest {
    @Test
    fun seededRoadRecyclesObstacleInstancesAndRestoresTheOpening() {
        Utils.init()
        val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
        val engine = Engine.create()
        val scene = engine.createScene()
        val renderableManager = engine.renderableManager
        val materials = UbershaderProvider(engine)
        val assetLoader = AssetLoader(engine, materials, EntityManager.get())
        val resourceLoader = ResourceLoader(engine)

        try {
            val track = EndlessTrack()
            val patterns = TrackObstaclePatterns()
            patterns.reset(track)
            val placements = patterns.obstacles
            val seenEntities = mutableSetOf<Int>()
            val seenTypeMixes = mutableSetOf<Map<ObstacleType, Int>>()

            TrackObstacles(
                engine, scene, assets, assetLoader, resourceLoader, patterns::poolSize,
            ).use { obstacles ->
                obstacles.update(placements)
                obstacles.show()
                val openingEntities = scene.entities.sortedArray()
                assertTrue(openingEntities.isNotEmpty())
                assertEquals(placements.count { it.active }, scene.renderableCount)
                seenEntities.addAll(openingEntities.asList())

                track.advance(2_200_000_000L)
                patterns.advance(track)
                assertTrue("The 22 m opening must leave every lane clear", placements.none {
                    it.active && it.z + it.type.halfDepthMeters >= -ObstacleCollisionChecker.RUNNER_HALF_DEPTH_METERS
                })

                repeat(40) { index ->
                    track.advance(if (index == 0) 800_000_000L else 3_000_000_000L)
                    patterns.advance(track)
                    patterns.recycle(track)
                    obstacles.update(placements)
                    val active = placements.filter { it.active }
                    assertEquals(
                        "renderables at section ${track.sectionLengthsTravelled}", active.size, scene.renderableCount,
                    )
                    assertEquals(active.size, scene.entityCount)
                    seenEntities.addAll(scene.entities.asList())
                    seenTypeMixes.add(active.groupingBy { it.type }.eachCount())
                }
                assertTrue("Expected multiple obstacle mixes", seenTypeMixes.size > 1)
                val poolCapacity = ObstacleType.entries.sumOf(patterns::poolSize)
                assertTrue("Scene entities must come from the fixed pool", seenEntities.size <= poolCapacity)

                val activeEntities = scene.entities.sortedArray()
                val runnerBounds = Aabb()
                ObstacleCollisionChecker().writeRunnerBounds(0f, 0f, 1.85f, runnerBounds)
                val debugEntities = CollisionDebugOverlay(
                    engine, scene, materials, placements.size,
                ).use { overlay ->
                    overlay.update(runnerBounds, runnerHitActive = true, placements)
                    overlay.show()
                    assertEquals(2 * activeEntities.size + 1, scene.renderableCount)
                    scene.entities.filterNot { it in activeEntities }
                }
                assertArrayEquals(activeEntities, scene.entities.sortedArray())
                for (entity in debugEntities) assertFalse(renderableManager.hasComponent(entity))

                obstacles.hide()
                assertEquals(0, scene.entityCount)
                obstacles.show()
                assertArrayEquals(activeEntities, scene.entities.sortedArray())

                obstacles.update(emptyList())
                assertEquals(0, scene.renderableCount)
                obstacles.hide()
                track.reset()
                patterns.reset(track)
                obstacles.update(placements)
                assertEquals(0, scene.entityCount)
                obstacles.show()
                assertArrayEquals(openingEntities, scene.entities.sortedArray())
            }

            assertEquals(0, scene.entityCount)
            assertEquals(0, scene.renderableCount)
            for (entity in seenEntities) assertFalse(renderableManager.hasComponent(entity))
        } finally {
            engine.destroyScene(scene)
            resourceLoader.destroy()
            assetLoader.destroy()
            materials.destroyMaterials()
            materials.destroy()
            engine.destroy()
        }
    }

    @Test
    fun debugOverlayHandlesShowHideAndStandaloneTeardown() {
        Utils.init()
        val engine = Engine.create()
        val scene = engine.createScene()
        val renderableManager = engine.renderableManager
        val materials = UbershaderProvider(engine)

        try {
            val obstacles = listOf(
                ObstacleInstance(0, ObstacleType.HURDLE, lane = -1, z = -24f),
                ObstacleInstance(1, ObstacleType.OVERHEAD_BAR, lane = 1, z = -26f),
            )
            val checker = ObstacleCollisionChecker()
            val runnerBounds = Aabb()
            checker.writeRunnerBounds(0f, 0f, 1.85f, runnerBounds)

            val debugEntities = CollisionDebugOverlay(
                engine, scene, materials, obstacles.size,
            ).use { overlay ->
                overlay.update(runnerBounds, runnerHitActive = false, obstacles)
                overlay.show()
                assertTrue(overlay.isVisible)
                val entities = scene.entities.sortedArray()
                assertEquals(1 + obstacles.size, entities.size)
                assertEquals(entities.size, scene.renderableCount)

                obstacles[0].active = false
                overlay.update(runnerBounds, runnerHitActive = false, obstacles)
                assertEquals(obstacles.size, scene.entityCount)
                assertEquals(obstacles.size, scene.renderableCount)

                obstacles[0].active = true
                overlay.update(runnerBounds, runnerHitActive = true, obstacles)
                assertArrayEquals(entities, scene.entities.sortedArray())

                overlay.hide()
                assertFalse(overlay.isVisible)
                assertEquals(0, scene.entityCount)
                assertEquals(0, scene.renderableCount)
                overlay.show()
                assertArrayEquals(entities, scene.entities.sortedArray())
                entities
            }

            assertEquals(0, scene.entityCount)
            assertEquals(0, scene.renderableCount)
            for (entity in debugEntities) assertFalse(renderableManager.hasComponent(entity))
        } finally {
            engine.destroyScene(scene)
            materials.destroyMaterials()
            materials.destroy()
            engine.destroy()
        }
    }
}

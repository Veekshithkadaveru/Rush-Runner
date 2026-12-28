package com.example.rushrunner

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.rushrunner.gameplay.Aabb
import com.example.rushrunner.gameplay.ObstacleCollisionChecker
import com.example.rushrunner.gameplay.ObstacleShowcase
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
    fun obstaclePoolAndDebugOverlayKeepFixedCountsAndReleaseCleanly() {
        Utils.init()
        val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
        val engine = Engine.create()
        val scene = engine.createScene()
        val renderableManager = engine.renderableManager
        val materials = UbershaderProvider(engine)
        val assetLoader = AssetLoader(engine, materials, EntityManager.get())
        val resourceLoader = ResourceLoader(engine)

        try {
            val showcase = ObstacleShowcase()
            val checker = ObstacleCollisionChecker()
            val runnerBounds = Aabb()
            checker.writeRunnerBounds(0f, 0f, 1.85f, runnerBounds)

            val obstacleEntities = TrackObstacles(
                engine, scene, assets, assetLoader, resourceLoader, showcase.obstacles,
            ).use { obstacles ->
                obstacles.update(showcase.obstacles)
                obstacles.show()
                val obstacleEntities = scene.entities.sortedArray()
                assertEquals(showcase.obstacles.size, obstacleEntities.size)
                assertEquals(showcase.obstacles.size, scene.renderableCount)

                repeat(40) {
                    showcase.advance(30f)
                    showcase.recyclePassed()
                    obstacles.update(showcase.obstacles)
                    assertEquals(obstacleEntities.size, scene.renderableCount)
                    assertArrayEquals(obstacleEntities, scene.entities.sortedArray())
                }

                obstacles.hide()
                assertEquals(0, scene.entityCount)
                assertEquals(0, scene.renderableCount)
                obstacles.show()
                assertArrayEquals(obstacleEntities, scene.entities.sortedArray())

                val debugEntities = CollisionDebugOverlay(
                    engine, scene, materials, showcase.obstacles.size,
                ).use { overlay ->
                    overlay.update(runnerBounds, runnerHitActive = false, showcase.obstacles)
                    overlay.show()
                    assertTrue(overlay.isVisible)
                    val combinedEntities = scene.entities.sortedArray()
                    assertEquals(showcase.obstacles.size + 1 + showcase.obstacles.size, combinedEntities.size)
                    assertEquals(combinedEntities.size, scene.renderableCount)

                    overlay.update(runnerBounds, runnerHitActive = true, showcase.obstacles)
                    assertEquals(combinedEntities.size, scene.entityCount)
                    assertEquals(combinedEntities.size, scene.renderableCount)
                    assertArrayEquals(combinedEntities, scene.entities.sortedArray())

                    showcase.advance(30f)
                    showcase.recyclePassed()
                    obstacles.update(showcase.obstacles)
                    overlay.update(runnerBounds, runnerHitActive = false, showcase.obstacles)
                    assertEquals(combinedEntities.size, scene.entityCount)
                    assertEquals(combinedEntities.size, scene.renderableCount)
                    assertArrayEquals(combinedEntities, scene.entities.sortedArray())

                    overlay.hide()
                    assertFalse(overlay.isVisible)
                    assertArrayEquals(obstacleEntities, scene.entities.sortedArray())
                    assertEquals(obstacleEntities.size, scene.renderableCount)

                    overlay.show()
                    assertArrayEquals(combinedEntities, scene.entities.sortedArray())
                    combinedEntities.filterNot { it in obstacleEntities }
                }

                assertArrayEquals(obstacleEntities, scene.entities.sortedArray())
                assertEquals(obstacleEntities.size, scene.renderableCount)
                for (entity in debugEntities) assertFalse(renderableManager.hasComponent(entity))

                obstacles.hide()
                assertEquals(0, scene.entityCount)
                obstacleEntities
            }

            assertEquals(0, scene.entityCount)
            assertEquals(0, scene.renderableCount)
            for (entity in obstacleEntities) assertFalse(renderableManager.hasComponent(entity))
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
            val showcase = ObstacleShowcase()
            val checker = ObstacleCollisionChecker()
            val runnerBounds = Aabb()
            checker.writeRunnerBounds(0f, 0f, 1.85f, runnerBounds)

            val debugEntities = CollisionDebugOverlay(
                engine, scene, materials, showcase.obstacles.size,
            ).use { overlay ->
                overlay.update(runnerBounds, runnerHitActive = false, showcase.obstacles)
                overlay.show()
                val entities = scene.entities.sortedArray()
                assertEquals(1 + showcase.obstacles.size, entities.size)
                assertEquals(1 + showcase.obstacles.size, scene.renderableCount)

                // Deactivating one obstacle drops its debug box cleanly without leaking.
                showcase.obstacles[0].active = false
                overlay.update(runnerBounds, runnerHitActive = false, showcase.obstacles)
                assertEquals(showcase.obstacles.size, scene.entityCount)
                assertEquals(showcase.obstacles.size, scene.renderableCount)

                showcase.obstacles[0].active = true
                overlay.update(runnerBounds, runnerHitActive = false, showcase.obstacles)
                assertArrayEquals(entities, scene.entities.sortedArray())

                overlay.hide()
                assertEquals(0, scene.entityCount)
                assertEquals(0, scene.renderableCount)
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

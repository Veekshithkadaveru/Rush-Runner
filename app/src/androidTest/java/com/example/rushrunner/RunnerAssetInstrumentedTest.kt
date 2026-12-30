package com.example.rushrunner

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.rushrunner.rendering.RunnerClip
import com.example.rushrunner.rendering.RunnerPosePlayer
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.ResourceLoader
import com.google.android.filament.gltfio.UbershaderProvider
import com.google.android.filament.utils.Utils
import java.nio.ByteBuffer
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
    fun riggedRunnerHasTheSkeletonStaticRestPoseAndAnimationClips() {
        val static = load("models/runner.glb")
        val rigged = load("models/runner_animated.glb")

        assertEquals(0, static.instance.skinCount)
        assertEquals(1, rigged.instance.skinCount)
        assertEquals(JOINTS.size, rigged.instance.getJointCountAt(0))
        assertEquals(JOINTS, rigged.instance.getJointsAt(0).map(rigged::getName).toSet())
        val animator = rigged.instance.animator
        val durations = (0 until animator.animationCount).associate { index ->
            animator.getAnimationName(index) to animator.getAnimationDuration(index)
        }
        assertEquals(RunnerClip.entries.map(RunnerClip::gltfName).toSet(), durations.keys)
        assertEquals(animator.animationCount, durations.size)
        assertTrue(durations.values.all { it.isFinite() && it > 0f })
        assertEquals("Idle duration", 4.00f, durations["Idle"] ?: -1f, 0.05f)
        assertEquals("Run duration", 0.60f, durations["Run"] ?: -1f, 0.02f)
        assertEquals("HeadphoneAdjust duration", 2.60f, durations["HeadphoneAdjust"] ?: -1f, 0.02f)
        assertEquals("LookAround duration", 3.40f, durations["LookAround"] ?: -1f, 0.02f)
        assertEquals("Stretch duration", 3.60f, durations["Stretch"] ?: -1f, 0.02f)
        assertEquals("Backflip duration", 1.50f, durations["Backflip"] ?: -1f, 0.02f)
        assertEquals("Victory duration", 2.00f, durations["Victory"] ?: -1f, 0.02f)
        assertEquals("Jump duration", 0.60f, durations["Jump"] ?: -1f, 0.002f)
        assertEquals("Land duration", 0.20f, durations["Land"] ?: -1f, 0.002f)
        assertEquals("Slide duration", 0.80f, durations["Slide"] ?: -1f, 0.002f)
        assertEquals("Hit duration", 32f / 30f, durations["Hit"] ?: -1f, 0.002f)
        assertEquals("HurdleHit duration", 40f / 30f, durations["HurdleHit"] ?: -1f, 0.002f)
        assertEquals("HurdleHitLeft duration", 40f / 30f, durations["HurdleHitLeft"] ?: -1f, 0.002f)
        assertEquals("HurdleAirHit duration", 43f / 30f, durations["HurdleAirHit"] ?: -1f, 0.002f)
        assertEquals("AirCrash duration", 35f / 30f, durations["AirCrash"] ?: -1f, 0.002f)
        for (index in 0 until animator.animationCount) {
            val duration = animator.getAnimationDuration(index)
            animator.applyAnimation(index, 0f)
            animator.applyAnimation(index, duration * 0.5f)
            animator.applyAnimation(index, duration)
            animator.updateBoneMatrices()
        }
        animator.updateBoneMatrices()

        assertEquals(static.renderableEntities.size, rigged.renderableEntities.size)
        assertArrayEquals(static.boundingBox.center, rigged.boundingBox.center, 1e-4f)
        assertArrayEquals(static.boundingBox.halfExtent, rigged.boundingBox.halfExtent, 1e-4f)
    }

    @Test
    fun backflipKeepsTheRootFixedAndTurnsFullyThroughInversion() {
        val rigged = load("models/runner_animated.glb")
        val animator = rigged.instance.animator
        val backflip = (0 until animator.animationCount).single { animator.getAnimationName(it) == "Backflip" }
        val transforms = engine.transformManager
        val joints = rigged.instance.getJointsAt(0).associateBy(rigged::getName)
        val pelvis = transforms.getInstance(joints.getValue("pelvis"))
        val root = transforms.getInstance(joints.getValue("root"))
        val pelvisMatrix = FloatArray(16)
        val rootMatrix = FloatArray(16)
        animator.applyAnimation(backflip, 0f)
        val startingRoot = transforms.getTransform(root, FloatArray(16))
        transforms.getTransform(pelvis, pelvisMatrix)
        var previousPitch = pitch(pelvisMatrix)
        var turn = 0.0
        val duration = animator.getAnimationDuration(backflip)
        val samples = 180
        for (sample in 1..samples) {
            animator.applyAnimation(backflip, duration * (sample.toFloat() / samples))
            animator.updateBoneMatrices()
            transforms.getTransform(root, rootMatrix)
            assertArrayEquals("Root at sample $sample", startingRoot, rootMatrix, 1e-4f)
            transforms.getTransform(pelvis, pelvisMatrix)
            val currentPitch = pitch(pelvisMatrix)
            val difference = previousPitch - currentPitch
            val step = Math.toDegrees(atan2(sin(difference), cos(difference)))
            if (turn in 20.0..340.0) {
                assertTrue("Backflip pitch reversed at sample $sample", step >= -0.01)
                assertTrue("Backflip pitch jumped at sample $sample", step < 15.0)
            }
            turn += step
            previousPitch = currentPitch
        }
        assertEquals("Total backward pitch", 360.0, turn, 3.0)
    }

    @Test
    fun gameplayClipsKeepTheRootFixedAndMatchAtTheHandoffs() {
        val rigged = load("models/runner_animated.glb")
        val animator = rigged.instance.animator
        val indices = (0 until animator.animationCount).associateBy(animator::getAnimationName)
        val transforms = engine.transformManager
        val joints = rigged.instance.getJointsAt(0).associate {
            rigged.getName(it) to transforms.getInstance(it)
        }
        val root = joints.getValue("root")
        val restRoot = transforms.getTransform(root, FloatArray(16))
        val matrix = FloatArray(16)

        for (clip in listOf("Jump", "Land", "Slide", "Hit", "HurdleHit", "HurdleHitLeft", "HurdleAirHit", "AirCrash")) {
            val index = indices.getValue(clip)
            val duration = animator.getAnimationDuration(index)
            for (sample in 0..60) {
                animator.applyAnimation(index, duration * (sample / 60f))
                assertArrayEquals("$clip root at sample $sample", restRoot, transforms.getTransform(root, matrix), 1e-4f)
            }
        }

        fun checkHandoff(source: String, destination: String, destinationTime: Float) {
            val sourceIndex = indices.getValue(source)
            animator.applyAnimation(sourceIndex, animator.getAnimationDuration(sourceIndex))
            val endPose = joints.mapValues { (_, joint) -> transforms.getTransform(joint, FloatArray(16)) }
            animator.applyAnimation(indices.getValue(destination), destinationTime)
            for ((name, joint) in joints) {
                assertArrayEquals("$source → $destination at $name", endPose.getValue(name), transforms.getTransform(joint, matrix), 1e-4f)
            }
        }

        checkHandoff("Jump", "Land", 0f)
        checkHandoff("Land", "Run", 11f / 30f)
        checkHandoff("Slide", "Run", 11f / 30f)
    }

    @Test
    fun transitionsKeepJointRotationsContinuous() {
        val rigged = load("models/runner_animated.glb")
        val transforms = engine.transformManager
        val joints = rigged.instance.getJointsAt(0).associate {
            rigged.getName(it) to transforms.getInstance(it)
        }
        val player = RunnerPosePlayer(rigged.instance.animator, transforms, joints.getValue("pelvis"))
        val initialRoot = transforms.getTransform(joints.getValue("root"), FloatArray(16))
        val previous = joints.mapValues { FloatArray(16) }
        val current = FloatArray(16)

        fun checkTransition(source: RunnerClip, destination: RunnerClip, startMillis: Int, interrupt: Boolean) {
            player.reset(source, paused = false)
            repeat(startMillis / 10) { player.playback.advance(10_000_000L) }
            player.apply()
            for ((name, instance) in joints) transforms.getTransform(instance, previous.getValue(name))

            player.playback.select(destination)
            val description = "${source.gltfName} → ${destination.gltfName} at ${startMillis} ms"
            // 240 Hz captures the inversion even when playback is slowed for inspection.
            for (frame in 0..70) {
                player.apply()
                for ((name, instance) in joints) {
                    transforms.getTransform(instance, current)
                    val before = previous.getValue(name)
                    val step = rotationStep(before, current)
                    assertTrue("$description, frame $frame, $name turned $step°", step < 20.0)
                    current.copyInto(before)
                    if (name == "root") assertArrayEquals("$description root", initialRoot, current, 1e-4f)
                }
                if (frame == 18 && interrupt) {
                    player.playback.select(RunnerClip.VICTORY)
                    player.apply()
                    for ((name, instance) in joints) {
                        transforms.getTransform(instance, current)
                        assertArrayEquals("$description interrupted at $name", previous.getValue(name), current, 1e-4f)
                    }
                }
                player.playback.advance(4_166_667L)
            }
            // This test updates the skin without frames that would normally drain the queue.
            engine.flushAndWait()
        }

        for (source in RunnerClip.entries) {
            val startMillis = when (source) {
                RunnerClip.BACKFLIP -> 580
                RunnerClip.LAND -> 70
                RunnerClip.JUMP -> 180
                else -> 400
            }
            for (destination in RunnerClip.entries) {
                if (source != destination) {
                    checkTransition(source, destination, startMillis, false)
                }
            }
        }
        for (offset in listOf(490, 530, 580, 630, 680, 720, 790)) {
            checkTransition(RunnerClip.BACKFLIP, RunnerClip.RUN, offset, true)
        }
    }

    private fun rotationStep(before: FloatArray, after: FloatArray): Double {
        var trace = 0.0
        for (column in 0..2) {
            for (row in 0..2) {
                val index = column * 4 + row
                trace += before[index].toDouble() * after[index]
            }
        }
        return Math.toDegrees(acos(((trace - 1.0) * 0.5).coerceIn(-1.0, 1.0)))
    }

    private fun pitch(matrix: FloatArray): Double = atan2(matrix[6].toDouble(), matrix[5].toDouble())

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

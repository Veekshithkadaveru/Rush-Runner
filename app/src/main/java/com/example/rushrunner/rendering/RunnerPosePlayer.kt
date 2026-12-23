package com.example.rushrunner.rendering

import com.google.android.filament.TransformManager
import com.google.android.filament.gltfio.Animator
import com.google.android.filament.utils.Quaternion
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Applies the controller's samples through Filament and publishes the resulting skin pose. */
internal class RunnerPosePlayer(
    private val animator: Animator,
    private val transforms: TransformManager,
    private val pelvis: Int,
    defaultClip: RunnerClip = RunnerClip.IDLE,
) {
    val playback = RunnerPlayback(
        animator.animationCount, animator::getAnimationName, animator::getAnimationDuration,
        defaultClip = defaultClip,
    )
    private val pelvisBlend = PelvisBlend()
    private val pelvisMatrix = FloatArray(16)
    private var mixingPelvis = false
    private var usingRestPose = false

    fun reset(clip: RunnerClip, paused: Boolean) {
        playback.reset(clip)
        playback.paused = paused
    }

    fun apply() {
        if (playback.sampleCount == 0) {
            if (!usingRestPose) animator.resetBoneMatrices()
            usingRestPose = true
            return
        }
        usingRestPose = false

        val needsContinuousPelvis = pelvis != 0 && hasOutgoingBackflip()
        if (needsContinuousPelvis) {
            if (!mixingPelvis) pelvisBlend.reset()
            for (sample in 0 until playback.sampleCount) {
                if (playback.weightAt(sample) == 0f) continue
                animator.applyAnimation(playback.indexAt(sample), timeSeconds(sample))
                transforms.getTransform(pelvis, pelvisMatrix)
                pelvisBlend.readSample(sample, pelvisMatrix)
            }
        }
        mixingPelvis = needsContinuousPelvis

        var accumulatedWeight = 0f
        // Filament blends an earlier sample into the pose already applied. Starting from the
        // newest sample lets a new transition pick up an interrupted blend in place.
        for (sample in playback.sampleCount - 1 downTo 0) {
            val weight = playback.weightAt(sample)
            if (weight == 0f) continue
            val index = playback.indexAt(sample)
            val time = timeSeconds(sample)
            if (accumulatedWeight == 0f) {
                animator.applyAnimation(index, time)
                if (mixingPelvis) pelvisBlend.beginBlend(sample)
            } else {
                val alpha = accumulatedWeight / (accumulatedWeight + weight)
                animator.applyCrossFade(index, time, alpha)
                if (mixingPelvis) pelvisBlend.blend(sample, playback.sampleIdAt(sample), alpha)
            }
            accumulatedWeight += weight
        }

        if (mixingPelvis) {
            transforms.getTransform(pelvis, pelvisMatrix)
            pelvisBlend.writeRotation(pelvisMatrix)
            transforms.setTransform(pelvis, pelvisMatrix)
        }
        animator.updateBoneMatrices()
    }

    private fun timeSeconds(sample: Int): Float = (playback.timeAt(sample) / NANOS_PER_SECOND).toFloat()

    private fun hasOutgoingBackflip(): Boolean {
        for (sample in 0 until playback.sampleCount - 1) {
            if (playback.clipAt(sample) == RunnerClip.BACKFLIP && playback.weightAt(sample) > 0f) return true
        }
        return false
    }
}

/**
 * Keep the pelvis on a continuous quaternion path when a Backflip fade outlives the shortest arc.
 * Other joints, and the pelvis translation, use Filament's cross-fade.
 */
private class PelvisBlend {
    private class Layer {
        val previousSource = Quaternion()
        val previousTarget = Quaternion()
        val tangent = Quaternion()
        var sampleId = 0L
    }

    private val samples = Array(MAX_BLEND_SAMPLES) { Quaternion() }
    private val layers = Array(MAX_BLEND_SAMPLES) { Layer() }
    private val rotation = Quaternion()

    fun reset() {
        for (layer in layers) layer.sampleId = 0L
    }

    fun readSample(sample: Int, matrix: FloatArray) {
        samples[sample].readRotation(matrix)
    }

    fun beginBlend(sample: Int) {
        rotation.copyFrom(samples[sample])
    }

    fun blend(sample: Int, sampleId: Long, alpha: Float) {
        val source = samples[sample]
        val layer = layers[sample]
        if (layer.sampleId == sampleId) {
            // q and -q encode the same pose. Keep the signs continuous across animation samples,
            // so crossing a relative angle of 180 degrees does not reverse an in-progress blend.
            if (source.dot(layer.previousSource) < 0f) source.scale(-1f)
            if (rotation.dot(layer.previousTarget) < 0f) rotation.scale(-1f)
        } else {
            if (source.dot(rotation) < 0f) rotation.scale(-1f)
            layer.sampleId = sampleId
        }
        layer.previousSource.copyFrom(source)
        layer.previousTarget.copyFrom(rotation)

        val dot = source.dot(rotation).coerceIn(-1f, 1f)
        if (dot > 0.9995f) {
            rotation.mix(source, 1f - alpha, rotation, alpha)
        } else {
            val x = rotation.x - dot * source.x
            val y = rotation.y - dot * source.y
            val z = rotation.z - dot * source.z
            val w = rotation.w - dot * source.w
            val length = sqrt(x * x + y * y + z * z + w * w)
            // An exact antipodal sample has no unique tangent. Continue using the prior arc.
            if (length > 1e-5f) layer.tangent.setComponents(x / length, y / length, z / length, w / length)
            val angle = acos(dot) * alpha
            rotation.mix(source, cos(angle), layer.tangent, sin(angle))
        }
        rotation.scale(1f / sqrt(rotation.dot(rotation)))
    }

    fun writeRotation(matrix: FloatArray) {
        val (x, y, z, w) = rotation
        // The runner's clip validator guarantees unit joint scale.
        matrix[0] = 1f - 2f * (y * y + z * z)
        matrix[1] = 2f * (x * y + z * w)
        matrix[2] = 2f * (x * z - y * w)
        matrix[4] = 2f * (x * y - z * w)
        matrix[5] = 1f - 2f * (x * x + z * z)
        matrix[6] = 2f * (y * z + x * w)
        matrix[8] = 2f * (x * z + y * w)
        matrix[9] = 2f * (y * z - x * w)
        matrix[10] = 1f - 2f * (x * x + y * y)
    }
}

private fun Quaternion.readRotation(matrix: FloatArray) {
    val xx = matrix[0]
    val yy = matrix[5]
    val zz = matrix[10]
    val trace = xx + yy + zz
    when {
        trace > 0f -> {
            val s = 2f * sqrt(trace + 1f)
            setComponents((matrix[6] - matrix[9]) / s, (matrix[8] - matrix[2]) / s, (matrix[1] - matrix[4]) / s, s / 4f)
        }
        xx > yy && xx > zz -> {
            val s = 2f * sqrt(1f + xx - yy - zz)
            setComponents(s / 4f, (matrix[4] + matrix[1]) / s, (matrix[8] + matrix[2]) / s, (matrix[6] - matrix[9]) / s)
        }
        yy > zz -> {
            val s = 2f * sqrt(1f + yy - xx - zz)
            setComponents((matrix[4] + matrix[1]) / s, s / 4f, (matrix[9] + matrix[6]) / s, (matrix[8] - matrix[2]) / s)
        }
        else -> {
            val s = 2f * sqrt(1f + zz - xx - yy)
            setComponents((matrix[8] + matrix[2]) / s, (matrix[9] + matrix[6]) / s, s / 4f, (matrix[1] - matrix[4]) / s)
        }
    }
    scale(1f / sqrt(dot(this)))
}

private fun Quaternion.setComponents(x: Float, y: Float, z: Float, w: Float) {
    this.x = x
    this.y = y
    this.z = z
    this.w = w
}

private fun Quaternion.copyFrom(other: Quaternion) = setComponents(other.x, other.y, other.z, other.w)

private fun Quaternion.dot(other: Quaternion): Float = x * other.x + y * other.y + z * other.z + w * other.w

private fun Quaternion.scale(factor: Float) = setComponents(x * factor, y * factor, z * factor, w * factor)

private fun Quaternion.mix(a: Quaternion, weightA: Float, b: Quaternion, weightB: Float) = setComponents(
    a.x * weightA + b.x * weightB,
    a.y * weightA + b.y * weightB,
    a.z * weightA + b.z * weightB,
    a.w * weightA + b.w * weightB,
)

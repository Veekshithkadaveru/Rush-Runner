package com.example.rushrunner.rendering

import com.example.rushrunner.gameplay.ObstacleType
import com.example.rushrunner.gameplay.RunnerImpact
import com.example.rushrunner.gameplay.RunnerMovement
import com.example.rushrunner.gameplay.RunnerMovement.Transition
import kotlin.math.roundToLong
import kotlin.random.Random

internal enum class RunnerClip(
    val gltfName: String,
    val looping: Boolean,
    val secondaryIdle: Boolean = false,
) {
    IDLE("Idle", looping = true),
    RUN("Run", looping = true),
    HEADPHONE_ADJUST("HeadphoneAdjust", looping = false, secondaryIdle = true),
    LOOK_AROUND("LookAround", looping = false, secondaryIdle = true),
    STRETCH("Stretch", looping = false, secondaryIdle = true),
    BACKFLIP("Backflip", looping = false),
    VICTORY("Victory", looping = false, secondaryIdle = true),
    JUMP("Jump", looping = false),
    LAND("Land", looping = false),
    SLIDE("Slide", looping = false),
    HIT("Hit", looping = false),
    HURDLE_HIT("HurdleHit", looping = false),
    AIR_CRASH("AirCrash", looping = false),
    HURDLE_HIT_LEFT("HurdleHitLeft", looping = false),
    HURDLE_AIR_HIT("HurdleAirHit", looping = false);

    val isAirHit: Boolean
        get() = this == AIR_CRASH || this == HURDLE_AIR_HIT

    val isHurdleHit: Boolean
        get() = this == HURDLE_HIT || this == HURDLE_HIT_LEFT || this == HURDLE_AIR_HIT

    val isHit: Boolean
        get() = this == HIT || this == AIR_CRASH || isHurdleHit
}

internal enum class PreviewSpeed(val multiplier: Double) {
    QUARTER(0.25),
    HALF(0.5),
    NORMAL(1.0),
    FAST(1.5),
    DOUBLE(2.0),
}

internal const val NANOS_PER_SECOND = 1_000_000_000.0
internal const val MAX_FRAME_NANOS = 50_000_000L
internal const val MAX_BLEND_SAMPLES = 8

internal fun findRunnerClip(clip: RunnerClip, count: Int, nameAt: (Int) -> String): Int? {
    return (0 until count).firstOrNull { nameAt(it) == clip.gltfName }
}

internal fun animationDurationNanos(durationSeconds: Float): Long =
    if (durationSeconds.isFinite()) (durationSeconds * NANOS_PER_SECOND).roundToLong() else 0L

internal fun advanceLoop(playheadNanos: Long, elapsedNanos: Long, durationNanos: Long): Long {
    return (playheadNanos + elapsedNanos.coerceIn(0L, MAX_FRAME_NANOS)) % durationNanos
}

/** Clip and transition clocks for the rigged runner. All times are in nanoseconds. */
internal class RunnerPlayback(
    count: Int,
    nameAt: (Int) -> String,
    durationAt: (Int) -> Float,
    private val random: Random = Random.Default,
    private val defaultClip: RunnerClip = RunnerClip.IDLE,
) {
    private val indices = IntArray(RunnerClip.entries.size) { -1 }
    private val durations = LongArray(RunnerClip.entries.size)
    private val secondaryClips: List<RunnerClip>
    private val clips = arrayOfNulls<RunnerClip>(MAX_BLEND_SAMPLES)
    private val playheads = LongArray(MAX_BLEND_SAMPLES)
    private val sourceWeights = FloatArray(MAX_BLEND_SAMPLES)
    private val sampleIds = LongArray(MAX_BLEND_SAMPLES)
    private var lastSampleId = 0L
    private var elapsedBlendNanos = 0L
    private var blendDurationNanos = STANDARD_BLEND_NANOS
    private var pendingClip: RunnerClip? = null
    private var lastAutomaticIdle = -1

    var sampleCount = 0
        private set
    var idleRemainingNanos = 0L
        private set
    var speed = PreviewSpeed.NORMAL
    var paused = false

    val activeClip: RunnerClip?
        get() = if (sampleCount > 0) clips[sampleCount - 1] else null

    init {
        for (clip in RunnerClip.entries) {
            val index = findRunnerClip(clip, count, nameAt) ?: continue
            val duration = animationDurationNanos(durationAt(index))
            if (duration > 0L) {
                indices[clip.ordinal] = index
                durations[clip.ordinal] = duration
            }
        }
        secondaryClips = RunnerClip.entries.filter { it.secondaryIdle && isAvailable(it) }
        reset()
    }

    fun reset(clip: RunnerClip = defaultClip) {
        sampleCount = 0
        pendingClip = null
        startClip(resolve(clip))
    }

    fun select(clip: RunnerClip) {
        pendingClip = null
        startClip(resolve(clip))
    }

    fun clipAt(sample: Int): RunnerClip = checkNotNull(clips[sample])
    fun indexAt(sample: Int): Int = indices[clipAt(sample).ordinal]
    fun timeAt(sample: Int): Long = playheads[sample]
    fun sampleIdAt(sample: Int): Long = sampleIds[sample]

    fun weightAt(sample: Int): Float {
        if (sampleCount == 1) return 1f
        val progress = elapsedBlendNanos.toFloat() / blendDurationNanos
        val targetWeight = (progress * progress * (3f - 2f * progress)).coerceIn(0f, 1f)
        return if (sample == sampleCount - 1) targetWeight else sourceWeights[sample] * (1f - targetWeight)
    }

    fun advance(elapsedNanos: Long) {
        if (paused || sampleCount == 0) return
        val realStep = elapsedNanos.coerceIn(0L, MAX_FRAME_NANOS)
        val animationStep = (realStep * speed.multiplier).roundToLong()
        val wasBlending = sampleCount > 1
        advanceSamples(animationStep)
        val clip = activeClip ?: return
        if (!clip.looping && playheads[sampleCount - 1] == durations[clip.ordinal]) {
            if (pendingClip == null && isAvailable(RunnerClip.IDLE)) startClip(RunnerClip.IDLE)
        } else if (clip == RunnerClip.IDLE && !wasBlending && secondaryClips.isNotEmpty()) {
            idleRemainingNanos -= realStep
            if (idleRemainingNanos <= 0L) playSecondaryIdle()
        }
    }

    fun advanceTrack(
        elapsedNanos: Long,
        flightProgress: Float,
        transition: Transition = Transition.NONE,
        slideElapsedNanos: Long = -1L,
    ) {
        if (paused || activeClip?.isHit == true) return

        when (transition) {
            Transition.NONE -> Unit
            Transition.JUMP -> if (isAvailable(RunnerClip.JUMP)) {
                startClip(RunnerClip.JUMP, blendNanos = TAKEOFF_BLEND_NANOS)
            }
            Transition.LAND -> reset(RunnerClip.LAND)
            // The first Slide pose already fits the lowered collider.
            Transition.SLIDE_START -> if (isAvailable(RunnerClip.SLIDE)) reset(RunnerClip.SLIDE)
            Transition.SLIDE_END -> if (activeClip == RunnerClip.SLIDE) resumeRunAtContact()
        }
        if (sampleCount == 0) return

        var step = elapsedNanos.coerceIn(0L, MAX_FRAME_NANOS)
        if (activeClip == RunnerClip.LAND) {
            val remaining = durations[RunnerClip.LAND.ordinal] - playheads[sampleCount - 1]
            if (step >= remaining) {
                resumeRunAtContact()
                step -= remaining
            }
        }
        advanceSamples(step)
        if (activeClip == RunnerClip.JUMP) {
            val duration = durations[RunnerClip.JUMP.ordinal]
            playheads[sampleCount - 1] = (duration.toDouble() * flightProgress).roundToLong()
        } else if (activeClip == RunnerClip.SLIDE && slideElapsedNanos >= 0L) {
            playheads[sampleCount - 1] = mapSlideClipTime(
                slideElapsedNanos = slideElapsedNanos,
                clipDurationNanos = durations[RunnerClip.SLIDE.ordinal],
            )
        }
    }

    fun startTrackHit(impact: RunnerImpact) {
        if (activeClip?.isHit == true) return
        val hurdle = impact.obstacle.type == ObstacleType.HURDLE
        val clip = when {
            hurdle && impact.wasAirborne && isAvailable(RunnerClip.HURDLE_AIR_HIT) -> RunnerClip.HURDLE_AIR_HIT
            impact.wasAirborne && isAvailable(RunnerClip.AIR_CRASH) -> RunnerClip.AIR_CRASH
            hurdle && isAvailable(RunnerClip.HURDLE_HIT_LEFT) && leftFootSupportsRun() -> RunnerClip.HURDLE_HIT_LEFT
            hurdle && isAvailable(RunnerClip.HURDLE_HIT) -> RunnerClip.HURDLE_HIT
            isAvailable(RunnerClip.HIT) -> RunnerClip.HIT
            else -> return
        }
        pendingClip = null
        if (sampleCount == MAX_BLEND_SAMPLES) {
            reset(clip)
        } else {
            val blendNanos = when {
                clip.isAirHit -> impact.fallDurationNanos.coerceIn(MIN_AIR_HIT_BLEND_NANOS, HIT_BLEND_NANOS)
                clip.isHurdleHit -> HURDLE_HIT_BLEND_NANOS
                else -> HIT_BLEND_NANOS
            }
            startClip(clip, blendNanos = blendNanos)
        }
    }

    private fun leftFootSupportsRun(): Boolean {
        val sample = (0 until sampleCount).maxByOrNull(::weightAt) ?: return false
        if (clipAt(sample) != RunnerClip.RUN) return false

        // The Run loop reaches left midstance at frame 2 and right midstance at frame 11 of 18.
        val phase = timeAt(sample).toDouble() / durations[RunnerClip.RUN.ordinal]
        return phase < 6.5 / 18.0 || phase >= 15.5 / 18.0
    }

    /** Keep the contact pose during the blend and hold the last pose for the result screen. */
    fun advanceTrackHit(impact: RunnerImpact): Boolean {
        val clip = activeClip ?: return impact.hasLanded
        if (!clip.isHit) return impact.hasLanded
        val duration = durations[clip.ordinal]
        if (!paused) {
            if (sampleCount > 1) {
                elapsedBlendNanos = impact.elapsedNanos
                if (elapsedBlendNanos >= blendDurationNanos) finishBlend()
            }
            // The first eight air frames reach for the road and end at physical touchdown.
            val contactTime = if (clip.isAirHit) minOf(AIR_CONTACT_NANOS, duration) else 0L
            val airTime = (contactTime * impact.fallProgress).roundToLong()
            val groundElapsed = if (clip.isAirHit) impact.groundedNanos else impact.elapsedNanos
            val groundTime = if (clip.isHurdleHit) {
                hurdleFallTime(groundElapsed, duration - contactTime)
            } else {
                groundElapsed
            }
            playheads[sampleCount - 1] = (airTime + groundTime).coerceAtMost(duration)
        }
        return impact.hasLanded && timeAt(sampleCount - 1) == duration
    }

    private fun hurdleFallTime(elapsedNanos: Long, durationNanos: Long): Long {
        // Play the trip and collapse twice as fast. The final six frames still hold for 0.20 s.
        val motionNanos = (durationNanos - 200_000_000L).coerceAtLeast(0L)
        val quickMotionNanos = (motionNanos + 1L) / 2L
        return if (elapsedNanos < quickMotionNanos) {
            elapsedNanos * 2L
        } else {
            motionNanos + (elapsedNanos - quickMotionNanos)
        }
    }

    /**
     * Maps the 0.60 s low-slide and 0.20 s recovery sections of the Slide clip across
     * [RunnerMovement.SLIDE_LOW_DURATION_NANOS] and [RunnerMovement.SLIDE_RECOVERY_DURATION_NANOS]
     * while preserving crisp entry/gather/recovery pacing.
     */
    private fun mapSlideClipTime(slideElapsedNanos: Long, clipDurationNanos: Long): Long {
        val lowEnd = RunnerMovement.SLIDE_LOW_DURATION_NANOS
        val totalEnd = RunnerMovement.SLIDE_DURATION_NANOS
        val clipLowEnd = (clipDurationNanos * 3L) / 4L
        val elapsed = slideElapsedNanos.coerceIn(0L, totalEnd)
        return when {
            elapsed <= SLIDE_ENTRY_REAL_NANOS -> {
                val clipEntry = (clipLowEnd * SLIDE_ENTRY_CLIP_FRACTION).roundToLong()
                (clipEntry * elapsed) / SLIDE_ENTRY_REAL_NANOS
            }
            elapsed < lowEnd - SLIDE_GATHER_REAL_NANOS -> {
                val clipEntry = (clipLowEnd * SLIDE_ENTRY_CLIP_FRACTION).roundToLong()
                val clipGatherStart = (clipLowEnd * SLIDE_GATHER_CLIP_FRACTION).roundToLong()
                val holdSpan = (lowEnd - SLIDE_GATHER_REAL_NANOS) - SLIDE_ENTRY_REAL_NANOS
                val progress = (elapsed - SLIDE_ENTRY_REAL_NANOS).toDouble() / holdSpan
                clipEntry + ((clipGatherStart - clipEntry) * progress).roundToLong()
            }
            elapsed < lowEnd -> {
                val clipGatherStart = (clipLowEnd * SLIDE_GATHER_CLIP_FRACTION).roundToLong()
                val progress = (elapsed - (lowEnd - SLIDE_GATHER_REAL_NANOS)).toDouble() / SLIDE_GATHER_REAL_NANOS
                clipGatherStart + ((clipLowEnd - clipGatherStart) * progress).roundToLong()
            }
            else -> {
                val recoverySpan = (totalEnd - lowEnd).coerceAtLeast(1L)
                val progress = (elapsed - lowEnd).toDouble() / recoverySpan
                clipLowEnd + ((clipDurationNanos - clipLowEnd) * progress).roundToLong()
            }
        }.coerceIn(0L, clipDurationNanos)
    }

    private fun resumeRunAtContact() {
        reset(RunnerClip.RUN)
        if (activeClip == RunnerClip.RUN) {
            // Land and Slide both end at Run's frame 11 at 30 fps.
            playheads[0] = RUN_CONTACT_NANOS % durations[RunnerClip.RUN.ordinal]
        }
    }

    private fun advanceSamples(animationStep: Long) {
        for (sample in 0 until sampleCount) {
            val clip = clipAt(sample)
            val duration = durations[clip.ordinal]
            val nextTime = playheads[sample] + animationStep
            playheads[sample] = if (clip.looping) nextTime % duration else nextTime.coerceAtMost(duration)
        }
        if (sampleCount > 1) {
            elapsedBlendNanos += animationStep
            if (elapsedBlendNanos >= blendDurationNanos) finishBlend()
        }
    }

    private fun isAvailable(clip: RunnerClip): Boolean = indices[clip.ordinal] >= 0

    private fun resolve(clip: RunnerClip): RunnerClip? = when {
        isAvailable(clip) -> clip
        isAvailable(defaultClip) -> defaultClip
        isAvailable(RunnerClip.IDLE) -> RunnerClip.IDLE
        else -> null
    }

    private fun startClip(clip: RunnerClip?, blendNanos: Long = STANDARD_BLEND_NANOS) {
        idleRemainingNanos = if (clip == RunnerClip.IDLE && secondaryClips.isNotEmpty()) {
            IDLE_INTERVAL_NANOS
        } else {
            0L
        }
        if (clip == null) {
            sampleCount = 0
            return
        }

        if (sampleCount > 1 && elapsedBlendNanos == 0L) {
            // No displayed pose includes the new target yet. Replace it with the latest request.
            writeTarget(clip, sampleCount - 1)
            return
        }
        if (sampleCount == MAX_BLEND_SAMPLES) {
            // Bound native blend work when requests arrive faster than a frame can display them.
            pendingClip = clip
            return
        }
        val interrupting = sampleCount > 1
        // Rebase from the currently visible blend so the next transition starts at that same pose.
        for (sample in 0 until sampleCount) sourceWeights[sample] = weightAt(sample)
        writeTarget(clip, sampleCount)
        blendDurationNanos = if (interrupting) minOf(blendNanos, INTERRUPT_BLEND_NANOS) else blendNanos
    }

    private fun writeTarget(clip: RunnerClip, position: Int) {
        clips[position] = clip
        playheads[position] = 0L
        sampleIds[position] = ++lastSampleId
        sampleCount = position + 1
        elapsedBlendNanos = 0L
    }

    private fun finishBlend() {
        val last = sampleCount - 1
        clips[0] = clips[last]
        playheads[0] = playheads[last]
        sampleIds[0] = sampleIds[last]
        sampleCount = 1
        elapsedBlendNanos = 0L
        val next = pendingClip
        pendingClip = null
        if (next != null) startClip(next, blendNanos = INTERRUPT_BLEND_NANOS)
    }

    private fun playSecondaryIdle() {
        val count = secondaryClips.size
        val index = when {
            count == 1 -> 0
            lastAutomaticIdle < 0 -> random.nextInt(count)
            else -> {
                val choice = random.nextInt(count - 1)
                if (choice < lastAutomaticIdle) choice else choice + 1
            }
        }
        lastAutomaticIdle = index
        startClip(secondaryClips[index])
    }

    private companion object {
        const val STANDARD_BLEND_NANOS = 270_000_000L
        const val INTERRUPT_BLEND_NANOS = 200_000_000L
        const val TAKEOFF_BLEND_NANOS = 80_000_000L
        const val HIT_BLEND_NANOS = 80_000_000L
        const val HURDLE_HIT_BLEND_NANOS = 55_000_000L
        const val MIN_AIR_HIT_BLEND_NANOS = 40_000_000L
        const val AIR_CONTACT_NANOS = 266_666_667L
        const val RUN_CONTACT_NANOS = 366_666_667L
        const val IDLE_INTERVAL_NANOS = 5_000_000_000L
        const val SLIDE_ENTRY_REAL_NANOS = 110_000_000L
        const val SLIDE_GATHER_REAL_NANOS = 110_000_000L
        const val SLIDE_ENTRY_CLIP_FRACTION = 0.28
        const val SLIDE_GATHER_CLIP_FRACTION = 0.75
    }
}

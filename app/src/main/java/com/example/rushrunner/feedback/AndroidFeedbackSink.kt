package com.example.rushrunner.feedback

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.example.rushrunner.gameplay.FeedbackCue
import com.example.rushrunner.gameplay.FeedbackSink
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/**
 * Plays lightweight, original synthesized sound effects using static [AudioTrack] buffers
 * and restrained one-shot haptics via [Vibrator]. Suspends and releases cleanly on pause/teardown.
 */
internal class AndroidFeedbackSink(context: Context) : FeedbackSink {
    private val appContext = context.applicationContext
    private val audioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_GAME)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    private val tracks = arrayOfNulls<AudioTrack>(FeedbackCue.entries.size)
    private val vibrator: Vibrator? = resolveVibrator(appContext)
    private var released = false

    init {
        for (cue in FeedbackCue.entries) {
            tracks[cue.ordinal] = createStaticTrack(cue)
        }
    }

    override fun playSound(cue: FeedbackCue) {
        if (released) return
        val track = tracks[cue.ordinal] ?: return
        runCatching {
            if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                track.stop()
            }
            track.reloadStaticData()
            track.play()
        }
    }

    override fun playHaptic(cue: FeedbackCue) {
        if (released) return
        val vib = vibrator ?: return
        if (!vib.hasVibrator()) return
        val (durationMs, amplitude) = when (cue) {
            FeedbackCue.JUMP -> 18L to 90
            FeedbackCue.PICKUP -> 12L to 110
            FeedbackCue.IMPACT -> 65L to 210
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vib.vibrate(VibrationEffect.createOneShot(durationMs, amplitude))
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(durationMs)
            }
        }
    }

    override fun suspend() {
        for (track in tracks) {
            runCatching {
                if (track != null && track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                    track.flush()
                    track.stop()
                }
            }
        }
        runCatching { vibrator?.cancel() }
    }

    override fun release() {
        if (released) return
        released = true
        suspend()
        for (index in tracks.indices) {
            val track = tracks[index]
            tracks[index] = null
            runCatching { track?.release() }
        }
    }

    private fun createStaticTrack(cue: FeedbackCue): AudioTrack? = runCatching {
        val pcm = synthesizePcm(cue)
        val byteSize = pcm.size * 2
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE_HZ)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        AudioTrack.Builder()
            .setAudioAttributes(audioAttributes)
            .setAudioFormat(format)
            .setBufferSizeInBytes(byteSize)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
            .apply {
                write(pcm, 0, pcm.size)
                setVolume(volumeFor(cue))
            }
    }.getOrNull()

    private fun volumeFor(cue: FeedbackCue): Float = when (cue) {
        FeedbackCue.JUMP -> 0.45f
        FeedbackCue.PICKUP -> 0.48f
        FeedbackCue.IMPACT -> 0.58f
    }

    private fun synthesizePcm(cue: FeedbackCue): ShortArray = when (cue) {
        FeedbackCue.JUMP -> synthesizeJump()
        FeedbackCue.PICKUP -> synthesizePickup()
        FeedbackCue.IMPACT -> synthesizeImpact()
    }

    private fun synthesizeJump(): ShortArray {
        val sampleCount = (SAMPLE_RATE_HZ * 0.12).toInt()
        val samples = ShortArray(sampleCount)
        var phase = 0.0
        for (i in 0 until sampleCount) {
            val t = i.toDouble() / sampleCount
            val freq = 240.0 + 300.0 * t
            phase += 2.0 * PI * freq / SAMPLE_RATE_HZ
            val envelope = attackEnvelope(i, attackSamples = 160) * exp(-4.0 * t)
            val tone = 0.78 * sin(phase) + 0.22 * sin(2.0 * phase)
            samples[i] = (tone * envelope * MAX_AMPLITUDE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return samples
    }

    private fun synthesizePickup(): ShortArray {
        val sampleCount = (SAMPLE_RATE_HZ * 0.15).toInt()
        val split = (sampleCount * 0.36).toInt()
        val samples = ShortArray(sampleCount)
        var phase = 0.0
        for (i in 0 until sampleCount) {
            val t = i.toDouble() / sampleCount
            val freq = if (i < split) 880.0 else 1_318.5
            phase += 2.0 * PI * freq / SAMPLE_RATE_HZ
            val envelope = attackEnvelope(i, attackSamples = 90) * exp(-3.8 * t)
            val tone = 0.80 * sin(phase) + 0.20 * sin(2.0 * phase)
            samples[i] = (tone * envelope * MAX_AMPLITUDE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return samples
    }

    private fun synthesizeImpact(): ShortArray {
        val sampleCount = (SAMPLE_RATE_HZ * 0.22).toInt()
        val samples = ShortArray(sampleCount)
        val noise = Random(13)
        var phase = 0.0
        for (i in 0 until sampleCount) {
            val t = i.toDouble() / sampleCount
            val freq = 145.0 * exp(-2.8 * t) + 42.0
            phase += 2.0 * PI * freq / SAMPLE_RATE_HZ
            val envelope = attackEnvelope(i, attackSamples = 60) * exp(-5.2 * t)
            val noiseBurst = if (t < 0.16) (noise.nextDouble() * 2.0 - 1.0) * (1.0 - t / 0.16) * 0.32 else 0.0
            val tone = 0.82 * sin(phase) + noiseBurst
            samples[i] = (tone * envelope * MAX_AMPLITUDE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return samples
    }

    private fun attackEnvelope(index: Int, attackSamples: Int): Double =
        if (index < attackSamples) index.toDouble() / attackSamples else 1.0

    private fun resolveVibrator(context: Context): Vibrator? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            manager?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }.getOrNull()

    private companion object {
        const val SAMPLE_RATE_HZ = 22_050
        const val MAX_AMPLITUDE = 18_000.0
    }
}

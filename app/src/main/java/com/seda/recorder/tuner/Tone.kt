package com.seda.recorder.tuner

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import androidx.annotation.StringRes
import com.seda.recorder.R
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

internal const val HIGHEST_REFERENCE_PITCH = 127
internal val referenceOctaves = -1..(HIGHEST_REFERENCE_PITCH / 12 - 1)

/** All MIDI notes in an octave, with optional half steps between adjacent keys. */
internal fun referencePitches(octave: Int, quarterTones: Boolean): List<Float> {
    val steps = if (quarterTones) 2 else 1
    val first = (octave + 1) * 12 * steps
    val last = minOf(first + 12 * steps - 1, HIGHEST_REFERENCE_PITCH * steps)
    return (first..last).map { it.toFloat() / steps }
}

enum class ReferenceVoice(
    @StringRes val label: Int,
    internal val partials: List<Double>,
    internal val attack: Double,
    internal val decay: Double? = null,
    internal val breath: Float = 0f,
) {
    PIANO(R.string.piano, listOf(1.0, 0.52, 0.31, 0.14, 0.09, 0.04), attack = 0.006, decay = 0.65),
    NEY(R.string.ney, listOf(1.0, 0.18, 0.27, 0.07, 0.06, 0.03), attack = 0.065, breath = 0.08f),
    VIOLIN(R.string.violin, listOf(1.0, 0.78, 0.43, 0.54, 0.33, 0.18, 0.15, 0.09), attack = 0.045),
    TAR(R.string.tar, listOf(1.0, 0.75, 0.62, 0.42, 0.41, 0.24, 0.19, 0.13), attack = 0.004, decay = 0.34),
}

/** Generates a single reference pitch with the selected instrument's harmonic balance and envelope. */
internal class ReferenceTone(frequency: Float, private val rate: Int, private val voice: ReferenceVoice?) {
    // Extra partials help very low notes come through phone speakers.
    private val harmonics = maxOf(voice?.partials?.size ?: 6, ceil(200f / frequency).toInt())
    private val weights = (1..harmonics).takeWhile { it * frequency < rate * 0.4f }.map { harmonic ->
        val partials = voice?.partials
        if (partials == null) 1.0 / harmonic else partials.getOrNull(harmonic - 1) ?: partials.last() * partials.size / harmonic
    }
    private val level = 0.6 / weights.sum()
    private val step = 2 * PI * frequency / rate
    private val attackFrames = rate * (voice?.attack ?: 0.02)
    private val decayFrames = voice?.decay?.let { rate * it }
    private val end = decayFrames?.let { (4 * it).toLong() } ?: Long.MAX_VALUE
    private var frame = 0L
    private var lastNoise = 0f

    /** Fills the next block and returns the number of frames, or zero after a plucked or struck note. */
    fun fill(block: FloatArray): Int {
        val count = minOf(block.size.toLong(), end - frame).toInt()
        val breath = voice?.breath ?: 0f
        for (i in 0 until count) {
            var sample = 0.0
            for (partial in weights.indices) sample += weights[partial] * sin(step * (partial + 1) * frame)
            var envelope = min(1.0, frame / attackFrames)
            if (decayFrames != null) envelope *= exp(-frame / decayFrames) * min(1.0, (end - frame) / (rate * 0.04))
            var air = 0f
            if (breath > 0) {
                val noise = Random.nextFloat() - 0.5f
                air = (noise - lastNoise) * breath
                lastNoise = noise
            }
            block[i] = ((sample * level + air) * envelope).toFloat()
            frame++
        }
        return count
    }
}

/** Plays a reference pitch by ear. Sustained sounds play until cancelled. */
suspend fun playTone(frequency: Float, voice: ReferenceVoice? = null) = withContext(Dispatchers.IO) {
    val rate = 48000
    val track = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
        .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
        .setBufferSizeInBytes(rate / 5 * 4)
        .build()
    try {
        track.play()
        val block = FloatArray(rate / 50)
        val tone = ReferenceTone(frequency, rate, voice)
        while (currentCoroutineContext().isActive) {
            val frames = tone.fill(block)
            if (frames == 0 || track.write(block, 0, frames, AudioTrack.WRITE_BLOCKING) < 0) break
        }
        track.pause()
        track.flush()
    } finally {
        track.release()
    }
}

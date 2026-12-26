package com.seda.recorder.sound

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Everything that changes the sound on its way into the file. */
data class SoundSettings(
    val gainDb: Float = 0f,
    val lowCut: Boolean = false,
    val autoLevel: Boolean = false,
    val limiter: Boolean = true,
    val eq: EqSettings = EqSettings(),
)

/** Applies [SoundSettings] in order: gain, low cut, equalizer, automatic level, limiter. */
class SoundChain(private val sampleRate: Int, private val channels: Int) {
    private val filters = FilterChain(channels)
    private val leveler = AutoLevel(sampleRate, channels)
    private val limiter = Limiter(sampleRate, channels)
    private var settings = SoundSettings()
    private var gain = 1f

    fun set(next: SoundSettings) {
        if (next == settings) return
        settings = next
        val lowCut = if (next.lowCut) {
            listOf(Coefficients.design(FilterType.LOW_CUT, 90.0, 0.0, 0.71, sampleRate))
        } else {
            emptyList()
        }
        filters.set(lowCut + Equalizer.design(next.eq, sampleRate))
        if (!next.autoLevel) leveler.reset()
    }

    /** Changes [samples] in place. With the limiter on, sound comes out a few milliseconds later. */
    fun process(samples: FloatArray, frames: Int) {
        val target = 10f.pow(settings.gainDb / 20)
        if (gain != 1f || target != 1f) {
            val step = (target - gain) / frames.coerceAtLeast(1)
            for (frame in 0 until frames) {
                gain += step
                for (channel in 0 until channels) samples[frame * channels + channel] *= gain
            }
            gain = target
        }
        filters.process(samples, frames)
        if (settings.autoLevel) leveler.process(samples, frames)
        if (settings.limiter) limiter.process(samples, frames)
    }
}

/** Slowly raises quiet voices and lowers loud ones, like a hand on the volume knob. Leaves silence alone. */
class AutoLevel(sampleRate: Int, private val channels: Int) {
    private val meter = 1 - exp(-1f / (0.3f * sampleRate))
    private val rise = 1 - exp(-1f / (3f * sampleRate))
    private val fall = 1 - exp(-1f / (0.15f * sampleRate))
    private var power = 0f
    private var gain = 1f

    fun reset() {
        gain = 1f
    }

    fun process(samples: FloatArray, frames: Int) {
        for (frame in 0 until frames) {
            var sum = 0f
            for (channel in 0 until channels) sum += samples[frame * channels + channel].let { it * it }
            power += (sum / channels - power) * meter
            if (power > QUIET) {
                val wanted = kotlin.math.sqrt(TARGET / power).coerceIn(0.15f, 16f)
                gain += (wanted - gain) * (if (wanted < gain) fall else rise)
            }
            for (channel in 0 until channels) samples[frame * channels + channel] *= gain
        }
    }

    private companion object {
        const val TARGET = 0.01f // -20 dB
        const val QUIET = 3e-6f // -55 dB: only room noise, not worth turning up
    }
}

/**
 * Keeps peaks below -1 dB without distortion. It looks 5 ms ahead, so the volume is already down
 * when the peak arrives.
 */
class Limiter(sampleRate: Int, private val channels: Int) {
    private val ahead = max(1, sampleRate / 200)
    private val delay = FloatArray(ahead * channels)
    private val needed = FloatArray(ahead) { 1f } // the gain each waiting frame needs
    private val smooth = FloatArray(ahead) { 1f }
    private var smoothSum = ahead.toDouble()
    private var held = 1f
    private var at = 0
    private val release = 1 - exp(-1f / (0.08f * sampleRate))

    fun process(samples: FloatArray, frames: Int) {
        for (frame in 0 until frames) {
            val start = frame * channels
            var peak = 0f
            for (channel in 0 until channels) peak = max(peak, abs(samples[start + channel]))
            needed[at] = if (peak > CEILING) CEILING / peak else 1f

            var lowest = 1f
            if (peak > CEILING || held < 0.99999f) for (value in needed) lowest = min(lowest, value)
            held = min(lowest, held + (1 - held) * release)
            smoothSum += held - smooth[at]
            smooth[at] = held
            val gain = (smoothSum / ahead).toFloat()

            val next = (at + 1) % ahead
            for (channel in 0 until channels) {
                delay[at * channels + channel] = samples[start + channel]
                samples[start + channel] = (delay[next * channels + channel] * gain).coerceIn(-CEILING, CEILING)
            }
            at = next
        }
        // Tiny rounding errors would otherwise add up over hours.
        smoothSum = smooth.sumOf { it.toDouble() }
    }

    companion object {
        const val CEILING = 0.891f // -1 dB
    }
}

fun decibels(amplitude: Float): Float = 20 * log10(max(amplitude, 1e-7f))

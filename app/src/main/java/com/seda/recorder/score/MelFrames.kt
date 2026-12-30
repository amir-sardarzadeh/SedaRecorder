package com.seda.recorder.score

import com.seda.recorder.sound.Fft
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The picture of a sound that the networks look at: how loud each of [bands] pitch ranges is, many times
 * a second. The ranges follow the ear and are laid out exactly as when the networks were trained.
 */
class MelFrames(
    rate: Int, private val size: Int, private val hop: Int, val bands: Int, low: Double, high: Double,
    /** True adds up energy and gives every band the same weight, false adds up loudness. */
    private val energy: Boolean,
) {
    private val fft = Fft(size)
    private val window = FloatArray(size) { (0.5 - 0.5 * cos(2 * PI * it / size)).toFloat() }
    private val first = IntArray(bands)
    private val weights: Array<FloatArray>

    init {
        val from = toMel(low)
        val to = toMel(high)
        val edges = DoubleArray(bands + 2) { toHertz(from + (to - from) * it / (bands + 1)) }
        weights = Array(bands) { band ->
            val a = edges[band]
            val b = edges[band + 1]
            val c = edges[band + 2]
            fun weight(bin: Int): Float {
                val hz = bin.toDouble() * rate / size
                val height = max(0.0, min((hz - a) / (b - a), (c - hz) / (c - b)))
                return (if (energy) height * 2 / (c - a) else height).toFloat()
            }
            val start = (a * size / rate).toInt()
            val end = min((c * size / rate).toInt() + 1, size / 2)
            first[band] = start
            FloatArray(end - start + 1) { weight(start + it) }
        }
    }

    fun count(samples: Int) = samples / hop + 1

    /** Writes [count] frames, beginning with frame number [from]. Frames outside of the sound stay 0. */
    fun fill(sound: FloatArray, from: Int, count: Int, out: FloatArray = FloatArray(count * bands)): FloatArray {
        val re = FloatArray(size)
        val im = FloatArray(size)
        val half = size / 2
        val power = FloatArray(half + 1)
        val total = count(sound.size)
        fun load(frame: Int, into: FloatArray) {
            if (frame !in 0 until total) return into.fill(0f)
            val start = frame * hop - half
            for (i in 0 until size) into[i] = window[i] * mirrored(sound, start + i)
        }
        var at = 0
        while (at < count) {
            // Two frames fit into one transform, as its real and its imaginary part.
            load(from + at, re)
            load(from + at + 1, im)
            fft.transform(re, im)
            for (second in 0..1) {
                val row = at + second
                if (row >= count) break
                for (k in 0..half) {
                    val m = (size - k) and (size - 1)
                    val a = if (second == 0) re[k] + re[m] else im[k] + im[m]
                    val b = if (second == 0) im[k] - im[m] else re[m] - re[k]
                    val p = (a * a + b * b) / 4
                    power[k] = if (energy) p else sqrt(p)
                }
                for (band in 0 until bands) {
                    val w = weights[band]
                    var sum = 0f
                    for (i in w.indices) sum += w[i] * power[first[band] + i]
                    out[row * bands + band] = sum
                }
            }
            at += 2
        }
        return out
    }

    private fun mirrored(sound: FloatArray, index: Int): Float {
        val last = sound.size - 1
        val i = if (index < 0) -index else if (index > last) 2 * last - index else index
        return if (i in 0..last) sound[i] else 0f
    }

    private companion object {
        // The scale of Slaney's Auditory Toolbox: straight up to 1000 Hz, then in equal ratios.
        const val STEP = 200.0 / 3
        const val BEND = 1000.0
        val RATIO = ln(6.4) / 27

        fun toMel(hz: Double) = if (hz < BEND) hz / STEP else BEND / STEP + ln(hz / BEND) / RATIO
        fun toHertz(mel: Double) = if (mel < BEND / STEP) mel * STEP else BEND * exp(RATIO * (mel - BEND / STEP))
    }
}

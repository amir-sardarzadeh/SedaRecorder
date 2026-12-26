package com.seda.recorder.sound

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

enum class FilterType { LOW_CUT, LOW_SHELF, PEAK, HIGH_SHELF, HIGH_CUT }

/** One second-order filter, from Robert Bristow-Johnson's Audio EQ Cookbook. */
class Coefficients(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double) {

    fun decibelsAt(frequency: Double, sampleRate: Int): Double {
        val w = 2 * PI * frequency / sampleRate
        val c1 = cos(w); val s1 = sin(w)
        val c2 = cos(2 * w); val s2 = sin(2 * w)
        val top = square(b0 + b1 * c1 + b2 * c2) + square(b1 * s1 + b2 * s2)
        val bottom = square(1 + a1 * c1 + a2 * c2) + square(a1 * s1 + a2 * s2)
        return 10 * log10((top / bottom).coerceAtLeast(1e-30))
    }

    companion object {
        fun design(type: FilterType, frequency: Double, gainDb: Double, q: Double, sampleRate: Int): Coefficients {
            val w = 2 * PI * frequency.coerceIn(1.0, sampleRate * 0.499) / sampleRate
            val c = cos(w)
            val alpha = sin(w) / (2 * q)
            val a = 10.0.pow(gainDb / 40)
            val root = 2 * sqrt(a) * alpha
            return when (type) {
                FilterType.LOW_CUT ->
                    scaled((1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + alpha, -2 * c, 1 - alpha)
                FilterType.HIGH_CUT ->
                    scaled((1 - c) / 2, 1 - c, (1 - c) / 2, 1 + alpha, -2 * c, 1 - alpha)
                FilterType.PEAK ->
                    scaled(1 + alpha * a, -2 * c, 1 - alpha * a, 1 + alpha / a, -2 * c, 1 - alpha / a)
                FilterType.LOW_SHELF -> scaled(
                    a * ((a + 1) - (a - 1) * c + root), 2 * a * ((a - 1) - (a + 1) * c),
                    a * ((a + 1) - (a - 1) * c - root),
                    (a + 1) + (a - 1) * c + root, -2 * ((a - 1) + (a + 1) * c), (a + 1) + (a - 1) * c - root,
                )
                FilterType.HIGH_SHELF -> scaled(
                    a * ((a + 1) + (a - 1) * c + root), -2 * a * ((a - 1) + (a + 1) * c),
                    a * ((a + 1) + (a - 1) * c - root),
                    (a + 1) - (a - 1) * c + root, 2 * ((a - 1) - (a + 1) * c), (a + 1) - (a - 1) * c - root,
                )
            }
        }

        private fun scaled(b0: Double, b1: Double, b2: Double, a0: Double, a1: Double, a2: Double) =
            Coefficients(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)

        private fun square(x: Double) = x * x
    }
}

/** A chain of filters that keeps its memory when the coefficients change, so live changes don't click. */
class FilterChain(private val channels: Int) {
    private var filters: List<Coefficients> = emptyList()
    private var memory = DoubleArray(0)

    fun set(next: List<Coefficients>) {
        if (next.size != filters.size) memory = DoubleArray(next.size * channels * 2)
        filters = next
    }

    fun process(samples: FloatArray, frames: Int) {
        for ((index, f) in filters.withIndex()) {
            for (channel in 0 until channels) {
                val at = (index * channels + channel) * 2
                var z1 = memory[at]
                var z2 = memory[at + 1]
                var i = channel
                repeat(frames) {
                    val x = samples[i].toDouble()
                    val y = f.b0 * x + z1
                    z1 = f.b1 * x - f.a1 * y + z2
                    z2 = f.b2 * x - f.a2 * y
                    samples[i] = y.toFloat()
                    i += channels
                }
                // Values this small are inaudible, and very slow for some processors.
                memory[at] = if (z1 < 1e-20 && z1 > -1e-20) 0.0 else z1
                memory[at + 1] = if (z2 < 1e-20 && z2 > -1e-20) 0.0 else z2
            }
        }
    }
}

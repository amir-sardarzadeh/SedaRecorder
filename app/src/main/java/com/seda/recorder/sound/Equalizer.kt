package com.seda.recorder.sound

import kotlin.math.abs
import kotlin.math.sqrt

/** A movable point of the "Curve" equalizer. */
data class EqBand(
    val type: FilterType,
    val frequency: Float,
    val gain: Float = 0f,
    val q: Float = 1f,
    val on: Boolean = true,
) {
    val hasGain get() = type != FilterType.LOW_CUT && type != FilterType.HIGH_CUT

    /** False when the band wouldn't change the sound. */
    val audible get() = on && (!hasGain || abs(gain) > 0.04f)
}

enum class EqMode { BANDS, CURVE }

/** Flat until the user changes it. Both modes keep their own settings, so switching loses nothing. */
data class EqSettings(
    val on: Boolean = true,
    val mode: EqMode = EqMode.BANDS,
    val bands: List<Float> = List(Equalizer.FREQUENCIES.size) { 0f },
    val curve: List<EqBand> = Equalizer.FLAT_CURVE,
) {
    val isFlat: Boolean
        get() = when (mode) {
            EqMode.BANDS -> bands.all { abs(it) < 0.04f }
            EqMode.CURVE -> curve.none { it.audible }
        }
    val active get() = on && !isFlat

    fun flat() = if (mode == EqMode.BANDS) copy(bands = bands.map { 0f }) else copy(curve = Equalizer.FLAT_CURVE)
}

object Equalizer {
    const val MAX_GAIN = 18f

    /** The 31 standard third-octave bands, which cover everything people can hear. */
    val FREQUENCIES = floatArrayOf(
        20f, 25f, 31.5f, 40f, 50f, 63f, 80f, 100f, 125f, 160f, 200f, 250f, 315f, 400f, 500f, 630f, 800f,
        1000f, 1250f, 1600f, 2000f, 2500f, 3150f, 4000f, 5000f, 6300f, 8000f, 10000f, 12500f, 16000f, 20000f,
    )

    /** The same set of points as Audition's parametric equalizer. */
    val FLAT_CURVE = listOf(
        EqBand(FilterType.LOW_CUT, 60f, q = 0.71f, on = false),
        EqBand(FilterType.LOW_SHELF, 100f, q = 0.71f),
        EqBand(FilterType.PEAK, 200f),
        EqBand(FilterType.PEAK, 500f),
        EqBand(FilterType.PEAK, 1200f),
        EqBand(FilterType.PEAK, 3000f),
        EqBand(FilterType.PEAK, 6000f),
        EqBand(FilterType.HIGH_SHELF, 10000f, q = 0.71f),
        EqBand(FilterType.HIGH_CUT, 16000f, q = 0.71f, on = false),
    )

    private const val BAND_Q = 4.32 // one third of an octave wide
    private const val TEST_GAIN = 6.0

    fun design(settings: EqSettings, sampleRate: Int): List<Coefficients> {
        if (!settings.active) return emptyList()
        val highest = sampleRate * 0.46
        return when (settings.mode) {
            EqMode.CURVE -> settings.curve.filter { it.audible && it.frequency < highest }.map {
                Coefficients.design(it.type, it.frequency.toDouble(), it.gain.toDouble(), it.q.toDouble(), sampleRate)
            }
            EqMode.BANDS -> {
                val used = FREQUENCIES.indices.filter { FREQUENCIES[it] < highest }
                val frequencies = DoubleArray(used.size) { FREQUENCIES[used[it]].toDouble() }
                val wanted = DoubleArray(used.size) { settings.bands[used[it]].toDouble() }
                val gains = bandGains(frequencies, wanted, sampleRate)
                frequencies.indices.filter { abs(gains[it]) > 0.01 }.map { peak(frequencies[it], gains[it], sampleRate) }
            }
        }
    }

    fun decibelsAt(filters: List<Coefficients>, frequency: Double, sampleRate: Int): Double =
        filters.sumOf { it.decibelsAt(frequency, sampleRate) }

    /**
     * Neighbouring bands overlap, so setting three of them to +6 dB would really give about +10.
     * This finds the gains that together produce what the sliders show.
     */
    private fun bandGains(frequencies: DoubleArray, wanted: DoubleArray, sampleRate: Int): DoubleArray {
        val n = frequencies.size
        val gains = wanted.copyOf()
        repeat(4) {
            // How far each band reaches depends on its gain, so measure with the current guess and refine.
            val reach = Array(n) { row ->
                DoubleArray(n) { column ->
                    val gain = if (abs(gains[column]) < 0.5) TEST_GAIN else gains[column]
                    peak(frequencies[column], gain, sampleRate).decibelsAt(frequencies[row], sampleRate) / gain
                }
            }
            solve(reach, wanted).copyInto(gains)
            for (i in 0 until n) gains[i] = gains[i].coerceIn(-30.0, 30.0)
        }
        return gains
    }

    private fun peak(frequency: Double, gain: Double, sampleRate: Int) =
        Coefficients.design(FilterType.PEAK, frequency, gain, BAND_Q * sqrt(0.5), sampleRate)

    /** Gaussian elimination. The matrix is close to diagonal, so this is well behaved. */
    private fun solve(matrix: Array<DoubleArray>, right: DoubleArray): DoubleArray {
        val n = right.size
        val a = Array(n) { matrix[it].copyOf() }
        val x = right.copyOf()
        for (column in 0 until n) {
            val pivot = (column until n).maxBy { abs(a[it][column]) }
            a[column] = a[pivot].also { a[pivot] = a[column] }
            x[column] = x[pivot].also { x[pivot] = x[column] }
            for (row in column + 1 until n) {
                val factor = a[row][column] / a[column][column]
                if (factor == 0.0) continue
                for (k in column until n) a[row][k] -= factor * a[column][k]
                x[row] -= factor * x[column]
            }
        }
        for (row in n - 1 downTo 0) {
            for (k in row + 1 until n) x[row] -= a[row][k] * x[k]
            x[row] /= a[row][row]
        }
        return x
    }
}

/** Ready-made settings. Each one is only a starting point for the user's own. */
enum class EqPreset(val gains: Map<Float, Float>) {
    FLAT(emptyMap()),
    VOICE(mapOf(20f to -18f, 40f to -14f, 63f to -8f, 100f to -3f, 160f to 0f, 250f to -2f, 400f to -2f, 800f to 0f, 2000f to 2f, 3150f to 4f, 5000f to 3f, 8000f to 1f, 20000f to 0f)),
    SINGING(mapOf(20f to -18f, 50f to -10f, 80f to -4f, 125f to 0f, 200f to 1f, 315f to -2f, 500f to -1f, 1000f to 0f, 3150f to 2f, 5000f to 2f, 10000f to 3f, 16000f to 3f, 20000f to 2f)),
    LECTURE(mapOf(20f to -18f, 80f to -15f, 125f to -8f, 200f to -4f, 400f to -1f, 1000f to 2f, 2500f to 5f, 4000f to 5f, 6300f to 2f, 10000f to -3f, 20000f to -12f)),
    INSTRUMENT(mapOf(20f to -6f, 40f to 0f, 80f to 2f, 160f to 1f, 400f to -2f, 1000f to 0f, 4000f to 2f, 8000f to 2f, 20000f to 2f)),
    LESS_HISS(mapOf(20f to 0f, 3150f to 0f, 5000f to -3f, 8000f to -8f, 12500f to -14f, 20000f to -18f)),
    LESS_RUMBLE(mapOf(20f to -18f, 50f to -18f, 80f to -12f, 125f to -5f, 200f to 0f, 20000f to 0f));

    fun bands(): List<Float> {
        if (gains.isEmpty()) return List(Equalizer.FREQUENCIES.size) { 0f }
        val points = gains.toList().sortedBy { it.first }
        return Equalizer.FREQUENCIES.map { f ->
            val after = points.first { it.first >= f }
            val before = points.last { it.first <= f }
            if (after.first == before.first) after.second else {
                val share = kotlin.math.ln(f / before.first) / kotlin.math.ln(after.first / before.first)
                before.second + (after.second - before.second) * share
            }
        }
    }
}

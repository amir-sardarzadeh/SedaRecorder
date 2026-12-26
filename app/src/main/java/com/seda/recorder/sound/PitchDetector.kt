package com.seda.recorder.sound

import kotlin.math.sqrt

/**
 * Finds the note in a voice or a single instrument with the McLeod pitch method: it looks for the
 * delay after which the sound repeats itself. Unlike picking the loudest frequency, that isn't fooled
 * by overtones and is accurate to about a hundredth of a semitone.
 */
class PitchDetector(private val sampleRate: Int, private val lowest: Float = 40f, private val highest: Float = 2200f) {
    /** How many samples [detect] looks at. */
    val window: Int = Integer.highestOneBit((sampleRate * 0.06f).toInt()) * 2

    private val fft = Fft(window * 2)
    private val re = FloatArray(window * 2)
    private val im = FloatArray(window * 2)
    private val match = FloatArray(window / 2 + 2)

    /** How clearly the last sound had a pitch: about 1 for a held note, under 0.6 for noise. */
    var clarity = 0f
        private set

    /** Returns the frequency in Hz, or 0 when there is no clear note. */
    fun detect(samples: FloatArray): Float {
        clarity = 0f
        var energy = 0.0
        var mean = 0f
        for (i in 0 until window) mean += samples[i]
        mean /= window
        for (i in 0 until window) {
            re[i] = samples[i] - mean
            energy += re[i] * re[i]
        }
        if (energy / window < SILENCE) return 0f
        re.fill(0f, window)
        im.fill(0f)
        fft.transform(re, im)
        for (i in re.indices) {
            re[i] = re[i] * re[i] + im[i] * im[i]
            im[i] = 0f
        }
        fft.transform(re, im)
        val scale = 1f / re.size

        // Same as in detect's first loop, but re now holds how well the sound matches itself at each delay.
        var both = 2 * energy
        val longest = minOf(match.size - 1, (sampleRate / lowest).toInt() + 1)
        match[0] = 1f
        for (delay in 1..longest) {
            val first = samples[delay - 1] - mean
            val last = samples[window - delay] - mean
            both -= first * first + last * last
            match[delay] = if (both > 1e-9) (2 * re[delay] * scale / both).toFloat() else 0f
        }

        // The highest point of every hump after the first dip.
        val shortest = (sampleRate / highest).toInt().coerceAtLeast(2)
        var delay = 1
        while (delay < longest && match[delay] > 0) delay++
        var best = 0f
        var from = delay
        while (from < longest) {
            val peak = nextPeak(from, longest) ?: break
            if (peak.at >= shortest) best = maxOf(best, peak.height)
            from = peak.end
        }
        if (best < 0.5f) return 0f

        // The first hump that is nearly as good is the real period; later ones are multiples of it.
        from = delay
        while (from < longest) {
            val peak = nextPeak(from, longest) ?: break
            if (peak.at >= shortest && peak.height >= best * 0.9f) {
                clarity = peak.height.coerceAtMost(1f)
                val frequency = sampleRate / (peak.at + peak.shift)
                return if (clarity >= CLEAR) frequency else 0f
            }
            from = peak.end
        }
        return 0f
    }

    /** The true top lies between two samples, [shift] away from the highest one. */
    private class Peak(val at: Int, val end: Int, val shift: Float, val height: Float)

    private fun nextPeak(from: Int, longest: Int): Peak? {
        var i = from
        while (i < longest && match[i] <= 0) i++
        if (i >= longest) return null
        var top = i
        while (i < longest && match[i] > 0) {
            if (match[i] > match[top]) top = i
            i++
        }
        // A hump that is still rising at the edge isn't a peak.
        if (top >= longest - 1) return null
        val a = match[top - 1]
        val b = match[top]
        val c = match[top + 1]
        val curve = a - 2 * b + c
        val shift = if (curve < 0) (a - c) / (2 * curve) else 0f
        return Peak(top, i, shift, b - (a - c) * shift / 4)
    }

    private companion object {
        const val SILENCE = 1e-6 // -60 dB
        const val CLEAR = 0.8f
    }
}

internal fun rms(samples: FloatArray, count: Int): Float {
    var sum = 0f
    for (i in 0 until count) sum += samples[i] * samples[i]
    return sqrt(sum / count)
}

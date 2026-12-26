package com.seda.recorder.sound

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin

/** Changes the sample rate of a mono stream, as speech recognition needs 16 kHz. */
class Resampler(private val from: Int, private val to: Int) {
    private val cutoff = min(1.0, to.toDouble() / from) * 0.94
    private val reach = (HALF / cutoff).toInt() + 1
    private var history = FloatArray(reach * 2 + 1)
    private var kept = reach // starts with silence, so the first sample has something before it
    private var position = 0.0 // of the next output, counted from history[reach]
    private var output = FloatArray(0)

    /** Returns the converted samples; read [count] of them. */
    var count = 0
        private set

    fun process(samples: FloatArray, frames: Int): FloatArray {
        if (from == to) {
            count = frames
            return samples
        }
        if (history.size < kept + frames) history = history.copyOf(kept + frames)
        samples.copyInto(history, kept, 0, frames)
        kept += frames
        val step = from.toDouble() / to
        val most = ((kept - reach) / step).toInt() + 2
        if (output.size < most) output = FloatArray(most)
        count = 0
        while (true) {
            val center = floor(position).toInt() + reach
            if (center + reach >= kept) break
            val part = position - floor(position)
            var sum = 0.0
            for (i in -reach + 1..reach) sum += history[center + i] * kernel(i - part)
            output[count++] = sum.toFloat()
            position += step
        }
        val used = floor(position).toInt()
        history.copyInto(history, 0, used, kept)
        kept -= used
        position -= used
        return output
    }

    private val table = DoubleArray(HALF * STEPS + 2) { i ->
        val x = i.toDouble() / STEPS
        val wave = if (i == 0) 1.0 else sin(PI * x) / (PI * x)
        wave * (0.5 + 0.5 * cos(PI * x / HALF))
    }

    private fun kernel(distance: Double): Double {
        val x = abs(distance) * cutoff * STEPS
        val i = x.toInt()
        if (i >= HALF * STEPS) return 0.0
        return (table[i] + (table[i + 1] - table[i]) * (x - i)) * cutoff
    }

    private companion object {
        const val HALF = 12
        const val STEPS = 256
    }
}

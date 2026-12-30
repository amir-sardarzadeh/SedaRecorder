package com.seda.recorder.score

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.ln1p
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** How likely a beat, and the first beat of a bar, is at every fiftieth of a second. */
class Pulse(val beat: FloatArray, val bar: FloatArray)

/** The beats of a piece in seconds. [bars] tells for each how likely a bar begins there. */
class Beats(val times: FloatArray, val bars: FloatArray, /** 0 when there is no steady beat, 1 when it is clear. */ val sure: Float)

/** Finds the beat. The network is the small version of "Beat This!" by Foscarin, Schlüter and Widmer (2024). */
class BeatEar(private val networks: Networks) {
    /** [sound] has 22050 samples a second. */
    fun listen(sound: FloatArray, progress: Progress = {}): Pulse {
        val mel = MelFrames(RATE, 1024, RATE / PER_SECOND, BANDS, 30.0, 11000.0, energy = false)
        val total = mel.count(sound.size)
        val beat = FloatArray(total)
        val bar = FloatArray(total)
        networks.open("beats.onnx").use { network ->
            val picture = FloatArray(FRAMES * BANDS)
            for (from in 0 until total step FRAMES - 2 * EDGE) {
                progress(from.toFloat() / total)
                mel.fill(sound, from - EDGE, FRAMES, picture)
                for (i in picture.indices) picture[i] = ln1p(1000f / 32f * picture[i]) // 32 is the root of the frame size
                val (beats, bars) = network.run(picture, 1, FRAMES.toLong(), BANDS.toLong())
                for (i in 0 until min(FRAMES - 2 * EDGE, total - from)) {
                    beat[from + i] = 1 / (1 + exp(-beats[i + EDGE]))
                    bar[from + i] = 1 / (1 + exp(-bars[i + EDGE]))
                }
            }
        }
        progress(1f)
        return Pulse(beat, bar)
    }

    companion object {
        const val RATE = 22050
        const val PER_SECOND = 50
        private const val BANDS = 128
        private const val FRAMES = 1500
        private const val EDGE = 20
    }
}

/**
 * Picks the most likely row of beats: they should lie where the network heard some, and the tempo should
 * not jump. This is the usual "bar pointer" model (Whiteley 2006, Krebs and Böck 2015), solved with Viterbi.
 */
fun findBeats(pulse: Pulse, slowest: Float = 56f, fastest: Float = 215f, loyalty: Float = 60f): Beats {
    val frames = pulse.beat.size
    val shortest = (60f * BeatEar.PER_SECOND / fastest).toInt()
    val longest = (60f * BeatEar.PER_SECOND / slowest).roundToInt()
    val none = Beats(FloatArray(0), FloatArray(0), 0f)
    if (frames < longest * 2 || pulse.beat.max() < 0.1f) return none

    // A state is a tempo, given as frames per beat, and how many frames of the beat have passed.
    val tempos = longest - shortest + 1
    val begin = IntArray(tempos + 1)
    for (i in 0 until tempos) begin[i + 1] = begin[i] + shortest + i
    var now = FloatArray(begin[tempos])
    var next = FloatArray(begin[tempos])
    val from = Array(frames) { ByteArray(tempos) }
    val change = Array(tempos) { a -> FloatArray(tempos) { b -> -loyalty * abs((shortest + b).toFloat() / (shortest + a) - 1) } }
    for (frame in 0 until frames) {
        val p = pulse.beat[frame].coerceIn(1e-4f, 1 - 1e-4f)
        val on = ln(p)
        val off = ln((1 - p) / 15)
        for (tempo in 0 until tempos) {
            val start = begin[tempo]
            val length = shortest + tempo
            for (i in length - 1 downTo 1) next[start + i] = now[start + i - 1] + off
            var best = Float.NEGATIVE_INFINITY
            var bestTempo = 0
            for (old in 0 until tempos) {
                val score = now[begin[old + 1] - 1] + change[old][tempo]
                if (score > best) { best = score; bestTempo = old }
            }
            next[start] = best + on
            from[frame][tempo] = bestTempo.toByte()
            // The beat of a slow tempo may take a little longer than one frame.
            if (length > 32) next[start + 1] += on - off
        }
        val t = now; now = next; next = t
    }
    val state = now.indices.maxBy { now[it] }
    var tempo = (0 until tempos).last { begin[it] <= state }
    val found = mutableListOf<Int>()
    var frame = frames - 1
    var passed = state - begin[tempo]
    while (frame - passed >= 0) {
        frame -= passed
        found += frame
        tempo = from[frame][tempo].toInt()
        passed = shortest + tempo - 1
        frame--
        if (frame < 0) break
    }
    found.reverse()

    // Beats before the first sound and after the last one are only counted on.
    fun strength(at: Int, values: FloatArray) = (max(at - 2, 0)..min(at + 2, frames - 1)).maxOf { values[it] }
    val heard = found.map { strength(it, pulse.beat) }
    val a = heard.indexOfFirst { it > 0.2f }
    val b = heard.indexOfLast { it > 0.2f }
    if (a < 0 || b - a < 3) return none
    val beats = found.subList(a, b + 1)
    val sure = heard.subList(a, b + 1).count { it > 0.4f }.toFloat() / beats.size
    val times = FloatArray(beats.size) { i ->
        val center = (max(beats[i] - 2, 0)..min(beats[i] + 2, frames - 1)).maxBy { pulse.beat[it] }
        (if (pulse.beat[center] > 0.2f) center else beats[i]).toFloat() / BeatEar.PER_SECOND
    }

    return Beats(times, FloatArray(beats.size) { strength(beats[it], pulse.bar) }, sure)
}

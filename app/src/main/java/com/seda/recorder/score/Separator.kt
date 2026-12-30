package com.seda.recorder.score

import com.seda.recorder.sound.Fft
import com.seda.recorder.sound.Resampler
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Two channels at 44100 samples a second. */
class Stereo(val left: FloatArray, val right: FloatArray) {
    val size get() = left.size
}

/** A sound that is kept small, so that several minutes of several parts fit into the memory. */
class Tape(private val rate: Int, private val from: Int = Separator.RATE) {
    private val resampler = Resampler(from, rate)
    private var samples = ShortArray(rate * 30)
    private var size = 0

    fun add(sound: FloatArray, count: Int = sound.size) {
        val out = resampler.process(sound, count)
        val more = resampler.count
        if (size + more > samples.size) samples = samples.copyOf(max(size + more, samples.size * 3 / 2))
        for (i in 0 until more) samples[size + i] = (out[i] * 32767).toInt().coerceIn(-32768, 32767).toShort()
        size += more
    }

    fun sound() = FloatArray(size) { samples[it] / 32768f }

    /** The average loudness. */
    val level: Float get() {
        var sum = 0.0
        for (i in 0 until size) sum += samples[i].toDouble() * samples[i]
        return (sqrt(sum / max(1, size)) / 32768).toFloat()
    }
}

/** A song taken apart. All parts are mono. */
class Stems(val drums: Tape, val bass: Tape, val other: Tape, val voice: Tape)

/**
 * Splits a song into drums, bass, voice and all other instruments. The network is SCNet by Tong and
 * others (2024), made small enough for a phone. It works on pieces of eleven seconds that overlap.
 */
class Separator(private val networks: Networks) {
    /** [read] gives a part of the song: from which sample, and how many. */
    fun split(total: Int, rate: Int, read: (Int, Int) -> Stereo, progress: Progress = {}): Stems {
        val tapes = List(4) { Tape(rate) }
        val input = FloatArray(4 * BINS * FRAMES)
        val piece = Array(2) { FloatArray(PIECE) }
        // The end of every piece fades into the beginning of the next.
        val tails = Array(4) { FloatArray(FADE) }
        networks.open("separate.onnx").use { network ->
            var from = 0
            while (from == 0 || from + FADE < total) {
                progress(from.toFloat() / total)
                val count = min(PIECE, total - from)
                val song = read(from, count)
                // The network was taught with songs of an even loudness.
                var sum = 0.0
                for (i in 0 until count) { val x = (song.left[i] + song.right[i]) / 2.0; sum += x * x }
                val spread = sqrt(sum / max(1, count)).toFloat().coerceAtLeast(1e-4f)
                for (i in 0 until PIECE) {
                    piece[0][i] = if (i < count) song.left[i] / spread else 0f
                    piece[1][i] = if (i < count) song.right[i] / spread else 0f
                }
                for (channel in 0..1) analyse(piece[channel], input, channel * 2)
                val result = network.run(input, 1, 4, BINS.toLong(), FRAMES.toLong()).first()
                val last = from + PIECE >= total
                for (stem in 0..3) {
                    // Both channels are added up. The transform is linear, so that can be done before it.
                    val a = stem * 4 * BINS * FRAMES
                    val sound = synthesise(result, a, a + 2 * BINS * FRAMES)
                    for (i in sound.indices) sound[i] *= spread / 2
                    if (from > 0) for (i in 0 until FADE) { val w = (i + 0.5f) / FADE; sound[i] = sound[i] * w + tails[stem][i] * (1 - w) }
                    if (!last) sound.copyInto(tails[stem], 0, PIECE - FADE, PIECE)
                    tapes[stem].add(sound, if (last) count else PIECE - FADE)
                }
                from += PIECE - FADE
            }
        }
        progress(1f)
        return Stems(tapes[0], tapes[1], tapes[2], tapes[3])
    }

    private val fft = Fft(SIZE)
    private val re = FloatArray(SIZE)
    private val im = FloatArray(SIZE)
    private val scale = 1 / sqrt(SIZE.toFloat())

    private fun analyse(sound: FloatArray, out: FloatArray, at: Int) {
        for (frame in 0 until FRAMES) {
            val start = frame * HOP - SIZE / 2
            for (i in 0 until SIZE) {
                var k = start + i
                if (k < 0) k = -k
                if (k >= PIECE) k = 2 * PIECE - 2 - k
                re[i] = if (k in 0 until PIECE) sound[k] else 0f
                im[i] = 0f
            }
            fft.transform(re, im)
            for (bin in 0 until BINS) {
                out[(at * BINS + bin) * FRAMES + frame] = re[bin] * scale
                out[((at + 1) * BINS + bin) * FRAMES + frame] = im[bin] * scale
            }
        }
    }

    private fun synthesise(spec: FloatArray, a: Int, b: Int): FloatArray {
        val sound = FloatArray(PIECE)
        val weight = FloatArray(PIECE)
        val ima = BINS * FRAMES
        for (frame in 0 until FRAMES) {
            for (bin in 0 until BINS) {
                val i = bin * FRAMES + frame
                // The other direction of the transform is the same one with the imaginary part turned around.
                re[bin] = spec[a + i] + spec[b + i]
                im[bin] = -(spec[a + ima + i] + spec[b + ima + i])
            }
            im[0] = 0f
            im[SIZE / 2] = 0f
            for (bin in 1 until SIZE / 2) { re[SIZE - bin] = re[bin]; im[SIZE - bin] = -im[bin] }
            fft.transform(re, im)
            val start = frame * HOP - SIZE / 2
            for (i in 0 until SIZE) {
                val k = start + i
                if (k in 0 until PIECE) { sound[k] += re[i] * scale; weight[k] += 1f }
            }
        }
        for (i in sound.indices) if (weight[i] > 0) sound[i] /= weight[i]
        return sound
    }

    companion object {
        const val RATE = 44100
        private const val SIZE = 4096
        private const val HOP = 1024
        private const val BINS = 2049
        private const val FRAMES = 476
        const val PIECE = 485100
        private const val FADE = 44100
    }
}

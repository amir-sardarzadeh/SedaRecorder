package com.seda.recorder.score

import kotlin.math.log10
import kotlin.math.max

/**
 * Writes down everything a piano plays. The network is "High-resolution Piano Transcription" by Kong
 * and others (ByteDance, 2020). For every key and every hundredth of a second it tells how close the
 * nearest strike and release are, whether the key sounds, and how hard it was struck.
 */
class PianoEar(private val networks: Networks) {
    fun listen(sound: FloatArray, progress: Progress = {}): List<Heard> {
        val mel = MelFrames(RATE, 2048, RATE / PER_SECOND, BANDS, 30.0, RATE / 2.0, energy = true)
        val total = mel.count(sound.size)
        val keys = Array(KEYS) { Key(LOWEST + it) }
        networks.open("piano.onnx").use { network ->
            val picture = FloatArray(FRAMES * BANDS)
            // The network sees ten seconds at a time. Close to the edges it is less sure, so those overlap.
            for (from in 0 until total step FRAMES - 2 * EDGE) {
                progress(from.toFloat() / total)
                mel.fill(sound, from - EDGE, FRAMES, picture)
                for (i in picture.indices) picture[i] = 10 * log10(max(picture[i], 1e-10f))
                val (onset, offset, held, force) = network.run(picture, 1, 1, FRAMES.toLong(), BANDS.toLong())
                for (frame in 0 until minOf(FRAMES - 2 * EDGE, total - from)) {
                    val row = (frame + EDGE) * KEYS
                    for (key in keys.indices) keys[key].add(onset[row + key], offset[row + key], held[row + key], force[row + key])
                }
            }
        }
        progress(1f)
        return withoutEchoes(keys.flatMap { it.finish() }).map { it.note }.sortedWith(compareBy({ it.start }, { it.pitch }))
    }

    /** A note, how clear its strike was, and how clearly it went on. */
    private class Found(val note: Heard, val strike: Float, val firm: Float)

    /** Strings also ring an octave and more above the key that was struck. Such notes are less clear than real ones. */
    private fun withoutEchoes(all: List<Found>): List<Found> {
        val clear = all.filter { it.note.length >= 0.03f && (it.firm > 0.4f || it.strike > 0.8f && it.firm > 0.15f) }.sortedBy { it.note.start }
        return clear.filterIndexed { index, found ->
            if (found.strike > 0.88f && found.firm > 0.9f) return@filterIndexed true
            fun below(other: Found) = (found.note.pitch - other.note.pitch).toInt() in OVERTONES && other.strike > found.strike * 1.02f
            var i = index
            while (i > 0 && found.note.start - clear[i - 1].note.start < TOGETHER) if (below(clear[--i])) return@filterIndexed false
            i = index
            while (i < clear.size - 1 && clear[i + 1].note.start - found.note.start < TOGETHER) if (below(clear[++i])) return@filterIndexed false
            true
        }
    }

    /** Follows one key. It looks a few frames ahead, because a strike shows as a small hill. */
    private class Key(private val pitch: Int) {
        private val onsets = FloatArray(SPAN)
        private val offsets = FloatArray(SPAN)
        private val held = FloatArray(SPAN)
        private val forces = FloatArray(SPAN)
        private var count = 0
        private val notes = mutableListOf<Found>()

        private var start = -1
        private var startTime = 0f
        private var force = 0f
        private var strike = 0f
        private var firm = 0f
        private var silent = -1
        private var released = -1
        private var releasedTime = 0f

        fun add(onset: Float, offset: Float, sounding: Float, struck: Float) {
            val at = count % SPAN
            onsets[at] = onset
            offsets[at] = offset
            held[at] = sounding
            forces[at] = struck
            count++
            if (count > AHEAD) look(count - 1 - AHEAD)
        }

        private fun look(frame: Int) {
            if (peak(onsets, frame, 2, 0.3f)) {
                if (start >= 0) close(frame - 1f)
                start = frame
                startTime = frame + shift(onsets, frame)
                force = forces[frame % SPAN]
                strike = onsets[frame % SPAN]
                firm = 0f
                silent = -1
                released = -1
            }
            if (start < 0) return
            if (frame - start < 12) {
                firm += held[frame % SPAN]
            }
            if (frame == start) return
            if (silent < 0 && held[frame % SPAN] <= 0.1f) silent = frame
            if (released < 0 && peak(offsets, frame, 4, 0.3f)) {
                released = frame
                releasedTime = frame + shift(offsets, frame)
            }
            if (silent >= 0) close(if (released >= 0 && released - start > silent - released) releasedTime else silent.toFloat())
            else if (frame - start >= LONGEST) close(frame.toFloat())
        }

        private fun close(end: Float) {
            if (end > startTime) notes += Found(Heard(max(0f, startTime / PER_SECOND), end / PER_SECOND, pitch.toFloat(), force.coerceIn(0f, 1f)), strike, firm / 12)
            start = -1
        }

        fun finish(): List<Found> {
            repeat(AHEAD) { add(0f, 0f, 0f, 0f) }
            if (start >= 0) close((count - AHEAD).toFloat())
            return notes
        }

        private fun peak(values: FloatArray, frame: Int, reach: Int, least: Float): Boolean {
            if (frame < reach || values[frame % SPAN] <= least) return false
            for (i in 0 until reach) {
                if (values[(frame - i) % SPAN] < values[(frame - i - 1) % SPAN]) return false
                if (values[(frame + i) % SPAN] < values[(frame + i + 1) % SPAN]) return false
            }
            return true
        }

        /** The true moment lies between two frames. The sides of the hill are straight, so it can be calculated. */
        private fun shift(values: FloatArray, frame: Int): Float {
            val before = values[(frame - 1) % SPAN]
            val after = values[(frame + 1) % SPAN]
            val steep = values[frame % SPAN] - minOf(before, after)
            return if (steep > 1e-6f) (after - before) / steep / 2 else 0f
        }
    }

    companion object {
        const val RATE = 16000
        private const val PER_SECOND = 100
        private const val BANDS = 229
        private const val KEYS = 88
        private const val LOWEST = 21
        private const val FRAMES = 1000
        private const val EDGE = 80
        private const val AHEAD = 4
        private const val SPAN = 16
        private const val LONGEST = 1000
        private const val TOGETHER = 0.06f
        private val OVERTONES = setOf(12, 19, 24, 28, 31, 34, 36)
    }
}

package com.seda.recorder.score

import com.seda.recorder.sound.Notes
import com.seda.recorder.sound.PitchDetector
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Hears one voice or one instrument that plays a single line, such as singing, ney or kamancheh. It
 * follows the exact pitch and then looks for the most likely row of notes behind it: a trill or a
 * vibrato moves around one note, while a new note stays where it went.
 */
class MelodyEar {
    /** How the pitch moved, [PER_SECOND] times a second, as MIDI numbers, or 0. */
    class Line(val pitch: FloatArray, val loud: FloatArray) {
        /** How much of what can be heard is a clear, single pitch. */
        val clear: Float get() {
            val least = loud.max() * 0.05f
            val heard = loud.indices.count { loud[it] > least }
            return if (heard == 0) 0f else loud.indices.count { loud[it] > least && pitch[it] > 0 }.toFloat() / heard
        }
    }

    fun follow(sound: FloatArray, lowest: Float = 60f, quiet: Float = 0.03f, progress: Progress = {}): Line {
        val detector = PitchDetector(RATE, lowest, 1800f)
        val hop = RATE / PER_SECOND
        val count = sound.size / hop
        val window = FloatArray(detector.window)
        val pitch = FloatArray(count)
        val loud = FloatArray(count)
        for (i in 0 until count) {
            if (i % 200 == 0) progress(i.toFloat() / count)
            val from = i * hop - window.size / 2
            for (k in window.indices) window[k] = sound.getOrElse(from + k) { 0f }
            var sum = 0f
            for (k in window.size / 4 until window.size * 3 / 4) sum += window[k] * window[k]
            loud[i] = sqrt(sum / (window.size / 2))
            val hertz = detector.detect(window)
            pitch[i] = if (hertz > 0) Notes.midi(hertz) else 0f
        }
        // Noise and faint echoes have a pitch now and then as well.
        val least = loud.sorted().getOrElse((count * 0.95f).toInt()) { 0f } * quiet
        for (i in pitch.indices) if (loud[i] < least) pitch[i] = 0f
        progress(1f)
        return Line(pitch, loud)
    }

    /** [strikes] are notes that another ear heard. They tell where the same note was played again. */
    fun notes(line: Line, sound: FloatArray, strikes: List<Heard> = emptyList()): List<Heard> {
        val pitch = line.pitch
        if (pitch.isEmpty()) return emptyList()
        val states = STEPS + 1 // the last one is silence
        val from = Array(pitch.size) { ByteArray(states) }
        var now = FloatArray(states) { if (it == STEPS) 0f else -ENTER }
        var next = FloatArray(states)
        for (i in pitch.indices) {
            var best = 0
            for (s in 0 until STEPS) if (now[s] > now[best]) best = s
            val x = pitch[i]
            for (s in 0 until STEPS) {
                val fit = if (x <= 0) -0.35f else max(-5f, -(x - LOW - s * STEP).let { it * it } / (2 * WIDTH * WIDTH))
                val stay = now[s]
                val move = now[best] - CHANGE
                val begin = now[STEPS] - ENTER
                val most = max(stay, max(move, begin))
                from[i][s] = (if (most == stay) s else if (most == move) best else STEPS).toByte()
                next[s] = most + fit
            }
            val quiet = now[STEPS]
            val end = now[best] - LEAVE
            from[i][STEPS] = (if (quiet >= end) STEPS else best).toByte()
            next[STEPS] = max(quiet, end) + if (x <= 0) 0f else -2.5f
            val t = now; now = next; next = t
        }
        val path = IntArray(pitch.size)
        var state = now.indices.maxBy { now[it] }
        for (i in pitch.indices.reversed()) {
            path[i] = state
            state = from[i][state].toInt()
        }

        val top = line.loud.max()
        val tones = Tones(sound, RATE)
        val found = mutableListOf<Heard>()
        var start = 0
        for (i in 1..path.size) {
            if (i < path.size && path[i] == path[start]) continue
            if (path[start] != STEPS) {
                // The same note played again, for instance two bow strokes.
                val time = start.toFloat() / PER_SECOND
                val end = i.toFloat() / PER_SECOND
                val near = LOW + path[start] * STEP
                val cuts = strikes.filter { it.start > time + 0.1f && it.start < end - 0.08f && abs(it.pitch - near) < 1.2f && tones.rise(it.start, near) > 3.5f }.map { (it.start * PER_SECOND).toInt() }
                val all = (cuts + dips(line.loud, start, i)).sorted()
                // Both ways may find the same place.
                val edges = listOf(start) + all.filterIndexed { k, at -> k == 0 || at - all[k - 1] > 6 } + i
                for ((a, b) in edges.zipWithNext()) note(line, a, b, top)?.let { found += it }
            }
            start = i
        }
        return aligned(found, strikes)
    }

    /**
     * The pitch is measured over a tenth of a second, so a new note shows up a little late. If the other
     * ear heard it begin, that is the better time.
     */
    private fun aligned(notes: List<Heard>, strikes: List<Heard>): List<Heard> {
        // Where one note turns into the next, the measurement can jump to a wrong, very low pitch for a moment.
        val real = notes.filterIndexed { i, note ->
            val beside = listOfNotNull(notes.getOrNull(i - 1), notes.getOrNull(i + 1))
            note.length > 0.13f || beside.any { abs(it.pitch - note.pitch) < 7 }
        }
        val out = mutableListOf<Heard>()
        for (note in real) {
            val strike = strikes.filter { it.start in note.start - 0.13f..note.start + 0.05f && abs(it.pitch - note.pitch) < 1.2f }.minByOrNull { abs(it.start - note.start + 0.045f) }
            val before = out.lastOrNull()
            val start = max(strike?.start ?: (note.start - 0.045f), (before?.start ?: -0.05f) + 0.05f)
            if (before != null && before.end > start - 0.06f) out[out.size - 1] = before.copy(end = start)
            out += note.copy(start = start, end = max(start + 0.05f, note.end - 0.03f))
        }
        return out
    }

    /** Places where the sound gets clearly quieter for a moment, as between two breaths or bow strokes. */
    private fun dips(loud: FloatArray, start: Int, end: Int): List<Int> {
        val found = mutableListOf<Int>()
        for (i in start + 9 until end - 9) {
            if ((i - 4..i + 4).any { loud[it] < loud[i] }) continue
            val before = (max(start, i - 16) until i).maxOf { loud[it] }
            val after = (i + 1..minOf(end - 1, i + 14)).maxOf { loud[it] }
            if (loud[i] < 0.62f * minOf(before, after) && (found.isEmpty() || i - found.last() > 9)) found += i
        }
        return found
    }

    private fun note(line: Line, start: Int, end: Int, top: Float): Heard? {
        // The middle says best which note was meant; singers slide into it.
        val edge = (end - start) / 5
        val sung = (start + edge until end - edge).map { line.pitch[it] }.filter { it > 0 }.sorted()
        if (end - start < 6 || sung.size < 4) return null
        val loud = (start until end).maxOf { line.loud[it] } / top
        return Heard(start.toFloat() / PER_SECOND, end.toFloat() / PER_SECOND, sung[sung.size / 2], sqrt(loud).coerceIn(0f, 1f))
    }

    companion object {
        const val RATE = 22050
        const val PER_SECOND = 100
        private const val LOW = 33f
        private const val STEP = 0.5f
        private const val STEPS = 126
        private const val WIDTH = 0.45f
        private const val ENTER = 4f
        private const val CHANGE = 9f
        private const val LEAVE = 4f
    }
}

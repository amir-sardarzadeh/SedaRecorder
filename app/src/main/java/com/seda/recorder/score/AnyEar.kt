package com.seda.recorder.score

import com.seda.recorder.sound.Resampler
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Hears the notes of any instrument or voice, also several at once. The network is "Basic Pitch" by
 * Spotify (2022). It tells for every key how likely it sounds, and how likely it begins, 86 times a second.
 */
class AnyEar(private val networks: Networks) {
    /** [strict] is how sure the ear has to be, from 0 to 1. */
    class Settings(val strict: Float = 0.5f, val shortest: Float = 0.1f, val lowest: Int = 21, val highest: Int = 108)

    fun listen(sound: FloatArray, settings: Settings = Settings(), progress: Progress = {}): List<Heard> {
        val tones = Tones(sound, RATE)
        val plain = tidy(hear(sound, settings) { progress(it / 2) }, tones)
        // The network only knows the keys of a piano. A koron lies between two of them and is easily missed, so
        // it listens again to the same sound a quarter tone higher, where the koron falls onto a key.
        val resampler = Resampler(RATE, HIGHER)
        val raised = resampler.process(sound, sound.size).copyOf(resampler.count)
        val stretch = RATE.toFloat() / HIGHER
        val between = hear(raised, settings) { progress(0.5f + it / 2) }.map { it.copy(start = it.start * stretch, end = it.end * stretch, pitch = it.pitch - 0.5f) }
        return together(plain, tidy(between, tones))
    }

    /** Every note once, as it was heard more clearly. */
    private fun together(plain: List<Heard>, between: List<Heard>): List<Heard> {
        val kept = mutableListOf<Heard>()
        fun known(note: Heard) = kept.any {
            abs(it.pitch - note.pitch) < 0.8f && min(it.end, note.end) - max(it.start, note.start) > 0.3f * min(it.length, note.length)
        }
        // A note close to a key was heard well the first time, and one close to a koron the second time.
        for (note in (plain.map { it to it.force } + between.map { it to it.force - 0.05f }).sortedByDescending { it.second }.map { it.first }) {
            if (!known(note)) kept += note
        }
        return kept.sortedWith(compareBy({ it.start }, { it.pitch }))
    }

    private fun hear(sound: FloatArray, settings: Settings, progress: Progress): List<Heard> {
        val frames = sound.size / HOP + 1
        val held = FloatArray(frames * KEYS)
        val onset = FloatArray(frames * KEYS)
        networks.open("notes.onnx").use { network ->
            val piece = FloatArray(PIECE)
            // The network sees two seconds at a time, and the edges of what it hears are thrown away.
            var from = 0
            while (from < frames) {
                progress(from.toFloat() / frames)
                val start = (from - EDGE) * HOP
                for (i in piece.indices) piece[i] = sound.getOrElse(start + i) { 0f }
                val (begins, sounds) = network.run(piece, 1, PIECE.toLong(), 1)
                val last = min(from + ROWS - 2 * EDGE, frames)
                for (row in from until last) {
                    begins.copyInto(onset, row * KEYS, (row - from + EDGE) * KEYS, (row - from + EDGE + 1) * KEYS)
                    sounds.copyInto(held, row * KEYS, (row - from + EDGE) * KEYS, (row - from + EDGE + 1) * KEYS)
                }
                from = last
            }
        }
        progress(1f)
        return notes(held, onset, frames, settings)
    }

    /** Checks what the network said against the sound itself, and measures the exact pitch. */
    private fun tidy(notes: List<Heard>, tones: Tones): List<Heard> {
        val kept = mutableListOf<Heard>()
        for ((_, same) in notes.groupBy { it.pitch }) {
            var last: Heard? = null
            for (note in same.sortedBy { it.start }) {
                val before = last
                // A long note is easily taken for several short ones. Only what gets louder was played again.
                last = if (before != null && note.start - before.end < 0.12f && tones.rise(note.start, note.pitch) < 3.5f) {
                    before.copy(end = max(before.end, note.end), force = max(before.force, note.force))
                } else {
                    if (before != null) kept += before
                    note
                }
            }
            last?.let { kept += it }
        }
        kept.sortBy { it.start }
        val clear = kept.filterIndexed { index, note ->
            if (note.force < 0.42f && note.length < 0.16f) return@filterIndexed false
            if (note.force > 0.62f) return@filterIndexed true
            // Overtones of a lower note that is heard more clearly.
            fun below(other: Heard) = (note.pitch - other.pitch).toInt() in OVERTONES && note.force < other.force * 0.85f && other.end > note.start + 0.05f
            var i = index
            while (i > 0 && note.start - kept[i - 1].start < 0.1f) if (below(kept[--i])) return@filterIndexed false
            i = index
            while (i < kept.size - 1 && kept[i + 1].start - note.start < 0.1f) if (below(kept[++i])) return@filterIndexed false
            true
        }
        return clear.map { note -> tones.pitch(note)?.let { note.copy(pitch = it) } ?: note }.sortedWith(compareBy({ it.start }, { it.pitch }))
    }

    private fun notes(held: FloatArray, onset: FloatArray, frames: Int, settings: Settings): List<Heard> {
        addRises(held, onset, frames)
        val least = 0.3f * settings.strict / 0.5f
        val shortest = max(3, (settings.shortest * PER_SECOND).toInt())
        val keys = max(settings.lowest - LOWEST, 0)..min(settings.highest - LOWEST, KEYS - 1)
        val left = held.copyOf()
        val found = mutableListOf<Heard>()

        fun take(key: Int, start: Int, end: Int) {
            var sum = 0f
            for (frame in start until end) {
                val at = frame * KEYS + key
                sum += held[at]
                // What sounds one key next to it is the same note, a little blurred.
                left[at] = 0f
                if (key > 0) left[at - 1] = 0f
                if (key < KEYS - 1) left[at + 1] = 0f
            }
            found += Heard(start / PER_SECOND, end / PER_SECOND, (LOWEST + key).toFloat(), (sum / (end - start)).coerceIn(0f, 1f))
        }

        // Notes with a clear beginning. Going backwards, a note ends where the next one has already been taken.
        for (frame in frames - 2 downTo 1) for (key in keys) {
            val at = frame * KEYS + key
            if (onset[at] < settings.strict || onset[at] < onset[at - KEYS] || onset[at] < onset[at + KEYS]) continue
            var end = frame + 1
            var quiet = 0
            while (end < frames && quiet < PATIENCE) {
                if (left[end * KEYS + key] < least) quiet++ else quiet = 0
                end++
            }
            end -= quiet
            if (end - frame > shortest) take(key, frame, end)
        }

        // What is left are notes that grew out of silence or out of another note.
        val order = (0 until frames * KEYS).filter { left[it] > least && it % KEYS in keys }.sortedByDescending { left[it] }
        for (at in order) {
            if (left[at] <= least) continue
            val key = at % KEYS
            var end = at / KEYS + 1
            var quiet = 0
            while (end < frames && quiet < PATIENCE) {
                if (left[end * KEYS + key] < least) quiet++ else quiet = 0
                end++
            }
            end -= quiet
            var start = at / KEYS - 1
            quiet = 0
            while (start > 0 && quiet < PATIENCE) {
                if (left[start * KEYS + key] < least) quiet++ else quiet = 0
                start--
            }
            start += 1 + quiet
            if (end - start > shortest * 1.3f) take(key, start, end)
            else for (frame in max(start, 0) until end) left[frame * KEYS + key] = 0f
        }
        return found.sortedWith(compareBy({ it.start }, { it.pitch }))
    }

    /** A key that suddenly sounds much louder has been struck, even if the network didn't say so. */
    private fun addRises(held: FloatArray, onset: FloatArray, frames: Int) {
        val rise = FloatArray(onset.size)
        var most = 0f
        for (at in 2 * KEYS until frames * KEYS) {
            rise[at] = max(0f, min(held[at] - held[at - KEYS], held[at] - held[at - 2 * KEYS]))
            most = max(most, rise[at])
        }
        if (most == 0f) return
        val scale = onset.max() / most
        for (at in onset.indices) onset[at] = max(onset[at], rise[at] * scale)
    }

    companion object {
        const val RATE = 22050
        private const val HIGHER = 21422 // a quarter tone below, so that the same samples sound a quarter tone higher
        private const val HOP = 256
        private const val PER_SECOND = RATE.toFloat() / HOP
        private const val PIECE = 43844
        private const val ROWS = 172
        private const val EDGE = 15
        private const val KEYS = 88
        private const val LOWEST = 21
        private const val PATIENCE = 11
        private val OVERTONES = setOf(12, 19, 24, 28, 31, 34, 36)
    }
}

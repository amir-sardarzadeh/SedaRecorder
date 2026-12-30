package com.seda.recorder.score

import com.seda.recorder.sound.Resampler
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** What is playing. Each kind is heard best in its own way. */
enum class Kind {
    AUTO,
    PIANO,

    /** One voice, or an instrument that plays one note at a time. */
    MELODY,
    INSTRUMENTS,

    /** A singer or a band. The song is taken apart first. */
    SONG,
}

/** The sound to be written down. */
interface SoundSource {
    /** How many samples there are at 44100 a second. */
    val size: Int
    fun read(from: Int, count: Int): Stereo
}

/** What the ears heard. The sheet is made from this, and it can be changed without listening again. */
class Listened(val kind: Kind, val notes: List<Heard>, val beats: Beats)

/** What is being done, to be shown while waiting. */
enum class Stage { LISTENING, SEPARATING, NOTES, BEAT }

class Ears(private val networks: Networks) {
    fun listen(sound: SoundSource, wanted: Kind = Kind.AUTO, progress: (Stage, Float) -> Unit = { _, _ -> }): Listened {
        progress(Stage.LISTENING, 0f)
        val mix = mono(sound, RATE) { progress(Stage.LISTENING, it * 0.3f) }
        val kind = if (wanted == Kind.AUTO) recognise(sound, mix) { progress(Stage.LISTENING, 0.3f + it * 0.7f) } else wanted
        val pulse = BeatEar(networks).listen(mix) { progress(Stage.BEAT, it) }
        val beats = findBeats(pulse)
        val notes = when (kind) {
            Kind.PIANO -> PianoEar(networks).listen(mono(sound, PianoEar.RATE) {}) { progress(Stage.NOTES, it) }
            Kind.MELODY -> melody(mix, 0.03f) { progress(Stage.NOTES, it) }
            Kind.SONG -> song(sound, progress)
            else -> AnyEar(networks).listen(mix) { progress(Stage.NOTES, it) }
        }
        val loud = if (kind == Kind.PIANO) notes else loudness(near(notes), mix)
        return Listened(kind, trembling(loud), beats)
    }

    private fun mono(sound: SoundSource, rate: Int, progress: Progress): FloatArray {
        val out = FloatArray((sound.size.toLong() * rate / Separator.RATE).toInt() + 64)
        val resampler = Resampler(Separator.RATE, rate)
        var size = 0
        var from = 0
        while (from < sound.size) {
            progress(from.toFloat() / sound.size)
            val part = sound.read(from, min(1 shl 18, sound.size - from))
            val both = FloatArray(part.size) { (part.left[it] + part.right[it]) / 2 }
            val done = resampler.process(both, both.size)
            val count = min(resampler.count, out.size - size)
            done.copyInto(out, size, 0, count)
            size += count
            from += part.size
        }
        return out.copyOf(size)
    }

    /** Listens to a quarter of a minute in different ways and compares. */
    private fun recognise(sound: SoundSource, mix: FloatArray, progress: Progress): Kind {
        val length = min(mix.size, 16 * RATE)
        // The loudest part tells most.
        val step = RATE
        val levels = FloatArray(mix.size / step + 1)
        for (i in mix.indices) levels[i / step] += mix[i] * mix[i]
        var best = 0
        var most = -1f
        for (i in 0..max(0, (mix.size - length) / step)) {
            val sum = (i until min(levels.size, i + length / step)).map { sqrt(levels[it]) }.sum()
            if (sum > most) { most = sum; best = i }
        }
        val from = min(best * step, mix.size - length)
        val part = mix.copyOfRange(from, from + length)
        val any = AnyEar(networks).listen(part) { progress(it * 0.3f) }
        val resampler = Resampler(RATE, PianoEar.RATE)
        val piano = PianoEar(networks).listen(resampler.process(part, part.size).copyOf(resampler.count)) { progress(0.3f + it * 0.3f) }
        val same = any.count { a -> piano.any { abs(it.start - a.start) < 0.06f && abs(it.pitch - a.pitch) < 0.6f } }
        val alike = 2f * same / max(1, any.size + piano.size)
        // A real piano is always in tune with itself, and it sounds the same to both ears.
        if (alike > 0.74f && piano.size > 8) return Kind.PIANO
        val clear = MelodyEar().follow(part).clear
        progress(0.7f)
        val chords = any.zipWithNext().count { (a, b) -> b.start - a.start < 0.04f && abs(a.pitch - b.pitch) < 11.5f }.toFloat() / max(1, any.size)
        if (clear > 0.7f && chords < 0.2f) return Kind.MELODY
        // Is somebody singing, or is there a band?
        val at = (from.toLong() * Separator.RATE / RATE).toInt()
        val count = min(Separator.PIECE, sound.size - at)
        val stems = Separator(networks).split(count, RATE, { a, n -> sound.read(at + a, n) })
        val all = stems.voice.level + stems.other.level + stems.bass.level + stems.drums.level
        progress(1f)
        return if (stems.voice.level > 0.16f * all || stems.drums.level > 0.2f * all) Kind.SONG else Kind.INSTRUMENTS
    }

    private fun melody(sound: FloatArray, quiet: Float, progress: Progress): List<Heard> {
        val any = AnyEar(networks).listen(sound) { progress(it * 0.6f) }
        val ear = MelodyEar()
        val line = ear.follow(sound, quiet = quiet) { progress(0.6f + it * 0.4f) }
        // Several people singing together have no single pitch. Then the highest note is the tune.
        if (quiet > 0.05f && line.clear < 0.45f) return single(any, highest = true)
        return Tones(sound, RATE).settled(ear.notes(line, sound, any), any)
    }

    private fun song(sound: SoundSource, progress: (Stage, Float) -> Unit): List<Heard> {
        val stems = Separator(networks).split(sound.size, RATE, sound::read) { progress(Stage.SEPARATING, it) }
        val loudest = max(stems.voice.level, stems.other.level)
        val out = mutableListOf<Heard>()
        if (stems.voice.level > 0.12f * loudest) out += sung(melody(stems.voice.sound(), 0.09f) { progress(Stage.NOTES, it * 0.4f) }.filter { it.length > 0.09f }).map { it.copy(part = Part.VOICE) }
        if (stems.bass.level > 0.1f * loudest) out += single(AnyEar(networks).listen(stems.bass.sound(), AnyEar.Settings(lowest = 24, highest = 62)) { progress(Stage.NOTES, 0.4f + it * 0.2f) }).map { it.copy(part = Part.BASS) }
        if (stems.other.level > 0.05f * loudest) out += AnyEar(networks).listen(stems.other.sound(), AnyEar.Settings(shortest = 0.1f)) { progress(Stage.NOTES, 0.6f + it * 0.4f) }
        return out.sortedBy { it.start }
    }

    /** Leaves out what nobody sang: notes above every voice, and a few short ones on their own, which are left over from the instruments. */
    private fun sung(notes: List<Heard>): List<Heard> {
        val phrases = mutableListOf<MutableList<Heard>>()
        for (note in notes.filter { it.pitch < 85 }.sortedBy { it.start }) {
            if (phrases.isEmpty() || note.start - phrases.last().last().end > 1.5f) phrases += mutableListOf<Heard>()
            phrases.last() += note
        }
        return phrases.filter { phrase -> phrase.sumOf { it.length.toDouble() } > 1 }.flatten()
    }

    /** Keeps one note at a time. For a bass that is the lowest one, what sounds above it is an overtone. */
    private fun single(notes: List<Heard>, highest: Boolean = false): List<Heard> {
        val out = mutableListOf<Heard>()
        for (note in notes.sortedBy { it.start }) {
            val before = out.lastOrNull()
            if (before != null) {
                val better = if (highest) note.pitch > before.pitch else note.pitch < before.pitch
                if (note.start < before.start + 0.07f) { if (better) out[out.size - 1] = note; continue }
                // An inner voice that moves while the tune is held.
                if (highest && !better && before.end > note.start + 0.12f && before.end > note.end - 0.1f) continue
                if (before.end > note.start) out[out.size - 1] = before.copy(end = note.start)
            }
            out += note
        }
        return out
    }

    /** Drops single notes far above everything around them. They are overtones that the network took for notes. */
    private fun near(notes: List<Heard>): List<Heard> = notes.groupBy { it.part }.values.flatMap { part ->
        val sorted = part.sortedBy { it.start }
        sorted.filterIndexed { i, note ->
            var others = 0
            var highest = 0f
            var k = i
            while (--k >= 0 && note.start - sorted[k].start < 1.5f) { highest = max(highest, sorted[k].pitch); others++ }
            k = i
            while (++k < sorted.size && sorted[k].start - note.start < 1.5f) { highest = max(highest, sorted[k].pitch); others++ }
            others < 4 || note.pitch - highest < 11.6f
        }
    }.sortedBy { it.start }

    /** Replaces how sure the ear was by how loud the sound was, compared with the rest of the piece. */
    private fun loudness(notes: List<Heard>, mix: FloatArray): List<Heard> {
        val levels = notes.map { note ->
            val from = (note.start * RATE).toInt().coerceIn(0, max(0, mix.size - 1))
            val to = min(mix.size, from + RATE / 7)
            var sum = 0f
            for (i in from until to) sum += mix[i] * mix[i]
            10 * log10(sum / max(1, to - from) + 1e-9f)
        }
        if (levels.isEmpty()) return notes
        val usual = median(levels)
        return notes.mapIndexed { i, note -> note.copy(force = (0.57f + (levels[i] - usual) * 0.022f).coerceIn(0.15f, 0.95f)) }
    }

    /** Joins the many strikes of a riz into one long note. */
    private fun trembling(notes: List<Heard>): List<Heard> {
        val out = mutableListOf<Heard>()
        for (same in notes.groupBy { (it.pitch * 2).toInt() to it.part }.values) {
            val sorted = same.sortedBy { it.start }
            var i = 0
            while (i < sorted.size) {
                var k = i
                while (k + 1 < sorted.size && sorted[k + 1].start - sorted[k].start < 0.135f) k++
                if (k - i >= 3) out += sorted[i].copy(end = sorted[k].end, force = (i..k).map { sorted[it].force }.average().toFloat(), tremble = true)
                else out += sorted.subList(i, k + 1)
                i = k + 1
            }
        }
        return out.sortedWith(compareBy({ it.start }, { it.pitch }))
    }

    companion object {
        const val RATE = 22050
    }
}

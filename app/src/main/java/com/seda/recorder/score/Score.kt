package com.seda.recorder.score

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class Clef(/** The line it sits on, counted from the bottom one. */ val line: Int, /** The step on the middle line. */ val middle: Int) {
    TREBLE(1, 34),

    /** The usual clef of tar, setar and guitar: a treble clef that sounds an octave lower. */
    TREBLE_LOW(1, 27),
    BASS(3, 22),
}

/** One round note. [id] is its number in the list of heard notes. */
class Head(val id: Int, val written: Written, /** Whether the sign in front has to be written. */ val sign: Boolean, val tied: Boolean, val ties: Boolean)

/** A chord, a single note, or a rest if there are no [heads]. [value] is its length without the dot and the triplet. */
class Event(
    val tick: Int,
    val length: Int,
    val value: Int,
    val dots: Int,
    /** 3 for triplets, otherwise 1. */
    val tuplet: Int,
    val heads: List<Head>,
    val hidden: Boolean = false,
    val graces: List<Written> = emptyList(),
    val tremble: Boolean = false,
) {
    val rest get() = heads.isEmpty()
}

/** What one hand or singer has in one bar. The second voice may be empty. */
class Stave(val voices: List<List<Event>>)

class Bar(val start: Int, val length: Int, val staves: List<Stave>, /** Whether to draw a line at its end. */ val line: Boolean = true) {
    val end get() = start + length
}

class Staff(val clef: Clef, val part: Part, /** 0 for the right hand and everything with one staff, 1 for the left hand. */ val hand: Int)

class Sign(val tick: Int, val text: String)

/** A finished piece of music, ready to be drawn. */
class Score(
    val title: String,
    val key: Key,
    val timing: Timing,
    val staves: List<Staff>,
    val bars: List<Bar>,
    val chords: List<Sign>,
    val dynamics: List<Sign>,
    /** The section each bar begins, such as A, B and A2. */
    val sections: List<Sign>,
    /** What is played: exact pitches in seconds, after moving it to another key. */
    val notes: List<Heard>,
    /** 0 for the right hand, 1 for the left, for every note. */
    val hands: IntArray,
    val written: List<Written>,
    /** How much higher than A4 = 440 Hz everything was played, in semitones. */
    val tuning: Float = 0f,
) {
    val meter get() = timing.meter
    val bpm get() = timing.bpm
    val free get() = timing.free
}

enum class Style { AUTO, WESTERN, PERSIAN }
enum class Layout { AUTO, ONE_STAFF, PIANO }

/** Everything the user can decide about the sheet. */
data class Wish(
    val rhythm: RhythmWish = RhythmWish(),
    val style: Style = Style.AUTO,
    val mode: Mode? = null,
    val tonic: Float? = null,
    /** Semitones up or down. */
    val move: Int = 0,
    val layout: Layout = Layout.AUTO,
    val chords: Boolean = true,
)

fun makeScore(title: String, listened: Listened, wish: Wish = Wish()): Score {
    val heard = listened.notes
    val beats = listened.beats
    val found = findKey(
        heard.filter { it.part != Part.BASS || heard.none { n -> n.part != Part.BASS } },
        when (wish.style) { Style.AUTO -> null; Style.WESTERN -> false; Style.PERSIAN -> true },
        wish.mode, wish.tonic?.let { (it - wish.move + 24) % 12 },
    )
    val key = if (wish.move == 0) found.key else Key(found.key.mode, (found.key.tonic + wish.move + 24) % 12)
    val steps = if (key.mode.persian) 2 else 1
    // The written pitch is the nearest one there is. A singer may be a little off.
    val tuned = heard.map { note ->
        val exact = note.pitch - found.tuning + wish.move
        val plain = (exact * steps).roundToInt() / steps.toFloat()
        if (steps == 1 || note.fixed) return@map note.copy(pitch = plain)
        // A quarter tone that isn't in the scale is more likely one of its neighbours played a little off.
        fun home(pitch: Float) = key.write(pitch).let { it.alter == key.signs[it.letter] }
        val choice = if (home(plain)) plain else listOf(plain - 0.5f, plain + 0.5f).filter { home(it) }.minByOrNull { abs(it - exact) }?.takeIf { plain % 1 != 0f || abs(it - exact) < 0.35f }
        note.copy(pitch = choice ?: exact.roundToInt().toFloat())
    }
    val timing = findRhythm(tuned, beats, wish.rhythm, if (listened.kind == Kind.PIANO) 0.03f else 0.045f)
    val written = tuned.map { key.write(it.pitch) }
    val hands = IntArray(tuned.size)
    val staves = staves(tuned, timing, wish.layout, hands)
    val bars = if (timing.notes.isEmpty()) emptyList() else bars(timing, staves, hands, written, key)
    val western = !key.mode.persian
    return Score(
        title, key, timing, staves, bars,
        if (western && wish.chords && !timing.free) chordNames(timing, tuned, key) else emptyList(),
        dynamics(timing, bars),
        if (timing.free) emptyList() else sections(timing, tuned, bars),
        tuned, hands, written, found.tuning,
    )
}

/** Decides which staves there are, and which hand plays what. */
private fun staves(notes: List<Heard>, timing: Timing, layout: Layout, hands: IntArray): List<Staff> {
    val voice = notes.filter { it.part == Part.VOICE }
    val main = notes.filter { it.part != Part.VOICE }
    fun clef(notes: List<Heard>): Clef {
        val middle = median(notes.map { it.pitch })
        return if (middle >= 62) Clef.TREBLE else if (middle >= 50) Clef.TREBLE_LOW else Clef.BASS
    }
    val out = mutableListOf<Staff>()
    if (voice.isNotEmpty()) out += Staff(clef(voice), Part.VOICE, 0)
    if (main.isEmpty()) return out
    val low = main.sortedBy { it.pitch }.let { it[it.size / 20].pitch }
    val high = main.sortedBy { it.pitch }.let { it[it.size - 1 - it.size / 20].pitch }
    // Notes that sound together, or a range that no single staff can hold, need two staves.
    val sorted = main.sortedBy { it.start }
    val together = sorted.zipWithNext().count { (a, b) -> a.end - b.start > 0.1f && abs(a.pitch - b.pitch) > 0.8f }
    val two = when (layout) {
        Layout.PIANO -> true
        Layout.ONE_STAFF -> false
        Layout.AUTO -> high - low > 26 || high - low > 15 && together > 0.4f * main.size && low < 57
    }
    if (!two) { out += Staff(clef(main), Part.MAIN, 0); return out }
    split(notes, timing, hands)
    out += Staff(Clef.TREBLE, Part.MAIN, 0)
    out += Staff(Clef.BASS, Part.MAIN, 1)
    return out
}

/** Shares the notes between the two hands: neither should reach too far, or jump around more than it must. */
private fun split(notes: List<Heard>, timing: Timing, hands: IntArray) {
    val groups = timing.notes.filter { it.heard.part != Part.VOICE }.groupBy { it.start }.toSortedMap().values.toList()
    val low = 43
    val count = 34 // the border between the hands lies somewhere from low to low + count
    var now = FloatArray(count) { abs(low + it - 60) * 0.03f }
    val from = Array(groups.size) { IntArray(count) }
    fun reach(pitches: List<Float>): Float {
        if (pitches.size < 2) return 0f
        val span = pitches.max() - pitches.min()
        return (if (span > 12) (span - 12) * 0.8f else 0f) + max(0, pitches.size - 5) * 3f + if (span > 16) 6f else 0f
    }
    for ((g, group) in groups.withIndex()) {
        val next = FloatArray(count)
        val before = groups.getOrNull(g - 1)?.takeIf { group.first().heard.start - it.first().heard.start < 0.35f }.orEmpty()
        val pitches = group.map { it.heard.pitch }
        val near = pitches + before.map { it.heard.pitch }
        for (s in 0 until count) {
            val border = low + s - 0.25f
            var cost = reach(pitches.filter { it < border }) + reach(pitches.filter { it >= border })
            // Quick notes one after another also have to lie within reach.
            cost += 0.5f * (reach(near.filter { it < border }) + reach(near.filter { it >= border }))
            cost += abs(low + s - 60) * 0.03f
            val gap = pitches.minOf { abs(it - border) }
            if (gap < 2) cost += (2 - gap) * 0.25f
            // A hand with nothing to do can help the other.
            if (pitches.size > 2 && (pitches.all { it < border } || pitches.all { it >= border })) cost += 0.5f
            var best = Float.MAX_VALUE
            for (p in 0 until count) {
                val c = now[p] + abs(p - s) * 0.22f
                if (c < best) { best = c; from[g][s] = p }
            }
            next[s] = best + cost
        }
        now = next
    }
    var s = now.indices.minBy { now[it] }
    for (g in groups.indices.reversed()) {
        for (note in groups[g]) {
            val hand = notes[note.id].hand ?: if (notes[note.id].part == Part.BASS || notes[note.id].pitch < low + s - 0.25f) 1 else 0
            hands[note.id] = hand
            note.graces.forEach { hands[it] = hand }
        }
        s = from[g][s]
    }
}

/** A chord on its way to the page. */
private class Chord(val start: Int, var end: Int, val notes: List<Timed>)

private fun bars(timing: Timing, staves: List<Staff>, hands: IntArray, written: List<Written>, key: Key): List<Bar> {
    val meter = timing.meter
    val last = timing.notes.maxOf { it.start + 3 }
    val edges = mutableListOf(0)
    if (timing.free) {
        // Without bars a line breaks where the player breathes, or at any note if they never do.
        val starts = timing.notes.map { it.start }.distinct().sorted()
        val end = timing.notes.maxOf { it.end }
        for (at in starts) {
            val length = at - edges.last()
            if (length >= 48 && at in timing.pauses || length >= 96) edges += at
        }
        edges += end
    } else {
        while (edges.last() < last) edges += edges.last() + meter.barTicks
    }
    val lines = staves.map { staff ->
        val own = timing.notes.filter { (it.heard.part == Part.VOICE) == (staff.part == Part.VOICE) && (staff.part == Part.VOICE || hands[it.id] == staff.hand) }
        voices(own, if (timing.free) QUARTER else meter.beatTicks, edges, if (staves.count { it.part != Part.VOICE } > 1 && staff.part != Part.VOICE) staff.hand else null)
    }
    return (0 until edges.size - 1).map { b ->
        val from = edges[b]
        val to = edges[b + 1]
        val parts = lines.map { voices ->
            val state = key.signs.copyOf().let { signs -> mutableMapOf<Int, Float>() to signs }
            val shown = voices.map { voice -> events(voice, from, to, timing, written) }
            if (shown.all { it.isEmpty() } && !timing.free) return@map Stave(listOf(listOf(Event(from, to - from, 96, 0, 1, emptyList()))))
            Stave(quiet(signed(shown, state.first, state.second)))
        }
        Bar(from, to - from, parts, !timing.free)
    }
}

/**
 * Makes one or two rows of chords out of all the notes of a hand. Usually everything fits into one,
 * where every chord lasts until the next. Long notes under a moving tune need a second one.
 */
private fun voices(notes: List<Timed>, beat: Int, edges: List<Int>, hand: Int?): List<List<Chord>> {
    val groups = notes.groupBy { it.start }.toSortedMap()
    val starts = groups.keys.toList()
    val upper = mutableListOf<Chord>()
    val lower = mutableListOf<Chord>()
    fun bar(tick: Int) = edges.indexOfLast { it <= tick }
    // The tune may be held above moving notes, and the bass below them. Everything else that lasts long is only the pedal.
    val second = mutableSetOf<Timed>()
    val below = mutableMapOf<Int, Boolean>()
    for ((bar, inBar) in notes.groupBy { bar(it.start) }) {
        fun held(under: Boolean) = inBar.filter { note ->
            val covered = inBar.filter { it.start > note.start && it.start < note.end - 3 }
            note.end - note.start >= max(24, beat) && note.heard.length > 0.35f && covered.map { it.start }.distinct().size >= 2 &&
                covered.count { if (under) it.heard.pitch < note.heard.pitch + 1.5f else it.heard.pitch > note.heard.pitch - 1.5f } == 0
        }
        val under = hand != 0
        // On a single staff only a real bass counts. Everything else are strings that go on ringing.
        val long = held(under).filter { note -> hand != null || inBar.filter { it.start in note.start until note.end && it != note }.all { it.heard.pitch - note.heard.pitch > 6.5f } }
        if (long.isEmpty() || long.size * 2 > inBar.size) continue
        // The same voice also plays what comes between its long notes, as long as it stays on its side.
        val line = long.toMutableSet()
        for (note in inBar - line) {
            val beside = inBar.filter { it !in line && it.start == note.start && it != note }
            if (line.none { note.start < it.end && note.start > it.start || note.start == it.start } && beside.isNotEmpty() && beside.all { if (under) it.heard.pitch > note.heard.pitch else it.heard.pitch < note.heard.pitch }) line += note
        }
        below[bar] = under
        second += line
    }
    fun chords(notes: List<Timed>, out: MutableList<Chord>, all: List<Int>) {
        val own = notes.groupBy { it.start }.toSortedMap()
        val at = own.keys.toList()
        for ((i, start) in at.withIndex()) {
            val group = own.getValue(start)
            val next = at.getOrNull(i + 1)
            var end = group.maxOf { it.end }
            if (next != null) {
                val whole = next - start
                val silent = next - end
                // A short gap is only the finger on its way. It isn't written.
                end = if (end >= next || silent < 12 || silent < 0.45f * whole && silent < 24) next else end
                // The end of a note is heard less exactly than its beginning.
                if (end < next) end = tidy(start, end, beat).coerceAtMost(next)
            } else {
                val edge = edges.firstOrNull { it > start } ?: end
                end = if (edge - end < 24) edge else tidy(start, end, beat)
            }
            out += Chord(start, end, group)
        }
    }
    chords(notes.filter { it !in second || below[bar(it.start)] == false }.let { it }, upper, starts)
    if (second.isEmpty()) return listOf(upper)
    // In a bar with two voices the higher one goes to the upper voice, whichever moves.
    upper.clear()
    val high = notes.filter { note -> val b = bar(note.start); b !in below || (note in second) != below.getValue(b) }
    val low = notes.filter { note -> val b = bar(note.start); b in below && (note in second) == below.getValue(b) }
    chords(high, upper, starts)
    chords(low, lower, starts)
    // Nothing of a bar with two voices reaches into one with a single voice, where the other would stand in its way.
    for (chord in lower) {
        val edge = edges.firstOrNull { it > chord.start } ?: chord.end
        if (bar(edge) !in below) chord.end = min(chord.end, edge)
    }
    return listOf(upper, lower)
}

/** Where a note that is heard until [end] should end on paper: on the simplest place nearby. */
private fun tidy(start: Int, end: Int, beat: Int): Int {
    val step = if (beat == 36) 12 else if (start % 3 != 0) 8 else if (end - start >= 10) 12 else 6
    val place = (end / step.toFloat()).roundToInt() * step
    return if (place > start) place else (start / step + 1) * step
}

/** Cuts the row of chords at the bar lines and fills the holes with rests. */
private fun events(voice: List<Chord>, from: Int, to: Int, timing: Timing, written: List<Written>): List<Event> {
    val own = voice.filter { it.start < to && it.end > from }
    if (own.isEmpty()) return emptyList()
    val out = mutableListOf<Event>()
    val meter = timing.meter
    val beat = if (timing.free) QUARTER else meter.beatTicks
    // A beat with a note that is on no half, quarter or eighth of it is a triplet.
    val marks = own.flatMap { listOf(max(it.start, from), min(it.end, to)) }.map { it - from }
    val triplets = marks.filter { beat == QUARTER && it % 3 != 0 }.map { it / beat }.toSet()
    fun rests(a: Int, b: Int) {
        for (piece in pieces(a, b, to - from, beat, meter, triplets, true)) out += Event(from + piece.start, piece.length, piece.value, piece.dots, piece.tuplet, emptyList())
    }
    var at = 0
    for (chord in own) {
        val start = max(chord.start, from) - from
        val end = min(chord.end, to) - from
        if (start > at) rests(at, start)
        if (end <= max(at, start)) continue
        val parts = if (timing.free) freePieces(start, end) else pieces(start, end, to - from, beat, meter, triplets, false)
        for ((i, piece) in parts.withIndex()) {
            val begins = i == 0 && chord.start >= from
            val goesOn = i < parts.size - 1 || chord.end > to
            val heads = chord.notes.map { Head(it.id, written[it.id], false, !begins, goesOn) }.distinctBy { it.written }.sortedBy { it.written.step * 10 + it.written.alter }
            out += Event(from + piece.start, piece.length, piece.value, piece.dots, piece.tuplet, heads, graces = if (begins) chord.notes.flatMap { it.graces }.map { written[it] } else emptyList(), tremble = chord.notes.any { it.heard.tremble })
        }
        at = end
    }
    if (at < to - from && !timing.free) rests(at, to - from)
    return out
}

private class Piece(val start: Int, val length: Int, val value: Int, val dots: Int, val tuplet: Int)

private val VALUES = intArrayOf(96, 48, 24, 12, 6, 3)

/** Without bars every length may stand as it is. */
private fun freePieces(start: Int, end: Int): List<Piece> {
    val out = mutableListOf<Piece>()
    var at = start
    while (end - at >= 3) {
        val left = end - at
        val value = VALUES.first { it <= left }
        val dotted = value >= 6 && value * 3 / 2 <= left
        val length = if (dotted) value * 3 / 2 else value
        out += Piece(at, length, value, if (dotted) 1 else 0, 1)
        at += length
    }
    return out
}

/**
 * Divides a length into notes so that one can see the beats: a note may begin on a beat and last over the
 * next ones, but one that begins between two beats is tied over to the next.
 */
private fun pieces(start: Int, end: Int, bar: Int, beat: Int, meter: Meter, triplets: Set<Int>, rest: Boolean): List<Piece> {
    if (rest && start == 0 && end == bar) return listOf(Piece(0, bar, 96, 0, 1))
    val out = mutableListOf<Piece>()
    var at = start
    while (at < end) {
        val left = end - at
        val inBeat = at % beat
        val here = at / beat
        val toBeat = beat - inBeat
        if (beat == QUARTER && here in triplets) {
            // Triplets stay within their beat.
            val most = min(left, toBeat)
            val value = if (most == 24) 24 else intArrayOf(16, 12, 8, 4, 2, 1).first { it <= most }
            out += when (value) {
                24 -> Piece(at, 24, 24, 0, 1)
                12 -> Piece(at, 12, 12, 1, 3)
                else -> Piece(at, value, value * 3 / 2, 0, 3)
            }
            at += value
            continue
        }
        if (beat == 36) {
            val most = when {
                inBeat == 0 && left >= 144 && at % 144 == 0 && bar >= 144 -> 144
                inBeat == 0 && left >= 72 && (bar != 144 || at % 72 == 0) -> 72
                inBeat == 0 && left >= 36 -> 36
                else -> min(left, toBeat)
            }
            out += single(at, most, rest)
            at += out.last().length
            continue
        }
        // How far one note may reach from here.
        val half = if (bar == 96) 48 else bar
        val toHalf = half - at % half
        // The next beat that has triplets can't be covered by a length that ends inside of it.
        val limit = (here + 1..(end - 1) / beat).firstOrNull { it in triplets && end < (it + 1) * beat }?.let { it * beat - at } ?: left
        val reach = min(left, limit)
        val most = when {
            inBeat == 0 && at % half == 0 -> reach
            inBeat == 0 && rest -> min(reach, if (at % 48 == 0) toHalf else beat)
            // A quarter, a half and a quarter are easy to read.
            inBeat == 0 -> if (bar == 96 && at == 24 && reach == 48) 48 else min(reach, toHalf)
            rest -> min(reach, if (inBeat % 12 == 0) toBeat else 12 - inBeat % 12)
            // An eighth, a quarter and an eighth, but not over the middle of the bar.
            inBeat == 12 && reach >= 24 && toHalf >= 36 && reach < 36 -> 24
            else -> min(reach, toBeat)
        }
        out += single(at, most, rest)
        at += out.last().length
    }
    return out
}

/** The longest single note or dotted note that fits. */
private fun single(at: Int, most: Int, rest: Boolean): Piece {
    for (value in VALUES) {
        if (value >= 6 && value * 3 / 2 <= most && (!rest || value >= 24 && most == value * 3 / 2 && at % 36 == 0 || value < 24 && most == value * 3 / 2 && at % 12 == 0)) return Piece(at, value * 3 / 2, value, 1, 1)
        if (value <= most) return Piece(at, value, value, 0, 1)
    }
    return Piece(at, max(1, most), 3, 0, 1)
}

/** Writes a sharp, flat, koron or natural only where it is needed: once a bar for each line. */
private fun signed(voices: List<List<Event>>, now: MutableMap<Int, Float>, signs: FloatArray): List<List<Event>> {
    val order = voices.flatMapIndexed { v, voice -> voice.mapIndexed { i, event -> Triple(event, v, i) } }.sortedBy { it.first.tick }
    val out = voices.map { it.toMutableList() }
    for ((event, v, i) in order) {
        if (event.rest) continue
        val heads = event.heads.map { head ->
            val step = head.written.step
            val current = now[step] ?: signs[head.written.letter]
            val needed = current != head.written.alter && !head.tied
            now[step] = head.written.alter
            Head(head.id, head.written, needed, head.tied, head.ties)
        }
        out[v][i] = Event(event.tick, event.length, event.value, event.dots, event.tuplet, heads, event.hidden, event.graces, event.tremble)
    }
    return out
}

/** With two voices on one staff, a rest is only worth showing if nothing else sounds. */
private fun quiet(voices: List<List<Event>>): List<List<Event>> {
    if (voices.count { voice -> voice.any { !it.rest } } < 2) return voices
    return voices.mapIndexed { v, voice ->
        val others = voices.filterIndexed { i, _ -> i != v }.flatten()
        voice.map { event ->
            if (!event.rest) return@map event
            val over = others.filter { it.tick < event.tick + event.length && it.tick + it.length > event.tick }
            val hide = over.any { !it.rest } || v == 1
            Event(event.tick, event.length, event.value, event.dots, event.tuplet, event.heads, hide)
        }
    }
}

private val CHORDS = listOf(
    "" to intArrayOf(0, 4, 7), "m" to intArrayOf(0, 3, 7), "7" to intArrayOf(0, 4, 7, 10), "maj7" to intArrayOf(0, 4, 7, 11),
    "m7" to intArrayOf(0, 3, 7, 10), "dim" to intArrayOf(0, 3, 6), "aug" to intArrayOf(0, 4, 8), "sus4" to intArrayOf(0, 5, 7),
)

/** Names the harmony of every half bar, and leaves out what doesn't change. */
private fun chordNames(timing: Timing, notes: List<Heard>, key: Key): List<Sign> {
    if (timing.notes.isEmpty()) return emptyList()
    val meter = timing.meter
    val step = if (meter.beats % 2 == 0 && meter.beatTicks * meter.beats >= 96) meter.barTicks / 2 else meter.barTicks
    val end = timing.notes.maxOf { it.start } + 1
    val count = (end + step - 1) / step
    val names = CHORDS.size * 12
    // The likeliest row of chords. Staying is easier than changing, above all in the middle of a bar.
    val fit = Array(count) { FloatArray(names + 1) }
    for (i in 0 until count) {
        val from = i * step
        val weight = FloatArray(12)
        var low = Float.MAX_VALUE
        var bass = -1
        for (note in timing.notes) {
            if (note.start >= from + step || note.end <= from) continue
            val part = (min(note.end, from + step) - max(note.start, from)).toFloat() / step
            val pitch = notes[note.id].pitch.roundToInt()
            weight[Math.floorMod(pitch, 12)] += min(part, 0.6f) + if (note.start % meter.beatTicks == 0) 0.15f else 0f
            if (note.start < from + step / 2 && notes[note.id].pitch < low) { low = notes[note.id].pitch; bass = Math.floorMod(pitch, 12) }
        }
        val sum = weight.sum()
        fit[i][names] = 0.35f
        if (sum < 0.2f || weight.count { it > 0.08f * sum } < 2) { for (n in 0 until names) fit[i][n] = -0.6f; continue }
        for (n in 0 until names) {
            val tones = CHORDS[n / 12].second
            val root = n % 12
            var inside = 0f
            var missing = 0
            for (tone in tones) { val w = weight[(root + tone) % 12]; inside += w; if (w < 0.06f * sum) missing++ }
            fit[i][n] = 2 * inside / sum - 1 - missing * 0.28f + (if (bass == root) 0.22f else 0f) - floatArrayOf(0f, 0f, 0.09f, 0.12f, 0.1f, 0.12f, 0.2f, 0.16f)[n / 12]
        }
    }
    var now = fit[0].copyOf()
    val from = Array(count) { IntArray(names + 1) }
    for (i in 1 until count) {
        val best = now.indices.maxBy { now[it] }
        val price = if (i * step % meter.barTicks == 0) 0.3f else 0.5f
        now = FloatArray(names + 1) { n -> if (now[n] >= now[best] - price) { from[i][n] = n; now[n] + fit[i][n] } else { from[i][n] = best; now[best] - price + fit[i][n] } }
    }
    val path = IntArray(count)
    path[count - 1] = now.indices.maxBy { now[it] }
    for (i in count - 1 downTo 1) path[i - 1] = from[i][path[i]]
    return (0 until count).filter { path[it] != names && (it == 0 || path[it] != path[it - 1]) }.map { i ->
        val root = key.write(60f + path[i] % 12)
        Sign(i * step, root.name + CHORDS[path[i] / 12].first)
    }
}

private val LOUDNESS = listOf("pp" to 0.3f, "p" to 0.42f, "mp" to 0.52f, "mf" to 0.62f, "f" to 0.74f, "ff" to 2f)

/** How loud it is, written where it changes and stays that way. */
private fun dynamics(timing: Timing, bars: List<Bar>): List<Sign> {
    val out = mutableListOf<Sign>()
    var now = -1
    var at = 0
    while (at < bars.size) {
        val until = min(at + 4, bars.size)
        val forces = timing.notes.filter { it.start >= bars[at].start && it.start < bars[until - 1].end }.map { it.heard.force }.sorted()
        if (forces.size >= 4) {
            val loud = forces[forces.size * 2 / 3]
            val name = LOUDNESS.indexOfFirst { loud < it.second }
            // Only a clear change is worth a sign.
            val border = if (now < 0) 0f else if (name > now) LOUDNESS[now].second else if (name < now) LOUDNESS[name].second else 0f
            if (now < 0 || name != now && abs(loud - border) > 0.03f) { out += Sign(bars[at].start, LOUDNESS[name].first); now = name }
        }
        at = until
    }
    return out
}

/** Finds parts that come again: the bars are compared in groups of four, first with their tune and then their harmony. */
private fun sections(timing: Timing, notes: List<Heard>, bars: List<Bar>): List<Sign> {
    val size = if (bars.size >= 48) 8 else 4
    if (bars.size < size * 2) return emptyList()
    val blocks = (0 until bars.size step size).map { from ->
        val until = min(from + size, bars.size)
        val picture = FloatArray(size * 8 * 12)
        for (note in timing.notes) if (note.start >= bars[from].start && note.start < bars[until - 1].end) {
            val slot = ((note.start - bars[from].start) * 8f / timing.meter.barTicks).toInt().coerceIn(0, size * 8 - 1)
            picture[slot * 12 + Math.floorMod(notes[note.id].pitch.roundToInt(), 12)] += 1f
        }
        picture
    }
    fun alike(a: FloatArray, b: FloatArray): Float {
        var both = 0f; var x = 0f; var y = 0f
        for (i in a.indices) { both += a[i] * b[i]; x += a[i] * a[i]; y += b[i] * b[i] }
        return if (x == 0f || y == 0f) 0f else both / kotlin.math.sqrt(x * y)
    }
    val names = mutableListOf<Int>()
    val first = mutableListOf<Int>()
    for ((i, block) in blocks.withIndex()) {
        val same = first.indices.maxByOrNull { alike(blocks[first[it]], block) }?.takeIf { alike(blocks[first[it]], block) > 0.6f }
        if (same != null) names += same
        // A new part has to last. Two groups that differ only a little belong together.
        else if (i > 0 && alike(blocks[i - 1], block) > 0.4f || i == blocks.size - 1 && bars.size % size in 1..size / 2) names += names.last()
        else { names += first.size; first += i }
    }
    val times = IntArray(26)
    val out = mutableListOf<Sign>()
    for (i in names.indices) {
        if (i > 0 && names[i] == names[i - 1] || names[i] >= 26) continue
        times[names[i]]++
        out += Sign(bars[i * size].start, "${'A' + names[i]}" + if (times[names[i]] > 1) times[names[i]] else "")
    }
    return if (out.size < 2) emptyList() else out
}

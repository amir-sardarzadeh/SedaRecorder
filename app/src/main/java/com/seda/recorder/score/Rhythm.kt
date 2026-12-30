package com.seda.recorder.score

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Lengths are counted in ticks. A quarter note has 24, so that triplets and thirty-seconds come out even. */
const val QUARTER = 24

/** 3/4 has 3 beats of a quarter. 6/8 has 2 beats of three eighths, which is [compound]. */
data class Meter(val beats: Int, val compound: Boolean) {
    val beatTicks get() = if (compound) 36 else QUARTER
    val barTicks get() = beats * beatTicks
    val top get() = if (compound) beats * 3 else beats
    val bottom get() = if (compound) 8 else 4
}

/** When every tick sounds. Between two known places the time runs evenly. */
class Clock(private val ticks: IntArray, private val seconds: FloatArray) {
    fun seconds(tick: Float): Float {
        if (ticks.size < 2) return seconds.firstOrNull() ?: 0f
        var i = ticks.binarySearch(tick.toInt()).let { if (it < 0) -it - 2 else it }
        i = i.coerceIn(0, ticks.size - 2)
        return seconds[i] + (tick - ticks[i]) * (seconds[i + 1] - seconds[i]) / (ticks[i + 1] - ticks[i])
    }

    fun tick(time: Float): Float {
        if (ticks.size < 2) return 0f
        var i = seconds.binarySearch(time).let { if (it < 0) -it - 2 else it }
        i = i.coerceIn(0, ticks.size - 2)
        return ticks[i] + (time - seconds[i]) * (ticks[i + 1] - ticks[i]) / (seconds[i + 1] - seconds[i])
    }
}

/** A heard note with its place in the bars. [id] is its number in the list of heard notes. */
data class Timed(val id: Int, val heard: Heard, val start: Int, val end: Int, /** Quick notes that lead to this one, by their numbers. */ val graces: List<Int> = emptyList())

/** The notes in time. [pauses] are places where a line may end when there are no bars. */
class Timing(val notes: List<Timed>, val meter: Meter, val clock: Clock, val bpm: Float, val free: Boolean, val pauses: List<Int> = emptyList())

/** Everything about the rhythm that the user can decide instead of the app. */
data class RhythmWish(
    val meter: Meter? = null,
    /** True writes no bars, as for an āvāz. */
    val free: Boolean? = null,
    /** 2 counts twice as fast, 0.5 half as fast. */
    val speed: Float = 1f,
    /** Moves the bar lines by this many beats. */
    val shift: Int = 0,
    val detail: Detail = Detail.NORMAL,
)

/** How closely the written rhythm follows what was played. */
enum class Detail { SIMPLE, NORMAL, EXACT }

/** Notes that begin at the same moment, or nearly. */
internal class Strike(val time: Float, val notes: List<Int>, val parts: Set<Part>)

internal fun strikes(notes: List<Heard>): List<Strike> {
    val out = mutableListOf<Strike>()
    var group = mutableListOf<Int>()
    fun close() {
        if (group.isEmpty()) return
        val weight = group.sumOf { notes[it].force.toDouble() + 0.1 }
        out += Strike((group.sumOf { notes[it].start * (notes[it].force + 0.1) } / weight).toFloat(), group, group.map { notes[it].part }.toSet())
        group = mutableListOf()
    }
    for (i in notes.indices.sortedBy { notes[it].start }) {
        if (group.isNotEmpty() && (notes[i].start - notes[group.first()].start > 0.05f || group.any { abs(notes[it].pitch - notes[i].pitch) < 0.4f })) close()
        group += i
    }
    close()
    return out
}

/** Finds very short notes that only lead to the next one, and to which note they belong. */
private fun graces(strikes: List<Strike>, notes: List<Heard>): Map<Int, List<Int>> {
    val found = mutableMapOf<Int, List<Int>>()
    for (i in 0 until strikes.size - 1) {
        val id = strikes[i].notes.singleOrNull() ?: continue
        val gap = strikes[i + 1].time - strikes[i].time
        val target = strikes[i + 1].notes.minBy { abs(notes[it].pitch - notes[id].pitch) }
        if (gap > 0.095f || notes[id].length > 0.16f || notes[target].length < 0.2f || abs(notes[target].pitch - notes[id].pitch) !in 0.8f..4.2f) continue
        // In a fast run every note counts.
        if (i > 0 && strikes[i].time - strikes[i - 1].time < 0.12f || i + 2 < strikes.size && strikes[i + 2].time - strikes[i + 1].time < 0.15f) continue
        found[target] = found[target].orEmpty() + id
    }
    return found
}

/** [blur] is by how many seconds a note may miss its place. */
fun findRhythm(notes: List<Heard>, beats: Beats, wish: RhythmWish = RhythmWish(), blur: Float = 0.03f): Timing {
    val all = strikes(notes)
    val graces = graces(all, notes)
    val small = graces.values.flatten().toSet()
    val strikes = all.filter { it.notes.first() !in small }
    val timing = place(notes, strikes, beats, wish, blur)
    return if (graces.isEmpty()) timing else Timing(timing.notes.map { if (it.id in graces) it.copy(graces = graces.getValue(it.id)) else it }, timing.meter, timing.clock, timing.bpm, timing.free, timing.pauses)
}

private fun place(notes: List<Heard>, strikes: List<Strike>, beats: Beats, wish: RhythmWish, blur: Float): Timing {
    // Drums and many instruments make a very even beat, and then it doesn't matter that not every note was heard in time.
    val uneven = if (beats.times.size < 6) 1f else unevenness(beats.times)
    val steady = beats.sure > 0.35f && uneven < 0.09f && looseness(beats.times, strikes) < 0.45f + ((0.055f - uneven) / 0.03f).coerceIn(0f, 1f) * 0.4f * beats.sure
    if (wish.free ?: !steady || beats.times.size < 4 || strikes.isEmpty()) return withoutBars(notes, strikes, wish)

    var counted = atSpeed(beats, wish.speed)
    if (wish.meter != null) counted = regrouped(counted, strikes, wish.meter.compound)
    val lines = extended(toStrikes(counted.times, strikes), notes)
    val before = lines.second
    val times = lines.first
    var fits = divide(times, strikes, prices(wish.detail), blur)
    val compound = wish.meter?.compound ?: inThrees(fits)
    if (compound) fits = divide(times, strikes, compoundPrices(wish.detail), blur)
    val bars = FloatArray(times.size) { counted.bars.getOrElse(it - before) { 0f } }
    val (perBar, phase) = bars(times, bars, notes, strikes, compound, wish.meter)
    val meter = Meter(perBar, compound)

    // The first bar line comes at or before the first note, and an upbeat gets a bar with rests before it.
    val first = Math.floorMod(phase + wish.shift, perBar)
    val offset = if (first == 0) 0 else perBar - first
    val beatTicks = meter.beatTicks
    val ticks = IntArray(times.size) { (it + offset) * beatTicks }
    val clock = Clock(ticks, times)
    val timed = mutableListOf<Timed>()
    for (strike in strikes) {
        val beat = beatAt(times, strike.time)
        var step = nearest(times, beat, strike.time, fits[beat])
        var at = beat
        if (step == fits[beat]) { at++; step = 0 }
        val start = (at + offset) * beatTicks + (step * beatTicks.toFloat() / fits[beat]).roundToInt()
        for (id in strike.notes) {
            val end = notes[id].end
            val b = beatAt(times, end)
            val grid = max(fits[b], if (compound) 3 else 2)
            val last = (b + offset) * beatTicks + (nearest(times, b, end, grid) * beatTicks.toFloat() / grid).roundToInt()
            timed += Timed(id, notes[id], start, max(last, start + beatTicks / max(fits[beat], 4)))
        }
    }
    // Two strikes that ended up in the same place are one chord, but never the same key twice.
    val single = timed.groupBy { it.start to (it.heard.pitch * 2).roundToInt() to it.heard.part }.map { (_, same) -> same.maxBy { it.heard.force } }
    val period = median(times.toList().zipWithNext { a, b -> b - a })
    return Timing(single.sortedWith(compareBy({ it.start }, { it.heard.pitch })), meter, clock, 60 / period, false)
}

/** 0 when all strikes lie on simple parts of the beats, about 1 when they lie anywhere, as in an āvāz. */
internal fun looseness(times: FloatArray, strikes: List<Strike>): Float {
    val fits = divide(times, strikes)
    var sum = 0f
    var count = 0
    for (strike in strikes) {
        if (strike.time < times.first() - 0.03f || strike.time > times.last() + 0.03f) continue
        val beat = beatAt(times, strike.time)
        val step = (times[beat + 1] - times[beat]) / fits[beat]
        // By chance a strike is a quarter of a step away from the nearest part.
        sum += min(1f, abs(strike.time - times[beat] - nearest(times, beat, strike.time, fits[beat]) * step) / (step / 4)) + if (fits[beat] > 4) 0.3f else 0f
        count++
    }
    return if (count == 0) 1f else sum / count
}

private fun inThrees(fits: IntArray): Boolean {
    val ternary = fits.count { it == 3 || it == 6 }
    return ternary > 1.5f * fits.count { it == 2 || it == 4 || it == 8 } && ternary > fits.size * 0.25f
}

/**
 * The same notes can be counted in twos or in threes: 3/4 and 6/8 have equally long bars. When the
 * user picks the other way, the small steps stay as they are and get different beats.
 */
private fun regrouped(beats: Beats, strikes: List<Strike>, compound: Boolean): Beats {
    val times = beats.times
    val fits = divide(times, strikes)
    if (inThrees(fits) == compound || times.size < 4) return beats
    val old = if (compound) 2 else 3
    val new = if (compound) 3 else 2
    val steps = (times.size - 1) * old
    fun time(step: Int) = times[step / old].let { if (step % old == 0) it else it + (times[step / old + 1] - it) * (step % old) / old }
    // The beats begin where most strikes are.
    val shift = (0 until new).maxBy { from ->
        (from..steps step new).count { step -> strikes.any { abs(it.time - time(step)) < 0.06f } } + (from..steps step new).filter { it % old == 0 }.sumOf { beats.bars[it / old].toDouble() } * 2
    }
    val kept = (shift..steps step new).toList()
    return Beats(FloatArray(kept.size) { time(kept[it]) }, FloatArray(kept.size) { if (kept[it] % old == 0) beats.bars[kept[it] / old] else 0f }, beats.sure)
}

/** How much the length of the beats jumps around. A slow change is fine, that is only expression. */
internal fun unevenness(times: FloatArray): Float {
    val lengths = times.toList().zipWithNext { a, b -> b - a }
    val off = lengths.indices.map { i ->
        val around = lengths.subList(max(0, i - 3), min(lengths.size, i + 4))
        abs(ln(lengths[i] / (around.sum() / around.size)))
    }
    return off.sum() / off.size
}

internal fun median(values: List<Float>) = if (values.isEmpty()) 0f else values.sorted()[values.size / 2]

private fun atSpeed(beats: Beats, speed: Float): Beats = when {
    speed >= 1.5f -> {
        val times = FloatArray(beats.times.size * 2 - 1) { if (it % 2 == 0) beats.times[it / 2] else (beats.times[it / 2] + beats.times[it / 2 + 1]) / 2 }
        Beats(times, FloatArray(times.size) { if (it % 2 == 0) beats.bars[it / 2] else 0f }, beats.sure)
    }
    speed <= 0.75f && beats.times.size >= 8 -> {
        val odd = (0..1).maxBy { side -> beats.bars.filterIndexed { i, _ -> i % 2 == side }.sum() }
        val keep = beats.times.indices.filter { it % 2 == odd }
        Beats(FloatArray(keep.size) { beats.times[keep[it]] }, FloatArray(keep.size) { beats.bars[keep[it]] }, beats.sure)
    }
    else -> beats
}

/** The network counts in fiftieths of a second. The notes themselves tell more exactly where a beat is. */
private fun toStrikes(times: FloatArray, strikes: List<Strike>): FloatArray {
    val out = times.copyOf()
    for (i in times.indices) {
        val length = if (i + 1 < times.size) times[i + 1] - times[i] else times[i] - times[i - 1]
        val near = strikes.filter { abs(it.time - times[i]) < min(0.07f, length * 0.18f) }
        near.maxByOrNull { it.notes.size - 20 * abs(it.time - times[i]) }?.let { out[i] = it.time }
    }
    for (i in 1 until out.size) if (out[i] <= out[i - 1] + 0.05f) return times
    return out
}

/** Counts on before the first beat and after the last one, until every note has its place. */
private fun extended(times: FloatArray, notes: List<Heard>): Pair<FloatArray, Int> {
    val out = times.toMutableList()
    val start = notes.minOf { it.start }
    val end = notes.maxOf { it.end }
    val first = median(out.take(5).zipWithNext { a, b -> b - a })
    val last = median(out.takeLast(5).zipWithNext { a, b -> b - a })
    var before = 0
    while (out.first() > start + 0.03f) { out.add(0, out.first() - first); before++ }
    // The first beats may lie before the first note, where there is nothing to write.
    var skipped = 0
    while (out.size > 3 && out[1] <= start + 0.03f) { out.removeAt(0); skipped++ }
    while (out.last() < end + 0.02f) out += out.last() + last
    return out.toFloatArray() to before - skipped
}

private fun beatAt(times: FloatArray, time: Float): Int = times.binarySearch(time).let { if (it < 0) -it - 2 else it }.coerceIn(0, times.size - 2)

private fun nearest(times: FloatArray, beat: Int, time: Float, steps: Int) =
    ((time - times[beat]) / (times[beat + 1] - times[beat]) * steps).roundToInt().coerceIn(0, steps)

private val STEPS = intArrayOf(1, 2, 3, 4, 6, 8)
private fun prices(detail: Detail) = when (detail) {
    Detail.SIMPLE -> floatArrayOf(0f, 0.6f, 5f, 9f, 1000f, 1000f)
    Detail.NORMAL -> floatArrayOf(0f, 0.6f, 2f, 1.8f, 8f, 11f)
    Detail.EXACT -> floatArrayOf(0f, 0.6f, 2f, 1.8f, 4f, 4f)
}
private val COST = prices(Detail.NORMAL)

/** In 6/8 a beat has three eighths, and a half of it can't be written as simply. */
private fun compoundPrices(detail: Detail) = floatArrayOf(0f, 3f, 0.6f, 1000f, if (detail == Detail.SIMPLE) 9f else 1.8f, 1000f)

/** Into how many equal parts each beat is divided, so that its notes fall on the parts. Simple divisions are preferred. */
private fun divide(times: FloatArray, strikes: List<Strike>, prices: FloatArray = COST, blur: Float = 0.03f): IntArray {
    val beats = times.size - 1
    val inBeat = Array(beats) { mutableListOf<Strike>() }
    for (strike in strikes) inBeat[beatAt(times, strike.time)] += strike
    val total = Array(beats) { FloatArray(STEPS.size) }
    val from = Array(beats) { IntArray(STEPS.size) }
    for (beat in 0 until beats) for (s in STEPS.indices) {
        val length = times[beat + 1] - times[beat]
        var cost = if (inBeat[beat].isEmpty()) STEPS[s] * 0.01f + (if (prices[s] > 100) 1000f else 0f) else prices[s]
        val used = arrayOfNulls<Strike>(STEPS[s] + 1)
        for (strike in inBeat[beat]) {
            val step = nearest(times, beat, strike.time, STEPS[s])
            val off = strike.time - times[beat] - step * length / STEPS[s]
            cost += (off / blur).let { it * it } * 0.5f
            val other = used[step]
            used[step] = strike
            // A singer and a bass are never exactly together. That is no reason to write tiny notes.
            if (other != null) cost += if (strike.parts.none { it in other.parts }) 0.5f else if (blur > 0.03f && strike.time - other.time < 0.085f) 3f else 7f
        }
        // Parts shorter than a sixteenth of a second can hardly be played.
        if (length / STEPS[s] < 0.06f) cost += 8f
        var best = Float.MAX_VALUE
        if (beat == 0) best = 0f
        else for (p in STEPS.indices) {
            val mixed = STEPS[p] % 3 == 0 && STEPS[s] in intArrayOf(2, 4, 8) || STEPS[s] % 3 == 0 && STEPS[p] in intArrayOf(2, 4, 8)
            val c = total[beat - 1][p] + if (mixed) 1.6f else 0f
            if (c < best) { best = c; from[beat][s] = p }
        }
        total[beat][s] = best + cost
    }
    val out = IntArray(times.size) { 1 }
    var s = STEPS.indices.minBy { total[beats - 1][it] }
    for (beat in beats - 1 downTo 0) { out[beat] = STEPS[s]; s = from[beat][s] }
    return out
}

/**
 * How many beats a bar has and which beat is the first. A bar tends to begin where the network says so,
 * where the harmony changes, and where the bass or a long note comes in.
 */
private fun bars(times: FloatArray, chance: FloatArray, notes: List<Heard>, strikes: List<Strike>, compound: Boolean, wish: Meter?): Pair<Int, Int> {
    val beats = times.size - 1
    val chroma = Array(beats) { FloatArray(12) }
    for (note in notes) {
        val a = beatAt(times, note.start + 0.03f)
        val b = beatAt(times, note.end - 0.03f)
        for (beat in a..b) {
            val part = (min(note.end, times[beat + 1]) - max(note.start, times[beat])) / (times[beat + 1] - times[beat])
            if (part > 0.1f) chroma[beat][Math.floorMod(note.pitch.roundToInt(), 12)] += part * if (note.pitch < 55) 1.5f else 1f
        }
    }
    val accent = FloatArray(beats)
    val middle = median(notes.map { it.pitch })
    val usual = median(notes.map { it.length })
    // The network hears a new bar at every other beat at most, unless it doesn't know.
    val trust = 2.2f * ((0.55f - chance.average().toFloat()) / 0.2f).coerceIn(0.1f, 1f)
    for (beat in 0 until beats) {
        accent[beat] += trust * chance[beat]
        if (beat > 0) {
            var both = 0f
            var a = 0f
            var b = 0f
            for (k in 0 until 12) { both += chroma[beat][k] * chroma[beat - 1][k]; a += chroma[beat][k] * chroma[beat][k]; b += chroma[beat - 1][k] * chroma[beat - 1][k] }
            if (a > 0 && b > 0) accent[beat] += 0.8f * (1 - both / sqrt(a * b))
        }
    }
    for (strike in strikes) {
        val beat = beatAt(times, strike.time + 0.04f)
        if (abs(strike.time - times[beat]) > 0.08f) continue
        val low = strike.notes.minOf { notes[it].pitch }
        val long = strike.notes.maxOf { notes[it].length }
        accent[beat] += 0.05f * min(4, strike.notes.size) + 0.3f * ((middle - low) / 24).coerceIn(0f, 1f) + 0.3f * (long / max(usual, 0.05f) / 4).coerceIn(0f, 1f) + 0.4f * strike.notes.maxOf { notes[it].force }
    }
    // Only how much a beat stands out from its neighbours matters.
    val plain = FloatArray(beats) { i -> accent[i] - (max(0, i - 4)..min(beats - 1, i + 4)).map { accent[it] }.average().toFloat() }
    var best = Float.NEGATIVE_INFINITY
    var result = (wish?.beats ?: 4) to 0
    val choices = when { wish != null -> intArrayOf(wish.beats); compound -> intArrayOf(2, 4, 3); else -> intArrayOf(4, 3, 2) }
    for (count in choices) for (phase in 0 until count) {
        val on = plain.filterIndexed { i, _ -> i % count == phase }
        if (on.isEmpty()) continue
        // The middle of a bar of four stands out as well, only less.
        val half = if (count == 4) plain.filterIndexed { i, _ -> i % 4 == (phase + 2) % 4 }.average().toFloat() * 0.35f else 0f
        val score = (on.average().toFloat() + half) * sqrt(on.size.toFloat() / beats) * when (count) { 4 -> 1.06f; 3 -> 1f; else -> if (compound) 1.05f else 0.92f }
        if (score > best) { best = score; result = count to phase }
    }
    return result
}

/** For music without a steady beat: the lengths are written relative to each other. */
private fun withoutBars(notes: List<Heard>, strikes: List<Strike>, wish: RhythmWish): Timing {
    val meter = wish.meter ?: Meter(4, false)
    if (strikes.isEmpty()) return Timing(emptyList(), meter, Clock(intArrayOf(0, QUARTER), floatArrayOf(0f, 1f)), 60f, true)
    val gaps = strikes.zipWithNext { a, b -> b.time - a.time }
    // The usual distance between two notes becomes an eighth.
    val eighth = (median(gaps).takeIf { it > 0 } ?: 0.5f).coerceIn(0.12f, 0.6f) / wish.speed
    fun ticks(seconds: Float): Int {
        val exact = seconds / eighth * 12
        return LENGTHS.minBy { abs(ln(it / max(exact, 1f))) }
    }
    val starts = IntArray(strikes.size)
    val pauses = mutableListOf<Int>()
    var at = 0
    for (i in strikes.indices) {
        starts[i] = at
        val next = strikes.getOrNull(i + 1) ?: break
        val end = strikes[i].notes.maxOf { notes[it].end }
        val sounding = ticks(min(end, next.time) - strikes[i].time)
        val whole = ticks(next.time - strikes[i].time)
        val silent = next.time - end
        // A breath is written as a rest, but the little gap between two notes is not.
        at += if (silent > 0.35f && silent > eighth) sounding + ticks(silent) else whole
        if (silent > 0.5f || whole >= 72) pauses += at
    }
    val timed = strikes.flatMapIndexed { i, strike ->
        strike.notes.map { id ->
            val next = strikes.getOrNull(i + 1)
            val long = ticks(notes[id].end - strike.time)
            val reach = if (next != null && notes[id].end > next.time - 0.35f) max(starts[i + 1] - starts[i], if (notes[id].end > next.time + eighth) long else 0) else long
            Timed(id, notes[id], starts[i], starts[i] + max(3, reach))
        }
    }
    val tail = timed.maxOf { it.end }
    val clock = Clock(starts + tail.coerceAtLeast(starts.last() + 3), FloatArray(strikes.size + 1) { if (it < strikes.size) strikes[it].time else max(notes.maxOf { n -> n.end }, strikes.last().time + 0.05f) })
    return Timing(timed.sortedWith(compareBy({ it.start }, { it.heard.pitch })), meter, clock, 30 / eighth, true, pauses)
}

private val LENGTHS = intArrayOf(6, 12, 18, 24, 36, 48, 72, 96)

package com.seda.recorder.score

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Everything on a page is one of these. All sizes are in staff spaces, the distance between two of the five lines. */
sealed interface Ink {
    /** A sign of the music font. [note] is the heard note it belongs to, or −1. */
    class Glyph(val code: Int, val x: Float, val y: Float, val size: Float = 1f, val note: Int = -1) : Ink
    class Line(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val width: Float, val note: Int = -1) : Ink

    /** A beam: a slanted bar between two points, going down by [thick]. */
    class Beam(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val thick: Float) : Ink

    /** A tie between two heads. [bend] is how far its middle is away, upwards if negative. */
    class Tie(val x1: Float, val x2: Float, val y: Float, val bend: Float) : Ink
    class Text(val text: String, val x: Float, val y: Float, val size: Float, val look: Look, /** 0 left, 0.5 middle, 1 right. */ val align: Float = 0f) : Ink
}

enum class Look { PLAIN, BOLD, ITALIC }

/** Where a note can be tapped. */
class Spot(val note: Int, val x: Float, val y: Float)

/** One line of music with all its staves. */
class Row(
    val width: Float,
    val height: Float,
    val ink: List<Ink>,
    val spots: List<Spot>,
    /** The first tick and the one after the last. */
    val from: Int,
    val to: Int,
    /** Where the music is at each tick, for the moving line. */
    val ticks: IntArray,
    val places: FloatArray,
    /** From the top line of the first staff to the bottom line of the last. */
    val top: Float,
    val bottom: Float,
) {
    fun place(tick: Float): Float {
        if (ticks.isEmpty()) return 0f
        var i = ticks.binarySearch(tick.toInt()).let { if (it < 0) -it - 2 else it }
        i = i.coerceIn(0, max(0, ticks.size - 2))
        if (ticks.size < 2) return places[0]
        val part = ((tick - ticks[i]) / (ticks[i + 1] - ticks[i])).coerceIn(0f, 1f)
        return places[i] + part * (places[i + 1] - places[i])
    }

    fun tick(x: Float): Float {
        if (ticks.size < 2) return from.toFloat()
        val i = (places.indexOfLast { it <= x }).coerceIn(0, places.size - 2)
        return ticks[i] + ((x - places[i]) / (places[i + 1] - places[i])).coerceIn(0f, 1f) * (ticks[i + 1] - ticks[i])
    }
}

/** Signs of the music font Bravura, in the order of the SMuFL standard. */
private object Smufl {
    const val BRACE = 0xE000
    const val HEAD_WHOLE = 0xE0A2
    const val HEAD_HALF = 0xE0A3
    const val HEAD_BLACK = 0xE0A4
    const val DOT = 0xE1E7
    const val TREMOLO = 0xE222
    const val GRACE = 0xE560
    const val BREATH = 0xE4CE
    const val TRIPLET = 0xE883
    const val QUARTER = 0xE1D5
    fun clef(clef: Clef) = when (clef) { Clef.TREBLE -> 0xE050; Clef.TREBLE_LOW -> 0xE052; Clef.BASS -> 0xE062 }
    fun digit(digit: Int) = 0xE080 + digit
    fun sign(alter: Float) = when (alter) { -1f -> 0xE260; 0f -> 0xE261; 1f -> 0xE262; 2f -> 0xE263; -2f -> 0xE264; -0.5f -> 0xE460; else -> 0xE461 }
    fun signWidth(alter: Float) = when (alter) { -1f -> 0.9f; 0f -> 0.67f; 1f -> 1f; 2f -> 1f; -2f -> 1.64f; -0.5f -> 1.0f; else -> 1.2f }
    fun flag(value: Int, up: Boolean) = (when (value) { 12 -> 0xE240; 6 -> 0xE242; else -> 0xE244 }) + if (up) 0 else 1
    fun rest(value: Int) = when { value >= 96 -> 0xE4E3; value >= 48 -> 0xE4E4; value >= 24 -> 0xE4E5; value >= 12 -> 0xE4E6; value >= 6 -> 0xE4E7; else -> 0xE4E8 }
    fun dynamic(name: String) = when (name) { "pp" -> 0xE52B; "p" -> 0xE520; "mp" -> 0xE52C; "mf" -> 0xE52D; "f" -> 0xE522; else -> 0xE52F }
}

private const val HEAD = 1.18f
private const val STEM = 0.12f
private const val LINE = 0.13f
private const val BEAM = 0.5f

/** Turns a score into lines of music that are [width] staff spaces wide. */
class Engraver(private val score: Score, private val width: Float, private val numbers: Boolean = true) {

    /** An event with everything that is known about its looks before it has a place. */
    private inner class Drawn(val event: Event, val staff: Int, val voice: Int, val alone: Boolean) {
        val clef = score.staves[staff].clef
        val ys = event.heads.map { 2 - (it.written.step - clef.middle) * 0.5f }
        var up = when {
            !alone -> voice == 0
            event.rest -> true
            else -> { val top = ys.min(); val bottom = ys.max(); bottom - 2 >= 2 - top }
        }
        var x = 0f
        var shift = 0f
        var beam: List<Drawn>? = null
        var tip = 0f // where the stem ends
        val headWidth = if (event.value >= 96) 1.69f else HEAD
        /** Two neighbours can't sit above each other, one goes to the other side of the stem. */
        fun displaced(): BooleanArray {
            val out = BooleanArray(ys.size)
            val order = if (up) ys.indices.toList() else ys.indices.reversed().toList()
            for ((k, i) in order.withIndex()) if (k > 0 && abs(ys[i] - ys[order[k - 1]]) < 0.75f && !out[order[k - 1]]) out[i] = true
            return out
        }
        val signs: List<Triple<Float, Float, Float>> // alter, x to the left of the head, y
        val left: Float
        val right: Float

        init {
            val placed = mutableListOf<Triple<Float, Float, Float>>()
            val columns = mutableListOf<MutableList<Float>>()
            val away = if (!up && displaced().any { it }) HEAD else 0f
            for (i in event.heads.indices.reversed()) {
                val head = event.heads[i]
                if (!head.sign) continue
                var column = columns.indexOfFirst { used -> used.all { abs(it - ys[i]) >= 2.75f } }
                if (column < 0) { columns += mutableListOf<Float>(); column = columns.size - 1 }
                columns[column] += ys[i]
                placed += Triple(head.written.alter, away + 0.2f + column * 1.15f + Smufl.signWidth(head.written.alter), ys[i])
            }
            signs = placed
            left = max(away, placed.maxOfOrNull { it.second } ?: 0f) + event.graces.size * 1.5f + if (event.graces.isNotEmpty()) 0.4f else 0f
            right = when {
                event.rest -> 1.1f
                else -> headWidth + (if (up && displaced().any { it }) HEAD else 0f) + event.dots * 0.7f + if (event.value < 24 && up) 0.6f else 0f
            }
        }
    }

    private class Column(val tick: Int, val items: List<Drawn>, val length: Int) {
        val left get() = items.maxOf { it.left }
        val right get() = items.maxOf { it.right + it.shift }
    }

    private inner class Measure(val bar: Bar, val index: Int) {
        val items = mutableListOf<Drawn>()
        val columns: List<Column>

        init {
            for ((s, stave) in bar.staves.withIndex()) {
                val full = stave.voices.filter { voice -> voice.any { !it.rest } }
                val alone = full.size < 2
                for ((v, voice) in (if (alone) (full.ifEmpty { stave.voices.filter { it.isNotEmpty() }.take(1) }) else stave.voices).withIndex())
                    for (event in voice) if (!event.hidden) items += Drawn(event, s, v, alone)
            }
            for (s in bar.staves.indices) {
                val own = items.filter { it.staff == s }
                for (voice in 0..1) beams(own.filter { it.voice == voice })
                // Two voices that touch each other: the lower one moves aside.
                for (low in own.filter { it.voice == 1 && !it.event.rest }) {
                    val high = own.firstOrNull { it.voice == 0 && it.event.tick == low.event.tick && !it.event.rest } ?: continue
                    val gap = low.ys.min() - high.ys.max()
                    if (gap < 0.75f && !(gap == 0f && (low.event.value < 48) == (high.event.value < 48) && low.event.dots == high.event.dots)) low.shift = high.headWidth + 0.1f
                }
            }
            val ticks = items.map { it.event.tick }.distinct().sorted()
            columns = ticks.mapIndexed { i, tick -> Column(tick, items.filter { it.event.tick == tick }, (ticks.getOrNull(i + 1) ?: bar.end) - tick) }
        }

        private fun beams(voice: List<Drawn>) {
            val meter = score.meter
            fun group(at: Int): Int {
                val inBar = at - bar.start
                if (score.free) return inBar / 24
                if (meter.compound) return inBar / 36
                val size = if (meter.beats == 3) 72 else 48
                // Eighths go together over two beats, anything quicker only within one.
                val around = voice.filter { (it.event.tick - bar.start) / size == inBar / size }
                val plain = around.all { it.event.value == 12 && it.event.tuplet == 1 && !it.event.rest }
                return if (plain && (meter.beats != 3 || around.size == 6)) 1000 + inBar / size else inBar / 24
            }
            var run = mutableListOf<Drawn>()
            fun close() {
                if (run.size > 1) {
                    val group = run.toList()
                    if (group.first().alone) {
                        val far = group.flatMap { it.ys }.maxBy { abs(it - 2) }
                        group.forEach { it.up = far >= 2 }
                    }
                    group.forEach { it.beam = group }
                }
                run = mutableListOf()
            }
            for (item in voice) {
                val fits = !item.event.rest && item.event.value < 24
                if (run.isNotEmpty() && (!fits || group(item.event.tick) != group(run.first().event.tick) || run.last().event.tick + run.last().event.length != item.event.tick)) close()
                if (fits) run += item
            }
            close()
        }

        /** The room every column needs: how much at least, and how much would look good. */
        val gaps = columns.mapIndexed { i, column ->
            val least = column.right + 0.35f + (columns.getOrNull(i + 1)?.left ?: 0f)
            max(least, 0.9f) to 2.55f * (column.length / 12f).pow(0.56f)
        }
        val before = 1.1f + (columns.firstOrNull()?.left ?: 0f)
        val after = 0.3f
        fun width(stretch: Float) = before + after + gaps.sumOf { max(it.first, it.second * stretch).toDouble() }.toFloat()
        /** A bar with nothing but a rest still needs some room. */
        val empty get() = items.all { it.event.rest }
    }

    private val signature = score.key.signature
    private val braced = score.staves.count { it.part != Part.VOICE } > 1
    private val indent = if (braced) 1.2f else 0f
    private fun head(first: Boolean) = indent + 0.6f + 2.9f + (if (signature.isEmpty()) 0f else signature.sumOf { Smufl.signWidth(it.alter).toDouble() + 0.12 }.toFloat() + 0.5f) + if (first && !score.free) 2.3f else 0f

    fun rows(): List<Row> {
        val measures = score.bars.mapIndexed { i, bar -> Measure(bar, i) }
        if (measures.isEmpty()) return emptyList()
        // The best places to break: every line should be about equally full.
        val count = measures.size
        val cost = FloatArray(count + 1) { Float.MAX_VALUE }
        val from = IntArray(count + 1)
        cost[0] = 0f
        val natural = FloatArray(count) { measures[it].width(1f) }
        val least = FloatArray(count) { measures[it].width(0.62f) }
        for (end in 1..count) {
            var sum = 0f
            var small = 0f
            for (start in end - 1 downTo 0) {
                sum += natural[start]
                small += least[start]
                val room = width - head(start == 0)
                if (small > room && start < end - 1) break
                val ratio = sum / room
                val bad = if (end == count && ratio < 1) 0.1f * (1 - ratio) else if (ratio > 1) (ratio - 1) * 6 else (1 / ratio - 1) * 2
                val c = cost[start] + bad * bad + 0.02f
                if (c < cost[end]) { cost[end] = c; from[end] = start }
            }
        }
        val breaks = mutableListOf(count)
        while (breaks.first() > 0) breaks.add(0, from[breaks.first()])
        return breaks.zipWithNext().map { (a, b) -> row(measures.subList(a, b), a == 0, b == count) }
    }

    private fun row(measures: List<Measure>, first: Boolean, last: Boolean): Row {
        val ink = mutableListOf<Ink>()
        val spots = mutableListOf<Spot>()
        val start = head(first)
        val room = width - start
        // How far the columns are pulled apart so that the line ends at the margin.
        var low = 0.2f
        var high = 6f
        repeat(24) { val mid = (low + high) / 2; if (measures.sumOf { it.width(mid).toDouble() } > room) high = mid else low = mid }
        val stretch = if (last) min(low, 1.35f) else low
        var x = start
        val lines = mutableListOf<Float>()
        val ticks = mutableListOf<Int>()
        val places = mutableListOf<Float>()
        for (measure in measures) {
            var at = x + measure.before
            for ((i, column) in measure.columns.withIndex()) {
                column.items.forEach { it.x = at + it.shift }
                ticks += column.tick
                places += at + HEAD / 2
                at += max(measure.gaps[i].first, measure.gaps[i].second * stretch)
            }
            x = at + measure.after
            lines += x
        }
        ticks += measures.last().bar.end
        places += x
        val right = x

        // Everything is drawn with the top line of its staff at 0 first, then the staves are moved apart.
        val layers = score.staves.map { mutableListOf<Ink>() }
        val tops = FloatArray(layers.size) { -1f }
        val bottoms = FloatArray(layers.size) { 5f }
        val marks = score.staves.map { mutableListOf<Spot>() }
        for (s in layers.indices) {
            val layer = layers[s]
            val items = measures.flatMap { it.items }.filter { it.staff == s }
            for (item in items) stem(item)
            for (item in items) {
                draw(item, layer, marks[s], measures.first { item in it.items })
                if (item.event.rest) continue
                tops[s] = min(tops[s], min(item.ys.min() - 0.6f, item.tip - 0.2f))
                bottoms[s] = max(bottoms[s], max(item.ys.max() + 0.6f, item.tip + 0.2f))
            }
            for (group in items.mapNotNull { it.beam }.distinct()) beam(group, layer)
            triplets(items, layer).let { (a, b) -> tops[s] = min(tops[s], a); bottoms[s] = max(bottoms[s], b) }
            ties(items, layer, right, measures)
        }

        // Dynamics stand below the first staff of the instrument, between the two hands.
        val main = score.staves.indexOfFirst { it.part != Part.VOICE }.coerceAtLeast(0)
        val range = measures.first().bar.start until measures.last().bar.end
        fun at(tick: Int): Float = places[ticks.indexOfLast { it <= tick }.coerceAtLeast(0)] - HEAD / 2
        val signs = score.dynamics.filter { it.tick in range }
        if (signs.isNotEmpty()) {
            val y = bottoms[main] + 1.3f
            for (sign in signs) layers[main] += Ink.Glyph(Smufl.dynamic(sign.text), at(sign.tick) - 0.3f, y)
            bottoms[main] = y + 0.6f
        }
        val names = score.chords.filter { it.tick in range }
        if (names.isNotEmpty()) {
            val y = tops[0] - 0.7f
            var end = -10f
            for (name in names) {
                val place = max(at(name.tick), end)
                layers[0] += Ink.Text(name.text, place, y, 1.75f, Look.BOLD)
                end = place + name.text.length * 1.05f + 0.6f
            }
            tops[0] = y - 1.5f
        }
        for ((i, measure) in measures.withIndex()) {
            val section = score.sections.firstOrNull { it.tick == measure.bar.start } ?: continue
            val place = if (i == 0) indent + (if (first) 0f else 2.2f) else lines[i - 1]
            layers[0] += Ink.Text("[${section.text}]", place, tops[0] - 0.5f, 1.9f, Look.BOLD)
        }
        if (score.sections.any { it.tick in range }) tops[0] -= 2.2f

        // The staves from top to bottom.
        val offsets = FloatArray(layers.size)
        var y = -tops[0] + 0.3f
        for (s in layers.indices) {
            if (s > 0) y += max(bottoms[s - 1] + 0.7f - tops[s], if (score.staves[s].hand == 1) 7.5f else 8.5f)
            offsets[s] = y
        }
        val height = offsets.last() + bottoms.last() + 0.5f

        for ((s, layer) in layers.withIndex()) {
            val clef = score.staves[s].clef
            for (line in 0..4) ink += Ink.Line(indent, offsets[s] + line, right, offsets[s] + line, LINE)
            ink += Ink.Glyph(Smufl.clef(clef), indent + 0.6f, offsets[s] + 4 - clef.line)
            var at = indent + 0.6f + 2.9f
            for (sign in signature) {
                ink += Ink.Glyph(Smufl.sign(sign.alter), at, offsets[s] + signatureLine(sign, clef))
                at += Smufl.signWidth(sign.alter) + 0.12f
            }
            if (first && !score.free) {
                val x0 = at + if (signature.isEmpty()) 0f else 0.5f
                for ((number, line) in listOf(score.meter.top to 1f, score.meter.bottom to 3f)) {
                    val digits = number.toString()
                    digits.forEachIndexed { i, c -> ink += Ink.Glyph(Smufl.digit(c - '0'), x0 + (2 - digits.length) * 0.45f + i * 1.75f - if (digits.length > 1) 0.7f else 0f, offsets[s] + line) }
                }
            }
            layer.forEach { ink += moved(it, offsets[s]) }
            marks[s].forEach { spots += Spot(it.note, it.x, it.y + offsets[s]) }
        }

        // Bar lines join the two hands, but not the singer.
        val top = offsets.first()
        val bottom = offsets.last() + 4
        for ((i, line) in lines.withIndex()) {
            val end = last && i == lines.size - 1
            val bar = measures[i].bar
            if (!bar.line && !end) {
                if (bar.end in score.timing.pauses) ink += Ink.Glyph(Smufl.BREATH, line - 1.1f, offsets[0] - 0.6f)
                continue
            }
            for ((s, staff) in score.staves.withIndex()) {
                val until = if (braced && staff.part != Part.VOICE && s + 1 < layers.size) offsets[s + 1] + 4 else offsets[s] + 4
                if (end) {
                    ink += Ink.Line(line - 0.9f, offsets[s], line - 0.9f, until, 0.16f)
                    ink += Ink.Line(line - 0.25f, offsets[s] - LINE / 2, line - 0.25f, until + LINE / 2, 0.5f)
                } else ink += Ink.Line(line, offsets[s], line, until, 0.16f)
            }
        }
        if (layers.size > 1) ink += Ink.Line(indent, top, indent, bottom, 0.16f)
        if (braced) ink += Ink.Glyph(Smufl.BRACE, 0.35f, bottom, (bottom - offsets[main]) / 4)
        if (numbers && !first && !score.free) ink += Ink.Text("${measures.first().index + 1}", indent, offsets[0] - 1.1f, 1.35f, Look.PLAIN)
        return Row(width, height, ink, spots, range.first, range.last + 1, ticks.toIntArray(), places.toFloatArray(), top, bottom)
    }

    /** The signs at the beginning of a line have fixed places, which differ between the clefs. */
    private fun signatureLine(sign: Written, clef: Clef): Float {
        // Sharps climb up to the G above the staff, flats and korons stay a little lower.
        val high = if (sign.alter > 0) 39 else 37
        var step = 28 + sign.letter
        while (step > high) step -= 7
        while (step + 7 <= high) step += 7
        val treble = 2 - (step - 34) * 0.5f
        return if (clef == Clef.BASS) treble + 1 else treble
    }

    private fun moved(ink: Ink, y: Float): Ink = when (ink) {
        is Ink.Glyph -> Ink.Glyph(ink.code, ink.x, ink.y + y, ink.size, ink.note)
        is Ink.Line -> Ink.Line(ink.x1, ink.y1 + y, ink.x2, ink.y2 + y, ink.width, ink.note)
        is Ink.Beam -> Ink.Beam(ink.x1, ink.y1 + y, ink.x2, ink.y2 + y, ink.thick)
        is Ink.Tie -> Ink.Tie(ink.x1, ink.x2, ink.y + y, ink.bend)
        is Ink.Text -> Ink.Text(ink.text, ink.x, ink.y + y, ink.size, ink.look, ink.align)
    }

    private fun stem(item: Drawn) {
        if (item.event.rest) { item.tip = 2f; return }
        if (item.event.value >= 96) { item.tip = item.ys.average().toFloat(); return }
        val extra = if (item.event.value <= 3) 1.1f else if (item.event.value <= 6) 0.4f else 0f
        item.tip = if (item.up) min(item.ys.min() - 3.5f - extra, 2f) else max(item.ys.max() + 3.5f + extra, 2f)
        val group = item.beam ?: return
        if (item !== group.last()) return
        // One straight line over the whole group. It follows the notes, but only a little.
        val first = group.first()
        val deep = group.maxOf { depth(it) } - 1
        val need = 2.9f + 0.7f * deep
        fun near(d: Drawn) = if (d.up) d.ys.min() else d.ys.max()
        val span = item.x - first.x
        val slope = if (span <= 0) 0f else ((near(item) - near(first)).coerceIn(-1.6f, 1.6f) * 0.5f / span).coerceIn(-0.22f, 0.22f)
        val inside = group.drop(1).dropLast(1)
        val flat = inside.any { if (it.up) near(it) < min(near(first), near(item)) else near(it) > max(near(first), near(item)) }
        val tilt = if (flat) 0f else slope
        var base = if (item.up) group.minOf { near(it) - need - tilt * (it.x - first.x) } else group.maxOf { near(it) + need - tilt * (it.x - first.x) }
        base = if (item.up) min(base, 2f) else max(base, 2f)
        for (d in group) d.tip = base + tilt * (d.x - first.x)
    }

    private fun depth(item: Drawn) = if (item.event.value <= 3) 3 else if (item.event.value <= 6) 2 else 1
    private fun stemX(item: Drawn) = if (item.up) item.x + HEAD - STEM / 2 else item.x + STEM / 2

    private fun draw(item: Drawn, out: MutableList<Ink>, spots: MutableList<Spot>, measure: Measure) {
        val event = item.event
        if (event.rest) {
            val whole = event.length == measure.bar.length && !score.free
            val move = 0f
            val x = if (whole) (measure.columns.first().items.first().x + measure.columns.last().let { it.items.first().x + if (measure.columns.size == 1) 1.5f else 0f }) / 2 else item.x
            val y = (if (event.value >= 96) 1f else 2f) + move
            out += Ink.Glyph(Smufl.rest(event.value), x, y)
            repeat(event.dots) { out += Ink.Glyph(Smufl.DOT, item.x + 1.4f, 1.5f + move) }
            return
        }
        val displaced = item.displaced()
        val note = event.heads.first().id
        // Short lines for notes above and below the staff.
        val far = displaced.any { it }
        val from = item.x - 0.4f - if (far && !item.up) HEAD else 0f
        val to = item.x + item.headWidth + 0.4f + if (far && item.up) HEAD else 0f
        var line = -1
        while (line >= item.ys.min() - 0.1f) { out += Ink.Line(from, line.toFloat(), to, line.toFloat(), 0.16f); line-- }
        line = 5
        while (line <= item.ys.max() + 0.1f) { out += Ink.Line(from, line.toFloat(), to, line.toFloat(), 0.16f); line++ }
        for ((alter, left, y) in item.signs) out += Ink.Glyph(Smufl.sign(alter), item.x - left, y)
        val code = if (event.value >= 96) Smufl.HEAD_WHOLE else if (event.value >= 48) Smufl.HEAD_HALF else Smufl.HEAD_BLACK
        for ((i, head) in event.heads.withIndex()) {
            val x = item.x + if (displaced[i]) (if (item.up) HEAD - STEM else -HEAD + STEM) else 0f
            out += Ink.Glyph(code, x, item.ys[i], note = head.id)
            spots += Spot(head.id, x + HEAD / 2, item.ys[i])
            if (event.dots > 0) {
                // Dots stand between the lines.
                val y = if (item.ys[i] % 1 == 0f) item.ys[i] - 0.5f else item.ys[i]
                out += Ink.Glyph(Smufl.DOT, item.x + item.headWidth + 0.35f + (if (far && item.up) HEAD else 0f), y)
            }
        }
        if (event.value < 96) {
            val x = stemX(item)
            out += Ink.Line(x, if (item.up) item.ys.max() - 0.17f else item.ys.min() + 0.17f, x, item.tip, STEM, note)
            if (event.value < 24 && item.beam == null) out += Ink.Glyph(Smufl.flag(event.value, item.up), x - STEM / 2, item.tip, note = note)
        }
        if (event.tremble) {
            val y = if (event.value >= 96) item.ys.min() - 1.6f else if (item.up) (item.tip + item.ys.min()) / 2 - 0.2f else (item.tip + item.ys.max()) / 2 + 0.2f
            out += Ink.Glyph(Smufl.TREMOLO, if (event.value >= 96) item.x + item.headWidth / 2 else stemX(item), y)
        }
        for ((i, grace) in event.graces.withIndex()) {
            val y = 2 - (grace.step - item.clef.middle) * 0.5f
            val x = item.x - (item.signs.maxOfOrNull { it.second } ?: 0f) - (event.graces.size - i) * 1.5f - 0.1f
            var l = 5
            while (l <= y + 0.1f) { out += Ink.Line(x - 0.25f, l.toFloat(), x + 0.95f, l.toFloat(), 0.12f); l++ }
            l = -1
            while (l >= y - 0.1f) { out += Ink.Line(x - 0.25f, l.toFloat(), x + 0.95f, l.toFloat(), 0.12f); l-- }
            out += Ink.Glyph(Smufl.GRACE, x, y)
        }
    }

    private fun beam(group: List<Drawn>, out: MutableList<Ink>) {
        val up = group.first().up
        val side = if (up) 1 else -1
        fun bar(a: Float, b: Float, level: Int) {
            val first = group.first()
            val last = group.last()
            val slope = (last.tip - first.tip) / (last.x - first.x).coerceAtLeast(0.01f)
            fun y(x: Float) = first.tip + slope * (x - stemX(first)) + side * level * 0.75f - if (up) 0f else BEAM
            out += Ink.Beam(a, y(a), b, y(b), BEAM)
        }
        for (level in 0..2) {
            var from = -1
            for (i in 0..group.size) {
                val has = i < group.size && depth(group[i]) > level
                if (has && from < 0) from = i
                if (has || from < 0) continue
                if (i - 1 > from) bar(stemX(group[from]) - STEM / 2, stemX(group[i - 1]) + STEM / 2, level)
                else {
                    // A single quick note gets a short piece, towards the note it belongs to.
                    val x = stemX(group[from])
                    if (from == 0) bar(x - STEM / 2, x + 1.1f, level) else bar(x - 1.1f, x + STEM / 2, level)
                }
                from = -1
            }
        }
    }

    private fun triplets(items: List<Drawn>, out: MutableList<Ink>): Pair<Float, Float> {
        var top = 0f
        var bottom = 4f
        for (voice in items.groupBy { it.voice }.values) for (group in voice.filter { it.event.tuplet == 3 }.groupBy { it.event.tick / QUARTER }.values) {
            val up = group.count { it.up } * 2 >= group.size
            val x1 = group.first().x
            val x2 = group.last().x + HEAD
            val notes = group.filter { !it.event.rest }
            if (notes.isEmpty()) continue
            val y = if (up) min(-0.4f, notes.minOf { min(it.tip, it.ys.min() - 0.8f) }) - 0.6f else max(4.4f, notes.maxOf { max(it.tip, it.ys.max() + 0.8f) }) + 0.6f
            val middle = (x1 + x2) / 2
            val joined = group.size > 1 && group.all { it.beam != null && it.beam === group.first().beam }
            out += Ink.Glyph(Smufl.TRIPLET, middle - 0.6f, y + 0.45f, 0.85f)
            if (!joined && group.size > 1) {
                val hook = if (up) 0.6f else -0.6f
                out += Ink.Line(x1, y, middle - 0.9f, y, LINE); out += Ink.Line(middle + 0.9f, y, x2, y, LINE)
                out += Ink.Line(x1, y, x1, y + hook, LINE); out += Ink.Line(x2, y, x2, y + hook, LINE)
            }
            top = min(top, y - 0.8f)
            bottom = max(bottom, y + 0.8f)
        }
        return top to bottom
    }

    private fun ties(items: List<Drawn>, out: MutableList<Ink>, right: Float, measures: List<Measure>) {
        val first = measures.first().bar.start
        for (item in items) for ((i, head) in item.event.heads.withIndex()) {
            val above = if (item.event.heads.size > 1) i >= (item.event.heads.size + 1) / 2 || !item.up && i == item.event.heads.size - 1 else !item.up
            val bend = if (above) -0.75f else 0.75f
            val y = item.ys[i] + if (above) -0.55f else 0.55f
            if (head.ties) {
                val next = items.firstOrNull { it.event.tick == item.event.tick + item.event.length && it.event.heads.any { h -> h.id == head.id && h.tied } }
                val from = item.x + item.headWidth * 0.75f + item.event.dots * 0.3f
                val to = next?.let { it.x + HEAD * 0.25f } ?: (right - 0.1f)
                if (to > from + 0.4f) out += Ink.Tie(from, to, y, bend)
            }
            // The tie from the line above goes on here.
            if (head.tied && item.event.tick == first) out += Ink.Tie(item.x - 1.6f, item.x + HEAD * 0.25f, y, bend)
        }
    }
}

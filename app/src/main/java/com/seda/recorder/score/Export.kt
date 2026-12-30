package com.seda.recorder.score

import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.roundToInt

/** Writes the score as MusicXML, which MuseScore, Sibelius, Finale and most other programs open. */
fun musicXml(score: Score): String = buildString {
    val meter = score.meter
    fun esc(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<!DOCTYPE score-partwise PUBLIC \"-//Recordare//DTD MusicXML 4.0 Partwise//EN\" \"http://www.musicxml.org/dtds/partwise.dtd\">\n")
    append("<score-partwise version=\"4.0\">\n<work><work-title>${esc(score.title)}</work-title></work>\n<identification><encoding><software>Seda Recorder</software></encoding></identification>\n<part-list>\n")
    val voice = score.staves.indices.filter { score.staves[it].part == Part.VOICE }
    val main = score.staves.indices.filter { score.staves[it].part != Part.VOICE }
    val parts = listOf("Voice" to voice, (if (main.size > 1) "Piano" else "Instrument") to main).filter { it.second.isNotEmpty() }
    parts.forEachIndexed { i, (name, _) -> append("<score-part id=\"P${i + 1}\"><part-name>$name</part-name></score-part>\n") }
    append("</part-list>\n")
    for ((p, part) in parts.withIndex()) {
        val staves = part.second
        append("<part id=\"P${p + 1}\">\n")
        for ((b, bar) in score.bars.withIndex()) {
            append("<measure number=\"${b + 1}\">\n")
            if (b == 0) {
                append("<attributes><divisions>$QUARTER</divisions>")
                append(xmlKey(score.key))
                if (score.free) append("${xmlLength(bar)}") else append("<time><beats>${meter.top}</beats><beat-type>${meter.bottom}</beat-type></time>")
                if (staves.size > 1) append("<staves>${staves.size}</staves>")
                for ((i, s) in staves.withIndex()) {
                    val clef = score.staves[s].clef
                    append("<clef${if (staves.size > 1) " number=\"${i + 1}\"" else ""}><sign>${if (clef == Clef.BASS) "F" else "G"}</sign><line>${clef.line + 1}</line>${if (clef == Clef.TREBLE_LOW) "<clef-octave-change>-1</clef-octave-change>" else ""}</clef>")
                }
                append("</attributes>\n")
            } else if (score.free && bar.length != score.bars[b - 1].length) append("<attributes>${xmlLength(bar)}</attributes>\n")
            if (p == 0) {
                if (b == 0 && !score.free) append("<direction placement=\"above\"><direction-type><metronome><beat-unit>quarter</beat-unit>${if (meter.compound) "<beat-unit-dot/>" else ""}<per-minute>${score.bpm.roundToInt()}</per-minute></metronome></direction-type><sound tempo=\"${(score.bpm * if (meter.compound) 1.5f else 1f).roundToInt()}\"/></direction>\n")
                score.sections.firstOrNull { it.tick == bar.start }?.let { append("<direction placement=\"above\"><direction-type><rehearsal>${it.text}</rehearsal></direction-type></direction>\n") }
                for (sign in score.chords.filter { it.tick >= bar.start && it.tick < bar.end }) append(xmlChord(sign.text, sign.tick - bar.start))
            }
            if (p == parts.size - 1) for (sign in score.dynamics.filter { it.tick >= bar.start && it.tick < bar.end }) append("<direction placement=\"below\"><direction-type><dynamics><${sign.text}/></dynamics></direction-type></direction>\n")
            var at = 0
            for ((i, s) in staves.withIndex()) for ((v, events) in bar.staves[s].voices.withIndex()) {
                if (events.isEmpty()) continue
                if (at > 0) append("<backup><duration>$at</duration></backup>\n")
                at = 0
                for ((e, event) in events.withIndex()) {
                    if (event.tick - bar.start > at) { append("<forward><duration>${event.tick - bar.start - at}</duration></forward>\n"); at = event.tick - bar.start }
                    append(xmlEvent(event, bar, i * 2 + v + 1, if (staves.size > 1) i + 1 else 0, events.getOrNull(e - 1), events.getOrNull(e + 1)))
                    at += event.length
                }
            }
            if (b == score.bars.size - 1) append("<barline location=\"right\"><bar-style>light-heavy</bar-style></barline>\n") else if (!bar.line) append("<barline location=\"right\"><bar-style>none</bar-style></barline>\n")
            append("</measure>\n")
        }
        append("</part>\n")
    }
    append("</score-partwise>\n")
}

/** Music without bars still has to be cut into pieces for the file. Their lengths are there, but not shown. */
private fun xmlLength(bar: Bar) = "<time print-object=\"no\"><beats>${(bar.length + 2) / 3}</beats><beat-type>32</beat-type></time>"

private fun xmlKey(key: Key) = if (!key.mode.persian) "<key><fifths>${key.fifths}</fifths><mode>${key.mode.title}</mode></key>"
else if (key.signature.isEmpty()) "<key><fifths>0</fifths></key>"
else "<key>" + key.signature.joinToString("") { "<key-step>${LETTERS[it.letter]}</key-step><key-alter>${xmlAlter(it.alter)}</key-alter><key-accidental>${xmlSign(it.alter)}</key-accidental>" } + "</key>"

private fun xmlAlter(alter: Float) = if (alter % 1 == 0f) "${alter.toInt()}" else "$alter"
private fun xmlSign(alter: Float) = when (alter) { 1f -> "sharp"; -1f -> "flat"; 2f -> "double-sharp"; -2f -> "flat-flat"; 0.5f -> "sori"; -0.5f -> "koron"; else -> "natural" }

private fun xmlPitch(note: Written) = "<pitch><step>${LETTERS[note.letter]}</step>${if (note.alter != 0f) "<alter>${xmlAlter(note.alter)}</alter>" else ""}<octave>${note.octave}</octave></pitch>"

private fun xmlEvent(event: Event, bar: Bar, voice: Int, staff: Int, before: Event?, after: Event?): String = buildString {
    val type = when { event.value >= 96 -> "whole"; event.value >= 48 -> "half"; event.value >= 24 -> "quarter"; event.value >= 12 -> "eighth"; event.value >= 6 -> "16th"; else -> "32nd" }
    val place = "<voice>$voice</voice>"
    val number = if (staff > 0) "<staff>$staff</staff>" else ""
    val triplet = if (event.tuplet == 3) "<time-modification><actual-notes>3</actual-notes><normal-notes>2</normal-notes></time-modification>" else ""
    if (event.rest) {
        val whole = event.length == bar.length && bar.line
        append("<note${if (event.hidden) " print-object=\"no\"" else ""}><rest${if (whole) " measure=\"yes\"" else ""}/><duration>${event.length}</duration>$place")
        if (!whole) { append("<type>$type</type>"); repeat(event.dots) { append("<dot/>") }; append(triplet) }
        append("$number</note>\n")
        return@buildString
    }
    for (grace in event.graces) append("<note><grace slash=\"yes\"/>${xmlPitch(grace)}$place<type>eighth</type>$number</note>\n")
    for ((i, head) in event.heads.withIndex()) {
        append("<note>${if (i > 0) "<chord/>" else ""}${xmlPitch(head.written)}<duration>${event.length}</duration>")
        if (head.tied) append("<tie type=\"stop\"/>")
        if (head.ties) append("<tie type=\"start\"/>")
        append("$place<type>$type</type>")
        repeat(event.dots) { append("<dot/>") }
        if (head.sign) append("<accidental>${xmlSign(head.written.alter)}</accidental>")
        append(triplet)
        append(number)
        val beat = event.tick / QUARTER
        val starts = event.tuplet == 3 && (before == null || before.tuplet != 3 || before.tick / QUARTER != beat)
        val stops = event.tuplet == 3 && (after == null || after.tuplet != 3 || after.tick / QUARTER != beat)
        val extra = buildString {
            if (head.tied) append("<tied type=\"stop\"/>")
            if (head.ties) append("<tied type=\"start\"/>")
            if (i == 0 && starts != stops) append(if (starts) "<tuplet type=\"start\"/>" else "<tuplet type=\"stop\"/>")
            if (i == 0 && event.tremble) append("<ornaments><tremolo type=\"single\">3</tremolo></ornaments>")
        }
        if (extra.isNotEmpty()) append("<notations>$extra</notations>")
        append("</note>\n")
    }
}

private fun xmlChord(name: String, offset: Int): String {
    val alter = when (name.getOrNull(1)) { '♯' -> 1; '♭' -> -1; else -> 0 }
    val kind = name.drop(if (alter == 0) 1 else 2)
    val word = when (kind) { "" -> "major"; "m" -> "minor"; "7" -> "dominant"; "maj7" -> "major-seventh"; "m7" -> "minor-seventh"; "dim" -> "diminished"; "aug" -> "augmented"; else -> "suspended-fourth" }
    return "<harmony><root><root-step>${name[0]}</root-step>${if (alter != 0) "<root-alter>$alter</root-alter>" else ""}</root><kind text=\"$kind\">$word</kind>${if (offset > 0) "<offset>$offset</offset>" else ""}</harmony>\n"
}

/**
 * The piece as a MIDI file. The times are those of the recording, so that it sounds as it was played, but
 * the beats of the file are the written ones, so that programs show the same bars.
 */
fun scoreMidi(score: Score): ByteArray {
    val division = 480
    val scale = division / QUARTER
    fun ByteArrayOutputStream.number(value: Int, bytes: Int) { for (i in bytes - 1 downTo 0) write(value shr (8 * i)) }
    fun ByteArrayOutputStream.length(value: Int) {
        var shift = 21
        while (shift > 0 && value shr shift == 0) shift -= 7
        while (shift > 0) { write((value shr shift) and 0x7F or 0x80); shift -= 7 }
        write(value and 0x7F)
    }
    fun chunk(name: String, body: ByteArray) = ByteArrayOutputStream().apply { write(name.toByteArray()); number(body.size, 4); write(body) }.toByteArray()
    class Item(val tick: Int, val order: Int, val bytes: ByteArray)
    fun track(items: List<Item>): ByteArray {
        val out = ByteArrayOutputStream()
        var now = 0
        for (item in items.sortedWith(compareBy({ it.tick }, { it.order }))) { out.length(item.tick - now); out.write(item.bytes); now = item.tick }
        out.write(byteArrayOf(0, 0xFF.toByte(), 0x2F, 0))
        return chunk("MTrk", out.toByteArray())
    }
    val clock = score.timing.clock
    val head = mutableListOf<Item>()
    val meter = score.meter
    val title = score.title.toByteArray()
    head += Item(0, 0, ByteArrayOutputStream().apply { write(0xFF); write(3); length(title.size); write(title) }.toByteArray())
    if (!score.free) head += Item(0, 1, byteArrayOf(0xFF.toByte(), 0x58, 4, meter.top.toByte(), (if (meter.bottom == 8) 3 else 2).toByte(), 24, 8))
    if (!score.key.mode.persian) head += Item(0, 1, byteArrayOf(0xFF.toByte(), 0x59, 2, score.key.fifths.toByte(), if (score.key.mode == Mode.MINOR) 1 else 0))
    val end = score.timing.notes.maxOfOrNull { it.end } ?: 0
    // The tempo follows the player beat by beat.
    val beat = meter.beatTicks
    var last = 0
    for (tick in 0..end step beat) {
        val seconds = clock.seconds((tick + beat).toFloat()) - clock.seconds(tick.toFloat())
        val tempo = (seconds * QUARTER / beat * 1_000_000).toInt().coerceIn(60_000, 8_000_000)
        if (abs(tempo - last) > last / 100) { head += Item(tick * scale, 2, byteArrayOf(0xFF.toByte(), 0x51, 3, (tempo shr 16).toByte(), (tempo shr 8).toByte(), tempo.toByte())); last = tempo }
    }
    val tracks = mutableListOf(track(head))
    for ((s, staff) in score.staves.withIndex()) {
        val items = mutableListOf<Item>()
        val channel = s * 3
        items += Item(0, 0, byteArrayOf((0xC0 or channel).toByte(), (if (staff.part == Part.VOICE) 73 else 0).toByte()))
        // Quarter tones can't be written as keys. They play on a channel of their own that is bent down a little.
        val low = channel + 1
        items += Item(0, 0, byteArrayOf((0xC0 or low).toByte(), (if (staff.part == Part.VOICE) 73 else 0).toByte()))
        items += Item(0, 0, byteArrayOf((0xE0 or low).toByte(), 0, 48)) // a quarter of the usual two semitones
        for ((id, note) in score.notes.withIndex()) {
            if ((note.part == Part.VOICE) != (staff.part == Part.VOICE) || staff.part != Part.VOICE && score.staves.count { it.part != Part.VOICE } > 1 && score.hands[id] != staff.hand) continue
            val quarter = note.pitch % 1 != 0f
            val key = (if (quarter) note.pitch + 0.5f else note.pitch).roundToInt().coerceIn(0, 127)
            val on = (clock.tick(note.start) * scale).roundToInt().coerceAtLeast(0)
            val off = (clock.tick(note.end) * scale).roundToInt().coerceAtLeast(on + 10)
            val c = if (quarter) low else channel
            items += Item(on, 2, byteArrayOf((0x90 or c).toByte(), key.toByte(), (25 + note.force * 100).toInt().coerceIn(1, 127).toByte()))
            items += Item(off, 1, byteArrayOf((0x80 or c).toByte(), key.toByte(), 0))
        }
        tracks += track(items)
    }
    val out = ByteArrayOutputStream()
    out.write(chunk("MThd", ByteArrayOutputStream().apply { number(1, 2); number(tracks.size, 2); number(division, 2) }.toByteArray()))
    tracks.forEach { out.write(it) }
    return out.toByteArray()
}

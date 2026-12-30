package com.seda.recorder

import com.seda.recorder.score.Beats
import com.seda.recorder.score.Clef
import com.seda.recorder.score.Engraver
import com.seda.recorder.score.Heard
import com.seda.recorder.score.Kind
import com.seda.recorder.score.Layout
import com.seda.recorder.score.Listened
import com.seda.recorder.score.Meter
import com.seda.recorder.score.Mode
import com.seda.recorder.score.RhythmWish
import com.seda.recorder.score.Score
import com.seda.recorder.score.Style
import com.seda.recorder.score.Tones
import com.seda.recorder.score.Wish
import com.seda.recorder.score.makeScore
import com.seda.recorder.score.musicXml
import com.seda.recorder.score.scoreMidi
import com.seda.recorder.score.summarize
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pieces that are known note for note, played a little unevenly as people do, have to come out as they were written. */
class ScoreTest {
    private val beat = 0.5f

    /** [notes] are pitches with their beat and length in beats. */
    private fun piece(perBar: Int, notes: List<Triple<Float, Float, Float>>, tuning: Float = 0f): Listened {
        val random = Random(7)
        fun human() = (random.nextFloat() - 0.5f) * 0.03f
        val heard = notes.map { (pitch, at, length) -> Heard(1 + at * beat + human(), 1 + (at + length * 0.93f) * beat, pitch + tuning + human(), 0.6f) }
        val count = (notes.maxOf { it.second + it.third }).toInt() + 1
        val times = FloatArray(count) { 1 + it * beat }
        return Listened(Kind.PIANO, heard, Beats(times, FloatArray(count) { if (it % perBar == 0) 0.9f else 0.05f }, 0.9f))
    }

    private val waltz = buildList {
        val roots = listOf(43f, 48f, 50f, 43f)
        val tune = listOf(listOf(74f, 71f, 67f), listOf(76f, 72f, 79f), listOf(78f, 74f, 81f), listOf(79f, 74f, 71f))
        for (bar in 0 until 12) {
            add(Triple(roots[bar % 4], bar * 3f, 1f))
            for (b in 1..2) for (up in listOf(4f, 7f)) add(Triple(roots[bar % 4] + 12 + up, bar * 3f + b, 1f))
            for (b in 0..2) add(Triple(tune[bar % 4][b], bar * 3f + b, 1f))
        }
    }

    private fun check(score: Score) {
        for (bar in score.bars) for (stave in bar.staves) for ((v, voice) in stave.voices.withIndex()) {
            if (voice.isEmpty()) { assertTrue(v > 0); continue }
            assertEquals("bar at ${bar.start}", bar.length, voice.sumOf { it.length })
        }
        // Every heard note is somewhere on the page.
        val written = score.bars.flatMap { b -> b.staves.flatMap { s -> s.voices.flatten().flatMap { e -> e.heads.map { it.id } } } }.toSet()
        val graces = score.timing.notes.sumOf { it.graces.size }
        assertEquals(score.notes.size, written.size + graces)
        val document = DocumentBuilderFactory.newInstance().apply { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
            .newDocumentBuilder().parse(musicXml(score).byteInputStream())
        assertTrue(document.getElementsByTagName("note").length >= score.notes.size)
        assertEquals("MThd", String(scoreMidi(score).copyOf(4)))
        for (width in listOf(40f, 75f, 200f)) {
            val rows = Engraver(score, width).rows()
            assertEquals(score.bars.first().start, rows.first().from)
            for (row in rows) assertTrue(row.spots.all { it.x in 0f..width + 1 })
        }
    }

    @Test
    fun waltzInG() {
        val score = makeScore("Waltz", piece(3, waltz))
        assertEquals("G major", score.key.name)
        assertEquals(Meter(3, false), score.meter)
        assertEquals(120f, score.bpm, 3f)
        assertEquals(12, score.bars.size)
        assertEquals(listOf(Clef.TREBLE, Clef.BASS), score.staves.map { it.clef })
        assertEquals("G", score.chords.first().text)
        check(score)
        assertEquals(2, summarize(score).hands.size)
    }

    @Test
    fun wishesAreFollowed() {
        val heard = piece(3, waltz)
        val higher = makeScore("Waltz", heard, Wish(move = 2))
        assertEquals("A major", higher.key.name)
        assertEquals(makeScore("Waltz", heard).notes[0].pitch + 2, higher.notes[0].pitch, 0f)
        for (meter in listOf(Meter(2, false), Meter(4, false), Meter(5, false), Meter(2, true), Meter(3, true))) {
            val score = makeScore("Waltz", heard, Wish(RhythmWish(meter = meter)))
            assertEquals(meter, score.meter)
            check(score)
        }
        for (speed in listOf(0.5f, 2f)) check(makeScore("Waltz", heard, Wish(RhythmWish(speed = speed))))
        for (shift in 0..2) check(makeScore("Waltz", heard, Wish(RhythmWish(shift = shift))))
        val free = makeScore("Waltz", heard, Wish(RhythmWish(free = true), layout = Layout.ONE_STAFF))
        assertTrue(free.free)
        assertEquals(1, free.staves.size)
        check(free)
    }

    @Test
    fun shurHasItsKoron() {
        // Shur on G: G, A koron, B flat, C, D, E flat, F, tuned a little high.
        val steps = listOf(55f, 56.5f, 58f, 60f, 62f, 60f, 58f, 56.5f, 55f, 58f, 56.5f, 55f, 60f, 58f, 56.5f, 55f, 63f, 62f, 60f, 58f, 65f, 62f, 58f, 55f)
        val heard = piece(4, List(48) { Triple(steps[it % 24], it.toFloat(), 1f) }, 0.12f)
        val score = makeScore("Shur", heard)
        assertEquals(Mode.SHUR, score.key.mode)
        assertEquals(7f, score.key.tonic, 0f)
        assertEquals(0.12f, score.tuning, 0.06f)
        assertEquals("A koron", score.written[1].name)
        assertEquals(56.5f, score.notes[1].pitch, 0f)
        check(score)
        // As western music there are no quarter tones.
        assertTrue(makeScore("Shur", heard, Wish(style = Style.WESTERN)).notes.all { it.pitch % 1 == 0f })
        // What the user wrote stays, even if it isn't in the scale.
        val edited = heard.notes.mapIndexed { i, n -> if (i == 3) n.copy(pitch = 60.5f + score.tuning, fixed = true) else n }
        assertEquals(60.5f, makeScore("Shur", Listened(heard.kind, edited, heard.beats)).notes[3].pitch, 0f)
    }

    @Test
    fun onlyTheSoundMovesANote() {
        val rate = 22050
        val pitches = listOf(66f, 68f, 70f, 66f, 45f, 71f, 70f, 68f)
        val notes = pitches.mapIndexed { i, pitch -> Heard(i * 0.4f, i * 0.4f + 0.38f, pitch, 0.6f) }
        // Every note has four overtones. The fifth one really is a low string.
        val sound = FloatArray((3.4f * rate).toInt()) { i ->
            val note = notes[minOf(i * 10 / (4 * rate), notes.size - 1)]
            val turn = 2 * PI * 440 * 2.0.pow((note.pitch - 69) / 12.0) * i / rate
            (1..4).sumOf { sin(turn * it) / it }.toFloat() * 0.2f
        }
        val tones = Tones(sound, rate)
        assertEquals(notes, tones.settled(notes, notes))
        // Heard three octaves too low, where nothing sounds: the network knows better.
        val wrong = notes.mapIndexed { i, note -> if (i == 2) note.copy(pitch = 34f) else note }
        assertEquals(notes, tones.settled(wrong, notes))
        // Without anybody who knows better, it stays.
        assertEquals(wrong, tones.settled(wrong, emptyList()))
        // Heard an octave too high.
        assertEquals(notes, tones.settled(notes.mapIndexed { i, note -> if (i == 6) note.copy(pitch = 82f) else note }, notes))
    }

    @Test
    fun nothingHeard() {
        val score = makeScore("Silence", Listened(Kind.MELODY, emptyList(), Beats(FloatArray(0), FloatArray(0), 0f)))
        assertTrue(score.notes.isEmpty())
        musicXml(score)
        scoreMidi(score)
        Engraver(score, 80f).rows()
        val one = makeScore("One note", Listened(Kind.MELODY, listOf(Heard(0.5f, 1.2f, 69f, 0.5f)), Beats(FloatArray(0), FloatArray(0), 0f)))
        assertEquals(1, one.notes.size)
        check(one)
    }
}

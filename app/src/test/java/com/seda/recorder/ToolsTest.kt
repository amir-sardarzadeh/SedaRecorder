package com.seda.recorder

import com.seda.recorder.files.FileFormat
import com.seda.recorder.files.FileType
import com.seda.recorder.files.opusSamples
import com.seda.recorder.library.Converter
import com.seda.recorder.library.Line
import com.seda.recorder.library.Transcript
import com.seda.recorder.sound.HeldNote
import com.seda.recorder.sound.NoteNames
import com.seda.recorder.sound.Notes
import com.seda.recorder.sound.midiFile
import com.seda.recorder.speech.quietestCut
import com.seda.recorder.speech.splitSections
import com.seda.recorder.tuner.Instrument
import java.io.ByteArrayInputStream
import javax.sound.midi.MidiSystem
import javax.sound.midi.ShortMessage
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolsTest {
    /** Converts [seconds] of a 1000 Hz tone and returns the samples, interleaved. */
    private fun convert(fromRate: Int, fromChannels: Int, format: FileFormat, seconds: Float): FloatArray {
        val out = ArrayList<Float>()
        val converter = Converter(format, seconds) { samples, frames -> for (i in 0 until frames * format.channels) out += samples[i] }
        converter.start(fromRate, fromChannels)
        val total = (fromRate * seconds).toInt()
        var done = 0
        while (done < total) {
            val n = minOf(1777, total - done)
            converter.accept(FloatArray(n * fromChannels) { (0.5 * sin(2 * PI * 1000 * (done + it / fromChannels) / fromRate)).toFloat() }, n)
            done += n
        }
        converter.finish()
        return out.toFloatArray()
    }

    @Test
    fun convertingKeepsLengthAndLevel() {
        for ((from, channels) in listOf(44100 to 2, 48000 to 1, 96000 to 2, 8000 to 1)) for (to in listOf(FileFormat(FileType.WAV, 48000, true), FileFormat(FileType.WAV, 44100, false), FileFormat(FileType.WAV, 16000, false))) {
            val sound = convert(from, channels, to, 1.5f)
            val frames = sound.size / to.channels
            assertEquals("$from to $to", 1.5f, frames.toFloat() / to.sampleRate, 0.001f)
            val middle = (frames / 4 until frames * 3 / 4).map { sound[it * to.channels] }
            assertEquals("$from to $to", 0.5 / sqrt(2.0), sqrt(middle.sumOf { (it * it).toDouble() } / middle.size), 0.005)
            assertTrue("a join must start and end in silence", abs(sound.first()) < 0.02f && abs(sound.last()) < 0.02f)
        }
    }

    @Test
    fun midiFilesOpenInOtherPrograms() {
        val notes = listOf(HeldNote(0.5f, 1f, 60.2f), HeldNote(1f, 200f, 72f), HeldNote(200.5f, 201f, 57.5f))
        val sequence = MidiSystem.getSequence(ByteArrayInputStream(midiFile(notes)))
        assertEquals(201.0, sequence.microsecondLength / 1e6, 0.01)
        val events = (0 until sequence.tracks[0].size()).map { sequence.tracks[0][it] }
        val on = events.filter { (it.message as? ShortMessage)?.command == ShortMessage.NOTE_ON }
        assertEquals(listOf(60, 72, 58), on.map { (it.message as ShortMessage).data1 })
        assertEquals(listOf(480L, 960L, 192480L), on.map { it.tick })
        val bends = events.mapNotNull { it.message as? ShortMessage }.filter { it.command == ShortMessage.PITCH_BEND }.map { it.data1 + it.data2 * 128 }
        assertEquals(listOf(9011, 8192, 6144), bends) // two semitones are 8192
    }

    @Test
    fun cutsFallIntoPauses() {
        val rate = 16000
        val speech = FloatArray(rate * 20) { if (it in rate * 17..rate * 18) 0.001f else (0.3 * sin(it * 0.1)).toFloat() }
        assertEquals(17.5f, quietestCut(speech, rate).toFloat() / rate, 0.5f)
    }

    @Test
    fun longTextsAreSplitWithoutLosingAnything() {
        val text = (1..400).joinToString(" ") { "جمله شماره $it تمام شد." }
        val sections = splitSections(text, 900)
        assertTrue(sections.all { it.length <= 900 })
        assertEquals(text.filterNot { it.isWhitespace() }, sections.joinToString("").filterNot { it.isWhitespace() })
    }

    @Test
    fun opusPacketsAreCounted() {
        fun samples(config: Int, frames: Int, count: Int = 0) = opusSamples(byteArrayOf((config shl 3 or frames).toByte(), count.toByte()), 2)
        assertEquals(480, samples(0, 0)) // 10 ms of SILK
        assertEquals(2880, samples(3, 0)) // 60 ms
        assertEquals(960, samples(13, 0)) // 20 ms of hybrid
        assertEquals(960, samples(31, 0)) // 20 ms of CELT
        assertEquals(1920, samples(31, 1)) // two frames
        assertEquals(120 * 5, samples(28, 3, 5)) // five frames of 2.5 ms
    }

    @Test
    fun subtitlesHaveTheRightTimes() {
        val srt = Transcript("Persian", listOf(Line(0.5f, 2.25f, "سلام"), Line(3661f, 3662.5f, "خداحافظ"))).toSrt()
        assertEquals("1\n00:00:00,500 --> 00:00:02,250\nسلام\n\n2\n01:01:01,000 --> 01:01:02,500\nخداحافظ", srt.trim())
    }

    @Test
    fun stringsHaveTheRightPitch() {
        fun strings(i: Instrument) = i.strings.joinToString(" ") { Notes.label(it, NoteNames.LETTERS) }
        assertEquals("E2 A2 D3 G3 B3 E4", strings(Instrument.GUITAR))
        assertEquals(82.41f, Notes.frequency(Instrument.GUITAR.strings[0].toFloat()), 0.01f)
        assertEquals("G3 D4 A4 E5", strings(Instrument.VIOLIN))
        assertEquals("C2 F2 A2 D3 G3 C4", strings(Instrument.OUD_ARABIC))
        assertEquals("C4 G3 C4 C3", strings(Instrument.SETAR))
    }
}

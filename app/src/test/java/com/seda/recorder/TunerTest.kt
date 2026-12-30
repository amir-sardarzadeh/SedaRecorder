package com.seda.recorder

import com.seda.recorder.sound.NoteNames
import com.seda.recorder.sound.Notes
import com.seda.recorder.sound.PitchDetector
import com.seda.recorder.tuner.Dastgah
import com.seda.recorder.tuner.PitchSensitivity
import com.seda.recorder.tuner.ReferenceTone
import com.seda.recorder.tuner.ReferenceVoice
import com.seda.recorder.tuner.TunerPitch
import com.seda.recorder.tuner.dastgahNoteLabel
import com.seda.recorder.tuner.referenceOctaves
import com.seda.recorder.tuner.referencePitches
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TunerTest {
    @Test
    fun octaveRowsCoverTheMidiRangeWithOptionalQuarterTones() {
        assertEquals((0..127).map(Int::toFloat), referenceOctaves.flatMap { referencePitches(it, false) })
        assertEquals((0..254).map { it / 2f }, referenceOctaves.flatMap { referencePitches(it, true) })
    }

    @Test
    fun dastgahPitchesUseTheExpectedFlatsAndKorons() {
        val expected = mapOf(
            Dastgah.SHUR to "C4, D4 koron, D4, E♭4, F4, G4, A4 koron, B♭4",
            Dastgah.MAHUR to "C4, D4, E4, F4, G4, A4, B4",
            Dastgah.HOMAYUN to "C4, D4, E♭4, F4, G4, A4 koron, B4",
            Dastgah.NAVA to "C4, D4, E4 koron, F4, G4, A4, B♭4",
            Dastgah.SEGAH to "C4, D4 koron, E♭4, F4, G4, A4 koron, B4 koron",
            Dastgah.CHAHARGAH to "C4, D4 koron, E4, F4, G4, A4 koron, B4",
            Dastgah.RAST_PANJGAH to "C4, D4, E4, F4, G4, A4, B♭4",
        )
        for (mode in Dastgah.entries) {
            assertEquals(expected.getValue(mode), mode.pitches(4).joinToString { dastgahNoteLabel(it, NoteNames.LETTERS) })
            assertEquals(mode.pitches(4).map { it + 12 }, mode.pitches(5))
        }
        assertEquals("Re4 koron", dastgahNoteLabel(Dastgah.SHUR.nearest(61.4f), NoteNames.SOLFEGE))
        assertEquals(72f, Dastgah.NAVA.nearest(71.8f), 0.001f)
    }

    @Test
    fun lowerSensitivitySteadiesVibrato() {
        fun excursion(sensitivity: PitchSensitivity): Float {
            val tracker = TunerPitch()
            val readings = (0..100).map { index ->
                val vibrato = 1.1 * sin(2 * PI * 5.5 * index / 25)
                tracker.update(69f + vibrato.toFloat(), sensitivity)
            }.drop(50)
            assertEquals(69f, readings.average().toFloat(), 0.04f)
            return readings.max() - readings.min()
        }
        val low = excursion(PitchSensitivity.LOW)
        val medium = excursion(PitchSensitivity.MEDIUM)
        val high = excursion(PitchSensitivity.HIGH)
        assertTrue("Low $low, medium $medium, high $high", low < 0.25f && low < medium && medium < high)
    }

    @Test
    fun tunerRejectsOneBadReadingAndFollowsRealNoteChanges() {
        val tracker = TunerPitch()
        fun read(pitch: Float) = tracker.update(pitch, PitchSensitivity.LOW)
        assertEquals(69f, read(69f), 0.001f)
        assertEquals(69f, read(81f), 0.001f)
        assertEquals(69f, read(69f), 0.001f)
        assertEquals(69f, read(73f), 0.001f)
        assertEquals(73f, read(73f), 0.001f)
        repeat(30) { read(74f) }
        assertEquals(74f, read(74f), 0.05f)
        assertEquals(74f, read(0f), 0.05f)
        repeat(40) { read(0f) }
        assertEquals(0f, read(0f), 0.001f)
        assertEquals(55f, read(55f), 0.001f)
    }

    @Test
    fun allReferenceVoicesKeepTheSelectedQuarterTone() {
        val rate = 48000
        val frequency = Notes.frequency(61.5f, 432f)
        for (voice in ReferenceVoice.entries) {
            val detector = PitchDetector(rate)
            val block = FloatArray(detector.window)
            val tone = ReferenceTone(frequency, rate, voice)
            assertEquals(block.size, tone.fill(block))
            // The breath of the ney is random, so a single moment can be a little off.
            val heard = List(5) { assertEquals(block.size, tone.fill(block)); detector.detect(block) }.sorted()
            assertEquals(voice.name, frequency, heard[2], 0.5f)
        }
    }

    @Test
    fun struckAndPluckedNotesFinishWhileNeyAndViolinSustain() {
        val rate = 16000
        val block = FloatArray(rate)
        for (voice in ReferenceVoice.entries) {
            val tone = ReferenceTone(440f, rate, voice)
            repeat(3) { tone.fill(block) }
            val count = tone.fill(block)
            assertEquals(voice.name, if (voice == ReferenceVoice.NEY || voice == ReferenceVoice.VIOLIN) rate else 0, count)
        }
    }
}

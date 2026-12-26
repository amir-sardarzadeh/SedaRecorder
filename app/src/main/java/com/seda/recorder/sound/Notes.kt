package com.seda.recorder.sound

import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt

enum class NoteNames { LETTERS, SOLFEGE }

/** How the user wants notes to be named. [quarterTones] adds the koron and sori of Persian and Kurdish music. */
data class NoteStyle(
    val names: NoteNames = NoteNames.LETTERS,
    val quarterTones: Boolean = false,
    val a4: Float = 440f,
)

/** The closest note, and how far off it is. [cents] is a hundredth of a semitone. */
data class Note(val name: String, val octave: Int, val mark: String, val cents: Float, val midi: Float) {
    val label get() = "$name$octave" + if (mark.isEmpty()) "" else " $mark"
}

object Notes {
    private val LETTERS = arrayOf("C", "C♯", "D", "D♯", "E", "F", "F♯", "G", "G♯", "A", "A♯", "B")
    private val SOLFEGE = arrayOf("Do", "Do♯", "Re", "Re♯", "Mi", "Fa", "Fa♯", "Sol", "Sol♯", "La", "La♯", "Si")

    /** MIDI note numbers: 60 is middle C, and every semitone is one step. */
    fun midi(frequency: Float, a4: Float = 440f): Float = 69 + 12 * log2(frequency / a4)

    fun frequency(midi: Float, a4: Float = 440f): Float = a4 * 2f.pow((midi - 69) / 12)

    fun isBlackKey(midi: Int) = Math.floorMod(midi, 12) in intArrayOf(1, 3, 6, 8, 10)

    fun name(midi: Int, names: NoteNames) = names(names)[Math.floorMod(midi, 12)]

    fun label(midi: Int, names: NoteNames) = "${name(midi, names)}${Math.floorDiv(midi, 12) - 1}"

    fun nearest(frequency: Float, style: NoteStyle): Note = nearestMidi(midi(frequency, style.a4), style)

    fun nearestMidi(midi: Float, style: NoteStyle): Note {
        val steps = if (style.quarterTones) 2 else 1
        val closest = (midi * steps).roundToInt()
        val cents = (midi - closest.toFloat() / steps) * 100
        if (closest % steps == 0) {
            val note = closest / steps
            return Note(name(note, style.names), Math.floorDiv(note, 12) - 1, "", cents, midi)
        }
        // Halfway between two keys: a white key raised (sori) or lowered (koron) by a quarter tone.
        val below = Math.floorDiv(closest, 2)
        val raised = !isBlackKey(below)
        val white = if (raised) below else below + 1
        return Note(
            name(white, style.names), Math.floorDiv(white, 12) - 1, if (raised) "sori" else "koron", cents, midi,
        )
    }

    private fun names(names: NoteNames) = if (names == NoteNames.LETTERS) LETTERS else SOLFEGE
}

/** A note that was held, with its time in seconds. [midi] is the average pitch while it lasted. */
data class HeldNote(val start: Float, val end: Float, val midi: Float) {
    val key get() = midi.roundToInt()
}

/** Turns a pitch line into notes. [pitch] holds MIDI numbers, or 0 where there was no note. */
fun heldNotes(pitch: FloatArray, step: Float): List<HeldNote> {
    val notes = mutableListOf<HeldNote>()
    var start = -1
    var sum = 0f
    var count = 0
    var gap = 0

    fun close(end: Int) {
        if (start >= 0 && count * step >= 0.08f) notes += HeldNote(start * step, end * step, sum / count)
        start = -1
        sum = 0f
        count = 0
        gap = 0
    }

    for (i in pitch.indices) {
        val value = pitch[i]
        if (value <= 0) {
            // One lost reading, as in a consonant, doesn't end the note.
            if (start >= 0 && ++gap > 2) close(i - gap + 1)
            continue
        }
        // Vibrato stays within a semitone or so of the average; a new note doesn't come back.
        if (start >= 0 && abs(value - sum / count) > 0.7f) {
            val stays = (i until minOf(i + 4, pitch.size)).all { pitch[it] <= 0 || abs(pitch[it] - sum / count) > 0.6f }
            if (stays) close(i) else continue
        }
        if (start < 0) start = i
        sum += value
        count++
        gap = 0
    }
    close(pitch.size - gap)
    return notes
}

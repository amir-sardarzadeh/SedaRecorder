package com.seda.recorder.sound

import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

/** Writes notes as a standard MIDI file that music programs can open. Small deviations become pitch bends. */
fun midiFile(notes: List<HeldNote>, shift: Float = 0f): ByteArray {
    val track = ByteArrayOutputStream()
    fun number(value: Int) {
        val parts = generateSequence(value) { if (it >= 128) it shr 7 else null }.toList().reversed()
        parts.forEachIndexed { i, part -> track.write((part and 127) or if (i < parts.size - 1) 128 else 0) }
    }
    fun event(vararg bytes: Int) = bytes.forEach(track::write)

    number(0)
    event(0xFF, 0x51, 3, 0x07, 0xA1, 0x20) // 120 beats per minute, so 960 steps are one second
    var time = 0
    fun moveTo(seconds: Float) {
        val next = maxOf(time, (seconds * STEPS_PER_SECOND).roundToInt())
        number(next - time)
        time = next
    }
    for (note in notes) {
        val midi = note.midi + shift
        val key = midi.roundToInt().coerceIn(0, 127)
        val bend = (8192 + (midi - key) / 2 * 8192).roundToInt().coerceIn(0, 16383)
        moveTo(note.start)
        event(0xE0, bend and 127, bend shr 7)
        number(0)
        event(0x90, key, 90)
        moveTo(note.end)
        event(0x80, key, 0)
    }
    number(0)
    event(0xFF, 0x2F, 0)

    val out = ByteArrayOutputStream()
    out.write("MThd".toByteArray())
    out.write(byteArrayOf(0, 0, 0, 6, 0, 0, 0, 1, (STEPS_PER_SECOND / 2 shr 8).toByte(), (STEPS_PER_SECOND / 2).toByte()))
    out.write("MTrk".toByteArray())
    val size = track.size()
    out.write(byteArrayOf((size shr 24).toByte(), (size shr 16).toByte(), (size shr 8).toByte(), size.toByte()))
    track.writeTo(out)
    return out.toByteArray()
}

private const val STEPS_PER_SECOND = 960

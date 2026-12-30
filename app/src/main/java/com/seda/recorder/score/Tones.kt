package com.seda.recorder.score

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Measures single tones in a sound, much finer than the networks can. */
class Tones(private val sound: FloatArray, private val rate: Int) {
    private val window = FloatArray(SHORT) { (0.5 - 0.5 * cos(2 * PI * (it + 0.5) / SHORT)).toFloat() }
    private val long = FloatArray(LONG) { (0.5 - 0.5 * cos(2 * PI * (it + 0.5) / LONG)).toFloat() }

    /** How loud one frequency is around a moment. */
    private fun level(center: Int, frequency: Double, window: FloatArray): Double {
        val turn = 2 * PI * frequency / rate
        val c = cos(turn)
        val s = sin(turn)
        var re = 1.0
        var im = 0.0
        var a = 0.0
        var b = 0.0
        val from = center - window.size / 2
        for (i in window.indices) {
            val at = from + i
            if (at in sound.indices) {
                val x = sound[at] * window[i]
                a += x * re
                b += x * im
            }
            val t = re * c - im * s
            im = re * s + im * c
            re = t
        }
        return sqrt(a * a + b * b)
    }

    private fun loudness(time: Float, pitch: Float): Double {
        val base = 440.0 * 2.0.pow((pitch - 69) / 12.0)
        val center = (time * rate).toInt()
        var sum = 0.0
        for (h in 1..4) if (h * base < rate * 0.45) sum += level(center, h * base, window)
        return sum
    }

    /**
     * Corrects notes of a tune that were heard whole octaves away. When several strings ring together, the
     * common period of all of them can be taken for a very low note, and a string rich in overtones for its
     * octave. Only a note far away from its neighbours is looked at, and only the sound itself can move it.
     * [struck] is what the network heard.
     */
    fun settled(notes: List<Heard>, struck: List<Heard>): List<Heard> = notes.mapIndexed { i, note ->
        val around = (max(0, i - 3)..min(notes.size - 1, i + 3)).filter { it != i && abs(notes[it].start - note.start) < 2.5f }.map { notes[it].pitch }.sorted()
        if (around.size < 3) return@mapIndexed note
        val usual = around[around.size / 2]
        val meanwhile = struck.filter { min(it.end, note.end) - max(it.start, note.start) > 0.4f * min(it.length, note.length) }
        when {
            note.pitch < usual - 14 -> {
                val own = max(during(note, note.pitch), during(note, note.pitch + 12))
                val loudest = (1..12).maxOf { during(note, note.pitch + 12 * log2(it.toFloat())) }
                val real = meanwhile.filter { it.pitch > note.pitch + 5 }.minByOrNull { abs(it.pitch - usual) }
                if (own < 0.025 * loudest && real != null) note.copy(pitch = real.pitch) else note
            }
            note.pitch > usual + 8 && abs(note.pitch - 12 - usual) < 6 -> {
                val lower = note.pitch - 12
                val confirmed = meanwhile.none { abs(it.pitch - note.pitch) < 0.7f } || meanwhile.any { abs(it.pitch - lower) < 0.7f }
                if (confirmed && during(note, lower) > 0.15 * during(note, note.pitch)) note.copy(pitch = lower) else note
            }
            else -> note
        }
    }

    /** How loud a tone is in the middle of a note, wherever exactly it lies. */
    private fun during(note: Heard, pitch: Float): Double {
        val shape = if (note.length < 0.14f) window else long
        val center = ((note.start + min(note.length, 0.4f) / 2) * rate).toInt()
        val base = 440.0 * 2.0.pow((pitch - 69) / 12.0)
        if (base > rate * 0.45) return 0.0
        return (-1..1).maxOf { level(center, base * 2.0.pow(it * 0.25 / 12), shape) }
    }

    /** By how many decibels a tone gets louder at a moment. A string that was struck again does, one that only rings doesn't. */
    fun rise(time: Float, pitch: Float): Float {
        val before = min(loudness(time - 0.035f, pitch), loudness(time - 0.06f, pitch))
        val after = max(loudness(time + 0.05f, pitch), loudness(time + 0.08f, pitch))
        return (20 * log10((after + 1e-6) / (before + 1e-6))).toFloat()
    }

    /**
     * The exact pitch of a note, or null if it can't be measured. It looks for the top of the first
     * overtones near where they should be, in a few places, and takes the middle of what it finds.
     */
    fun pitch(note: Heard, reach: Float = 0.7f): Float? {
        val found = mutableListOf<Float>()
        val length = note.end - note.start
        // The beginning of a plucked note is a little too high, and noisy.
        val from = note.start + min(0.05f, length / 4)
        val places = if (length < 0.25f) 1 else min(7, (length / 0.08f).toInt())
        val shape = if (length < 0.14f) window else long
        for (i in 0 until places) {
            val time = from + (note.end - from) * (i + 0.5f) / places
            peak((time * rate).toInt(), note.pitch, reach, shape)?.let { found += it }
        }
        if (found.isEmpty()) return null
        found.sort()
        return found[found.size / 2]
    }

    private fun peak(center: Int, pitch: Float, reach: Float, shape: FloatArray): Float? {
        var sum = 0.0
        var weight = 0.0
        for (h in 1..4) {
            val base = 440.0 * 2.0.pow((pitch - 69) / 12.0) * h
            if (base > rate * 0.4) break
            // Close together at first glance, then closer and closer around the loudest place.
            val step = 0.1
            val count = (reach / step).toInt()
            val levels = DoubleArray(2 * count + 1) { level(center, base * 2.0.pow((it - count) * step / 12), shape) }
            val top = levels.indices.maxBy { levels[it] }
            if (top == 0 || top == levels.size - 1) continue
            val a = levels[top - 1]
            val b = levels[top]
            val c = levels[top + 1]
            val curve = a - 2 * b + c
            val shift = if (abs(curve) > 1e-9) (a - c) / (2 * curve) else 0.0
            // High overtones show the pitch more exactly, as long as they are loud enough.
            val trust = b * sqrt(h.toDouble())
            sum += ((top - count + shift) * step) * trust
            weight += trust
        }
        return if (weight > 0) (pitch + sum / weight).toFloat() else null
    }

    private companion object {
        const val SHORT = 1024
        const val LONG = 4096
    }
}

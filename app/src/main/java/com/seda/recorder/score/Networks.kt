package com.seda.recorder.score

/** A neural network that is ready to use. */
interface Network : AutoCloseable {
    /** Returns every output, with its numbers in one row. */
    fun run(input: FloatArray, vararg shape: Long): List<FloatArray>
}

/** Where the networks come from. The phone and the tests on a computer run them in different ways. */
fun interface Networks {
    fun open(file: String): Network
}

/** One note that was played or sung. [pitch] is a MIDI number for A4 = 440 Hz, with the exact tuning after the point. */
data class Heard(
    val start: Float,
    val end: Float,
    val pitch: Float,
    /** From 0, barely there, to 1. */
    val force: Float,
    val part: Part = Part.MAIN,
    /** The same key struck many times so fast that it is written as one trembling note: the riz of santur and tar. */
    val tremble: Boolean = false,
    /** The hand the user chose: 0 is right, 1 left. */
    val hand: Int? = null,
    /** The user wrote this pitch, so it isn't moved into the scale. */
    val fixed: Boolean = false,
) {
    val length get() = end - start
}

/** Who plays a note in a piece with several instruments. */
enum class Part { MAIN, VOICE, BASS }

/** Told how far the work is, from 0 to 1. It throws when the work should stop. */
typealias Progress = (Float) -> Unit

package com.seda.recorder.score

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * The scales the app knows. [degrees] are the seven notes in semitones above the first one. The Persian
 * ones follow the usual notation since Vaziri, where a koron lies about a quarter tone below a note.
 */
enum class Mode(val title: String, val persian: Boolean, vararg val degrees: Float) {
    MAJOR("major", false, 0f, 2f, 4f, 5f, 7f, 9f, 11f),
    MINOR("minor", false, 0f, 2f, 3f, 5f, 7f, 8f, 10f),
    SHUR("Shur", true, 0f, 1.5f, 3f, 5f, 7f, 8f, 10f),
    SEGAH("Segāh", true, 0f, 1.5f, 3.5f, 5f, 6.5f, 8.5f, 10.5f),
    CHAHARGAH("Chahārgāh", true, 0f, 1.5f, 4f, 5f, 7f, 8.5f, 11f),
    HOMAYUN("Homāyun", true, 0f, 1.5f, 4f, 5f, 7f, 8f, 10f),
    ISFAHAN("Bayāt-e Esfahān", true, 0f, 2f, 3f, 5f, 7f, 8.5f, 11f),
    NAVA("Navā", true, 0f, 2f, 3f, 5f, 7f, 8.5f, 10f),
    MAHUR("Māhur", true, 0f, 2f, 4f, 5f, 7f, 9f, 11f),
    ;

    /** How often each degree is played. These notes are at home, others are passing guests. */
    internal val weights: FloatArray get() = when (this) {
        MAJOR, MAHUR -> floatArrayOf(.20f, .15f, .18f, .11f, .21f, .09f, .06f)
        MINOR -> floatArrayOf(.21f, .14f, .17f, .14f, .20f, .07f, .07f)
        SHUR, NAVA -> floatArrayOf(.24f, .15f, .17f, .17f, .11f, .08f, .08f)
        SEGAH -> floatArrayOf(.26f, .16f, .18f, .13f, .08f, .08f, .11f)
        else -> floatArrayOf(.24f, .15f, .15f, .16f, .14f, .09f, .07f)
    }
}

/** Letters C to B as 0 to 6, and how far their natural notes are above C. */
internal val NATURALS = intArrayOf(0, 2, 4, 5, 7, 9, 11)
internal const val LETTERS = "CDEFGAB"

/**
 * A note as it is written. [step] counts the lines and spaces, middle C is 28. [alter] is what the sign
 * in front does: 1 is a sharp, −1 a flat, 0.5 a sori and −0.5 a koron.
 */
data class Written(val step: Int, val alter: Float) {
    val letter get() = Math.floorMod(step, 7)
    val octave get() = Math.floorDiv(step, 7)
    val pitch get() = (octave + 1) * 12 + NATURALS[letter] + alter
    val name get() = LETTERS[letter] + when (alter) { 1f -> "♯"; -1f -> "♭"; 2f -> "𝄪"; -2f -> "𝄫"; 0.5f -> " sori"; -0.5f -> " koron"; else -> "" }
}

/** The key of a piece: its scale, its first note, and the signs at the beginning of every line. */
class Key(val mode: Mode, /** From 0 to 11.5 above C. */ val tonic: Float) {
    /** What the signature does to each letter. */
    val signs = FloatArray(7)
    val tonicLetter: Int

    /** For major and minor: how many sharps, or how many flats if it is negative. */
    val fifths: Int

    init {
        if (!mode.persian) {
            val major = Math.floorMod(tonic.roundToInt() + if (mode == Mode.MINOR) 3 else 0, 12)
            fifths = (-5..6).first { Math.floorMod(it * 7, 12) == major }
            for (i in 0 until abs(fifths)) if (fifths > 0) signs[SHARPS[i]] = 1f else signs[SHARPS[6 - i]] = -1f
            val letter = Math.floorMod(fifths * 4, 7) // the letter of the major key
            tonicLetter = if (mode == Mode.MINOR) (letter + 5) % 7 else letter
        } else {
            fifths = 0
            // Of the possible letters for the first note, the one that needs the fewest signs.
            tonicLetter = (0..6).minBy { first ->
                mode.degrees.indices.sumOf { i ->
                    val alter = sign(first, i)
                    (if (abs(alter) > 1) 50.0 else 0.0) + abs(alter) + if (alter == 0.5f) 0.3 else if (alter == 1f) 0.1 else 0.0
                }
            }
            for (i in 0..6) signs[(tonicLetter + i) % 7] = sign(tonicLetter, i)
        }
    }

    private fun sign(first: Int, degree: Int): Float {
        val natural = NATURALS[(first + degree) % 7]
        return ((tonic + mode.degrees[degree] - natural + 18) % 12 + 12) % 12 - 6
    }

    val name: String get() {
        val alter = signs[tonicLetter]
        val first = Written(28 + tonicLetter, alter).name
        return if (mode.persian) "${mode.title} on $first" else "$first ${mode.title}"
    }

    /** The signs of the signature in the order they are written: flats or sharps first, then korons and soris. */
    val signature: List<Written> get() {
        val flats = SHARPS.reversed().filter { signs[it] == -1f }.map { it to -1f }
        val sharps = SHARPS.filter { signs[it] == 1f }.map { it to 1f }
        val koron = SHARPS.reversed().filter { signs[it] == -0.5f }.map { it to -0.5f }
        val sori = SHARPS.filter { signs[it] == 0.5f }.map { it to 0.5f }
        return (sharps + flats + koron + sori).map { (letter, alter) -> Written(28 + letter, alter) }
    }

    /** Chooses how to write a pitch, given in semitones and halves of them. */
    fun write(pitch: Float): Written {
        var best = Written(0, 0f)
        var least = Float.MAX_VALUE
        val around = Math.floorDiv(floor(pitch).toInt(), 12) - 1
        for (step in around * 7 - 1..around * 7 + 8) {
            val alter = pitch - Written(step, 0f).pitch
            if (abs(alter) > 2 || !mode.persian && abs(alter) == 1.5f) continue
            val letter = Math.floorMod(step, 7)
            val cost = if (alter == signs[letter]) 0f
            else if (mode.persian) 1 + abs(alter) + (if (alter > 0) 0.15f else 0f) + (if (abs(alter) > 1) 5 else 0)
            else {
                // Notes outside the scale: the raised ones reach further than the lowered ones, G♯ in C but also B♭.
                val place = PLACE[letter] + 7 * alter.roundToInt()
                if (place in fifths - 3..fifths + 8) 1f else 3f + abs(place - fifths)
            }
            if (cost < least) { least = cost; best = Written(step, alter) }
        }
        return best
    }

    companion object {
        /** F C G D A E B, the order in which sharps appear. */
        private val SHARPS = intArrayOf(3, 0, 4, 1, 5, 2, 6)

        /** Where each letter lies in the row of fifths, with C as 0. */
        private val PLACE = intArrayOf(0, 2, 4, -1, 1, 3, 5)
    }
}

/** Which key a piece is in, and by how many semitones all its notes are too high. */
class KeyFound(val key: Key, val tuning: Float)

private const val BINS = 240 // five cents each

/**
 * Compares how long every pitch sounds with every scale, on every first note. [persian] is null when the
 * app should find out whether there are quarter tones.
 */
fun findKey(notes: List<Heard>, persian: Boolean? = null, mode: Mode? = null, tonic: Float? = null): KeyFound {
    if (notes.isEmpty()) return KeyFound(Key(mode ?: Mode.MAJOR, tonic ?: 0f), 0f)
    val sorted = notes.sortedBy { it.start }
    val histogram = FloatArray(BINS)
    val ends = FloatArray(BINS)
    val last = sorted.maxOf { it.end }
    for ((i, note) in sorted.withIndex()) {
        val bin = Math.floorMod((note.pitch * 20).roundToInt(), BINS)
        histogram[bin] += note.length.coerceAtMost(1.2f) + 0.05f
        // Phrases come to rest on the important notes, and pieces end on the first one.
        val next = sorted.getOrNull(i + 1)
        if (next == null || next.start - note.end > 0.35f) ends[bin] += note.length.coerceIn(0.2f, 1.5f)
        if (note.end > last - 0.4f) ends[bin] += if (note.pitch == sorted.filter { it.end > last - 0.4f }.minOf { it.pitch }) 3f else 0.5f
    }
    val total = histogram.sum()
    val rests = ends.sum().coerceAtLeast(0.01f)
    var best = Float.NEGATIVE_INFINITY
    var result = KeyFound(Key(Mode.MAJOR, 0f), 0f)
    for (candidate in Mode.entries) {
        if (mode != null && candidate != mode) continue
        if (mode == null && (persian == true && !candidate.persian || persian == false && candidate.persian)) continue
        if (mode == null && persian == null && candidate == Mode.MAHUR) continue // it can't be told from major
        val fit = FloatArray(BINS) { bin -> ln(likelihood(candidate, bin / 20f)) }
        val end = FloatArray(BINS) { bin -> exp(-near(bin / 20f, 0f)) + 0.35f * exp(-near(bin / 20f, candidate.degrees[4])) }
        for (turn in 0 until BINS) {
            // The first note is a key of the piano, only that of Segāh is a koron.
            val exact = turn / 20f
            val shift = if (candidate == Mode.SEGAH) 0.5f else 0f
            val first = (exact - shift).roundToInt() + shift
            if (tonic != null && Math.floorMod(((first - tonic) * 2).roundToInt(), 24) != 0) continue
            val tuning = exact - first
            var score = 0f
            var rest = 0f
            for (bin in 0 until BINS) {
                if (histogram[bin] > 0) score += histogram[bin] * fit[Math.floorMod(bin - turn, BINS)]
                if (ends[bin] > 0) rest += ends[bin] * end[Math.floorMod(bin - turn, BINS)]
            }
            score = score / total + 0.35f * rest / rests - 1.5f * tuning * tuning
            // Quarter tones have to be clearly there. A singer who is a little off doesn't make a piece Persian.
            if (candidate.persian && persian == null) {
                fun around(degree: Float) = (-3..3).sumOf { histogram[Math.floorMod(turn + (degree * 20).roundToInt() + it, BINS)].toDouble() }.toFloat()
                val between = candidate.degrees.filter { it % 1 != 0f }
                val there = between.map { around(it).toDouble() }.sum().toFloat()
                val beside = between.map { (around(it - 0.5f) + around(it + 0.5f)).toDouble() }.sum().toFloat()
                score += if (there > 0.035f * total && there > 1.5f * beside) 0.06f else -0.08f
            }
            if (score > best) {
                best = score
                result = KeyFound(Key(candidate, (first + 12) % 12), tuning)
            }
        }
    }
    return result
}

private fun near(pitch: Float, degree: Float): Float {
    val off = ((pitch - degree + 18) % 12) - 6
    return (off / 0.2f).let { it * it } / 2
}

private fun likelihood(mode: Mode, pitch: Float): Float {
    var sum = 0.006f // anything may happen
    val weights = mode.weights
    for (i in mode.degrees.indices) sum += weights[i] * exp(-near(pitch, mode.degrees[i]))
    // Notes that often replace one of the scale: the raised sixth and seventh, and the lowered fifth of Shur.
    if (mode == Mode.MINOR) sum += 0.05f * exp(-near(pitch, 11f)) + 0.02f * exp(-near(pitch, 9f))
    if (mode == Mode.SHUR) sum += 0.05f * exp(-near(pitch, 6.5f))
    if (mode == Mode.MAHUR || mode == Mode.MAJOR || mode == Mode.CHAHARGAH) sum += 0.015f * exp(-near(pitch, 10f))
    if (!mode.persian) for (i in 0 until 12) sum += 0.008f * exp(-near(pitch, i.toFloat()))
    return sum
}

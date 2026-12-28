package com.seda.recorder.tuner

import androidx.annotation.StringRes
import com.seda.recorder.R
import com.seda.recorder.sound.NoteNames
import com.seda.recorder.sound.Notes
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/** Reference pitches from the Foundation for Iranian Studies' modal scales, in semitones above C.
 * https://fis-iran.org/ebook/persian-system-of-modes/
 * Koron is approximated as 50 cents below the written note. Shur includes both forms of its fifth.
 */
enum class Dastgah(@StringRes val label: Int, private vararg val degrees: Float) {
    SHUR(R.string.dastgah_shur, 0f, 1.5f, 2f, 3f, 5f, 7f, 8.5f, 10f),
    MAHUR(R.string.dastgah_mahur, 0f, 2f, 4f, 5f, 7f, 9f, 11f),
    HOMAYUN(R.string.dastgah_homayun, 0f, 2f, 3f, 5f, 7f, 8.5f, 11f),
    NAVA(R.string.dastgah_nava, 0f, 2f, 3.5f, 5f, 7f, 9f, 10f),
    SEGAH(R.string.dastgah_segah, 0f, 1.5f, 3f, 5f, 7f, 8.5f, 10.5f),
    CHAHARGAH(R.string.dastgah_chahargah, 0f, 1.5f, 4f, 5f, 7f, 8.5f, 11f),
    RAST_PANJGAH(R.string.dastgah_rast_panjgah, 0f, 2f, 4f, 5f, 7f, 9f, 10f);

    internal fun pitches(octave: Int): List<Float> = degrees.map { (octave + 1) * 12 + it }

    internal fun nearest(pitch: Float): Float {
        val octave = pitches(floor(pitch / 12).toInt() - 1)
        return (listOf(octave.last() - 12) + octave + (octave.first() + 12)).minBy { abs(it - pitch) }
    }
}

/** Keeps the flats and korons used to spell the reference scales. */
internal fun dastgahNoteLabel(pitch: Float, names: NoteNames): String {
    val key = ceil(pitch).toInt()
    val octave = Math.floorDiv(key, 12) - 1
    return when {
        pitch < key -> "${Notes.label(key, names)} koron"
        Notes.isBlackKey(key) -> "${Notes.name(key + 1, names)}♭$octave"
        else -> Notes.label(key, names)
    }
}

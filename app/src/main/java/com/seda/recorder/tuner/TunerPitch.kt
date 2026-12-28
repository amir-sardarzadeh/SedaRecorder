package com.seda.recorder.tuner

import androidx.annotation.StringRes
import com.seda.recorder.R
import kotlin.math.abs

enum class PitchSensitivity(@StringRes val label: Int, internal val weight: Float) {
    LOW(R.string.pitch_sensitivity_low, 0.10f),
    MEDIUM(R.string.pitch_sensitivity_medium, 0.22f),
    HIGH(R.string.pitch_sensitivity_high, 0.65f),
}

/** Smooths the tuner readout in semitones, using one reading per live sound column. */
internal class TunerPitch {
    private var pitch = 0f
    private var previous = 0f
    private var older = 0f
    private var quiet = 0

    fun update(reading: Float, sensitivity: PitchSensitivity): Float {
        if (reading <= 0f) {
            if (++quiet > 40) pitch = 0f
            return pitch
        }
        quiet = 0
        if (pitch == 0f) {
            older = reading
            previous = reading
            pitch = reading
            return pitch
        }

        // The median of three readings rejects a single stray pitch before averaging vibrato.
        val median = reading.coerceIn(minOf(older, previous), maxOf(older, previous))
        val agreesWithPrevious = abs(reading - previous) <= 1f
        older = previous
        previous = reading
        val change = median - pitch
        if (abs(change) < 2.5f) {
            pitch += change * sensitivity.weight
        } else if (agreesWithPrevious) {
            // Two readings confirm the leap, so the tuner can move straight to the new note.
            pitch = median
        }
        return pitch
    }
}

package com.seda.recorder.sound

import kotlin.math.pow

/**
 * Leaves long quiet parts out of a recording. It keeps the last moment before the sound returns, so
 * that no first syllable is lost.
 */
class SilenceSkipper(private val sampleRate: Int, private val channels: Int, thresholdDb: Float, holdSeconds: Float) {
    private val threshold = 10f.pow(thresholdDb / 20)
    private val hold = (holdSeconds * sampleRate).toInt()
    private val before = FloatArray((sampleRate * 0.4f).toInt() * channels)
    private var stored = 0
    private var quiet = 0

    var skipping = false
        private set

    fun accept(samples: FloatArray, frames: Int, write: (FloatArray, Int) -> Unit) {
        val loud = peak(samples, frames) > threshold
        quiet = if (loud) 0 else quiet + frames
        if (skipping && loud) {
            skipping = false
            if (stored > 0) write(before, stored / channels)
            stored = 0
        }
        if (!skipping) {
            write(samples, frames)
            skipping = quiet > hold
            return
        }
        val count = frames * channels
        if (count >= before.size) {
            samples.copyInto(before, 0, count - before.size, count)
            stored = before.size
            return
        }
        val overflow = stored + count - before.size
        if (overflow > 0) {
            before.copyInto(before, 0, overflow, stored)
            stored -= overflow
        }
        samples.copyInto(before, stored, 0, count)
        stored += count
    }

    private fun peak(samples: FloatArray, frames: Int): Float {
        var most = 0f
        for (i in 0 until frames * channels) most = maxOf(most, kotlin.math.abs(samples[i]))
        return most
    }
}

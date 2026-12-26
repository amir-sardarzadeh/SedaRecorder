package com.seda.recorder.sound

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The picture of a sound that the waveform, frequency and note views draw from. It is a list of
 * columns, 25 per second, each a fixed number of bytes:
 *
 * - per channel, the lowest and highest sample in each of 4 parts of the column
 * - the pitch at 2 moments, as MIDI number x 100, or 0 for no note
 * - the loudness of 120 frequencies, one per semitone from 20 Hz to 20 kHz
 */
class MapFormat(val channels: Int) {
    val pitchAt = channels * WAVE_PARTS * 2
    val spectrumAt = pitchAt + PITCHES * 2
    val size = spectrumAt + ROWS

    fun low(column: ByteBuffer, start: Int, part: Int, channel: Int) = expand(column.get(start + (part * channels + channel) * 2))
    fun high(column: ByteBuffer, start: Int, part: Int, channel: Int) = expand(column.get(start + (part * channels + channel) * 2 + 1))
    fun pitch(column: ByteBuffer, start: Int, index: Int) = column.getShort(start + pitchAt + index * 2) / 100f

    /** 0 is -100 dB or less, 255 is as loud as it gets. */
    fun loudness(column: ByteBuffer, start: Int, row: Int) = column.get(start + spectrumAt + row).toInt() and 255

    companion object {
        const val COLUMNS_PER_SECOND = 25
        const val WAVE_PARTS = 4
        const val PITCHES = 2
        const val ROWS = 120
        const val LOWEST_KEY = 16 // E0, 20.6 Hz

        /** Square-rooted, so that quiet sounds keep some detail in 8 bits. */
        internal fun squeeze(sample: Float): Byte {
            val root = sqrt(abs(sample).coerceAtMost(1f)) * 127
            return (if (sample < 0) -root else root).roundToInt().toByte()
        }

        private fun expand(value: Byte): Float {
            val part = value / 127f
            return part * abs(part)
        }
    }
}

/** Columns to draw, either live from the microphone or from a finished recording. */
interface Columns {
    val format: MapFormat
    val buffer: ByteBuffer

    /** Where column [index] starts in [buffer], or -1 if there is none. */
    fun offset(index: Long): Int
}

/** Turns sound into the columns described in [MapFormat], and keeps the latest values for live views. */
class SoundAnalyzer(private val sampleRate: Int, private val channels: Int, private val onColumn: (ByteArray) -> Unit) {
    val format = MapFormat(channels)

    /** The spectrum of the last moment in fine steps, in dB, from 20 Hz to 20 kHz. */
    val line = FloatArray(LINE_POINTS) { -120f }
    val peaks = FloatArray(channels)
    var pitch = 0f
        private set

    private val columnFrames = sampleRate / MapFormat.COLUMNS_PER_SECOND
    private val partFrames = columnFrames / MapFormat.WAVE_PARTS
    private val column = ByteArray(format.size)
    private val buffer: ByteBuffer = ByteBuffer.wrap(column)

    private val detector = PitchDetector(sampleRate)
    private val fftSize = Integer.highestOneBit((sampleRate * 0.06f).toInt()) * 2
    private val fft = Fft(fftSize)
    private val window = FloatArray(fftSize) { (0.5 - 0.5 * kotlin.math.cos(2 * Math.PI * it / fftSize)).toFloat() }
    private val re = FloatArray(fftSize)
    private val im = FloatArray(fftSize)
    private val loud = FloatArray(fftSize / 2 + 1)

    private val recent = FloatArray(maxOf(fftSize, detector.window)) // the latest sound, mixed to mono, oldest at [oldest]
    private var oldest = 0
    private val scratch = FloatArray(recent.size)
    private var frame = 0
    private val low = FloatArray(channels)
    private val high = FloatArray(channels)
    private val columnPeaks = FloatArray(channels)

    fun accept(samples: FloatArray, frames: Int) {
        for (i in 0 until frames) {
            var mono = 0f
            for (c in 0 until channels) {
                val value = samples[i * channels + c]
                mono += value
                if (value < low[c]) low[c] = value
                if (value > high[c]) high[c] = value
            }
            recent[oldest] = mono / channels
            oldest = if (oldest + 1 == recent.size) 0 else oldest + 1
            frame++

            if (frame % partFrames == 0) {
                val part = frame / partFrames - 1
                if (part < MapFormat.WAVE_PARTS) for (c in 0 until channels) {
                    column[(part * channels + c) * 2] = MapFormat.squeeze(low[c])
                    column[(part * channels + c) * 2 + 1] = MapFormat.squeeze(high[c])
                    columnPeaks[c] = maxOf(columnPeaks[c], -low[c], high[c])
                    low[c] = 0f
                    high[c] = 0f
                }
            }
            if (frame == columnFrames / 2) findPitch(0)
            if (frame == columnFrames) finishColumn()
        }
    }

    private fun finishColumn() {
        findPitch(1)
        findSpectrum()
        columnPeaks.copyInto(peaks)
        columnPeaks.fill(0f)
        frame = 0
        onColumn(column)
    }

    private fun latest(count: Int) {
        var from = oldest - count
        if (from < 0) from += recent.size
        for (i in 0 until count) {
            scratch[i] = recent[from]
            from = if (from + 1 == recent.size) 0 else from + 1
        }
    }

    private fun findPitch(index: Int) {
        latest(detector.window)
        val frequency = detector.detect(scratch)
        pitch = if (frequency > 0) Notes.midi(frequency) else 0f
        buffer.putShort(format.pitchAt + index * 2, (pitch * 100).roundToInt().toShort())
    }

    private fun findSpectrum() {
        latest(fftSize)
        for (i in 0 until fftSize) {
            re[i] = scratch[i] * window[i]
            im[i] = 0f
        }
        fft.transform(re, im)
        val scale = 4f / fftSize // a full-scale tone reads 0 dB
        for (i in loud.indices) loud[i] = sqrt(re[i] * re[i] + im[i] * im[i]) * scale

        for (row in 0 until MapFormat.ROWS) {
            val key = (MapFormat.LOWEST_KEY + row).toFloat()
            val db = decibelsBetween(Notes.frequency(key - 0.5f), Notes.frequency(key + 0.5f))
            column[format.spectrumAt + row] = ((db + 100) * 2.55f).roundToInt().coerceIn(0, 255).toByte()
        }
        for (i in line.indices) line[i] = decibelsBetween(lineFrequency(i - 0.5f), lineFrequency(i + 0.5f))
    }

    /** The loudest part of a range. Ranges narrower than one FFT step are read between two steps. */
    private fun decibelsBetween(from: Float, to: Float): Float {
        val a = from * fftSize / sampleRate
        val b = to * fftSize / sampleRate
        if (a >= loud.size - 1) return -120f
        val first = kotlin.math.ceil(a).toInt()
        val last = minOf(b.toInt(), loud.size - 1)
        var most = 0f
        if (first <= last) {
            for (i in first..last) most = maxOf(most, loud[i])
        } else {
            val middle = (a + b) / 2
            val i = middle.toInt()
            most = loud[i] + (loud[i + 1] - loud[i]) * (middle - i)
        }
        return 20 * log10(maxOf(most, 1e-6f))
    }

    companion object {
        const val LINE_POINTS = 240

        fun lineFrequency(point: Float): Float = 20f * Math.pow(1000.0, point / (LINE_POINTS - 1.0)).toFloat()
    }
}

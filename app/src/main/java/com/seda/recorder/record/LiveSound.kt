package com.seda.recorder.record

import com.seda.recorder.sound.Columns
import com.seda.recorder.sound.MapFormat
import com.seda.recorder.sound.SoundAnalyzer
import java.nio.ByteBuffer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The last minute of sound as the microphone hears it, for the moving pictures on the screen. */
class LiveSound {
    private class Ring(channels: Int) : Columns {
        override val format = MapFormat(channels)
        override val buffer: ByteBuffer = ByteBuffer.allocate(format.size * CAPACITY)

        @Volatile
        var count = 0L

        override fun offset(index: Long) =
            if (index < 0 || index >= count || index < count - CAPACITY) -1 else (index % CAPACITY).toInt() * format.size
    }

    @Volatile
    private var ring = Ring(1)
    val columns: Columns get() = ring

    private val kept = BooleanArray(CAPACITY)
    val line = FloatArray(SoundAnalyzer.LINE_POINTS) { -120f }
    val peaks = FloatArray(2)

    /** The current note as a MIDI number for A4 = 440 Hz, or 0. */
    @Volatile
    var pitch = 0f
        private set

    private val number = MutableStateFlow(0L)

    /** How many columns there have been. Changes 25 times a second while the microphone is on. */
    val count: StateFlow<Long> = number

    /** True if a column went into the recording, and wasn't only heard. */
    fun isKept(index: Long) = index >= 0 && kept[(index % CAPACITY).toInt()]

    fun add(column: ByteArray, analyzer: SoundAnalyzer, kept: Boolean) {
        if (analyzer.format.channels != ring.format.channels) ring = Ring(analyzer.format.channels)
        val ring = ring
        val index = ring.count
        column.copyInto(ring.buffer.array(), (index % CAPACITY).toInt() * ring.format.size)
        this.kept[(index % CAPACITY).toInt()] = kept
        ring.count = index + 1
        analyzer.line.copyInto(line)
        for (channel in 0 until 2) peaks[channel] = analyzer.peaks[channel.coerceAtMost(ring.format.channels - 1)]
        pitch = analyzer.pitch
        number.value = index + 1
    }

    fun clear() {
        peaks.fill(0f)
        line.fill(-120f)
        pitch = 0f
    }

    companion object {
        const val CAPACITY = 60 * MapFormat.COLUMNS_PER_SECOND
    }
}

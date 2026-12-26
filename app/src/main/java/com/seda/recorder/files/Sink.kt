package com.seda.recorder.files

import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/** Writes sound into a file. Samples are interleaved and normally between -1 and 1. */
interface Sink : Closeable {
    fun write(samples: FloatArray, frames: Int)

    /** Makes what is in the file so far playable, in case the phone dies before [finish]. */
    fun checkpoint()

    fun finish()
}

/** Buffered writing that can also go back to correct a header. */
class Output(private val channel: FileChannel) {
    private val buffer = ByteBuffer.allocate(1 shl 16)

    var size = 0L
        private set

    fun write(bytes: ByteArray, count: Int = bytes.size) {
        var done = 0
        while (done < count) {
            if (!buffer.hasRemaining()) flush()
            val part = minOf(count - done, buffer.remaining())
            buffer.put(bytes, done, part)
            done += part
        }
        size += count
    }

    fun flush() {
        buffer.flip()
        try {
            while (buffer.hasRemaining()) channel.write(buffer)
        } finally {
            buffer.compact() // if the phone is full, what is left can be written later
        }
    }

    fun patch(position: Long, bytes: ByteArray) {
        flush()
        val end = channel.position()
        channel.write(ByteBuffer.wrap(bytes), position)
        channel.position(end)
    }
}

/** Rounds to the nearest whole step, so sound that already had this precision comes through unchanged. */
internal fun toInt(sample: Float, bits: Int): Int {
    val full = 1 shl (bits - 1)
    return Math.round(sample * full).coerceIn(-full, full - 1)
}

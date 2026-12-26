package com.seda.recorder.files

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Uncompressed sound in 16 or 24 bits, or as 32-bit floating point, which can't clip. */
class WavSink(private val out: Output, private val sampleRate: Int, private val channels: Int, private val bits: Int) : Sink {
    private val frameSize = channels * bits / 8
    private var bytes = ByteBuffer.allocate(0)

    init {
        out.write(header(0))
    }

    override fun write(samples: FloatArray, frames: Int) {
        val needed = frames * frameSize
        if (bytes.capacity() < needed) bytes = ByteBuffer.allocate(needed).order(ByteOrder.LITTLE_ENDIAN)
        bytes.clear()
        for (i in 0 until frames * channels) {
            when (bits) {
                16 -> bytes.putShort(toInt(samples[i], 16).toShort())
                24 -> {
                    val value = toInt(samples[i], 24)
                    bytes.putShort(value.toShort()).put((value shr 16).toByte())
                }
                else -> bytes.putFloat(samples[i])
            }
        }
        out.write(bytes.array(), needed)
    }

    override fun checkpoint() = out.patch(0, header(out.size - HEADER))

    override fun finish() {
        if ((out.size - HEADER) % 2 == 1L) {
            val length = out.size - HEADER
            out.write(byteArrayOf(0))
            out.patch(0, header(length))
        } else {
            checkpoint()
        }
    }

    override fun close() = Unit

    /** Files over 4 GB use the RF64 variant. The space for its extra block is always reserved. */
    private fun header(length: Long): ByteArray {
        val large = length + HEADER > 0xFFFF_FFFFL
        val b = ByteBuffer.allocate(HEADER).order(ByteOrder.LITTLE_ENDIAN)
        b.put((if (large) "RF64" else "RIFF").toByteArray())
        b.putInt(if (large) -1 else (length + length % 2 + HEADER - 8).toInt())
        b.put("WAVE".toByteArray())
        b.put((if (large) "ds64" else "JUNK").toByteArray()).putInt(28)
        b.putLong(if (large) length + HEADER - 8 else 0)
        b.putLong(if (large) length else 0)
        b.putLong(if (large) length / frameSize else 0)
        b.putInt(0)
        b.put("fmt ".toByteArray()).putInt(16)
        b.putShort(if (bits == 32) 3 else 1).putShort(channels.toShort())
        b.putInt(sampleRate).putInt(sampleRate * frameSize)
        b.putShort(frameSize.toShort()).putShort(bits.toShort())
        b.put("data".toByteArray()).putInt(if (large) -1 else length.toInt())
        return b.array()
    }

    private companion object {
        const val HEADER = 80
    }
}

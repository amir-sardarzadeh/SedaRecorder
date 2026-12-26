package com.seda.recorder.files

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Packs Opus sound into an Ogg file. Pages are complete in themselves, so a cut-off file still plays. */
class OggWriter(private val out: Output, private val channels: Int, private val sampleRate: Int, private val preSkip: Int) {
    private val serial = (System.nanoTime() and 0x7FFFFFFF).toInt()
    private var sequence = 0
    private val lacing = ByteArray(255)
    private var segments = 0
    private var body = ByteArray(1 shl 16)
    private var bodySize = 0
    private var granule = 0L

    init {
        val head = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
        head.put("OpusHead".toByteArray()).put(1).put(channels.toByte()).putShort(preSkip.toShort())
        head.putInt(sampleRate).putShort(0).put(0)
        add(head.array(), 19)
        page(BEGIN, 0)
        val vendor = "Seda Recorder".toByteArray()
        val tags = ByteBuffer.allocate(16 + vendor.size).order(ByteOrder.LITTLE_ENDIAN)
        tags.put("OpusTags".toByteArray()).putInt(vendor.size).put(vendor).putInt(0)
        add(tags.array(), tags.capacity())
        page(0, 0)
    }

    /** [samples] is how much sound the packet holds, always counted at 48 kHz. */
    fun packet(bytes: ByteArray, count: Int, samples: Int) {
        if (segments + count / 255 + 1 > 255) page(0, granule)
        add(bytes, count)
        granule += samples
        if (segments >= 50) page(0, granule)
    }

    fun flush() {
        if (segments > 0) page(0, granule)
        out.flush()
    }

    /** [length] is the exact length of the recording at 48 kHz, which cuts the encoder's padding off the end. */
    fun finish(length: Long) = page(END, minOf(granule, length + preSkip))

    private fun add(bytes: ByteArray, count: Int) {
        var left = count
        while (left >= 255) {
            lacing[segments++] = 255.toByte()
            left -= 255
        }
        lacing[segments++] = left.toByte()
        if (bodySize + count > body.size) body = body.copyOf((bodySize + count) * 2)
        bytes.copyInto(body, bodySize, 0, count)
        bodySize += count
    }

    private fun page(flags: Int, position: Long) {
        val header = ByteBuffer.allocate(27 + segments).order(ByteOrder.LITTLE_ENDIAN)
        header.put("OggS".toByteArray()).put(0).put(flags.toByte()).putLong(position)
        header.putInt(serial).putInt(sequence++).putInt(0).put(segments.toByte()).put(lacing, 0, segments)
        var crc = checksum(0, header.array(), 27 + segments)
        crc = checksum(crc, body, bodySize)
        header.putInt(22, crc)
        out.write(header.array())
        out.write(body, bodySize)
        segments = 0
        bodySize = 0
    }

    private companion object {
        const val BEGIN = 2
        const val END = 4
        val TABLE = IntArray(256) { start -> (0 until 8).fold(start shl 24) { c, _ -> if (c < 0) (c shl 1) xor 0x04C11DB7 else c shl 1 } }

        fun checksum(start: Int, bytes: ByteArray, count: Int): Int {
            var crc = start
            for (i in 0 until count) crc = (crc shl 8) xor TABLE[((crc ushr 24) xor bytes[i].toInt()) and 255]
            return crc
        }
    }
}

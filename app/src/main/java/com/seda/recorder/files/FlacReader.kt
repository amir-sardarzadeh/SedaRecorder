package com.seda.recorder.files

import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Reads FLAC files exactly, bit for bit. Android's own decoder may cut 24-bit sound down to 16 bits,
 * and some versions say they deliver another kind of samples than they do.
 */
internal class FlacReader private constructor(
    private val channel: FileChannel, private val start: Long, private val blockSize: Int,
    private val sampleRate: Int, private val channels: Int, private val bits: Int, private val total: Long,
) {
    private val size = channel.size()

    /** No frame is larger than its samples would be without compression, give or take the headers. */
    private val largest = (blockSize.toLong() * channels * (bits + 1) / 8 * 5 / 4 + 1024).toInt()
    private val window = ByteArray(largest * 2)
    private var windowAt = 0L
    private var windowSize = 0

    private val sound = Array(channels) { LongArray(blockSize) }
    private var frames = 0
    private var firstSample = 0L

    suspend fun read(receiver: SoundReceiver, from: Float, to: Float) {
        val first = (from.toDouble() * sampleRate).toLong()
        val last = if (to == Float.MAX_VALUE) Long.MAX_VALUE else (to.toDouble() * sampleRate).toLong()
        val kept = minOf(channels, 2)
        val scale = 1f / (1L shl (bits - 1))
        val samples = FloatArray(blockSize * kept)
        receiver.start(sampleRate, kept, total.toFloat() / sampleRate)
        var position = if (first > sampleRate) frameBefore(first) else start
        while (true) {
            currentCoroutineContext().ensureActive()
            val length = frame(position)
            if (length < 0) {
                position = nextFrame(position + 1, size) // damaged, so look for the next good one
                if (position < 0) break
                continue
            }
            position += length
            if (firstSample >= last) break
            val a = (first - firstSample).coerceIn(0, frames.toLong()).toInt()
            val b = (last - firstSample).coerceIn(a.toLong(), frames.toLong()).toInt()
            for (c in 0 until kept) {
                val source = sound[c]
                for (i in a until b) samples[(i - a) * kept + c] = source[i] * scale
            }
            if (b > a) receiver.accept(samples, b - a)
        }
    }

    /** Halves the file again and again to find a place shortly before [sample]. */
    private fun frameBefore(sample: Long): Long {
        var low = start
        var high = size
        while (high - low > largest * 4L) {
            val middle = (low + high) / 2
            val found = nextFrame(middle, high)
            if (found >= 0 && firstSample <= sample) low = found else high = middle
        }
        return low
    }

    /** The position of the first complete frame from [from] on, or -1. */
    private fun nextFrame(from: Long, end: Long): Long {
        var position = from
        while (position < end - 1) {
            load(position)
            val at = (position - windowAt).toInt()
            if (at >= windowSize - 1) return -1
            if (window[at] == 0xFF.toByte() && window[at + 1].toInt() and 0xFE == 0xF8 && frame(position) > 0) return position
            position++
        }
        return -1
    }

    /** Makes sure that a whole frame from [position] on is in [window]. */
    private fun load(position: Long) {
        val needed = minOf(largest.toLong(), size - position)
        if (position >= windowAt && position + needed <= windowAt + windowSize) return
        val buffer = ByteBuffer.wrap(window)
        while (buffer.hasRemaining() && channel.read(buffer, position + buffer.position()) > 0) continue
        windowAt = position
        windowSize = buffer.position()
    }

    /** Decodes the frame at [position] and returns its length in bytes, or -1 if there is no intact one. */
    private fun frame(position: Long): Int {
        if (position >= size) return -1
        load(position)
        val begin = (position - windowAt).toInt()
        return try {
            decode(BitReader(window, begin, windowSize), begin)
        } catch (e: EOFException) {
            -1
        }
    }

    private fun decode(input: BitReader, begin: Int): Int {
        if (input.get(15) != 0x7FFC) return -1
        val variable = input.get(1) == 1
        val sizeCode = input.get(4)
        val rateCode = input.get(4)
        val layout = input.get(4)
        val bitsCode = input.get(3)
        if (input.get(1) != 0 || rateCode == 15 || sizeCode == 0 || layout > 10) return -1
        if ((if (layout < 8) layout + 1 else 2) != channels) return -1
        if (bitsCode != 0 && BITS[bitsCode] != bits) return -1

        var number = input.get(8).toLong()
        if (number >= 0x80) {
            val extra = Integer.numberOfLeadingZeros(number.toInt().inv() shl 24) - 1
            if (extra !in 1..6) return -1
            number = number and ((1L shl (6 - extra)) - 1)
            repeat(extra) { number = (number shl 6) or (input.get(8) and 0x3F).toLong() }
        }
        val n = when (sizeCode) {
            1 -> 192
            in 2..5 -> 576 shl (sizeCode - 2)
            6 -> input.get(8) + 1
            7 -> input.get(16) + 1
            else -> 256 shl (sizeCode - 8)
        }
        when (rateCode) {
            12 -> input.get(8)
            13, 14 -> input.get(16)
        }
        val header = input.position
        if (input.get(8) != FlacChecksum.crc8(window, begin, header) || n > blockSize) return -1

        for (c in 0 until channels) {
            val difference = layout == 8 && c == 1 || layout == 9 && c == 0 || layout == 10 && c == 1
            if (!subframe(input, sound[c], n, if (difference) bits + 1 else bits)) return -1
        }
        input.align()
        val end = input.position
        if (input.get(16) != FlacChecksum.crc16(window, begin, end)) return -1

        val a = sound[0]
        when (layout) {
            8 -> { val b = sound[1]; for (i in 0 until n) b[i] = a[i] - b[i] }
            9 -> { val b = sound[1]; for (i in 0 until n) a[i] += b[i] }
            10 -> {
                val b = sound[1]
                for (i in 0 until n) {
                    val sum = (a[i] shl 1) or (b[i] and 1)
                    val side = b[i]
                    a[i] = (sum + side) shr 1
                    b[i] = (sum - side) shr 1
                }
            }
        }
        frames = n
        firstSample = if (variable) number else number * blockSize
        return end + 2 - begin
    }

    private fun subframe(input: BitReader, out: LongArray, n: Int, fullBits: Int): Boolean {
        if (input.get(1) != 0) return false
        val kind = input.get(6)
        val unused = if (input.get(1) == 1) input.unary() + 1 else 0
        val width = fullBits - unused
        if (width < 1) return false
        when {
            kind == 0 -> out.fill(input.signed(width), 0, n)
            kind == 1 -> for (i in 0 until n) out[i] = input.signed(width)
            kind in 8..12 -> {
                val order = kind - 8
                if (order > n) return false
                for (i in 0 until order) out[i] = input.signed(width)
                if (!residual(input, out, n, order)) return false
                for (i in order until n) {
                    out[i] += when (order) {
                        0 -> 0
                        1 -> out[i - 1]
                        2 -> 2 * out[i - 1] - out[i - 2]
                        3 -> 3 * (out[i - 1] - out[i - 2]) + out[i - 3]
                        else -> 4 * (out[i - 1] + out[i - 3]) - 6 * out[i - 2] - out[i - 4]
                    }
                }
            }
            kind >= 32 -> {
                val order = kind - 31
                if (order > n) return false
                for (i in 0 until order) out[i] = input.signed(width)
                val precision = input.get(4) + 1
                val shift = input.signed(5).toInt()
                if (precision == 16 || shift < 0) return false
                val coefficients = LongArray(order) { input.signed(precision) }
                if (!residual(input, out, n, order)) return false
                for (i in order until n) {
                    var sum = 0L
                    for (j in 0 until order) sum += coefficients[j] * out[i - 1 - j]
                    out[i] += sum shr shift
                }
            }
            else -> return false
        }
        if (unused > 0) for (i in 0 until n) out[i] = out[i] shl unused
        return true
    }

    private fun residual(input: BitReader, out: LongArray, n: Int, order: Int): Boolean {
        val method = input.get(2)
        if (method > 1) return false
        val width = 4 + method
        val splits = input.get(4)
        if (n % (1 shl splits) != 0 || n shr splits < order) return false
        var i = order
        for (part in 1..(1 shl splits)) {
            val end = (n shr splits) * part
            val k = input.get(width)
            if (k == (1 shl width) - 1) {
                val raw = input.get(5)
                while (i < end) out[i++] = if (raw == 0) 0 else input.signed(raw)
            } else {
                while (i < end) {
                    val value = (input.unary().toLong() shl k) or input.long(k)
                    out[i++] = (value ushr 1) xor -(value and 1)
                }
            }
        }
        return true
    }

    companion object {
        private val BITS = intArrayOf(0, 8, 12, -1, 16, 20, 24, 32)

        /** Returns null if this is no FLAC file. */
        fun open(channel: FileChannel): FlacReader? {
            fun bytes(position: Long, count: Int): ByteArray {
                val b = ByteBuffer.allocate(count)
                while (b.hasRemaining()) if (channel.read(b, position + b.position()) < 0) throw EOFException()
                return b.array()
            }
            try {
                var position = 0L
                val tag = bytes(0, 10)
                if (String(tag, 0, 3, Charsets.ISO_8859_1) == "ID3") position = 10L + (6..9).fold(0) { sum, i -> (sum shl 7) or tag[i].toInt() }
                if (String(bytes(position, 4), Charsets.ISO_8859_1) != "fLaC") return null
                position += 4
                var info: BitReader? = null
                while (true) {
                    val head = BitReader(bytes(position, 4), 0, 4)
                    val last = head.get(1) == 1
                    val kind = head.get(7)
                    val length = head.get(24)
                    if (kind == 0) info = BitReader(bytes(position + 4, 34), 0, 34)
                    position += 4 + length
                    if (last) break
                }
                if (info == null) return null
                info.get(16)
                val blockSize = info.get(16)
                info.get(24)
                info.get(24)
                val rate = info.get(20)
                val channels = info.get(3) + 1
                val bits = info.get(5) + 1
                val total = info.long(36)
                if (rate == 0 || blockSize < 16) return null
                return FlacReader(channel, position, blockSize, rate, channels, bits, total)
            } catch (e: EOFException) {
                return null
            }
        }
    }
}

/** Reads numbers of any width from [bytes], up to [end]. */
internal class BitReader(private val bytes: ByteArray, private var next: Int, private val end: Int) {
    private var cache = 0L
    private var have = 0

    /** The next unread byte. Only meaningful at the edge between two bytes. */
    val position get() = next - have / 8

    private fun fill() {
        while (have <= 56 && next < end) {
            cache = (cache shl 8) or (bytes[next++].toLong() and 255)
            have += 8
        }
    }

    fun long(count: Int): Long {
        if (count == 0) return 0
        if (have < count) fill()
        if (have < count) throw EOFException()
        have -= count
        return (cache ushr have) and ((1L shl count) - 1)
    }

    fun get(count: Int): Int = long(count).toInt()

    fun signed(count: Int): Long = (long(count) shl (64 - count)) shr (64 - count)

    /** Counts the zeros before the next one, and skips both. */
    fun unary(): Int {
        var zeros = 0
        while (true) {
            if (have == 0) fill()
            if (have == 0) throw EOFException()
            val top = cache shl (64 - have)
            if (top != 0L) {
                val here = java.lang.Long.numberOfLeadingZeros(top)
                have -= here + 1
                return zeros + here
            }
            zeros += have
            have = 0
        }
    }

    fun align() {
        have -= have % 8
    }
}

internal object FlacChecksum {
    private val CRC8 = IntArray(256) { start -> (0 until 8).fold(start) { c, _ -> if (c and 0x80 != 0) (c shl 1) xor 0x107 else c shl 1 } }
    private val CRC16 = IntArray(256) { start ->
        (0 until 8).fold(start shl 8) { c, _ -> if (c and 0x8000 != 0) (c shl 1) xor 0x18005 else c shl 1 } and 0xFFFF
    }

    fun crc8(bytes: ByteArray, from: Int, to: Int): Int {
        var crc = 0
        for (i in from until to) crc = CRC8[(crc xor bytes[i].toInt()) and 255]
        return crc
    }

    fun crc16(bytes: ByteArray, from: Int, to: Int): Int {
        var crc = 0
        for (i in from until to) crc = ((crc shl 8) xor CRC16[((crc shr 8) xor bytes[i].toInt()) and 255]) and 0xFFFF
        return crc
    }
}

package com.seda.recorder.files

import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max

/**
 * A FLAC encoder. Android has one too, but what it supports differs between phones, and it can't mark
 * the length or checksum in the file. This one always gives 16 or 24 bits, verified by the checksum.
 */
class FlacSink(private val out: Output, private val sampleRate: Int, private val channels: Int, private val bits: Int) : Sink {
    private val block = Array(channels) { IntArray(BLOCK) }
    private var filled = 0
    private var frameNumber = 0L
    private var total = 0L
    private var smallest = Int.MAX_VALUE
    private var largest = 0
    private val md5 = MessageDigest.getInstance("MD5")
    private var raw = ByteArray(BLOCK * channels * bits / 8)
    private val frame = BitWriter()
    private val coders = Array(4) { ChannelCoder() }
    private val mid = IntArray(BLOCK)
    private val side = IntArray(BLOCK)

    init {
        out.write("fLaC".toByteArray())
        out.write(byteArrayOf(0x80.toByte(), 0, 0, 34)) // the only block of information: STREAMINFO
        out.write(streamInfo(ByteArray(16)))
    }

    override fun write(samples: FloatArray, frames: Int) {
        for (i in 0 until frames) {
            for (c in 0 until channels) block[c][filled] = toInt(samples[i * channels + c], bits)
            if (++filled == BLOCK) flushBlock()
        }
    }

    override fun checkpoint() = out.patch(8, streamInfo(ByteArray(16)))

    override fun finish() {
        if (filled > 0) flushBlock()
        out.patch(8, streamInfo(md5.digest()))
    }

    override fun close() = Unit

    private fun flushBlock() {
        val n = filled
        filled = 0
        hash(n)
        frame.reset()
        frame.put(0xFFF8, 16)
        frame.put(if (n == BLOCK) 12 else 7, 4)
        frame.put(RATES.indexOf(sampleRate).coerceAtLeast(0), 4)

        // Left and right are often alike, so storing their difference can be shorter.
        val left = coders[0].analyze(block[0], n, bits)
        if (channels == 1) {
            header(0, n)
            left.write(frame)
        } else {
            for (i in 0 until n) {
                mid[i] = (block[0][i] + block[1][i]) shr 1
                side[i] = block[0][i] - block[1][i]
            }
            val right = coders[1].analyze(block[1], n, bits)
            val middle = coders[2].analyze(mid, n, bits)
            val difference = coders[3].analyze(side, n, bits + 1)
            val choices = listOf(
                Triple(1, left, right), Triple(8, left, difference), Triple(9, difference, right), Triple(10, middle, difference),
            )
            val (assignment, first, second) = choices.minBy { it.second.size + it.third.size }
            header(assignment, n)
            first.write(frame)
            second.write(frame)
        }
        frame.align()
        frame.put(FlacChecksum.crc16(frame.bytes, 0, frame.length), 16)

        out.write(frame.bytes, frame.length)
        smallest = minOf(smallest, frame.length)
        largest = max(largest, frame.length)
        total += n
        frameNumber++
    }

    private fun header(assignment: Int, n: Int) {
        frame.put(assignment, 4)
        frame.put(if (bits == 16) 4 else 6, 3)
        frame.put(0, 1)
        utf8(frameNumber)
        if (n != BLOCK) frame.put(n - 1, 16)
        frame.put(FlacChecksum.crc8(frame.bytes, 0, frame.length), 8)
    }

    private fun utf8(value: Long) {
        if (value < 0x80) return frame.put(value.toInt(), 8)
        var extra = 1
        while (value >= 1L shl (6 * extra + 6 - extra)) extra++
        frame.put(((0xFF00 shr (extra + 1)) and 0xFF) or (value shr (6 * extra)).toInt(), 8)
        for (i in extra - 1 downTo 0) frame.put(0x80 or ((value shr (6 * i)).toInt() and 0x3F), 8)
    }

    private fun hash(n: Int) {
        var at = 0
        for (i in 0 until n) for (c in 0 until channels) {
            var value = block[c][i]
            repeat(bits / 8) {
                raw[at++] = value.toByte()
                value = value shr 8
            }
        }
        md5.update(raw, 0, at)
    }

    private fun streamInfo(checksum: ByteArray): ByteArray {
        val w = BitWriter()
        w.put(BLOCK, 16)
        w.put(BLOCK, 16)
        w.put(if (largest == 0) 0 else smallest, 24)
        w.put(largest, 24)
        w.put(sampleRate, 20)
        w.put(channels - 1, 3)
        w.put(bits - 1, 5)
        w.put((total shr 32).toInt() and 15, 4)
        w.put((total ushr 16).toInt() and 0xFFFF, 16)
        w.put(total.toInt() and 0xFFFF, 16)
        checksum.forEach { w.put(it.toInt() and 255, 8) }
        return w.bytes.copyOf(w.length)
    }

    companion object {
        internal const val BLOCK = 4096

        /** The position in this list is the code that stands for the rate in each frame. */
        private val RATES = listOf(0, 88200, 176400, 192000, 8000, 16000, 22050, 24000, 32000, 44100, 48000, 96000)
    }
}

/** Finds the shortest way to store one block of one channel. */
private class ChannelCoder {
    /** In bits, close enough to compare. */
    var size = 0L
        private set

    private var samples = IntArray(0)
    private var n = 0
    private var bits = 0
    private var kind = Kind.PLAIN
    private var order = 0
    private var shift = 0
    private val coefficients = IntArray(MAX_ORDER)
    private var residual = IntArray(FlacSink.BLOCK)
    private var trial = IntArray(FlacSink.BLOCK)
    private var rice = Rice(0, IntArray(1), 0)

    private enum class Kind { CONSTANT, PLAIN, FIXED, PREDICTED }

    fun analyze(samples: IntArray, n: Int, bits: Int): ChannelCoder {
        this.samples = samples
        this.n = n
        this.bits = bits
        if ((1 until n).all { samples[it] == samples[0] }) {
            kind = Kind.CONSTANT
            size = bits.toLong()
            return this
        }
        kind = Kind.PLAIN
        size = n.toLong() * bits

        if (n > 4) {
            val best = bestFixedOrder()
            if (fixedResidual(best)) take(Kind.FIXED, best, 0)
        }
        if (n > 4 * MAX_ORDER) {
            val predicted = predict()
            if (predicted) take(Kind.PREDICTED, MAX_ORDER, MAX_ORDER * PRECISION + 9)
        }
        return this
    }

    private fun take(candidate: Kind, candidateOrder: Int, extra: Int) {
        val code = Rice.choose(trial, n, candidateOrder)
        val cost = code.size + candidateOrder.toLong() * bits + extra
        if (cost >= size) return
        size = cost
        kind = candidate
        order = candidateOrder
        rice = code
        residual = trial.also { trial = residual }
    }

    fun write(out: BitWriter) {
        out.put(0, 1)
        when (kind) {
            Kind.CONSTANT -> {
                out.put(0, 7)
                out.putSigned(samples[0], bits)
            }
            Kind.PLAIN -> {
                out.put(1 shl 1, 7)
                for (i in 0 until n) out.putSigned(samples[i], bits)
            }
            Kind.FIXED -> {
                out.put((8 or order) shl 1, 7)
                for (i in 0 until order) out.putSigned(samples[i], bits)
                rice.write(out, residual, n, order)
            }
            Kind.PREDICTED -> {
                out.put((32 or (order - 1)) shl 1, 7)
                for (i in 0 until order) out.putSigned(samples[i], bits)
                out.put(PRECISION - 1, 4)
                out.putSigned(shift, 5)
                for (i in 0 until order) out.putSigned(coefficients[i], PRECISION)
                rice.write(out, residual, n, order)
            }
        }
    }

    private fun bestFixedOrder(): Int {
        val sums = LongArray(5)
        for (i in 4 until n) {
            val a = samples[i].toLong(); val b = samples[i - 1].toLong(); val c = samples[i - 2].toLong()
            val d = samples[i - 3].toLong(); val e = samples[i - 4].toLong()
            sums[0] += abs(a)
            sums[1] += abs(a - b)
            sums[2] += abs(a - 2 * b + c)
            sums[3] += abs(a - 3 * b + 3 * c - d)
            sums[4] += abs(a - 4 * b + 6 * c - 4 * d + e)
        }
        return sums.indices.minBy { sums[it] }
    }

    private fun fixedResidual(order: Int): Boolean {
        for (i in order until n) {
            val a = samples[i].toLong()
            val value = when (order) {
                0 -> a
                1 -> a - samples[i - 1]
                2 -> a - 2L * samples[i - 1] + samples[i - 2]
                3 -> a - 3L * samples[i - 1] + 3L * samples[i - 2] - samples[i - 3]
                else -> a - 4L * samples[i - 1] + 6L * samples[i - 2] - 4L * samples[i - 3] + samples[i - 4]
            }
            if (abs(value) > LARGEST) return false
            trial[i] = value.toInt()
        }
        return true
    }

    /** Linear prediction: guesses each sample from the eight before it. */
    private fun predict(): Boolean {
        val auto = DoubleArray(MAX_ORDER + 1)
        val windowed = DoubleArray(n) {
            val x = (it - (n - 1) / 2.0) / ((n + 1) / 2.0)
            samples[it] * (1 - x * x)
        }
        for (lag in 0..MAX_ORDER) for (i in lag until n) auto[lag] += windowed[i] * windowed[i - lag]
        if (auto[0] <= 0) return false

        val lpc = DoubleArray(MAX_ORDER)
        var error = auto[0]
        for (i in 0 until MAX_ORDER) {
            var r = -auto[i + 1]
            for (j in 0 until i) r -= lpc[j] * auto[i - j]
            r /= error
            lpc[i] = r
            for (j in 0 until i / 2) {
                val t = lpc[j]
                lpc[j] += r * lpc[i - 1 - j]
                lpc[i - 1 - j] += r * t
            }
            if (i % 2 == 1) lpc[i / 2] += lpc[i / 2] * r
            error *= 1 - r * r
            if (error <= 0) return false
        }

        val most = lpc.maxOf { abs(it) }
        if (most <= 0) return false
        shift = (PRECISION - 2 - floor(ln(most) / ln(2.0)).toInt()).coerceIn(0, 15)
        val limit = (1 shl (PRECISION - 1)) - 1
        var carry = 0.0
        for (i in 0 until MAX_ORDER) {
            carry -= lpc[i] * (1 shl shift)
            coefficients[i] = Math.round(carry).toInt().coerceIn(-limit - 1, limit)
            carry -= coefficients[i]
        }
        for (i in MAX_ORDER until n) {
            var sum = 0L
            for (j in 0 until MAX_ORDER) sum += coefficients[j].toLong() * samples[i - 1 - j]
            val value = samples[i] - (sum shr shift)
            if (abs(value) > LARGEST) return false
            trial[i] = value.toInt()
        }
        return true
    }

    private companion object {
        const val MAX_ORDER = 8
        const val PRECISION = 14
        const val LARGEST = 1L shl 29
    }
}

/** Rice coding: small numbers take few bits. The block is split so each part gets its own best setting. */
private class Rice(private val splits: Int, private val parameters: IntArray, val size: Long) {

    fun write(out: BitWriter, residual: IntArray, n: Int, order: Int) {
        val wide = parameters.any { it > 14 }
        out.put(if (wide) 1 else 0, 2)
        out.put(splits, 4)
        var i = order
        for ((index, k) in parameters.withIndex()) {
            out.put(k, if (wide) 5 else 4)
            val end = (n shr splits) * (index + 1)
            while (i < end) {
                val value = (residual[i] shl 1) xor (residual[i] shr 31)
                out.unary(value ushr k)
                if (k > 0) out.put(value and ((1 shl k) - 1), k)
                i++
            }
        }
    }

    companion object {
        fun choose(residual: IntArray, n: Int, order: Int): Rice {
            var most = 0
            while (most < 6 && n % (2 shl most) == 0 && n shr (most + 1) > order) most++
            var sums = LongArray(1 shl most)
            for (part in sums.indices) {
                val length = n shr most
                for (i in max(part * length, order) until (part + 1) * length) {
                    sums[part] += ((residual[i] shl 1) xor (residual[i] shr 31)).toLong() and 0xFFFFFFFFL
                }
            }
            var best: Rice? = null
            for (splits in most downTo 0) {
                val parameters = IntArray(sums.size)
                var size = 6L
                for (part in sums.indices) {
                    val count = (n shr splits) - if (part == 0) order else 0
                    var k = 0
                    while (k < 30 && sums[part] shr (k + 1) >= count) k++
                    parameters[part] = k
                    size += 4 + count.toLong() * (k + 1) + (sums[part] shr k)
                }
                if (best == null || size < best.size) best = Rice(splits, parameters, size)
                if (splits > 0) sums = LongArray(sums.size / 2) { sums[it * 2] + sums[it * 2 + 1] }
            }
            return best!!
        }
    }
}

internal class BitWriter {
    var bytes = ByteArray(1 shl 15)
        private set
    var length = 0
        private set
    private var pending = 0L
    private var waiting = 0

    fun reset() {
        length = 0
        pending = 0
        waiting = 0
    }

    fun put(value: Int, count: Int) {
        pending = (pending shl count) or (value.toLong() and ((1L shl count) - 1))
        waiting += count
        while (waiting >= 8) {
            waiting -= 8
            append((pending shr waiting).toByte())
        }
    }

    fun putSigned(value: Int, count: Int) = put(value, count)

    fun unary(zeros: Int) {
        var left = zeros
        while (left >= 24) {
            put(0, 24)
            left -= 24
        }
        put(1, left + 1)
    }

    fun align() {
        if (waiting > 0) put(0, 8 - waiting)
    }

    private fun append(value: Byte) {
        if (length == bytes.size) bytes = bytes.copyOf(length * 2)
        bytes[length++] = value
    }
}

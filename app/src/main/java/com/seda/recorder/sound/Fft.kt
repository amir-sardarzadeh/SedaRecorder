package com.seda.recorder.sound

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** In-place complex FFT for sizes that are powers of two. */
class Fft(val size: Int) {
    private val cosines = FloatArray(size / 2) { cos(2 * PI * it / size).toFloat() }
    private val sines = FloatArray(size / 2) { sin(2 * PI * it / size).toFloat() }
    private val reversed = IntArray(size)

    init {
        require(size >= 2 && size and (size - 1) == 0) { "$size is not a power of two" }
        val bits = Integer.numberOfTrailingZeros(size)
        for (i in 0 until size) reversed[i] = Integer.reverse(i) ushr (32 - bits)
    }

    fun transform(re: FloatArray, im: FloatArray) {
        for (i in 0 until size) {
            val j = reversed[i]
            if (j > i) {
                val r = re[i]; re[i] = re[j]; re[j] = r
                val m = im[i]; im[i] = im[j]; im[j] = m
            }
        }
        var half = 1
        while (half < size) {
            val step = size / (2 * half)
            var start = 0
            while (start < size) {
                var k = 0
                for (a in start until start + half) {
                    val b = a + half
                    val c = cosines[k]
                    val s = sines[k]
                    val r = re[b] * c + im[b] * s
                    val m = im[b] * c - re[b] * s
                    re[b] = re[a] - r
                    im[b] = im[a] - m
                    re[a] += r
                    im[a] += m
                    k += step
                }
                start += 2 * half
            }
            half *= 2
        }
    }
}

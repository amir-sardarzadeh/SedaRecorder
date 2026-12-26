package com.seda.recorder

import com.seda.recorder.screen.SoundQueue
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundQueueTest {
    private val rate = 48_000
    private val frames = rate / 50

    /**
     * Plays the phone: portions of 10 ms arrive up to 15 ms late, from a clock that is [ppm] millionths
     * faster than the recorder's. Every five minutes the recorder stands still for 150 ms.
     */
    private fun run(minutes: Int, ppm: Int, wave: (Long) -> Short, block: (index: Int, FloatArray) -> Unit) {
        val random = Random(5)
        val queue = SoundQueue(rate)
        val portion = ShortArray(rate / 100 * 2)
        var made = 0L
        var arrives = 0.0
        val out = FloatArray(frames * 2)
        for (index in 0 until minutes * 3000) {
            val planned = index * 0.02
            val stall = planned % 300 - 100
            val now = if (stall in 0.0..0.15) planned - stall + 0.15 else planned
            while (arrives <= now) {
                for (i in 0 until portion.size / 2) {
                    val value = wave(made + i)
                    portion[i * 2] = value
                    portion[i * 2 + 1] = value
                }
                queue.add(portion, portion.size)
                made += portion.size / 2
                arrives = (made + portion.size / 2) / (rate * (1 + ppm / 1e6)) + random.nextDouble() * 0.015
            }
            out.fill(0f)
            queue.mixInto(out, frames, 1f)
            block(index, out)
        }
    }

    /** Every millisecond of the sound has its own value, so it says itself how old it is. */
    @Test
    fun staysInTimeForAnHour() {
        val wrong = StringBuilder()
        for (ppm in listOf(-100, 0, 100)) {
            var least = Double.MAX_VALUE
            var most = 0.0
            var gaps = 0
            run(60, ppm, { (it / 48 % 30_000 + 1).toInt().toShort() }) { index, out ->
                val value = (out[0] * 32768).roundToInt()
                if (value == 0) {
                    if (index > 10) gaps++
                } else if (index > 10) {
                    val made = (index * 0.02 * (1 + ppm / 1e6) * 1000) % 30_000
                    val age = (made - (value - 1) + 45_000) % 30_000 - 15_000
                    if (index % 15_000 !in 4_990..6_500) {
                        least = minOf(least, age)
                        most = maxOf(most, age)
                    }
                }
            }
            println("clock $ppm: between ${least.roundToInt()} and ${most.roundToInt()} ms old, $gaps gaps")
            if (most - least > 45 || most > 85 || gaps > 0) wrong.append("clock $ppm: $least..$most ms, $gaps gaps; ")
        }
        assertTrue(wrong.toString(), wrong.isEmpty())
    }

    /** A pure tone stays one while the queue catches up: nothing is cut out or repeated. */
    @Test
    fun catchesUpWithoutClicks() {
        val step = 2 * PI * 1000 / rate
        var a = 0f
        var b = 0f
        var worst = 0.0
        run(8, 100, { (sin((it % 48) * step) * 20_000).roundToInt().toShort() }) { index, out ->
            for (i in 0 until frames) {
                val c = out[i * 2]
                if (index > 10) worst = maxOf(worst, abs(c - 2.0 * b + a))
                a = b
                b = c
            }
        }
        val smooth = 20_000 / 32768.0 * step * step
        println("sharpest bend is ${worst / smooth} times that of the tone")
        assertTrue("$worst instead of $smooth", worst < smooth * 1.1)
    }
}

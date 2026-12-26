package com.seda.recorder.screen

/**
 * Sound in stereo that arrives in uneven portions, and is needed in even ones. A little of it always waits
 * here. How much must stay the same, or the sound would slowly fall behind the picture: the two clocks are
 * never equally fast, and a busy phone can stand still for a moment. So this plays a little faster or
 * slower when needed, far too little to hear.
 */
class SoundQueue(sampleRate: Int) {
    private val size = sampleRate
    private val waiting = ShortArray(size * 2)
    private var from = 0
    private var count = 0
    private var flowing = false

    /** The least that waited during the last second, and how many more are used up than needed. */
    private var least = Int.MAX_VALUE
    private var blocks = 0
    private var extra = 0

    fun add(samples: ShortArray, length: Int) {
        val frames = length / 2
        for (i in 0 until frames) {
            val at = (from + count + i) % size * 2
            waiting[at] = samples[i * 2]
            waiting[at + 1] = samples[i * 2 + 1]
        }
        count += frames
        if (count > size) drop(count - size)
    }

    /** Mixes the next [frames] into [samples]. */
    fun mixInto(samples: FloatArray, frames: Int, volume: Float) {
        val used = frames + extra
        val enough = if (extra == 0) frames else used + 2
        if (flowing && count < enough || !flowing && count < frames * CUSHION) {
            flowing = false
            least = Int.MAX_VALUE
            blocks = 0
            extra = 0
            return
        }
        flowing = true
        if (extra == 0) {
            for (i in 0 until frames) for (side in 0..1) samples[i * 2 + side] += sample(i, side) / 32768f * volume
        } else {
            for (i in 0 until frames) {
                val at = i.toLong() * used
                val whole = (at / frames).toInt()
                val part = (at % frames).toFloat() / frames
                for (side in 0..1) samples[i * 2 + side] += between(whole, part, side) / 32768f * volume
            }
        }
        drop(used)
        least = minOf(least, count)
        if (++blocks == WATCHED) adjust(frames)
    }

    private fun adjust(frames: Int) {
        val little = maxOf(1, frames / 480)
        extra = when {
            least > frames * TOO_MUCH -> {
                drop(least - frames * (CUSHION - 1))
                0
            }
            least > frames * 4 -> little * 4
            least > frames * 2 || extra > 0 && least > frames * 3 / 2 -> little
            least < frames / 2 || extra < 0 && least < frames -> -little
            else -> 0
        }
        least = Int.MAX_VALUE
        blocks = 0
    }

    private fun sample(frame: Int, side: Int) = waiting[(from + frame + size) % size * 2 + side].toFloat()

    /** A smooth curve through the four samples around a place. */
    private fun between(frame: Int, part: Float, side: Int): Float {
        val a = sample(frame - 1, side)
        val b = sample(frame, side)
        val c = sample(frame + 1, side)
        val d = sample(frame + 2, side)
        return b + part / 2 * (c - a + part * (2 * a - 5 * b + 4 * c - d + part * (3 * (b - c) + d - a)))
    }

    private fun drop(frames: Int) {
        from = (from + frames) % size
        count -= frames
    }

    private companion object {
        /** So many blocks of 20 ms wait before the first one is used. With two, there was a gap now and then. */
        const val CUSHION = 3

        /** With more than this, catching up would take too long. */
        const val TOO_MUCH = 12
        const val WATCHED = 50
    }
}

package com.seda.recorder.speech

import com.seda.recorder.files.Mp3Sink
import com.seda.recorder.files.Output
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs

/** A piece of a recording on its way to an online service, with its time in seconds. */
class Chunk(val file: File, val start: Float, val end: Float)

/** Cuts 16 kHz sound into small MP3 files in [folder], in pauses where it can. */
class OnlineChunks(private val folder: File, maxSeconds: Int) {
    val chunks = mutableListOf<Chunk>()
    private val pending = FloatArray(PhoneSpeech.RATE * maxSeconds)
    private var filled = 0
    private var before = 0L

    fun accept(samples: FloatArray, count: Int) {
        var taken = 0
        while (taken < count) {
            val part = minOf(count - taken, pending.size - filled)
            samples.copyInto(pending, filled, taken, taken + part)
            filled += part
            taken += part
            if (filled == pending.size) saveFirst(quietestCut(pending, PhoneSpeech.RATE))
        }
    }

    fun finish() = saveFirst(filled)

    private fun saveFirst(count: Int) {
        // Speech services make up words for silence and refuse very short files.
        val worthSending = count > PhoneSpeech.RATE / 3 && (0 until count).any { abs(pending[it]) > SILENCE }
        if (worthSending) {
            val file = File(folder, "part-%04d.mp3".format(chunks.size + 1))
            RandomAccessFile(file, "rw").use { raw ->
                val out = Output(raw.channel)
                Mp3Sink(out, PhoneSpeech.RATE, 1, 64).use { mp3 ->
                    for (start in 0 until count step PhoneSpeech.RATE) {
                        val end = minOf(start + PhoneSpeech.RATE, count)
                        mp3.write(pending.copyOfRange(start, end), end - start)
                    }
                    mp3.finish()
                }
                out.flush()
            }
            chunks += Chunk(file, before.toFloat() / PhoneSpeech.RATE, (before + count).toFloat() / PhoneSpeech.RATE)
        }
        pending.copyInto(pending, 0, count, filled)
        filled -= count
        before += count
    }

    private companion object {
        const val SILENCE = 0.0018f // about -55 dB
    }
}

/** The middle of the quietest moment in the last quarter of [samples], where a cut is least likely to split a word. */
internal fun quietestCut(samples: FloatArray, sampleRate: Int): Int {
    val window = sampleRate * 3 / 10
    var best = samples.size
    var lowest = Float.MAX_VALUE
    var start = samples.size * 3 / 4
    while (start + window <= samples.size) {
        var loudness = 0f
        for (i in start until start + window) loudness += abs(samples[i])
        if (loudness < lowest) {
            lowest = loudness
            best = start + window / 2
        }
        start += window / 3
    }
    return best
}

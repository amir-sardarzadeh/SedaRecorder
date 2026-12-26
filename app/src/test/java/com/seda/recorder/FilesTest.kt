package com.seda.recorder

import com.seda.recorder.files.FlacSink
import com.seda.recorder.files.Output
import com.seda.recorder.files.Sink
import com.seda.recorder.files.WavSink
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertTrue
import org.junit.Test

/** Writes the same sound as WAV and FLAC. tools/check-samples.sh compares them with ffmpeg. */
class FilesTest {
    private val folder = File(System.getProperty("samples")!!).apply { mkdirs() }

    private fun write(name: String, frames: Int, channels: Int, sound: (Int, Int) -> Float, open: (Output) -> Sink) {
        val file = File(folder, name).apply { delete() }
        RandomAccessFile(file, "rw").use { raw ->
            val sink = open(Output(raw.channel))
            var done = 0
            val random = Random(5)
            while (done < frames) {
                val n = minOf(random.nextInt(1, 3000), frames - done)
                sink.write(FloatArray(n * channels) { sound(done + it / channels, it % channels) }, n)
                done += n
                if (random.nextInt(20) == 0) sink.checkpoint()
            }
            sink.finish()
        }
    }

    @Test
    fun flacMatchesWav() {
        val random = Random(3)
        val noise = FloatArray(200_000) { random.nextFloat() * 2 - 1 }
        val sounds = mapOf<String, (Int, Int) -> Float>(
            "voice" to { i, c -> (0.3 * sin(2 * PI * 220 * i / 48000) + 0.1 * sin(2 * PI * 1330 * i / 48000 + c)).toFloat() + noise[i % 200_000] * 0.002f },
            "noise" to { i, c -> noise[(i * 2 + c) % 200_000] },
            "silence" to { _, _ -> 0f },
            "clipping" to { i, _ -> (3 * sin(2 * PI * 50 * i / 48000)).toFloat() },
            "clicks" to { i, c -> if (i % 5000 == 100 * c) 1f else if (i % 777 == 0) -1f else 0f },
        )
        for ((name, sound) in sounds) for (bits in listOf(16, 24)) for (channels in 1..2) for (rate in listOf(48000, 96000, 44100, 8000)) {
            if (rate != 48000 && name != "voice") continue
            val base = "$name-$bits-$channels-$rate"
            write("$base.wav", 60_001, channels, sound) { WavSink(it, rate, channels, bits) }
            write("$base.flac", 60_001, channels, sound) { FlacSink(it, rate, channels, bits) }
        }
        write("float-32-2-48000.wav", 60_001, 2, sounds["clipping"]!!) { WavSink(it, 48000, 2, 32) }
        val wav = File(folder, "voice-24-2-48000.wav").length()
        val flac = File(folder, "voice-24-2-48000.flac").length()
        println("FLAC is ${flac * 100 / wav}% of the WAV for a voice-like sound")
        assertTrue(flac < wav * 0.85)
    }

    @Test
    fun interruptedFilesStillPlay() {
        for ((name, open) in listOf<Pair<String, (Output) -> Sink>>("cut.wav" to { WavSink(it, 48000, 1, 16) }, "cut.flac" to { FlacSink(it, 48000, 1, 16) })) {
            val file = File(folder, name).apply { delete() }
            RandomAccessFile(file, "rw").use { raw ->
                val sink = open(Output(raw.channel))
                repeat(20) { b -> sink.write(FloatArray(4800) { (0.4 * sin(2 * PI * 440 * (it + b * 4800) / 48000)).toFloat() }, 4800) }
                sink.checkpoint() // and then the phone dies
            }
        }
    }
}

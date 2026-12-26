package com.seda.recorder

import com.seda.recorder.files.FlacReader
import com.seda.recorder.files.FlacSink
import com.seda.recorder.files.Output
import com.seda.recorder.files.SoundReceiver
import com.seda.recorder.files.WavReader
import com.seda.recorder.files.WavSink
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadersTest {
    private class Collected : SoundReceiver {
        var rate = 0
        var channels = 0
        var seconds = 0f
        var samples = FloatArray(1 shl 16)
        var size = 0

        override fun start(sampleRate: Int, channels: Int, seconds: Float) {
            rate = sampleRate
            this.channels = channels
            this.seconds = seconds
        }

        override suspend fun accept(samples: FloatArray, frames: Int) {
            val count = frames * channels
            while (size + count > this.samples.size) this.samples = this.samples.copyOf(this.samples.size * 2)
            samples.copyInto(this.samples, size, 0, count)
            size += count
        }

        fun all() = samples.copyOf(size)
    }

    private fun read(file: File, from: Float = 0f, to: Float = Float.MAX_VALUE): Collected = Collected().also { out ->
        RandomAccessFile(file, "r").use { raw ->
            runBlocking {
                if (file.extension == "wav") WavReader.open(raw.channel)!!.read(out, from, to) else FlacReader.open(raw.channel)!!.read(out, from, to)
            }
        }
    }

    private val folder = File(System.getProperty("samples")!!).apply { mkdirs() }

    private fun write(name: String, seconds: Int, bits: Int, channels: Int): Pair<File, File> {
        val random = Random(9)
        val sound = FloatArray(48000 * seconds * channels) {
            (0.4 * sin(2 * PI * (200 + it / 9000) * (it / channels) / 48000)).toFloat() + (random.nextFloat() - 0.5f) * if (it / 40000 % 3 == 0) 0.3f else 0.001f
        }
        val files = listOf("wav", "flac").map { File(folder, "read-$name.$it").apply { delete() } }
        for (file in files) RandomAccessFile(file, "rw").use { raw ->
            val out = Output(raw.channel)
            val sink = if (file.extension == "wav") WavSink(out, 48000, channels, bits) else FlacSink(out, 48000, channels, bits)
            sink.write(sound, sound.size / channels)
            sink.finish()
        }
        return files[0] to files[1]
    }

    @Test
    fun readsItsOwnFlacExactly() {
        for (bits in listOf(16, 24)) for (channels in 1..2) {
            val (wav, flac) = write("$bits-$channels", 5, bits, channels)
            val a = read(wav)
            val b = read(flac)
            assertEquals(48000 * 5 * channels, b.size)
            assertEquals(channels, b.channels)
            assertEquals(5f, b.seconds, 0.0001f)
            assertArrayEquals(a.all(), b.all(), 0f)
        }
    }

    @Test
    fun readsPartsExactly() {
        val (wav, flac) = write("parts", 60, 24, 2)
        for ((from, to) in listOf(0f to 0.5f, 0.3f to 1.7f, 12.345f to 12.4f, 31f to 44.44f, 59.9f to 99f, 58f to Float.MAX_VALUE)) {
            val a = read(wav, from, to)
            assertTrue(a.size > 0)
            assertArrayEquals("$from to $to", a.all(), read(flac, from, to).all(), 0f)
        }
    }

    @Test
    fun readsFlacFromOtherPrograms() {
        for (name in listOf("s16", "s24", "three")) {
            val wav = File("src/test/resources/flac/$name.wav")
            assertArrayEquals(name, read(wav).all(), read(File("src/test/resources/flac/$name.flac")).all(), 0f)
        }
    }

    @Test
    fun damageCostsOnlyTheDamagedPart() {
        val (wav, flac) = write("damaged", 10, 16, 1)
        val bytes = flac.readBytes()
        for (i in bytes.size / 2 until bytes.size / 2 + 40) bytes[i] = 0x55
        flac.writeBytes(bytes.copyOf(bytes.size - 700))
        val good = read(wav).size
        assertEquals(good.toFloat(), read(flac).size.toFloat(), 3 * 4096f)
        assertTrue(read(flac).size < good)
    }
}

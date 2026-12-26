package com.seda.recorder

import com.seda.recorder.files.Mp4Writer
import com.seda.recorder.files.Output
import com.seda.recorder.files.lengthsForStartCodes
import java.io.File
import java.io.RandomAccessFile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoTest {
    private val folder = File(System.getProperty("samples")!!).apply { mkdirs() }
    private fun resource(name: String) = javaClass.classLoader!!.getResourceAsStream(name)!!.use { it.readBytes() }

    @Test
    fun startCodesBecomeLengths() {
        val out = ByteArray(100)
        val size = lengthsForStartCodes(byteArrayOf(0, 0, 0, 1, 9, 16, 0, 0, 1, 6, 5, 0, 0, 0, 1, 101, 0, 0, 3, 1, -1), 21, out)
        assertArrayEquals(byteArrayOf(0, 0, 0, 2, 9, 16, 0, 0, 0, 2, 6, 5, 0, 0, 0, 6, 101, 0, 0, 3, 1, -1), out.copyOf(size))
    }

    /** Pictures of 0.1 s, with a gap of a second after the first ten, as when nothing moves on the screen. */
    private fun write(file: File, notes: File, finish: Boolean) {
        val video = resource("tiny.h264")
        val sound = resource("tiny.aac")
        file.delete()
        RandomAccessFile(file, "rw").use { open ->
            val writer = Mp4Writer(Output(open.channel), notes)
            // Every picture starts with a unit of type 9.
            val starts = (0 until video.size - 5).filter { video[it].toInt() == 0 && video[it + 1].toInt() == 0 && video[it + 2].toInt() == 0 && video[it + 3].toInt() == 1 && video[it + 4].toInt() and 31 == 9 } + video.size
            fun unit(type: Int): ByteArray {
                val at = (0 until video.size - 4).first { video[it].toInt() == 0 && video[it + 1].toInt() == 0 && video[it + 2].toInt() == 1 && video[it + 3].toInt() and 31 == type } + 3
                val end = (at until video.size - 2).first { video[it].toInt() == 0 && video[it + 1].toInt() == 0 && video[it + 2].toInt() in 0..1 }
                return video.copyOfRange(at, end)
            }
            writer.startSound(48000, 2, byteArrayOf(0x11, 0x90.toByte()))
            writer.startVideo(128, 96, unit(7), unit(8))
            var at = 0
            var picture = 0
            var packets = 0
            while (at + 7 <= sound.size) {
                val size = ((sound[at + 3].toInt() and 3) shl 11) or ((sound[at + 4].toInt() and 255) shl 3) or ((sound[at + 5].toInt() and 255) shr 5)
                writer.sound(sound.copyOfRange(at + 7, at + size), size - 7)
                at += size
                packets++
                while (picture < starts.size - 1 && time(picture) <= packets * 1024 / 48000.0) {
                    val bytes = video.copyOfRange(starts[picture], starts[picture + 1])
                    writer.picture(bytes, bytes.size, (time(picture) * 1e6).toLong(), picture % 10 == 0)
                    picture++
                }
            }
            writer.checkpoint()
            if (finish) writer.finish()
            writer.close()
        }
    }

    private fun time(picture: Int) = picture * 0.05 + if (picture >= 10) 0.8 else 0.0

    @Test
    fun videoIsComplete() {
        write(File(folder, "video.mp4"), File(folder, "video.notes"), true)
        assertTrue(File(folder, "video.mp4").length() > 10_000)
    }

    @Test
    fun cutOffVideoIsRepaired() {
        val whole = File(folder, "video-whole.mp4")
        val broken = File(folder, "video-repaired.mp4")
        val notes = File(folder, "video-repaired.notes")
        write(whole, File(folder, "video-whole.notes"), true)
        write(broken, notes, false)
        RandomAccessFile(broken, "rw").use {
            // What was written after the last note is dropped.
            it.seek(it.length())
            it.write(ByteArray(777) { 7 })
            assertEquals(2f, Mp4Writer.repair(it.channel, notes), 0.1f)
        }
        assertArrayEquals(whole.readBytes(), broken.readBytes())
        // A second attempt, after the first failed at the very end, changes nothing.
        RandomAccessFile(broken, "rw").use { Mp4Writer.repair(it.channel, notes) }
        assertArrayEquals(whole.readBytes(), broken.readBytes())
    }
}

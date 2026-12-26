package com.seda.recorder.files

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Writes H.264 video and AAC sound into an MP4 file. An MP4 file can't be played without the table of
 * contents at its end. Android's own writer keeps that in memory, so if the app is killed everything is
 * lost. This one also notes each piece in [notes], from which [repair] can finish the file later.
 */
class Mp4Writer(private val out: Output, private val notes: File) : Closeable {
    private val contents = Contents()
    private val log = DataOutputStream(BufferedOutputStream(FileOutputStream(notes)))
    private var sample = ByteArray(1 shl 16)

    init {
        out.write(START)
    }

    /** [sps] and [pps] describe the video to the decoder. They come without their start codes. */
    fun startVideo(width: Int, height: Int, sps: ByteArray, pps: ByteArray) {
        log.writeByte(VIDEO)
        log.writeInt(width)
        log.writeInt(height)
        for (part in listOf(sps, pps)) {
            log.writeInt(part.size)
            log.write(part)
        }
        contents.video = Video(width, height, sps, pps)
    }

    fun startSound(sampleRate: Int, channels: Int, config: ByteArray) {
        log.writeByte(SOUND)
        log.writeInt(sampleRate)
        log.writeInt(channels)
        log.writeInt(config.size)
        log.write(config)
        contents.sound = Sound(sampleRate, channels, config)
    }

    /** Adds a picture as Android's encoder gives it. Times have to rise. */
    fun picture(bytes: ByteArray, count: Int, timeUs: Long, key: Boolean) {
        if (sample.size < count * 2 + 16) sample = ByteArray(count * 2 + 16)
        val size = lengthsForStartCodes(bytes, count, sample)
        if (size == 0) return
        log.writeByte(if (key) KEY_PICTURE else PICTURE)
        log.writeInt(size)
        log.writeLong(timeUs)
        contents.pictures.add(out.size, size, timeUs, key)
        out.write(sample, size)
    }

    fun sound(bytes: ByteArray, count: Int) {
        log.writeByte(PIECE)
        log.writeInt(count)
        contents.pieces.add(out.size, count, 0, true)
        out.write(bytes, count)
    }

    fun checkpoint() {
        // In this order, so that nothing is noted that isn't there.
        out.flush()
        log.flush()
    }

    fun finish() {
        val end = out.size
        out.write(contents.toBytes())
        out.flush()
        val (position, header) = mediaHeader(end)
        out.patch(position, header)
    }

    override fun close() {
        log.close()
    }

    companion object {
        private const val VIDEO = 1
        private const val SOUND = 2
        private const val PICTURE = 3
        private const val KEY_PICTURE = 4
        private const val PIECE = 5

        /** The kind of file, and the start of the media, whose size isn't known yet. The empty box makes room for a longer size. */
        private val START = bytes {
            box("ftyp") { text("isom"); int(0x200); text("isom"); text("iso2"); text("avc1"); text("mp41") }
            box("free") {}
            int(0)
            text("mdat")
        }
        private val MEDIA = START.size - 8L

        private fun mediaHeader(end: Long): Pair<Long, ByteArray> = if (end - MEDIA < 0xFFFFFFFFL) {
            MEDIA to bytes { int((end - MEDIA).toInt()) }
        } else {
            MEDIA - 8 to bytes { int(1); text("mdat"); long(end - MEDIA + 8) }
        }

        /** Finishes a file that was cut off. Returns its length in seconds, or 0 if there is nothing to save. */
        fun repair(channel: FileChannel, notes: File): Float {
            val contents = Contents()
            var end = START.size.toLong()
            DataInputStream(BufferedInputStream(notes.inputStream())).use { log ->
                fun block() = ByteArray(log.readInt().also { if (it !in 0..1000) throw EOFException() }).also(log::readFully)
                try {
                    while (true) when (val kind = log.readByte().toInt()) {
                        VIDEO -> contents.video = Video(log.readInt(), log.readInt(), block(), block())
                        SOUND -> contents.sound = Sound(log.readInt(), log.readInt(), block())
                        else -> {
                            val size = log.readInt()
                            val time = if (kind == PIECE) 0 else log.readLong()
                            if (size <= 0 || end + size > channel.size()) break
                            if (kind == PIECE) contents.pieces.add(end, size, 0, true) else contents.pictures.add(end, size, time, kind == KEY_PICTURE)
                            end += size
                        }
                    }
                } catch (e: EOFException) {
                    // The end of the notes.
                }
            }
            if (contents.seconds == 0f) return 0f
            channel.truncate(end)
            channel.write(ByteBuffer.wrap(contents.toBytes()), end)
            val (position, header) = mediaHeader(end)
            channel.write(ByteBuffer.wrap(header), position)
            return contents.seconds
        }
    }
}

/** Replaces the start codes between the units of an H.264 picture with their lengths, as MP4 wants it. Returns the new size. */
internal fun lengthsForStartCodes(bytes: ByteArray, count: Int, into: ByteArray): Int {
    var size = 0
    var start = -1
    fun unit(end: Int) {
        val length = end - start
        for (shift in 24 downTo 0 step 8) into[size++] = (length shr shift).toByte()
        bytes.copyInto(into, size, start, end)
        size += length
    }
    var i = 0
    while (i + 2 < count) {
        if (bytes[i + 2] > 1) {
            i += 3
        } else if (bytes[i].toInt() == 0 && bytes[i + 1].toInt() == 0 && bytes[i + 2].toInt() == 1) {
            if (start >= 0) unit(if (i > start && bytes[i - 1].toInt() == 0) i - 1 else i)
            start = i + 3
            i += 3
        } else {
            i++
        }
    }
    if (start in 0 until count) unit(count)
    return size
}

private class Video(val width: Int, val height: Int, val sps: ByteArray, val pps: ByteArray)
private class Sound(val sampleRate: Int, val channels: Int, val config: ByteArray)

/** Where the pieces of one track are. Plain arrays, because a long recording has a million of them. */
private class Samples {
    var count = 0
        private set
    var offsets = LongArray(1024)
        private set
    var sizes = IntArray(1024)
        private set
    var times = LongArray(1024)
        private set
    val keys = mutableListOf<Int>()

    fun add(offset: Long, size: Int, time: Long, key: Boolean) {
        if (count == sizes.size) {
            offsets = offsets.copyOf(count * 2)
            sizes = sizes.copyOf(count * 2)
            times = times.copyOf(count * 2)
        }
        offsets[count] = offset
        sizes[count] = size
        times[count] = time
        count++
        if (key) keys += count
    }
}

/** The table of contents (the "moov" box, ISO 14496-12). */
private class Contents {
    var video: Video? = null
    var sound: Sound? = null
    val pictures = Samples()
    val pieces = Samples()

    private val soundSeconds get() = sound?.let { pieces.count * AAC_FRAME / it.sampleRate.toDouble() } ?: 0.0
    private val videoSeconds get() = if (pictures.count == 0) 0.0 else maxOf(pictures.times[pictures.count - 1] / 1e6 + 1.0 / 30, soundSeconds)
    val seconds get() = maxOf(soundSeconds, videoSeconds).toFloat()

    fun toBytes(): ByteArray = bytes {
        box("moov") {
            box("mvhd") {
                int(0); int(0); int(0); int(1000); int((seconds * 1000).toInt())
                int(0x10000); short(0x100); short(0); long(0)
                matrix()
                repeat(6) { int(0) }
                int(3)
            }
            video?.takeIf { pictures.count > 0 }?.let { video ->
                track(1, videoSeconds, VIDEO_SCALE, video.width, video.height, "vide", { box("vmhd") { int(1); long(0) } }) {
                    box("stsd") {
                        int(0); int(1)
                        box("avc1") {
                            int(0); short(0); short(1); repeat(4) { int(0) }
                            short(video.width); short(video.height)
                            int(0x480000); int(0x480000); int(0); short(1)
                            zeros(32); short(24); short(-1)
                            box("avcC") {
                                byte(1); byte(video.sps[1].toInt()); byte(video.sps[2].toInt()); byte(video.sps[3].toInt())
                                byte(0xFF); byte(0xE1); short(video.sps.size); write(video.sps)
                                byte(1); short(video.pps.size); write(video.pps)
                                // The better profiles also want the kind of colours: 8 bit, 4:2:0.
                                if (video.sps[1].toInt() and 255 >= 100) { byte(0xFD); byte(0xF8); byte(0xF8); byte(0) }
                            }
                        }
                    }
                    times(pictures, videoSeconds)
                    box("stss") { int(0); int(pictures.keys.size); pictures.keys.forEach { int(it) } }
                    places(pictures)
                }
            }
            sound?.takeIf { pieces.count > 0 }?.let { sound ->
                track(2, soundSeconds, sound.sampleRate, 0, 0, "soun", { box("smhd") { int(0); int(0) } }) {
                    box("stsd") {
                        int(0); int(1)
                        box("mp4a") {
                            int(0); short(0); short(1); long(0)
                            short(sound.channels); short(16); int(0); int(sound.sampleRate shl 16)
                            box("esds") {
                                val config = sound.config
                                int(0)
                                byte(3); byte(23 + config.size); short(2); byte(0)
                                byte(4); byte(15 + config.size); byte(0x40); byte(0x15); byte(0); short(0); int(0); int(0)
                                byte(5); byte(config.size); write(config)
                                byte(6); byte(1); byte(2)
                            }
                        }
                    }
                    box("stts") { int(0); int(1); int(pieces.count); int(AAC_FRAME) }
                    places(pieces)
                }
            }
        }
    }

    private fun Boxes.track(
        id: Int, seconds: Double, scale: Int, width: Int, height: Int, kind: String, header: Boxes.() -> Unit, table: Boxes.() -> Unit,
    ) = box("trak") {
        box("tkhd") {
            int(3); int(0); int(0); int(id); int(0); int((seconds * 1000).toInt()); long(0)
            short(0); short(if (kind == "soun") 1 else 0); short(if (kind == "soun") 0x100 else 0); short(0)
            matrix()
            int(width shl 16); int(height shl 16)
        }
        box("mdia") {
            // Version 1, because at this precision the length of a day doesn't fit into 32 bits.
            box("mdhd") { int(1 shl 24); long(0); long(0); int(scale); long((seconds * scale).toLong()); short(0x55C4); short(0) }
            box("hdlr") { int(0); int(0); text(kind); zeros(12); text("Seda"); byte(0) }
            box("minf") {
                header()
                box("dinf") { box("dref") { int(0); int(1); box("url ") { int(1) } } }
                box("stbl", table)
            }
        }
    }

    /** How long each picture stays, with equal ones in a row written as one entry. */
    private fun Boxes.times(samples: Samples, seconds: Double) = box("stts") {
        fun tick(index: Int) = if (index < samples.count) samples.times[index] * VIDEO_SCALE / 1_000_000 else (seconds * VIDEO_SCALE).toLong()
        val runs = ArrayList<IntArray>()
        for (i in 0 until samples.count) {
            // The first picture is shown from the very start.
            val length = (tick(i + 1) - if (i == 0) 0 else tick(i)).toInt().coerceAtLeast(1)
            if (runs.isNotEmpty() && runs.last()[1] == length) runs.last()[0]++ else runs += intArrayOf(1, length)
        }
        int(0); int(runs.size)
        for ((count, length) in runs) { int(count); int(length) }
    }

    private fun Boxes.places(samples: Samples) {
        box("stsc") { int(0); int(1); int(1); int(1); int(1) }
        box("stsz") { int(0); int(0); int(samples.count); for (i in 0 until samples.count) int(samples.sizes[i]) }
        if (samples.offsets[samples.count - 1] < 0xFFFFFFFFL) {
            box("stco") { int(0); int(samples.count); for (i in 0 until samples.count) int(samples.offsets[i].toInt()) }
        } else {
            box("co64") { int(0); int(samples.count); for (i in 0 until samples.count) long(samples.offsets[i]) }
        }
    }

    private companion object {
        const val VIDEO_SCALE = 90_000
        const val AAC_FRAME = 1024
    }
}

/** Builds the nested boxes MP4 files are made of: each starts with its size and its name. */
private class Boxes(private val buffer: ByteArrayOutputStream = ByteArrayOutputStream()) {
    fun byte(value: Int) = buffer.write(value)
    fun short(value: Int) { byte(value shr 8); byte(value) }
    fun int(value: Int) { short(value shr 16); short(value) }
    fun long(value: Long) { int((value shr 32).toInt()); int(value.toInt()) }
    fun text(value: String) = write(value.toByteArray(Charsets.ISO_8859_1))
    fun write(value: ByteArray) = buffer.write(value, 0, value.size)
    fun zeros(count: Int) = repeat(count) { byte(0) }
    fun matrix() = intArrayOf(0x10000, 0, 0, 0, 0x10000, 0, 0, 0, 0x40000000).forEach(::int)

    fun box(name: String, content: Boxes.() -> Unit) {
        val inside = Boxes().apply(content)
        int(inside.buffer.size() + 8)
        text(name)
        inside.buffer.writeTo(buffer)
    }

    fun toBytes(): ByteArray = buffer.toByteArray()
}

private fun bytes(content: Boxes.() -> Unit) = Boxes().apply(content).toBytes()

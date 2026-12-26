package com.seda.recorder.library

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import com.seda.recorder.files.CodecEncoder
import com.seda.recorder.files.FileFormat
import com.seda.recorder.files.RecordingFile
import com.seda.recorder.files.Shelf
import com.seda.recorder.files.Storage
import com.seda.recorder.files.VideoFile
import com.seda.recorder.files.safeName
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer

/**
 * The pictures for a new video, taken over from old ones without encoding them again. That is fast and
 * loses nothing, but a video can only begin at a complete picture. In screen recordings there is one
 * every second, so [parts] may begin up to a second away from what was asked for.
 */
internal class Pictures(context: Context, wanted: List<Part>) : Closeable {
    private val reels = mutableListOf<Reel>()
    val parts: List<Part>
    val format: MediaFormat

    init {
        try {
            parts = wanted.mapIndexed { index, part -> Reel(context, part, keepBefore = index == 0).also { reels += it }.part }
        } catch (e: Exception) {
            close()
            throw e
        }
        format = reels.first().format
    }

    private class Reel(context: Context, wanted: Part, keepBefore: Boolean) {
        val extractor = MediaExtractor()
        val format: MediaFormat
        val part: Part

        init {
            extractor.setDataSource(context, wanted.uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/")
            } ?: throw IOException("No pictures in ${wanted.uri}")
            extractor.selectTrack(track)
            format = extractor.getTrackFormat(track)
            val from = (wanted.from * 1e6).toLong()
            var start = from
            if (from > 0) {
                // After something was cut out, nothing of it may remain. So there, the next complete picture is right.
                val mode = if (keepBefore) MediaExtractor.SEEK_TO_PREVIOUS_SYNC else MediaExtractor.SEEK_TO_NEXT_SYNC
                extractor.seekTo(from, mode)
                val found = extractor.sampleTime
                if (found >= 0 && kotlin.math.abs(found - from) < 1_200_000 && found < wanted.to * 1e6) start = found
                // Too far away. Then the pictures before the start rush past in a moment.
                else extractor.seekTo(from, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            }
            part = wanted.copy(from = start / 1e6f)
        }
    }

    private var reel = 0
    private var reelStart = 0L
    private var rushed = 0
    private val buffer: ByteBuffer by lazy {
        val size = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 0
        ByteBuffer.allocateDirect(maxOf(size, 4_000_000))
    }
    private val info = MediaCodec.BufferInfo()

    /** Hands over all pictures up to [untilUs] in the new video. */
    fun copy(untilUs: Long, write: (ByteBuffer, MediaCodec.BufferInfo) -> Unit) {
        while (reel < reels.size) {
            val current = reels[reel]
            val from = (current.part.from * 1e6).toLong()
            val to = (current.part.to * 1e6).toLong()
            val time = current.extractor.sampleTime
            if (time < 0 || time >= to) {
                reelStart += to - from
                rushed = 0
                reel++
                continue
            }
            val at = reelStart + if (time < from) rushed++ * RUSH_US else maxOf(time - from, rushed * RUSH_US)
            if (at > untilUs) return
            buffer.clear()
            val size = current.extractor.readSampleData(buffer, 0)
            val key = current.extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
            info.set(0, size, at, if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
            write(buffer, info)
            current.extractor.advance()
        }
    }

    override fun close() = reels.forEach { it.extractor.release() }

    private companion object {
        const val RUSH_US = 200L
    }
}

/** A video put together from [pictures] and newly encoded sound. */
internal class EditedVideo(private val context: Context, name: String, private val format: FileFormat, private val pictures: Pictures) : RecordingFile {
    override val uri: Uri = Storage.create(context, Shelf.VIDEO, "${safeName(name)}.${VideoFile.EXTENSION}", VideoFile.MIME_TYPE)
    override val bytes get() = 0L
    private val descriptor = context.contentResolver.openFileDescriptor(uri, "rw") ?: throw IOException("Cannot open $uri")
    private val muxer = MediaMuxer(descriptor.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private val encoder = CodecEncoder(MediaFormat.MIMETYPE_AUDIO_AAC, format.sampleRate, format.channels, format.kbps, ::begin, ::sound)
    private val info = MediaCodec.BufferInfo()
    private var soundTrack = -1
    private var pictureTrack = -1
    private var packets = 0L
    private var frames = 0L

    /** AAC sound comes out late. Leaving out as much at the start brings it back in line with the pictures. */
    private var skip = VideoFile.SOUND_DELAY

    override fun write(samples: FloatArray, frames: Int) {
        val skipped = minOf(skip, frames)
        skip -= skipped
        if (skipped < frames) encoder.write(if (skipped == 0) samples else samples.copyOfRange(skipped * format.channels, frames * format.channels), frames - skipped)
        this.frames += frames
        if (pictureTrack >= 0) pictures.copy(this.frames * 1_000_000 / format.sampleRate, ::picture)
    }

    private fun begin(config: ByteArray) {
        if (pictureTrack >= 0) return
        val sound = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, format.sampleRate, format.channels)
        sound.setByteBuffer("csd-0", ByteBuffer.wrap(config))
        if (pictures.format.containsKey(MediaFormat.KEY_ROTATION)) muxer.setOrientationHint(pictures.format.getInteger(MediaFormat.KEY_ROTATION))
        soundTrack = muxer.addTrack(sound)
        pictureTrack = muxer.addTrack(pictures.format)
        muxer.start()
    }

    private fun sound(bytes: ByteArray, count: Int) {
        info.set(0, count, packets++ * 1024 * 1_000_000 / format.sampleRate, MediaCodec.BUFFER_FLAG_KEY_FRAME)
        muxer.writeSampleData(soundTrack, ByteBuffer.wrap(bytes, 0, count), info)
    }

    private fun picture(bytes: ByteBuffer, info: MediaCodec.BufferInfo) = muxer.writeSampleData(pictureTrack, bytes, info)

    override fun checkpoint() = Unit

    override fun finish(name: String): Long {
        encoder.finish()
        if (pictureTrack < 0) throw IOException("Nothing to write")
        pictures.copy(Long.MAX_VALUE, ::picture)
        muxer.stop()
        close()
        return Storage.publish(context, uri, name)
    }

    override fun rescue(): Long? = null

    override fun discard() {
        close()
        Storage.delete(context, uri)
    }

    private var closed = false

    override fun close() {
        if (closed) return
        closed = true
        encoder.close()
        try {
            muxer.release()
        } catch (e: IllegalStateException) {
            // Without any pictures it can't be finished, and it is going to be deleted.
        }
        descriptor.close()
    }
}

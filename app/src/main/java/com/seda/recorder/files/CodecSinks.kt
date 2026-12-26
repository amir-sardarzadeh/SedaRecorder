package com.seda.recorder.files

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Opus in an Ogg file, the format voice messages use. Android has to have the encoder. */
class OpusSink(private val out: Output, private val sampleRate: Int, private val channels: Int, kbps: Int) : Sink {
    private var writer: OggWriter? = null
    private var frames = 0L
    private val encoder = CodecEncoder(MediaFormat.MIMETYPE_AUDIO_OPUS, sampleRate, channels, kbps, ::configure, ::packet)

    override fun write(samples: FloatArray, frames: Int) {
        encoder.write(samples, frames)
        this.frames += frames
    }

    override fun checkpoint() {
        writer?.flush()
    }

    override fun finish() {
        encoder.finish()
        writer?.finish(frames * 48000 / sampleRate)
        out.flush()
    }

    override fun close() = encoder.close()

    private fun configure(bytes: ByteArray) {
        if (writer != null) return
        // Depending on the Android version, the header stands alone or inside a larger block.
        val start = String(bytes, Charsets.ISO_8859_1).indexOf("OpusHead")
        val preSkip = if (start >= 0 && bytes.size >= start + 12) {
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getShort(start + 10).toInt()
        } else {
            DEFAULT_PRE_SKIP
        }
        writer = OggWriter(out, channels, sampleRate, preSkip)
    }

    private fun packet(bytes: ByteArray, count: Int) {
        val writer = writer ?: OggWriter(out, channels, sampleRate, DEFAULT_PRE_SKIP).also { writer = it }
        writer.packet(bytes, count, opusSamples(bytes, count))
    }

    private companion object {
        const val DEFAULT_PRE_SKIP = 312
    }
}

/** How much sound an Opus packet holds, in samples at 48 kHz, read from its first bytes (RFC 6716, 3.1). */
internal fun opusSamples(packet: ByteArray, count: Int): Int {
    if (count < 1) return 0
    val first = packet[0].toInt() and 255
    val setup = first shr 3
    val one = when {
        setup < 12 -> intArrayOf(480, 960, 1920, 2880)[setup and 3]
        setup < 16 -> intArrayOf(480, 960)[setup and 1]
        else -> 120 shl (setup and 3)
    }
    val number = when (first and 3) {
        0 -> 1
        3 -> if (count > 1) packet[1].toInt() and 63 else 0
        else -> 2
    }
    return one * number
}

/**
 * AAC. While recording it is a plain stream (ADTS), because an M4A file can't be read until it is
 * complete. [aacToM4a] puts it into its final form.
 */
class AacSink(private val out: Output, private val sampleRate: Int, private val channels: Int, kbps: Int) : Sink {
    private val encoder = CodecEncoder(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels, kbps, {}, ::packet)
    private val header = ByteArray(7)

    override fun write(samples: FloatArray, frames: Int) = encoder.write(samples, frames)

    override fun checkpoint() = out.flush()

    override fun finish() {
        encoder.finish()
        out.flush()
    }

    override fun close() = encoder.close()

    private fun packet(bytes: ByteArray, count: Int) {
        val size = count + 7
        val rate = AAC_RATES.indexOf(sampleRate)
        header[0] = 0xFF.toByte()
        header[1] = 0xF1.toByte()
        header[2] = ((1 shl 6) or (rate shl 2) or (channels shr 2)).toByte()
        header[3] = (((channels and 3) shl 6) or (size shr 11)).toByte()
        header[4] = (size shr 3).toByte()
        header[5] = (((size and 7) shl 5) or 0x1F).toByte()
        header[6] = 0xFC.toByte()
        out.write(header)
        out.write(bytes, count)
    }
}

private val AAC_RATES = listOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000)

/** Copies the sound from [source] into an M4A file without changing it. An incomplete last piece is left out. */
fun aacToM4a(source: File, target: FileDescriptor) {
    DataInputStream(BufferedInputStream(source.inputStream(), 1 shl 16)).use { input ->
        val muxer = MediaMuxer(target, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val header = ByteArray(7)
            val info = MediaCodec.BufferInfo()
            var track = -1
            var step = 0.0
            var index = 0L
            while (true) {
                val data = try {
                    input.readFully(header)
                    val size = ((header[3].toInt() and 3) shl 11) or ((header[4].toInt() and 255) shl 3) or ((header[5].toInt() and 255) shr 5)
                    if (header[0] != 0xFF.toByte() || size < 8) break
                    ByteArray(size - 7).also(input::readFully)
                } catch (e: EOFException) {
                    break
                }
                if (track < 0) {
                    val rate = (header[2].toInt() shr 2) and 15
                    val channels = ((header[2].toInt() and 1) shl 2) or ((header[3].toInt() shr 6) and 3)
                    val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, AAC_RATES[rate], channels)
                    val setup = (2 shl 11) or (rate shl 7) or (channels shl 3)
                    format.setByteBuffer("csd-0", ByteBuffer.wrap(byteArrayOf((setup shr 8).toByte(), setup.toByte())))
                    step = 1024 * 1e6 / AAC_RATES[rate]
                    track = muxer.addTrack(format)
                    muxer.start()
                }
                info.set(0, data.size, (index++ * step).toLong(), MediaCodec.BUFFER_FLAG_KEY_FRAME)
                muxer.writeSampleData(track, ByteBuffer.wrap(data), info)
            }
            if (track >= 0) muxer.stop()
        } finally {
            muxer.release()
        }
    }
}

/** Runs one of Android's own sound encoders. */
internal class CodecEncoder(
    mimeType: String,
    private val sampleRate: Int,
    private val channels: Int,
    kbps: Int,
    private val onSetup: (ByteArray) -> Unit,
    private val onPacket: (ByteArray, Int) -> Unit,
) {
    private val codec = MediaCodec.createEncoderByType(mimeType)
    private val info = MediaCodec.BufferInfo()
    private var packet = ByteArray(4096)
    private var frames = 0L

    init {
        try {
            val format = MediaFormat.createAudioFormat(mimeType, sampleRate, channels)
            format.setInteger(MediaFormat.KEY_BIT_RATE, kbps * 1000)
            if (mimeType == MediaFormat.MIMETYPE_AUDIO_AAC) {
                format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            }
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
        } catch (e: Exception) {
            codec.release()
            throw e
        }
    }

    fun write(samples: FloatArray, count: Int) {
        var done = 0
        while (done < count) {
            val index = codec.dequeueInputBuffer(WAIT_US)
            if (index >= 0) {
                val buffer = codec.getInputBuffer(index)!!.order(ByteOrder.nativeOrder())
                val part = minOf(count - done, buffer.capacity() / (2 * channels))
                buffer.clear()
                for (i in done * channels until (done + part) * channels) buffer.putShort(toInt(samples[i], 16).toShort())
                codec.queueInputBuffer(index, 0, part * channels * 2, time(), 0)
                frames += part
                done += part
            }
            drain(false)
        }
    }

    fun finish() {
        while (true) {
            val index = codec.dequeueInputBuffer(WAIT_US)
            if (index >= 0) {
                codec.queueInputBuffer(index, 0, 0, time(), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                break
            }
            drain(false)
        }
        drain(true)
    }

    fun close() = codec.release()

    private fun time() = frames * 1_000_000 / sampleRate

    private fun drain(untilEnd: Boolean) {
        while (true) {
            val index = codec.dequeueOutputBuffer(info, if (untilEnd) WAIT_US else 0)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                codec.outputFormat.getByteBuffer("csd-0")?.let { setup ->
                    onSetup(ByteArray(setup.remaining()).also { setup.duplicate().get(it) })
                }
                continue
            }
            if (index < 0) {
                if (untilEnd) continue else return
            }
            if (info.size > 0) {
                if (packet.size < info.size) packet = ByteArray(info.size)
                val buffer = codec.getOutputBuffer(index)!!
                buffer.position(info.offset)
                buffer.get(packet, 0, info.size)
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) onSetup(packet.copyOf(info.size)) else onPacket(packet, info.size)
            }
            codec.releaseOutputBuffer(index, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
        }
    }

    private companion object {
        const val WAIT_US = 10_000L
    }
}

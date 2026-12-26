package com.seda.recorder.files

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.EOFException
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** The sound of a file, piece by piece. */
interface SoundReceiver {
    fun start(sampleRate: Int, channels: Int, seconds: Float)

    /** Samples are interleaved. The array is reused for the next piece. */
    suspend fun accept(samples: FloatArray, frames: Int)
}

/** Decodes [uri] from [from] seconds up to [to]. More than two channels are reduced to the first two. */
suspend fun decode(context: Context, uri: Uri, receiver: SoundReceiver, from: Float = 0f, to: Float = Float.MAX_VALUE) {
    val file = context.contentResolver.openFileDescriptor(uri, "r") ?: throw IOException("Cannot open $uri")
    file.use {
        val channel = FileInputStream(it.fileDescriptor).channel
        WavReader.open(channel)?.let { wav -> return wav.read(receiver, from, to) }
        FlacReader.open(channel)?.let { flac -> return flac.read(receiver, from, to) }
    }
    decodeWithAndroid(context, uri, receiver, from, to)
}

/** Reads WAV files directly, because Android may cut 24-bit sound down to 16 bits. */
internal class WavReader private constructor(
    private val channel: FileChannel, private val start: Long, private val frames: Long,
    private val sampleRate: Int, private val channels: Int, private val bits: Int, private val float: Boolean,
) {
    suspend fun read(receiver: SoundReceiver, from: Float, to: Float) {
        val first = (from.toDouble() * sampleRate).toLong().coerceIn(0, frames)
        val last = (to.toDouble() * sampleRate).toLong().coerceIn(first, frames)
        val kept = minOf(channels, 2)
        receiver.start(sampleRate, kept, frames.toFloat() / sampleRate)
        val frameSize = channels * bits / 8
        val bytes = ByteBuffer.allocate(BLOCK * frameSize).order(ByteOrder.LITTLE_ENDIAN)
        val samples = FloatArray(BLOCK * kept)
        var at = first
        while (at < last) {
            currentCoroutineContext().ensureActive()
            bytes.clear()
            bytes.limit((minOf(BLOCK.toLong(), last - at) * frameSize).toInt())
            var position = start + at * frameSize
            while (bytes.hasRemaining()) {
                val read = channel.read(bytes, position)
                if (read < 0) break
                position += read
            }
            val count = bytes.position() / frameSize
            if (count == 0) break
            for (i in 0 until count) for (c in 0 until kept) {
                val offset = i * frameSize + c * bits / 8
                samples[i * kept + c] = when {
                    float -> bytes.getFloat(offset)
                    bits == 16 -> bytes.getShort(offset) / 32768f
                    bits == 24 -> ((bytes.getShort(offset).toInt() and 0xFFFF) or (bytes.get(offset + 2).toInt() shl 16)) / 8388608f
                    bits == 8 -> ((bytes.get(offset).toInt() and 255) - 128) / 128f
                    else -> bytes.getInt(offset) / 2147483648f
                }
            }
            receiver.accept(samples, count)
            at += count
        }
    }

    companion object {
        private const val BLOCK = 4096

        fun open(channel: FileChannel): WavReader? {
            fun bytes(position: Long, count: Int): ByteBuffer {
                val b = ByteBuffer.allocate(count).order(ByteOrder.LITTLE_ENDIAN)
                while (b.hasRemaining()) if (channel.read(b, position + b.position()) < 0) throw EOFException()
                b.flip()
                return b
            }
            try {
                val head = bytes(0, 12)
                val kind = head.getInt(0)
                if (kind != RIFF && kind != RF64 || head.getInt(8) != WAVE) return null
                var position = 12L
                var format: ByteBuffer? = null
                var large = 0L
                while (true) {
                    val chunk = bytes(position, 8)
                    val size = chunk.getInt(4).toLong() and 0xFFFFFFFFL
                    when (chunk.getInt(0)) {
                        DS64 -> large = bytes(position + 16, 8).getLong(0)
                        FMT -> format = bytes(position + 8, minOf(size, 40).toInt())
                        DATA -> {
                            val f = format ?: return null
                            val tag = (if (f.getShort(0) == EXTENDED && f.capacity() >= 26) f.getShort(24) else f.getShort(0)).toInt()
                            val channels = f.getShort(2).toInt()
                            val bits = f.getShort(14).toInt()
                            if (channels < 1 || tag !in listOf(1, 3) || bits !in listOf(8, 16, 24, 32) || (tag == 3 && bits != 32)) return null
                            val there = channel.size() - position - 8
                            val length = minOf(if (size == 0xFFFFFFFFL) large else size, there)
                            return WavReader(channel, position + 8, length / (channels * bits / 8), f.getInt(4), channels, bits, tag == 3)
                        }
                    }
                    position += 8 + size + size % 2
                }
            } catch (e: EOFException) {
                return null
            }
        }

        private fun code(text: String) = ByteBuffer.wrap(text.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).getInt()
        private val RIFF = code("RIFF")
        private val RF64 = code("RF64")
        private val WAVE = code("WAVE")
        private val DS64 = code("ds64")
        private val FMT = code("fmt ")
        private val DATA = code("data")
        private const val EXTENDED = (-2).toShort()
    }
}

private suspend fun decodeWithAndroid(context: Context, uri: Uri, receiver: SoundReceiver, from: Float, to: Float) {
    val extractor = MediaExtractor()
    var codec: MediaCodec? = null
    try {
        extractor.setDataSource(context, uri, null)
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")
        } ?: throw IOException("No sound in $uri")
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        val seconds = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) / 1e6f else 0f
        val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).also { codec = it }
        decoder.configure(format, null, null, 0)
        decoder.start()
        if (from > 0) extractor.seekTo((from * 1e6).toLong(), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

        val info = MediaCodec.BufferInfo()
        var samples = FloatArray(0)
        var rate = 0
        var channels = 0
        var kept = 0
        var float = false
        var inputDone = false
        var outputDone = false
        while (!outputDone) {
            currentCoroutineContext().ensureActive()
            while (!inputDone) {
                val index = decoder.dequeueInputBuffer(0)
                if (index < 0) break
                val size = extractor.readSampleData(decoder.getInputBuffer(index)!!, 0)
                if (size < 0) {
                    decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    inputDone = true
                } else {
                    decoder.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                    extractor.advance()
                }
            }
            val index = decoder.dequeueOutputBuffer(info, 10_000)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val output = decoder.outputFormat
                val first = rate == 0
                rate = output.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                channels = output.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                float = output.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                    output.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                if (first) {
                    kept = minOf(channels, 2)
                    receiver.start(rate, kept, seconds)
                }
            } else if (index >= 0) {
                if (info.size > 0) {
                    val buffer = decoder.getOutputBuffer(index)!!.order(ByteOrder.nativeOrder())
                    val frameSize = channels * if (float) 4 else 2
                    val frames = info.size / frameSize
                    if (samples.size < frames * kept) samples = FloatArray(frames * kept)
                    val time = info.presentationTimeUs / 1e6
                    val first = ((from - time) * rate).toLong().coerceIn(0, frames.toLong()).toInt()
                    val last = if (to == Float.MAX_VALUE) frames else ((to - time) * rate).toLong().coerceIn(first.toLong(), frames.toLong()).toInt()
                    for (i in first until last) for (c in 0 until kept) {
                        val offset = info.offset + i * frameSize + c * if (float) 4 else 2
                        samples[(i - first) * kept + c] = if (float) buffer.getFloat(offset) else buffer.getShort(offset) / 32768f
                    }
                    if (last > first) receiver.accept(samples, last - first)
                    if (time > to) outputDone = true
                }
                decoder.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IllegalStateException) {
        throw IOException("Cannot decode $uri", e)
    } catch (e: IllegalArgumentException) {
        throw IOException("Cannot decode $uri", e)
    } finally {
        codec?.release()
        extractor.release()
    }
}

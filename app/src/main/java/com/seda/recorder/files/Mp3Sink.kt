package com.seda.recorder.files

class Mp3Sink(private val out: Output, sampleRate: Int, private val channels: Int, kbps: Int) : Sink {
    private val encoder = Mp3Encoder(sampleRate, channels, kbps)
    private var shorts = ShortArray(0)

    override fun write(samples: FloatArray, frames: Int) {
        val count = frames * channels
        if (shorts.size < count) shorts = ShortArray(count)
        for (i in 0 until count) shorts[i] = toInt(samples[i], 16).toShort()
        out.write(encoder.buffer(frames), encoder.encode(shorts, frames))
    }

    override fun checkpoint() = out.flush()

    override fun finish() {
        val buffer = encoder.buffer(0)
        out.write(buffer, encoder.flush())
        // The finished first frame tells players the exact length.
        val size = encoder.infoFrame()
        if (size > 0) out.patch(0, buffer.copyOf(size))
    }

    override fun close() = encoder.close()
}

/** Thin wrapper around the LAME library. Each call leaves its result in the array from [buffer]. */
internal class Mp3Encoder(sampleRate: Int, channels: Int, kbps: Int) {
    private var bytes = ByteArray(MIN_BUFFER)
    private var handle = nativeOpen(sampleRate, sampleRate, channels, kbps)

    init {
        check(handle != 0L) { "LAME rejected $sampleRate Hz, $channels channels, $kbps kbps" }
    }

    fun buffer(frames: Int): ByteArray {
        // LAME's documented worst case is 1.25 bytes per frame plus 7200.
        if (bytes.size < frames * 2 + MIN_BUFFER) bytes = ByteArray(frames * 2 + MIN_BUFFER)
        return bytes
    }

    fun encode(samples: ShortArray, frames: Int): Int = checked(nativeEncode(handle, samples, frames, bytes))

    fun flush(): Int = checked(nativeFlush(handle, bytes))

    fun infoFrame(): Int = nativeInfoFrame(handle, bytes)

    fun close() {
        if (handle != 0L) nativeClose(handle)
        handle = 0
    }

    private fun checked(size: Int): Int {
        check(size >= 0) { "LAME error $size" }
        return size
    }

    private companion object {
        const val MIN_BUFFER = 7200

        init {
            System.loadLibrary("mp3encoder")
        }

        @JvmStatic
        external fun nativeOpen(inRate: Int, outRate: Int, channels: Int, kbps: Int): Long

        @JvmStatic
        external fun nativeEncode(handle: Long, pcm: ShortArray, frames: Int, out: ByteArray): Int

        @JvmStatic
        external fun nativeFlush(handle: Long, out: ByteArray): Int

        @JvmStatic
        external fun nativeInfoFrame(handle: Long, out: ByteArray): Int

        @JvmStatic
        external fun nativeClose(handle: Long)
    }
}

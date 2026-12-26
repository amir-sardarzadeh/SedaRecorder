package com.seda.recorder.record

import com.seda.recorder.BuildConfig
import java.io.DataInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Plays known sound from tools/mock-server.mjs instead of a microphone. Only test builds use it. */
class TestMicrophone(override val setup: MicSetup) : Microphone {
    override val channels = setup.channels
    override val silenced = false
    override val name = "Test"
    private val connection = URL("${BuildConfig.TEST_MICROPHONE}?rate=${setup.sampleRate}&channels=$channels").openConnection() as HttpURLConnection
    private val input = try {
        DataInputStream(connection.inputStream)
    } catch (e: IOException) {
        null
    }
    private val bytes = ByteArray(Mic.blockFrames(setup) * channels * 4)
    private val floats = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()

    override fun read(into: FloatArray): Int = try {
        (input ?: throw IOException()).readFully(bytes)
        floats.rewind()
        floats.get(into, 0, bytes.size / 4)
        Mic.blockFrames(setup)
    } catch (e: IOException) {
        0
    }

    override fun close() = connection.disconnect()
}

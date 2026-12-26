package com.seda.recorder.library

import android.content.Context
import android.net.Uri
import android.util.Log
import android.util.LruCache
import com.seda.recorder.app
import com.seda.recorder.files.SoundReceiver
import com.seda.recorder.files.decode
import com.seda.recorder.sound.Columns
import com.seda.recorder.sound.MapFormat
import com.seda.recorder.sound.SoundAnalyzer
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.pow
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** The picture of a whole recording. */
class SoundMap(channels: Int, override val buffer: ByteBuffer) : Columns {
    override val format = MapFormat(channels)
    val count = (buffer.capacity() - SoundMaps.HEADER) / format.size
    val seconds get() = count.toFloat() / MapFormat.COLUMNS_PER_SECOND

    override fun offset(index: Long) = if (index in 0 until count) SoundMaps.HEADER + index.toInt() * format.size else -1

    /** The pitch every 20 ms, as MIDI numbers for A4 = 440 Hz, or 0. */
    fun pitches() = FloatArray(count * MapFormat.PITCHES) {
        format.pitch(buffer, offset((it / MapFormat.PITCHES).toLong()), it % MapFormat.PITCHES)
    }
}

/** How far a picture is. [map] holds what is ready so far. */
class Drawing(val map: SoundMap? = null, val progress: Float = 0f, val failed: Boolean = false) {
    val done get() = progress == 1f
}

/** Keeps the pictures in the cache folder. Android may empty that; then they are made again. */
class SoundMaps(private val context: Context) {
    private val folder get() = File(context.cacheDir, "maps").apply { mkdirs() }
    private val drawings = ConcurrentHashMap<Long, StateFlow<Drawing>>()

    fun file(id: Long) = File(folder, "$id.map")

    private val outlines = LruCache<Long, FloatArray>(300)

    /** The outline of a recording if it has been needed before. */
    fun known(id: Long): FloatArray? = outlines.get(id)

    /** The loudness of the whole recording in a few steps from 0 to 1, or null if it has no picture yet. */
    fun outline(id: Long, steps: Int): FloatArray? {
        val map = open(file(id)) ?: return null
        if (map.count < steps) return null
        val levels = FloatArray(steps) { step ->
            val from = (step.toLong() * map.count / steps).toInt()
            val to = ((step + 1L) * map.count / steps).toInt()
            var sum = 0f
            var seen = 0
            // An hour has 90000 columns. A sample of them is enough for such a small picture.
            for (column in from until to step maxOf(1, (to - from) / 150)) {
                val at = map.offset(column.toLong())
                var peak = 0f
                for (part in 0 until MapFormat.WAVE_PARTS) peak = maxOf(peak, map.format.high(map.buffer, at, part, 0), -map.format.low(map.buffer, at, part, 0))
                sum += peak
                seen++
            }
            sum / seen
        }
        val loudest = levels.max()
        for (i in levels.indices) levels[i] = if (loudest < 0.002f) 0f else (levels[i] / loudest).pow(0.8f)
        return levels.also { outlines.put(id, it) }
    }

    /** The picture of a recording. If it has to be made first, that goes on when nobody is watching. */
    fun draw(id: Long, uri: Uri): StateFlow<Drawing> {
        open(file(id))?.let { return MutableStateFlow(Drawing(it, 1f)) }
        return drawings.computeIfAbsent(id) { start(id, uri) }
    }

    private fun start(id: Long, uri: Uri): StateFlow<Drawing> {
        val drawing = MutableStateFlow(Drawing())
        context.app.scope.launch(Dispatchers.Default) {
            try {
                val unfinished = File(folder, "$id.part")
                make(uri, unfinished) { progress -> drawing.value = Drawing(open(unfinished), progress) }
                unfinished.renameTo(file(id))
                drawing.value = Drawing(open(file(id)) ?: throw IOException("No sound in $uri"), 1f)
            } catch (e: IOException) {
                Log.w("SoundMaps", "Cannot draw the recording", e)
                drawing.value = Drawing(failed = true)
            } finally {
                drawings.remove(id)
            }
        }
        return drawing
    }

    private suspend fun make(uri: Uri, file: File, onProgress: (Float) -> Unit) = coroutineScope {
        // Decoding and drawing take about the same time, so they work side by side.
        val pieces = Channel<FloatArray>(16)
        var analyzer: SoundAnalyzer? = null
        var out: BufferedOutputStream? = null
        var sides = 1
        var total = 0f
        try {
            val drawer = launch(start = CoroutineStart.LAZY) {
                var frames = 0L
                var shown = System.nanoTime()
                for (samples in pieces) {
                    val count = samples.size / sides
                    analyzer!!.accept(samples, count)
                    frames += count
                    if (System.nanoTime() - shown > 2e9) {
                        out!!.flush()
                        onProgress((frames / total).coerceAtMost(0.99f))
                        shown = System.nanoTime()
                    }
                }
            }
            decode(context, uri, object : SoundReceiver {
                override fun start(sampleRate: Int, channels: Int, seconds: Float) {
                    val writer = writer(file, channels).also { out = it }
                    analyzer = SoundAnalyzer(sampleRate, channels) { writer.write(it) }
                    sides = channels
                    total = seconds * sampleRate
                    drawer.start()
                }

                override suspend fun accept(samples: FloatArray, frames: Int) = pieces.send(samples.copyOf(frames * sides))
            })
            pieces.close()
            drawer.join()
        } finally {
            pieces.cancel()
            out?.close()
        }
    }

    private fun open(file: File): SoundMap? {
        if (file.length() <= HEADER) return null
        RandomAccessFile(file, "r").use {
            val buffer = it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.length())
            if (buffer.get(0) != VERSION || buffer.get(1) !in 1..2) return null
            return SoundMap(buffer.get(1).toInt(), buffer)
        }
    }

    companion object {
        const val HEADER = 4
        private const val VERSION: Byte = 1

        fun writer(file: File, channels: Int): BufferedOutputStream =
            BufferedOutputStream(file.outputStream(), 1 shl 15).apply { write(byteArrayOf(VERSION, channels.toByte(), 0, 0)) }
    }
}

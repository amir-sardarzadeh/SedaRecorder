package com.seda.recorder.library

import android.content.Context
import android.net.Uri
import com.seda.recorder.app
import com.seda.recorder.files.FileFormat
import com.seda.recorder.files.SoundFile
import com.seda.recorder.files.SoundReceiver
import com.seda.recorder.files.decode
import com.seda.recorder.record.Recorder
import com.seda.recorder.screen.Screen
import com.seda.recorder.sound.EqSettings
import com.seda.recorder.sound.Limiter
import com.seda.recorder.sound.Resampler
import com.seda.recorder.sound.SoundChain
import com.seda.recorder.sound.SoundSettings
import kotlin.math.abs
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A piece of a recording, in seconds. */
data class Part(val uri: Uri, val from: Float, val to: Float, val markers: List<Float> = emptyList()) {
    val seconds get() = to - from
}

/** A new file made from pieces of old ones. The originals always stay as they are. */
data class Edit(
    val name: String, val parts: List<Part>, val format: FileFormat, val eq: EqSettings = EqSettings(), val normalize: Boolean = false,
    /** True to keep the pictures of a video, false for only its sound. */
    val video: Boolean = false,
)

class Editor(private val context: Context) {

    /** Returns the id of the new recording. */
    suspend fun make(edit: Edit, onProgress: (Float) -> Unit): Long = withContext(Dispatchers.Default) {
        if (!edit.video) return@withContext make(edit, null, onProgress)
        Pictures(context, edit.parts).use { make(edit.copy(parts = it.parts, format = Screen.SOUND), it, onProgress) }
    }

    private suspend fun make(edit: Edit, pictures: Pictures?, onProgress: (Float) -> Unit): Long {
        val passes = if (edit.normalize) 2 else 1
        var gain = 1f
        if (edit.normalize) {
            var peak = 0f
            run(edit, 1f, { onProgress(it / passes) }) { samples, frames ->
                for (i in 0 until frames * edit.format.channels) peak = max(peak, abs(samples[i]))
            }
            if (peak > 0.0001f) gain = Limiter.CEILING / peak
        }
        val file = if (pictures == null) SoundFile.create(context, edit.name, edit.format) else EditedVideo(context, edit.name, edit.format, pictures)
        var frames = 0L
        val id = try {
            run(edit, gain, { onProgress((passes - 1 + it) / passes) }) { samples, count ->
                file.write(samples, count)
                frames += count
            }
            file.finish(edit.name)
        } catch (e: Exception) {
            file.discard()
            throw e
        }
        var start = 0f
        val markers = edit.parts.flatMap { part ->
            part.markers.filter { it in part.from..part.to }.map { it - part.from + start }.also { start += part.seconds }
        }
        context.app.library.details.save(id, Details(frames.toFloat() / edit.format.sampleRate, markers, if (edit.video) "" else Recorder.quality(edit.format)))
        context.app.library.reload()
        return id
    }

    private suspend fun run(edit: Edit, gain: Float, onProgress: (Float) -> Unit, write: (FloatArray, Int) -> Unit) {
        val format = edit.format
        val total = edit.parts.sumOf { it.seconds.toDouble() }.toFloat()
        var before = 0f
        val chain = SoundChain(format.sampleRate, format.channels)
        chain.set(SoundSettings(limiter = edit.eq.active && !edit.normalize, eq = edit.eq))
        for (part in edit.parts) {
            val converter = Converter(format, part.seconds) { samples, frames ->
                chain.process(samples, frames)
                if (gain != 1f) for (i in 0 until frames * format.channels) samples[i] *= gain
                write(samples, frames)
            }
            decode(context, part.uri, object : SoundReceiver {
                var rate = 1
                var done = 0L

                override fun start(sampleRate: Int, channels: Int, seconds: Float) {
                    rate = sampleRate
                    converter.start(sampleRate, channels)
                }

                override suspend fun accept(samples: FloatArray, frames: Int) {
                    converter.accept(samples, frames)
                    done += frames
                    onProgress(((before + done.toFloat() / rate) / total).coerceAtMost(1f))
                }
            }, part.from, part.to)
            converter.finish()
            before += part.seconds
        }
    }
}

/** Brings one piece to the wanted sample rate and channels, with a very short fade at both ends so that joins don't click. */
internal class Converter(private val format: FileFormat, seconds: Float, private val write: (FloatArray, Int) -> Unit) {
    private var channels = 1
    private var resamplers = emptyList<Resampler>()
    private var single = FloatArray(0)
    private var mixed = FloatArray(0)
    private val fade = format.sampleRate / 250
    private val length = (seconds.toDouble() * format.sampleRate).toLong()
    private var position = 0L

    fun start(sampleRate: Int, channels: Int) {
        this.channels = channels
        resamplers = List(format.channels) { Resampler(sampleRate, format.sampleRate) }
    }

    fun accept(samples: FloatArray, frames: Int) {
        if (single.size < frames) single = FloatArray(frames)
        var count = 0
        for (c in 0 until format.channels) {
            for (i in 0 until frames) {
                single[i] = when {
                    channels == 1 -> samples[i]
                    format.channels == 1 -> (samples[i * 2] + samples[i * 2 + 1]) / 2
                    else -> samples[i * 2 + c]
                }
            }
            val out = resamplers[c].process(single, frames)
            count = resamplers[c].count
            if (mixed.size < count * format.channels) mixed = FloatArray(count * format.channels)
            for (i in 0 until count) mixed[i * format.channels + c] = out[i]
        }
        count = minOf(count.toLong(), length - position).toInt()
        for (i in 0 until count) {
            val edge = minOf(position + i, length - 1 - position - i)
            if (edge < fade) for (c in 0 until format.channels) mixed[i * format.channels + c] *= (edge.toFloat() / fade).coerceIn(0f, 1f)
        }
        position += count
        write(mixed, count)
    }

    /** The converter holds back a few samples. Silence pushes them out. */
    fun finish() {
        val missing = length - position
        if (missing in 1..format.sampleRate / 20) accept(FloatArray(512 * channels), 512)
    }
}

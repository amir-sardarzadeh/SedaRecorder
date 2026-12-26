package com.seda.recorder.tuner

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** Plays a steady note to tune by ear, until cancelled. A few overtones make low notes audible on phone speakers. */
suspend fun playTone(frequency: Float) = withContext(Dispatchers.IO) {
    val rate = 48000
    val track = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
        .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
        .setBufferSizeInBytes(rate / 5 * 4)
        .build()
    try {
        track.play()
        val block = FloatArray(rate / 50)
        val step = 2 * PI * frequency / rate
        val overtones = (1..6).filter { it * frequency < rate * 0.4f }
        val total = overtones.sumOf { 1.0 / it }
        var frame = 0L
        while (currentCoroutineContext().isActive) {
            for (i in block.indices) {
                val fade = min(1f, frame / (rate * 0.02f))
                block[i] = (overtones.sumOf { sin(step * it * frame) / it } / total * 0.6).toFloat() * fade
                frame++
            }
            track.write(block, 0, block.size, AudioTrack.WRITE_BLOCKING)
        }
        track.pause()
        track.flush()
    } finally {
        track.release()
    }
}

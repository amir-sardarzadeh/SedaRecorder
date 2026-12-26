package com.seda.recorder.screen

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.util.Log
import com.seda.recorder.record.Mic
import com.seda.recorder.record.MicSetup
import com.seda.recorder.record.Microphone
import java.io.Closeable

/**
 * The sound of a screen recording: the microphone, what the phone plays, both, or silence. It never
 * stops, because the video takes its time from it. Where the microphone fails, a clock takes over.
 */
class ScreenSound(private val context: Context, override val setup: MicSetup, permit: MediaProjection?) : Microphone {
    private val input = setup.screen!!
    private var mic: Microphone? = null
    private var tryAgain = 0L
    private var due = System.nanoTime()
    private val phone = if (input.phone && permit != null) PhoneSound.open(permit, setup.sampleRate) else null

    override val channels = setup.channels
    override val silenced get() = mic?.silenced == true
    override val name get() = mic?.name

    override fun read(into: FloatArray): Int {
        val frames = Mic.blockFrames(setup)
        val now = System.nanoTime()
        if (input.microphone) {
            if (mic == null && now >= tryAgain) {
                tryAgain = now + 2_000_000_000
                mic = Mic.open(context, setup.copy(screen = null))
            }
            mic?.let { mic ->
                val count = mic.read(into)
                if (count > 0) {
                    if (mic.channels < channels) for (i in count - 1 downTo 0) {
                        into[i * 2 + 1] = into[i]
                        into[i * 2] = into[i]
                    }
                    due = System.nanoTime()
                    return count
                }
                mic.close()
                this.mic = null
            }
        }
        due = maxOf(due, now - 500_000_000) + frames * 1_000_000_000L / setup.sampleRate
        val wait = due - System.nanoTime()
        if (wait > 0) Thread.sleep(wait / 1_000_000, (wait % 1_000_000).toInt())
        into.fill(0f, 0, frames * channels)
        return frames
    }

    override fun addPhoneSound(samples: FloatArray, frames: Int, volume: Float) = phone?.addTo(samples, frames, volume) == true

    override fun close() {
        mic?.close()
        phone?.close()
    }
}

/** What other apps play, in stereo. Apps can forbid this, and calls are never included. */
private class PhoneSound(private val record: AudioRecord, sampleRate: Int) : Closeable {
    private val piece = ShortArray(sampleRate / 50 * 2)
    private val queue = SoundQueue(sampleRate)

    fun addTo(samples: FloatArray, frames: Int, volume: Float): Boolean {
        while (true) {
            val read = record.read(piece, 0, piece.size, AudioRecord.READ_NON_BLOCKING)
            if (read > 0) queue.add(piece, read)
            if (read < piece.size) break
        }
        queue.mixInto(samples, frames, volume)
        return true
    }

    override fun close() {
        try {
            record.stop()
        } catch (e: IllegalStateException) {
            Log.w("PhoneSound", "Already stopped", e)
        }
        record.release()
    }

    companion object {
        @SuppressLint("MissingPermission") // Without it this fails like any other refusal.
        fun open(permit: MediaProjection, sampleRate: Int): PhoneSound? = try {
            val what = AudioPlaybackCaptureConfiguration.Builder(permit)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA).addMatchingUsage(AudioAttributes.USAGE_GAME).addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
            val format = AudioFormat.Builder().setSampleRate(sampleRate).setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
            val record = AudioRecord.Builder().setAudioPlaybackCaptureConfig(what).setAudioFormat(format).setBufferSizeInBytes(sampleRate * 4).build()
            record.startRecording()
            PhoneSound(record, sampleRate)
        } catch (e: UnsupportedOperationException) {
            Log.w("PhoneSound", "Not possible", e)
            null
        } catch (e: IllegalStateException) {
            Log.w("PhoneSound", "Not possible", e)
            null
        } catch (e: SecurityException) {
            Log.w("PhoneSound", "Not allowed", e)
            null
        }
    }
}

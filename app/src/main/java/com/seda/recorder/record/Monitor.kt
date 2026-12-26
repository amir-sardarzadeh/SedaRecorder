package com.seda.recorder.record

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import java.io.Closeable

/** Plays the microphone into the headphones while recording. */
class Monitor(sampleRate: Int, private val channels: Int) : Closeable {
    private val track = AudioTrack.Builder()
        .setAudioAttributes(
            // A screen recording already has the microphone. It mustn't get it a second time from here.
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE).build(),
        )
        .setAudioFormat(
            AudioFormat.Builder().setSampleRate(sampleRate).setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                .setChannelMask(if (channels == 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO).build(),
        )
        .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        .setBufferSizeInBytes(sampleRate / 50 * 2 * channels * 4)
        .build()
        .apply { play() }

    /** Drops sound that doesn't fit, because catching up late would be heard as an echo. */
    fun play(samples: FloatArray, frames: Int) {
        track.write(samples, 0, frames * channels, AudioTrack.WRITE_NON_BLOCKING)
    }

    override fun close() = track.release()

    companion object {
        private val HEADPHONES = setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        )
        private var checked = 0L
        private var found = false

        /** Through the speaker, the microphone would hear itself and start to howl. */
        fun possible(context: Context): Boolean {
            val now = System.nanoTime()
            if (now - checked > 1_000_000_000L) {
                checked = now
                found = context.getSystemService(AudioManager::class.java)
                    .getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in HEADPHONES }
            }
            return found
        }
    }
}

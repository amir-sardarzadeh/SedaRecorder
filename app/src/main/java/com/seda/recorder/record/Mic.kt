package com.seda.recorder.record

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.util.Log
import com.seda.recorder.BuildConfig
import com.seda.recorder.MicMode
import com.seda.recorder.R
import com.seda.recorder.ScreenInput
import com.seda.recorder.screen.Screen
import com.seda.recorder.screen.ScreenSound
import java.io.Closeable

/** What decides how the microphone is opened. A change means opening it again. */
data class MicSetup(
    val sampleRate: Int, val channels: Int, val mode: MicMode, val device: String,
    /** For a screen recording: which sounds go into it. */
    val screen: ScreenInput? = null,
)

/** Where sound comes from. Always gives floating point samples. */
interface Microphone : Closeable {
    val setup: MicSetup

    /** Fewer than asked for if the phone has only one microphone. */
    val channels: Int

    /** True while Android gives this app silence, because a call or another app has the microphone. */
    val silenced: Boolean

    /** The microphone Android really chose. */
    val name: String?

    /** Waits for the next 20 ms. Returns the number of frames, or less than 1 if the microphone was lost. */
    fun read(into: FloatArray): Int

    /** Adds what the phone itself is playing, if that is recorded too. Returns false if there is nothing to add. */
    fun addPhoneSound(samples: FloatArray, frames: Int, volume: Float) = false
}

/** The phone's microphone, or one that is connected to it. */
class Mic private constructor(
    private val context: Context, private val record: AudioRecord, override val setup: MicSetup, override val channels: Int,
) : Microphone {
    private val float = record.audioFormat == AudioFormat.ENCODING_PCM_FLOAT
    private val shorts = if (float) ShortArray(0) else ShortArray(blockFrames(setup) * channels)
    private val noise = if (setup.mode == MicMode.CLEAN && NoiseSuppressor.isAvailable()) {
        NoiseSuppressor.create(record.audioSessionId)?.apply { enabled = true }
    } else {
        null
    }

    override fun read(into: FloatArray): Int {
        if (float) return record.read(into, 0, blockFrames(setup) * channels, AudioRecord.READ_BLOCKING) / channels
        val count = record.read(shorts, 0, shorts.size, AudioRecord.READ_BLOCKING)
        for (i in 0 until count) into[i] = shorts[i] / 32768f
        return count / channels
    }

    override val silenced: Boolean get() = record.activeRecordingConfiguration?.isClientSilenced == true

    override val name: String? get() = record.routedDevice?.let { deviceName(context, it) }

    override fun close() {
        noise?.release()
        try {
            record.stop()
        } catch (e: IllegalStateException) {
            Log.w("Mic", "Already stopped", e)
        }
        record.release()
        useBluetooth(context, null)
    }

    companion object {
        fun blockFrames(setup: MicSetup) = setup.sampleRate / 50

        /** Returns null if the phone doesn't let the app use the microphone now. */
        fun open(context: Context, setup: MicSetup): Microphone? {
            if (setup.screen != null) return ScreenSound(context, setup, Screen.permit)
            if (BuildConfig.TEST_MICROPHONE.isNotEmpty()) return TestMicrophone(setup)
            val device = devices(context).firstOrNull { deviceName(context, it) == setup.device }
            useBluetooth(context, device)
            for (channels in if (setup.channels == 2) listOf(2, 1) else listOf(1)) {
                for (encoding in listOf(AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_16BIT)) {
                    val record = build(setup, channels, encoding) ?: continue
                    if (device != null) record.preferredDevice = device
                    try {
                        record.startRecording()
                        if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) return Mic(context, record, setup, channels)
                    } catch (e: IllegalStateException) {
                        Log.w("Mic", "Cannot start", e)
                    }
                    record.release()
                }
            }
            return null
        }

        @SuppressLint("MissingPermission") // The caller checks; without it this fails like any other refusal.
        private fun build(setup: MicSetup, channels: Int, encoding: Int): AudioRecord? = try {
            val mask = if (channels == 2) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
            // Two seconds of room, so a slow moment of the phone's storage doesn't cost any sound.
            val sampleSize = if (encoding == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2
            val smallest = AudioRecord.getMinBufferSize(setup.sampleRate, mask, encoding)
            AudioRecord.Builder()
                .setAudioSource(setup.mode.source)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(setup.sampleRate).setChannelMask(mask).setEncoding(encoding).build())
                .setBufferSizeInBytes(maxOf(smallest, setup.sampleRate * channels * sampleSize * 2))
                .build()
                .takeIf { it.state == AudioRecord.STATE_INITIALIZED }
        } catch (e: UnsupportedOperationException) {
            Log.w("Mic", "Not possible: $setup", e)
            null
        } catch (e: IllegalArgumentException) {
            Log.w("Mic", "Not possible: $setup", e)
            null
        } catch (e: SecurityException) {
            Log.w("Mic", "No permission", e)
            null
        }

        private val EXTERNAL = setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_LINE_ANALOG,
        )

        /** Microphones that are plugged in or connected, besides the phone's own. */
        fun devices(context: Context): List<AudioDeviceInfo> = context.getSystemService(AudioManager::class.java)
            .getDevices(AudioManager.GET_DEVICES_INPUTS).filter { it.type in EXTERNAL }

        fun deviceName(context: Context, device: AudioDeviceInfo): String {
            val kind = when (device.type) {
                AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_LINE_ANALOG -> return context.getString(R.string.device_headset)
                AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> "USB"
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET -> "Bluetooth"
                else -> return context.getString(R.string.device_phone)
            }
            return "$kind: ${device.productName}"
        }

        /** A Bluetooth headset only sends its microphone after being switched to call mode. */
        @Suppress("DEPRECATION")
        private fun useBluetooth(context: Context, device: AudioDeviceInfo?) {
            val audio = context.getSystemService(AudioManager::class.java)
            val wanted = device != null && device.type in setOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val headset = audio.availableCommunicationDevices.firstOrNull { it.type == device?.type }
                if (wanted && headset != null) audio.setCommunicationDevice(headset) else audio.clearCommunicationDevice()
            } else if (wanted && !audio.isBluetoothScoOn) {
                audio.startBluetoothSco()
                audio.isBluetoothScoOn = true
            } else if (!wanted && audio.isBluetoothScoOn) {
                audio.isBluetoothScoOn = false
                audio.stopBluetoothSco()
            }
        }
    }
}

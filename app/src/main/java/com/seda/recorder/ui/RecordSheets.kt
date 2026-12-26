package com.seda.recorder.ui

import android.Manifest
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Slider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.seda.recorder.MicMode
import com.seda.recorder.Options
import com.seda.recorder.R
import com.seda.recorder.files.FileFormat
import com.seda.recorder.files.FileType
import com.seda.recorder.record.CallBlocker
import com.seda.recorder.record.Mic
import com.seda.recorder.record.Quiet
import com.seda.recorder.record.RecorderState
import java.util.Locale
import kotlin.math.roundToInt

typealias Change = ((Options) -> Options) -> Unit

@Composable
fun FormatChoices(format: FileFormat, onChange: (FileFormat) -> Unit) {
    fun set(next: FileFormat) = onChange(next.valid())
    val about = when (format.type) {
        FileType.FLAC -> R.string.about_flac
        FileType.WAV -> R.string.about_wav
        FileType.MP3 -> R.string.about_mp3
        FileType.OGG -> R.string.about_ogg
        FileType.M4A -> R.string.about_m4a
    }
    Group {
        Chips(stringResource(R.string.file_type), FileType.entries.map { it to it.label }, format.type, stringResource(about)) { set(format.copy(type = it)) }
    }
    Group {
        Cell { Choice(listOf(false to stringResource(R.string.mono), true to stringResource(R.string.stereo)), format.stereo) { set(format.copy(stereo = it)) } }
        Chips(stringResource(R.string.sample_rate), format.type.rates.map { it to kilohertz(it) }, format.sampleRate) { set(format.copy(sampleRate = it)) }
        if (format.type.lossless) {
            Chips(stringResource(R.string.bit_depth), format.type.bits.map { it to if (it == 32) "32 bit float" else "$it bit" }, format.bits) { set(format.copy(bits = it)) }
        } else {
            Chips(stringResource(R.string.bit_rate), format.type.kbps.map { it to "$it kbps" }, format.kbps) { set(format.copy(kbps = it)) }
        }
    }
    Note(stringResource(R.string.size_per_minute, "%.1f MB".format(Locale.ROOT, format.megabytesPerMinute)), Modifier.padding(horizontal = 16.dp))
}

@Composable
fun FormatSheet(format: FileFormat, onChange: (FileFormat) -> Unit, onClose: () -> Unit) =
    Sheet(stringResource(R.string.file_format), onClose) { FormatChoices(format, onChange) }

@Composable
fun MicSheet(options: Options, state: RecorderState, change: Change, onClose: () -> Unit) = Sheet(stringResource(R.string.microphone), onClose) {
    val sound = options.sound
    val context = LocalContext.current
    val devices = connectedMicrophones()
    if (devices.isNotEmpty()) Group {
        val names = devices.map { Mic.deviceName(context, it) }.distinct()
        Chips(stringResource(R.string.mic_device), listOf("" to stringResource(R.string.device_phone)) + names.map { it to it }, if (options.device in names) options.device else "") { name ->
            change { it.copy(device = name) }
        }
    }
    Group {
        Labelled(stringResource(R.string.volume), decibelText(sound.gainDb)) {
            Slider(sound.gainDb, { v -> change { it.copy(sound = it.sound.copy(gainDb = v.roundToInt().toFloat())) } }, valueRange = -12f..30f)
        }
        SwitchRow(stringResource(R.string.auto_level), stringResource(R.string.auto_level_note), sound.autoLevel) { on -> change { it.copy(sound = it.sound.copy(autoLevel = on)) } }
        SwitchRow(stringResource(R.string.limiter), stringResource(R.string.limiter_note), sound.limiter) { on -> change { it.copy(sound = it.sound.copy(limiter = on)) } }
        SwitchRow(stringResource(R.string.low_cut), stringResource(R.string.low_cut_note), sound.lowCut) { on -> change { it.copy(sound = it.sound.copy(lowCut = on)) } }
        SwitchRow(stringResource(R.string.monitor), stringResource(R.string.monitor_note), options.monitor) { on -> change { it.copy(monitor = on) } }
    }
    Group(stringResource(R.string.mic_mode)) {
        for (mode in MicMode.entries) RadioRow(stringResource(mode.label), stringResource(mode.note), options.mic == mode) { change { it.copy(mic = mode) } }
    }
    state.microphone?.let { Note(stringResource(R.string.mic_in_use, it), Modifier.padding(horizontal = 16.dp)) }
}

@Composable
private fun connectedMicrophones(): List<AudioDeviceInfo> {
    val context = LocalContext.current
    var devices by remember { mutableStateOf(Mic.devices(context)) }
    DisposableEffect(Unit) {
        val audio = context.getSystemService(AudioManager::class.java)
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<AudioDeviceInfo>) { devices = Mic.devices(context) }
            override fun onAudioDevicesRemoved(removed: Array<AudioDeviceInfo>) { devices = Mic.devices(context) }
        }
        audio.registerAudioDeviceCallback(callback, null)
        onDispose { audio.unregisterAudioDeviceCallback(callback) }
    }
    return devices
}

@Composable
fun QuietSheet(options: Options, change: Change, onClose: () -> Unit) = Sheet(stringResource(R.string.silent_title), onClose) {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(Quiet(context).allowed) }
    var screening by remember { mutableStateOf(CallBlocker.allowed(context)) }
    var wanted by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        allowed = Quiet(context).allowed
        screening = CallBlocker.allowed(context)
        // Coming back from Android's own settings, where the user has just allowed it.
        if (allowed && wanted) change { it.copy(silencePhone = true) }
        wanted = false
        onPauseOrDispose {}
    }
    val contacts = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val role = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        screening = CallBlocker.allowed(context)
        if (screening) {
            change { it.copy(rejectCalls = true) }
            contacts.launch(Manifest.permission.READ_CONTACTS)
        }
    }
    Group {
        SwitchRow(stringResource(R.string.silence_phone), stringResource(R.string.silence_phone_note), options.silencePhone && allowed) { on ->
            if (!on || allowed) change { it.copy(silencePhone = on) } else {
                wanted = true
                context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
            }
        }
        val roles = context.getSystemService(RoleManager::class.java)
        if (roles.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING)) {
            SwitchRow(stringResource(R.string.reject_calls), stringResource(R.string.reject_calls_note), options.rejectCalls && screening) { on ->
                if (!on || screening) change { it.copy(rejectCalls = on) } else role.launch(roles.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING))
            }
        }
        SwitchRow(stringResource(R.string.resume_after_call), stringResource(R.string.resume_after_call_note), options.resumeAfterCall) { on ->
            change { it.copy(resumeAfterCall = on) }
        }
    }
    Note(stringResource(R.string.internet_calls_note), Modifier.padding(horizontal = 16.dp))
}

fun openAppSettings(context: Context) =
    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()))

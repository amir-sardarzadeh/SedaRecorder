package com.seda.recorder.ui

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seda.recorder.BuildConfig
import com.seda.recorder.R
import com.seda.recorder.app
import com.seda.recorder.files.Shelf
import com.seda.recorder.sound.NoteNames
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(onBack: () -> Unit, onSpeech: () -> Unit, onHelp: () -> Unit, onAbout: () -> Unit, onCalls: () -> Unit) = Page(stringResource(R.string.settings), onBack) { modifier ->
    val store = LocalContext.current.app.options
    val options by store.options.collectAsStateWithLifecycle()
    var quiet by remember { mutableStateOf(false) }
    Groups(modifier) {
        Group {
            LinkRow(stringResource(R.string.keep_running), stringResource(R.string.keep_running_note), R.drawable.ic_bolt, onHelp)
            LinkRow(stringResource(R.string.speech_to_text), stringResource(R.string.speech_note), R.drawable.ic_text, onSpeech)
            LinkRow(stringResource(R.string.record_calls), stringResource(R.string.record_calls_note), R.drawable.ic_call, onCalls)
            LinkRow(stringResource(R.string.silent_title), stringResource(R.string.silent_note), R.drawable.ic_quiet) { quiet = true }
        }
        Group(stringResource(R.string.recording)) {
            SwitchRow(stringResource(R.string.skip_silence_recording), stringResource(R.string.skip_silence_note), options.skipSilence) { on -> store.change { it.copy(skipSilence = on) } }
            if (options.skipSilence) Labelled(stringResource(R.string.silence_level), "${options.silenceDb.roundToInt()} dB") {
                Slider(options.silenceDb, { v -> store.change { it.copy(silenceDb = v.roundToInt().toFloat()) } }, valueRange = -65f..-20f)
            }
            Chips(
                stringResource(R.string.stop_after),
                listOf(0, 15, 30, 60, 120, 240).map { it to if (it == 0) stringResource(R.string.never) else if (it < 60) stringResource(R.string.minutes, it) else stringResource(R.string.hours, it / 60) },
                options.stopAfterMinutes,
            ) { minutes -> store.change { it.copy(stopAfterMinutes = minutes) } }
            SwitchRow(stringResource(R.string.keep_screen_on), null, options.keepScreenOn) { on -> store.change { it.copy(keepScreenOn = on) } }
        }
        Group(stringResource(R.string.notes_and_tuning)) {
            Chips(stringResource(R.string.note_names), listOf(NoteNames.LETTERS to "C D E", NoteNames.SOLFEGE to "Do Re Mi"), options.notes.names) { names ->
                store.change { it.copy(notes = it.notes.copy(names = names)) }
            }
            TuningSettings(options.notes) { notes -> store.change { it.copy(notes = notes) } }
        }
        Group { LinkRow(stringResource(R.string.about), stringResource(R.string.version, BuildConfig.VERSION_NAME), R.drawable.ic_info, onAbout) }
        Note(stringResource(R.string.where_files, Shelf.SOUND.folder, Shelf.VIDEO.folder), Modifier.padding(horizontal = 16.dp))
    }
    if (quiet) QuietSheet(options, store::change) { quiet = false }
}

/** Some phones, Xiaomi's above all, stop apps that work in the background unless the user forbids it. */
@Composable
fun KeepRunningScreen(onBack: () -> Unit) = Page(stringResource(R.string.keep_running), onBack) { modifier ->
    val context = LocalContext.current
    val xiaomi = Build.MANUFACTURER.lowercase() in listOf("xiaomi", "redmi", "poco")
    fun unrestricted() = context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
    var free by remember { mutableStateOf(unrestricted()) }
    LifecycleResumeEffect(Unit) {
        free = unrestricted()
        onPauseOrDispose {}
    }
    Groups(modifier) {
        Text(stringResource(if (xiaomi) R.string.xiaomi_intro else R.string.battery_intro), Modifier.padding(horizontal = 8.dp))
        Group {
            if (xiaomi) {
                val appName = stringResource(R.string.app_name)
                LinkRow(stringResource(R.string.xiaomi_autostart), stringResource(R.string.xiaomi_autostart_note), R.drawable.ic_repeat) {
                    open(context, Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")))
                }
                LinkRow(stringResource(R.string.xiaomi_battery), stringResource(R.string.xiaomi_battery_note), R.drawable.ic_bolt) {
                    open(
                        context,
                        Intent().setComponent(ComponentName("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"))
                            .putExtra("package_name", context.packageName).putExtra("package_label", appName),
                    )
                }
                LinkRow(stringResource(R.string.xiaomi_lock), stringResource(R.string.xiaomi_lock_note), R.drawable.ic_app)
            }
            LinkRow(stringResource(R.string.battery_android), stringResource(if (free) R.string.battery_done else R.string.battery_note), if (free) R.drawable.ic_check else R.drawable.ic_bolt) {
                open(context, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }
        Note(stringResource(R.string.rescue_note), Modifier.padding(horizontal = 8.dp))
    }
}

/** Phone makers move these pages around, so there is always a second way. */
private fun open(context: Context, intent: Intent) {
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        openAppSettings(context)
    } catch (e: SecurityException) {
        openAppSettings(context)
    }
}

@Composable
fun AboutScreen(onBack: () -> Unit) = Page(stringResource(R.string.about), onBack) { modifier ->
    Groups(modifier) {
        Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
            Box(Modifier.size(88.dp).clip(RoundedCornerShape(26.dp)).background(Brush.linearGradient(listOf(Color(0xFF12564E), Color(0xFF081B19)))), Alignment.Center) {
                // The picture has the margins that Android wants around an app icon.
                Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.requiredSize(132.dp))
            }
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall)
            Note(stringResource(R.string.version, BuildConfig.VERSION_NAME))
        }
        Group { Cell { Text(stringResource(R.string.privacy)) } }
        Group(stringResource(R.string.licenses_title)) { Cell { Note(stringResource(R.string.licenses)) } }
    }
}

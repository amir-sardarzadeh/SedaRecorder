package com.seda.recorder.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seda.recorder.CallMode
import com.seda.recorder.R
import com.seda.recorder.app
import com.seda.recorder.record.CallService

/** Explains and sets up the recording of calls. */
@Composable
fun CallScreen(onBack: () -> Unit) = Page(stringResource(R.string.record_calls), onBack) { modifier ->
    val context = LocalContext.current
    val store = context.app.options
    val options by store.options.collectAsStateWithLifecycle()
    fun canListen() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    var allowed by remember { mutableStateOf(CallService.allowed(context)) }
    var microphone by remember { mutableStateOf(canListen()) }
    LifecycleResumeEffect(Unit) {
        allowed = CallService.allowed(context)
        microphone = canListen()
        onPauseOrDispose {}
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { microphone = canListen() }
    fun openAccessibility() = context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))

    Groups(modifier) {
        if (!allowed) Text(stringResource(R.string.calls_intro), Modifier.padding(horizontal = 8.dp))
        Group {
            if (allowed) {
                LinkRow(stringResource(R.string.calls_ready), stringResource(R.string.calls_ready_note), R.drawable.ic_check, ::openAccessibility)
            } else {
                LinkRow(stringResource(R.string.calls_step_1), stringResource(R.string.calls_step_1_note), onClick = ::openAccessibility)
                // Since Android 13, apps from outside a store have to be trusted first.
                if (Build.VERSION.SDK_INT >= 33) {
                    LinkRow(stringResource(R.string.calls_step_2), stringResource(R.string.calls_step_2_note)) { openAppSettings(context) }
                }
            }
            if (!microphone) {
                LinkRow(stringResource(R.string.calls_step_microphone), stringResource(R.string.calls_step_microphone_note), R.drawable.ic_mic) {
                    ask.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
            if (allowed) {
                Chips(stringResource(R.string.when_call_begins), CallMode.entries.map { it to stringResource(it.label) }, options.calls) { mode -> store.change { it.copy(calls = mode) } }
            }
        }
        if (!allowed) Note(stringResource(R.string.calls_privacy), Modifier.padding(horizontal = 8.dp))
        Group {
            LinkRow(stringResource(R.string.calls_speaker_title), stringResource(R.string.calls_speaker), R.drawable.ic_speaker)
            LinkRow(stringResource(R.string.calls_own_title), stringResource(R.string.calls_own), R.drawable.ic_call)
            LinkRow(stringResource(R.string.calls_law_title), stringResource(R.string.calls_law), R.drawable.ic_info)
        }
    }
}

package com.seda.recorder.ui

import android.util.Log
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.seda.recorder.R
import com.seda.recorder.library.Edit
import com.seda.recorder.library.Editor
import com.seda.recorder.play.Playback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Asks for the last choices about a new file, and makes it. */
@Composable
fun ExportSheet(edit: Edit, title: String, onClose: () -> Unit, onDone: (Long) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(edit.name) }
    var format by remember { mutableStateOf(edit.format) }
    var video by remember { mutableStateOf(edit.video) }
    var normalize by remember { mutableStateOf(false) }
    val listening = remember { Playback.state.value.eq }
    var useEq by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var failed by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }

    Sheet(title, { if (job == null) onClose() }) {
        if (job != null) {
            Text(stringResource(R.string.working, (progress * 100).toInt()))
            LinearProgressIndicator({ progress }, Modifier.fillMaxWidth())
            TextButton({ job?.cancel(); job = null }, Modifier.align(Alignment.End)) { Text(stringResource(R.string.cancel)) }
            return@Sheet
        }
        Group { Cell { OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.name)) }, singleLine = true) } }
        if (edit.video) Choice(listOf(true to stringResource(R.string.save_video), false to stringResource(R.string.save_sound)), video) { video = it }
        if (!video) FormatChoices(format) { format = it }
        else if (edit.parts.any { it.from > 0 }) Note(stringResource(R.string.video_cut_note), Modifier.padding(horizontal = 16.dp))
        Group {
            SwitchRow(stringResource(R.string.normalize), stringResource(R.string.normalize_note), normalize) { normalize = it }
            if (listening.active) SwitchRow(stringResource(R.string.apply_eq), stringResource(R.string.apply_eq_note), useEq) { useEq = it }
        }
        if (failed) Text(stringResource(R.string.export_failed), Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error)
        Note(stringResource(R.string.original_stays), Modifier.padding(horizontal = 16.dp))
        BigButton(R.string.save, name.isNotBlank()) {
            failed = false
            progress = 0f
            job = scope.launch {
                val wanted = edit.copy(name = name, format = format, video = video, normalize = normalize, eq = if (useEq) listening else edit.eq)
                try {
                    onDone(Editor(context).make(wanted) { progress = it })
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e("Editor", "Cannot make the file", e)
                    failed = true
                    job = null
                }
            }
        }
    }
}

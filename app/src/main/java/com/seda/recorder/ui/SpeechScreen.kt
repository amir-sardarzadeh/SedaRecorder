package com.seda.recorder.ui

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seda.recorder.R
import com.seda.recorder.Work
import com.seda.recorder.app
import com.seda.recorder.speech.GoogleAccount
import com.seda.recorder.speech.Keys
import com.seda.recorder.speech.SpeechModel
import com.seda.recorder.speech.cleanKey
import com.seda.recorder.speech.describe
import java.io.IOException

/** Everything that speech to text needs: models for the phone, and keys for online services. */
@Composable
fun SpeechScreen(onBack: () -> Unit) = Page(stringResource(R.string.speech_to_text), onBack) { modifier ->
    val store = LocalContext.current.app.options
    val options by store.options.collectAsStateWithLifecycle()
    Groups(modifier.imePadding()) {
        Group {
            LanguageChips()
            SwitchRow(stringResource(R.string.live_text), stringResource(R.string.live_text_note), options.liveText) { on -> store.change { it.copy(liveText = on) } }
        }
        Group(stringResource(R.string.on_this_phone)) {
            Cell { Note(stringResource(R.string.models_note)) }
            for (model in SpeechModel.entries) ModelRow(model)
        }
        Group(stringResource(R.string.online)) {
            Cell { Note(stringResource(R.string.online_note)) }
            OnlineKeys()
        }
    }
}

@Composable
private fun ModelRow(model: SpeechModel) {
    val context = LocalContext.current
    val models = context.app.models
    val ready by models.ready.collectAsStateWithLifecycle()
    val tasks by Work.tasks.collectAsStateWithLifecycle()
    val key = "model-${model.name}"
    val task = tasks[key]
    val name = stringResource(model.label)
    Cell {
        Text(name, style = MaterialTheme.typography.titleMedium)
        Note(stringResource(model.note))
        if (model == SpeechModel.WORLD && remember { memory(context) } < 3.7e9) Note(stringResource(R.string.little_memory))
        task?.error?.let { Text(describe(context, it), color = MaterialTheme.colorScheme.error) }
        when {
            task != null && task.error == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                LinearProgressIndicator({ task.progress }, Modifier.weight(1f))
                Text("${(task.progress * 100).toInt()}%", Modifier.padding(start = 12.dp))
                TextButton({ Work.cancel(key) }) { Text(stringResource(R.string.cancel)) }
            }
            model in ready -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.installed), Modifier.weight(1f), color = MaterialTheme.colorScheme.primary)
                TextButton({ models.delete(model) }) { Text(stringResource(R.string.remove)) }
            }
            else -> {
                val title = stringResource(R.string.downloading, name)
                FilledTonalButton({ Work.start(context, key, title) { report -> models.download(model, report) } }) {
                    Text(stringResource(R.string.download, megabytes(model.bytes)))
                }
            }
        }
    }
}

private fun memory(context: Context): Long =
    ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.totalMem

@Composable
private fun OnlineKeys() {
    val context = LocalContext.current
    val keys = remember { Keys(context) }
    var savedKey by remember { mutableStateOf(keys.openAiKey) }
    // Deliberately not saved across a rotation, which would write the key to disk unencrypted.
    var typedKey by remember { mutableStateOf("") }
    var model by remember { mutableStateOf(keys.smoothingModel) }
    var project by remember { mutableStateOf(keys.googleKey?.let(GoogleAccount::parse)?.projectId) }
    var badFile by remember { mutableStateOf(false) }
    val chooseFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { file ->
        if (file == null) return@rememberLauncherForActivityResult
        val json = readSmallFile(context, file)
        val account = json?.let(GoogleAccount::parse)
        badFile = account == null
        if (account != null) {
            keys.googleKey = json
            project = account.projectId
        }
    }

    Cell {
        Text("OpenAI", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(
            typedKey, { typedKey = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.openai_key)) },
            supportingText = { Text(savedKey?.let { stringResource(R.string.key_saved, it.takeLast(4)) } ?: stringResource(R.string.openai_key_note)) },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password), singleLine = true,
        )
        OutlinedTextField(
            model, { model = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.smoothing_model)) },
            supportingText = { Text(stringResource(R.string.smoothing_model_note)) },
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii), singleLine = true,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({
                cleanKey(typedKey).takeIf { it.isNotEmpty() }?.let { keys.openAiKey = it; savedKey = it }
                typedKey = ""
                keys.smoothingModel = cleanKey(model)
                model = keys.smoothingModel
            }) { Text(stringResource(R.string.save)) }
            if (savedKey != null) TextButton({ keys.openAiKey = null; savedKey = null }) { Text(stringResource(R.string.remove_key)) }
        }
    }
    Cell {
        Text("Google", style = MaterialTheme.typography.titleMedium)
        Note(stringResource(R.string.google_note))
        if (badFile) Text(stringResource(R.string.google_bad_file), color = MaterialTheme.colorScheme.error)
        project?.let { Text(stringResource(R.string.google_saved, it)) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // Some file apps don't recognize JSON, so every file can be chosen and is checked afterwards.
            FilledTonalButton({ chooseFile.launch(arrayOf("*/*")) }) { Text(stringResource(R.string.google_choose_file)) }
            if (project != null) TextButton({ keys.googleKey = null; project = null }) { Text(stringResource(R.string.remove_key)) }
        }
    }
}

/** Key files are about 2 KB, so anything big is certainly the wrong file. */
private fun readSmallFile(context: Context, file: Uri): String? = try {
    context.contentResolver.openInputStream(file)?.use { input ->
        val buffer = ByteArray(64 * 1024)
        var size = 0
        while (size < buffer.size) {
            val count = input.read(buffer, size, buffer.size - size)
            if (count < 0) break
            size += count
        }
        String(buffer, 0, size)
    }
} catch (e: IOException) {
    null
} catch (e: SecurityException) {
    null
}

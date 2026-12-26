package com.seda.recorder.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seda.recorder.R
import com.seda.recorder.Work
import com.seda.recorder.app
import com.seda.recorder.library.Line
import com.seda.recorder.library.Recording
import com.seda.recorder.library.Transcript
import com.seda.recorder.library.TranscriptStore
import com.seda.recorder.play.Playback
import com.seda.recorder.speech.Engine
import com.seda.recorder.speech.Language
import com.seda.recorder.speech.Transcriber
import com.seda.recorder.speech.describe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun TranscriptTab(recording: Recording, position: () -> Float, onSeek: (Float) -> Unit, onModels: () -> Unit) {
    val context = LocalContext.current
    val changes by TranscriptStore.changes.collectAsStateWithLifecycle()
    val stored by produceState<Pair<Boolean, Transcript?>>(false to null, recording.id, changes) {
        value = true to withContext(Dispatchers.IO) { TranscriptStore(context).load(recording.id) }
    }
    val tasks by Work.tasks.collectAsStateWithLifecycle()
    val key = "transcript-${recording.id}"
    val task = tasks[key]
    var choosing by remember { mutableStateOf(false) }
    val transcript = stored.second

    if (task != null && task.error == null) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 20.dp), Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.transcribing, (task.progress * 100).toInt()))
            LinearProgressIndicator({ task.progress }, Modifier.fillMaxWidth())
            TextButton({ Work.cancel(key) }) { Text(stringResource(R.string.cancel)) }
        }
        return
    }
    Column(Modifier.fillMaxSize()) {
        task?.error?.let { Text(describe(context, it), Modifier.padding(top = 12.dp), color = MaterialTheme.colorScheme.error) }
        if (transcript != null) {
            TranscriptText(recording, transcript, position, onSeek) { choosing = true }
        } else if (stored.first) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(16.dp),
                Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
            ) {
                Text(stringResource(R.string.transcript_intro), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                Button({ choosing = true }) {
                    SmallIcon(R.drawable.ic_text)
                    Text(stringResource(R.string.make_transcript), Modifier.padding(start = 8.dp))
                }
            }
        }
    }
    val title = stringResource(R.string.transcript_of, recording.name)
    if (choosing) TranscriptSheet({ choosing = false }, onModels) { language, engine, smooth ->
        choosing = false
        Work.start(context, key, title) { report ->
            Transcriber(context.app).transcribe(recording, language, engine, smooth, report)
        }
    }
}

/** Persian, Kurdish and Arabic run from right to left, whatever language the phone is set to. */
private val anyDirection = TextStyle(textDirection = TextDirection.Content)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TranscriptText(recording: Recording, transcript: Transcript, position: () -> Float, onSeek: (Float) -> Unit, onRedo: () -> Unit) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var smoothed by remember(transcript.smoothed != null) { mutableStateOf(transcript.smoothed != null) }
    var editing by remember { mutableStateOf<Int?>(null) }
    val now by remember(transcript) { derivedStateOf { transcript.lines.indexOfLast { it.start <= position() + 0.05f } } }
    val text = if (smoothed) transcript.smoothed.orEmpty() else transcript.text

    Row(Modifier.padding(top = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        if (transcript.smoothed != null) {
            Pill(smoothed, stringResource(R.string.smoothed)) { smoothed = true }
            Pill(!smoothed, stringResource(R.string.with_times)) { smoothed = false }
            Spacer(Modifier.weight(1f))
        } else {
            Text(stringResource(R.string.transcript_hint), Modifier.weight(1f).padding(start = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        Box {
            IconButton({ menu = true }) { Icon(painterResource(R.drawable.ic_more), stringResource(R.string.more)) }
            DropdownMenu(menu, { menu = false }, shape = MaterialTheme.shapes.medium) {
                @Composable
                fun Item(label: Int, action: () -> Unit) = DropdownMenuItem({ Text(stringResource(label)) }, { menu = false; action() })
                Item(R.string.copy_text) { copy(context, text) }
                Item(R.string.share_txt) { shareText(context, "${recording.name}.txt", "text/plain", text.toByteArray()) }
                Item(R.string.share_srt) { shareText(context, "${recording.name}.srt", "application/x-subrip", transcript.toSrt().toByteArray()) }
                Item(R.string.make_again, onRedo)
            }
        }
    }
    if (smoothed) {
        SelectionContainer(Modifier.verticalScroll(rememberScrollState())) {
            Text(text, Modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(listEnd()), style = MaterialTheme.typography.bodyLarge.merge(anyDirection))
        }
    } else {
        val list = rememberLazyListState()
        val playing = Playback.state.collectAsStateWithLifecycle().value.playing
        // Follows the voice, unless the user is looking somewhere else.
        LaunchedEffect(now, playing) { if (playing && now >= 0 && !list.isScrollInProgress) list.animateScrollToItem((now - 1).coerceAtLeast(0)) }
        LazyColumn(Modifier.fillMaxSize(), list, listEnd()) {
            itemsIndexed(transcript.lines) { index, line ->
                val colors = MaterialTheme.colorScheme
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(if (index == now) colors.primaryContainer else Color.Transparent)
                        .combinedClickable(onLongClick = { editing = index }) { onSeek(line.start) }.padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(clock(line.start), style = MaterialTheme.typography.labelMedium, color = if (index == now) colors.onPrimaryContainer else colors.primary)
                    Text(
                        line.text, Modifier.fillMaxWidth(), color = if (index == now) colors.onPrimaryContainer else colors.onSurface,
                        style = MaterialTheme.typography.bodyLarge.merge(anyDirection),
                    )
                }
            }
        }
    }
    editing?.let { index ->
        var words by remember { mutableStateOf(transcript.lines[index].text) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(stringResource(R.string.correct_text)) },
            text = { OutlinedTextField(words, { words = it }, textStyle = MaterialTheme.typography.bodyLarge.merge(anyDirection)) },
            confirmButton = {
                TextButton({
                    val lines: List<Line> = transcript.lines.mapIndexed { i, line -> if (i == index) line.copy(text = words.trim()) else line }.filter { it.text.isNotEmpty() }
                    TranscriptStore(context).save(recording.id, transcript.copy(lines = lines))
                    editing = null
                }) { Text(stringResource(R.string.save)) }
            },
            dismissButton = { TextButton({ editing = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

private fun copy(context: Context, text: String) =
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(null, text))

@Composable
fun LanguageChips() {
    val store = LocalContext.current.app.options
    val options by store.options.collectAsStateWithLifecycle()
    Chips(stringResource(R.string.spoken_language), Language.entries.map { it to stringResource(it.label) }, options.language) { language -> store.change { it.copy(language = language) } }
}

@Composable
private fun TranscriptSheet(onClose: () -> Unit, onModels: () -> Unit, onStart: (Language, Engine, Boolean) -> Unit) {
    val context = LocalContext.current
    val store = context.app.options
    val options by store.options.collectAsStateWithLifecycle()
    val ready by context.app.models.ready.collectAsStateWithLifecycle()
    val keys = remember { com.seda.recorder.speech.Keys(context) }
    val openAi = remember { keys.openAiKey != null }
    val google = remember { keys.googleKey != null }
    Sheet(stringResource(R.string.make_transcript), onClose) {
        Group { LanguageChips() }
        Group(stringResource(R.string.made_by)) {
            RadioRow(stringResource(R.string.engine_phone), stringResource(R.string.engine_phone_note), options.engine == Engine.PHONE) { store.change { it.copy(engine = Engine.PHONE) } }
            RadioRow(stringResource(R.string.engine_openai), stringResource(if (openAi) R.string.engine_online_note else R.string.engine_needs_key), options.engine == Engine.OPENAI) {
                store.change { it.copy(engine = Engine.OPENAI) }
            }
            RadioRow(stringResource(R.string.engine_google), stringResource(if (google) R.string.engine_online_note else R.string.engine_needs_key), options.engine == Engine.GOOGLE) {
                store.change { it.copy(engine = Engine.GOOGLE) }
            }
        }
        Group { SwitchRow(stringResource(R.string.smooth), stringResource(if (openAi) R.string.smooth_note else R.string.smooth_needs_key), options.smooth && openAi, openAi) { on -> store.change { it.copy(smooth = on) } } }

        val missing = when (options.engine) {
            Engine.PHONE -> options.language.model !in ready
            Engine.OPENAI -> !openAi
            Engine.GOOGLE -> !google
        }
        if (missing) {
            val model = options.language.model
            Text(
                if (options.engine == Engine.PHONE) stringResource(R.string.model_missing, stringResource(model.label), megabytes(model.bytes)) else stringResource(R.string.key_missing),
                Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            BigButton(R.string.set_up) { onClose(); onModels() }
        } else {
            BigButton(R.string.start) { onStart(options.language, options.engine, options.smooth && openAi) }
        }
    }
}

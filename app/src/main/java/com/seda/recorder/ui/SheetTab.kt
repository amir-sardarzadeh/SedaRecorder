package com.seda.recorder.ui

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seda.recorder.R
import com.seda.recorder.Work
import com.seda.recorder.app
import com.seda.recorder.library.Recording
import com.seda.recorder.library.Scores
import com.seda.recorder.library.SheetState
import com.seda.recorder.play.Playback
import com.seda.recorder.score.Kind
import com.seda.recorder.score.Level
import com.seda.recorder.score.Part
import com.seda.recorder.score.Score
import com.seda.recorder.score.Stage
import com.seda.recorder.score.musicXml
import com.seda.recorder.score.scoreMidi
import com.seda.recorder.score.summarize
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

val Kind.label get() = when (this) {
    Kind.AUTO -> R.string.kind_auto; Kind.PIANO -> R.string.piano; Kind.MELODY -> R.string.kind_melody; Kind.INSTRUMENTS -> R.string.kind_instruments; Kind.SONG -> R.string.kind_song
}
val Kind.note get() = when (this) {
    Kind.AUTO -> R.string.kind_auto_note; Kind.PIANO -> R.string.kind_piano_note; Kind.MELODY -> R.string.kind_melody_note; Kind.INSTRUMENTS -> R.string.kind_instruments_note; Kind.SONG -> R.string.kind_song_note
}
val Stage.label get() = when (this) {
    Stage.LISTENING -> R.string.stage_listening; Stage.BEAT -> R.string.stage_beat; Stage.SEPARATING -> R.string.stage_separating; Stage.NOTES -> R.string.stage_notes
}
private val Level.label get() = when (this) {
    Level.EASY -> R.string.level_easy; Level.MEDIUM -> R.string.level_medium; Level.HARD -> R.string.level_hard; Level.EXPERT -> R.string.level_expert
}

/** The sheet of a recording, which stays up to date. Null until it is known whether there is one. */
@Composable
fun sheetOf(recording: Recording): SheetState? {
    val scores = LocalContext.current.app.scores
    LaunchedEffect(recording.id, recording.name) { scores.load(recording.id, recording.name) }
    val flow = remember(recording.id) { scores.of(recording.id) }
    return flow.collectAsStateWithLifecycle(scores.now(recording.id)).value
}

/** Below the player: writes the sheet, tells about it, and leads to it. */
@Composable
fun SheetTab(recording: Recording, onOpen: () -> Unit) {
    val state = sheetOf(recording)
    val tasks by Work.tasks.collectAsStateWithLifecycle()
    val task = tasks[Scores.key(recording.id)]
    var again by rememberSaveable(recording.id) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(listEnd()), Arrangement.spacedBy(12.dp)) {
        when {
            task != null && task.error == null -> Listening(recording, task.progress)
            state == null -> {}
            state.score != null && !again -> Card(recording, state.score, onOpen) { again = true }
            else -> Ask(recording, task != null, if (state.score != null) ({ again = false }) else null) { again = false }
        }
    }
}

@Composable
private fun Listening(recording: Recording, progress: Float) {
    val stages by LocalContext.current.app.scores.stages.collectAsStateWithLifecycle()
    // In the last moment there is no stage any more, and the one before stays.
    var stage by remember { mutableStateOf(Stage.LISTENING) }
    LaunchedEffect(stages) { stages[recording.id]?.let { stage = it } }
    Column(Modifier.fillMaxWidth().padding(vertical = 20.dp, horizontal = 8.dp), Arrangement.spacedBy(14.dp), Alignment.CenterHorizontally) {
        Text(stringResource(stage.label), style = MaterialTheme.typography.titleMedium)
        LinearProgressIndicator({ progress }, Modifier.fillMaxWidth())
        Note(stringResource(R.string.sheet_wait))
        TextButton({ Work.cancel(Scores.key(recording.id)) }) { Text(stringResource(R.string.cancel)) }
    }
}

/** Asks what is playing before the app listens. Most people can leave it at "find out". */
@Composable
private fun Ask(recording: Recording, failed: Boolean, onCancel: (() -> Unit)?, onStart: () -> Unit) {
    val app = LocalContext.current.app
    var kind by rememberSaveable { mutableStateOf(Kind.AUTO) }
    val playback by Playback.state.collectAsStateWithLifecycle()
    val start = playback.loopStart
    val end = playback.loopEnd
    var part by rememberSaveable { mutableStateOf(true) }
    BigButton(R.string.write_sheet) {
        if (part && start != null && end != null) app.scores.write(recording, kind, start, end) else app.scores.write(recording, kind)
        onStart()
    }
    if (failed) Text(stringResource(R.string.sheet_failed), Modifier.padding(horizontal = 8.dp), color = MaterialTheme.colorScheme.error)
    if (recording.seconds > Scores.LONGEST && !(part && end != null)) Note(stringResource(R.string.sheet_long, (Scores.LONGEST / 60).toInt()), Modifier.padding(horizontal = 8.dp))
    Group {
        if (start != null && end != null) SwitchRow(stringResource(R.string.only_part), "${clock(start)} – ${clock(end)}", part) { part = it }
        Chips(stringResource(R.string.what_plays), Kind.entries.map { it to stringResource(it.label) }, kind, stringResource(kind.note)) { kind = it }
    }
    Note(stringResource(R.string.sheet_intro), Modifier.padding(horizontal = 8.dp))
    if (onCancel != null) TextButton(onCancel, Modifier.fillMaxWidth()) { Text(stringResource(R.string.cancel)) }
}

@Composable
private fun Card(recording: Recording, score: Score, onOpen: () -> Unit, onAgain: () -> Unit) {
    if (score.notes.isEmpty()) {
        Note(stringResource(R.string.sheet_empty), Modifier.padding(8.dp))
        OutlinedButton(onAgain, Modifier.fillMaxWidth()) { Text(stringResource(R.string.listen_again)) }
        return
    }
    val summary = remember(score) { summarize(score) }
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
        Button(onOpen, Modifier.weight(1f).heightIn(min = 52.dp)) {
            Icon(painterResource(R.drawable.ic_sheet), null)
            Text(stringResource(R.string.open_sheet), Modifier.padding(start = 8.dp), style = MaterialTheme.typography.titleMedium)
        }
        ShareSheetButton(recording.name, score, true)
    }
    Group {
        Cell {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(keyName(score), style = MaterialTheme.typography.titleLarge)
                    Note(
                        if (score.free) stringResource(R.string.free_rhythm)
                        else "${score.meter.top}/${score.meter.bottom} · ${stringResource(R.string.bpm, score.bpm.roundToInt())} · ${pluralStringResource(R.plurals.bars, score.bars.size, score.bars.size)}",
                    )
                }
                Text(clock(summary.seconds), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            }
        }
        for (hand in summary.hands) Cell {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val name = when { hand.staff.part == Part.VOICE -> R.string.singer; summary.hands.count { it.staff.part != Part.VOICE } < 2 -> R.string.tune; hand.staff.hand == 1 -> R.string.left_hand; else -> R.string.right_hand }
                Text(stringResource(name), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Note("${pluralStringResource(R.plurals.notes, hand.count, hand.count)} · ${hand.lowest.name}${hand.lowest.octave} – ${hand.highest.name}${hand.highest.octave}")
            }
        }
        Cell {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.difficulty), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Note(stringResource(summary.level.label) + if (summary.hardest > 0) " · " + stringResource(R.string.hardest_bar, summary.hardest) else "")
            }
            if (score.sections.isNotEmpty()) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.sections), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Text(score.sections.joinToString("  ") { it.text }, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
    OutlinedButton(onAgain, Modifier.fillMaxWidth()) { Text(stringResource(R.string.listen_again)) }
}

@Composable
fun keyName(score: Score) = score.key.name.replaceFirstChar { it.uppercase() }

/** The ways out of the app: a page to print, files for other music programs, and a picture. */
private enum class SheetFile(val label: Int, val note: Int, val extension: String, val mime: String) {
    PDF(R.string.share_pdf, R.string.share_pdf_note, "pdf", "application/pdf"),
    PICTURE(R.string.share_picture, R.string.share_picture_note, "png", "image/png"),
    XML(R.string.share_xml, R.string.share_xml_note, "musicxml", "application/vnd.recordare.musicxml+xml"),
    MIDI(R.string.share_midi_file, R.string.share_midi_note, "mid", "audio/midi"),
}

@Composable
fun ShareSheetButton(name: String, score: Score, big: Boolean) {
    val context = LocalContext.current
    val painter = rememberScorePainter()
    var open by remember { mutableStateOf(false) }
    val words = ScorePainter.Words(stringResource(R.string.free_rhythm), stringResource(R.string.written_by))
    Box {
        if (big) OutlinedButton({ open = true }, Modifier.heightIn(min = 52.dp)) { Icon(painterResource(R.drawable.ic_share), null); Text(stringResource(R.string.pdf_and_more), Modifier.padding(start = 8.dp)) }
        else IconButton({ open = true }) { Icon(painterResource(R.drawable.ic_share), stringResource(R.string.share)) }
        DropdownMenu(open, { open = false }, shape = MaterialTheme.shapes.medium) {
            for (file in SheetFile.entries) DropdownMenuItem({
                Column(Modifier.padding(vertical = 4.dp)) { Text(stringResource(file.label)); Text(stringResource(file.note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }, { open = false; send(context, name, score, file, painter, words, false) }, trailingIcon = {
                IconButton({ open = false; send(context, name, score, file, painter, words, true) }) { Icon(painterResource(R.drawable.ic_download), stringResource(R.string.save_file, stringResource(file.label))) }
            })
        }
    }
}

private fun send(context: Context, name: String, score: Score, file: SheetFile, painter: ScorePainter, words: ScorePainter.Words, save: Boolean) {
    context.app.scope.launch {
        try {
            val bytes = withContext(Dispatchers.Default) {
                when (file) {
                    SheetFile.PDF -> painter.pdf(score, words)
                    SheetFile.PICTURE -> painter.picture(score, words)
                    SheetFile.XML -> musicXml(score).toByteArray()
                    SheetFile.MIDI -> scoreMidi(score)
                }
            }
            val title = "$name.${file.extension}"
            if (!save) return@launch shareText(context, title, file.mime, bytes)
            withContext(Dispatchers.IO) { saveToDownloads(context, title, file.mime, bytes) }
            Toast.makeText(context, context.getString(R.string.saved_downloads, title), Toast.LENGTH_LONG).show()
        } catch (e: java.io.IOException) {
            Toast.makeText(context, R.string.sheet_failed, Toast.LENGTH_LONG).show()
        }
    }
}

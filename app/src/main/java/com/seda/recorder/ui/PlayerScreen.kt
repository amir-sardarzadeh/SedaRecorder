package com.seda.recorder.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seda.recorder.R
import com.seda.recorder.app
import com.seda.recorder.files.FileType
import com.seda.recorder.library.Drawing
import com.seda.recorder.library.Edit
import com.seda.recorder.library.Part
import com.seda.recorder.library.Recording
import com.seda.recorder.library.SoundMap
import com.seda.recorder.play.Playback
import com.seda.recorder.play.PlaybackState
import com.seda.recorder.sound.HeldNote
import com.seda.recorder.sound.NoteStyle
import com.seda.recorder.sound.Notes
import com.seda.recorder.sound.heldNotes
import com.seda.recorder.sound.midiFile
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Info(val label: Int) { TEXT(R.string.tab_text), NOTES(R.string.tab_notes), SHEET(R.string.tab_sheet), MARKERS(R.string.tab_markers) }

@Composable
fun PlayerScreen(id: Long, onBack: () -> Unit, onOpen: (Long) -> Unit, onEq: () -> Unit, onModels: () -> Unit, onWatch: () -> Unit, onSheet: () -> Unit) {
    val context = LocalContext.current
    val app = context.app
    val library = app.library
    val recordings by library.recordings.collectAsStateWithLifecycle()
    val recording = recordings?.firstOrNull { it.id == id }
    if (recording == null) {
        // Either so new that the list doesn't have it yet, or it was deleted a moment ago.
        LaunchedEffect(id) {
            library.reload()
            if (library.find(id) == null) onBack()
        }
        return
    }
    val options by app.options.options.collectAsStateWithLifecycle()
    val state by Playback.state.collectAsStateWithLifecycle()
    var drawing by remember(id) { mutableStateOf(Drawing()) }
    var needle by remember(id) { mutableFloatStateOf(0f) }
    val length = maxOf(drawing.map?.seconds ?: 0f, recording.seconds, 0.1f)
    val window = remember(id, length) { TimeWindow(length) }
    val sheet = sheetOf(recording)
    var tab by rememberSaveable { mutableStateOf(Info.TEXT) }
    var pictures by rememberSaveable { mutableStateOf(true) }

    LaunchedEffect(id) {
        Playback.open(recording)
        needle = Playback.seconds
        app.maps.draw(id, recording.uri).collect { drawing = it }
    }
    LaunchedEffect(state.playing) {
        while (state.playing) withFrameNanos {
            needle = Playback.seconds
            window.follow(needle)
        }
        needle = Playback.seconds
    }
    fun seek(to: Float) {
        needle = to.coerceIn(0f, length)
        Playback.seek(needle)
    }

    val sound = @Composable { modifier: Modifier ->
        RecordingBoxes(
            drawing, window, { needle }, ::seek, recording.details.markers, state.loopStart to state.loopEnd,
            options.playerView, { view -> app.options.change { it.copy(playerView = view) } }, options.notes, sheet?.score?.takeIf { it.notes.isNotEmpty() }, state.playing, modifier,
        )
    }
    val boxes = @Composable { modifier: Modifier ->
        if (!recording.video) sound(modifier) else Column(modifier, Arrangement.spacedBy(8.dp)) {
            Choice(listOf(true to stringResource(R.string.view_video), false to stringResource(R.string.view_sound)), pictures, Modifier.fillMaxWidth()) { pictures = it }
            if (pictures) VideoBox(id, { needle }, onWatch, Modifier.fillMaxWidth().weight(1f)) else sound(Modifier.fillMaxWidth().weight(1f))
        }
    }
    val controls = @Composable {
        Column(Modifier.padding(vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
            Transport(recording, needle, length, state, ::seek)
            Tools(state, onEq)
        }
    }
    val info = @Composable { modifier: Modifier ->
        Surface(modifier, MaterialTheme.shapes.extraLarge.copy(bottomStart = CornerSize(0), bottomEnd = CornerSize(0)), MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp)) {
                Choice(Info.entries.map { it to stringResource(it.label) }, tab) { tab = it }
                when (tab) {
                    Info.TEXT -> TranscriptTab(recording, { needle }, ::seek, onModels)
                    Info.NOTES -> NotesTab(recording, drawing.map.takeIf { drawing.done }, options.notes, ::seek)
                    Info.SHEET -> SheetTab(recording, onSheet)
                    Info.MARKERS -> MarkersTab(recording, { needle }, ::seek)
                }
            }
        }
    }

    Page(recording.name, onBack, actions = { PlayerMenu(recording, onBack, onOpen) }, toBottom = true) { modifier ->
        BoxWithConstraints(modifier.fillMaxSize()) {
            if (maxWidth > maxHeight && maxHeight < 560.dp) {
                Row(Modifier.padding(horizontal = 12.dp), Arrangement.spacedBy(16.dp)) {
                    boxes(Modifier.weight(1f).fillMaxHeight().padding(bottom = 8.dp).windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)))
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        controls()
                        info(Modifier.weight(1f))
                    }
                }
            } else {
                Column {
                    boxes(Modifier.padding(horizontal = 12.dp).fillMaxWidth().weight(if (recording.video) 1.6f else 1.2f))
                    Box(Modifier.padding(horizontal = 12.dp)) { controls() }
                    info(Modifier.fillMaxWidth().weight(1f))
                }
            }
        }
    }
}

/** The room that a list keeps free below its last line. */
@Composable
fun listEnd() = PaddingValues(top = 8.dp, bottom = 16.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding())

@Composable
private fun Transport(recording: Recording, seconds: Float, length: Float, state: PlaybackState, onSeek: (Float) -> Unit) = Column {
    val app = LocalContext.current.app
    var speeds by remember { mutableStateOf(false) }
    val tabular = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum")
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).clearAndSetSemantics {}) {
        Text(clock(seconds, tenths = true), style = tabular)
        if (state.failed) Text(stringResource(R.string.cannot_play), Modifier.weight(1f).padding(horizontal = 8.dp), color = MaterialTheme.colorScheme.error)
        else Box(Modifier.weight(1f))
        Text(clock(length), style = tabular, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        val changed = state.speed != 1f || state.shift != 0
        val spoken = stringResource(R.string.speed_chip, speedText(state.speed))
        Box(
            Modifier.size(56.dp).clip(CircleShape).background(if (changed) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                .clickable(role = Role.Button) { speeds = true }.semantics(mergeDescendants = true) { contentDescription = spoken },
            Alignment.Center,
        ) {
            Column(Modifier.clearAndSetSemantics {}, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(speedText(state.speed), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                if (state.shift != 0) Text((if (state.shift > 0) "+" else "") + state.shift, style = MaterialTheme.typography.labelSmall)
            }
        }
        Jump(R.drawable.ic_replay, stringResource(R.string.jump_back, Playback.JUMP)) { onSeek(Playback.seconds - Playback.JUMP) }
        FilledIconButton(Playback::toggle, Modifier.size(68.dp)) {
            Icon(painterResource(if (state.playing) R.drawable.ic_pause else R.drawable.ic_play), stringResource(if (state.playing) R.string.pause else R.string.play), Modifier.size(32.dp))
        }
        Jump(R.drawable.ic_forward, stringResource(R.string.jump_ahead, Playback.JUMP)) { onSeek(Playback.seconds + Playback.JUMP) }
        IconButton(
            { val at = Playback.seconds; app.scope.launch { app.library.changeDetails(recording.id) { d -> d.copy(markers = (d.markers + at).sorted()) } } }, Modifier.size(56.dp),
        ) { Icon(painterResource(R.drawable.ic_flag), stringResource(R.string.marker)) }
    }
    if (speeds) SpeedSheet { speeds = false }
}

/** An arrow in a circle around the number of seconds. */
@Composable
private fun Jump(icon: Int, label: String, onClick: () -> Unit) = IconButton(onClick, Modifier.size(56.dp)) {
    Box(contentAlignment = Alignment.Center) {
        Icon(painterResource(icon), label, Modifier.size(38.dp))
        val size = with(LocalDensity.current) { 10.dp.toSp() }
        Text(Playback.JUMP.toString(), Modifier.padding(top = 2.dp).clearAndSetSemantics {}, fontSize = size, lineHeight = size, fontWeight = FontWeight.Bold)
    }
}

fun speedText(speed: Float) = "%.2f".format(Locale.ROOT, speed).trimEnd('0').trimEnd('.') + "×"

@Composable
private fun Tools(state: PlaybackState, onEq: () -> Unit) = Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
    val start = state.loopStart
    val end = state.loopEnd
    val loop = when {
        start == null -> stringResource(R.string.loop_start)
        end == null -> stringResource(R.string.loop_end)
        else -> "${clock(start)} – ${clock(end)}"
    }
    Tool(R.drawable.ic_loop, loop, start != null, Playback::nextLoopPoint)
    Tool(R.drawable.ic_eq, stringResource(R.string.equalizer), state.eq.active, onEq)
    Tool(R.drawable.ic_skip, stringResource(R.string.skip_silence), state.skipSilence) { Playback.setSkipSilence(!state.skipSilence) }
    Tool(R.drawable.ic_repeat, stringResource(R.string.repeat), state.repeat) { Playback.setRepeat(!state.repeat) }
}

@Composable
private fun RowScope.Tool(icon: Int, label: String, on: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val back by animateColorAsState(if (on) colors.primary else colors.surfaceContainerLow, label = "tool")
    Surface(onClick, Modifier.weight(1f).semantics { selected = on }, shape = RoundedCornerShape(18.dp), color = back, contentColor = if (on) colors.onPrimary else colors.onSurface) {
        Column(Modifier.padding(horizontal = 6.dp, vertical = 9.dp), Arrangement.spacedBy(3.dp), Alignment.CenterHorizontally) {
            Icon(painterResource(icon), null, Modifier.size(20.dp), if (on) colors.onPrimary else colors.primary)
            FitText(label, MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun SpeedSheet(onClose: () -> Unit) = Sheet(stringResource(R.string.speed), onClose) {
    val state by Playback.state.collectAsStateWithLifecycle()
    Group {
        // Snaps to steps of 0.05, which is as finely as anyone can hear.
        Labelled(stringResource(R.string.speed), speedText(state.speed)) {
            Slider(speedToSlider(state.speed), { Playback.setSpeed((sliderToSpeed(it) * 20).roundToInt() / 20f) })
        }
        Chips(null, listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f, 4f).map { it to speedText(it) }, state.speed, onSelect = Playback::setSpeed)
    }
    Group {
        Labelled(stringResource(R.string.pitch), stringResource(R.string.semitones, (if (state.shift > 0) "+" else "") + state.shift)) {
            Slider(state.shift.toFloat(), { Playback.setShift(it.roundToInt()) }, valueRange = -12f..12f)
        }
        Cell { Note(stringResource(R.string.pitch_note)) }
    }
}

// The middle of the slider is normal speed; each side is a doubling twice over.
private fun speedToSlider(speed: Float) = (kotlin.math.log2(speed) + 2) / 4
private fun sliderToSpeed(value: Float) = Math.pow(2.0, value * 4.0 - 2).toFloat()

@Composable
private fun PlayerMenu(recording: Recording, onBack: () -> Unit, onOpen: (Long) -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val app = context.app
    val state by Playback.state.collectAsStateWithLifecycle()
    val options by app.options.options.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var export by remember { mutableStateOf<Pair<String, Edit>?>(null) }
    val change = rememberWriteAccess()

    val type = FileType.entries.firstOrNull { it.extension == recording.extension }
    val format = options.format.let { if (type == null) it else it.copy(type = type).valid() }
    val markers = recording.details.markers
    fun edit(name: Int, parts: List<Part>) = Edit(resources.getString(name, recording.name), parts, format, video = recording.video)

    IconButton({ share(context, listOf(recording)) }) { Icon(painterResource(R.drawable.ic_share), stringResource(R.string.share)) }
    Box {
        IconButton({ open = true }) { Icon(painterResource(R.drawable.ic_more), stringResource(R.string.more)) }
        DropdownMenu(open, { open = false }, shape = MaterialTheme.shapes.medium) {
            @Composable
            fun Item(text: Int, icon: Int, enabled: Boolean = true, action: () -> Unit) =
                DropdownMenuItem({ Text(stringResource(text)) }, { open = false; action() }, leadingIcon = { SmallIcon(icon) }, enabled = enabled)

            val start = state.loopStart
            val end = state.loopEnd
            val selected = start != null && end != null
            Item(R.string.rename, R.drawable.ic_edit) { renaming = true }
            Item(R.string.keep_part, R.drawable.ic_cut, selected) {
                export = resources.getString(R.string.keep_part) to edit(R.string.part_name, listOf(Part(recording.uri, start!!, end!!, markers)))
            }
            Item(R.string.cut_part, R.drawable.ic_cut, selected) {
                val parts = listOf(Part(recording.uri, 0f, start!!, markers), Part(recording.uri, end!!, recording.seconds, markers)).filter { it.seconds > 0.05f }
                export = resources.getString(R.string.cut_part) to edit(R.string.cut_name, parts)
            }
            if (!selected) DropdownMenuItem({ Text(stringResource(R.string.select_first), style = MaterialTheme.typography.bodySmall) }, {}, enabled = false)
            Item(R.string.convert, R.drawable.ic_repeat) {
                export = resources.getString(R.string.convert) to edit(R.string.copy_name, listOf(Part(recording.uri, 0f, recording.seconds, markers)))
            }
            Item(R.string.delete, R.drawable.ic_delete) { deleting = true }
        }
    }
    if (renaming) RenameDialog(recording) { renaming = false }
    if (deleting) DeleteDialog(listOf(recording), { deleting = false }) {
        deleting = false
        Playback.close()
        change(listOf(recording)) { app.library.moveToTrash(it) }
        onBack()
    }
    export?.let { (title, edit) -> ExportSheet(edit, title, { export = null }) { id -> export = null; onOpen(id) } }
}

@Composable
private fun NotesTab(recording: Recording, map: SoundMap?, style: NoteStyle, onSeek: (Float) -> Unit) {
    val context = LocalContext.current
    var notes by remember(map) { mutableStateOf<List<HeldNote>?>(null) }
    LaunchedEffect(map) {
        if (map != null) notes = withContext(Dispatchers.Default) { heldNotes(map.pitches(), 0.02f) }
    }
    val found = notes ?: return
    val tuning = Notes.midi(440f, style.a4) - 69
    if (found.isEmpty()) return Empty(R.drawable.ic_fork, stringResource(R.string.no_notes), Modifier.verticalScroll(rememberScrollState()))
    LazyColumn(Modifier.fillMaxSize(), contentPadding = listEnd()) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(
                        R.string.voice_range, Notes.nearestMidi(found.minOf { it.midi } + tuning, style).label,
                        Notes.nearestMidi(found.maxOf { it.midi } + tuning, style).label, found.size,
                    ),
                    Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton({ shareText(context, "${recording.name}.mid", "audio/midi", midiFile(found, tuning)) }) { Text(stringResource(R.string.share_midi)) }
            }
        }
        items(found) { note ->
            val name = Notes.nearestMidi(note.midi + tuning, style)
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onSeek(note.start) }.padding(horizontal = 8.dp, vertical = 10.dp), Arrangement.spacedBy(16.dp)) {
                Text(clock(note.start, tenths = true), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(name.label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Text("${if (name.cents > 0.5f) "+" else ""}${name.cents.roundToInt()}¢", color = if (abs(name.cents) <= 15) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary)
                Text("%.1f s".format(Locale.ROOT, note.end - note.start), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun MarkersTab(recording: Recording, position: () -> Float, onSeek: (Float) -> Unit) {
    val app = LocalContext.current.app
    val markers = recording.details.markers
    if (markers.isEmpty()) return Empty(R.drawable.ic_flag, stringResource(R.string.no_markers), Modifier.verticalScroll(rememberScrollState()))
    LazyColumn(Modifier.fillMaxSize(), contentPadding = listEnd()) {
        items(markers.size) { index ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onSeek(markers[index]) }.padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_flag), null, Modifier.size(18.dp), MaterialTheme.colorScheme.primary)
                Text(stringResource(R.string.marker_at, index + 1, clock(markers[index], tenths = true)), Modifier.weight(1f).padding(start = 12.dp))
                IconButton({ app.scope.launch { app.library.changeDetails(recording.id) { it.copy(markers = it.markers - markers[index]) } } }) {
                    Icon(painterResource(R.drawable.ic_close), stringResource(R.string.remove_marker, index + 1))
                }
            }
        }
    }
}

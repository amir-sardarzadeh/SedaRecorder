package com.seda.recorder.ui

import android.app.Activity
import android.content.pm.ActivityInfo
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seda.recorder.R
import com.seda.recorder.app
import com.seda.recorder.library.Draft
import com.seda.recorder.play.Playback
import com.seda.recorder.play.ScorePlayer
import com.seda.recorder.play.ScoreSound
import com.seda.recorder.score.Detail
import com.seda.recorder.score.Heard
import com.seda.recorder.score.Layout
import com.seda.recorder.score.Listened
import com.seda.recorder.score.Meter
import com.seda.recorder.score.Mode
import com.seda.recorder.score.Part
import com.seda.recorder.score.RhythmWish
import com.seda.recorder.score.Score
import com.seda.recorder.score.Style
import com.seda.recorder.score.Wish
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

private enum class Look(val label: Int) { SHEET(R.string.sheet_view), KEYS(R.string.keys_view), BOTH(R.string.both_views) }

/** The sheet on a page of its own: to read, to practise with falling notes, to correct, and to print. */
@Composable
fun SheetScreen(id: Long, onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.app
    val recordings by app.library.recordings.collectAsStateWithLifecycle()
    val recording = recordings?.firstOrNull { it.id == id } ?: return
    val state = sheetOf(recording) ?: return
    val score = state.score ?: return LaunchedEffect(Unit) { onBack() }
    val playback by Playback.state.collectAsStateWithLifecycle()
    val player = remember { ScorePlayer(context) }
    val scope = rememberCoroutineScope()
    var look by rememberSaveable { mutableStateOf(Look.SHEET) }
    // The recording is what the user knows. The written notes are there to check and to practise.
    var written by rememberSaveable { mutableStateOf(false) }
    var sound by remember { mutableStateOf(ScoreSound()) }
    var needle by remember(id) { mutableFloatStateOf(0f) }
    var chosen by remember { mutableStateOf<Int?>(null) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var turned by rememberSaveable { mutableStateOf(false) }
    val playing = playback.playing || player.playing
    val move = state.draft!!.wish.move
    val length = max(recording.seconds, 0.1f)

    LaunchedEffect(id) { Playback.open(recording); needle = Playback.seconds; player.seek(needle) }
    LaunchedEffect(playing) {
        while (playback.playing || player.playing) withFrameNanos {
            if (player.playing) needle = player.seconds else if (playback.playing) needle = Playback.seconds
            val end = playback.loopEnd
            if (player.playing && end != null && needle >= end) player.play(score, playback.loopStart ?: 0f, sound.copy(speed = playback.speed))
        }
        // At the end of the notes it goes back to the start.
        if (written) needle = player.seconds
    }
    // A sheet in another key also changes what is heard, so that one can play along.
    val before = remember { Playback.state.value.shift }
    LaunchedEffect(move) { Playback.setShift(move) }
    DisposableEffect(Unit) { onDispose { player.pause(); Playback.pause(); Playback.setShift(before) } }
    LifecycleStartEffect(Unit) { onStopOrDispose { player.pause() } }
    val view = LocalView.current
    DisposableEffect(playing) { view.keepScreenOn = playing; onDispose { view.keepScreenOn = false } }
    val activity = context as? Activity
    DisposableEffect(turned) {
        if (turned) activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        onDispose { activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
    }

    fun start(with: ScoreSound = sound, from: Float = needle, speed: Float = playback.speed) = player.play(score, if (from >= length - 0.2f) 0f else from, with.copy(speed = speed))
    fun toggle() {
        if (playing) { needle = if (player.playing) player.seconds else Playback.seconds; player.pause(); Playback.pause(); player.seek(needle); Playback.seek(needle) }
        else if (written) start() else { Playback.seek(needle); Playback.play() }
    }
    fun seek(to: Float) {
        needle = to.coerceIn(0f, length)
        Playback.seek(needle)
        if (player.playing) start(from = needle) else player.seek(needle)
    }
    fun change(next: ScoreSound) {
        sound = next
        if (player.playing) start(next)
    }
    fun source(notes: Boolean) {
        if (notes == written) return
        val on = playing
        if (on) toggle()
        written = notes
        if (on) if (notes) start() else { Playback.seek(needle); Playback.play() }
    }
    // The notes sound as written also after a change.
    LaunchedEffect(score) { if (player.playing) start() }
    fun edit(next: Int? = chosen, change: (Draft) -> Draft) = scope.launch { app.scores.change(id, edit = change); chosen = next }

    val music = @Composable { modifier: Modifier ->
        val colors = MaterialTheme.colorScheme
        val paper = PaperColors(colors.onSurface, colors.tertiary, colors.primary, colors.tertiary)
        Surface(modifier, MaterialTheme.shapes.large, colors.surfaceContainerLow) {
            SheetRows(score, { needle }, playing, paper, chosen, ::seek, { chosen = it }, Modifier.fillMaxSize(), padding = PaddingValues(vertical = 12.dp)) { Heading(score) }
        }
    }
    val keys = @Composable { modifier: Modifier ->
        fun heard(note: Int) = !written || if (score.notes[note].part == Part.VOICE) sound.voice else if (score.hands[note] == 1) sound.left else sound.right
        FallingNotes(score, { needle }, ::heard, ::seek, modifier.display())
    }
    val pictures = @Composable { modifier: Modifier ->
        when (look) {
            Look.SHEET -> music(modifier)
            Look.KEYS -> keys(modifier)
            Look.BOTH -> Column(modifier, Arrangement.spacedBy(8.dp)) { keys(Modifier.fillMaxWidth().weight(1.1f)); music(Modifier.fillMaxWidth().weight(1f)) }
        }
    }
    val choices = @Composable { modifier: Modifier -> Choice(Look.entries.map { it to stringResource(it.label) }, look, modifier) { look = it; chosen = null } }
    val actions = @Composable {
        if (state.canUndo) IconButton({ chosen = null; scope.launch { app.scores.undo(id) } }) { Icon(painterResource(R.drawable.ic_undo), stringResource(R.string.undo)) }
        IconButton({ settings = true }) { Icon(painterResource(R.drawable.ic_settings), stringResource(R.string.sheet_settings)) }
        ShareSheetButton(recording.name, score, false)
    }
    val turn = @Composable { IconButton({ turned = !turned }) { Icon(painterResource(R.drawable.ic_turn), stringResource(R.string.turn_screen)) } }
    val playButton = @Composable { size: Int ->
        FilledIconButton(::toggle, Modifier.size(size.dp)) { Icon(painterResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play), stringResource(if (playing) R.string.pause else R.string.play), Modifier.size((size / 2).dp)) }
    }
    val slider = @Composable { modifier: Modifier -> Slider(needle.coerceIn(0f, length), ::seek, modifier, valueRange = 0f..length) }
    // Only what shows the time is drawn anew with every picture, not the whole page.
    val time = @Composable { Note(clock(needle, tenths = true)) }
    val tools = @Composable { modifier: Modifier -> PracticeTools(score, { needle }, written, ::source, sound, ::change, { if (player.playing) start(speed = it) }, modifier) }
    val note = chosen?.takeIf { it < score.notes.size }

    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        if (maxWidth > maxHeight && maxHeight < 560.dp) {
            // Lying down, everything but the music goes into two thin lines.
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 8.dp), Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onBack) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) }
                    playButton(44)
                    slider(Modifier.weight(1f).padding(horizontal = 12.dp))
                    choices(Modifier.width(230.dp))
                    turn()
                    actions()
                }
                if (note != null) NoteEditor(score, note, ::edit) { chosen = null } else tools(Modifier.fillMaxWidth())
                Row(Modifier.weight(1f).padding(bottom = 6.dp), Arrangement.spacedBy(8.dp)) {
                    if (look != Look.SHEET) keys(Modifier.weight(1.25f).fillMaxSize())
                    if (look != Look.KEYS) music(Modifier.weight(1f).fillMaxSize())
                }
            }
        } else Page(recording.name, onBack, { turn(); actions() }, toBottom = true) { modifier ->
            Column(modifier.fillMaxSize().padding(horizontal = 12.dp).navigationBarsPadding(), Arrangement.spacedBy(8.dp)) {
                choices(Modifier)
                pictures(Modifier.fillMaxWidth().weight(1f))
                if (note != null) NoteEditor(score, note, ::edit) { chosen = null } else tools(Modifier.fillMaxWidth())
                Row(Modifier.padding(bottom = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    IconButton({ seek(playback.loopStart ?: 0f) }) { Icon(painterResource(R.drawable.ic_start), stringResource(R.string.to_start)) }
                    playButton(60)
                    Column(Modifier.weight(1f)) {
                        slider(Modifier.fillMaxWidth())
                        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), Arrangement.SpaceBetween) { time(); Note(clock(length)) }
                    }
                }
            }
        }
    }
    if (settings) SheetSettings(score, state.draft.wish, { settings = false }) { wish -> edit(null) { it.copy(wish = wish(it.wish)) } }
}

/** The title above the music, as on paper. */
@Composable
private fun Heading(score: Score) = Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Text(score.title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
    Note(keyName(score) + " · " + if (score.free) stringResource(R.string.free_rhythm) else "${score.meter.top}/${score.meter.bottom} · ${stringResource(R.string.bpm, score.bpm.roundToInt())}")
    Text(stringResource(R.string.edit_hint), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
}

@Composable
private fun PracticeTools(
    score: Score, position: () -> Float, written: Boolean, onSource: (Boolean) -> Unit, sound: ScoreSound, onSound: (ScoreSound) -> Unit, onSpeed: (Float) -> Unit, modifier: Modifier,
) = Row(modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
    val playback by Playback.state.collectAsStateWithLifecycle()
    fun speed(by: Int) { val next = ((playback.speed * 20).roundToInt() + by).coerceIn(5, 40) / 20f; Playback.setSpeed(next); onSpeed(next) }
    Pill(written, stringResource(if (written) R.string.sound_notes else R.string.sound_recording), icon = if (written) R.drawable.ic_sheet else R.drawable.ic_wave, onPage = true) { onSource(!written) }
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton({ speed(-1) }, Modifier.size(40.dp)) { Icon(painterResource(R.drawable.ic_minus), stringResource(R.string.play_slower), Modifier.size(18.dp)) }
            // Musicians think in beats a minute, if there are beats.
            Text(if (score.free) speedText(playback.speed) else "♩ ${(score.bpm * playback.speed).roundToInt()}", style = MaterialTheme.typography.labelLarge)
            IconButton({ speed(1) }, Modifier.size(40.dp)) { Icon(painterResource(R.drawable.ic_add), stringResource(R.string.play_faster), Modifier.size(18.dp)) }
        }
    }
    val start = playback.loopStart
    val end = playback.loopEnd
    fun bar() = score.bars.lastOrNull { score.timing.clock.seconds(it.start.toFloat()) <= position() + 0.02f }
    Pill(start != null, if (start == null) stringResource(R.string.loop_start) else if (end == null) stringResource(R.string.loop_end) else "${clock(start)} – ${clock(end)}", icon = R.drawable.ic_loop, onPage = true) {
        val bar = if (score.free) null else bar()
        when {
            // With bars, a loop begins and ends at a bar line, so that it can be practised in time.
            start == null -> Playback.setLoop(bar?.let { score.timing.clock.seconds(it.start.toFloat()).coerceAtLeast(0f) } ?: position(), null)
            end == null -> { val to = bar?.let { score.timing.clock.seconds(it.end.toFloat()) } ?: position(); if (to > start + 0.2f) Playback.setLoop(start, to) }
            else -> Playback.setLoop(null, null)
        }
    }
    val several = score.staves.count { it.part != Part.VOICE } > 1
    // Only the written notes can be heard one hand at a time.
    if (several) {
        Pill(!written || sound.right, stringResource(R.string.right_short), onPage = true) { onSource(true); onSound(sound.copy(right = !sound.right)) }
        Pill(!written || sound.left, stringResource(R.string.left_short), onPage = true) { onSource(true); onSound(sound.copy(left = !sound.left)) }
    }
    if (score.staves.size > 1 && score.staves.any { it.part == Part.VOICE }) Pill(!written || sound.voice, stringResource(R.string.singer), onPage = true) { onSource(true); onSound(sound.copy(voice = !sound.voice)) }
    if (!score.free) Pill(written && sound.click, stringResource(R.string.click), icon = R.drawable.ic_metronome, onPage = true) { val on = written && sound.click; onSource(true); onSound(sound.copy(click = !on)) }
    if (written) Pill(sound.plucked, stringResource(R.string.plucked), onPage = true) { onSound(sound.copy(plucked = !sound.plucked)) }
}

/** Buttons for the chosen note. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NoteEditor(score: Score, id: Int, onEdit: (Int?, (Draft) -> Draft) -> Unit, onClose: () -> Unit) {
    val note = score.notes[id]
    val timed = score.timing.notes.firstOrNull { it.id == id }
    val clock = score.timing.clock
    val step = if (score.key.mode.persian) 0.5f else 1f
    fun replace(next: Int? = id, change: (Heard) -> Heard) = onEdit(next) { draft ->
        draft.copy(listened = draft.listened.with(draft.listened.notes.mapIndexed { i, n -> if (i == id) change(n) else n }))
    }
    fun pitch(by: Float) = onEdit(id) { draft ->
        // Back from the written pitch to the one that would have been heard.
        val heard = note.pitch + by + score.tuning - draft.wish.move
        draft.copy(listened = draft.listened.with(draft.listened.notes.mapIndexed { i, n -> if (i == id) n.copy(pitch = heard, fixed = true) else n }))
    }
    fun start(by: Int) { timed ?: return; replace { val at = clock.seconds((timed.start + by).toFloat()); it.copy(start = at, end = at + it.length) } }
    fun end(by: Int) { timed ?: return; if (timed.end + by > timed.start) replace { it.copy(end = clock.seconds((timed.end + by).toFloat())) } }
    Surface(Modifier.fillMaxWidth(), MaterialTheme.shapes.large, MaterialTheme.colorScheme.surfaceContainerLow) {
        // In two lines on a narrow screen, so that nothing hides beyond the edge.
        FlowRow(Modifier.padding(horizontal = 6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            val written = score.written[id]
            Text("${written.name}${written.octave}", Modifier.padding(horizontal = 10.dp), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            @Composable
            fun Button(icon: Int, label: Int, action: () -> Unit) = IconButton(action) { Icon(painterResource(icon), stringResource(label)) }
            Button(R.drawable.ic_up, R.string.note_up) { pitch(step) }
            Button(R.drawable.ic_down, R.string.note_down) { pitch(-step) }
            if (timed != null) {
                Button(R.drawable.ic_left, R.string.note_earlier) { start(-STEP) }
                Button(R.drawable.ic_right, R.string.note_later) { start(STEP) }
                Button(R.drawable.ic_shorter, R.string.note_shorter) { end(-STEP) }
                Button(R.drawable.ic_longer, R.string.note_longer) { end(STEP) }
            }
            if (score.staves.count { it.part != Part.VOICE } > 1 && note.part != Part.VOICE) Button(R.drawable.ic_swap, R.string.note_hand) { replace { it.copy(hand = 1 - score.hands[id]) } }
            Button(R.drawable.ic_add, R.string.note_add) {
                onEdit(score.notes.size) { draft ->
                    val old = draft.listened.notes[id]
                    draft.copy(listened = draft.listened.with(draft.listened.notes + old.copy(start = old.end, end = old.end + old.length, tremble = false)))
                }
            }
            Button(R.drawable.ic_delete, R.string.delete) { onEdit(null) { draft -> draft.copy(listened = draft.listened.with(draft.listened.notes.filterIndexed { i, _ -> i != id })) } }
            Button(R.drawable.ic_close, R.string.close, onClose)
        }
    }
}

@Composable
private fun moved(words: Int, by: Int) = pluralStringResource(words, abs(by), (if (by > 0) "+" else "") + by)

/** A sixteenth. */
private const val STEP = 6

private fun Listened.with(notes: List<Heard>) = Listened(kind, notes, beats)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SheetSettings(score: Score, wish: Wish, onClose: () -> Unit, onChange: ((Wish) -> Wish) -> Unit) = Sheet(stringResource(R.string.sheet_settings), onClose) {
    val automatic = stringResource(R.string.automatic)
    val persian = score.key.mode.persian
    fun rhythm(change: (RhythmWish) -> RhythmWish) = onChange { it.copy(rhythm = change(it.rhythm)) }
    Group {
        Chips(stringResource(R.string.style), listOf(Style.AUTO to automatic, Style.WESTERN to stringResource(R.string.style_western), Style.PERSIAN to stringResource(R.string.style_persian)), wish.style) { style ->
            onChange { it.copy(style = style, mode = null, tonic = null) }
        }
        Chips(
            stringResource(if (persian) R.string.scale_persian else R.string.scale),
            listOf<Pair<Mode?, String>>(null to automatic) + Mode.entries.filter { it.persian == persian }.map { it to it.title.replaceFirstChar(Char::uppercase) }, wish.mode, keyName(score),
        ) { mode -> onChange { it.copy(mode = mode) } }
        Chips(stringResource(R.string.first_note), listOf<Pair<Float?, String>>(null to automatic) + (if (persian) PERSIAN_TONICS else TONICS), wish.tonic) { tonic -> onChange { it.copy(tonic = tonic) } }
        Stepper(stringResource(R.string.transpose), moved(R.plurals.semitones_moved, wish.move)) { by ->
            onChange { if (it.move + by in -12..12) it.copy(move = it.move + by, tonic = it.tonic?.let { t -> (t + by + 12) % 12 }) else it }
        }
    }
    Group {
        val meters = listOf(2 to false, 3 to false, 4 to false, 5 to false, 7 to false, 2 to true, 3 to true, 4 to true).map { (beats, compound) -> Meter(beats, compound) }
        val free = wish.rhythm.free == true
        Chips(
            stringResource(R.string.meter), listOf<Pair<Any?, String>>(null to automatic, true to stringResource(R.string.meter_free)) + meters.map { it to "${it.top}/${it.bottom}" },
            if (free) true else wish.rhythm.meter,
        ) { choice -> rhythm { when (choice) { is Meter -> it.copy(meter = choice, free = false); true -> it.copy(meter = null, free = true); else -> it.copy(meter = null, free = null) } } }
        if (!score.free) {
            Chips(stringResource(R.string.counting), listOf(0.5f to stringResource(R.string.slower), 1f to stringResource(R.string.as_heard), 2f to stringResource(R.string.faster)), wish.rhythm.speed, stringResource(R.string.counting_note)) { speed -> rhythm { it.copy(speed = speed) } }
            Stepper(stringResource(R.string.first_beat), moved(R.plurals.beats_moved, wish.rhythm.shift)) { by -> rhythm { it.copy(shift = (it.shift + by) % max(1, score.meter.beats)) } }
        }
        Chips(
            stringResource(R.string.detail), listOf(Detail.SIMPLE to stringResource(R.string.detail_simple), Detail.NORMAL to stringResource(R.string.detail_normal), Detail.EXACT to stringResource(R.string.detail_exact)), wish.rhythm.detail,
        ) { detail -> rhythm { it.copy(detail = detail) } }
    }
    Group {
        Chips(stringResource(R.string.staves), listOf(Layout.AUTO to automatic, Layout.ONE_STAFF to stringResource(R.string.one_staff), Layout.PIANO to stringResource(R.string.piano_staff)), wish.layout) { layout -> onChange { it.copy(layout = layout) } }
        SwitchRow(stringResource(R.string.chord_names), stringResource(R.string.chord_names_note), wish.chords) { on -> onChange { it.copy(chords = on) } }
    }
}

/** A value with a button on each side. */
@Composable
private fun Stepper(title: String, value: String, onStep: (Int) -> Unit) = Cell {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        IconButton({ onStep(-1) }) { Icon(painterResource(R.drawable.ic_minus), stringResource(R.string.less)) }
        Text(value, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        IconButton({ onStep(1) }) { Icon(painterResource(R.drawable.ic_add), stringResource(R.string.more_of)) }
    }
}

private val TONICS = listOf<Pair<Float?, String>>(0f to "C", 1f to "D♭", 2f to "D", 3f to "E♭", 4f to "E", 5f to "F", 6f to "F♯", 7f to "G", 8f to "A♭", 9f to "A", 10f to "B♭", 11f to "B")

// Segāh often begins on a koron.
private val PERSIAN_TONICS = (TONICS + listOf<Pair<Float?, String>>(3.5f to "E koron", 8.5f to "A koron", 10.5f to "B koron", 1.5f to "D koron", 5.5f to "F sori", 0.5f to "C sori")).sortedBy { it.first }

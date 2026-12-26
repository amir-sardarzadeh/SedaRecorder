package com.seda.recorder.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seda.recorder.R
import com.seda.recorder.app
import com.seda.recorder.files.FileFormat
import com.seda.recorder.library.Recording
import com.seda.recorder.record.Interruption
import com.seda.recorder.record.Phase
import com.seda.recorder.record.Recorder
import com.seda.recorder.record.RecorderService
import com.seda.recorder.record.RecorderState
import com.seda.recorder.sound.decibels
import com.seda.recorder.speech.LiveText
import com.seda.recorder.speech.LiveTextState

private enum class Panel { FORMAT, MIC, QUIET }

/** [startNow] is set when a widget or the pull-down panel asked for a recording. */
@Composable
fun RecordScreen(startNow: Boolean, onStarted: () -> Unit, onEq: () -> Unit, onSettings: () -> Unit, onCalls: () -> Unit, onOpen: (Long) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val store = context.app.options
    val options by store.options.collectAsStateWithLifecycle()
    val state by Recorder.state.collectAsStateWithLifecycle()
    var panel by rememberSaveable { mutableStateOf<Panel?>(null) }
    var askDiscard by remember { mutableStateOf(false) }

    fun granted() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    var allowed by remember { mutableStateOf(granted()) }
    fun start() = RecorderService.start(context)
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { allowed = granted() }
    fun askPermission() = ask.launch(
        if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS) else arrayOf(Manifest.permission.RECORD_AUDIO),
    )

    LifecycleStartEffect(allowed) {
        allowed = granted()
        if (allowed) Recorder.watch(true)
        val watching = allowed
        onStopOrDispose { if (watching) Recorder.watch(false) }
    }
    if (startNow && allowed) DisposableEffect(Unit) {
        if (!state.active) start()
        onStarted()
        onDispose {}
    }
    KeepScreenOn(options.keepScreenOn && state.phase == Phase.RECORDING)

    val format = state.format ?: options.format
    val buttons = @Composable {
        IconButton(onCalls) { Icon(painterResource(R.drawable.ic_call), stringResource(R.string.calls)) }
        IconButton(onSettings) { Icon(painterResource(R.drawable.ic_settings), stringResource(R.string.settings)) }
    }
    val tiles = @Composable {
        val eq = options.sound.eq
        val on = stringResource(R.string.on)
        val off = stringResource(R.string.off)
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max), Arrangement.spacedBy(8.dp)) {
            Tile(R.drawable.ic_wave, format.type.label, kilohertz(format.sampleRate), false, enabled = !state.active) { panel = Panel.FORMAT }
            Tile(R.drawable.ic_mic, stringResource(options.mic.label), stringResource(R.string.microphone), false) { panel = Panel.MIC }
            Tile(R.drawable.ic_eq, if (eq.isFlat) stringResource(R.string.preset_flat) else if (eq.on) on else off, stringResource(R.string.equalizer), eq.active, picture = {
                if (eq.active) EqPreview(eq, format.sampleRate, Modifier.size(44.dp, 24.dp), MaterialTheme.colorScheme.onPrimary)
            }, onClick = onEq)
            Tile(R.drawable.ic_quiet, if (options.silencePhone) on else off, stringResource(R.string.silent), options.silencePhone) { panel = Panel.QUIET }
        }
    }
    val boxes = @Composable { inner: Modifier ->
        if (allowed) {
            LiveBoxes(
                options.view, { view -> store.change { it.copy(view = view) } }, options.notes, options.sound.eq, format.sampleRate, state.active, inner,
            )
        } else {
            NoPermission(::askPermission, inner)
        }
    }
    val liveText by LiveText.state.collectAsStateWithLifecycle()
    val controls = @Composable {
        if (liveText.on) LiveTextBox(liveText)
        Time(state)
        Controls(state, { if (allowed) start() else askPermission() }, { askDiscard = true })
    }

    BoxWithConstraints(modifier.fillMaxSize()) {
        if (maxWidth > maxHeight && maxHeight < 560.dp) {
            Row(Modifier.fillMaxSize().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                boxes(Modifier.weight(1f).fillMaxHeight().padding(vertical = 8.dp))
                Column(
                    Modifier.width(336.dp).fillMaxHeight().verticalScroll(rememberScrollState()), Arrangement.spacedBy(4.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
                ) {
                    Row(Modifier.align(Alignment.End)) { buttons() }
                    SavedCard(state.saved, onOpen)
                    tiles()
                    controls()
                }
            }
        } else {
            val small = maxHeight < 560.dp
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                // On a small phone the pictures would become too flat, so they scroll. The buttons always stay.
                Column(Modifier.weight(1f).then(if (small) Modifier.verticalScroll(rememberScrollState()) else Modifier)) {
                    MainTitle(stringResource(R.string.app_name)) { buttons() }
                    Column(Modifier.padding(horizontal = 12.dp).then(if (small) Modifier else Modifier.weight(1f)), Arrangement.spacedBy(8.dp)) {
                        SavedCard(state.saved, onOpen)
                        if (small) tiles()
                        boxes(Modifier.fillMaxWidth().then(if (small) Modifier.height(280.dp) else Modifier.weight(1f)))
                        if (!small) tiles()
                    }
                }
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 8.dp, bottom = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) { controls() }
            }
        }
    }

    when (panel) {
        Panel.FORMAT -> FormatSheet(options.format, { next -> store.change { it.copy(format = next) } }) { panel = null }
        Panel.MIC -> MicSheet(options, state, store::change) { panel = null }
        Panel.QUIET -> QuietSheet(options, store::change) { panel = null }
        null -> Unit
    }
    if (askDiscard) {
        AlertDialog(
            onDismissRequest = { askDiscard = false },
            title = { Text(stringResource(R.string.discard_title)) },
            text = { Text(stringResource(R.string.discard_text, clock(state.seconds))) },
            confirmButton = { TextButton({ askDiscard = false; Recorder.discard() }) { Text(stringResource(R.string.discard)) } },
            dismissButton = { TextButton({ askDiscard = false }) { Text(stringResource(R.string.keep)) } },
        )
    }
    ProblemDialog(state)
}

@Composable
fun describe(format: FileFormat): String {
    return "${format.type.label} · ${kilohertz(format.sampleRate)} · ${stringResource(if (format.stereo) R.string.stereo else R.string.mono)}"
}

/** The last lines of what was said. The box keeps its size, so that nothing jumps while recording. */
@Composable
private fun LiveTextBox(state: LiveTextState) {
    val lines = rememberLazyListState()
    LaunchedEffect(state.lines.size) { if (state.lines.isNotEmpty()) lines.animateScrollToItem(state.lines.size - 1) }
    Surface(Modifier.fillMaxWidth().height(80.dp), CARD, MaterialTheme.colorScheme.surfaceContainerLow) {
        LazyColumn(Modifier.padding(horizontal = 16.dp), lines, PaddingValues(vertical = 12.dp)) {
            if (state.lines.isEmpty()) item { Text(stringResource(R.string.live_text_waiting), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(state.lines) { Text(it.text, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content)) }
        }
    }
}

@Composable
private fun KeepScreenOn(on: Boolean) {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(on) {
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
}

@Composable
fun Time(state: RecorderState) {
    val context = LocalContext.current
    val stereo = LocalContext.current.app.options.options.collectAsStateWithLifecycle().value.format.stereo
    val status = when {
        state.phase == Phase.SAVING -> stringResource(R.string.saving)
        state.interruption == Interruption.CALL -> stringResource(R.string.paused_call)
        state.interruption == Interruption.OTHER_APP -> stringResource(R.string.paused_other_app)
        state.phase == Phase.PAUSED -> stringResource(R.string.paused)
        state.skipping -> stringResource(R.string.skipping)
        state.phase == Phase.RECORDING -> {
            val left = timeLeft(context, state.freeBytes / (state.megabytesPerMinute * 1e6f / 60))
            stringResource(R.string.recording_status, megabytes(state.bytes), left)
        }
        state.monoOnly && stereo -> stringResource(R.string.mono_only)
        else -> stringResource(R.string.ready)
    }
    // Read aloud, a clock that changes ten times a second would be useless.
    val spoken = "$status, ${stringResource(R.string.minutes, (state.seconds / 60).toInt())}"
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    // Already so large that it doesn't have to grow with the text size of the phone.
    val large = with(LocalDensity.current) { 60.dp.toSp() }
    Column(Modifier.clearAndSetSemantics { contentDescription = spoken }, horizontalAlignment = Alignment.CenterHorizontally) {
        val time = clock(state.seconds, tenths = true)
        Text(
            buildAnnotatedString {
                append(time.dropLast(2))
                withStyle(SpanStyle(fontSize = large * 0.5f, color = dim)) { append(time.takeLast(2)) }
            },
            style = TextStyle(fontSize = large, lineHeight = large * 1.1f, fontWeight = FontWeight.Light, fontFeatureSettings = "tnum", textDirection = TextDirection.Ltr),
            color = if (state.phase == Phase.PAUSED) dim else MaterialTheme.colorScheme.onSurface, maxLines = 1,
        )
        Row(Modifier.heightIn(min = 24.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            if (state.phase == Phase.RECORDING) Blinking()
            Text(status, textAlign = TextAlign.Center, color = dim, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** The dot that says: this is being recorded. */
@Composable
private fun Blinking() {
    val alpha by rememberInfiniteTransition(label = "blink").animateFloat(1f, 0.25f, infiniteRepeatable(tween(700), RepeatMode.Reverse), "blink")
    val color = MaterialTheme.colorScheme.tertiary
    Canvas(Modifier.size(10.dp)) { drawCircle(color, alpha = alpha) }
}

/** A setting that shows how it is set now. Four of them fit side by side. */
@Composable
private fun RowScope.Tile(icon: Int, value: String, label: String, on: Boolean, enabled: Boolean = true, picture: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val back by animateColorAsState(if (on) colors.primary else colors.surfaceContainerLow, label = "tile")
    val front = if (on) colors.onPrimary else colors.onSurface
    Surface(onClick, Modifier.weight(1f).fillMaxHeight().semantics { selected = on }, enabled, RoundedCornerShape(20.dp), back, front) {
        Column(Modifier.padding(horizontal = 6.dp, vertical = 10.dp).graphicsLayer { alpha = if (enabled) 1f else 0.45f }, Arrangement.spacedBy(2.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
            Box(Modifier.heightIn(min = 26.dp), Alignment.Center) {
                if (on && picture != null) picture() else Icon(painterResource(icon), null, Modifier.size(22.dp), if (on) front else colors.primary)
            }
            FitText(value, MaterialTheme.typography.labelLarge)
            FitText(label, MaterialTheme.typography.labelSmall, color = if (on) front else colors.onSurfaceVariant)
        }
    }
}

/** Without [onDiscard], there is no button for it. [soft] is the colour of the less important buttons. */
@Composable
fun Controls(state: RecorderState, onStart: () -> Unit, onDiscard: (() -> Unit)?, soft: Color = MaterialTheme.colorScheme.surfaceContainerLow) {
    val recording = state.phase == Phase.RECORDING
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
        when {
            recording -> Side(R.drawable.ic_flag, if (state.markers.isEmpty()) stringResource(R.string.marker) else stringResource(R.string.markers_count, state.markers.size), soft, onClick = Recorder::mark)
            state.active && onDiscard != null -> Side(R.drawable.ic_delete, stringResource(R.string.discard), soft, onClick = onDiscard)
            else -> Spacer(Modifier.width(80.dp))
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            val label = stringResource(if (recording) R.string.pause else if (state.active) R.string.resume else R.string.record)
            RecordButton(recording, label, state.phase != Phase.SAVING) { if (recording) Recorder.pause() else if (state.active) Recorder.resume() else onStart() }
            Text(label, Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.labelLarge)
        }
        if (state.active) Side(R.drawable.ic_stop, stringResource(R.string.finish), MaterialTheme.colorScheme.inverseSurface, MaterialTheme.colorScheme.inverseOnSurface, onClick = Recorder::stop) else Spacer(Modifier.width(80.dp))
    }
}

/** The main button. While it records, a halo around it grows with the sound. */
@Composable
private fun RecordButton(recording: Boolean, label: String, enabled: Boolean, onClick: () -> Unit) {
    val red = MaterialTheme.colorScheme.tertiary
    var heard by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(recording) {
        heard = 0f
        if (recording) Recorder.live.count.collect { heard = (1 + decibels(maxOf(Recorder.live.peaks[0], Recorder.live.peaks[1])) / 50).coerceIn(0f, 1f) }
    }
    val level = animateFloatAsState(heard, tween(110), label = "level")
    val corner by animateIntAsState(if (recording) 36 else 50, label = "corner")
    Box(
        Modifier.size(104.dp).drawBehind {
            val button = 42.dp.toPx()
            if (recording) drawCircle(red.copy(alpha = 0.2f), button + 10.dp.toPx() * level.value)
            else drawCircle(red.copy(alpha = 0.35f), button + 2.dp.toPx(), style = Stroke(2.dp.toPx()))
        },
        Alignment.Center,
    ) {
        FilledIconButton(
            onClick, Modifier.size(76.dp), enabled, RoundedCornerShape(corner), IconButtonDefaults.filledIconButtonColors(red, MaterialTheme.colorScheme.onTertiary),
        ) { Icon(painterResource(if (recording) R.drawable.ic_pause else R.drawable.ic_mic), label, Modifier.size(34.dp)) }
    }
}

@Composable
private fun Side(icon: Int, label: String, back: Color, front: Color = MaterialTheme.colorScheme.onSurface, onClick: () -> Unit) {
    Column(Modifier.width(80.dp), Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally) {
        FilledIconButton(onClick, Modifier.size(56.dp), colors = IconButtonDefaults.filledIconButtonColors(back, front)) { Icon(painterResource(icon), label) }
        Text(label, Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

@Composable
private fun NoPermission(onAsk: () -> Unit, modifier: Modifier) {
    val context = LocalContext.current
    Column(
        modifier.clip(CARD).background(MaterialTheme.colorScheme.surfaceContainerLow).verticalScroll(rememberScrollState()).padding(24.dp),
        Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        Badge(R.drawable.ic_mic)
        Text(stringResource(R.string.permission_text), textAlign = TextAlign.Center)
        Button(onAsk) { Text(stringResource(R.string.permission_button)) }
        // Android stops asking after two refusals.
        TextButton({ openAppSettings(context) }) { Text(stringResource(R.string.open_app_settings)) }
    }
}

/** Slides in when a recording has been saved. */
@Composable
fun SavedCard(id: Long?, onOpen: (Long) -> Unit) {
    val recordings by LocalContext.current.app.library.recordings.collectAsStateWithLifecycle()
    val recording = recordings?.firstOrNull { it.id == id }
    // While the card disappears, it still shows what it was about.
    var last by remember { mutableStateOf(recording) }
    if (recording != null) last = recording
    AnimatedVisibility(recording != null, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
        last?.let { Saved(it) { onOpen(it.id) } }
    }
}

@Composable
private fun Saved(recording: Recording, onOpen: () -> Unit) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    var renaming by remember { mutableStateOf(false) }
    Surface(Modifier.fillMaxWidth(), CARD, colors.primaryContainer, colors.onPrimaryContainer) {
        Column(Modifier.padding(start = 16.dp, top = 8.dp, end = 4.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Badge(R.drawable.ic_check, colors.primary, colors.onPrimary)
                Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable(onClick = onOpen).padding(horizontal = 12.dp, vertical = 4.dp)) {
                    Text(stringResource(R.string.saved), style = MaterialTheme.typography.labelMedium)
                    Text(recording.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                }
                IconButton(Recorder::dismissSaved) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.close)) }
            }
            Row(Modifier.padding(start = 44.dp), Arrangement.spacedBy(4.dp)) {
                val plain = ButtonDefaults.textButtonColors(contentColor = colors.onPrimaryContainer)
                Button(onOpen, contentPadding = ButtonDefaults.TextButtonContentPadding) {
                    SmallIcon(R.drawable.ic_play)
                    Text(stringResource(if (recording.video) R.string.watch else R.string.listen), Modifier.padding(start = 6.dp, end = 4.dp))
                }
                TextButton({ renaming = true }, colors = plain) { Text(stringResource(R.string.rename)) }
                TextButton({ share(context, listOf(recording)) }, colors = plain) { Text(stringResource(R.string.share)) }
            }
        }
    }
    if (renaming) RenameDialog(recording) { renaming = false }
}

/** Tells why a recording stopped, or didn't start. */
@Composable
fun ProblemDialog(state: RecorderState) {
    val problem = state.problem ?: return
    AlertDialog(
        onDismissRequest = Recorder::dismissProblem,
        text = { Text(stringResource(problem.text)) },
        confirmButton = { TextButton(Recorder::dismissProblem) { Text(stringResource(R.string.ok)) } },
    )
}

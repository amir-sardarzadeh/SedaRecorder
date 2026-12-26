package com.seda.recorder.ui

import android.Manifest
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seda.recorder.R
import com.seda.recorder.ScreenInput
import com.seda.recorder.ScreenOptions
import com.seda.recorder.ScreenShape
import com.seda.recorder.app
import com.seda.recorder.record.Kind
import com.seda.recorder.record.Phase
import com.seda.recorder.record.Recorder
import com.seda.recorder.record.ScreenTile
import com.seda.recorder.screen.CameraBubble
import com.seda.recorder.screen.Overlay
import com.seda.recorder.screen.Screen
import com.seda.recorder.screen.ScreenStart
import com.seda.recorder.screen.VideoSetup
import java.util.Locale
import kotlin.math.roundToInt

/** Starts screen recordings, and has all their settings. */
@Composable
fun ScreenScreen(onEq: () -> Unit, onSettings: () -> Unit, onSpeech: () -> Unit, onOpen: (Long) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val store = context.app.options
    val options by store.options.collectAsStateWithLifecycle()
    val state by Recorder.state.collectAsStateWithLifecycle()
    var microphone by rememberSaveable { mutableStateOf(false) }
    var quiet by rememberSaveable { mutableStateOf(false) }
    var tileHelp by remember { mutableStateOf(false) }
    val screen = options.screen
    fun change(edit: (ScreenOptions) -> ScreenOptions) = store.change { it.copy(screen = edit(it.screen)) }

    Column(modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        MainTitle(stringResource(R.string.screen_recorder), Modifier.widthIn(max = WIDEST)) {
            IconButton(onSettings) { Icon(painterResource(R.drawable.ic_settings), stringResource(R.string.settings)) }
        }
        Groups(Modifier) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SavedCard(state.saved, onOpen)
                if (state.phase == Phase.IDLE) {
                    val size = remember { Screen.size(context) }
                    val picture = VideoSetup.of(size, screen).label
                    Viewfinder(listOf(picture, stringResource(screen.input.label)).joinToString(" · ")) { ScreenStart.open(context) }
                } else {
                    Column(Modifier.fillMaxWidth().clip(CARD).background(MaterialTheme.colorScheme.surfaceContainerLow).padding(vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        if (state.kind != Kind.SCREEN) Note(stringResource(R.string.already_recording), Modifier.padding(horizontal = 16.dp))
                        Time(state)
                        Controls(state, {}, null, MaterialTheme.colorScheme.secondaryContainer)
                    }
                }
            }
            Group { LinkRow(stringResource(R.string.add_tile), stringResource(R.string.add_tile_note), R.drawable.ic_add) { addTile(context) { tileHelp = true } } }
            Group(stringResource(R.string.screen_sound)) {
                Cell {
                    Inputs(screen.input) { input -> change { it.copy(input = input) } }
                    when (screen.input) {
                        ScreenInput.BOTH -> Note(stringResource(R.string.input_both_note))
                        ScreenInput.PHONE -> Note(stringResource(R.string.input_phone_note))
                        ScreenInput.MICROPHONE -> Note(stringResource(R.string.input_microphone_note))
                        ScreenInput.NONE -> Unit
                    }
                }
                if (screen.input == ScreenInput.BOTH) Labelled(stringResource(R.string.phone_volume), stringResource(R.string.percent, (screen.phoneVolume * 100).roundToInt())) {
                    Slider(screen.phoneVolume, { v -> change { it.copy(phoneVolume = (v * 20).roundToInt() / 20f) } })
                }
                if (screen.input.microphone) {
                    LinkRow(stringResource(R.string.microphone), stringResource(R.string.microphone_and_eq), R.drawable.ic_mic) { microphone = true }
                    LinkRow(stringResource(R.string.equalizer), null, R.drawable.ic_eq, onEq)
                }
            }
            Group(stringResource(R.string.view_video)) {
                val size = remember { Screen.size(context) }
                val short = minOf(size.x, size.y)
                val qualities = listOf(480, 720, 1080).filter { it < short }
                Chips(
                    stringResource(R.string.picture_quality), qualities.map { it to "${it}p" } + (0 to stringResource(R.string.full_quality, short)),
                    if (screen.quality in qualities) screen.quality else 0,
                ) { quality -> change { it.copy(quality = quality) } }
                val megabytes = VideoSetup.of(size, screen).bitRate / 8f * 60 / 1e6f + Screen.SOUND.megabytesPerMinute
                Chips(stringResource(R.string.frames_per_second), listOf(30 to "30", 60 to "60"), screen.fps, stringResource(R.string.size_at_most, "%.0f MB".format(Locale.ROOT, megabytes))) { fps ->
                    change { it.copy(fps = fps) }
                }
                Chips(stringResource(R.string.shape), ScreenShape.entries.map { it to stringResource(it.label) }, screen.shape, stringResource(R.string.shape_note)) { shape ->
                    change { it.copy(shape = shape) }
                }
            }
            Group(stringResource(R.string.while_recording)) {
                OverlaySwitch(R.string.floating_buttons, R.string.floating_buttons_note, R.drawable.ic_buttons, screen.buttons) { on -> change { it.copy(buttons = on) } }
                if (remember { CameraBubble.possible(context) }) {
                    OverlaySwitch(R.string.show_camera, R.string.show_camera_note, R.drawable.ic_camera, screen.camera, Manifest.permission.CAMERA) { on -> change { it.copy(camera = on) } }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    SwitchRow(stringResource(R.string.one_app), stringResource(R.string.one_app_note), screen.oneApp, icon = R.drawable.ic_app) { on -> change { it.copy(oneApp = on) } }
                }
                SwitchRow(stringResource(R.string.countdown), null, screen.countdown, icon = R.drawable.ic_timer) { on -> change { it.copy(countdown = on) } }
                LinkRow(stringResource(R.string.silent_title), stringResource(R.string.silent_note), R.drawable.ic_quiet) { quiet = true }
                LinkRow(stringResource(R.string.speech_to_text), stringResource(R.string.speech_note), R.drawable.ic_text, onSpeech)
            }
            Note(stringResource(R.string.protected_note), Modifier.padding(horizontal = 16.dp))
        }
    }

    ProblemDialog(state)
    if (microphone) MicSheet(options, state, store::change) { microphone = false }
    if (quiet) QuietSheet(options, store::change) { quiet = false }
    if (tileHelp) {
        AlertDialog(
            onDismissRequest = { tileHelp = false },
            title = { Text(stringResource(R.string.add_tile)) },
            text = { Text(stringResource(R.string.tile_help)) },
            confirmButton = { TextButton({ tileHelp = false }) { Text(stringResource(R.string.ok)) } },
        )
    }
}

/** The start button between the four corners of a viewfinder, with what will be recorded below it. */
@Composable
private fun Viewfinder(summary: String, onStart: () -> Unit) {
    val colors = LocalSoundColors.current
    val label = stringResource(R.string.record_screen)
    Column(
        Modifier.fillMaxWidth().display().drawBehind {
            val edge = 18.dp.toPx()
            val arm = 22.dp.toPx()
            val round = 10.dp.toPx()
            val line = Stroke(2.dp.toPx(), cap = StrokeCap.Round)
            // One corner, turned into all four.
            for (x in listOf(-1f, 1f)) for (y in listOf(-1f, 1f)) scale(x, y) {
                val corner = Path().apply {
                    moveTo(edge, edge + arm)
                    lineTo(edge, edge + round)
                    quadraticTo(edge, edge, edge + round, edge)
                    lineTo(edge + arm, edge)
                }
                drawPath(corner, colors.label, style = line)
            }
        }.padding(horizontal = 32.dp, vertical = 28.dp),
        Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(84.dp).drawBehind { drawCircle(colors.loud.copy(alpha = 0.45f), style = Stroke(2.dp.toPx())) }, Alignment.Center) {
            FilledIconButton(onStart, Modifier.size(72.dp), colors = IconButtonDefaults.filledIconButtonColors(MaterialTheme.colorScheme.tertiary, MaterialTheme.colorScheme.onTertiary)) {
                Icon(painterResource(R.drawable.ic_screen), label, Modifier.size(32.dp))
            }
        }
        Text(label, Modifier.padding(top = 8.dp).clearAndSetSemantics {}, style = MaterialTheme.typography.titleMedium, color = colors.text)
        Text(summary, style = MaterialTheme.typography.bodyMedium, color = colors.label, textAlign = TextAlign.Center)
    }
}

/** What can be heard in the video, as four large buttons. */
@Composable
private fun Inputs(selected: ScreenInput, onSelect: (ScreenInput) -> Unit) = Column(Modifier.selectableGroup(), Arrangement.spacedBy(8.dp)) {
    for (pair in ScreenInput.entries.chunked(2)) Row(Modifier.height(IntrinsicSize.Max), Arrangement.spacedBy(8.dp)) {
        for (input in pair) {
            val on = input == selected
            val colors = MaterialTheme.colorScheme
            val back by animateColorAsState(if (on) colors.primary else colors.secondaryContainer, label = "input")
            val front = if (on) colors.onPrimary else colors.onSecondaryContainer
            Row(
                Modifier.weight(1f).fillMaxHeight().heightIn(min = 56.dp).clip(RoundedCornerShape(16.dp)).background(back)
                    .selectable(on, role = Role.RadioButton) { onSelect(input) }.padding(horizontal = 10.dp, vertical = 8.dp),
                Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
            ) {
                val icon = when (input) {
                    ScreenInput.BOTH -> R.drawable.ic_both
                    ScreenInput.PHONE -> R.drawable.ic_speaker
                    ScreenInput.MICROPHONE -> R.drawable.ic_mic
                    ScreenInput.NONE -> R.drawable.ic_mute
                }
                Icon(painterResource(icon), null, Modifier.size(22.dp), front)
                Text(stringResource(input.label), style = MaterialTheme.typography.labelLarge, color = front)
            }
        }
    }
}

/** A choice that only works if the app may show something over other apps, so that is asked for first. */
@Composable
private fun OverlaySwitch(title: Int, note: Int, icon: Int, on: Boolean, permission: String? = null, onChange: (Boolean) -> Unit) {
    val context = LocalContext.current
    fun granted() = Overlay.allowed(context) && (permission == null || ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED)
    var allowed by remember { mutableStateOf(granted()) }
    var wanted by rememberSaveable { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        allowed = granted()
        if (allowed && wanted) onChange(true)
        // Coming back from only one of two questions, the other may still be open.
        if (allowed) wanted = false
        onPauseOrDispose {}
    }
    fun askForWindow() {
        Toast.makeText(context, R.string.overlay_needed, Toast.LENGTH_LONG).show()
        context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:${context.packageName}".toUri()))
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { yes ->
        allowed = granted()
        if (allowed) onChange(true) else if (yes) askForWindow() else wanted = false
    }
    SwitchRow(stringResource(title), stringResource(note), on && allowed, icon = icon) { next ->
        when {
            !next || granted() -> onChange(next)
            permission != null && ContextCompat.checkSelfPermission(context, permission) != PackageManager.PERMISSION_GRANTED -> {
                wanted = true
                ask.launch(permission)
            }
            else -> {
                wanted = true
                askForWindow()
            }
        }
    }
}

/** Newer phones can add the button themselves. On others the user has to drag it there. */
private fun addTile(context: Context, onHelp: () -> Unit) {
    if (Build.VERSION.SDK_INT < 33) return onHelp()
    context.getSystemService(StatusBarManager::class.java).requestAddTileService(
        ComponentName(context, ScreenTile::class.java), context.getString(R.string.screen_recorder), android.graphics.drawable.Icon.createWithResource(context, R.drawable.ic_screen), context.mainExecutor,
    ) { result ->
        when (result) {
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> Toast.makeText(context, R.string.tile_added, Toast.LENGTH_LONG).show()
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> Toast.makeText(context, R.string.tile_there, Toast.LENGTH_LONG).show()
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> Unit
            else -> onHelp()
        }
    }
}

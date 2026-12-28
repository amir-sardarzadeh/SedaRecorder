package com.seda.recorder.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Paint
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seda.recorder.Options
import com.seda.recorder.R
import com.seda.recorder.app
import com.seda.recorder.record.Recorder
import com.seda.recorder.sound.NoteStyle
import com.seda.recorder.sound.Notes
import com.seda.recorder.tuner.Dastgah
import com.seda.recorder.tuner.HIGHEST_REFERENCE_PITCH
import com.seda.recorder.tuner.Instrument
import com.seda.recorder.tuner.PitchSensitivity
import com.seda.recorder.tuner.ReferenceVoice
import com.seda.recorder.tuner.TunerPitch
import com.seda.recorder.tuner.dastgahNoteLabel
import com.seda.recorder.tuner.playTone
import com.seda.recorder.tuner.referenceOctaves
import com.seda.recorder.tuner.referencePitches
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

private class Target(val label: String, val cents: Float)

private fun target(pitch: Float, instrument: Instrument?, dastgah: Dastgah?, style: NoteStyle): Target {
    val midi = pitch + Notes.midi(440f, style.a4) - 69
    if (instrument != null) {
        val string = instrument.strings.minBy { abs(it - midi) }
        return Target(Notes.label(string, style.names), (midi - string) * 100)
    }
    if (dastgah != null) {
        val note = dastgah.nearest(midi)
        return Target(dastgahNoteLabel(note, style.names), (midi - note) * 100)
    }
    return Notes.nearestMidi(midi, style).let { Target(it.label, it.cents) }
}

@Composable
fun TunerScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val store = context.app.options
    val options by store.options.collectAsStateWithLifecycle()
    val instrument = Instrument.entries.firstOrNull { it.name == options.instrument }
    val dastgah = options.dastgah.takeIf { instrument == null }
    val voice = options.dastgahVoice.takeIf { dastgah != null }
    val style = options.notes
    var octave by rememberSaveable { mutableIntStateOf(4) }
    val pitches = remember(instrument, dastgah, octave, style.quarterTones) {
        when {
            instrument != null -> instrument.strings.distinct().map(Int::toFloat)
            dastgah != null -> dastgah.pitches(octave).filter { it <= HIGHEST_REFERENCE_PITCH }
            else -> referencePitches(octave, style.quarterTones)
        }
    }

    fun granted() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    var allowed by remember { mutableStateOf(granted()) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = granted() }
    var tone by remember { mutableStateOf<Float?>(null) }
    val requested = tone
    val playing = requested?.takeIf { it in pitches }
    val listening = allowed && playing == null
    LifecycleStartEffect(listening) {
        if (listening) Recorder.watch(true)
        onStopOrDispose { if (listening) Recorder.watch(false) }
    }
    LifecycleStartEffect(Unit) { onStopOrDispose { tone = null } }
    LaunchedEffect(requested, playing, style.a4, voice) {
        if (playing != null) playTone(Notes.frequency(playing, style.a4), voice)
        if (tone == requested) tone = null
    }

    val sensitivity by rememberUpdatedState(options.tunerSensitivity)
    var pitch by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(listening) {
        pitch = 0f
        val tracker = TunerPitch()
        if (listening) Recorder.live.count.collect {
            pitch = tracker.update(Recorder.live.pitch, sensitivity)
        }
    }

    Column(modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        MainTitle(stringResource(R.string.tuner), Modifier.widthIn(max = WIDEST))
        Groups(Modifier) {
            if (!allowed) Group {
                Cell {
                    Text(stringResource(R.string.permission_tuner))
                    Button({ ask.launch(Manifest.permission.RECORD_AUDIO) }) { Text(stringResource(R.string.permission_button)) }
                }
            }
            val now = if (listening && pitch > 0) target(pitch, instrument, dastgah, style) else null
            Meter(now, pitch, style)

            Group(stringResource(if (instrument == null) R.string.reference_notes else R.string.strings)) {
                if (instrument == null) DastgahPicker(dastgah) { selected ->
                    tone = null
                    store.change { it.copy(dastgah = selected) }
                }
                if (voice != null) Chips(
                    stringResource(R.string.reference_instrument),
                    ReferenceVoice.entries.map { it to stringResource(it.label) },
                    voice,
                ) { selected ->
                    if (selected != voice) tone = null
                    store.change { it.copy(dastgahVoice = selected) }
                }
                Cell {
                    if (instrument == null) {
                        Text(stringResource(R.string.octave), style = MaterialTheme.typography.titleMedium)
                        LazyRow(
                            Modifier.fillMaxWidth(),
                            state = rememberLazyListState((octave - referenceOctaves.first - 2).coerceAtLeast(0)),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(referenceOctaves.count()) { index ->
                                val value = referenceOctaves.first + index
                                Pill(octave == value, value.toString()) {
                                    if (octave != value) tone = null
                                    octave = value
                                }
                            }
                        }
                    }
                    key(instrument, dastgah, octave, style.quarterTones) {
                        LazyRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(pitches, key = { it }) { note ->
                                val label = if (dastgah == null) Notes.nearestMidi(note, style).label else dastgahNoteLabel(note, style.names)
                                ReferenceNoteButton(label, playing == note, now?.label == label) { tone = if (playing == note) null else note }
                            }
                        }
                    }
                    Note(stringResource(R.string.strings_note), Modifier.align(Alignment.CenterHorizontally))
                }
            }
            Group {
                Chips(
                    stringResource(R.string.instrument), listOf("" to stringResource(R.string.all_notes)) + Instrument.entries.map { it.name to stringResource(it.label) }, options.instrument,
                ) { name ->
                    tone = null
                    store.change { it.copy(instrument = name) }
                }
            }
            Group { TuningSettings(options, store::change) }
        }
    }
}

@Composable
private fun DastgahPicker(selected: Dastgah?, onSelect: (Dastgah?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        LinkRow(stringResource(R.string.dastgah), stringResource(selected?.label ?: R.string.chromatic)) { open = true }
        DropdownMenu(open, { open = false }, shape = MaterialTheme.shapes.medium) {
            for (mode in listOf(null) + Dastgah.entries) {
                DropdownMenuItem(
                    text = { Text(stringResource(mode?.label ?: R.string.chromatic)) },
                    onClick = { open = false; onSelect(mode) },
                    trailingIcon = if (mode == selected) ({ SmallIcon(R.drawable.ic_check) }) else null,
                )
            }
        }
    }
}

/** Lights up while the reference note plays and when the tuner hears it. */
@Composable
private fun ReferenceNoteButton(label: String, playing: Boolean, heard: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val back by animateColorAsState(if (playing) colors.primary else if (heard) colors.primaryContainer else colors.secondaryContainer, label = "string")
    val front = if (playing) colors.onPrimary else if (heard) colors.onPrimaryContainer else colors.onSecondaryContainer
    Column(
        Modifier.widthIn(min = 60.dp).heightIn(min = 60.dp).clip(CircleShape).background(back)
            .clickable(role = Role.Button, onClick = onClick).semantics { selected = playing || heard }.padding(horizontal = 10.dp, vertical = 4.dp),
        Arrangement.Center, Alignment.CenterHorizontally,
    ) {
        if (playing) Icon(painterResource(R.drawable.ic_speaker), null, Modifier.size(16.dp), front)
        Text(label, color = front, maxLines = 1, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
fun TuningSettings(options: Options, change: Change) {
    val notes = options.notes
    Chips(
        stringResource(R.string.pitch_sensitivity), PitchSensitivity.entries.map { it to stringResource(it.label) },
        options.tunerSensitivity, stringResource(R.string.pitch_sensitivity_note),
    ) { sensitivity -> change { it.copy(tunerSensitivity = sensitivity) } }
    Labelled(stringResource(R.string.a4), "${notes.a4.roundToInt()} Hz") {
        Slider(notes.a4, { a4 -> change { it.copy(notes = it.notes.copy(a4 = a4.roundToInt().toFloat())) } }, valueRange = 415f..466f)
    }
    SwitchRow(stringResource(R.string.quarter_tones), stringResource(R.string.quarter_tones_note), notes.quarterTones) { on ->
        change { it.copy(notes = it.notes.copy(quarterTones = on)) }
    }
}

@Composable
private fun Meter(target: Target?, pitch: Float, style: NoteStyle) {
    val colors = LocalSoundColors.current
    val painter = rememberPainter()
    val inTune = target != null && abs(target.cents) <= 5
    val good = colors.left
    val off = colors.right
    val advice = when {
        target == null -> stringResource(R.string.play_a_note)
        inTune -> stringResource(R.string.in_tune)
        target.cents < 0 -> stringResource(R.string.too_low)
        else -> stringResource(R.string.too_high)
    }
    val spoken = if (target == null) advice else "${target.label}, $advice"
    val glide by animateFloatAsState(target?.cents?.coerceIn(-50f, 50f) ?: 0f, spring(stiffness = Spring.StiffnessLow), label = "cents")
    val color by animateColorAsState(if (target == null) colors.label else if (inTune) good else off, label = "tune")
    // The text stands inside the arc, so neither grows with the text size of the phone.
    val large = with(LocalDensity.current) { 72.dp.toSp() }
    val medium = with(LocalDensity.current) { 15.dp.toSp() }
    Box(
        Modifier.fillMaxWidth().display().clearAndSetSemantics {
            contentDescription = spoken
            liveRegion = LiveRegionMode.Polite
        },
        Alignment.TopCenter,
    ) {
        SoundCanvas(Modifier.fillMaxWidth().height(264.dp)) {
            // From 50 cents too low on the left to 50 too high on the right, over 150 degrees.
            val radius = min(size.width / 2 - 40.dp.toPx(), 176.dp.toPx())
            val middle = Offset(center.x, 40.dp.toPx() + radius)
            fun at(cents: Float, distance: Float): Offset {
                val angle = Math.toRadians(cents * 1.5 - 90)
                return Offset(middle.x + (cos(angle) * distance).toFloat(), middle.y + (sin(angle) * distance).toFloat())
            }
            for (cents in -50..50 step 5) {
                val long = cents % 25 == 0
                val near = target != null && abs(cents - glide) < 6
                val tick = if (cents == 0) good else if (near) color else colors.idle
                drawLine(tick, at(cents.toFloat(), radius - (if (long) 20 else 12).dp.toPx()), at(cents.toFloat(), radius), (if (long) 4 else 3).dp.toPx(), StrokeCap.Round)
                if (long) {
                    val label = at(cents.toFloat(), radius + 16.dp.toPx())
                    painter.text(this, "${if (cents > 0) "+" else ""}$cents", label.x, label.y + painter.lineHeight * 0.35f, align = Paint.Align.CENTER)
                }
            }
            if (target != null) {
                val inner = Size(radius * 2 - 64.dp.toPx(), radius * 2 - 64.dp.toPx())
                drawArc(color.copy(alpha = 0.35f), -90f, glide * 1.5f, false, middle - Offset(inner.width / 2, inner.height / 2), inner, style = Stroke(6.dp.toPx(), cap = StrokeCap.Round))
                drawLine(color, at(glide, radius - 44.dp.toPx()), at(glide, radius + 2.dp.toPx()), 6.dp.toPx(), StrokeCap.Round)
            }
        }
        Column(Modifier.padding(top = 108.dp, bottom = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            val text = MaterialTheme.typography.titleMedium.copy(fontSize = medium, lineHeight = medium * 1.4f, fontFeatureSettings = "tnum")
            Text(target?.label ?: "–", fontSize = large, lineHeight = large * 1.05f, fontWeight = FontWeight.Bold, color = if (inTune) good else colors.text)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (target != null) {
                    Text("${"%.1f".format(Locale.ROOT, Notes.frequency(pitch))} Hz", color = colors.label, style = text)
                    Text("${if (target.cents > 0) "+" else ""}${target.cents.roundToInt()}¢", color = color, style = text)
                } else {
                    Text("A4 = ${style.a4.roundToInt()} Hz", color = colors.label, style = text)
                }
            }
            Text(advice, Modifier.padding(top = 6.dp).clip(CircleShape).background(colors.raised).padding(horizontal = 14.dp, vertical = 5.dp), color = if (target == null) colors.text else color, style = text)
        }
    }
}

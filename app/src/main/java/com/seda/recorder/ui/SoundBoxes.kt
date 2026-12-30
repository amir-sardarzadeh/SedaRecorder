package com.seda.recorder.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seda.recorder.FrequencyView
import com.seda.recorder.R
import com.seda.recorder.library.Drawing
import com.seda.recorder.library.SoundMap
import com.seda.recorder.record.Recorder
import com.seda.recorder.score.Score
import com.seda.recorder.sound.Columns
import com.seda.recorder.sound.EqSettings
import com.seda.recorder.sound.Equalizer
import com.seda.recorder.sound.HeldNote
import com.seda.recorder.sound.MapFormat
import com.seda.recorder.sound.NoteStyle
import com.seda.recorder.sound.Notes
import com.seda.recorder.sound.SoundAnalyzer
import com.seda.recorder.sound.decibels
import com.seda.recorder.sound.heldNotes
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

private val HEADER = 48.dp

@Composable
private fun SoundBox(title: String?, modifier: Modifier, aside: @Composable () -> Unit = {}, content: @Composable (Modifier) -> Unit) {
    val colors = LocalSoundColors.current
    CompositionLocalProvider(LocalContentColor provides colors.text) {
        Column(modifier.display()) {
            Row(Modifier.fillMaxWidth().height(HEADER).padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (title != null) Text(title, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = colors.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                aside()
            }
            content(Modifier.fillMaxWidth().weight(1f))
        }
    }
}

/** Switches the frequency box between its four pictures. They fill the line, so there is no title. */
@Composable
private fun ViewTabs(view: FrequencyView, onView: (FrequencyView) -> Unit) = Row(Modifier.fillMaxWidth().selectableGroup(), Arrangement.SpaceBetween) {
    val colors = LocalSoundColors.current
    for (entry in FrequencyView.entries) {
        val label = stringResource(entry.label)
        Box(
            // With large text every word gets room for its length, so that the last one isn't squeezed.
            Modifier.weight(label.length + 4f, false).minimumInteractiveComponentSize().clip(CircleShape).background(if (entry == view) colors.raised else Color.Transparent)
                .selectable(entry == view, role = Role.Tab) { onView(entry) }.padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            FitText(label, MaterialTheme.typography.labelLarge, color = if (entry == view) colors.left else colors.label)
        }
    }
}

/** The note that sounds right now, and how far off it is. */
@Composable
fun NoteLabel(pitch: Float, style: NoteStyle) {
    if (pitch <= 0) return
    val note = Notes.nearestMidi(pitch + Notes.midi(440f, style.a4) - 69, style)
    val cents = note.cents.roundToInt()
    val colors = LocalSoundColors.current
    Text(
        "${note.label}  ${if (cents > 0) "+" else ""}$cents¢",
        Modifier.background(colors.box.copy(alpha = 0.85f), CircleShape).padding(horizontal = 10.dp, vertical = 2.dp).clearAndSetSemantics {},
        style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"), fontWeight = FontWeight.Bold,
        color = if (abs(cents) <= 10) colors.left else colors.right,
    )
}

/** On the sheet, the free space between the two staves is the only place where the label hides no notes. */
private fun labelPlace(view: FrequencyView) = if (view == FrequencyView.SHEET) Alignment.CenterEnd else Alignment.TopEnd

/** What the microphone hears now: the waveform in one box, the frequencies in the other. */
@Composable
fun LiveBoxes(
    view: FrequencyView, onView: (FrequencyView) -> Unit, notes: NoteStyle, eq: EqSettings, sampleRate: Int, recording: Boolean, modifier: Modifier = Modifier,
) {
    val live = Recorder.live
    val count: State<Long> = live.count.collectAsStateWithLifecycle()
    val colors = LocalSoundColors.current
    val painter = rememberPainter()
    var span by remember { mutableFloatStateOf(8f) }
    val zoom = Modifier.transformable(rememberTransformableState { _, factor, _, _ -> span = (span / factor).coerceIn(2f, 40f) })
    val waveText = stringResource(R.string.waveform)
    val frequencyText = stringResource(R.string.frequencies)

    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SoundBox(waveText, Modifier.weight(0.42f), aside = { LevelLabel(count, live.count) }) { inner ->
            SoundCanvas(inner.then(zoom).semantics { contentDescription = waveText }) {
                val columns = span * MapFormat.COLUMNS_PER_SECOND.toDouble()
                val first = count.value - columns
                waveform(painter, colors, live.columns, first, columns, if (recording) live::isKept else { _ -> true })
            }
        }
        SoundBox(
            null, Modifier.weight(0.58f),
            aside = { ViewTabs(view, onView) },
        ) { inner ->
            val image = remember { HeatImage() }
            val sheet = rememberScorePainter()
            val range = remember { KeyRange() }
            val held = remember { FloatArray(SoundAnalyzer.LINE_POINTS) { -120f } }
            LaunchedEffect(view) {
                live.count.collect {
                    for (i in held.indices) held[i] = max(held[i] - 0.5f, live.line[i])
                    range.follow(live.pitch, 0.12f)
                }
            }
            Box(inner.semantics { contentDescription = frequencyText }) {
                SoundCanvas(Modifier.fillMaxSize().then(if (view == FrequencyView.NOTES) Modifier.dragKeys(range) else Modifier).then(zoom)) {
                    val columns = span * MapFormat.COLUMNS_PER_SECOND.toDouble()
                    val first = count.value - columns
                    when (view) {
                        FrequencyView.SPECTRUM -> {
                            spectrum(painter, colors, live.line, held)
                            if (eq.active) eqCurve(Equalizer.design(eq, sampleRate), sampleRate, colors.curve, size.height - painter.lineHeight - 6.dp.toPx(), 18f)
                        }
                        FrequencyView.HISTORY -> history(painter, image, live.columns, first, columns)
                        FrequencyView.NOTES -> notes(painter, colors, image, live.columns, first, columns, range, notes)
                        FrequencyView.SHEET -> {
                            // The notes of the last seconds are found again with every new piece of sound.
                            val from = maxOf(0L, count.value - (span * 1.2f * MapFormat.COLUMNS_PER_SECOND).toLong())
                            liveStaff(sheet, colors, heldIn(live.columns, from, count.value), (first / MapFormat.COLUMNS_PER_SECOND - from.toDouble() / MapFormat.COLUMNS_PER_SECOND).toFloat(), span, null, notes)
                        }
                    }
                }
                Box(Modifier.align(labelPlace(view)).padding(horizontal = 12.dp, vertical = 4.dp)) { LiveNote(live.count, notes) }
            }
        }
    }
}

@Composable
private fun LiveNote(count: StateFlow<Long>, notes: NoteStyle) {
    val now by count.collectAsStateWithLifecycle()
    // Reading the counter makes this follow the sound.
    if (now > 0) NoteLabel(Recorder.live.pitch, notes)
}

@Composable
private fun LevelLabel(count: State<Long>, flow: StateFlow<Long>) {
    var shown by remember { mutableFloatStateOf(-100f) }
    LaunchedEffect(flow) {
        flow.collect {
            val now = decibels(max(Recorder.live.peaks[0], Recorder.live.peaks[1]))
            shown = max(now, shown - 0.8f)
        }
    }
    if (count.value == 0L || shown < -70) return
    val colors = LocalSoundColors.current
    Row(Modifier.padding(end = 8.dp).clearAndSetSemantics {}, Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        SoundCanvas(Modifier.size(72.dp, 6.dp)) {
            val round = CornerRadius(size.height / 2)
            drawRoundRect(colors.raised, cornerRadius = round)
            val heat = Brush.horizontalGradient(0f to colors.left, 0.7f to colors.left, 0.88f to colors.right, 0.97f to colors.loud)
            clipRect(right = size.width * (1 + shown / 60).coerceIn(0f, 1f)) { drawRoundRect(heat, cornerRadius = round) }
        }
        Text(
            "${shown.roundToInt()} dB", Modifier.widthIn(min = 44.dp), color = if (shown > -1.2f) colors.loud else colors.text, textAlign = TextAlign.End,
            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
        )
    }
}

private fun Modifier.dragKeys(range: KeyRange) = pointerInput(range) {
    detectVerticalDragGestures { change, amount ->
        change.consume()
        range.drag(amount / size.height * KeyRange.KEYS)
    }
}

/** The same two boxes for a finished recording, with a needle that can be dragged. */
@Composable
fun RecordingBoxes(
    drawing: Drawing, window: TimeWindow, needle: () -> Float, onSeek: (Float) -> Unit, markers: List<Float>, loop: Pair<Float?, Float?>,
    view: FrequencyView, onView: (FrequencyView) -> Unit, notes: NoteStyle, score: Score?, playing: Boolean, modifier: Modifier = Modifier,
) {
    val map = drawing.map
    val colors = LocalSoundColors.current
    val painter = rememberPainter()
    val waveText = stringResource(R.string.waveform)
    val frequencyText = stringResource(R.string.frequencies)
    val image = remember(map) { HeatImage() }
    val range = remember(map) { KeyRange().apply { map?.let { fit(it.pitches()) } } }
    val line = remember { FloatArray(SoundAnalyzer.LINE_POINTS) }

    // The picture stays the same while only the needle moves, so it is drawn once and kept.
    val still = Modifier.graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SoundBox(waveText, Modifier.weight(0.42f), aside = {
            if (!drawing.done) {
                val text = if (drawing.failed) stringResource(R.string.not_drawn) else stringResource(R.string.drawing, (drawing.progress * 100).toInt())
                Text(text, Modifier.padding(end = 8.dp), style = MaterialTheme.typography.labelMedium)
            }
        }) { inner ->
            Box(inner.timeGestures(window, onSeek).semantics { contentDescription = waveText }) {
                SoundCanvas(Modifier.fillMaxSize().then(still)) {
                    shade(colors, window, loop)
                    if (map != null) waveform(painter, colors, map, window.from * PER_SECOND, window.span * PER_SECOND)
                    timeGrid(painter, colors, window.from, window.span)
                    for (marker in markers) {
                        val x = (marker - window.from) / window.span * size.width
                        if (x in 0f..size.width) {
                            drawLine(colors.curve, Offset(x, 0f), Offset(x, size.height), 1.5.dp.toPx())
                            drawRect(colors.curve, Offset(x, 0f), Size(8.dp.toPx(), 6.dp.toPx()))
                        }
                    }
                }
                SoundCanvas(Modifier.fillMaxSize()) {
                    val x = (needle() - window.from) / window.span * size.width
                    // What hasn't been played yet gets a little darker, once it plays.
                    val left = x.coerceIn(0f, size.width)
                    drawRect(colors.box.copy(alpha = 0.45f * needle().coerceIn(0f, 1f)), Offset(left, 0f), Size(size.width - left, size.height))
                    needle(colors, x)
                }
            }
        }
        SoundBox(null, Modifier.weight(0.58f), aside = { ViewTabs(view, onView) }) { inner ->
            Box(inner.semantics { contentDescription = frequencyText }) {
                if (view == FrequencyView.SHEET && score != null) {
                    // The finished sheet, with its bars, takes the place of the first impression.
                    SheetRows(score, needle, playing, PaperColors(colors.text, colors.needle, colors.right, colors.needle), null, onSeek, null, Modifier.fillMaxSize(), 5.6.dp)
                } else if (map != null) {
                    if (view == FrequencyView.SPECTRUM) {
                        SoundCanvas(Modifier.fillMaxSize()) {
                            storedLine(map, (needle() * PER_SECOND).toLong(), line)
                            spectrum(painter, colors, line, null)
                        }
                    } else if (view == FrequencyView.SHEET) {
                        val sheet = rememberScorePainter()
                        val held by produceState(emptyList<HeldNote>(), map) { value = withContext(Dispatchers.Default) { heldNotes(map.pitches(), 0.02f) } }
                        // A whole song on one line would be a grey stripe, so this shows a few seconds at a time.
                        val span = minOf(window.span, 7f)
                        val from = if (window.span <= 7f) window.from else (needle() - span * 0.3f).coerceIn(0f, maxOf(0f, window.length - span))
                        SoundCanvas(Modifier.fillMaxSize().timeGestures(window, onSeek)) { liveStaff(sheet, colors, held, from, span, needle(), notes) }
                    } else {
                        Box(Modifier.fillMaxSize().timeGestures(window, onSeek)) {
                            SoundCanvas(Modifier.fillMaxSize().then(still)) {
                                val first = window.from * PER_SECOND
                                val count = window.span * PER_SECOND
                                if (view == FrequencyView.HISTORY) history(painter, image, map, first, count)
                                else notes(painter, colors, image, map, first, count, range, notes)
                            }
                            SoundCanvas(Modifier.fillMaxSize()) { needle(colors, (needle() - window.from) / window.span * size.width) }
                        }
                    }
                    Box(Modifier.align(labelPlace(view)).padding(horizontal = 12.dp, vertical = 4.dp)) {
                        StoredNote(map, needle, notes)
                    }
                }
            }
        }
    }
}

/** The notes between two columns, in seconds after the first. */
private fun heldIn(columns: Columns, from: Long, to: Long): List<HeldNote> {
    val pitches = FloatArray(((to - from) * MapFormat.PITCHES).toInt()) { i ->
        val at = columns.offset(from + i / MapFormat.PITCHES)
        if (at < 0) 0f else columns.format.pitch(columns.buffer, at, i % MapFormat.PITCHES)
    }
    return heldNotes(pitches, 1f / (MapFormat.COLUMNS_PER_SECOND * MapFormat.PITCHES))
}

private const val PER_SECOND = MapFormat.COLUMNS_PER_SECOND.toDouble()

@Composable
private fun StoredNote(map: SoundMap, needle: () -> Float, notes: NoteStyle) {
    val at = map.offset((needle() * PER_SECOND).toLong())
    NoteLabel(if (at < 0) 0f else map.format.pitch(map.buffer, at, 0), notes)
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.shade(colors: SoundColors, window: TimeWindow, loop: Pair<Float?, Float?>) {
    val start = loop.first ?: return
    val a = (start - window.from) / window.span * size.width
    val b = loop.second?.let { (it - window.from) / window.span * size.width } ?: (a + 2.dp.toPx())
    drawRect(colors.curve.copy(alpha = 0.18f), Offset(a, 0f), Size(max(b - a, 2.dp.toPx()), size.height))
    for ((x, name) in listOf(a to "A", b to "B")) if (x in 0f..size.width && (name == "A" || loop.second != null)) {
        drawLine(colors.curve, Offset(x, 0f), Offset(x, size.height), 2.dp.toPx())
    }
}

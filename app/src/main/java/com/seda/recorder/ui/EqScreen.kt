package com.seda.recorder.ui

import android.graphics.Paint
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.seda.recorder.R
import com.seda.recorder.app
import com.seda.recorder.sound.EqBand
import com.seda.recorder.sound.EqMode
import com.seda.recorder.sound.EqPreset
import com.seda.recorder.sound.EqSettings
import com.seda.recorder.sound.Equalizer
import com.seda.recorder.sound.FilterType
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

private const val RANGE = 18f

/**
 * The equalizer. "Bands" shows all 31 standard frequencies at once; drag across them to draw a curve.
 * "Curve" has movable points like a studio equalizer. Behind both, the sound is shown live.
 */
@Composable
fun EqEditor(eq: EqSettings, sampleRate: Int, onChange: (EqSettings) -> Unit, liveLine: (() -> FloatArray)?, modifier: Modifier = Modifier) {
    val store = LocalContext.current.app.options
    var own by remember { mutableStateOf(store.eqPresets) }
    var naming by remember { mutableStateOf(false) }
    var selected by rememberSaveable(eq.mode) { mutableIntStateOf(if (eq.mode == EqMode.BANDS) 17 else 3) }

    Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Choice(
                listOf(EqMode.BANDS to stringResource(R.string.eq_bands), EqMode.CURVE to stringResource(R.string.eq_curve)),
                eq.mode, Modifier.weight(1f),
            ) { onChange(eq.copy(mode = it)) }
            val label = stringResource(R.string.eq_on)
            Switch(eq.on, { onChange(eq.copy(on = it)) }, Modifier.padding(start = 16.dp).semantics { contentDescription = label })
        }

        // The curve needs room for its sliders below, the bands don't.
        val share = if (eq.mode == EqMode.BANDS) 0.5f else 0.36f
        val screenHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
        val graphHeight = (screenHeight * share).coerceIn(260.dp, 520.dp)
        EqGraph(eq, sampleRate, selected, { selected = it }, onChange, liveLine, Modifier.fillMaxWidth().height(graphHeight))

        Group { if (eq.mode == EqMode.BANDS) BandDetails(eq, selected, onChange) else PointDetails(eq, selected, onChange) }

        Column {
            GroupTitle(stringResource(R.string.eq_presets), Modifier.padding(bottom = 0.dp))
            FlowRow(Modifier.padding(horizontal = 4.dp), Arrangement.spacedBy(8.dp)) {
                for (preset in EqPreset.entries) {
                    val bands = preset.bands()
                    Pill(eq.mode == EqMode.BANDS && eq.bands == bands || preset == EqPreset.FLAT && eq.isFlat, stringResource(preset.label), onPage = true) {
                        onChange(if (preset == EqPreset.FLAT) eq.flat() else eq.copy(on = true, mode = EqMode.BANDS, bands = bands))
                    }
                }
                for ((name, preset) in own) {
                    Pill(eq.copy(on = true) == preset.copy(on = true), name, onPage = true, trailing = {
                        IconButton({ own = (own - name).also { store.eqPresets = it } }, Modifier.size(24.dp)) {
                            Icon(painterResource(R.drawable.ic_close), stringResource(R.string.remove_named, name), Modifier.size(16.dp))
                        }
                    }) { onChange(preset) }
                }
                Pill(false, stringResource(R.string.save_preset), icon = R.drawable.ic_add, onPage = true, enabled = !eq.isFlat) { naming = true }
            }
        }
        Note(stringResource(if (eq.mode == EqMode.BANDS) R.string.eq_bands_help else R.string.eq_curve_help), Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp))
    }

    if (naming) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { naming = false },
            title = { Text(stringResource(R.string.save_preset)) },
            text = { OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.name)) }, singleLine = true) },
            confirmButton = {
                TextButton({ own = (own + (name.trim() to eq)).also { store.eqPresets = it }; naming = false }, enabled = name.isNotBlank()) {
                    Text(stringResource(R.string.save))
                }
            },
            dismissButton = { TextButton({ naming = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

private val EqPreset.label
    get() = when (this) {
        EqPreset.FLAT -> R.string.preset_flat
        EqPreset.VOICE -> R.string.preset_voice
        EqPreset.SINGING -> R.string.preset_singing
        EqPreset.LECTURE -> R.string.preset_lecture
        EqPreset.INSTRUMENT -> R.string.preset_instrument
        EqPreset.LESS_HISS -> R.string.preset_hiss
        EqPreset.LESS_RUMBLE -> R.string.preset_rumble
    }

@Composable
private fun EqGraph(
    eq: EqSettings, sampleRate: Int, selected: Int, onSelect: (Int) -> Unit, onChange: (EqSettings) -> Unit, liveLine: (() -> FloatArray)?, modifier: Modifier,
) {
    val colors = LocalSoundColors.current
    val painter = rememberPainter()
    val now by rememberUpdatedState(eq)
    val change by rememberUpdatedState(onChange)
    val select by rememberUpdatedState(onSelect)
    val filters = remember(eq, sampleRate) { Equalizer.design(eq.copy(on = true), sampleRate) }
    val description = stringResource(R.string.eq_graph)

    SoundCanvas(
        modifier.display().semantics { contentDescription = description }
            .pointerInput(eq.mode) {
                val labels = LABELS.toPx()
                fun gain(y: Float) = ((1 - y / ((size.height - labels) / 2)) * RANGE).coerceIn(-RANGE, RANGE)
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    if (now.mode == EqMode.BANDS) {
                        var bands = now.bands
                        var last = down.position
                        fun band(x: Float) = ((x - EDGE.toPx()) / (size.width - 2 * EDGE.toPx()) * bands.size).toInt().coerceIn(bands.indices)
                        fun paint(to: Offset) {
                            // Fast fingers skip bands, so fill in everything between the last two points.
                            val a = band(last.x)
                            val b = band(to.x)
                            val next = bands.toMutableList()
                            for (i in minOf(a, b)..maxOf(a, b)) {
                                val share = if (a == b) 1f else (i - a).toFloat() / (b - a)
                                val value = gain(last.y + (to.y - last.y) * share)
                                next[i] = if (abs(value) < 0.6f) 0f else (value * 2).roundToInt() / 2f
                            }
                            bands = next
                            last = to
                            select(b)
                            change(now.copy(on = true, bands = next))
                        }
                        paint(down.position)
                        while (true) {
                            val event = awaitPointerEvent()
                            val finger = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!finger.pressed) break
                            paint(finger.position)
                            finger.consume()
                        }
                    } else {
                        val height = size.height - labels
                        fun place(b: EqBand) = Offset(frequencyToX(b.frequency, size.width.toFloat()), height / 2 * (1 - (if (b.hasGain) b.gain else 0f) / RANGE))
                        val index = now.curve.indices.minBy { (place(now.curve[it]) - down.position).getDistance() }
                        val grip = place(now.curve[index]) - down.position
                        if (hypot(grip.x, grip.y) > 40.dp.toPx()) return@awaitEachGesture
                        select(index)
                        while (true) {
                            val event = awaitPointerEvent()
                            val finger = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!finger.pressed) break
                            if ((finger.position - down.position).getDistance() > viewConfiguration.touchSlop / 2) {
                                val to = finger.position + grip
                                val point = now.curve[index]
                                val value = gain(to.y)
                                change(
                                    now.withPoint(
                                        index,
                                        point.copy(frequency = xToFrequency(to.x, size.width.toFloat()), gain = if (abs(value) < 0.4f) 0f else value, on = true),
                                    ),
                                )
                            }
                            finger.consume()
                        }
                    }
                }
            },
    ) {
        val height = size.height - LABELS.toPx()
        clip(height) { liveLine?.let { spectrum(painter, colors, it(), null, scale = false) } }
        for (db in listOf(12f, 6f, 0f, -6f, -12f)) {
            val y = height / 2 * (1 - db / RANGE)
            drawLine(if (db == 0f) colors.label else colors.grid, Offset(0f, y), Offset(size.width, y))
            painter.text(this, "${if (db > 0) "+" else ""}${db.toInt()}", size.width - 4.dp.toPx(), y - 2.dp.toPx(), align = Paint.Align.RIGHT)
        }
        val strength = if (eq.on) 1f else 0.35f
        if (eq.mode == EqMode.BANDS) bands(eq, selected, height, painter, colors, strength) else points(eq, selected, height, painter, colors, strength, filters, sampleRate)
    }
}

private val LABELS = 34.dp
private val EDGE = 6.dp

private fun DrawScope.clip(height: Float, draw: DrawScope.() -> Unit) {
    drawContext.canvas.save()
    drawContext.canvas.clipRect(0f, 0f, size.width, height)
    draw()
    drawContext.canvas.restore()
}

private fun DrawScope.bands(eq: EqSettings, selected: Int, height: Float, painter: Painter, colors: SoundColors, strength: Float) {
    val step = (size.width - 2 * EDGE.toPx()) / eq.bands.size
    for ((i, gain) in eq.bands.withIndex()) {
        val x = EDGE.toPx() + (i + 0.5f) * step
        val y = height / 2 * (1 - gain / RANGE)
        val color = (if (i == selected) colors.needle else colors.curve).copy(alpha = strength)
        drawLine(colors.grid, Offset(x, 0f), Offset(x, height))
        drawRect(color.copy(alpha = 0.35f * strength), Offset(x - step * 0.32f, minOf(y, height / 2)), Size(step * 0.64f, abs(y - height / 2)))
        val knob = Size(step * 0.8f, 6.dp.toPx())
        drawRoundRect(color, Offset(x - knob.width / 2, y - knob.height / 2), knob, CornerRadius(3.dp.toPx()))
        rotate(-90f, Offset(x, size.height)) {
            painter.text(this, hertz(Equalizer.FREQUENCIES[i]), x + 4.dp.toPx(), size.height + painter.lineHeight * 0.35f, if (i == selected) colors.needle else colors.label, bold = i == selected)
        }
    }
}

private fun DrawScope.points(
    eq: EqSettings, selected: Int, height: Float, painter: Painter, colors: SoundColors, strength: Float,
    filters: List<com.seda.recorder.sound.Coefficients>, sampleRate: Int,
) {
    for (hz in floatArrayOf(20f, 50f, 100f, 200f, 500f, 1000f, 2000f, 5000f, 10000f, 20000f)) {
        val x = frequencyToX(hz, size.width)
        drawLine(colors.grid, Offset(x, 0f), Offset(x, height))
        val align = if (hz == 20f) Paint.Align.LEFT else if (hz == 20000f) Paint.Align.RIGHT else Paint.Align.CENTER
        val edge = if (hz == 20f) 8.dp.toPx() else if (hz == 20000f) -8.dp.toPx() else 0f
        painter.text(this, hertz(hz), x + edge, height + painter.lineHeight + 8.dp.toPx(), align = align)
    }
    clip(height) { eqCurve(filters, sampleRate, colors.curve.copy(alpha = strength), height, RANGE) }
    for ((i, band) in eq.curve.withIndex()) {
        val center = Offset(frequencyToX(band.frequency, size.width), height / 2 * (1 - (if (band.hasGain) band.gain else 0f) / RANGE))
        val color = if (i == selected) colors.needle else colors.curve
        drawCircle(colors.box, 11.dp.toPx(), center)
        drawCircle(color.copy(alpha = if (band.on) 0.9f else 0.35f), 11.dp.toPx(), center)
        painter.text(this, letter(i, band), center.x, center.y + painter.lineHeight * 0.36f, colors.box, Paint.Align.CENTER, true)
    }
}

private fun letter(index: Int, band: EqBand) = when (band.type) {
    FilterType.LOW_CUT -> "HP"
    FilterType.HIGH_CUT -> "LP"
    FilterType.LOW_SHELF -> "L"
    FilterType.HIGH_SHELF -> "H"
    FilterType.PEAK -> "${index - 1}"
}

private fun EqSettings.withPoint(index: Int, band: EqBand) = copy(on = true, curve = curve.toMutableList().also { it[index] = band })

@Composable
private fun BandDetails(eq: EqSettings, selected: Int, onChange: (EqSettings) -> Unit) {
    val gain = eq.bands[selected]
    fun set(value: Float) = onChange(eq.copy(on = true, bands = eq.bands.toMutableList().also { it[selected] = value.coerceIn(-RANGE, RANGE) }))
    Cell { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) {
            Text("${hertz(Equalizer.FREQUENCIES[selected])}Hz".replace("kHz", " kHz").replace(Regex("(\\d)Hz"), "$1 Hz"), style = MaterialTheme.typography.titleMedium)
            Text(decibelText(gain), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        }
        Step("−", stringResource(R.string.lower)) { set(gain - 0.5f) }
        Step("0", stringResource(R.string.eq_reset_band)) { set(0f) }
        Step("+", stringResource(R.string.higher)) { set(gain + 0.5f) }
    } }
}

@Composable
private fun Step(text: String, description: String, onClick: () -> Unit) {
    FilledTonalIconButton(onClick, Modifier.size(48.dp).semantics { contentDescription = description }) {
        Text(text, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun PointDetails(eq: EqSettings, selected: Int, onChange: (EqSettings) -> Unit) {
    val band = eq.curve[selected]
    fun set(next: EqBand) = onChange(eq.withPoint(selected, next))
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(Modifier.cell().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(
                    when (band.type) {
                        FilterType.LOW_CUT -> R.string.point_low_cut
                        FilterType.HIGH_CUT -> R.string.point_high_cut
                        FilterType.LOW_SHELF -> R.string.point_low_shelf
                        FilterType.HIGH_SHELF -> R.string.point_high_shelf
                        FilterType.PEAK -> R.string.point_peak
                    },
                    selected - 1,
                ),
                Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
            )
            Switch(band.on, { set(band.copy(on = it)) })
        }
        Labelled(stringResource(R.string.frequency), "${band.frequency.roundToInt()} Hz") {
            Slider(ln(band.frequency / 20) / ln(1000f), { set(band.copy(frequency = 20 * 1000f.pow(it))) })
        }
        if (band.hasGain) Labelled(stringResource(R.string.gain), decibelText(band.gain)) {
            Slider(band.gain, { set(band.copy(gain = if (abs(it) < 0.4f) 0f else it)) }, valueRange = -RANGE..RANGE)
        }
        Labelled(stringResource(R.string.width), "Q %.1f".format(java.util.Locale.ROOT, band.q)) {
            Slider(ln(band.q / 0.3f) / ln(40f), { set(band.copy(q = 0.3f * 40f.pow(it))) })
        }
    }
}

/** A small picture of the equalizer for the button that opens it. */
@Composable
fun EqPreview(eq: EqSettings, sampleRate: Int, modifier: Modifier, color: Color) {
    val filters = remember(eq, sampleRate) { Equalizer.design(eq, sampleRate) }
    SoundCanvas(modifier.graphicsLayer { clip = true }) {
        drawLine(color.copy(alpha = 0.3f), Offset(0f, size.height / 2), Offset(size.width, size.height / 2))
        eqCurve(filters, sampleRate, color, size.height, RANGE)
    }
}

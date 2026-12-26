package com.seda.recorder.ui

import android.graphics.Bitmap
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.seda.recorder.sound.Coefficients
import com.seda.recorder.sound.Columns
import com.seda.recorder.sound.Equalizer
import com.seda.recorder.sound.MapFormat
import com.seda.recorder.sound.NoteStyle
import com.seda.recorder.sound.Notes
import com.seda.recorder.sound.SoundAnalyzer
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong

private const val PER_SECOND = MapFormat.COLUMNS_PER_SECOND
private const val PARTS = MapFormat.WAVE_PARTS

/** The part of the sound that is on the screen, in seconds. Both boxes share it, so they always line up. */
@Stable
class TimeWindow(val length: Float, span: Float = length) {
    var from by mutableFloatStateOf(0f)
        private set
    var span by mutableFloatStateOf(span.coerceIn(min(length, 0.5f), length))
        private set
    val to get() = from + span
    val zoomed get() = span < length * 0.999f

    fun zoom(factor: Float, around: Float) {
        val next = (span / factor).coerceIn(min(length, 0.5f), length)
        from = (around - (around - from) * next / span).coerceIn(0f, length - next)
        span = next
    }

    fun move(seconds: Float) {
        from = (from + seconds).coerceIn(0f, max(0f, length - span))
    }

    /** Turns the page when the needle runs out of the picture. */
    fun follow(needle: Float) {
        if (needle < from || needle > to) from = (needle - span * 0.1f).coerceIn(0f, max(0f, length - span))
    }
}

/** One finger moves the needle, two fingers zoom and move the picture. */
fun Modifier.timeGestures(window: TimeWindow, onSeek: (Float) -> Unit): Modifier = pointerInput(window) {
    awaitEachGesture {
        val first = awaitFirstDown()
        var fingers = 1
        fun time(x: Float) = window.from + (x / size.width).coerceIn(0f, 1f) * window.span
        while (true) {
            val event = awaitPointerEvent()
            val pressed = event.changes.count { it.pressed }
            if (pressed >= 2) {
                fingers = 2
                val center = event.calculateCentroid()
                window.zoom(event.calculateZoom(), time(center.x))
                window.move(-event.calculatePan().x / size.width * window.span)
                event.changes.forEach { it.consume() }
            } else if (pressed == 1 && fingers == 1) {
                val change = event.changes.first { it.pressed }
                if (abs(change.position.x - first.position.x) > viewConfiguration.touchSlop || change.isConsumed) {
                    onSeek(time(change.position.x))
                    change.consume()
                }
            } else if (pressed == 0) {
                val up = event.changes.first()
                if (fingers == 1 && (up.position - first.position).getDistance() < viewConfiguration.touchSlop) onSeek(time(up.position.x))
                break
            }
        }
    }
}

/** Text and grid drawing with the same small style everywhere. */
class Painter(density: Float, private val colors: SoundColors) {
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 10 * density
        color = colors.label.toArgb()
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        fontFeatureSettings = "tnum"
    }
    private val wave = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val shades = arrayOfNulls<Pair<Float, Shader>>(4)
    val image = Paint(Paint.FILTER_BITMAP_FLAG)
    val sharp = Paint()
    val lineHeight get() = text.textSize

    fun text(scope: DrawScope, value: String, x: Float, y: Float, color: Color = colors.label, align: Paint.Align = Paint.Align.LEFT, bold: Boolean = false) {
        text.color = color.toArgb()
        text.textAlign = align
        text.isFakeBoldText = bold
        scope.drawContext.canvas.nativeCanvas.drawText(value, x, y, text)
    }

    fun width(value: String) = text.measureText(value)

    /** The paint for the bars of one lane: deep in the middle, bright outside, and coral where it is nearly too loud. */
    fun bars(lane: Int, lanes: Int, laneHeight: Float, width: Float): Paint {
        val at = lanes * 2 - 2 + lane
        val shade = shades[at]?.takeIf { it.first == laneHeight }?.second ?: run {
            val color = (if (lane == 0) colors.left else colors.right)
            val deep = lerp(color, colors.box, 0.45f).toArgb()
            val loud = colors.loud.toArgb()
            LinearGradient(
                0f, laneHeight * lane, 0f, laneHeight * (lane + 1), intArrayOf(loud, loud, color.toArgb(), deep, color.toArgb(), loud, loud),
                floatArrayOf(0f, 0.06f, 0.15f, 0.5f, 0.85f, 0.94f, 1f), Shader.TileMode.CLAMP,
            ).also { shades[at] = laneHeight to it }
        }
        return wave.apply { shader = shade; strokeWidth = width }
    }

    fun greyBars(width: Float): Paint = wave.apply { shader = null; color = colors.idle.toArgb(); strokeWidth = width }

    /** Text that can be read on top of a picture. */
    fun label(scope: DrawScope, value: String, x: Float, y: Float, bold: Boolean = false) = with(scope) {
        val edge = 3.dp.toPx()
        val back = Size(width(value) + edge * 2, lineHeight + edge)
        drawRoundRect(colors.box.copy(alpha = 0.8f), Offset(x - edge, y - lineHeight), back, CornerRadius(edge))
        text(this, value, x, y, bold = bold)
    }
}

@Composable
fun rememberPainter(): Painter {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val colors = LocalSoundColors.current
    return remember(density, colors) { Painter(density.density * density.fontScale, colors) }
}

/** The times under a picture, at round steps that fit. */
fun DrawScope.timeGrid(painter: Painter, colors: SoundColors, from: Float, span: Float) {
    val step = floatArrayOf(0.1f, 0.2f, 0.5f, 1f, 2f, 5f, 10f, 15f, 30f, 60f, 120f, 300f, 600f, 900f, 1800f, 3600f, 7200f)
        .firstOrNull { it / span * size.width > 56.dp.toPx() } ?: 14400f
    var time = floor(from / step) * step
    while (time < from + span) {
        val x = (time - from) / span * size.width
        if (x > 0) {
            drawLine(colors.grid, Offset(x, 0f), Offset(x, size.height))
            painter.label(this, clock(time, step < 1), x + 3.dp.toPx(), size.height - 3.dp.toPx())
        }
        time += step
    }
}

fun DrawScope.needle(colors: SoundColors, x: Float) {
    if (x !in 0f..size.width) return
    val knob = 5.dp.toPx()
    drawLine(colors.needle, Offset(x, knob), Offset(x, size.height), 2.dp.toPx())
    drawCircle(colors.needle, knob, Offset(x, knob))
}

/**
 * Draws one lane per channel. [first] is the column at the left edge, as a fraction, and [count] how
 * many fit. [kept] tells which columns were recorded; the others are grey.
 */
fun DrawScope.waveform(painter: Painter, colors: SoundColors, columns: Columns, first: Double, count: Double, kept: ((Long) -> Boolean)? = null) {
    val format = columns.format
    val buffer = columns.buffer
    val lanes = format.channels
    val laneHeight = size.height / lanes
    val pixelsPerPart = size.width / (count * PARTS)
    // Every bar always stands for the same moment, so that it glides along instead of flickering.
    val partsPerBar = max(1L, (BAR.toPx() / pixelsPerPart).roundToLong())
    val step = pixelsPerPart * partsPerBar
    val width = min(step * 0.62, 4.0 * density).toFloat()
    val skip = max(1L, partsPerBar / 400)
    val start = floor(first * PARTS / partsPerBar).toLong()
    val end = floor((first + count) * PARTS / partsPerBar).toLong()
    val canvas = drawContext.canvas.nativeCanvas
    val bars = FloatArray((end - start + 1).toInt() * 4)
    val grey = FloatArray(bars.size)
    for (lane in 0 until lanes) {
        val middle = laneHeight * (lane + 0.5f)
        val reach = laneHeight * 0.48f - width / 2
        var used = 0
        var greyUsed = 0
        for (bar in start..end) {
            var low = 0f
            var high = 0f
            var found = false
            var part = bar * partsPerBar
            while (part < (bar + 1) * partsPerBar) {
                val at = columns.offset(Math.floorDiv(part, PARTS.toLong()))
                if (at >= 0) {
                    val index = Math.floorMod(part, PARTS)
                    low = min(low, format.low(buffer, at, index, lane))
                    high = max(high, format.high(buffer, at, index, lane))
                    found = true
                }
                part += skip
            }
            if (!found) continue
            val x = ((bar + 0.5) * step - first * PARTS * pixelsPerPart).toFloat()
            // A quiet room is a row of dots, not an empty box.
            val top = middle - max(visible(high) * reach, 0.1f)
            val bottom = middle + max(visible(-low) * reach, 0.1f)
            if (kept == null || kept(Math.floorDiv(bar * partsPerBar, PARTS.toLong()))) {
                bars[used++] = x; bars[used++] = top; bars[used++] = x; bars[used++] = bottom
            } else {
                grey[greyUsed++] = x; grey[greyUsed++] = top; grey[greyUsed++] = x; grey[greyUsed++] = bottom
            }
        }
        canvas.drawLines(grey, 0, greyUsed, painter.greyBars(width))
        canvas.drawLines(bars, 0, used, painter.bars(lane, lanes, laneHeight, width))
        if (lanes == 2) {
            val name = if (lane == 0) "L" else "R"
            val baseline = laneHeight * lane + painter.lineHeight + 3.dp.toPx()
            painter.label(this, name, 16.dp.toPx(), baseline, bold = true)
        }
    }
}

/** The room for one bar of a waveform, with the gap next to it. */
private val BAR = 3.6.dp

/** Voices are recorded far below the loudest possible level, so quiet sound is drawn taller than it is. */
private fun visible(level: Float) = max(level, 0f).pow(0.6f)

private const val LOW_HZ = 20f
private const val HIGH_HZ = 20000f
private val SPECTRUM_LINES = floatArrayOf(20f, 50f, 100f, 200f, 500f, 1000f, 2000f, 5000f, 10000f, 20000f)

fun frequencyToX(hz: Float, width: Float) = ln(hz / LOW_HZ) / ln(HIGH_HZ / LOW_HZ) * width
fun xToFrequency(x: Float, width: Float) = LOW_HZ * Math.pow((HIGH_HZ / LOW_HZ).toDouble(), (x / width).toDouble().coerceIn(0.0, 1.0)).toFloat()

/** The loudness of every frequency at this moment, low on the left and high on the right. */
fun DrawScope.spectrum(painter: Painter, colors: SoundColors, line: FloatArray, peaks: FloatArray?, floorDb: Float = -90f, scale: Boolean = true) {
    val bottom = if (scale) size.height - painter.lineHeight - 6.dp.toPx() else size.height
    fun y(db: Float) = (db.coerceIn(floorDb, 0f) / floorDb) * bottom
    if (scale) {
        var db = -20f
        while (db > floorDb) {
            drawLine(colors.grid, Offset(0f, y(db)), Offset(size.width, y(db)))
            painter.text(this, "${db.toInt()}", 4.dp.toPx(), y(db) - 2.dp.toPx())
            db -= 20f
        }
        val last = size.width - 12.dp.toPx() - painter.width(hertz(HIGH_HZ)) - 6.dp.toPx()
        for (hz in SPECTRUM_LINES) {
            val x = frequencyToX(hz, size.width)
            drawLine(colors.grid, Offset(x, 0f), Offset(x, bottom))
            // On a narrow screen, the last two would touch.
            if (hz < HIGH_HZ && x + painter.width(hertz(hz)) / 2 > last) continue
            val align = if (hz == LOW_HZ) Paint.Align.LEFT else if (hz == HIGH_HZ) Paint.Align.RIGHT else Paint.Align.CENTER
            // Kept away from the rounded corners.
            val edge = if (hz == LOW_HZ) 12.dp.toPx() else if (hz == HIGH_HZ) -12.dp.toPx() else 0f
            painter.text(this, hertz(hz), x + edge, size.height - 3.dp.toPx(), align = align)
        }
    }
    fun trace(values: FloatArray) = Path().apply {
        for (i in values.indices) {
            val x = i * size.width / (values.size - 1)
            if (i == 0) moveTo(x, y(values[i])) else lineTo(x, y(values[i]))
        }
    }
    val outline = trace(line)
    val filled = Path().apply {
        addPath(outline)
        lineTo(size.width, bottom)
        lineTo(0f, bottom)
        close()
    }
    val heat = Brush.verticalGradient(0f to Color(HeatPalette[200]), 0.35f to Color(HeatPalette[130]), 0.75f to Color(HeatPalette[64]), 1f to Color(HeatPalette[50]), endY = bottom)
    if (peaks != null) drawPath(trace(peaks), colors.label.copy(alpha = 0.55f), style = Stroke(1.dp.toPx(), join = StrokeJoin.Round))
    drawPath(filled, heat, alpha = 0.8f)
    drawPath(outline, colors.left, style = Stroke(2.dp.toPx(), join = StrokeJoin.Round))
}

/** Reads one stored column as a line for [spectrum]. */
fun storedLine(columns: Columns, index: Long, into: FloatArray) {
    val start = columns.offset(index)
    for (i in into.indices) {
        val row = Notes.midi(SoundAnalyzer.lineFrequency(i.toFloat())) - MapFormat.LOWEST_KEY
        val a = floor(row).toInt().coerceIn(0, MapFormat.ROWS - 1)
        val b = (a + 1).coerceAtMost(MapFormat.ROWS - 1)
        into[i] = if (start < 0) -120f else {
            val low = columns.format.loudness(columns.buffer, start, a)
            val high = columns.format.loudness(columns.buffer, start, b)
            (low + (high - low) * (row - a).coerceIn(0f, 1f)) / 2.55f - 100
        }
    }
}

/** Draws what the equalizer does on top of a spectrum, with 0 dB in the middle. */
fun DrawScope.eqCurve(filters: List<Coefficients>, sampleRate: Int, color: Color, height: Float, range: Float) {
    val path = Path()
    val steps = 160
    for (i in 0..steps) {
        val x = i * size.width / steps
        val hz = min(xToFrequency(x, size.width), sampleRate * 0.499f)
        val db = Equalizer.decibelsAt(filters, hz.toDouble(), sampleRate).toFloat()
        val y = (height / 2 * (1 - db / range)).coerceIn(-height, height * 2)
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    drawPath(path, color, style = Stroke(2.dp.toPx(), join = StrokeJoin.Round))
    path.lineTo(size.width, height / 2)
    path.lineTo(0f, height / 2)
    path.close()
    drawPath(path, color.copy(alpha = color.alpha * 0.18f))
}

/** A reusable picture of rows of frequencies, for the two views that show how sound changes over time. */
class HeatImage {
    private var bitmap: Bitmap? = null
    private var pixels = IntArray(0)

    fun draw(scope: DrawScope, painter: Painter, columns: Columns, first: Double, count: Double, lowRow: Float, highRow: Float, sharp: Boolean, color: (Int) -> Int) {
        val width = min(Math.ceil(count).toInt() + 1, max(1, scope.size.width.toInt() / 2)).coerceAtLeast(2)
        val low = floor(lowRow).toInt().coerceIn(0, MapFormat.ROWS - 1)
        val high = Math.ceil(highRow.toDouble()).toInt().coerceIn(low + 1, MapFormat.ROWS)
        val rows = high - low
        if (pixels.size < width * rows) pixels = IntArray(width * rows)
        val whole = floor(first)
        val every = if (width >= count) 1.0 else count / (width - 1)
        for (x in 0 until width) {
            val start = columns.offset((whole + x * every).toLong())
            for (row in 0 until rows) {
                pixels[(rows - 1 - row) * width + x] = if (start < 0) 0 else color(columns.format.loudness(columns.buffer, start, low + row))
            }
        }
        val image = bitmap?.takeIf { it.width == width && it.height == rows } ?: Bitmap.createBitmap(width, rows, Bitmap.Config.ARGB_8888).also { bitmap = it }
        image.setPixels(pixels, 0, width, 0, 0, width, rows)
        val pixel = (scope.size.width / count * every).toFloat()
        val left = -((first - whole) * scope.size.width / count).toFloat()
        val rowHeight = scope.size.height / (highRow - lowRow)
        val area = RectF(left, scope.size.height - (high - lowRow) * rowHeight, left + width * pixel, scope.size.height - (low - lowRow) * rowHeight)
        scope.drawContext.canvas.nativeCanvas.drawBitmap(image, Rect(0, 0, width, rows), area, if (sharp) painter.sharp else painter.image)
    }
}

private val HISTORY_LINES = floatArrayOf(50f, 100f, 200f, 500f, 1000f, 2000f, 5000f, 10000f)

/** The spectrogram: time to the right, frequency upwards, loudness as colour. */
fun DrawScope.history(painter: Painter, image: HeatImage, columns: Columns, first: Double, count: Double) {
    drawRect(Color(HeatPalette[0]))
    // The quietest third is only noise. Leaving it dark makes the rest stand out.
    image.draw(this, painter, columns, first, count, 0f, MapFormat.ROWS.toFloat(), false) { HeatPalette[((it - 60) * 255 / 180).coerceIn(0, 255)] }
    var free = Float.NEGATIVE_INFINITY
    for (hz in HISTORY_LINES.sortedDescending()) {
        val y = size.height * (1 - (Notes.midi(hz) - MapFormat.LOWEST_KEY + 0.5f) / MapFormat.ROWS)
        drawLine(Color(0x30FFFFFF), Offset(0f, y), Offset(size.width, y))
        // In a low box, a label that would touch the one above it is left out, and so is one cut off at the top.
        if (y - 2.dp.toPx() < maxOf(free, painter.lineHeight * 0.8f)) continue
        free = y - 2.dp.toPx() + painter.lineHeight
        painter.text(this, hertz(hz), 4.dp.toPx(), y - 2.dp.toPx(), Color(0xCCFFFFFF))
    }
}

/** Which keys the note view shows. It follows the voice, slowly enough to read. */
@Stable
class KeyRange {
    var center by mutableFloatStateOf(62f)
        private set
    var touched by mutableStateOf(false)
        private set

    fun follow(pitch: Float, share: Float) {
        if (touched || pitch <= 0) return
        val off = pitch - center
        if (abs(off) > KEYS * 0.3f) center += off * share
    }

    /** Shows all of these notes in the middle. */
    fun fit(pitches: FloatArray) {
        val sung = pitches.filter { it > 0 }.sorted()
        if (sung.isNotEmpty()) center = sung[sung.size / 2]
    }

    fun drag(keys: Float) {
        touched = true
        center = (center + keys).coerceIn(28f, 100f)
    }

    companion object {
        const val KEYS = 26f
    }
}

/** A piano roll: one row per key, how strongly each sounds, and a line for the note that was sung or played. */
fun DrawScope.notes(
    painter: Painter, colors: SoundColors, image: HeatImage, columns: Columns, first: Double, count: Double, range: KeyRange, style: NoteStyle,
) {
    val tuning = Notes.midi(440f, style.a4) - 69 // how far this tuning is from the usual one, in semitones
    val low = range.center - KeyRange.KEYS / 2
    val rowHeight = size.height / KeyRange.KEYS
    fun y(midi: Float) = size.height - (midi - low) * rowHeight
    val gutter = 40.dp.toPx()
    for (key in floor(low).toInt()..(low + KeyRange.KEYS).toInt() + 1) {
        drawRect(if (Notes.isBlackKey(key)) colors.blackKey else colors.whiteKey, Offset(0f, y(key + 0.5f)), Size(size.width, rowHeight))
        if (Math.floorMod(key, 12) == 0) drawLine(colors.grid, Offset(0f, y(key - 0.5f)), Offset(size.width, y(key - 0.5f)), 1.dp.toPx())
    }
    val shift = low + 0.5f - MapFormat.LOWEST_KEY - tuning
    image.draw(this, painter, columns, first, count, shift, shift + KeyRange.KEYS, true) { loud ->
        val strength = ((loud - 115) / 110f).coerceIn(0f, 1f)
        val color = HeatPalette[(60 + strength * 100).toInt()]
        ((strength * 120).toInt() shl 24) or (color and 0xFFFFFF)
    }

    val format = columns.format
    val step = size.width / (count * MapFormat.PITCHES).toFloat()
    val every = max(1, (1 / step).toInt())
    val thick = 3.dp.toPx()
    var before: Offset? = null
    var index = floor(first * MapFormat.PITCHES).toLong()
    val end = ((first + count) * MapFormat.PITCHES).toLong()
    while (index <= end) {
        val start = columns.offset(Math.floorDiv(index, MapFormat.PITCHES.toLong()))
        val pitch = if (start < 0) 0f else format.pitch(columns.buffer, start, Math.floorMod(index, MapFormat.PITCHES))
        val point = if (pitch > 0) Offset(((index + 0.5 - first * MapFormat.PITCHES) * step).toFloat(), y(pitch + tuning)) else null
        val last = before
        if (point != null) {
            if (last != null && abs(last.y - point.y) < rowHeight * 2.5f) {
                drawLine(colors.pitch, last, point, thick, androidx.compose.ui.graphics.StrokeCap.Round)
            } else {
                drawCircle(colors.pitch, thick / 2, point)
            }
        }
        before = point
        index += every
    }

    drawRect(colors.box.copy(alpha = 0.85f), Offset.Zero, Size(gutter, size.height))
    val all = rowHeight >= painter.lineHeight * 0.95f
    // The most useful names first; the others only where there is room left.
    val taken = mutableListOf<Float>()
    for (step in intArrayOf(0, 7, 4, 2, 9, 5, 11, 1, 3, 6, 8, 10)) {
        for (key in floor(low).toInt()..(low + KeyRange.KEYS).toInt() + 1) {
            if (Math.floorMod(key, 12) != step || (Notes.isBlackKey(key) && !all)) continue
            val center = y(key.toFloat())
            val room = if (all) rowHeight * 0.99f else painter.lineHeight
            if (center !in painter.lineHeight / 2..size.height - painter.lineHeight / 2 || taken.any { abs(it - center) < room }) continue
            taken += center
            val label = if (step == 0 || !all) Notes.label(key, style.names) else Notes.name(key, style.names)
            painter.text(this, label, 4.dp.toPx(), center + painter.lineHeight * 0.35f, bold = step == 0)
        }
    }
}

/** A plain box with a drawing, used by all sound pictures. */
@Composable
fun SoundCanvas(modifier: Modifier, draw: DrawScope.() -> Unit) = Canvas(modifier.clipToBounds(), draw)

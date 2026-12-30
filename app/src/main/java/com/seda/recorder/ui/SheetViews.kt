package com.seda.recorder.ui

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.seda.recorder.score.Clef
import com.seda.recorder.score.Engraver
import com.seda.recorder.score.Ink
import com.seda.recorder.score.Key
import com.seda.recorder.score.Look
import com.seda.recorder.score.Mode
import com.seda.recorder.score.Part
import com.seda.recorder.score.Row
import com.seda.recorder.score.Score
import com.seda.recorder.sound.HeldNote
import com.seda.recorder.sound.NoteStyle
import com.seda.recorder.sound.Notes
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext

@Composable
fun rememberScorePainter(): ScorePainter {
    val context = LocalContext.current
    return remember { ScorePainter(context) }
}

/** The colours of a page of music. */
class PaperColors(val ink: Color, val lit: Color, val chosen: Color, val needle: Color)

/** The notes that sound at a moment, found quickly. */
class Sounding(private val score: Score) {
    private val order = score.notes.indices.sortedBy { score.notes[it].start }.toIntArray()
    private val longest = score.notes.maxOfOrNull { it.length } ?: 0f

    /** How many notes have begun by then. */
    private fun begun(seconds: Float): Int {
        var low = 0
        var high = order.size
        while (low < high) { val mid = (low + high) / 2; if (score.notes[order[mid]].start <= seconds) low = mid + 1 else high = mid }
        return low
    }

    fun at(seconds: Float): Set<Int> {
        val out = mutableSetOf<Int>()
        var i = begun(seconds) - 1
        while (i >= 0 && score.notes[order[i]].start > seconds - longest) {
            val note = score.notes[order[i--]]
            if (note.end > seconds) out += order[i + 1]
        }
        return out
    }

    /** The notes that begin or go on between two moments. */
    fun between(from: Float, to: Float): List<Int> = (begun(from - longest) until begun(to)).map { order[it] }.filter { score.notes[it].end > from }
}

/**
 * The sheet, as wide as there is room. The notes that sound are coloured, a line shows the place, and the
 * page turns by itself. A tap on a note chooses it, one beside the notes goes there.
 */
@Composable
fun SheetRows(
    score: Score, position: () -> Float, moving: Boolean, colors: PaperColors, chosen: Int?, onSeek: (Float) -> Unit, onChoose: ((Int?) -> Unit)?,
    modifier: Modifier = Modifier, space: Dp = 7.dp, padding: PaddingValues = PaddingValues(0.dp), header: (@Composable () -> Unit)? = null,
) = BoxWithConstraints(modifier) {
    val painter = rememberScorePainter()
    var zoom by remember { mutableFloatStateOf(1f) }
    val density = LocalDensity.current
    val wide = with(density) { maxWidth.toPx() } - with(density) { 24.dp.toPx() }
    // On a narrow screen a bar still has to fit into a line.
    val unit = with(density) { space.toPx() } * zoom
    val columns = (wide / unit).coerceIn(30f, 220f)
    val real = wide / columns
    val rows by produceState<List<Row>?>(null, score, columns) { value = withContext(Dispatchers.Default) { Engraver(score, columns).rows() } }
    val shown = rows ?: return@BoxWithConstraints Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator(Modifier.size(32.dp)) }
    val sounding = remember(score) { Sounding(score) }
    val list = rememberLazyListState()
    val now by rememberUpdatedState(position)
    val before = if (header == null) 0 else 1
    fun rowAt(seconds: Float): Int { val tick = score.timing.clock.tick(seconds); return shown.indexOfLast { it.from <= tick }.coerceAtLeast(0) }

    LaunchedEffect(shown, moving) {
        var first = true
        snapshotFlow { rowAt(now()) }.distinctUntilChanged().collect { row ->
            val visible = list.layoutInfo.visibleItemsInfo.filter { it.offset >= 0 && it.offset + it.size <= list.layoutInfo.viewportEndOffset }.map { it.index }
            // While nothing plays, the page stays where the reader left it.
            if (moving || !first) { if (row + before !in visible || moving) list.animateScrollToItem(if (row == 0) 0 else row + before) }
            first = false
        }
    }
    LazyColumn(
        Modifier.fillMaxSize().transformable(rememberTransformableState { _, factor, _, _ -> zoom = (zoom * factor).coerceIn(0.45f, 2.5f) }), list, padding, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (header != null) item("header") { header() }
        itemsIndexed(shown) { index, row ->
            // Only the row with the music is drawn again and again.
            val lit by remember(row, sounding) { derivedStateOf { val s = now(); if (rowAt(s) == index) sounding.at(s) else emptySet() } }
            val heightDp = with(density) { ((row.height + 1.6f) * real).toDp() }
            val fingers = if (onChoose == null) Modifier.pointerInput(row) { detectTapGestures { at -> onSeek(score.timing.clock.seconds(row.tick(at.x / real))) } }
            else Modifier.pointerInput(row) {
                detectTapGestures { at ->
                    val x = at.x / real
                    val y = at.y / real
                    val near = row.spots.minByOrNull { hypot(it.x - x, it.y - y) }
                    if (near != null && hypot(near.x - x, near.y - y) < 2.4f) onChoose(near.note)
                    else { onChoose(null); onSeek(score.timing.clock.seconds(row.tick(x))) }
                }
            }
            Box(Modifier.height(heightDp)) {
                Canvas(Modifier.size(with(density) { wide.toDp() }, heightDp).then(fingers).semantics { contentDescription = "" }) {
                    val ink = colors.ink.toArgb()
                    drawIntoCanvas { canvas ->
                        painter.draw(canvas.nativeCanvas, row.ink, real, ink) { id -> if (id == chosen) colors.chosen.toArgb() else if (id in lit) colors.lit.toArgb() else null }
                    }
                }
                Canvas(Modifier.size(with(density) { wide.toDp() }, heightDp)) {
                    val tick = score.timing.clock.tick(now())
                    if (tick >= row.from && tick < row.to && (now() > 0.01f || moving)) {
                        val x = row.place(tick) * real
                        drawLine(colors.needle.copy(alpha = 0.75f), Offset(x, (row.top - 1.5f) * real), Offset(x, (row.bottom + 1.5f) * real), 2.dp.toPx())
                    }
                }
            }
        }
    }
}

/** Which keys are on the screen, and where. */
class Keyboard(lowest: Float, highest: Float) {
    private val first: Int
    private val last: Int
    val whites: Int

    init {
        // From C to B, and at least two octaves, so that the keys look familiar.
        var a = Math.floorDiv(floor(lowest).toInt(), 12) * 12
        var b = Math.floorDiv(highest.roundToInt(), 12) * 12 + 11
        while (b - a < 23) if (a > 36) a -= 12 else b += 12
        first = a
        last = b
        whites = (first..last).count { !Notes.isBlackKey(it) }
    }

    val keys get() = first..last

    /** The middle of a key, from 0 to 1. A koron lies between two keys. */
    fun place(pitch: Float): Float {
        val low = floor(pitch).toInt()
        val a = middle(low)
        return if (pitch == low.toFloat()) a else a + (middle(low + 1) - a) * (pitch - low)
    }

    private fun middle(key: Int): Float {
        val octave = Math.floorDiv(key - first, 12)
        val inside = Math.floorMod(key, 12)
        val white = octave * 7 + intArrayOf(0, 0, 1, 1, 2, 3, 3, 4, 4, 5, 5, 6)[inside]
        return (white + if (Notes.isBlackKey(key)) 1f else 0.5f) / whites
    }
}

/** Notes that fall onto a keyboard, in the colour of the hand that plays them. */
@Composable
fun FallingNotes(score: Score, position: () -> Float, sound: (Int) -> Boolean, onSeek: (Float) -> Unit, modifier: Modifier = Modifier, names: Boolean = true) {
    val colors = LocalSoundColors.current
    val painter = rememberPainter()
    var ahead by remember { mutableFloatStateOf(3.2f) }
    val sounding = remember(score) { Sounding(score) }
    val keyboard = remember(score) { Keyboard(score.notes.minOfOrNull { it.pitch } ?: 60f, score.notes.maxOfOrNull { it.pitch } ?: 72f) }
    val now by rememberUpdatedState(position)
    val fingers = Modifier.pointerInput(score) {
        detectDragGestures { change, amount ->
            change.consume()
            onSeek(now() + amount.y / size.height * ahead)
        }
    }.transformable(rememberTransformableState { _, factor, _, _ -> ahead = (ahead / factor).coerceIn(1.2f, 10f) })
    Canvas(modifier.then(fingers)) {
        val seconds = now()
        val white = size.width / keyboard.whites
        val keysHeight = (white * 4.6f).coerceIn(64.dp.toPx(), size.height * 0.32f)
        val floor = size.height - keysHeight
        val scale = floor / ahead
        fun color(id: Int): Color = when {
            score.notes[id].part == Part.VOICE -> colors.curve
            score.hands[id] == 1 -> colors.right
            else -> colors.left
        }
        // The lines between C and B, and the bars, help to find one's way.
        for (key in keyboard.keys) if (key % 12 == 0 || key % 12 == 5) {
            val x = (keyboard.place(key.toFloat()) * keyboard.whites - 0.5f) * white
            drawLine(colors.grid, Offset(x, 0f), Offset(x, floor), if (key % 12 == 0) 1.5.dp.toPx() else 0.8.dp.toPx())
        }
        if (!score.free) for ((i, bar) in score.bars.withIndex()) {
            val y = floor - (score.timing.clock.seconds(bar.start.toFloat()) - seconds) * scale
            if (y in 0f..floor) {
                drawLine(colors.grid, Offset(0f, y), Offset(size.width, y), 1.2.dp.toPx())
                painter.text(this, "${i + 1}", 6.dp.toPx(), y - 4.dp.toPx(), colors.label)
            }
        }
        val lit = sounding.at(seconds)
        clipRect(bottom = floor) {
            for (id in sounding.between(seconds, seconds + ahead)) {
                val note = score.notes[id]
                val width = white * if (Notes.isBlackKey(floor(note.pitch).toInt()) || note.pitch % 1 != 0f) 0.62f else 0.86f
                val x = keyboard.place(note.pitch) * size.width - width / 2
                val bottom = floor - (note.start - seconds) * scale
                val top = (floor - (note.end - seconds) * scale).coerceAtMost(bottom - 6.dp.toPx()) + 1.5.dp.toPx()
                val base = color(id).let { if (sound(id)) it else it.copy(alpha = 0.28f) }
                val round = CornerRadius(minOf(width / 3, 7.dp.toPx()))
                drawRoundRect(Brush.verticalGradient(listOf(base.copy(alpha = base.alpha * 0.75f), base), top, bottom), Offset(x, top), Size(width, bottom - top), round)
                if (id in lit) drawRoundRect(Color.White.copy(alpha = 0.35f), Offset(x, top), Size(width, bottom - top), round)
                if (names && white > 13.dp.toPx() && bottom - top > painter.lineHeight + 6.dp.toPx()) {
                    val written = score.written[id]
                    val name = "CDEFGAB"[written.letter] + when (written.alter) { 1f -> "♯"; -1f -> "♭"; 0.5f -> "+"; -0.5f -> "–"; else -> "" }
                    painter.text(this, name, x + width / 2, bottom - 5.dp.toPx(), Color(0xFF06211D), Paint.Align.CENTER, bold = true)
                }
            }
        }
        keys(keyboard, floor, keysHeight, white, lit.associateBy({ score.notes[it].pitch }) { color(it) }, colors, painter)
    }
}

private fun DrawScope.keys(keyboard: Keyboard, top: Float, height: Float, white: Float, lit: Map<Float, Color>, colors: SoundColors, painter: Painter) {
    fun light(key: Int) = lit.entries.firstOrNull { abs(it.key - key) < 0.6f }?.value
    val gap = 1.dp.toPx()
    for (key in keyboard.keys) if (!Notes.isBlackKey(key)) {
        val x = keyboard.place(key.toFloat()) * size.width - white / 2
        drawRoundRect(light(key) ?: Color(0xFFE9F1EF), Offset(x + gap / 2, top), Size(white - gap, height), CornerRadius(3.dp.toPx()))
        if (key % 12 == 0 && white > 11.dp.toPx()) painter.text(this, "C${key / 12 - 1}", x + white / 2, size.height - 6.dp.toPx(), Color(0xFF50625E), Paint.Align.CENTER)
    }
    for (key in keyboard.keys) if (Notes.isBlackKey(key)) {
        val width = white * 0.62f
        val x = keyboard.place(key.toFloat()) * size.width - width / 2
        drawRoundRect(colors.box, Offset(x - gap, top), Size(width + 2 * gap, height * 0.62f + gap), CornerRadius(3.dp.toPx()))
        drawRoundRect(light(key) ?: Color(0xFF1B2825), Offset(x, top), Size(width, height * 0.62f), CornerRadius(3.dp.toPx()))
    }
    drawLine(colors.needle, Offset(0f, top), Offset(size.width, top), 2.dp.toPx())
}

/**
 * Notes on two staves while they are being sung or played. There are no bars yet, so a note stands
 * where its moment is, and a line behind it shows how long it lasts.
 */
fun DrawScope.liveStaff(painter: ScorePainter, colors: SoundColors, notes: List<HeldNote>, from: Float, span: Float, needle: Float?, style: NoteStyle) {
    val unit = (size.height / 21f).coerceAtMost(11.dp.toPx())
    val top = size.height / 2 - 7.6f * unit
    val left = 5.2f * unit
    val line = colors.label.copy(alpha = 0.65f).toArgb()
    val ink = mutableListOf<Ink>()
    val width = size.width / unit
    for (staff in listOf(0f, 11.2f)) for (i in 0..4) ink += Ink.Line(0.6f, staff + i, width - 0.6f, staff + i, 0.1f)
    val key = Key(if (style.quarterTones) Mode.MAHUR else Mode.MAJOR, 0f)
    drawIntoCanvas { canvas ->
        val native = canvas.nativeCanvas
        native.save()
        native.translate(0f, top)
        painter.draw(native, ink, unit, line)
        painter.draw(native, listOf(Ink.Glyph(0xE050, 1.2f, 3f), Ink.Glyph(0xE062, 1.2f, 12.2f)), unit, colors.text.toArgb())
        native.clipRect(left, -top, size.width, size.height)
        val tuning = Notes.midi(440f, style.a4) - 69
        for (note in notes) {
            val x = (left + (note.start - from) / span * (size.width - left)) / unit
            val end = (left + (note.end - from) / span * (size.width - left)) / unit
            if (end < 0 || x > width + 2) continue
            val steps = if (style.quarterTones) 2 else 1
            val pitch = ((note.midi + tuning) * steps).roundToInt() / steps.toFloat()
            val written = key.write(pitch)
            val treble = pitch >= 59.5f
            val y = if (treble) 2 - (written.step - Clef.TREBLE.middle) * 0.5f else 13.2f - (written.step - Clef.BASS.middle) * 0.5f
            val sounds = needle != null && needle >= note.start && needle < note.end
            val color = (if (sounds) colors.needle else if (treble) colors.left else colors.right).toArgb()
            val signs = mutableListOf<Ink>()
            // Notes above, below and between the staves get short lines of their own.
            var l = -1
            while (l >= y) { signs += Ink.Line(x - 0.4f, l.toFloat(), x + 1.6f, l.toFloat(), 0.12f); l-- }
            if (treble) { l = 5; while (l <= y) { signs += Ink.Line(x - 0.4f, l.toFloat(), x + 1.6f, l.toFloat(), 0.12f); l++ } }
            if (!treble && y <= 10.2f) { l = 10; while (l >= y - 11.2f + 10 && l > 8) { signs += Ink.Line(x - 0.4f, l + 0.2f, x + 1.6f, l + 0.2f, 0.12f); l-- } }
            l = 16
            while (!treble && l + 0.2f <= y) { signs += Ink.Line(x - 0.4f, l + 0.2f, x + 1.6f, l + 0.2f, 0.12f); l++ }
            painter.draw(native, signs, unit, line)
            val glyphs = mutableListOf<Ink>(Ink.Glyph(0xE0A4, x, y))
            if (written.alter != 0f) glyphs += Ink.Glyph(when (written.alter) { 1f -> 0xE262; -1f -> 0xE260; -0.5f -> 0xE460; else -> 0xE461 }, x - 1.4f, y)
            if (end > x + 1.8f) glyphs += Ink.Line(x + 1.5f, y, end - 0.2f, y, 0.22f)
            val center = if (treble) 2f else 13.2f
            if (y >= center) glyphs += Ink.Line(x + 1.12f, y - 0.17f, x + 1.12f, y - 3.4f, 0.12f) else glyphs += Ink.Line(x + 0.06f, y + 0.17f, x + 0.06f, y + 3.4f, 0.12f)
            painter.draw(native, glyphs, unit, color)
        }
        native.restore()
    }
    if (needle != null) {
        val x = left + (needle - from) / span * (size.width - left)
        if (x >= left) drawLine(colors.needle, Offset(x, 0f), Offset(x, size.height), 2.dp.toPx())
    }
}

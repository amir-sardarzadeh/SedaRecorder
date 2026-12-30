package com.seda.recorder.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import com.seda.recorder.R
import com.seda.recorder.score.Engraver
import com.seda.recorder.score.Ink
import com.seda.recorder.score.Look
import com.seda.recorder.score.Row
import com.seda.recorder.score.Score
import java.io.ByteArrayOutputStream
import kotlin.math.min
import kotlin.math.roundToInt

/** Draws what the engraver made: on the screen, on the pages of a PDF, and into pictures. */
class ScorePainter(context: Context) {
    private val music: Typeface = context.resources.getFont(R.font.score)
    private val serif = mapOf(
        Look.PLAIN to Typeface.create(Typeface.SERIF, Typeface.NORMAL), Look.BOLD to Typeface.create(Typeface.SERIF, Typeface.BOLD), Look.ITALIC to Typeface.create(Typeface.SERIF, Typeface.ITALIC),
    )
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG)
    private val path = Path()
    private val signs = HashMap<Int, String>()

    /** [unit] is the size of a staff space. [lit] may give a note a colour of its own. */
    fun draw(canvas: Canvas, ink: List<Ink>, unit: Float, color: Int, lit: ((Int) -> Int?)? = null) {
        for (item in ink) when (item) {
            is Ink.Glyph -> {
                paint.style = Paint.Style.FILL
                paint.typeface = music
                paint.textAlign = Paint.Align.LEFT
                paint.textSize = 4 * unit * item.size
                paint.color = (if (item.note >= 0) lit?.invoke(item.note) else null) ?: color
                canvas.drawText(signs.getOrPut(item.code) { String(Character.toChars(item.code)) }, item.x * unit, item.y * unit, paint)
            }
            is Ink.Line -> {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = item.width * unit
                paint.color = (if (item.note >= 0) lit?.invoke(item.note) else null) ?: color
                canvas.drawLine(item.x1 * unit, item.y1 * unit, item.x2 * unit, item.y2 * unit, paint)
            }
            is Ink.Beam -> fill(canvas, color) {
                moveTo(item.x1 * unit, item.y1 * unit)
                lineTo(item.x2 * unit, item.y2 * unit)
                lineTo(item.x2 * unit, (item.y2 + item.thick) * unit)
                lineTo(item.x1 * unit, (item.y1 + item.thick) * unit)
                close()
            }
            is Ink.Tie -> fill(canvas, color) {
                val a = (item.x2 - item.x1) * 0.25f
                moveTo(item.x1 * unit, item.y * unit)
                cubicTo((item.x1 + a) * unit, (item.y + item.bend) * unit, (item.x2 - a) * unit, (item.y + item.bend) * unit, item.x2 * unit, item.y * unit)
                cubicTo((item.x2 - a) * unit, (item.y + item.bend * 1.28f) * unit, (item.x1 + a) * unit, (item.y + item.bend * 1.28f) * unit, item.x1 * unit, item.y * unit)
                close()
            }
            is Ink.Text -> text(canvas, item.text, item.x * unit, item.y * unit, item.size * unit, item.look, item.align, color)
        }
    }

    private fun fill(canvas: Canvas, color: Int, build: Path.() -> Unit) {
        paint.style = Paint.Style.FILL
        paint.color = color
        path.rewind()
        path.build()
        canvas.drawPath(path, paint)
    }

    fun text(canvas: Canvas, text: String, x: Float, y: Float, size: Float, look: Look, align: Float, color: Int) {
        paint.style = Paint.Style.FILL
        paint.typeface = serif[look]
        paint.textSize = size
        paint.color = color
        paint.textAlign = Paint.Align.LEFT
        canvas.drawText(text, x - align * paint.measureText(text), y, paint)
    }

    private fun quarter(canvas: Canvas, x: Float, y: Float, unit: Float, color: Int) = draw(canvas, listOf(Ink.Glyph(0xE1D5, x / unit, y / unit, 0.62f)), unit, color)

    /** The lines above the music: the title, the key and the tempo. Returns their height. */
    private fun heading(canvas: Canvas?, score: Score, left: Float, right: Float, top: Float, unit: Float, words: Words, color: Int): Float {
        if (canvas != null) {
            var size = 4.4f * unit
            paint.typeface = serif[Look.BOLD]
            paint.textSize = size
            // A long file name gets smaller letters.
            size *= min(1f, (right - left) / paint.measureText(score.title))
            text(canvas, score.title, (left + right) / 2, top + 4.2f * unit, size, Look.BOLD, 0.5f, color)
            text(canvas, score.key.name, (left + right) / 2, top + 7.6f * unit, 2.2f * unit, Look.ITALIC, 0.5f, color)
            if (score.free) text(canvas, words.free, left, top + 11f * unit, 2f * unit, Look.ITALIC, 0f, color)
            else {
                quarter(canvas, left, top + 11f * unit, unit, color)
                val dot = if (score.meter.compound) " ." else ""
                text(canvas, "$dot = ${score.bpm.roundToInt()}", left + 1.5f * unit, top + 11f * unit, 2f * unit, Look.BOLD, 0f, color)
            }
            text(canvas, words.by, right, top + 11f * unit, 1.7f * unit, Look.PLAIN, 1f, color)
        }
        return 13f * unit
    }

    /** What the pages say in the user's language. */
    class Words(val free: String, val by: String)

    /** Pages of A4 paper. */
    fun pdf(score: Score, words: Words): ByteArray {
        // One point is a 72nd of an inch. The staff is as high as in most printed music.
        val width = 595
        val height = 842
        val side = 40f
        val unit = if (score.staves.size > 2) 4.3f else 4.7f
        val rows = Engraver(score, (width - 2 * side) / unit).rows()
        val document = PdfDocument()
        val black = 0xFF000000.toInt()
        var number = 0
        var page: PdfDocument.Page? = null
        var y = 0f
        fun close() {
            val open = page ?: return
            text(open.canvas, "$number", width / 2f, height - 22f, 9f, Look.PLAIN, 0.5f, black)
            document.finishPage(open)
            page = null
        }
        // The rows of a page share what is left of its height, but not too generously.
        val pages = mutableListOf<MutableList<Row>>()
        var left = 0f
        for (row in rows) {
            val need = (row.height + LEAST) * unit
            if (pages.isEmpty() || need > left) {
                left = height - 2 * 42f - if (pages.isEmpty()) 13f * unit else 0f
                pages += mutableListOf<Row>()
            }
            pages.last() += row
            left -= need
        }
        for ((i, own) in pages.withIndex()) {
            number++
            val open = document.startPage(PdfDocument.PageInfo.Builder(width, height, number).create())
            page = open
            y = 42f
            if (i == 0) y += heading(open.canvas, score, side, width - side, y, unit, words, black)
            val spare = height - 42f - y - own.sumOf { (it.height * unit).toDouble() }.toFloat()
            val gap = (spare / own.size).coerceIn(LEAST * unit, 7 * unit)
            for (row in own) {
                open.canvas.save()
                open.canvas.translate(side, y)
                draw(open.canvas, row.ink, unit, black)
                open.canvas.restore()
                y += row.height * unit + gap
            }
            close()
        }
        return ByteArrayOutputStream().use { document.writeTo(it); document.close(); it.toByteArray() }
    }

    /** One long picture of the whole piece. */
    fun picture(score: Score, words: Words): ByteArray {
        val wide = 100f
        val rows = Engraver(score, wide - 8).rows()
        val total = 13 + 6 + rows.sumOf { it.height.toDouble() + 3 }.toFloat()
        // Very long pieces get a little less sharp instead of too big for the memory.
        val unit = min(15f, 30000f / total).coerceAtMost(kotlin.math.sqrt(60_000_000f / (wide * total)))
        val bitmap = Bitmap.createBitmap((wide * unit).toInt(), (total * unit).toInt(), Bitmap.Config.RGB_565)
        val canvas = Canvas(bitmap)
        canvas.drawColor(0xFFFFFFFF.toInt())
        val black = 0xFF000000.toInt()
        canvas.translate(4 * unit, 3 * unit)
        canvas.translate(0f, heading(canvas, score, 0f, (wide - 8) * unit, 0f, unit, words, black))
        for (row in rows) {
            draw(canvas, row.ink, unit, black)
            canvas.translate(0f, (row.height + 3) * unit)
        }
        return ByteArrayOutputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it); bitmap.recycle(); it.toByteArray() }
    }

    private companion object {
        /** Staff spaces between two rows. */
        const val LEAST = 2.2f
    }
}

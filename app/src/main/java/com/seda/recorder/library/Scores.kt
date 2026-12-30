package com.seda.recorder.library

import android.content.Context
import android.net.Uri
import android.util.Log
import com.seda.recorder.R
import com.seda.recorder.Work
import com.seda.recorder.app
import com.seda.recorder.files.SoundReceiver
import com.seda.recorder.files.decode
import com.seda.recorder.score.Beats
import com.seda.recorder.score.Detail
import com.seda.recorder.score.Ears
import com.seda.recorder.score.Heard
import com.seda.recorder.score.Kind
import com.seda.recorder.score.Layout
import com.seda.recorder.score.Listened
import com.seda.recorder.score.Meter
import com.seda.recorder.score.Mode
import com.seda.recorder.score.RhythmWish
import com.seda.recorder.score.Score
import com.seda.recorder.score.Separator
import com.seda.recorder.score.SoundSource
import com.seda.recorder.score.Stage
import com.seda.recorder.score.Stereo
import com.seda.recorder.score.Style
import com.seda.recorder.score.Wish
import com.seda.recorder.score.makeScore
import com.seda.recorder.sound.Resampler
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Everything a sheet is made from: what was heard, and what the user decided about it. */
data class Draft(val listened: Listened, val wish: Wish = Wish())

/** A sheet that is open. [score] is null if there is none for this recording. */
class SheetState(val draft: Draft?, val score: Score?, val canUndo: Boolean = false)

/** Listens to recordings, writes their notes down, and keeps the sheets. */
class Scores(private val context: Context) {
    private val folder = File(context.filesDir, "scores").apply { mkdirs() }
    private val open = MutableStateFlow<Map<Long, SheetState>>(emptyMap())
    private val before = mutableMapOf<Long, List<Draft>>()
    private val lock = Mutex()

    /** What the ears are doing right now, by recording. */
    val stages = MutableStateFlow<Map<Long, Stage>>(emptyMap())

    /** The sheet of a recording, or null until it is known whether there is one. */
    fun of(id: Long) = open.map { it[id] }
    fun now(id: Long): SheetState? = open.value[id]

    private fun file(id: Long) = File(folder, "$id.json")

    /** File names often have lines where a title has spaces. */
    private fun title(name: String) = name.replace('_', ' ').trim()

    suspend fun load(id: Long, name: String) = lock.withLock {
        val title = title(name)
        val known = open.value[id]
        if (known != null && (known.score == null || known.score.title == title)) return@withLock
        withContext(Dispatchers.Default) {
            val draft = known?.draft ?: read(id)
            show(id, draft, title)
        }
    }

    private fun show(id: Long, draft: Draft?, title: String) {
        val score = draft?.let { makeScore(title, it.listened, it.wish) }
        open.update { it + (id to SheetState(draft, score, !before[id].isNullOrEmpty())) }
    }

    /** Listens to a recording, or to the part between two moments, and writes the notes. */
    fun write(recording: Recording, kind: Kind, from: Float = 0f, to: Float = Float.MAX_VALUE) {
        Work.start(context, key(recording.id), context.getString(R.string.writing_sheet, recording.name)) { report ->
            withContext(Dispatchers.Default) {
                val file = File(context.cacheDir, "listen-${recording.id}.pcm")
                try {
                    val end = minOf(to, from + LONGEST)
                    stages.update { it + (recording.id to Stage.LISTENING) }
                    val sound = PhoneSound(file, context, recording.uri, from, end)
                    val job = coroutineContext
                    val listened = sound.use {
                        Ears(PhoneNetworks(context)).listen(it, kind) { stage, part ->
                            job.ensureActive()
                            stages.update { all -> if (all[recording.id] == stage) all else all + (recording.id to stage) }
                            report(part)
                        }
                    }
                    // Times count from the beginning of the recording, whichever part was listened to.
                    val moved = Listened(
                        listened.kind, listened.notes.map { it.copy(start = it.start + from, end = it.end + from) },
                        listened.beats.let { b -> Beats(FloatArray(b.times.size) { b.times[it] + from }, b.bars, b.sure) },
                    )
                    lock.withLock {
                        val old = open.value[recording.id]?.draft
                        val wish = old?.wish?.copy(rhythm = RhythmWish(detail = old.wish.rhythm.detail), mode = null, tonic = null) ?: Wish()
                        val draft = Draft(moved, wish)
                        before.remove(recording.id)
                        save(recording.id, draft)
                        show(recording.id, draft, title(recording.name))
                    }
                } catch (e: OutOfMemoryError) {
                    // Better no sheet than an app that closes.
                    throw IOException("Not enough memory for ${recording.name}", e)
                } finally {
                    file.delete()
                    stages.update { it - recording.id }
                }
            }
        }
    }

    /** Changes the notes or the wishes. The sheet is written anew right away. */
    suspend fun change(id: Long, remember: Boolean = true, edit: (Draft) -> Draft) = lock.withLock {
        val state = open.value[id] ?: return@withLock
        val old = state.draft ?: return@withLock
        withContext(Dispatchers.Default) {
            val draft = edit(old)
            if (draft == old) return@withContext
            if (remember) before[id] = (before[id].orEmpty() + old).takeLast(60)
            show(id, draft, state.score!!.title)
            save(id, draft)
        }
    }

    suspend fun undo(id: Long) = lock.withLock {
        val last = before[id]?.lastOrNull() ?: return@withLock
        before[id] = before[id]!!.dropLast(1)
        withContext(Dispatchers.Default) {
            show(id, last, open.value[id]!!.score!!.title)
            save(id, last)
        }
    }

    fun delete(id: Long) {
        file(id).delete()
        before.remove(id)
        open.update { it - id }
    }

    private fun save(id: Long, draft: Draft) {
        val notes = JSONArray()
        for (n in draft.listened.notes) notes.put(
            JSONArray().put(round(n.start)).put(round(n.end)).put(round(n.pitch)).put(round(n.force)).put(n.part.name).put(if (n.tremble) 1 else 0).put(n.hand ?: -1).put(if (n.fixed) 1 else 0),
        )
        val beats = draft.listened.beats
        val w = draft.wish
        val r = w.rhythm
        val json = JSONObject().put("version", 1).put("kind", draft.listened.kind.name).put("notes", notes).put("sure", round(beats.sure))
            .put("beats", JSONArray(beats.times.map(::round))).put("bars", JSONArray(beats.bars.map(::round)))
            .put("style", w.style.name).put("mode", w.mode?.name).put("tonic", w.tonic?.let(::round)).put("move", w.move).put("layout", w.layout.name).put("chords", w.chords)
            .put("meter", r.meter?.beats).put("compound", r.meter?.compound).put("free", r.free).put("speed", round(r.speed)).put("shift", r.shift).put("detail", r.detail.name)
        // First beside the old one, so that a sheet is never half written.
        val part = File(folder, "$id.part")
        part.writeText(json.toString())
        part.renameTo(file(id))
    }

    private fun read(id: Long): Draft? {
        val file = file(id)
        if (!file.exists()) return null
        return try {
            val j = JSONObject(file.readText())
            fun floats(name: String) = j.getJSONArray(name).let { a -> FloatArray(a.length()) { a.getDouble(it).toFloat() } }
            val list = j.getJSONArray("notes")
            val notes = List(list.length()) { i ->
                val n = list.getJSONArray(i)
                Heard(
                    n.getDouble(0).toFloat(), n.getDouble(1).toFloat(), n.getDouble(2).toFloat(), n.getDouble(3).toFloat(),
                    com.seda.recorder.score.Part.valueOf(n.getString(4)), n.getInt(5) == 1, n.getInt(6).takeIf { it >= 0 }, n.optInt(7) == 1,
                )
            }
            val rhythm = RhythmWish(
                if (j.has("meter")) Meter(j.getInt("meter"), j.getBoolean("compound")) else null, if (j.has("free")) j.getBoolean("free") else null,
                j.optDouble("speed", 1.0).toFloat(), j.optInt("shift"), Detail.valueOf(j.optString("detail", "NORMAL")),
            )
            Draft(
                Listened(Kind.valueOf(j.getString("kind")), notes, Beats(floats("beats"), floats("bars"), j.getDouble("sure").toFloat())),
                Wish(
                    rhythm, Style.valueOf(j.optString("style", "AUTO")), if (j.has("mode")) Mode.valueOf(j.getString("mode")) else null,
                    if (j.has("tonic")) j.getDouble("tonic").toFloat() else null, j.optInt("move"), Layout.valueOf(j.optString("layout", "AUTO")), j.optBoolean("chords", true),
                ),
            )
        } catch (e: JSONException) {
            Log.w("Scores", "Cannot read the sheet", e)
            null
        } catch (e: IllegalArgumentException) {
            Log.w("Scores", "Cannot read the sheet", e)
            null
        }
    }

    private fun round(x: Float) = Math.round(x * 1000.0) / 1000.0

    companion object {
        /** More than this many seconds don't fit into the memory of a phone. */
        const val LONGEST = 15 * 60f

        fun key(id: Long) = "score-$id"
    }
}

/** A recording as the ears need it: two channels at 44100 samples a second. It waits in a file, because it is too long for the memory. */
private class PhoneSound private constructor(private val file: RandomAccessFile) : SoundSource, AutoCloseable {
    override val size = (file.length() / 4).toInt()

    override fun read(from: Int, count: Int): Stereo {
        val bytes = ByteArray(count * 4)
        file.seek(from * 4L)
        file.readFully(bytes)
        val shorts = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return Stereo(FloatArray(count) { shorts[2 * it] / 32768f }, FloatArray(count) { shorts[2 * it + 1] / 32768f })
    }

    override fun close() = file.close()

    companion object {
        suspend operator fun invoke(file: File, context: Context, uri: Uri, from: Float, to: Float): PhoneSound {
            BufferedOutputStream(file.outputStream(), 1 shl 16).use { out ->
                var resamplers = emptyList<Resampler>()
                decode(context, uri, object : SoundReceiver {
                    override fun start(sampleRate: Int, channels: Int, seconds: Float) {
                        resamplers = List(channels) { Resampler(sampleRate, Separator.RATE) }
                    }

                    override suspend fun accept(samples: FloatArray, frames: Int) {
                        val sides = resamplers.size
                        val parts = resamplers.mapIndexed { c, r -> r.process(FloatArray(frames) { samples[it * sides + c] }, frames) }
                        val count = resamplers.minOf { it.count }
                        val bytes = ByteBuffer.allocate(count * 4).order(ByteOrder.LITTLE_ENDIAN)
                        for (i in 0 until count) for (c in 0..1) bytes.putShort((parts[minOf(c, sides - 1)][i] * 32767).toInt().coerceIn(-32768, 32767).toShort())
                        out.write(bytes.array())
                    }
                }, from, to)
            }
            if (file.length() < 4L * Separator.RATE / 2) throw IOException("Too short to write down")
            return PhoneSound(RandomAccessFile(file, "r"))
        }
    }
}

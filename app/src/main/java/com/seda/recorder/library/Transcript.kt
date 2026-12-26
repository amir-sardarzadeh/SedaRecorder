package com.seda.recorder.library

import android.content.Context
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** A piece of speech with its time in seconds. */
data class Line(val start: Float, val end: Float, val text: String)

/** [smoothed] is the version that GPT has repaired. It has no times, because sentences may have changed. */
data class Transcript(val language: String, val lines: List<Line>, val smoothed: String? = null) {
    val text get() = lines.joinToString("\n") { it.text }

    /** The subtitle format that video players and editors understand. */
    fun toSrt(): String = lines.withIndex().joinToString("\n") { (index, line) ->
        "${index + 1}\n${srtTime(line.start)} --> ${srtTime(line.end)}\n${line.text}\n"
    }

    private fun srtTime(seconds: Float): String {
        val ms = (seconds * 1000).toLong()
        return "%02d:%02d:%02d,%03d".format(java.util.Locale.ROOT, ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)
    }
}

class TranscriptStore(context: Context) {
    private val folder = File(context.filesDir, "transcripts").apply { mkdirs() }

    fun load(id: Long): Transcript? {
        val file = File(folder, "$id.json")
        if (!file.exists()) return null
        return try {
            val json = JSONObject(file.readText())
            val lines = json.getJSONArray("lines")
            Transcript(
                json.getString("language"),
                List(lines.length()) {
                    val line = lines.getJSONObject(it)
                    Line(line.getDouble("start").toFloat(), line.getDouble("end").toFloat(), line.getString("text"))
                },
                json.optString("smoothed").ifEmpty { null },
            )
        } catch (e: JSONException) {
            null
        }
    }

    fun save(id: Long, transcript: Transcript) {
        val lines = JSONArray()
        transcript.lines.forEach {
            lines.put(JSONObject().put("start", it.start.toDouble()).put("end", it.end.toDouble()).put("text", it.text))
        }
        val unfinished = File(folder, "$id.part")
        unfinished.writeText(JSONObject().put("language", transcript.language).put("lines", lines).put("smoothed", transcript.smoothed).toString())
        unfinished.renameTo(File(folder, "$id.json"))
        changes.value++
    }

    fun delete(id: Long) {
        File(folder, "$id.json").delete()
        changes.value++
    }

    companion object {
        /** Goes up whenever any transcript changes, so that open screens can look again. */
        val changes = MutableStateFlow(0)
    }
}

package com.seda.recorder.library

import android.content.Context
import java.io.File
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** What the app remembers about a recording besides the file itself. */
data class Details(
    val seconds: Float = 0f,
    val markers: List<Float> = emptyList(),
    val quality: String = "",
    val favorite: Boolean = false,
    val call: Boolean = false,
)

class DetailStore(context: Context) {
    private val folder = File(context.filesDir, "details").apply { mkdirs() }

    @Synchronized
    fun load(id: Long): Details {
        val file = File(folder, "$id.json")
        if (!file.exists()) return Details()
        return try {
            val json = JSONObject(file.readText())
            val markers = json.getJSONArray("markers")
            Details(
                json.getDouble("seconds").toFloat(), List(markers.length()) { markers.getDouble(it).toFloat() },
                json.optString("quality"), json.optBoolean("favorite"), json.optBoolean("call"),
            )
        } catch (e: JSONException) {
            Details()
        }
    }

    @Synchronized
    fun save(id: Long, details: Details) {
        val json = JSONObject().put("seconds", details.seconds.toDouble()).put("quality", details.quality)
            .put("favorite", details.favorite).put("call", details.call).put("markers", JSONArray(details.markers.map { it.toDouble() }))
        File(folder, "$id.json").writeText(json.toString())
    }

    @Synchronized
    fun delete(id: Long) {
        File(folder, "$id.json").delete()
    }
}

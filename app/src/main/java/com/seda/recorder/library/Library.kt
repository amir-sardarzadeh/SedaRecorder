package com.seda.recorder.library

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import com.seda.recorder.R
import com.seda.recorder.app
import com.seda.recorder.files.FileType
import com.seda.recorder.files.Shelf
import com.seda.recorder.files.Storage
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class Recording(
    val id: Long,
    val name: String,
    val extension: String,
    val mimeType: String,
    val seconds: Float,
    val bytes: Long,
    /** Milliseconds since 1970. */
    val made: Long,
    /** False for files from an earlier installation. Android asks the user before the app may change those. */
    val own: Boolean,
    val details: Details,
) {
    val uri: Uri get() = ContentUris.withAppendedId(Shelf.of(mimeType).collection, id)
    val video get() = Shelf.of(mimeType) == Shelf.VIDEO
}

/** The recordings on this phone. They are ordinary files in the folders of [Shelf]. */
class Library(private val context: Context) {
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val work = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + work)
    private val resolver: ContentResolver get() = context.contentResolver
    val details = DetailStore(context)

    private val all = MutableStateFlow<List<Recording>?>(null)
    private val thrownAway = MutableStateFlow<List<Recording>>(emptyList())

    /** Newest first, or null while they are being looked up for the first time. */
    val recordings: StateFlow<List<Recording>?> = all
    val trash: StateFlow<List<Recording>> = thrownAway

    fun refresh() {
        scope.launch { load() }
    }

    /** Like [refresh], but waits until [recordings] is up to date. */
    suspend fun reload() = change { }

    fun find(id: Long) = all.value?.firstOrNull { it.id == id }

    /** Returns false if another recording already has that name. */
    suspend fun rename(recording: Recording, name: String): Boolean = change { Storage.rename(context, recording.uri, name) }

    suspend fun changeDetails(id: Long, edit: (Details) -> Details) = change { details.save(id, edit(details.load(id))) }

    suspend fun moveToTrash(recordings: List<Recording>) = change {
        if (CAN_UNDO) setTrashed(recordings, true) else recordings.forEach(::deleteNow)
    }

    suspend fun restore(recordings: List<Recording>) = change { setTrashed(recordings, false) }

    suspend fun deleteForever(recordings: List<Recording>) = change { recordings.forEach(::deleteNow) }

    /** Copies a sound file or a video from another app into the library, and returns its id. */
    suspend fun import(source: Uri): Long = change {
        val shown = resolver.query(source, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "Sound"
        val mimeType = resolver.getType(source)?.takeIf { it.startsWith("audio/") || it.startsWith("video/") }
            ?: FileType.entries.firstOrNull { shown.endsWith(".${it.extension}", ignoreCase = true) }?.mimeType
            ?: throw IOException("Not a sound file: $shown")
        val target = Storage.create(context, Shelf.of(mimeType), shown, mimeType)
        try {
            val input = resolver.openInputStream(source) ?: throw IOException("Cannot open $shown")
            input.use { from -> resolver.openOutputStream(target)!!.use { from.copyTo(it) } }
            Storage.publish(context, target)
        } catch (e: Exception) {
            resolver.delete(target, null, null)
            throw e
        }
    }

    private suspend fun <T> change(action: suspend () -> T): T = withContext(work) { action().also { load() } }

    private fun setTrashed(recordings: List<Recording>, trashed: Boolean) {
        if (!CAN_UNDO) return
        val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_TRASHED, if (trashed) 1 else 0) }
        recordings.forEach { resolver.update(it.uri, values, null, null) }
    }

    private fun deleteNow(recording: Recording) {
        resolver.delete(recording.uri, null, null)
        details.delete(recording.id)
        TranscriptStore(context).delete(recording.id)
        SoundMaps(context).file(recording.id).delete()
        context.app.scores.delete(recording.id)
    }

    private fun load() {
        try {
            all.value = query(false)
            thrownAway.value = if (CAN_UNDO) query(true) else emptyList()
        } catch (e: RuntimeException) {
            Log.e("Library", "Cannot list the recordings", e)
            if (all.value == null) all.value = emptyList()
        }
    }

    private fun query(trashed: Boolean): List<Recording> =
        Shelf.entries.flatMap { query(it, trashed) }.sortedWith(compareByDescending<Recording> { it.made }.thenByDescending { it.id })

    private fun query(shelf: Shelf, trashed: Boolean): List<Recording> {
        val columns = arrayOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.DURATION, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
        )
        val arguments = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf("${shelf.folder}/%"))
            putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "${MediaStore.MediaColumns.DATE_ADDED} DESC, ${MediaStore.MediaColumns._ID} DESC")
            if (trashed && CAN_UNDO) putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY)
        }
        // After the app was installed again, only the name still tells which ones were calls.
        val call = context.getString(R.string.call_name, "")
        return resolver.query(shelf.collection, columns, arguments, null)?.use { c ->
            buildList {
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val file = c.getString(1).orEmpty()
                    val more = details.load(id).let { if (file.startsWith(call)) it.copy(call = true) else it }
                    add(
                        Recording(
                            id, file.substringBeforeLast('.'), file.substringAfterLast('.', "").lowercase(), c.getString(2) ?: if (shelf == Shelf.VIDEO) "video/*" else "audio/*",
                            if (more.seconds > 0) more.seconds else c.getLong(3) / 1000f,
                            c.getLong(4), c.getLong(5) * 1000, c.getString(6) == context.packageName, more,
                        ),
                    )
                }
            }
        }.orEmpty()
    }

    companion object {
        /** Before Android 11 there is no recycle bin for sound files. */
        val CAN_UNDO = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
    }
}

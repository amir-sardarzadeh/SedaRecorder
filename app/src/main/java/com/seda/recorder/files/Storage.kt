package com.seda.recorder.files

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import java.io.Closeable
import java.io.FileOutputStream
import java.io.IOException

/** The phone's shared folders. Android wants sound and video in different ones. */
enum class Shelf(val folder: String) {
    /** Phones with Android 12 and later have a folder made for recordings. */
    SOUND((if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) "Recordings" else "Music") + "/Seda"),
    VIDEO("Movies/Seda");

    val collection: Uri
        get() = if (this == SOUND) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }

    companion object {
        fun of(uri: Uri) = if ("/video/" in uri.toString()) VIDEO else SOUND
        fun of(mimeType: String) = if (mimeType.startsWith("video/")) VIDEO else SOUND
    }
}

/** A recording being written. Other apps only see it after [finish]. */
interface RecordingFile : Closeable {
    val uri: Uri
    val bytes: Long

    fun write(samples: FloatArray, frames: Int)

    /** Makes sure that everything so far survives if the app is killed. */
    fun checkpoint()

    /** Between a pause and what comes next, nothing is written. */
    fun pause() {}

    /** Returns the id of the finished recording. */
    fun finish(name: String): Long

    /** After writing has failed: saves what there is. Returns null if that is nothing. */
    fun rescue(): Long?

    fun discard()
}

object Storage {
    fun create(context: Context, shelf: Shelf, fileName: String, mimeType: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, shelf.folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        return context.contentResolver.insert(shelf.collection, values) ?: throw IOException("Cannot create $fileName")
    }

    /** Opens for writing, and also for going back to correct something. */
    fun open(context: Context, uri: Uri): FileOutputStream {
        val descriptor = context.contentResolver.openFileDescriptor(uri, "rw") ?: throw IOException("Cannot open $uri")
        return ParcelFileDescriptor.AutoCloseOutputStream(descriptor)
    }

    fun size(context: Context, uri: Uri): Long = context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: 0

    /** Makes a file visible, and returns its id. */
    fun publish(context: Context, uri: Uri, name: String? = null): Long {
        if (name != null) rename(context, uri, name)
        context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return ContentUris.parseId(uri)
    }

    fun delete(context: Context, uri: Uri) {
        context.contentResolver.delete(uri, null, null)
    }

    /** Returns false if the name is taken. */
    fun rename(context: Context, uri: Uri, name: String): Boolean {
        val shelf = Shelf.of(uri)
        val resolver = context.contentResolver
        val old = resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: return false
        val new = "${safeName(name)}.${old.substringAfterLast('.')}"
        if (new == old) return true
        val taken = resolver.query(
            shelf.collection, arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} = ? COLLATE NOCASE AND ${MediaStore.MediaColumns._ID} != ?",
            arrayOf("${shelf.folder}%", new, ContentUris.parseId(uri).toString()), null,
        )?.use { it.count > 0 } ?: false
        if (taken) return false
        return resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, new) }, null, null) > 0
    }
}

internal fun safeName(name: String): String =
    name.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "_")
        .trim { it.isWhitespace() || it == '.' }
        .take(100)
        .ifEmpty { "Recording" }

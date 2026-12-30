package com.seda.recorder.ui

import android.content.ClipData
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.seda.recorder.MainActivity
import com.seda.recorder.files.safeName
import java.io.File
import java.io.IOException

/** Hands a small file, such as a transcript, to another app. */
fun shareText(context: Context, name: String, mimeType: String, bytes: ByteArray) {
    val folder = File(context.cacheDir, "shared").apply { mkdirs() }
    val file = File(folder, safeName(name)).apply { writeBytes(bytes) }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val intent = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uri).setType(mimeType).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    intent.clipData = ClipData.newRawUri(null, uri)
    chooseApp(context, intent)
}

/** Shows the list of apps that can take what is shared, without this one. */
fun chooseApp(context: Context, intent: Intent) {
    val self = arrayOf(ComponentName(context, MainActivity::class.java))
    context.startActivity(Intent.createChooser(intent, null).putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, self))
}

/** Puts a small file into the Downloads folder, where every other app finds it. */
fun saveToDownloads(context: Context, name: String, mimeType: String, bytes: ByteArray) {
    val values = ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, safeName(name))
        put(MediaStore.Downloads.MIME_TYPE, mimeType)
    }
    val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IOException("Cannot save $name")
    context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: throw IOException("Cannot save $name")
}

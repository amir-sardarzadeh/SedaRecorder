package com.seda.recorder.files

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.File
import java.io.FileOutputStream

/**
 * A sound recording being written. It goes straight to the phone's shared storage. If the app is
 * killed before [finish], [recover] saves what was written.
 */
class SoundFile private constructor(
    private val context: Context,
    override val uri: Uri,
    private val format: FileFormat,
    /** Where AAC waits until it can be turned into an M4A file. */
    private val waiting: File?,
) : RecordingFile {
    private val stream: FileOutputStream = waiting?.outputStream() ?: Storage.open(context, uri)
    private val out = Output(stream.channel)
    private val sink: Sink = try {
        when (format.type) {
            FileType.WAV -> WavSink(out, format.sampleRate, format.channels, format.bits)
            FileType.FLAC -> FlacSink(out, format.sampleRate, format.channels, format.bits)
            FileType.MP3 -> Mp3Sink(out, format.sampleRate, format.channels, format.kbps)
            FileType.OGG -> OpusSink(out, format.sampleRate, format.channels, format.kbps)
            FileType.M4A -> AacSink(out, format.sampleRate, format.channels, format.kbps)
        }
    } catch (e: Exception) {
        stream.close()
        throw e
    }

    override val bytes get() = out.size

    override fun write(samples: FloatArray, frames: Int) = sink.write(samples, frames)

    override fun checkpoint() = sink.checkpoint()

    override fun finish(name: String): Long {
        sink.finish()
        close()
        return complete(context, uri, waiting, name)
    }

    override fun rescue(): Long? {
        for (step in listOf(sink::checkpoint, ::close)) {
            try {
                step()
            } catch (e: Exception) {
                Log.w("SoundFile", "The end of the recording is lost", e)
            }
        }
        return recover(context, uri)
    }

    override fun discard() {
        close()
        discard(context, uri, waiting)
    }

    override fun close() {
        sink.close()
        stream.close()
    }

    companion object {
        fun create(context: Context, name: String, format: FileFormat): SoundFile {
            val uri = Storage.create(context, Shelf.SOUND, "${safeName(name)}.${format.type.extension}", format.type.mimeType)
            val waiting = if (format.type == FileType.M4A) waitingFile(context, uri) else null
            try {
                return SoundFile(context, uri, format, waiting)
            } catch (e: Exception) {
                discard(context, uri, waiting)
                throw e
            }
        }

        /** Saves a recording that was cut off by a crash, an empty battery or the phone closing the app. */
        fun recover(context: Context, uri: Uri): Long? {
            val waiting = waitingFile(context, uri).takeIf { it.exists() }
            val size = waiting?.length() ?: Storage.size(context, uri)
            if (size < 2000) {
                discard(context, uri, waiting)
                return null
            }
            return complete(context, uri, waiting, null)
        }

        private fun complete(context: Context, uri: Uri, waiting: File?, name: String?): Long {
            if (waiting != null) {
                context.contentResolver.openFileDescriptor(uri, "rw")!!.use { aacToM4a(waiting, it.fileDescriptor) }
                waiting.delete()
            }
            return Storage.publish(context, uri, name)
        }

        private fun discard(context: Context, uri: Uri, waiting: File?) {
            waiting?.delete()
            Storage.delete(context, uri)
        }

        private fun waitingFile(context: Context, uri: Uri) = File(context.filesDir, "waiting-${ContentUris.parseId(uri)}.aac")
    }
}

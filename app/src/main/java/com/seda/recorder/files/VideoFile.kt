package com.seda.recorder.files

import android.content.ContentUris
import android.content.Context
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import java.io.File

/**
 * A video being recorded. This writes its sound; the pictures come from outside into [mp4]. If the
 * app is killed before [finish], [recover] saves what was written.
 */
class VideoFile private constructor(private val context: Context, override val uri: Uri, format: FileFormat) : RecordingFile {
    private val stream = Storage.open(context, uri)
    private val out = Output(stream.channel)
    val mp4 = Mp4Writer(out, notes(context, uri))
    private var described = false
    private val sound = try {
        CodecEncoder(MediaFormat.MIMETYPE_AUDIO_AAC, format.sampleRate, format.channels, format.kbps, { config ->
            if (!described) mp4.startSound(format.sampleRate, format.channels, config)
            described = true
        }, mp4::sound)
    } catch (e: Exception) {
        stream.close()
        throw e
    }

    override val bytes get() = out.size

    override fun write(samples: FloatArray, frames: Int) = sound.write(samples, frames)

    override fun checkpoint() = mp4.checkpoint()

    override fun finish(name: String): Long {
        sound.finish()
        mp4.checkpoint()
        mp4.finish()
        close()
        notes(context, uri).delete()
        return Storage.publish(context, uri, name)
    }

    override fun rescue(): Long? {
        for (step in listOf(mp4::checkpoint, ::close)) {
            try {
                step()
            } catch (e: Exception) {
                Log.w("VideoFile", "The end of the recording is lost", e)
            }
        }
        return recover(context, uri)
    }

    override fun discard() {
        close()
        discard(context, uri)
    }

    override fun close() {
        sound.close()
        try {
            mp4.close()
        } finally {
            stream.close()
        }
    }

    companion object {
        const val EXTENSION = "mp4"
        const val MIME_TYPE = "video/mp4"

        /** How much later AAC sound comes out than it went in, in samples. */
        const val SOUND_DELAY = 2048

        fun create(context: Context, name: String, format: FileFormat): VideoFile {
            val uri = Storage.create(context, Shelf.VIDEO, "${safeName(name)}.$EXTENSION", MIME_TYPE)
            try {
                return VideoFile(context, uri, format)
            } catch (e: Exception) {
                discard(context, uri)
                throw e
            }
        }

        fun recover(context: Context, uri: Uri): Long? {
            val notes = notes(context, uri)
            if (notes.exists()) {
                val seconds = Storage.open(context, uri).use { Mp4Writer.repair(it.channel, notes) }
                if (seconds == 0f) {
                    discard(context, uri)
                    return null
                }
            } else if (Storage.size(context, uri) == 0L) {
                discard(context, uri)
                return null
            }
            val id = Storage.publish(context, uri)
            notes.delete()
            return id
        }

        private fun discard(context: Context, uri: Uri) {
            notes(context, uri).delete()
            Storage.delete(context, uri)
        }

        private fun notes(context: Context, uri: Uri) = File(context.filesDir, "video-${ContentUris.parseId(uri)}.notes")
    }
}

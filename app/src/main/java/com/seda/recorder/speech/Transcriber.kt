package com.seda.recorder.speech

import android.content.Context
import com.seda.recorder.app
import com.seda.recorder.files.SoundReceiver
import com.seda.recorder.files.decode
import com.seda.recorder.library.Line
import com.seda.recorder.library.Recording
import com.seda.recorder.library.Transcript
import com.seda.recorder.library.TranscriptStore
import com.seda.recorder.sound.Resampler
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Only one at a time: a recognizer takes a few hundred megabytes of memory. */
internal val recognizerInUse = Mutex()

class Transcriber(private val context: Context) {
    private val store = TranscriptStore(context)
    private val keys = Keys(context)

    /** Makes and saves a transcript. What is there is saved every few lines, so little is lost if the app is stopped. */
    suspend fun transcribe(recording: Recording, language: Language, engine: Engine, smooth: Boolean, onProgress: (Float) -> Unit) {
        withContext(Dispatchers.Default) {
            val share = if (smooth) 0.7f else 1f
            val transcript = try {
                if (engine == Engine.PHONE) onPhone(recording, language) { onProgress(it * share) } else online(recording, language, engine) { onProgress(it * share) }
            } catch (e: IOException) {
                throw SpeechException(SpeechError.UNREADABLE, e)
            }
            if (transcript.lines.isEmpty()) throw SpeechException(SpeechError.NO_SPEECH)
            // Saved before smoothing: it is already there, and shows what was really heard.
            store.save(recording.id, transcript)
            if (smooth) smooth(recording.id, transcript, language) { onProgress(share + it * (1 - share)) }
        }
    }

    /** Has GPT repair a finished transcript. */
    suspend fun smooth(id: Long, transcript: Transcript, language: Language, onProgress: (Float) -> Unit) {
        val key = keys.openAiKey ?: throw SpeechException(SpeechError.NO_KEY, detail = OnlineService.OPENAI.label)
        val text = TextSmoother(key, keys.smoothingModel, language).smooth(transcript.text, onProgress)
        store.save(id, transcript.copy(smoothed = text))
    }

    private suspend fun onPhone(recording: Recording, language: Language, onProgress: (Float) -> Unit): Transcript = recognizerInUse.withLock {
        val models = context.app.models
        if (language.model !in models.ready.value) throw SpeechException(SpeechError.NO_MODEL)
        val lines = mutableListOf<Line>()
        PhoneSpeech(context, language.model, models.folder(language.model)) { lines += it }.use { speech ->
            listen(recording, onProgress, speech::accept)
            speech.finish()
        }
        Transcript(language.name, lines)
    }

    private suspend fun online(recording: Recording, language: Language, engine: Engine, onProgress: (Float) -> Unit): Transcript {
        val speech = if (engine == Engine.OPENAI) {
            OpenAiSpeech(keys.openAiKey ?: throw SpeechException(SpeechError.NO_KEY, detail = OnlineService.OPENAI.label), language)
        } else {
            GoogleSpeech(keys.googleKey?.let(GoogleAccount::parse) ?: throw SpeechException(SpeechError.NO_KEY, detail = OnlineService.GOOGLE.label), language)
        }
        val folder = File(context.cacheDir, "upload-${recording.id}")
        try {
            folder.deleteRecursively()
            folder.mkdirs()
            // Google refuses more than a minute at once. Short pieces also give more exact times.
            val pieces = OnlineChunks(folder, 50)
            listen(recording, { onProgress(it * 0.2f) }, pieces::accept)
            pieces.finish()
            val texts = inParallel(pieces.chunks, { onProgress(0.2f + it * 0.8f) }) { speech.transcribe(it.file).trim() }
            return Transcript(language.name, pieces.chunks.zip(texts) { chunk, text -> Line(chunk.start, chunk.end, text) }.filter { it.text.isNotEmpty() })
        } finally {
            folder.deleteRecursively()
        }
    }

    /** Plays a recording as 16 kHz mono into [accept]. */
    private suspend fun listen(recording: Recording, onProgress: (Float) -> Unit, accept: (FloatArray, Int) -> Unit) {
        decode(context, recording.uri, object : SoundReceiver {
            lateinit var mono: Mono
            var rate = 1
            var frames = 0L

            override fun start(sampleRate: Int, channels: Int, seconds: Float) {
                rate = sampleRate
                mono = Mono(sampleRate, channels, accept)
            }

            override suspend fun accept(samples: FloatArray, frames: Int) {
                mono.accept(samples, frames)
                this.frames += frames
                if (recording.seconds > 0) onProgress((this.frames.toFloat() / rate / recording.seconds).coerceAtMost(1f))
            }
        })
    }
}

/** Mixes to one channel at 16 kHz, which is what speech recognition listens at. */
internal class Mono(sampleRate: Int, private val channels: Int, private val onConverted: (FloatArray, Int) -> Unit) {
    private val resampler = Resampler(sampleRate, PhoneSpeech.RATE)
    private var mono = FloatArray(0)

    fun accept(samples: FloatArray, frames: Int) {
        if (mono.size < frames) mono = FloatArray(frames)
        for (i in 0 until frames) {
            var sum = 0f
            for (c in 0 until channels) sum += samples[i * channels + c]
            mono[i] = sum / channels
        }
        val out = resampler.process(mono, frames)
        onConverted(out, resampler.count)
    }
}

/** A message for the user about anything that can go wrong here. */
fun describe(context: Context, error: Throwable): String {
    if (error is CancellationException) return ""
    val speech = error as? SpeechException ?: SpeechException(SpeechError.UNKNOWN, error)
    return context.getString(speech.error.text, speech.detail.orEmpty())
}

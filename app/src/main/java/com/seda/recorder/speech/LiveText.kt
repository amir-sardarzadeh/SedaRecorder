package com.seda.recorder.speech

import android.content.Context
import android.util.Log
import com.seda.recorder.app
import com.seda.recorder.library.Line
import com.seda.recorder.library.Transcript
import com.seda.recorder.library.TranscriptStore
import com.seda.recorder.record.Recorder
import java.util.concurrent.LinkedBlockingQueue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

data class LiveTextState(val on: Boolean = false, val lines: List<Line> = emptyList(), val speaking: Boolean = false)

/** Writes down what is said while it is being recorded. */
object LiveText {
    private val current = MutableStateFlow(LiveTextState())
    val state: StateFlow<LiveTextState> = current

    private class Job(val context: Context, val language: Language) {
        val queue = LinkedBlockingQueue<FloatArray>()

        /** Set when recording ends: the id to save under, or null to forget everything. */
        @Volatile
        var saveAs: Long? = null
    }

    private val end = FloatArray(0)
    private var job: Job? = null

    fun begin(context: Context) {
        val options = context.app.options.options.value
        val models = context.app.models
        if (!options.liveText || options.language.model !in models.ready.value) return
        val next = Job(context.app, options.language)
        job = next
        current.value = LiveTextState(on = true)
        var mono: Mono? = null
        Recorder.listener = { samples, frames, rate, channels ->
            val to16k = mono ?: Mono(rate, channels) { out, count -> next.queue.put(out.copyOf(count)) }.also { mono = it }
            to16k.accept(samples, frames)
        }
        context.app.scope.launch(Dispatchers.Default) { recognizerInUse.withLock { run(next) } }
    }

    fun end(savedAs: Long?) {
        Recorder.listener = null
        val ending = job ?: return
        job = null
        ending.saveAs = savedAs
        ending.queue.put(end)
    }

    private fun run(job: Job) {
        val lines = mutableListOf<Line>()
        try {
            val folder = job.context.app.models.folder(job.language.model)
            val speech = PhoneSpeech(job.context, job.language.model, folder) { line ->
                lines += line
                if (this.job === job) current.update { it.copy(lines = lines.toList()) }
            }
            speech.use {
                while (true) {
                    val samples = job.queue.take()
                    if (samples === end) break
                    speech.accept(samples, samples.size)
                    if (this.job === job && current.value.speaking != speech.hearsSpeech) current.update { it.copy(speaking = speech.hearsSpeech) }
                }
                if (job.saveAs != null) speech.finish()
            }
            job.saveAs?.let { if (lines.isNotEmpty()) TranscriptStore(job.context).save(it, Transcript(job.language.name, lines)) }
        } catch (e: RuntimeException) {
            Log.e("LiveText", "Live text stopped", e)
        } finally {
            if (this.job === job || this.job == null) current.value = LiveTextState()
        }
    }
}

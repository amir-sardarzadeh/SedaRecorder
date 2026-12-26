package com.seda.recorder.speech

import android.content.Context
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineNemoEncDecCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineOmnilingualAsrCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.seda.recorder.library.Line
import java.io.Closeable
import java.io.File
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Speech to text without internet. A small network (Silero) first finds where someone speaks; only
 * those parts go to the recognizer. Not for use by several threads at once.
 */
class PhoneSpeech(context: Context, model: SpeechModel, folder: File, private val onLine: (Line) -> Unit) : Closeable {
    private val recognizer: OfflineRecognizer
    private val vad: Vad
    private val window = FloatArray(WINDOW)
    private val volume = EvenVolume(WINDOW)
    private var filled = 0

    /** The last part of the sound, because the recognizer needs a little more than the network cuts out. */
    private val past = FloatArray(90 * RATE)
    private var heard = 0L
    private val waiting = ArrayDeque<LongRange>()

    init {
        val path = File(folder, Models.MODEL).path
        val threads = Runtime.getRuntime().availableProcessors().let { if (it >= 8) 4 else (it / 2).coerceAtLeast(1) }
        val config = OfflineModelConfig(
            nemo = if (model == SpeechModel.PERSIAN) OfflineNemoEncDecCtcModelConfig(path) else OfflineNemoEncDecCtcModelConfig(),
            omnilingual = if (model == SpeechModel.WORLD) OfflineOmnilingualAsrCtcModelConfig(path) else OfflineOmnilingualAsrCtcModelConfig(),
            tokens = File(folder, Models.TOKENS).path,
            numThreads = threads,
        )
        recognizer = OfflineRecognizer(null, OfflineRecognizerConfig(featConfig = FeatureConfig(sampleRate = RATE, featureDim = 80), modelConfig = config))
        vad = Vad(
            context.assets,
            VadModelConfig(
                SileroVadModelConfig(
                    "silero_vad.int8.onnx", threshold = 0.4f, minSilenceDuration = 0.5f, minSpeechDuration = 0.2f, windowSize = WINDOW,
                    maxSpeechDuration = LONGEST,
                ),
                sampleRate = RATE,
            ),
        )
    }

    /** True while someone is speaking. */
    val hearsSpeech get() = vad.isSpeechDetected()

    /** Takes mono sound at 16 kHz. */
    fun accept(samples: FloatArray, count: Int) {
        for (i in 0 until count) {
            window[filled++] = samples[i]
            past[(heard++ % past.size).toInt()] = samples[i]
            if (filled == WINDOW) {
                volume.adjust(window)
                vad.acceptWaveform(window)
                filled = 0
                collect()
                recognize(all = false)
            }
        }
    }

    fun finish() {
        vad.flush()
        collect()
        recognize(all = true)
    }

    private fun collect() {
        while (!vad.empty()) {
            val segment = vad.front()
            vad.pop()
            waiting += segment.start until segment.start + segment.samples.size
        }
    }

    /**
     * Speech often starts and ends softer than the network notices. With a little real sound on both
     * sides of it, the recognizer makes half as many mistakes.
     */
    private fun recognize(all: Boolean) {
        while (waiting.isNotEmpty() && (all || heard >= waiting.first().last + EDGE)) {
            val speech = waiting.removeFirst()
            val from = maxOf(speech.first - EDGE, spokenUntil, heard - past.size)
            val to = minOf(speech.last + 1 + EDGE, waiting.firstOrNull()?.first ?: Long.MAX_VALUE, heard)
            spokenUntil = speech.last + 1
            val stream = recognizer.createStream()
            try {
                stream.acceptWaveform(FloatArray((to - from).toInt()) { past[((from + it) % past.size).toInt()] }, RATE)
                recognizer.decode(stream)
                val text = recognizer.getResult(stream).text.trim()
                if (text.isNotEmpty()) onLine(Line(speech.first.toFloat() / RATE, (speech.last + 1).toFloat() / RATE, text))
            } finally {
                stream.release()
            }
        }
    }

    private var spokenUntil = 0L

    override fun close() {
        vad.release()
        recognizer.release()
    }

    companion object {
        const val RATE = 16000
        private const val WINDOW = 512
        private const val LONGEST = 20f
        private const val EDGE = RATE * 2 / 5
    }
}

/**
 * Turns quiet voices up, by at most 30 dB, because the network that looks for speech overlooks them.
 * It turns down at once when someone louder speaks, and up again within a second or so.
 */
internal class EvenVolume(size: Int) {
    private val fall = 10f.pow(-FALL * size / PhoneSpeech.RATE / 20)
    private var level = TARGET
    private var gain = 1f

    fun adjust(samples: FloatArray) {
        var energy = 0f
        for (sample in samples) energy += sample * sample
        level = maxOf(sqrt(energy / samples.size), level * fall)
        val next = (TARGET / level).coerceIn(1f, LARGEST)
        for (i in samples.indices) samples[i] = (samples[i] * (gain + (next - gain) * i / samples.size)).coerceIn(-1f, 1f)
        gain = next
    }

    private companion object {
        const val TARGET = 0.1f
        const val LARGEST = 30f

        /** Decibels per second. */
        const val FALL = 24f
    }
}

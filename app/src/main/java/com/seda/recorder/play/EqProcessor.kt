package com.seda.recorder.play

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.seda.recorder.files.toInt
import com.seda.recorder.sound.EqSettings
import com.seda.recorder.sound.SoundChain
import com.seda.recorder.sound.SoundSettings
import java.nio.ByteBuffer

/** The equalizer for listening. It changes only what is heard, not the file. */
@OptIn(UnstableApi::class)
class EqProcessor : BaseAudioProcessor() {
    @Volatile
    var eq = EqSettings()
    private var chain: SoundChain? = null
    private var samples = FloatArray(0)

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) throw UnhandledAudioFormatException(inputAudioFormat)
        return inputAudioFormat
    }

    override fun onFlush(streamMetadata: androidx.media3.common.audio.AudioProcessor.StreamMetadata) {
        chain = if (inputAudioFormat.sampleRate > 0) SoundChain(inputAudioFormat.sampleRate, inputAudioFormat.channelCount) else null
    }

    override fun queueInput(input: ByteBuffer) {
        // An empty input and the empty output are the same buffer, which can't be copied to itself.
        if (!input.hasRemaining()) return
        val count = input.remaining() / 2
        val output = replaceOutputBuffer(count * 2)
        val eq = eq
        val chain = chain
        if (!eq.active || chain == null) {
            output.put(input)
        } else {
            if (samples.size < count) samples = FloatArray(count)
            for (i in 0 until count) samples[i] = input.getShort() / 32768f
            chain.set(SoundSettings(limiter = true, eq = eq))
            chain.process(samples, count / inputAudioFormat.channelCount)
            for (i in 0 until count) output.putShort(toInt(samples[i], 16).toShort())
        }
        output.flip()
    }
}

package com.seda.recorder.library

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import com.seda.recorder.score.Network
import com.seda.recorder.score.Networks
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

/** Runs the networks that come with the app on the phone itself. */
class PhoneNetworks(private val context: Context) : Networks {
    override fun open(file: String): Network {
        val environment = OrtEnvironment.getEnvironment()
        val options = OrtSession.SessionOptions().apply {
            // The small cores would only make the fast ones wait.
            setIntraOpNumThreads(min(4, Runtime.getRuntime().availableProcessors()))
            // Otherwise it sets aside the memory of a whole run at once, which is more than some phones have.
            setMemoryPatternOptimization(false)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        val session = environment.createSession(context.assets.open(file).use { it.readBytes() }, options)
        val name = session.inputNames.first()
        return object : Network {
            private var buffer = ByteBuffer.allocateDirect(0)

            override fun run(input: FloatArray, vararg shape: Long): List<FloatArray> {
                val count = shape.fold(1L) { a, b -> a * b }.toInt()
                if (buffer.capacity() < count * 4) buffer = ByteBuffer.allocateDirect(count * 4).order(ByteOrder.nativeOrder())
                val numbers = buffer.asFloatBuffer().apply { put(input, 0, count); rewind(); limit(count) }
                OnnxTensor.createTensor(environment, numbers, shape).use { tensor ->
                    session.run(mapOf(name to tensor)).use { result ->
                        return result.map { (_, value) ->
                            val out = (value as OnnxTensor).floatBuffer
                            FloatArray(out.remaining()).also { out.get(it) }
                        }
                    }
                }
            }

            override fun close() {
                session.close()
                options.close()
            }
        }
    }
}

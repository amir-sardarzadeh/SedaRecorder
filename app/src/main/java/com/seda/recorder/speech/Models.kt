package com.seda.recorder.speech

import android.content.Context
import androidx.annotation.StringRes
import com.seda.recorder.BuildConfig
import com.seda.recorder.R
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream

class ModelFile(val url: String, val bytes: Long, val sha256: String)

private const val HUGGING_FACE = "https://huggingface.co/csukuangfj/sherpa-onnx-omnilingual-asr-1600-languages-300M-ctc-int8-2025-11-12" +
    "/resolve/6abf1ece20cd2308bdb7d13cd78ec1c44fa4c094"

/** Speech recognition that runs on the phone. Too large for the app itself, so it is downloaded when wanted. */
enum class SpeechModel(@StringRes val label: Int, @StringRes val note: Int, val files: List<ModelFile>) {
    PERSIAN(
        R.string.model_persian, R.string.model_persian_note,
        listOf(
            ModelFile(
                "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/" +
                    "sherpa-onnx-nemo-ctc-fa-shenava-koochik-v1.0-non-streaming-int8-2026-06-26.tar.bz2",
                99_346_175, "45847bbd09aa895770e94a1eedb0866e357b60679155ffd05dc21e480d5c4d3b",
            ),
        ),
    ),
    WORLD(
        R.string.model_world, R.string.model_world_note,
        listOf(
            ModelFile("$HUGGING_FACE/model.int8.onnx", 365_352_120, "e7c4e54ee4c4c47829cc6667d5d00ed8ea7bef1dcfeef0fce766f77752a2726c"),
            ModelFile("$HUGGING_FACE/tokens.txt", 86_423, "a7a044c52cb29cbe8b0dc1953e92cefd4ca16b0ed968177b6beab21f9a7d0b31"),
        ),
    );

    val bytes get() = files.sumOf { it.bytes }
}

class Models(context: Context) {
    private val folder = File(context.filesDir, "models")
    private val installed = MutableStateFlow(find())
    val ready: StateFlow<Set<SpeechModel>> = installed

    fun folder(model: SpeechModel) = File(folder, model.name.lowercase())

    fun delete(model: SpeechModel) {
        folder(model).deleteRecursively()
        installed.value = find()
    }

    /** Continues where an earlier attempt stopped. */
    suspend fun download(model: SpeechModel, onProgress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        val part = File(folder, "${model.name.lowercase()}.part").apply { mkdirs() }
        if (part.usableSpace < model.bytes * 5 / 2) throw SpeechException(SpeechError.NO_SPACE, detail = "${model.bytes * 5 / 2_000_000} MB")
        var before = 0L
        for (file in model.files) {
            val name = file.url.substringAfterLast('/')
            val target = File(part, name)
            fetch(file, target) { onProgress((before + it).toFloat() / model.bytes * 0.95f) }
            before += file.bytes
            if (name.endsWith(".tar.bz2")) {
                unpack(target, part)
                target.delete()
            }
        }
        val finished = folder(model)
        finished.deleteRecursively()
        if (!part.renameTo(finished)) throw IOException("Cannot move the model")
        installed.value = find()
    }

    private fun find() = SpeechModel.entries.filterTo(mutableSetOf()) { File(folder(it), MODEL).exists() && File(folder(it), TOKENS).exists() }

    private suspend fun fetch(file: ModelFile, target: File, onBytes: (Long) -> Unit) {
        val url = if (BuildConfig.MODEL_SERVER.isEmpty()) file.url else BuildConfig.MODEL_SERVER + file.url.substringAfterLast('/')
        var attempts = 0
        while (target.length() < file.bytes) {
            val start = target.length()
            try {
                fetchRest(url, target, onBytes)
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                // As long as something arrives, a shaky connection is worth more tries.
                attempts = if (target.length() > start) 0 else attempts + 1
                if (attempts >= 4) throw SpeechException(SpeechError.CONNECTION, e)
                kotlinx.coroutines.delay(2000L * attempts + 1000)
            }
        }
        if (sha256(target) != file.sha256) {
            target.delete()
            throw SpeechException(SpeechError.DAMAGED_DOWNLOAD)
        }
    }

    private suspend fun fetchRest(url: String, target: File, onBytes: (Long) -> Unit) {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 20_000
            connection.readTimeout = 30_000
            var done = target.length()
            if (done > 0) connection.setRequestProperty("Range", "bytes=$done-")
            val code = connection.responseCode
            if (code !in listOf(200, 206)) throw IOException("HTTP $code")
            if (code == 200) done = 0
            FileOutputStream(target, code == 206).use { out ->
                connection.inputStream.use { input ->
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        out.write(buffer, 0, count)
                        done += count
                        onBytes(done)
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    private suspend fun unpack(archive: File, into: File) {
        TarArchiveInputStream(BZip2CompressorInputStream(archive.inputStream().buffered(1 shl 16))).use { tar ->
            while (true) {
                val entry = tar.nextEntry ?: break
                val name = entry.name.substringAfterLast('/')
                if (entry.isDirectory || name != MODEL && name != TOKENS) continue
                File(into, name).outputStream().use { out ->
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = tar.read(buffer)
                        if (count < 0) break
                        out.write(buffer, 0, count)
                    }
                }
            }
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val MODEL = "model.int8.onnx"
        const val TOKENS = "tokens.txt"
    }
}

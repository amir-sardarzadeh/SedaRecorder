package com.seda.recorder.speech

import com.seda.recorder.BuildConfig
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject

/** Turns one short sound file into text. */
interface SpeechToText {
    suspend fun transcribe(audio: File): String
}

class OpenAiSpeech(private val key: String, private val language: Language) : SpeechToText {
    @Volatile
    private var sendHint = true

    override suspend fun transcribe(audio: File): String {
        val hint = when (language) {
            Language.PERSIAN -> "fa"
            Language.KURDISH -> "ku"
            Language.ARABIC -> "ar"
            Language.ENGLISH -> "en"
            Language.OTHER -> null
        }
        return try {
            send(audio, hint.takeIf { sendHint })
        } catch (e: RefusedException) {
            // OpenAI refuses codes it doesn't know and doesn't publish the list, so Kurdish may be one.
            if (e.code != 400 || hint == null || !sendHint || !e.detail.orEmpty().contains("language", true)) throw e
            sendHint = false
            send(audio, null)
        }
    }

    private suspend fun send(audio: File, hint: String?): String {
        val form = MultipartForm()
        form.field("model", "gpt-transcribe")
        if (hint != null) form.field("languages[]", hint)
        if (language == Language.KURDISH) form.field("prompt", "People speaking ${language.description}.")
        form.file("file", audio, "audio/mpeg")
        val answer = request(
            OnlineService.OPENAI,
            "${BuildConfig.OPENAI_URL}/v1/audio/transcriptions",
            mapOf("Authorization" to "Bearer $key"),
            form.build(),
        )
        return answer.optString("text")
    }
}

class GoogleSpeech(private val account: GoogleAccount, private val language: Language) : SpeechToText {
    override suspend fun transcribe(audio: File): String {
        // Kurdish is only offered by the older model, and each model only in certain regions.
        val (model, region) = if (language == Language.KURDISH) "chirp_2" to "us-central1" else "chirp_3" to "us"
        val code = when (language) {
            Language.PERSIAN -> "fa-IR"
            Language.KURDISH -> "ckb-IQ"
            Language.ARABIC -> "ar-SA"
            Language.ENGLISH -> "en-US"
            Language.OTHER -> "auto"
        }
        val config = JSONObject()
            .put("autoDecodingConfig", JSONObject())
            .put("model", model)
            .put("languageCodes", JSONArray().put(code))
            .put("features", JSONObject().put("enableAutomaticPunctuation", true))
        val body = JSONObject()
            .put("config", config)
            .put("content", Base64.getEncoder().encodeToString(audio.readBytes()))
        val answer = request(
            OnlineService.GOOGLE,
            BuildConfig.GOOGLE_SPEECH_URL.replace("REGION", region) +
                "/v2/projects/${account.projectId}/locations/$region/recognizers/_:recognize",
            mapOf("Authorization" to "Bearer ${account.accessToken()}"),
            Body("application/json", body.toString().toByteArray()),
        )
        val results = answer.optJSONArray("results") ?: JSONArray()
        return (0 until results.length()).mapNotNull {
            results.getJSONObject(it).optJSONArray("alternatives")?.optJSONObject(0)?.optString("transcript")
        }.joinToString(" ") { it.trim() }
    }
}

private class MultipartForm {
    private val boundary = "----SedaRecorder${System.nanoTime()}"
    private val out = ByteArrayOutputStream()

    fun field(name: String, value: String) =
        part("Content-Disposition: form-data; name=\"$name\"\r\n", value.toByteArray())

    fun file(name: String, file: File, type: String) = part(
        "Content-Disposition: form-data; name=\"$name\"; filename=\"${file.name}\"\r\nContent-Type: $type\r\n",
        file.readBytes(),
    )

    fun build(): Body {
        out.write("--$boundary--\r\n".toByteArray())
        return Body("multipart/form-data; boundary=$boundary", out.toByteArray())
    }

    private fun part(header: String, content: ByteArray) {
        out.write("--$boundary\r\n$header\r\n".toByteArray())
        out.write(content)
        out.write("\r\n".toByteArray())
    }
}

package com.seda.recorder.speech

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

/** A service answered, but not with what was asked for. */
internal class RefusedException(val code: Int, error: SpeechError, detail: String) :
    SpeechException(error, detail = detail)

internal class Body(val contentType: String, val bytes: ByteArray)

/** Sends a request and returns the JSON answer. Tries again when the problem looks temporary. */
internal suspend fun request(
    service: OnlineService,
    url: String,
    headers: Map<String, String> = emptyMap(),
    body: Body? = null,
): JSONObject {
    for (pause in RETRY_PAUSES + null) {
        var wait = pause
        val problem = try {
            val reply = send(url, headers, body)
            if (reply.code in 200..299) return JSONObject(reply.text)
            val refusal = refusal(service, reply.code, reply.text)
            val temporary = reply.code == 408 || reply.code >= 500 ||
                (reply.code == 429 && refusal.error != SpeechError.NO_CREDIT)
            if (!temporary) throw refusal
            if (pause != null) wait = maxOf(pause, minOf(reply.retryAfter ?: 0, MAX_PAUSE))
            refusal
        } catch (e: IOException) {
            SpeechException(SpeechError.CONNECTION, e, service.label)
        } catch (e: JSONException) {
            // Typically a Wi-Fi login page answering in place of the service.
            SpeechException(SpeechError.CONNECTION, e, service.label)
        }
        delay((wait ?: throw problem).seconds)
    }
    error("unreachable")
}

private class Reply(val code: Int, val text: String, val retryAfter: Int?)

private suspend fun send(url: String, headers: Map<String, String>, body: Body?): Reply =
    withContext(Dispatchers.IO) {
        coroutineScope {
            val connection = URL(url).openConnection() as HttpURLConnection
            // Waiting for a server ignores cancellation, so another coroutine has to hang up.
            val hangUp = launch {
                try {
                    awaitCancellation()
                } finally {
                    connection.disconnect()
                }
            }
            try {
                connection.connectTimeout = 30_000
                connection.readTimeout = 300_000
                headers.forEach(connection::setRequestProperty)
                if (body != null) {
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", body.contentType)
                    connection.setFixedLengthStreamingMode(body.bytes.size)
                    connection.outputStream.use { it.write(body.bytes) }
                }
                val code = connection.responseCode
                val stream = if (code < 400) connection.inputStream else connection.errorStream
                val text = stream?.use { it.readBytes().decodeToString() }.orEmpty()
                Reply(code, text, connection.getHeaderField("Retry-After")?.toIntOrNull())
            } catch (e: IOException) {
                ensureActive()
                throw e
            } finally {
                hangUp.cancel()
            }
        }
    }

/** OpenAI and Google both answer {"error": {"message": ...}}. Google's sign-in uses a flat form. */
private fun refusal(service: OnlineService, code: Int, text: String): RefusedException {
    val answer = try {
        JSONObject(text)
    } catch (e: JSONException) {
        JSONObject()
    }
    val error = answer.optJSONObject("error")
    val message = error?.optString("message").orEmpty()
        .ifEmpty { answer.optString("error_description") }
        .ifEmpty { "HTTP $code" }
    return when {
        code == 401 -> RefusedException(code, SpeechError.KEY_REJECTED, service.label)
        code == 429 && isBillingProblem(error?.optString("type"), error?.optString("code")) ->
            RefusedException(code, SpeechError.NO_CREDIT, service.label)
        else -> RefusedException(code, SpeechError.SERVICE, "${service.label}: $message")
    }
}

/** A 429 usually means "slow down", but OpenAI also uses it when there is nothing left to spend. */
internal fun isBillingProblem(type: String?, code: String?): Boolean =
    type == "insufficient_quota" || code == "insufficient_quota" || code == "credit_balance_exhausted" ||
        code.orEmpty().endsWith("_spend_limit_exceeded") || code.orEmpty().endsWith("_usage_limit_exceeded")

private val RETRY_PAUSES = listOf(2, 6, 15, 30)
private const val MAX_PAUSE = 60

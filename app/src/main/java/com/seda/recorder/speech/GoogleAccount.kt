package com.seda.recorder.speech

import com.seda.recorder.BuildConfig
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONException
import org.json.JSONObject

/**
 * Signs in to Google with a service account key file. Google's current speech service, the only one
 * that knows Kurdish, doesn't accept plain API keys.
 */
class GoogleAccount private constructor(
    val projectId: String,
    private val email: String,
    private val privateKey: PrivateKey,
) {
    private val mutex = Mutex()
    private var token = ""
    private var expiresAt = 0L

    suspend fun accessToken(): String = mutex.withLock {
        val now = System.currentTimeMillis() / 1000
        if (now > expiresAt - 300) {
            val answer = request(
                OnlineService.GOOGLE,
                BuildConfig.GOOGLE_TOKEN_URL,
                body = Body(
                    "application/x-www-form-urlencoded",
                    "grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Ajwt-bearer&assertion=${signedClaim(now)}"
                        .toByteArray(),
                ),
            )
            token = answer.getString("access_token")
            expiresAt = now + answer.optLong("expires_in", 3600)
        }
        token
    }

    private fun signedClaim(now: Long): String {
        val header = JSONObject().put("alg", "RS256").put("typ", "JWT")
        val claim = JSONObject()
            .put("iss", email)
            .put("scope", "https://www.googleapis.com/auth/cloud-platform")
            .put("aud", BuildConfig.GOOGLE_TOKEN_URL)
            .put("iat", now)
            .put("exp", now + 3600)
        val unsigned = "${encode(header.toString().toByteArray())}.${encode(claim.toString().toByteArray())}"
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(privateKey)
            update(unsigned.toByteArray())
            sign()
        }
        return "$unsigned.${encode(signature)}"
    }

    private fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    companion object {
        /** Returns null when [json] is not a service account key file. */
        fun parse(json: String): GoogleAccount? = try {
            val file = JSONObject(json)
            val pem = file.getString("private_key").replace(Regex("-----[A-Z ]+-----|\\s"), "")
            GoogleAccount(
                projectId = file.getString("project_id"),
                email = file.getString("client_email"),
                privateKey = KeyFactory.getInstance("RSA")
                    .generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(pem))),
            )
        } catch (e: JSONException) {
            null
        } catch (e: GeneralSecurityException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }
}

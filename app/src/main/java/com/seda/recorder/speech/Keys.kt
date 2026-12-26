package com.seda.recorder.speech

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import androidx.core.content.edit
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The user's keys for online services. They are encrypted before they are stored. */
class Keys(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("keys", Context.MODE_PRIVATE)

    var openAiKey: String?
        get() = readSecret("openai_key")
        set(value) = writeSecret("openai_key", value)

    /** The full contents of a Google service account key file. */
    var googleKey: String?
        get() = readSecret("google_key")
        set(value) = writeSecret("google_key", value)

    var smoothingModel: String
        get() = prefs.getString("smoothing_model", null) ?: DEFAULT_SMOOTHING_MODEL
        set(value) = prefs.edit { putString("smoothing_model", value.ifBlank { DEFAULT_SMOOTHING_MODEL }) }

    private fun writeSecret(name: String, value: String?) {
        if (value == null) {
            prefs.edit { remove(name) }
            return
        }
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, phoneKey()) }
        val sealed = cipher.iv + cipher.doFinal(value.toByteArray())
        prefs.edit { putString(name, Base64.getEncoder().encodeToString(sealed)) }
    }

    private fun readSecret(name: String): String? {
        val sealed = Base64.getDecoder().decode(prefs.getString(name, null) ?: return null)
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, phoneKey(), GCMParameterSpec(128, sealed, 0, IV_BYTES))
            String(cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES))
        } catch (e: GeneralSecurityException) {
            // The phone's own key can be lost, for example after a restore. The user then enters theirs again.
            Log.w("Keys", "Stored key is unreadable", e)
            null
        }
    }

    /** An encryption key that lives in the phone's secure storage and can't be read out of it. */
    private fun phoneKey(): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as SecretKey?)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply { init(spec) }.generateKey()
    }

    companion object {
        const val DEFAULT_SMOOTHING_MODEL = "gpt-6.1-terra"

        private const val KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "api_keys"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
    }
}

/** Pasted keys often carry spaces, line breaks or invisible direction marks from the keyboard. */
internal fun cleanKey(pasted: String): String = pasted.filter { it in '!'..'~' }

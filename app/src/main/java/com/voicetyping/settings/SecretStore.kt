package com.voicetyping.settings

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores the OpenRouter key encrypted at rest.
 *
 * Method: an AES-256-GCM key is generated inside the Android Keystore (hardware-backed on
 * the S23, never extractable). Only the ciphertext + IV are written to app-private
 * preferences, and that preferences file is excluded from every kind of backup and
 * device transfer (see res/xml/data_extraction_rules.xml), so the key never leaves the
 * phone and is useless if the file is copied off.
 */
class SecretStore(context: Context) {

    private val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun getApiKey(): String? {
        val stored = prefs.getString(API_KEY, null) ?: return null
        return try {
            val bytes = Base64.decode(stored, Base64.NO_WRAP)
            val iv = bytes.copyOfRange(0, IV_BYTES)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, iv))
            String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES), Charsets.UTF_8)
        } catch (e: Exception) {
            // Keystore key lost (e.g. after a device reset/restore): the ciphertext is
            // unrecoverable, so drop it and let the user enter the key again.
            Log.w(TAG, "Stored key could not be decrypted; clearing it", e)
            clearApiKey()
            null
        }
    }

    fun setApiKey(value: String) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val sealed = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        prefs.edit().putString(API_KEY, Base64.encodeToString(sealed, Base64.NO_WRAP)).apply()
    }

    fun clearApiKey() {
        prefs.edit().remove(API_KEY).apply()
    }

    fun hasApiKey(): Boolean = prefs.contains(API_KEY)

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    private companion object {
        const val TAG = "VoiceTypingSecrets"
        /** Must match the exclusions in res/xml/data_extraction_rules.xml and backup_rules.xml. */
        const val FILE = "secrets"
        const val API_KEY = "openrouter_api_key"
        const val ALIAS = "voice_typing_api_key"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}

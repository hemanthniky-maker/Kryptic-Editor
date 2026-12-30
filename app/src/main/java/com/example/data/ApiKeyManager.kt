package com.example.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.aiSettingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "kryptic_ai_settings"
)

object ApiKeyManager {

    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "kryptic_editor_gemini_key_aes"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_IV_LENGTH = 12
    private const val GCM_TAG_BITS = 128

    private val KEY_ENCRYPTED_GEMINI = stringPreferencesKey("encrypted_gemini_api_key")
    private val KEY_GEMINI_HINT = stringPreferencesKey("gemini_api_key_hint")

    const val AI_STUDIO_API_KEY_URL = "https://aistudio.google.com/apikey"

    interface KeyCipher {
        fun encrypt(plaintext: String): String
        fun decrypt(encoded: String): String?
    }

    private val defaultCipher = object : KeyCipher {
        override fun encrypt(plaintext: String): String {
            val secretKey = getOrCreateSecretKey()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
            val combined = ByteArray(iv.size + ciphertext.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(ciphertext, 0, combined, iv.size, ciphertext.size)
            return Base64.encodeToString(combined, Base64.NO_WRAP)
        }

        override fun decrypt(encoded: String): String? = runCatching {
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size <= GCM_IV_LENGTH) return null
            val iv = combined.copyOfRange(0, GCM_IV_LENGTH)
            val ciphertext = combined.copyOfRange(GCM_IV_LENGTH, combined.size)
            val secretKey = getExistingSecretKey() ?: return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            val plainBytes = cipher.doFinal(ciphertext)
            String(plainBytes, StandardCharsets.UTF_8)
        }.getOrNull()
    }

    @Volatile
    private var cipherOverride: KeyCipher? = null

    internal fun setCipherForTesting(cipher: KeyCipher?) {
        cipherOverride = cipher
    }

    private fun activeCipher(): KeyCipher = cipherOverride ?: defaultCipher

    fun observeHasApiKey(context: Context): Flow<Boolean> =
        context.aiSettingsDataStore.data.map { prefs ->
            !prefs[KEY_ENCRYPTED_GEMINI].isNullOrBlank()
        }

    fun observeApiKeyHint(context: Context): Flow<String?> =
        context.aiSettingsDataStore.data.map { prefs ->
            prefs[KEY_GEMINI_HINT]
        }

    suspend fun hasApiKey(context: Context): Boolean =
        !getApiKey(context).isNullOrBlank()

    suspend fun saveApiKey(context: Context, rawKey: String) {
        val cleaned = rawKey.trim()
        require(cleaned.isNotEmpty()) { "API key cannot be empty." }
        val encrypted = activeCipher().encrypt(cleaned)
        val hint = buildMaskedHint(cleaned)
        context.aiSettingsDataStore.edit { prefs ->
            prefs[KEY_ENCRYPTED_GEMINI] = encrypted
            prefs[KEY_GEMINI_HINT] = hint
        }
    }

    suspend fun getApiKey(context: Context): String? {
        val prefs = context.aiSettingsDataStore.data.first()
        val encoded = prefs[KEY_ENCRYPTED_GEMINI]?.takeIf { it.isNotBlank() } ?: return null
        val decrypted = activeCipher().decrypt(encoded)?.trim()
        return decrypted?.takeIf { it.isNotEmpty() }
    }

    suspend fun clearApiKey(context: Context) {
        context.aiSettingsDataStore.edit { prefs ->
            prefs.remove(KEY_ENCRYPTED_GEMINI)
            prefs.remove(KEY_GEMINI_HINT)
        }
    }

    fun buildMaskedHint(key: String): String {
        val trimmed = key.trim()
        if (trimmed.length <= 8) return "••••"
        return "${trimmed.take(4)}••••${trimmed.takeLast(4)}"
    }

    private fun getExistingSecretKey(): SecretKey? = runCatching {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        ks.getKey(KEY_ALIAS, null) as? SecretKey
    }.getOrNull()

    private fun getOrCreateSecretKey(): SecretKey {
        getExistingSecretKey()?.let { return it }
        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            KEYSTORE_PROVIDER
        )
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }
}

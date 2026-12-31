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
import com.example.model.AiProvider
import com.example.model.AiProviderSettings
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

    private val KEY_SELECTED_PROVIDER = stringPreferencesKey("ai_selected_provider")

    private val KEY_ENCRYPTED_GEMINI = stringPreferencesKey("encrypted_gemini_api_key")
    private val KEY_GEMINI_HINT = stringPreferencesKey("gemini_api_key_hint")
    private val KEY_GEMINI_MODEL = stringPreferencesKey("gemini_model_id")

    private val KEY_ENCRYPTED_OPENCODE = stringPreferencesKey("encrypted_opencode_api_key")
    private val KEY_OPENCODE_HINT = stringPreferencesKey("opencode_api_key_hint")
    private val KEY_OPENCODE_MODEL = stringPreferencesKey("opencode_model_id")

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

    fun observeSettings(context: Context): Flow<AiProviderSettings> =
        context.aiSettingsDataStore.data.map { prefs ->
            AiProviderSettings(
                selectedProvider = AiProvider.fromId(prefs[KEY_SELECTED_PROVIDER]),
                hasGeminiKey = !prefs[KEY_ENCRYPTED_GEMINI].isNullOrBlank(),
                geminiKeyHint = prefs[KEY_GEMINI_HINT],
                geminiModelId = prefs[KEY_GEMINI_MODEL]
                    ?.takeIf { it.isNotBlank() }
                    ?: AiProvider.GEMINI.defaultModelId,
                hasOpenCodeKey = !prefs[KEY_ENCRYPTED_OPENCODE].isNullOrBlank(),
                openCodeKeyHint = prefs[KEY_OPENCODE_HINT],
                openCodeModelId = prefs[KEY_OPENCODE_MODEL]
                    ?.takeIf { it.isNotBlank() }
                    ?: AiProvider.OPENCODE.defaultModelId
            )
        }

    suspend fun getSettings(context: Context): AiProviderSettings =
        observeSettings(context).first()

    suspend fun saveProviderConfig(
        context: Context,
        provider: AiProvider,
        rawKey: String?,
        modelId: String?
    ) {
        val cleanedKey = rawKey?.trim()?.takeIf { it.isNotEmpty() }
        val cleanedModel = modelId?.trim()?.takeIf { it.isNotEmpty() }
            ?: provider.defaultModelId
        val encrypted = cleanedKey?.let { activeCipher().encrypt(it) }
        val hint = cleanedKey?.let { buildMaskedHint(it) }

        context.aiSettingsDataStore.edit { prefs ->
            prefs[KEY_SELECTED_PROVIDER] = provider.id
            when (provider) {
                AiProvider.GEMINI -> {
                    prefs[KEY_GEMINI_MODEL] = cleanedModel
                    if (encrypted != null && hint != null) {
                        prefs[KEY_ENCRYPTED_GEMINI] = encrypted
                        prefs[KEY_GEMINI_HINT] = hint
                    }
                }
                AiProvider.OPENCODE -> {
                    prefs[KEY_OPENCODE_MODEL] = cleanedModel
                    if (encrypted != null && hint != null) {
                        prefs[KEY_ENCRYPTED_OPENCODE] = encrypted
                        prefs[KEY_OPENCODE_HINT] = hint
                    }
                }
            }
        }
    }

    suspend fun saveApiKey(context: Context, rawKey: String, provider: AiProvider = AiProvider.GEMINI) {
        require(rawKey.trim().isNotEmpty()) { "API key cannot be empty." }
        saveProviderConfig(context, provider, rawKey, modelId = null)
    }

    suspend fun getApiKey(context: Context, provider: AiProvider? = null): String? {
        val prefs = context.aiSettingsDataStore.data.first()
        val resolved = provider ?: AiProvider.fromId(prefs[KEY_SELECTED_PROVIDER])
        val encodedKey = when (resolved) {
            AiProvider.GEMINI -> prefs[KEY_ENCRYPTED_GEMINI]
            AiProvider.OPENCODE -> prefs[KEY_ENCRYPTED_OPENCODE]
        }?.takeIf { it.isNotBlank() } ?: return null
        return activeCipher().decrypt(encodedKey)?.trim()?.takeIf { it.isNotEmpty() }
    }

    suspend fun hasApiKey(context: Context, provider: AiProvider? = null): Boolean =
        !getApiKey(context, provider).isNullOrBlank()

    suspend fun clearApiKey(context: Context, provider: AiProvider) {
        context.aiSettingsDataStore.edit { prefs ->
            when (provider) {
                AiProvider.GEMINI -> {
                    prefs.remove(KEY_ENCRYPTED_GEMINI)
                    prefs.remove(KEY_GEMINI_HINT)
                }
                AiProvider.OPENCODE -> {
                    prefs.remove(KEY_ENCRYPTED_OPENCODE)
                    prefs.remove(KEY_OPENCODE_HINT)
                }
            }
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

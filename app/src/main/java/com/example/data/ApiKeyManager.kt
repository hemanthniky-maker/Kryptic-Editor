package com.example.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.AiProvider
import com.example.model.AiProviderConfigEntry
import com.example.model.AiProviderSettings
import com.example.model.OfflineWhisperModel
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
    private val KEY_AUTO_USE_OFFLINE_WHISPER = booleanPreferencesKey("ai_auto_use_offline_whisper")
    private val KEY_SELECTED_WHISPER_MODEL = stringPreferencesKey("ai_selected_whisper_model")
    private val KEY_CUSTOM_EDITING_RULES = stringPreferencesKey("ai_custom_editing_rules")
    private val KEY_PREVIEW_PLAN_BEFORE_APPLY = booleanPreferencesKey("ai_preview_plan_before_apply")

    private fun encryptedKeyPref(provider: AiProvider): Preferences.Key<String> = when (provider) {
        AiProvider.GEMINI -> stringPreferencesKey("encrypted_gemini_api_key")
        AiProvider.OPENCODE -> stringPreferencesKey("encrypted_opencode_api_key")
        else -> stringPreferencesKey("encrypted_${provider.id}_api_key")
    }

    private fun keyHintPref(provider: AiProvider): Preferences.Key<String> = when (provider) {
        AiProvider.GEMINI -> stringPreferencesKey("gemini_api_key_hint")
        AiProvider.OPENCODE -> stringPreferencesKey("opencode_api_key_hint")
        else -> stringPreferencesKey("${provider.id}_api_key_hint")
    }

    private fun modelIdPref(provider: AiProvider): Preferences.Key<String> = when (provider) {
        AiProvider.GEMINI -> stringPreferencesKey("gemini_model_id")
        AiProvider.OPENCODE -> stringPreferencesKey("opencode_model_id")
        else -> stringPreferencesKey("${provider.id}_model_id")
    }

    private fun baseUrlPref(provider: AiProvider): Preferences.Key<String> =
        stringPreferencesKey("${provider.id}_base_url")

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
            val configs = AiProvider.entries.associateWith { provider ->
                val hasKey = !prefs[encryptedKeyPref(provider)].isNullOrBlank()
                val hint = prefs[keyHintPref(provider)]
                val model = prefs[modelIdPref(provider)]
                    ?.takeIf { it.isNotBlank() }
                    ?: provider.defaultModelId
                val customUrl = when (provider) {
                    AiProvider.CUSTOM -> prefs[baseUrlPref(provider)]
                        ?.takeIf { it.isNotBlank() }
                        ?: provider.baseUrl
                    AiProvider.CLOUDFLARE -> prefs[baseUrlPref(provider)]
                        ?.takeIf { it.isNotBlank() }
                    else -> null
                }
                AiProviderConfigEntry(
                    hasKey = hasKey,
                    keyHint = hint,
                    modelId = model,
                    customBaseUrl = customUrl
                )
            }
            AiProviderSettings(
                selectedProvider = AiProvider.fromId(prefs[KEY_SELECTED_PROVIDER]),
                configs = configs,
                autoUseOfflineWhisper = prefs[KEY_AUTO_USE_OFFLINE_WHISPER] ?: false,
                selectedWhisperModel = OfflineWhisperModel.fromId(prefs[KEY_SELECTED_WHISPER_MODEL]),
                customEditingRules = prefs[KEY_CUSTOM_EDITING_RULES].orEmpty(),
                previewPlanBeforeApply = prefs[KEY_PREVIEW_PLAN_BEFORE_APPLY] ?: false
            )
        }

    suspend fun getSettings(context: Context): AiProviderSettings =
        observeSettings(context).first()

    suspend fun saveProviderConfig(
        context: Context,
        provider: AiProvider,
        rawKey: String?,
        modelId: String?,
        customBaseUrl: String? = null
    ) {
        val cleanedKey = rawKey?.trim()?.takeIf { it.isNotEmpty() }
        val cleanedModel = modelId?.trim()?.takeIf { it.isNotEmpty() }
            ?: provider.defaultModelId
        val cleanedUrl = customBaseUrl?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
        val encrypted = cleanedKey?.let { activeCipher().encrypt(it) }
        val hint = cleanedKey?.let { buildMaskedHint(it) }

        context.aiSettingsDataStore.edit { prefs ->
            prefs[KEY_SELECTED_PROVIDER] = provider.id
            prefs[modelIdPref(provider)] = cleanedModel
            if ((provider == AiProvider.CUSTOM || provider == AiProvider.CLOUDFLARE) && cleanedUrl != null) {
                prefs[baseUrlPref(provider)] = cleanedUrl
            }
            if (encrypted != null && hint != null) {
                prefs[encryptedKeyPref(provider)] = encrypted
                prefs[keyHintPref(provider)] = hint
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
        val encodedKey = prefs[encryptedKeyPref(resolved)]?.takeIf { it.isNotBlank() } ?: return null
        return activeCipher().decrypt(encodedKey)?.trim()?.takeIf { it.isNotEmpty() }
    }

    suspend fun hasApiKey(context: Context, provider: AiProvider? = null): Boolean =
        !getApiKey(context, provider).isNullOrBlank()

    suspend fun clearApiKey(context: Context, provider: AiProvider) {
        context.aiSettingsDataStore.edit { prefs ->
            prefs.remove(encryptedKeyPref(provider))
            prefs.remove(keyHintPref(provider))
        }
    }

    suspend fun setAutoUseOfflineWhisper(context: Context, enabled: Boolean) {
        context.aiSettingsDataStore.edit { prefs ->
            prefs[KEY_AUTO_USE_OFFLINE_WHISPER] = enabled
        }
    }

    suspend fun setSelectedWhisperModel(context: Context, model: OfflineWhisperModel) {
        context.aiSettingsDataStore.edit { prefs ->
            prefs[KEY_SELECTED_WHISPER_MODEL] = model.id
        }
    }

    suspend fun setCustomEditingRules(context: Context, rules: String) {
        context.aiSettingsDataStore.edit { prefs ->
            prefs[KEY_CUSTOM_EDITING_RULES] = rules.trim().take(800)
        }
    }

    suspend fun setPreviewPlanBeforeApply(context: Context, enabled: Boolean) {
        context.aiSettingsDataStore.edit { prefs ->
            prefs[KEY_PREVIEW_PLAN_BEFORE_APPLY] = enabled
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

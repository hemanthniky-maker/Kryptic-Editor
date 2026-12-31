package com.example.data

import android.content.Context
import com.example.model.AiCaptionPlan
import com.example.model.AiClipPlan
import com.example.model.AiEditPlan
import com.example.model.AiKeyframePlan
import com.example.model.AiMediaAnalysis
import com.example.model.AiProvider
import com.example.model.AnimatableProperty
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

object AiDirectorService {

    private const val GEMINI_BASE_MODELS_URL = "https://generativelanguage.googleapis.com/v1beta/models"
    private const val ANTHROPIC_VERSION = "2023-06-01"

    private val FALLBACK_GEMINI_MODELS = listOf(
        "gemini-2.5-flash",
        "gemini-2.5-flash-lite",
        "gemini-2.0-flash"
    )
    private val geminiModelCache = ConcurrentHashMap<Int, List<String>>()
    private val versionRegex = Regex("""(?:gemini|helium)[-_]?(\d+)(?:\.(\d+))?""", RegexOption.IGNORE_CASE)

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val mp3MediaType = "audio/mpeg".toMediaType()
    private val validAspectRatios = setOf("9:16", "16:9", "1:1")
    private val validColorPresets = setOf("warm_vintage", "teal_orange", "bw_contrast", "none")

    private val jsonCodec = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    @Volatile
    private var cachedManualText: String? = null

    private const val FALLBACK_EDITOR_MANUAL = """You are the AI Video Editor Director for Kryptic Editor.
Return ONLY a valid JSON object matching the schema.
Rules:
1. Both clips[] and captions[] timestamps MUST be in ORIGINAL SOURCE AUDIO SECONDS [0.0, durationSec]. Kryptic remaps and speed-scales captions automatically onto edited timeline clips.
2. Natural Cuts: NEVER cut mid-word or mid-sentence. Keep cohesive cuts >= 2.0s whenever source permits. Use speed = 1.0 during speech.
3. Transform: cropCenterX in [0.0, 1.0] from face tracking; startZoom and endZoom in [1.0, 1.3] (subtle 1.0 -> 1.12 punch-ins on key points).
4. Fades: fadeInSec and fadeOutSec in [0.0, 1.0].
5. Color: colorPreset in (warm_vintage, teal_orange, bw_contrast, none), brightness in [-0.2, 0.2], contrast in [0.8, 1.3], saturation in [0.0, 1.5], warmth in [-0.3, 0.3].
6. Audio: voiceGain in [0.5, 1.5], musicVolume in [0.0, 0.5] (0.0 if no music attached).
7. Captions: split spoken speech into punchy 3-5 word blocks with zero gaps during active sentences. Transcribe ONLY real spoken words verbatim from attached audio or SPEECH TRANSCRIPT; return [] if no speech."""

    fun loadEditorManual(context: Context?): String {
        cachedManualText?.let { return it }
        val loaded = if (context != null) {
            runCatching {
                context.assets.open("ai_editor_manual.txt").bufferedReader(Charsets.UTF_8).use {
                    it.readText().trim()
                }
            }.getOrNull()?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
        return (loaded ?: FALLBACK_EDITOR_MANUAL).also {
            if (loaded != null) cachedManualText = it
        }
    }

    fun resolveBaseUrl(provider: AiProvider, customBaseUrl: String? = null): String {
        val raw = if (provider == AiProvider.CUSTOM) {
            customBaseUrl?.trim()?.takeIf { it.isNotEmpty() } ?: provider.baseUrl
        } else {
            provider.baseUrl
        }
        return raw.trimEnd('/')
    }

    suspend fun verifyProviderKey(
        provider: AiProvider,
        apiKey: String,
        modelId: String? = null,
        customBaseUrl: String? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        val cleanedKey = apiKey.trim()
        if (cleanedKey.isEmpty()) {
            return@withContext Result.failure(
                IllegalArgumentException("Please enter your ${provider.displayName} API key.")
            )
        }
        val baseUrl = resolveBaseUrl(provider, customBaseUrl)
        if (provider == AiProvider.CUSTOM &&
            !baseUrl.startsWith("http://", ignoreCase = true) &&
            !baseUrl.startsWith("https://", ignoreCase = true)
        ) {
            return@withContext Result.failure(
                IllegalArgumentException("Custom Base URL must start with http:// or https://")
            )
        }

        val resolvedModel = modelId?.trim()?.takeIf { it.isNotEmpty() && !it.equals("auto", ignoreCase = true) }
            ?: provider.defaultModelId

        runCatching {
            val probeReq = buildVerificationModelsRequest(provider, baseUrl, cleanedKey)
            httpClient.newCall(probeReq).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (resp.isSuccessful) {
                    if (provider == AiProvider.GEMINI) {
                        val ranked = rankAvailableGeminiModels(body)
                        if (ranked.isNotEmpty()) {
                            geminiModelCache[cleanedKey.hashCode()] = ranked
                        }
                    }
                    return@runCatching "Verified & Connected (${provider.displayName})"
                }
                if (resp.code == 401 || resp.code == 403) {
                    val detail = extractErrorMessage(body, cleanedKey)
                    throw IOException(
                        detail?.let { "Unauthorized (${resp.code}): $it" }
                            ?: "Invalid or unauthorized ${provider.displayName} API key (HTTP ${resp.code})."
                    )
                }
                if (provider.isOpenAiCompatible && (resp.code == 404 || resp.code == 405)) {
                    // Some OpenAI-compatible servers don't expose GET /models; try minimal completion ping
                    return@runCatching verifyOpenAiCompatibleChatPing(provider, baseUrl, cleanedKey, resolvedModel)
                }
                val detail = extractErrorMessage(body, cleanedKey)
                throw IOException(
                    detail?.let { "${provider.displayName} check failed (${resp.code}): $it" }
                        ?: "${provider.displayName} returned HTTP ${resp.code}."
                )
            }
        }
    }

    internal fun buildVerificationModelsRequest(
        provider: AiProvider,
        baseUrl: String,
        apiKey: String
    ): Request {
        val cleanBase = baseUrl.trimEnd('/')
        return when (provider) {
            AiProvider.GEMINI -> Request.Builder()
                .url("$cleanBase/models")
                .header("x-goog-api-key", apiKey)
                .get()
                .build()
            AiProvider.CLAUDE -> Request.Builder()
                .url("$cleanBase/models")
                .header("x-api-key", apiKey)
                .header("anthropic-version", ANTHROPIC_VERSION)
                .get()
                .build()
            else -> Request.Builder()
                .url("$cleanBase/models")
                .header("Authorization", "Bearer $apiKey")
                .apply {
                    if (provider == AiProvider.OPENROUTER) {
                        header("HTTP-Referer", "https://krypticeditor.app")
                        header("X-Title", "Kryptic Editor")
                    }
                }
                .get()
                .build()
        }
    }

    private fun verifyOpenAiCompatibleChatPing(
        provider: AiProvider,
        baseUrl: String,
        apiKey: String,
        modelId: String
    ): String {
        val pingPayload = buildJsonObject {
            put("model", modelId)
            put("max_tokens", 1)
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("role", "user")
                    put("content", "ok")
                })
            })
        }.toString()
        val req = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/chat/completions")
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer $apiKey")
            .apply {
                if (provider == AiProvider.OPENROUTER) {
                    header("HTTP-Referer", "https://krypticeditor.app")
                    header("X-Title", "Kryptic Editor")
                }
            }
            .post(pingPayload.toRequestBody(jsonMediaType))
            .build()
        return httpClient.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (resp.isSuccessful) {
                "Verified & Connected (${provider.displayName})"
            } else {
                val detail = extractErrorMessage(body, apiKey)
                throw IOException(
                    detail?.let { "${provider.displayName} rejected key/model (${resp.code}): $it" }
                        ?: "${provider.displayName} verification failed (HTTP ${resp.code})."
                )
            }
        }
    }

    suspend fun generateEditPlan(
        context: Context? = null,
        provider: AiProvider = AiProvider.GEMINI,
        apiKey: String,
        modelId: String? = null,
        customBaseUrl: String? = null,
        userPrompt: String,
        analysis: AiMediaAnalysis,
        hasBackgroundMusic: Boolean
    ): Result<AiEditPlan> = withContext(Dispatchers.IO) {
        val cleanedKey = apiKey.trim()
        if (cleanedKey.isEmpty()) {
            return@withContext Result.failure(
                IllegalArgumentException("Please enter your ${provider.displayName} API key in AI API Key Settings first.")
            )
        }
        val manualText = loadEditorManual(context)
        val resolvedBaseUrl = resolveBaseUrl(provider, customBaseUrl)

        when (provider) {
            AiProvider.GEMINI -> generateWithGemini(
                apiKey = cleanedKey,
                customModelId = modelId,
                manualText = manualText,
                userPrompt = userPrompt,
                analysis = analysis,
                hasBackgroundMusic = hasBackgroundMusic
            )
            AiProvider.CLAUDE -> generateWithClaude(
                baseUrl = resolvedBaseUrl,
                apiKey = cleanedKey,
                customModelId = modelId,
                manualText = manualText,
                userPrompt = userPrompt,
                analysis = analysis,
                hasBackgroundMusic = hasBackgroundMusic
            )
            AiProvider.OPENCODE -> generateWithOpenCode(
                baseUrl = resolvedBaseUrl,
                apiKey = cleanedKey,
                customModelId = modelId,
                manualText = manualText,
                userPrompt = userPrompt,
                analysis = analysis,
                hasBackgroundMusic = hasBackgroundMusic
            )
            AiProvider.OPENAI,
            AiProvider.GROQ,
            AiProvider.OPENROUTER,
            AiProvider.CUSTOM -> generateWithOpenAiCompatibleProvider(
                provider = provider,
                baseUrl = resolvedBaseUrl,
                apiKey = cleanedKey,
                customModelId = modelId,
                manualText = manualText,
                userPrompt = userPrompt,
                analysis = analysis,
                hasBackgroundMusic = hasBackgroundMusic
            )
        }
    }

    private fun generateWithGemini(
        apiKey: String,
        customModelId: String?,
        manualText: String,
        userPrompt: String,
        analysis: AiMediaAnalysis,
        hasBackgroundMusic: Boolean
    ): Result<AiEditPlan> = runCatching {
        val requestPayload = buildRequestJson(
            userPrompt = userPrompt,
            analysis = analysis,
            hasBackgroundMusic = hasBackgroundMusic,
            manualText = manualText
        ).toString()

        val keyHash = apiKey.hashCode()
        val cachedRanked = geminiModelCache[keyHash]
        val liveRanked = cachedRanked?.takeIf { it.isNotEmpty() }
            ?: discoverAvailableGeminiModels(apiKey, emptySet()).also { discovered ->
                if (discovered.isNotEmpty()) geminiModelCache[keyHash] = discovered
            }

        val explicitOverride = customModelId?.trim()
            ?.takeIf { it.isNotEmpty() && !it.equals("auto", ignoreCase = true) }

        val candidates = buildList {
            if (liveRanked.isNotEmpty()) {
                liveRanked.forEach { if (it !in this) add(it) }
            }
            if (explicitOverride != null && explicitOverride !in this && explicitOverride != "gemini-3.1-flash-lite") {
                add(explicitOverride)
            }
            FALLBACK_GEMINI_MODELS.forEach { if (it !in this) add(it) }
        }

        val triedModels = mutableSetOf<String>()
        var lastNotFoundMessage: String? = null

        for (modelId in candidates.take(6)) {
            triedModels += modelId
            val attempt = callGeminiGenerateContent(modelId, apiKey, requestPayload)
            if (attempt.succeeded) {
                return@runCatching parseAndSanitizePlan(
                    rawPlanJson = attempt.candidateText!!,
                    videoDurationSec = analysis.durationSec,
                    hasBackgroundMusic = hasBackgroundMusic
                )
            }
            if (attempt.httpCode != 404) {
                throw IOException(attempt.errorMessage ?: "Gemini API error (HTTP ${attempt.httpCode}).")
            }
            lastNotFoundMessage = attempt.errorMessage
        }

        // Refresh discovery cache in case cached list became stale
        val refreshed = discoverAvailableGeminiModels(apiKey, exclude = triedModels).also { list ->
            if (list.isNotEmpty()) geminiModelCache[keyHash] = list
        }
        for (modelId in refreshed.take(3)) {
            val attempt = callGeminiGenerateContent(modelId, apiKey, requestPayload)
            if (attempt.succeeded) {
                return@runCatching parseAndSanitizePlan(
                    rawPlanJson = attempt.candidateText!!,
                    videoDurationSec = analysis.durationSec,
                    hasBackgroundMusic = hasBackgroundMusic
                )
            }
            if (attempt.httpCode != 404) {
                throw IOException(attempt.errorMessage ?: "Gemini API error (HTTP ${attempt.httpCode}).")
            }
            lastNotFoundMessage = attempt.errorMessage
        }

        throw IOException(
            lastNotFoundMessage ?: "No compatible Gemini endpoint was found for this API key (HTTP 404)."
        )
    }

    private fun generateWithOpenAiCompatibleProvider(
        provider: AiProvider,
        baseUrl: String,
        apiKey: String,
        customModelId: String?,
        manualText: String,
        userPrompt: String,
        analysis: AiMediaAnalysis,
        hasBackgroundMusic: Boolean
    ): Result<AiEditPlan> = runCatching {
        val modelId = customModelId?.trim()?.takeIf { it.isNotEmpty() && !it.equals("auto", ignoreCase = true) }
            ?: provider.defaultModelId
        var enrichedAnalysis = analysis

        // For OpenAI and Groq, transcribe the extracted MP3 audio via Whisper before asking for the edit plan
        if (provider.usesWhisperTranscription && analysis.spokenTranscript.isNullOrBlank()) {
            val mp3Bytes = analysis.audioMp3Bytes
            if (mp3Bytes != null && mp3Bytes.isNotEmpty()) {
                val whisperTranscript = transcribeViaWhisperEndpoint(
                    provider = provider,
                    baseUrl = baseUrl,
                    apiKey = apiKey,
                    mp3Bytes = mp3Bytes
                )
                if (!whisperTranscript.isNullOrBlank()) {
                    enrichedAnalysis = analysis.copy(spokenTranscript = whisperTranscript)
                }
            }
        }

        val allowCaptions = !enrichedAnalysis.spokenTranscript.isNullOrBlank()
        var attempt = callOpenAiCompatibleChat(
            provider = provider,
            baseUrl = baseUrl,
            modelId = modelId,
            apiKey = apiKey,
            manualText = manualText,
            userPrompt = userPrompt,
            analysis = enrichedAnalysis,
            hasBackgroundMusic = hasBackgroundMusic,
            includeJsonResponseFormat = true
        )
        // Some third-party OpenAI-compatible servers reject response_format=json_object with HTTP 400; retry cleanly
        if (!attempt.succeeded && attempt.httpCode == 400) {
            attempt = callOpenAiCompatibleChat(
                provider = provider,
                baseUrl = baseUrl,
                modelId = modelId,
                apiKey = apiKey,
                manualText = manualText,
                userPrompt = userPrompt,
                analysis = enrichedAnalysis,
                hasBackgroundMusic = hasBackgroundMusic,
                includeJsonResponseFormat = false
            )
        }
        if (!attempt.succeeded) {
            throw IOException(attempt.errorMessage ?: "${provider.displayName} error (HTTP ${attempt.httpCode}).")
        }
        parseAndSanitizePlan(
            rawPlanJson = attempt.candidateText!!,
            videoDurationSec = enrichedAnalysis.durationSec,
            hasBackgroundMusic = hasBackgroundMusic,
            allowCaptions = allowCaptions
        )
    }

    private fun generateWithClaude(
        baseUrl: String,
        apiKey: String,
        customModelId: String?,
        manualText: String,
        userPrompt: String,
        analysis: AiMediaAnalysis,
        hasBackgroundMusic: Boolean
    ): Result<AiEditPlan> = runCatching {
        val modelId = customModelId?.trim()?.takeIf { it.isNotEmpty() && !it.equals("auto", ignoreCase = true) }
            ?: AiProvider.CLAUDE.defaultModelId
        val allowCaptions = !analysis.spokenTranscript.isNullOrBlank()
        val payload = buildClaudeRequestJson(
            modelId = modelId,
            userPrompt = userPrompt,
            analysis = analysis,
            hasBackgroundMusic = hasBackgroundMusic,
            manualText = manualText
        ).toString()

        val req = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/messages")
            .header("Content-Type", "application/json")
            .header("x-api-key", apiKey)
            .header("anthropic-version", ANTHROPIC_VERSION)
            .post(payload.toRequestBody(jsonMediaType))
            .build()

        httpClient.newCall(req).execute().use { response ->
            val bodyString = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val detail = extractErrorMessage(bodyString, apiKey)
                val friendly = when (response.code) {
                    401, 403 -> "Invalid or unauthorized Anthropic API key. Check AI API Key Settings."
                    404 -> detail?.let { "Anthropic endpoint unavailable (HTTP 404): $it" }
                        ?: "Anthropic endpoint unavailable (HTTP 404)."
                    429 -> "Anthropic rate limit reached. Wait a moment and try again."
                    else -> detail?.let { "Anthropic API error (HTTP ${response.code}): $it" }
                        ?: "Anthropic API error (HTTP ${response.code})."
                }
                throw IOException(friendly)
            }
            val text = extractClaudeContentText(bodyString)
                ?: throw IOException("Claude returned an empty edit plan.")
            parseAndSanitizePlan(
                rawPlanJson = text,
                videoDurationSec = analysis.durationSec,
                hasBackgroundMusic = hasBackgroundMusic,
                allowCaptions = allowCaptions
            )
        }
    }

    private fun generateWithOpenCode(
        baseUrl: String,
        apiKey: String,
        customModelId: String?,
        manualText: String,
        userPrompt: String,
        analysis: AiMediaAnalysis,
        hasBackgroundMusic: Boolean
    ): Result<AiEditPlan> = runCatching {
        val requested = customModelId?.trim()?.takeIf { it.isNotEmpty() && !it.equals("auto", ignoreCase = true) }
            ?: AiProvider.OPENCODE.defaultModelId
        val normalizedCandidates = buildList {
            val stripped = requested.removePrefix("opencode/")
            if (stripped.isNotBlank()) add(stripped)
            if (requested !in this) add(requested)
        }
        val allowCaptions = !analysis.spokenTranscript.isNullOrBlank()

        val triedModels = mutableSetOf<String>()
        var lastError: String? = null

        for (modelId in normalizedCandidates) {
            triedModels += modelId
            val attempt = callOpenAiCompatibleChat(
                provider = AiProvider.OPENCODE,
                baseUrl = baseUrl,
                modelId = modelId,
                apiKey = apiKey,
                manualText = manualText,
                userPrompt = userPrompt,
                analysis = analysis,
                hasBackgroundMusic = hasBackgroundMusic,
                includeJsonResponseFormat = true
            )
            if (attempt.succeeded) {
                return@runCatching parseAndSanitizePlan(
                    rawPlanJson = attempt.candidateText!!,
                    videoDurationSec = analysis.durationSec,
                    hasBackgroundMusic = hasBackgroundMusic,
                    allowCaptions = allowCaptions
                )
            }
            if (attempt.httpCode != 404 && attempt.httpCode != 400) {
                throw IOException(attempt.errorMessage ?: "OpenCode API error (HTTP ${attempt.httpCode}).")
            }
            lastError = attempt.errorMessage
        }

        val discovered = discoverAvailableOpenCodeModel(baseUrl, apiKey, exclude = triedModels)
        if (discovered != null) {
            val attempt = callOpenAiCompatibleChat(
                provider = AiProvider.OPENCODE,
                baseUrl = baseUrl,
                modelId = discovered,
                apiKey = apiKey,
                manualText = manualText,
                userPrompt = userPrompt,
                analysis = analysis,
                hasBackgroundMusic = hasBackgroundMusic,
                includeJsonResponseFormat = true
            )
            if (attempt.succeeded) {
                return@runCatching parseAndSanitizePlan(
                    rawPlanJson = attempt.candidateText!!,
                    videoDurationSec = analysis.durationSec,
                    hasBackgroundMusic = hasBackgroundMusic,
                    allowCaptions = allowCaptions
                )
            }
            throw IOException(attempt.errorMessage ?: "OpenCode API error (HTTP ${attempt.httpCode}).")
        }

        throw IOException(
            lastError ?: "No compatible OpenCode endpoint was found for this API key (HTTP 404)."
        )
    }

    internal fun buildWhisperMultipartRequest(
        provider: AiProvider,
        baseUrl: String,
        apiKey: String,
        mp3Bytes: ByteArray
    ): Request {
        val whisperModel = if (provider == AiProvider.GROQ) "whisper-large-v3-turbo" else "whisper-1"
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", "audio.mp3", mp3Bytes.toRequestBody(mp3MediaType))
            .addFormDataPart("model", whisperModel)
            .addFormDataPart("response_format", "verbose_json")
            .build()
        return Request.Builder()
            .url("${baseUrl.trimEnd('/')}/audio/transcriptions")
            .header("Authorization", "Bearer $apiKey")
            .post(body)
            .build()
    }

    private fun transcribeViaWhisperEndpoint(
        provider: AiProvider,
        baseUrl: String,
        apiKey: String,
        mp3Bytes: ByteArray
    ): String? = runCatching {
        val req = buildWhisperMultipartRequest(provider, baseUrl, apiKey, mp3Bytes)
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val body = resp.body?.string().orEmpty()
            parseWhisperVerboseTranscript(body)
        }
    }.getOrNull()

    internal fun parseWhisperVerboseTranscript(responseBody: String): String? = runCatching {
        val root = jsonCodec.parseToJsonElement(responseBody).jsonObject
        val segments = root["segments"]?.jsonArray
        if (segments != null && segments.isNotEmpty()) {
            val formatted = segments.mapNotNull { seg ->
                val obj = seg.jsonObject
                val start = obj["start"]?.jsonPrimitive?.doubleOrNull
                val end = obj["end"]?.jsonPrimitive?.doubleOrNull
                val txt = obj["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (txt.isEmpty()) return@mapNotNull null
                if (start != null && end != null) {
                    "[${fmt2(start)}s - ${fmt2(end)}s] $txt"
                } else {
                    txt
                }
            }.joinToString("\n")
            if (formatted.isNotBlank()) return@runCatching formatted
        }
        root["text"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    }.getOrNull()

    private data class GenerateAttempt(
        val succeeded: Boolean,
        val httpCode: Int,
        val candidateText: String? = null,
        val errorMessage: String? = null
    )

    private fun callGeminiGenerateContent(
        modelId: String,
        apiKey: String,
        requestPayload: String
    ): GenerateAttempt {
        val request = Request.Builder()
            .url("$GEMINI_BASE_MODELS_URL/$modelId:generateContent")
            .header("Content-Type", "application/json")
            .header("x-goog-api-key", apiKey)
            .post(requestPayload.toRequestBody(jsonMediaType))
            .build()

        return httpClient.newCall(request).execute().use { response ->
            val bodyString = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val detail = extractErrorMessage(bodyString, apiKey)
                val friendly = when (response.code) {
                    400 -> detail?.let { "Gemini rejected request: $it" }
                        ?: "Gemini rejected the request. Check your prompt or API key."
                    401, 403 -> "Invalid or unauthorized Gemini API key. Check AI API Key Settings."
                    404 -> detail?.let { "Gemini AI endpoint unavailable (HTTP 404): $it" }
                        ?: "Gemini AI endpoint unavailable (HTTP 404)."
                    429 -> "Gemini rate limit reached. Wait a moment and try again."
                    else -> detail?.let { "Gemini API error (HTTP ${response.code}): $it" }
                        ?: "Gemini API error (HTTP ${response.code})."
                }
                return GenerateAttempt(false, response.code, errorMessage = friendly)
            }
            val candidateText = extractCandidateText(bodyString)
                ?: return GenerateAttempt(false, 200, errorMessage = "Gemini returned an empty edit plan.")
            GenerateAttempt(true, 200, candidateText = candidateText)
        }
    }

    private fun callOpenAiCompatibleChat(
        provider: AiProvider,
        baseUrl: String,
        modelId: String,
        apiKey: String,
        manualText: String,
        userPrompt: String,
        analysis: AiMediaAnalysis,
        hasBackgroundMusic: Boolean,
        includeJsonResponseFormat: Boolean
    ): GenerateAttempt {
        val payload = buildOpenAiCompatibleRequestJson(
            modelId = modelId,
            userPrompt = userPrompt,
            analysis = analysis,
            hasBackgroundMusic = hasBackgroundMusic,
            manualText = manualText,
            includeJsonResponseFormat = includeJsonResponseFormat
        ).toString()

        val request = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/chat/completions")
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer $apiKey")
            .apply {
                if (provider == AiProvider.OPENROUTER) {
                    header("HTTP-Referer", "https://krypticeditor.app")
                    header("X-Title", "Kryptic Editor")
                }
            }
            .post(payload.toRequestBody(jsonMediaType))
            .build()

        return httpClient.newCall(request).execute().use { response ->
            val bodyString = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val detail = extractErrorMessage(bodyString, apiKey)
                val friendly = when (response.code) {
                    400 -> detail?.let { "${provider.displayName} rejected request: $it" }
                        ?: "${provider.displayName} rejected the request. Check your prompt or API key."
                    401, 403 -> "Invalid or unauthorized ${provider.displayName} API key. Check AI API Key Settings."
                    404 -> detail?.let { "${provider.displayName} endpoint unavailable (HTTP 404): $it" }
                        ?: "${provider.displayName} endpoint unavailable (HTTP 404)."
                    429 -> "${provider.displayName} rate limit reached. Wait a moment and try again."
                    else -> detail?.let { "${provider.displayName} error (HTTP ${response.code}): $it" }
                        ?: "${provider.displayName} error (HTTP ${response.code})."
                }
                return GenerateAttempt(false, response.code, errorMessage = friendly)
            }
            val contentText = extractOpenAiContentText(bodyString)
                ?: return GenerateAttempt(false, 200, errorMessage = "${provider.displayName} returned an empty edit plan.")
            GenerateAttempt(true, 200, candidateText = contentText)
        }
    }

    private fun discoverAvailableGeminiModels(apiKey: String, exclude: Set<String>): List<String> = runCatching {
        val request = Request.Builder()
            .url(GEMINI_BASE_MODELS_URL)
            .header("x-goog-api-key", apiKey)
            .get()
            .build()
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@use emptyList()
            val body = response.body?.string().orEmpty()
            rankAvailableGeminiModels(body, exclude)
        }
    }.getOrDefault(emptyList())

    private fun discoverAvailableOpenCodeModel(baseUrl: String, apiKey: String, exclude: Set<String>): String? = runCatching {
        val request = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/models")
            .header("Authorization", "Bearer $apiKey")
            .get()
            .build()
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@use null
            val body = response.body?.string().orEmpty()
            selectBestOpenCodeModel(body, exclude)
        }
    }.getOrNull()

    internal fun selectBestOpenCodeModel(modelsBody: String, exclude: Set<String> = emptySet()): String? =
        runCatching {
            val data = jsonCodec.parseToJsonElement(modelsBody)
                .jsonObject["data"]?.jsonArray ?: return@runCatching null
            val ids = data.mapNotNull { it.jsonObject["id"]?.jsonPrimitive?.contentOrNull }
                .filter { it !in exclude && it.isNotBlank() }
            ids.firstOrNull { it.contains("big-pickle", ignoreCase = true) }
                ?: ids.firstOrNull { it.contains("free", ignoreCase = true) }
                ?: ids.firstOrNull()
        }.getOrNull()

    internal fun rankAvailableGeminiModels(
        listModelsBody: String,
        exclude: Set<String> = emptySet()
    ): List<String> = runCatching {
        val models = jsonCodec.parseToJsonElement(listModelsBody)
            .jsonObject["models"]?.jsonArray ?: return@runCatching emptyList()

        val excludedTokens = listOf(
            "tts", "image", "embedding", "live", "audio", "robotics",
            "computer-use", "whisper", "veo", "imagen", "aqa"
        )
        val candidates = models.mapNotNull { elem ->
            val obj = elem.jsonObject
            val fullName = obj["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val modelId = fullName.removePrefix("models/")
            if (modelId in exclude) return@mapNotNull null
            val lower = modelId.lowercase(Locale.US)
            val isGenerativeFamily = lower.contains("gemini") || lower.contains("helium")
            if (!isGenerativeFamily || excludedTokens.any { lower.contains(it) }) return@mapNotNull null
            val methods = obj["supportedGenerationMethods"]?.jsonArray
                ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                ?: return@mapNotNull null
            if ("generateContent" !in methods) return@mapNotNull null
            modelId
        }

        candidates.sortedByDescending { scoreGeminiCandidate(it) }
    }.getOrDefault(emptyList())

    private fun scoreGeminiCandidate(modelId: String): Long {
        val lower = modelId.lowercase(Locale.US)
        val match = versionRegex.find(lower)
        val major = match?.groupValues?.getOrNull(1)?.toLongOrNull()
            ?: if (lower.contains("helium")) 4L else 0L
        val minor = match?.groupValues?.getOrNull(2)?.toLongOrNull() ?: 0L
        val genScore = major * 1_000_000L + minor * 10_000L
        val isPreviewOrExp = lower.contains("preview") || lower.contains("-exp") || lower.contains("experimental")
        val stabilityBonus = if (!isPreviewOrExp) 5_000L else 0L
        val tierBonus = when {
            lower.contains("helium") -> 4_500L
            lower.contains("flash-lite") -> 4_000L
            lower.contains("flash") -> 3_500L
            lower.contains("pro") -> 2_500L
            else -> 1_000L
        }
        val latestPenalty = if (lower.endsWith("-latest")) -200L else 0L
        return genScore + stabilityBonus + tierBonus + latestPenalty
    }

    internal fun selectBestAvailableModel(listModelsBody: String, exclude: Set<String> = emptySet()): String? =
        rankAvailableGeminiModels(listModelsBody, exclude).firstOrNull()

    internal fun extractErrorMessage(responseBody: String, redactKey: String = ""): String? = runCatching {
        val root = jsonCodec.parseToJsonElement(responseBody).jsonObject
        val raw = root["error"]?.let { errElem ->
            if (errElem is JsonObject) {
                errElem["message"]?.jsonPrimitive?.contentOrNull
            } else {
                errElem.jsonPrimitive.contentOrNull
            }
        } ?: root["message"]?.jsonPrimitive?.contentOrNull
        val cleaned = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return@runCatching null
        val sanitized = if (redactKey.isNotBlank()) cleaned.replace(redactKey, "[REDACTED]") else cleaned
        sanitized.take(200)
    }.getOrNull()

    fun buildOpenCodeRequestJson(
        modelId: String,
        userPrompt: String,
        analysis: AiMediaAnalysis,
        hasBackgroundMusic: Boolean,
        manualText: String? = null
    ): JsonObject = buildOpenAiCompatibleRequestJson(
        modelId = modelId,
        userPrompt = userPrompt,
        analysis = analysis,
        hasBackgroundMusic = hasBackgroundMusic,
        manualText = manualText,
        includeJsonResponseFormat = true
    )

    fun buildOpenAiCompatibleRequestJson(
        modelId: String,
        userPrompt: String,
        analysis: AiMediaAnalysis,
        hasBackgroundMusic: Boolean,
        manualText: String? = null,
        includeJsonResponseFormat: Boolean = true
    ): JsonObject {
        val systemText = buildSystemPrompt(analysis.durationSec, manualText) + "\n" +
            "Output ONLY raw JSON (no markdown fences) matching this exact structure:\n" +
            """{"clips":[{"startSec":0.0,"endSec":2.5,"cropCenterX":0.5,"speed":1.0,"startZoom":1.0,"endZoom":1.12,"fadeInSec":0.2,"fadeOutSec":0.0}],"captions":[{"startSec":0.0,"endSec":2.0,"text":"Real spoken words here"}],"aspectRatio":"9:16","colorPreset":"teal_orange","brightness":0.02,"contrast":1.1,"saturation":1.12,"warmth":0.05,"voiceGain":1.05,"musicVolume":0.25}"""
        val userText = buildUserPrompt(userPrompt, analysis, hasBackgroundMusic, includeSpeechTranscript = true)

        return buildJsonObject {
            put("model", modelId)
            put("temperature", 0.3)
            if (includeJsonResponseFormat) {
                putJsonObject("response_format") {
                    put("type", "json_object")
                }
            }
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("role", "system")
                    put("content", systemText)
                })
                add(buildJsonObject {
                    put("role", "user")
                    put("content", userText)
                })
            })
        }
    }

    fun buildClaudeRequestJson(
        modelId: String,
        userPrompt: String,
        analysis: AiMediaAnalysis,
        hasBackgroundMusic: Boolean,
        manualText: String? = null
    ): JsonObject {
        val systemText = buildSystemPrompt(analysis.durationSec, manualText) + "\n" +
            "Output ONLY raw JSON (no markdown fences) matching this exact structure:\n" +
            """{"clips":[{"startSec":0.0,"endSec":2.5,"cropCenterX":0.5,"speed":1.0,"startZoom":1.0,"endZoom":1.12,"fadeInSec":0.2,"fadeOutSec":0.0}],"captions":[{"startSec":0.0,"endSec":2.0,"text":"Real spoken words here"}],"aspectRatio":"9:16","colorPreset":"teal_orange","brightness":0.02,"contrast":1.1,"saturation":1.12,"warmth":0.05,"voiceGain":1.05,"musicVolume":0.25}"""
        val userText = buildUserPrompt(userPrompt, analysis, hasBackgroundMusic, includeSpeechTranscript = true)

        return buildJsonObject {
            put("model", modelId)
            put("max_tokens", 4096)
            put("temperature", 0.3)
            put("system", systemText)
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("role", "user")
                    put("content", userText)
                })
            })
        }
    }

    fun buildRequestJson(
        userPrompt: String,
        analysis: AiMediaAnalysis,
        hasBackgroundMusic: Boolean,
        manualText: String? = null
    ): JsonObject {
        val systemText = buildSystemPrompt(analysis.durationSec, manualText)
        val hasAudioPart = !analysis.audioMp3Base64.isNullOrBlank()
        val userDataText = buildUserPrompt(
            userPrompt = userPrompt,
            analysis = analysis,
            hasBackgroundMusic = hasBackgroundMusic,
            includeSpeechTranscript = !hasAudioPart
        )

        return buildJsonObject {
            putJsonObject("systemInstruction") {
                put("parts", buildJsonArray {
                    add(buildJsonObject { put("text", systemText) })
                })
            }
            put("contents", buildJsonArray {
                add(buildJsonObject {
                    put("role", "user")
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", userDataText) })
                        analysis.audioMp3Base64?.takeIf { it.isNotBlank() }?.let { b64 ->
                            add(buildJsonObject {
                                putJsonObject("inlineData") {
                                    put("mimeType", "audio/mp3")
                                    put("data", b64)
                                }
                            })
                        }
                    })
                })
            })
            putJsonObject("generationConfig") {
                put("temperature", 0.3)
                put("responseMimeType", "application/json")
                put("responseSchema", buildResponseSchema())
            }
        }
    }

    private fun buildSystemPrompt(durationSec: Double, manualText: String?): String = buildString {
        appendLine((manualText?.takeIf { it.isNotBlank() } ?: FALLBACK_EDITOR_MANUAL))
        appendLine()
        appendLine(
            "SOURCE DURATION BOUNDARY: Keep all clip AND caption startSec/endSec timestamps strictly in ORIGINAL SOURCE SECONDS within [0.0, ${fmt2(durationSec)}], with cohesive clips >= 2.0s when source duration permits."
        )
    }

    private fun buildUserPrompt(
        userPrompt: String,
        analysis: AiMediaAnalysis,
        hasBackgroundMusic: Boolean,
        includeSpeechTranscript: Boolean
    ): String {
        val silenceJson = analysis.silenceRanges.take(60).joinToString(", ") {
            "[${fmt2(it.startSec)}, ${fmt2(it.endSec)}]"
        }
        val speechJson = analysis.speechRanges.take(60).joinToString(", ") {
            "[${fmt2(it.startSec)}, ${fmt2(it.endSec)}]"
        }
        val beatsJson = analysis.beatTimestampsSec.take(80).joinToString(", ") { fmt2(it) }
        val facesJson = analysis.faceSamples.take(60).joinToString(", ") {
            "${fmt2(it.timeSec)}s:${fmt2(it.centerX.toDouble())}"
        }

        return buildString {
            appendLine("USER EDIT REQUEST: ${userPrompt.trim().ifBlank { "Create a clean, engaging edit removing dead air." }}")
            appendLine("SOURCE VIDEO: duration=${fmt2(analysis.durationSec)}s, resolution=${analysis.width}x${analysis.height}, hasAudio=${analysis.hasAudio}")
            appendLine("BACKGROUND MUSIC ATTACHED: $hasBackgroundMusic")
            appendLine("SILENCE RANGES (sec): [$silenceJson]")
            appendLine("SPEECH RANGES (sec): [$speechJson]")
            appendLine("BEAT TIMESTAMPS (sec): [$beatsJson]")
            appendLine("FACE CENTER X TIMELINE (time:0.0-1.0): [$facesJson]")
            if (analysis.fineSpeechWindows.isNotEmpty()) {
                val fineJson = analysis.fineSpeechWindows.take(80).joinToString(", ") {
                    "[${fmt2(it.startSec)}, ${fmt2(it.endSec)}]"
                }
                appendLine("HIGH-RES SPEECH WINDOWS (sec — anchor caption onset/offset cleanly to these active voice windows): [$fineJson]")
            }
            if (!analysis.audioMp3Base64.isNullOrBlank()) {
                appendLine(
                    "ATTACHED AUDIO: Timestamp-normalized 16kHz mono MP3 audio of this video is attached. Listen carefully, transcribe ONLY actual spoken words verbatim into captions[] in ORIGINAL SOURCE SECONDS [0.0, ${fmt2(analysis.durationSec)}] using punchy 3-5 word blocks aligned strictly to word onset/offset without progressive late drift. If no speech is audible, return captions: []."
                )
            } else if (includeSpeechTranscript) {
                val transcript = analysis.spokenTranscript?.trim().orEmpty()
                if (transcript.isNotEmpty()) {
                    appendLine(
                        "SPEECH TRANSCRIPT (timestamped original source seconds — use ONLY these verbatim words into 3-5 word captions[] in ORIGINAL SOURCE SECONDS):\n$transcript"
                    )
                } else {
                    appendLine("SPEECH TRANSCRIPT: NONE DETECTED — you MUST return \"captions\": [] and NEVER invent placeholder quotes.")
                }
            }
        }
    }

    private fun buildResponseSchema(): JsonObject = buildJsonObject {
        put("type", "OBJECT")
        put(
            "required",
            JsonArray(
                listOf(
                    "clips",
                    "captions",
                    "aspectRatio",
                    "colorPreset",
                    "brightness",
                    "contrast",
                    "saturation",
                    "warmth",
                    "voiceGain",
                    "musicVolume"
                ).map { JsonPrimitive(it) }
            )
        )
        putJsonObject("properties") {
            putJsonObject("clips") {
                put("type", "ARRAY")
                putJsonObject("items") {
                    put("type", "OBJECT")
                    put(
                        "required",
                        JsonArray(
                            listOf(
                                "startSec",
                                "endSec",
                                "cropCenterX",
                                "speed",
                                "startZoom",
                                "endZoom",
                                "fadeInSec",
                                "fadeOutSec"
                            ).map { JsonPrimitive(it) }
                        )
                    )
                    putJsonObject("properties") {
                        putJsonObject("startSec") { put("type", "NUMBER") }
                        putJsonObject("endSec") { put("type", "NUMBER") }
                        putJsonObject("cropCenterX") { put("type", "NUMBER") }
                        putJsonObject("speed") { put("type", "NUMBER") }
                        putJsonObject("startZoom") { put("type", "NUMBER") }
                        putJsonObject("endZoom") { put("type", "NUMBER") }
                        putJsonObject("fadeInSec") { put("type", "NUMBER") }
                        putJsonObject("fadeOutSec") { put("type", "NUMBER") }
                        putJsonObject("keyframes") {
                            put("type", "ARRAY")
                            putJsonObject("items") {
                                put("type", "OBJECT")
                                put("required", JsonArray(listOf("property", "timeOffsetSec", "value").map { JsonPrimitive(it) }))
                                putJsonObject("properties") {
                                    putJsonObject("property") {
                                        put("type", "STRING")
                                        put(
                                            "enum",
                                            JsonArray(
                                                listOf(
                                                    "scale", "position_x", "position_y",
                                                    "rotation", "opacity", "audio_volume"
                                                ).map { JsonPrimitive(it) }
                                            )
                                        )
                                    }
                                    putJsonObject("timeOffsetSec") { put("type", "NUMBER") }
                                    putJsonObject("value") { put("type", "NUMBER") }
                                    putJsonObject("easing") {
                                        put("type", "STRING")
                                        put("enum", JsonArray(listOf("linear", "ease_in", "ease_out", "ease_in_out").map { JsonPrimitive(it) }))
                                    }
                                }
                            }
                        }
                    }
                }
            }
            putJsonObject("captions") {
                put("type", "ARRAY")
                putJsonObject("items") {
                    put("type", "OBJECT")
                    put("required", JsonArray(listOf("startSec", "endSec", "text").map { JsonPrimitive(it) }))
                    putJsonObject("properties") {
                        putJsonObject("startSec") { put("type", "NUMBER") }
                        putJsonObject("endSec") { put("type", "NUMBER") }
                        putJsonObject("text") { put("type", "STRING") }
                    }
                }
            }
            putJsonObject("aspectRatio") {
                put("type", "STRING")
                put("enum", JsonArray(listOf("9:16", "16:9", "1:1").map { JsonPrimitive(it) }))
            }
            putJsonObject("colorPreset") {
                put("type", "STRING")
                put("enum", JsonArray(listOf("warm_vintage", "teal_orange", "bw_contrast", "none").map { JsonPrimitive(it) }))
            }
            putJsonObject("brightness") { put("type", "NUMBER") }
            putJsonObject("contrast") { put("type", "NUMBER") }
            putJsonObject("saturation") { put("type", "NUMBER") }
            putJsonObject("warmth") { put("type", "NUMBER") }
            putJsonObject("voiceGain") { put("type", "NUMBER") }
            putJsonObject("musicVolume") { put("type", "NUMBER") }
        }
    }

    internal fun extractCandidateText(responseBody: String): String? = runCatching {
        val root = jsonCodec.parseToJsonElement(responseBody).jsonObject
        val candidates = root["candidates"]?.jsonArray ?: return@runCatching null
        val first = candidates.firstOrNull()?.jsonObject ?: return@runCatching null
        val parts = first["content"]?.jsonObject?.get("parts")?.jsonArray ?: return@runCatching null
        parts.firstNotNullOfOrNull { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull }
    }.getOrNull()

    internal fun extractOpenAiContentText(responseBody: String): String? = runCatching {
        val root = jsonCodec.parseToJsonElement(responseBody).jsonObject
        val choices = root["choices"]?.jsonArray ?: return@runCatching null
        val first = choices.firstOrNull()?.jsonObject ?: return@runCatching null
        val message = first["message"]?.jsonObject ?: return@runCatching null
        message["content"]?.jsonPrimitive?.contentOrNull
    }.getOrNull()

    internal fun extractClaudeContentText(responseBody: String): String? = runCatching {
        val root = jsonCodec.parseToJsonElement(responseBody).jsonObject
        val content = root["content"]?.jsonArray ?: return@runCatching null
        content.firstNotNullOfOrNull { elem ->
            val obj = elem.jsonObject
            if (obj["type"]?.jsonPrimitive?.contentOrNull == "text" || obj.containsKey("text")) {
                obj["text"]?.jsonPrimitive?.contentOrNull
            } else null
        }
    }.getOrNull()

    fun parseAndSanitizePlan(
        rawPlanJson: String,
        videoDurationSec: Double,
        hasBackgroundMusic: Boolean,
        allowCaptions: Boolean = true
    ): AiEditPlan {
        val safeDur = videoDurationSec.coerceAtLeast(0.5)
        val trimmed = rawPlanJson.trim()
        val unfenced = trimmed
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val startBrace = unfenced.indexOf('{')
        val endBrace = unfenced.lastIndexOf('}')
        val cleaned = if (startBrace >= 0 && endBrace > startBrace) {
            unfenced.substring(startBrace, endBrace + 1)
        } else {
            unfenced
        }

        val decoded = jsonCodec.decodeFromString(AiEditPlan.serializer(), cleaned)

        val sanitizedClips = decoded.clips
            .mapNotNull { clip ->
                val start = clip.startSec.coerceIn(0.0, (safeDur - 0.25).coerceAtLeast(0.0))
                val end = clip.endSec.coerceIn(start + 0.25, safeDur)
                if (end - start < 0.25) return@mapNotNull null
                val speed = round2(clip.speed.coerceIn(0.5, 2.0))
                val maxEffSec = ((end - start) / speed).coerceAtLeast(0.25)
                val maxFadeSec = maxEffSec * 0.45
                val sanitizedKeyframes = clip.keyframes.mapNotNull { kf ->
                    val propKey = kf.property.trim().lowercase(Locale.US)
                    val animProp = AnimatableProperty.entries.firstOrNull { it.name.lowercase(Locale.US) == propKey }
                        ?: return@mapNotNull null
                    val clampedVal = animProp.clamp(kf.value.toFloat()).toDouble()
                    val easingKey = kf.easing.trim().lowercase(Locale.US)
                        .takeIf { it in setOf("linear", "ease_in", "ease_out", "ease_in_out") }
                        ?: "ease_in_out"
                    AiKeyframePlan(
                        property = animProp.name.lowercase(Locale.US),
                        timeOffsetSec = round2(kf.timeOffsetSec.coerceIn(0.0, maxEffSec)),
                        value = round2(clampedVal),
                        easing = easingKey
                    )
                }.take(24)
                AiClipPlan(
                    startSec = round2(start),
                    endSec = round2(end),
                    cropCenterX = round2(clip.cropCenterX.coerceIn(0.0, 1.0)),
                    speed = speed,
                    startZoom = round2(clip.startZoom.coerceIn(1.0, 1.3)),
                    endZoom = round2(clip.endZoom.coerceIn(1.0, 1.3)),
                    fadeInSec = round2(clip.fadeInSec.coerceIn(0.0, minOf(1.0, maxFadeSec))),
                    fadeOutSec = round2(clip.fadeOutSec.coerceIn(0.0, minOf(1.0, maxFadeSec))),
                    keyframes = sanitizedKeyframes
                )
            }
            .take(24)
            .ifEmpty {
                listOf(
                    AiClipPlan(
                        startSec = 0.0,
                        endSec = round2(safeDur),
                        cropCenterX = 0.5,
                        speed = 1.0
                    )
                )
            }

        // Captions are specified in ORIGINAL SOURCE AUDIO SECONDS [0.0, safeDur]
        // and deterministically remapped onto edited V1 timeline clips in AiTimelineBuilder / AiFfmpegMapper.
        val sanitizedCaptions = if (!allowCaptions) {
            emptyList()
        } else {
            decoded.captions
                .mapNotNull { cap ->
                    val text = cap.text.replace('\r', ' ').replace('\n', ' ').trim()
                    if (text.isEmpty()) return@mapNotNull null
                    val start = cap.startSec.coerceIn(0.0, (safeDur - 0.2).coerceAtLeast(0.0))
                    val end = cap.endSec.coerceIn(start + 0.2, safeDur)
                    if (end <= start) return@mapNotNull null
                    AiCaptionPlan(
                        startSec = round2(start),
                        endSec = round2(end),
                        text = text.take(120)
                    )
                }
                .sortedBy { it.startSec }
                .take(80)
        }

        val aspect = decoded.aspectRatio.trim().takeIf { it in validAspectRatios } ?: "9:16"
        val preset = decoded.colorPreset.trim().lowercase(Locale.US)
            .takeIf { it in validColorPresets } ?: "none"
        val brightness = round2(decoded.brightness.coerceIn(-0.2, 0.2))
        val contrast = round2(decoded.contrast.coerceIn(0.8, 1.3))
        val saturation = round2(decoded.saturation.coerceIn(0.0, 1.5))
        val warmth = round2(decoded.warmth.coerceIn(-0.3, 0.3))
        val voiceGain = round2(decoded.voiceGain.coerceIn(0.5, 1.5))
        val musicVol = if (hasBackgroundMusic) {
            round2(decoded.musicVolume.coerceIn(0.0, 0.5))
        } else {
            0.0
        }

        return AiEditPlan(
            clips = sanitizedClips,
            captions = sanitizedCaptions,
            aspectRatio = aspect,
            colorPreset = preset,
            brightness = brightness,
            contrast = contrast,
            saturation = saturation,
            warmth = warmth,
            voiceGain = voiceGain,
            musicVolume = musicVol
        )
    }

    private fun fmt2(value: Double): String = String.format(Locale.US, "%.2f", value)
    private fun round2(value: Double): Double = fmt2(value).toDoubleOrNull() ?: value
}

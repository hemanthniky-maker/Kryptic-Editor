package com.example.data

import com.example.model.AiCaptionPlan
import com.example.model.AiClipPlan
import com.example.model.AiEditPlan
import com.example.model.AiMediaAnalysis
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

object AiDirectorService {

    private const val BASE_MODELS_URL = "https://generativelanguage.googleapis.com/v1beta/models"
    private val PREFERRED_MODEL_IDS = listOf(
        "gemini-3.1-flash-lite",
        "gemini-2.5-flash-lite",
        "gemini-2.5-flash"
    )

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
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

    suspend fun generateEditPlan(
        apiKey: String,
        userPrompt: String,
        analysis: AiMediaAnalysis,
        hasBackgroundMusic: Boolean
    ): Result<AiEditPlan> = withContext(Dispatchers.IO) {
        val cleanedKey = apiKey.trim()
        if (cleanedKey.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Please enter your Gemini API key in AI Settings first."))
        }

        val requestPayload = buildRequestJson(
            userPrompt = userPrompt,
            analysis = analysis,
            hasBackgroundMusic = hasBackgroundMusic
        ).toString()

        runCatching {
            val triedModels = mutableSetOf<String>()
            var lastNotFoundMessage: String? = null

            for (modelId in PREFERRED_MODEL_IDS) {
                triedModels += modelId
                val attempt = callGenerateContent(modelId, cleanedKey, requestPayload)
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

            // If all preferred model IDs returned 404, query ListModels for this key's authorized model
            val discovered = discoverAvailableModel(cleanedKey, exclude = triedModels)
            if (discovered != null) {
                val attempt = callGenerateContent(discovered, cleanedKey, requestPayload)
                if (attempt.succeeded) {
                    return@runCatching parseAndSanitizePlan(
                        rawPlanJson = attempt.candidateText!!,
                        videoDurationSec = analysis.durationSec,
                        hasBackgroundMusic = hasBackgroundMusic
                    )
                }
                throw IOException(attempt.errorMessage ?: "Gemini API error (HTTP ${attempt.httpCode}).")
            }

            throw IOException(
                lastNotFoundMessage ?: "No compatible Gemini Flash model was found for this API key (HTTP 404)."
            )
        }
    }

    private data class GenerateAttempt(
        val succeeded: Boolean,
        val httpCode: Int,
        val candidateText: String? = null,
        val errorMessage: String? = null
    )

    private fun callGenerateContent(
        modelId: String,
        apiKey: String,
        requestPayload: String
    ): GenerateAttempt {
        val request = Request.Builder()
            .url("$BASE_MODELS_URL/$modelId:generateContent")
            .header("Content-Type", "application/json")
            .header("x-goog-api-key", apiKey)
            .post(requestPayload.toRequestBody(jsonMediaType))
            .build()

        return httpClient.newCall(request).execute().use { response ->
            val bodyString = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val detail = extractErrorMessage(bodyString, apiKey)
                val friendly = when (response.code) {
                    400 -> detail?.let { "Gemini rejected the request: $it" }
                        ?: "Gemini rejected the request. Check your prompt or API key format."
                    401, 403 -> "Invalid or unauthorized Gemini API key. Update it in AI Settings."
                    404 -> detail?.let { "Model '$modelId' unavailable (HTTP 404): $it" }
                        ?: "Model '$modelId' not found (HTTP 404)."
                    429 -> "Gemini rate limit reached. Wait a moment and try again."
                    else -> detail?.let { "Gemini API error (HTTP ${response.code}): $it" }
                        ?: "Gemini API error (HTTP ${response.code})."
                }
                return GenerateAttempt(
                    succeeded = false,
                    httpCode = response.code,
                    errorMessage = friendly
                )
            }
            val candidateText = extractCandidateText(bodyString)
                ?: return GenerateAttempt(
                    succeeded = false,
                    httpCode = 200,
                    errorMessage = "Gemini returned an empty edit plan."
                )
            GenerateAttempt(
                succeeded = true,
                httpCode = 200,
                candidateText = candidateText
            )
        }
    }

    private fun discoverAvailableModel(apiKey: String, exclude: Set<String>): String? = runCatching {
        val request = Request.Builder()
            .url(BASE_MODELS_URL)
            .header("x-goog-api-key", apiKey)
            .get()
            .build()
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@use null
            val body = response.body?.string().orEmpty()
            selectBestAvailableModel(body, exclude)
        }
    }.getOrNull()

    internal fun selectBestAvailableModel(listModelsBody: String, exclude: Set<String> = emptySet()): String? =
        runCatching {
            val models = jsonCodec.parseToJsonElement(listModelsBody)
                .jsonObject["models"]?.jsonArray ?: return@runCatching null

            val excludedTokens = listOf("tts", "image", "embedding", "live", "audio", "robotics", "computer-use", "whisper", "veo", "imagen")
            val candidates = models.mapNotNull { elem ->
                val obj = elem.jsonObject
                val fullName = obj["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val modelId = fullName.removePrefix("models/")
                if (modelId in exclude) return@mapNotNull null
                val lower = modelId.lowercase(Locale.US)
                if (!lower.contains("gemini") || excludedTokens.any { lower.contains(it) }) return@mapNotNull null
                val methods = obj["supportedGenerationMethods"]?.jsonArray
                    ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                    ?: return@mapNotNull null
                if ("generateContent" !in methods) return@mapNotNull null
                modelId
            }

            candidates.firstOrNull { it.contains("flash-lite", ignoreCase = true) && !it.contains("preview", ignoreCase = true) }
                ?: candidates.firstOrNull { it.contains("flash", ignoreCase = true) && !it.contains("preview", ignoreCase = true) }
                ?: candidates.firstOrNull { it.contains("flash-lite", ignoreCase = true) }
                ?: candidates.firstOrNull { it.contains("flash", ignoreCase = true) }
                ?: candidates.firstOrNull()
        }.getOrNull()

    internal fun extractErrorMessage(responseBody: String, redactKey: String = ""): String? = runCatching {
        val raw = jsonCodec.parseToJsonElement(responseBody)
            .jsonObject["error"]?.jsonObject
            ?.get("message")?.jsonPrimitive?.contentOrNull
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return@runCatching null
        val sanitized = if (redactKey.isNotBlank()) raw.replace(redactKey, "[REDACTED]") else raw
        sanitized.take(200)
    }.getOrNull()

    fun buildRequestJson(
        userPrompt: String,
        analysis: AiMediaAnalysis,
        hasBackgroundMusic: Boolean
    ): JsonObject {
        val systemText = buildString {
            appendLine("You are an expert mobile video editor AI director for Kryptic Editor.")
            appendLine("Return ONLY a valid JSON object matching the required response schema.")
            appendLine("Rules:")
            appendLine("1. All clip startSec/endSec must stay strictly within [0.0, ${fmt2(analysis.durationSec)}], with endSec - startSec >= 0.35.")
            appendLine("2. Set cropCenterX between 0.0 (left) and 1.0 (right) using the provided face X coordinates so the subject stays framed.")
            appendLine("3. Keep speed between 0.5 and 2.5 (default 1.0).")
            appendLine("4. Align cuts tightly to speech ranges (removing silence dead air) or music beats when requested.")
            appendLine("5. Caption startSec/endSec refer to the FINAL concatenated output timeline starting at 0.0.")
            appendLine("6. Choose aspectRatio strictly from: 9:16, 16:9, 1:1.")
            appendLine("7. Choose colorPreset strictly from: warm_vintage, teal_orange, bw_contrast, none.")
            appendLine("8. Set musicVolume between 0.0 and 1.0 (0.0 if no background music is attached).")
        }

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

        val userDataText = buildString {
            appendLine("USER EDIT REQUEST: ${userPrompt.trim().ifBlank { "Create a clean, engaging edit removing dead air." }}")
            appendLine("SOURCE VIDEO: duration=${fmt2(analysis.durationSec)}s, resolution=${analysis.width}x${analysis.height}, hasAudio=${analysis.hasAudio}")
            appendLine("BACKGROUND MUSIC ATTACHED: $hasBackgroundMusic")
            appendLine("SILENCE RANGES (sec): [$silenceJson]")
            appendLine("SPEECH RANGES (sec): [$speechJson]")
            appendLine("BEAT TIMESTAMPS (sec): [$beatsJson]")
            appendLine("FACE CENTER X TIMELINE (time:0.0-1.0): [$facesJson]")
        }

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
                    })
                })
            })
            putJsonObject("generationConfig") {
                put("temperature", 0.35)
                put("responseMimeType", "application/json")
                put("responseSchema", buildResponseSchema())
            }
        }
    }

    private fun buildResponseSchema(): JsonObject = buildJsonObject {
        put("type", "OBJECT")
        put("required", JsonArray(listOf("clips", "captions", "aspectRatio", "colorPreset", "musicVolume").map { JsonPrimitive(it) }))
        putJsonObject("properties") {
            putJsonObject("clips") {
                put("type", "ARRAY")
                putJsonObject("items") {
                    put("type", "OBJECT")
                    put("required", JsonArray(listOf("startSec", "endSec", "cropCenterX", "speed").map { JsonPrimitive(it) }))
                    putJsonObject("properties") {
                        putJsonObject("startSec") { put("type", "NUMBER") }
                        putJsonObject("endSec") { put("type", "NUMBER") }
                        putJsonObject("cropCenterX") { put("type", "NUMBER") }
                        putJsonObject("speed") { put("type", "NUMBER") }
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
            putJsonObject("musicVolume") {
                put("type", "NUMBER")
            }
        }
    }

    internal fun extractCandidateText(responseBody: String): String? = runCatching {
        val root = jsonCodec.parseToJsonElement(responseBody).jsonObject
        val candidates = root["candidates"]?.jsonArray ?: return@runCatching null
        val first = candidates.firstOrNull()?.jsonObject ?: return@runCatching null
        val parts = first["content"]?.jsonObject?.get("parts")?.jsonArray ?: return@runCatching null
        parts.firstNotNullOfOrNull { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull }
    }.getOrNull()

    fun parseAndSanitizePlan(
        rawPlanJson: String,
        videoDurationSec: Double,
        hasBackgroundMusic: Boolean
    ): AiEditPlan {
        val safeDur = videoDurationSec.coerceAtLeast(0.5)
        val cleaned = rawPlanJson
            .trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()

        val decoded = jsonCodec.decodeFromString(AiEditPlan.serializer(), cleaned)

        val sanitizedClips = decoded.clips
            .mapNotNull { clip ->
                val start = clip.startSec.coerceIn(0.0, (safeDur - 0.25).coerceAtLeast(0.0))
                val end = clip.endSec.coerceIn(start + 0.25, safeDur)
                if (end - start < 0.25) return@mapNotNull null
                AiClipPlan(
                    startSec = round2(start),
                    endSec = round2(end),
                    cropCenterX = round2(clip.cropCenterX.coerceIn(0.0, 1.0)),
                    speed = round2(clip.speed.coerceIn(0.5, 2.5))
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

        val totalOutputSec = sanitizedClips.sumOf { (it.endSec - it.startSec) / it.speed }
            .coerceAtLeast(0.5)

        val sanitizedCaptions = decoded.captions
            .mapNotNull { cap ->
                val text = cap.text.replace('\r', ' ').replace('\n', ' ').trim()
                if (text.isEmpty()) return@mapNotNull null
                val start = cap.startSec.coerceIn(0.0, (totalOutputSec - 0.2).coerceAtLeast(0.0))
                val end = cap.endSec.coerceIn(start + 0.2, totalOutputSec)
                if (end <= start) return@mapNotNull null
                AiCaptionPlan(
                    startSec = round2(start),
                    endSec = round2(end),
                    text = text.take(120)
                )
            }
            .sortedBy { it.startSec }
            .take(40)

        val aspect = decoded.aspectRatio.trim().takeIf { it in validAspectRatios } ?: "9:16"
        val preset = decoded.colorPreset.trim().lowercase(Locale.US)
            .takeIf { it in validColorPresets } ?: "none"
        val musicVol = if (hasBackgroundMusic) {
            round2(decoded.musicVolume.coerceIn(0.0, 1.0))
        } else {
            0.0
        }

        return AiEditPlan(
            clips = sanitizedClips,
            captions = sanitizedCaptions,
            aspectRatio = aspect,
            colorPreset = preset,
            musicVolume = musicVol
        )
    }

    private fun fmt2(value: Double): String = String.format(Locale.US, "%.2f", value)
    private fun round2(value: Double): Double = fmt2(value).toDoubleOrNull() ?: value
}

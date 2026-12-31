package com.example.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.AiProvider
import com.example.model.AiProviderUsageSnapshot
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Headers
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import kotlin.math.roundToInt

private val Context.aiUsageDataStore by preferencesDataStore(name = "kryptic_ai_usage")

/**
 * Tracks real provider rate-limit window percentages (from HTTP headers like Groq/OpenAI)
 * alongside daily on-device request/token/audio counters and cache hits saved.
 * Never fabricates exact account billing balances — daily % is clearly labeled estimated.
 */
object AiUsageTracker {

    private data class DailyTotals(
        val dateKey: String,
        val requests: Int = 0,
        val tokens: Long = 0L,
        val audioSec: Double = 0.0,
        val cacheHits: Int = 0
    )

    private val jsonCodec = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val _liveSnapshots = MutableStateFlow<Map<AiProvider, AiProviderUsageSnapshot>>(emptyMap())
    val liveSnapshots: StateFlow<Map<AiProvider, AiProviderUsageSnapshot>> = _liveSnapshots.asStateFlow()

    private val durationPartRegex = Regex("""(\d+(?:\.\d+)?)(ms|h|m|s)""", RegexOption.IGNORE_CASE)

    private fun todayUtcKey(): String = LocalDate.now(ZoneOffset.UTC).toString()

    private fun datePref(p: AiProvider): Preferences.Key<String> = stringPreferencesKey("usage_date_${p.id}")
    private fun reqPref(p: AiProvider): Preferences.Key<Int> = intPreferencesKey("usage_req_${p.id}")
    private fun tokPref(p: AiProvider): Preferences.Key<Long> = longPreferencesKey("usage_tok_${p.id}")
    private fun audioPref(p: AiProvider): Preferences.Key<Double> = doublePreferencesKey("usage_audio_${p.id}")
    private fun cachePref(p: AiProvider): Preferences.Key<Int> = intPreferencesKey("usage_cache_${p.id}")

    internal fun parseResetDurationSeconds(raw: String?): Long? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        text.toLongOrNull()?.let { return it.coerceAtLeast(0L) }
        text.toDoubleOrNull()?.let { return it.toLong().coerceAtLeast(0L) }
        var totalSec = 0.0
        var matched = false
        durationPartRegex.findAll(text).forEach { m ->
            matched = true
            val value = m.groupValues[1].toDoubleOrNull() ?: 0.0
            totalSec += when (m.groupValues[2].lowercase(Locale.US)) {
                "h" -> value * 3600.0
                "m" -> value * 60.0
                "ms" -> value / 1000.0
                else -> value
            }
        }
        return if (matched) totalSec.toLong().coerceAtLeast(0L) else null
    }

    internal fun extractRateLimitHeaders(
        provider: AiProvider,
        headers: Headers
    ): AiProviderUsageSnapshot? {
        val limTok = headers["x-ratelimit-limit-tokens"]?.toLongOrNull()
        val remTok = headers["x-ratelimit-remaining-tokens"]?.toLongOrNull()
        val rstTok = parseResetDurationSeconds(headers["x-ratelimit-reset-tokens"])

        val limReq = headers["x-ratelimit-limit-requests"]?.toLongOrNull()
        val remReq = headers["x-ratelimit-remaining-requests"]?.toLongOrNull()
        val rstReq = parseResetDurationSeconds(headers["x-ratelimit-reset-requests"])

        val tokUsedPct = if (limTok != null && limTok > 0L && remTok != null) {
            (((limTok - remTok).toDouble() / limTok.toDouble()) * 100.0).roundToInt().coerceIn(0, 100)
        } else null
        val reqUsedPct = if (limReq != null && limReq > 0L && remReq != null) {
            (((limReq - remReq).toDouble() / limReq.toDouble()) * 100.0).roundToInt().coerceIn(0, 100)
        } else null

        if (tokUsedPct == null && reqUsedPct == null) return null

        val useTokensWindow = tokUsedPct != null && (reqUsedPct == null || tokUsedPct >= reqUsedPct)
        val pct = if (useTokensWindow) tokUsedPct else reqUsedPct
        val label = if (useTokensWindow) "Token window" else "Request window"
        val resetSec = if (useTokensWindow) (rstTok ?: rstReq) else (rstReq ?: rstTok)

        return AiProviderUsageSnapshot(
            provider = provider,
            liveWindowUsedPercent = pct,
            liveWindowLabel = label,
            liveResetSeconds = resetSec,
            liveRemainingTokens = remTok,
            liveLimitTokens = limTok,
            liveRemainingRequests = remReq,
            liveLimitRequests = limReq,
            updatedAtMs = System.currentTimeMillis()
        )
    }

    internal fun extractReportedTotalTokens(responseBody: String): Long {
        if (responseBody.isBlank()) return 0L
        return runCatching {
            val root = jsonCodec.parseToJsonElement(responseBody).jsonObject
            // Gemini usageMetadata
            root["usageMetadata"]?.jsonObject?.let { meta ->
                meta["totalTokenCount"]?.jsonPrimitive?.intOrNull?.toLong()?.takeIf { it > 0L }?.let { return@runCatching it }
                val p = meta["promptTokenCount"]?.jsonPrimitive?.intOrNull?.toLong() ?: 0L
                val c = meta["candidatesTokenCount"]?.jsonPrimitive?.intOrNull?.toLong() ?: 0L
                if (p + c > 0L) return@runCatching p + c
            }
            // OpenAI / Groq / Cloudflare / HF / Vercel / Anthropic usage
            root["usage"]?.jsonObject?.let { usage ->
                usage["total_tokens"]?.jsonPrimitive?.intOrNull?.toLong()?.takeIf { it > 0L }?.let { return@runCatching it }
                val p = (usage["prompt_tokens"] ?: usage["input_tokens"])?.jsonPrimitive?.intOrNull?.toLong() ?: 0L
                val c = (usage["completion_tokens"] ?: usage["output_tokens"])?.jsonPrimitive?.intOrNull?.toLong() ?: 0L
                if (p + c > 0L) return@runCatching p + c
            }
            0L
        }.getOrDefault(0L)
    }

    internal fun estimateDailyUsage(
        provider: AiProvider,
        requests: Int,
        tokens: Long,
        audioSec: Double
    ): Pair<Int?, String?> {
        return when (provider) {
            AiProvider.GROQ -> {
                if (audioSec > 0.0) {
                    val pct = ((audioSec / 7200.0) * 100.0).roundToInt().coerceIn(0, 100)
                    pct to "est. of ~2h audio/day"
                } else if (tokens > 0L) {
                    val pct = ((tokens.toDouble() / 100_000.0) * 100.0).roundToInt().coerceIn(0, 100)
                    pct to "est. of ~100k tokens/day"
                } else null to null
            }
            AiProvider.CLOUDFLARE -> {
                if (audioSec > 0.0) {
                    val pct = ((audioSec / (214.0 * 60.0)) * 100.0).roundToInt().coerceIn(0, 100)
                    pct to "est. of ~214 min/day"
                } else if (requests > 0) {
                    val pct = ((requests.toDouble() / 200.0) * 100.0).roundToInt().coerceIn(0, 100)
                    pct to "est. daily neurons"
                } else null to null
            }
            AiProvider.GEMINI -> {
                if (requests > 0) {
                    val pct = ((requests.toDouble() / 250.0) * 100.0).roundToInt().coerceIn(0, 100)
                    pct to "est. of free daily quota"
                } else null to null
            }
            AiProvider.NVIDIA_NIM -> {
                if (requests > 0) {
                    val pct = ((requests.toDouble() / 200.0) * 100.0).roundToInt().coerceIn(0, 100)
                    pct to "est. daily app calls"
                } else null to null
            }
            else -> null to null
        }
    }

    fun recordHeadersOnly(provider: AiProvider, headers: Headers) {
        val headerSnap = extractRateLimitHeaders(provider, headers) ?: return
        val prev = _liveSnapshots.value[provider]
        _liveSnapshots.value = _liveSnapshots.value + (provider to (prev?.copy(
            liveWindowUsedPercent = headerSnap.liveWindowUsedPercent,
            liveWindowLabel = headerSnap.liveWindowLabel,
            liveResetSeconds = headerSnap.liveResetSeconds,
            liveRemainingTokens = headerSnap.liveRemainingTokens ?: prev.liveRemainingTokens,
            liveLimitTokens = headerSnap.liveLimitTokens ?: prev.liveLimitTokens,
            liveRemainingRequests = headerSnap.liveRemainingRequests ?: prev.liveRemainingRequests,
            liveLimitRequests = headerSnap.liveLimitRequests ?: prev.liveLimitRequests,
            updatedAtMs = headerSnap.updatedAtMs
        ) ?: headerSnap))
    }

    suspend fun recordHttpCall(
        context: Context?,
        provider: AiProvider,
        headers: Headers,
        responseBody: String,
        audioDurationSec: Double = 0.0
    ) {
        recordHeadersOnly(provider, headers)
        val tokens = extractReportedTotalTokens(responseBody)
        if (context == null) return
        val today = todayUtcKey()
        runCatching {
            context.aiUsageDataStore.edit { prefs ->
                val sameDay = prefs[datePref(provider)] == today
                val baseReq = if (sameDay) (prefs[reqPref(provider)] ?: 0) else 0
                val baseTok = if (sameDay) (prefs[tokPref(provider)] ?: 0L) else 0L
                val baseAudio = if (sameDay) (prefs[audioPref(provider)] ?: 0.0) else 0.0
                val baseCache = if (sameDay) (prefs[cachePref(provider)] ?: 0) else 0

                prefs[datePref(provider)] = today
                prefs[reqPref(provider)] = baseReq + 1
                prefs[tokPref(provider)] = baseTok + tokens
                prefs[audioPref(provider)] = baseAudio + audioDurationSec.coerceAtLeast(0.0)
                prefs[cachePref(provider)] = baseCache
            }
        }
    }

    suspend fun recordCacheHit(context: Context?, provider: AiProvider) {
        if (context == null) return
        val today = todayUtcKey()
        runCatching {
            context.aiUsageDataStore.edit { prefs ->
                val sameDay = prefs[datePref(provider)] == today
                val baseCache = if (sameDay) (prefs[cachePref(provider)] ?: 0) else 0
                if (!sameDay) {
                    prefs[datePref(provider)] = today
                    prefs[reqPref(provider)] = 0
                    prefs[tokPref(provider)] = 0L
                    prefs[audioPref(provider)] = 0.0
                }
                prefs[cachePref(provider)] = baseCache + 1
            }
        }
    }

    suspend fun resetProviderUsage(context: Context, provider: AiProvider) {
        _liveSnapshots.value = _liveSnapshots.value - provider
        runCatching {
            context.aiUsageDataStore.edit { prefs ->
                prefs.remove(datePref(provider))
                prefs.remove(reqPref(provider))
                prefs.remove(tokPref(provider))
                prefs.remove(audioPref(provider))
                prefs.remove(cachePref(provider))
            }
        }
    }

    fun observeUsageMap(context: Context): Flow<Map<AiProvider, AiProviderUsageSnapshot>> {
        val persistedFlow = context.aiUsageDataStore.data.map { prefs ->
            val today = todayUtcKey()
            AiProvider.entries.associateWith { p ->
                val sameDay = prefs[datePref(p)] == today
                DailyTotals(
                    dateKey = today,
                    requests = if (sameDay) (prefs[reqPref(p)] ?: 0) else 0,
                    tokens = if (sameDay) (prefs[tokPref(p)] ?: 0L) else 0L,
                    audioSec = if (sameDay) (prefs[audioPref(p)] ?: 0.0) else 0.0,
                    cacheHits = if (sameDay) (prefs[cachePref(p)] ?: 0) else 0
                )
            }
        }
        return combine(persistedFlow, liveSnapshots) { persisted, live ->
            AiProvider.entries.associateWith { p ->
                val totals = persisted[p] ?: DailyTotals(todayUtcKey())
                val header = live[p]
                val (estPct, estBasis) = estimateDailyUsage(p, totals.requests, totals.tokens, totals.audioSec)
                AiProviderUsageSnapshot(
                    provider = p,
                    liveWindowUsedPercent = header?.liveWindowUsedPercent,
                    liveWindowLabel = header?.liveWindowLabel,
                    liveResetSeconds = header?.liveResetSeconds,
                    liveRemainingTokens = header?.liveRemainingTokens,
                    liveLimitTokens = header?.liveLimitTokens,
                    liveRemainingRequests = header?.liveRemainingRequests,
                    liveLimitRequests = header?.liveLimitRequests,
                    todayRequests = totals.requests,
                    todayTokens = totals.tokens,
                    todayAudioSec = totals.audioSec,
                    todayCacheHits = totals.cacheHits,
                    estimatedDailyUsedPercent = estPct,
                    estimatedDailyBasis = estBasis,
                    updatedAtMs = header?.updatedAtMs ?: 0L
                )
            }
        }
    }

    suspend fun getSnapshot(context: Context, provider: AiProvider): AiProviderUsageSnapshot =
        observeUsageMap(context).first()[provider] ?: AiProviderUsageSnapshot(provider)
}

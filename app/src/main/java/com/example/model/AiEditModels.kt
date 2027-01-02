package com.example.model

import kotlinx.serialization.Serializable

enum class AiProvider(
    val id: String,
    val displayName: String,
    val baseUrl: String,
    val defaultModelId: String,
    val keyPortalUrl: String,
    val keyPortalLabel: String,
    val keyPlaceholder: String,
    val supportsAudioUpload: Boolean
) {
    GEMINI(
        id = "gemini",
        displayName = "Google Gemini",
        baseUrl = "https://generativelanguage.googleapis.com/v1beta",
        defaultModelId = "auto",
        keyPortalUrl = "https://aistudio.google.com/apikey",
        keyPortalLabel = "Get free key at aistudio.google.com/apikey",
        keyPlaceholder = "AIza…",
        supportsAudioUpload = true
    ),
    OPENAI(
        id = "openai",
        displayName = "OpenAI (ChatGPT)",
        baseUrl = "https://api.openai.com/v1",
        defaultModelId = "gpt-4o-mini",
        keyPortalUrl = "https://platform.openai.com/api-keys",
        keyPortalLabel = "Get key at platform.openai.com/api-keys",
        keyPlaceholder = "sk-…",
        supportsAudioUpload = true
    ),
    CLAUDE(
        id = "claude",
        displayName = "Anthropic (Claude)",
        baseUrl = "https://api.anthropic.com/v1",
        defaultModelId = "claude-haiku-4-5",
        keyPortalUrl = "https://console.anthropic.com/settings/keys",
        keyPortalLabel = "Get key at console.anthropic.com/settings/keys",
        keyPlaceholder = "sk-ant-…",
        supportsAudioUpload = false
    ),
    OPENCODE(
        id = "opencode",
        displayName = "OpenCode",
        baseUrl = "https://opencode.ai/zen/v1",
        defaultModelId = "opencode/big-pickle",
        keyPortalUrl = "https://opencode.ai",
        keyPortalLabel = "Get key at opencode.ai",
        keyPlaceholder = "oc_… or sk-…",
        supportsAudioUpload = false
    ),
    OPENROUTER(
        id = "openrouter",
        displayName = "OpenRouter (100+ Models)",
        baseUrl = "https://openrouter.ai/api/v1",
        defaultModelId = "google/gemini-2.5-flash-lite",
        keyPortalUrl = "https://openrouter.ai/keys",
        keyPortalLabel = "Get key at openrouter.ai/keys",
        keyPlaceholder = "sk-or-…",
        supportsAudioUpload = false
    ),
    GROQ(
        id = "groq",
        displayName = "Groq (Ultra-Fast)",
        baseUrl = "https://api.groq.com/openai/v1",
        defaultModelId = "auto",
        keyPortalUrl = "https://console.groq.com/keys",
        keyPortalLabel = "Get free key at console.groq.com/keys",
        keyPlaceholder = "gsk_…",
        supportsAudioUpload = true
    ),
    CLOUDFLARE(
        id = "cloudflare",
        displayName = "Cloudflare Workers AI",
        baseUrl = "https://api.cloudflare.com/client/v4",
        defaultModelId = "auto",
        keyPortalUrl = "https://dash.cloudflare.com/profile/api-tokens",
        keyPortalLabel = "Free ~214 min/day · Get token at dash.cloudflare.com",
        keyPlaceholder = "Cloudflare API Token…",
        supportsAudioUpload = true
    ),
    HUGGINGFACE(
        id = "huggingface",
        displayName = "Hugging Face Inference",
        baseUrl = "https://router.huggingface.co/v1",
        defaultModelId = "auto",
        keyPortalUrl = "https://huggingface.co/settings/tokens",
        keyPortalLabel = "Free monthly credits · Get token at huggingface.co/settings/tokens",
        keyPlaceholder = "hf_…",
        supportsAudioUpload = true
    ),
    VERCEL_AI(
        id = "vercel",
        displayName = "Vercel AI Gateway",
        baseUrl = "https://ai-gateway.vercel.sh/v1",
        defaultModelId = "auto",
        keyPortalUrl = "https://vercel.com/dashboard/ai-gateway",
        keyPortalLabel = "Free $5 credits/30d · Get key at vercel.com/dashboard/ai-gateway",
        keyPlaceholder = "vck_…",
        supportsAudioUpload = true
    ),
    NVIDIA_NIM(
        id = "nvidia_nim",
        displayName = "NVIDIA NIM",
        baseUrl = "https://integrate.api.nvidia.com/v1",
        defaultModelId = "auto",
        keyPortalUrl = "https://build.nvidia.com/settings/api-keys",
        keyPortalLabel = "Free credits · Get key at build.nvidia.com",
        keyPlaceholder = "nvapi-…",
        supportsAudioUpload = false
    ),
    REQUESTY(
        id = "requesty",
        displayName = "Requesty (300+ Models)",
        baseUrl = "https://router.requesty.ai/v1",
        defaultModelId = "auto",
        keyPortalUrl = "https://app.requesty.ai/api-keys",
        keyPortalLabel = "Get key at app.requesty.ai/api-keys",
        keyPlaceholder = "rqsty-…",
        supportsAudioUpload = false
    ),
    CUSTOM(
        id = "custom",
        displayName = "Custom OpenAI-Compatible",
        baseUrl = "https://api.deepseek.com/v1",
        defaultModelId = "deepseek-chat",
        keyPortalUrl = "https://platform.deepseek.com",
        keyPortalLabel = "Works with DeepSeek, Together AI, Mistral, or Ollama",
        keyPlaceholder = "sk-…",
        supportsAudioUpload = false
    );

    val isOpenAiCompatible: Boolean
        get() = this == OPENAI || this == OPENCODE || this == OPENROUTER ||
            this == GROQ || this == CLOUDFLARE || this == HUGGINGFACE ||
            this == VERCEL_AI || this == NVIDIA_NIM || this == REQUESTY || this == CUSTOM

    val usesWhisperTranscription: Boolean
        get() = this == OPENAI || this == GROQ || this == CLOUDFLARE ||
            this == HUGGINGFACE || this == VERCEL_AI

    val requiresAccountId: Boolean
        get() = this == CLOUDFLARE

    val isFreeTierHighlighted: Boolean
        get() = this == GEMINI || this == GROQ || this == CLOUDFLARE ||
            this == HUGGINGFACE || this == VERCEL_AI || this == NVIDIA_NIM

    val freeTierSummary: String?
        get() = when (this) {
            GROQ -> "Free ~2h audio/day"
            CLOUDFLARE -> "Free ~214 min audio/day"
            HUGGINGFACE -> "Free monthly credits"
            VERCEL_AI -> "Free $5 credits/30d"
            NVIDIA_NIM -> "Free developer credits"
            GEMINI -> "Free tier available"
            else -> null
        }

    val capabilityBadge: String
        get() = if (supportsAudioUpload) "Audio + Tools" else "Director Tools"

    companion object {
        fun fromId(id: String?): AiProvider =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: GEMINI

        fun extractCloudflareAccountId(raw: String?): String? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val fromUrl = Regex("""/accounts/([a-zA-Z0-9_-]+)""").find(trimmed)?.groupValues?.getOrNull(1)
            val candidate = (fromUrl ?: trimmed).trim().trimEnd('/')
            return candidate.takeIf { it.isNotEmpty() && !it.contains("http", ignoreCase = true) && !it.contains("/") }
        }
    }
}

data class AiProviderConfigEntry(
    val hasKey: Boolean = false,
    val keyHint: String? = null,
    val modelId: String,
    val customBaseUrl: String? = null
)

data class AiProviderSettings(
    val selectedProvider: AiProvider = AiProvider.GEMINI,
    val configs: Map<AiProvider, AiProviderConfigEntry> = defaultConfigs(),
    val autoUseOfflineWhisper: Boolean = false,
    val selectedWhisperModel: OfflineWhisperModel = OfflineWhisperModel.SMALL,
    val customEditingRules: String = "",
    val previewPlanBeforeApply: Boolean = false
) {
    fun entryFor(provider: AiProvider): AiProviderConfigEntry =
        configs[provider] ?: AiProviderConfigEntry(
            modelId = provider.defaultModelId,
            customBaseUrl = if (provider == AiProvider.CUSTOM) provider.baseUrl else null
        )

    fun hasKeyFor(provider: AiProvider): Boolean = entryFor(provider).hasKey
    fun hintFor(provider: AiProvider): String? = entryFor(provider).keyHint
    fun modelIdFor(provider: AiProvider): String =
        entryFor(provider).modelId.ifBlank { provider.defaultModelId }

    fun accountIdFor(provider: AiProvider): String? =
        if (provider == AiProvider.CLOUDFLARE) {
            AiProvider.extractCloudflareAccountId(entryFor(provider).customBaseUrl)
        } else {
            null
        }

    fun baseUrlFor(provider: AiProvider): String {
        val raw = when (provider) {
            AiProvider.CUSTOM -> entryFor(provider).customBaseUrl?.trim()?.takeIf { it.isNotEmpty() } ?: provider.baseUrl
            AiProvider.CLOUDFLARE -> {
                val accountId = AiProvider.extractCloudflareAccountId(entryFor(provider).customBaseUrl)
                if (accountId != null) "${provider.baseUrl.trimEnd('/')}/accounts/$accountId/ai/v1"
                else provider.baseUrl
            }
            else -> provider.baseUrl
        }
        return raw.trimEnd('/')
    }

    val hasActiveKey: Boolean get() = hasKeyFor(selectedProvider)
    val activeKeyHint: String? get() = hintFor(selectedProvider)
    val activeModelId: String get() = modelIdFor(selectedProvider)
    val activeBaseUrl: String get() = baseUrlFor(selectedProvider)

    companion object {
        fun defaultConfigs(): Map<AiProvider, AiProviderConfigEntry> =
            AiProvider.entries.associateWith { provider ->
                AiProviderConfigEntry(
                    hasKey = false,
                    keyHint = null,
                    modelId = provider.defaultModelId,
                    customBaseUrl = if (provider == AiProvider.CUSTOM) provider.baseUrl else null
                )
            }
    }
}

data class AiProviderUsageSnapshot(
    val provider: AiProvider,
    val liveWindowUsedPercent: Int? = null,
    val liveWindowLabel: String? = null,
    val liveResetSeconds: Long? = null,
    val liveRemainingTokens: Long? = null,
    val liveLimitTokens: Long? = null,
    val liveRemainingRequests: Long? = null,
    val liveLimitRequests: Long? = null,
    val todayRequests: Int = 0,
    val todayTokens: Long = 0L,
    val todayAudioSec: Double = 0.0,
    val todayCacheHits: Int = 0,
    val estimatedDailyUsedPercent: Int? = null,
    val estimatedDailyBasis: String? = null,
    val updatedAtMs: Long = 0L
) {
    val displayUsedPercent: Int?
        get() = liveWindowUsedPercent ?: estimatedDailyUsedPercent

    val isLivePercent: Boolean
        get() = liveWindowUsedPercent != null

    val hasAnyData: Boolean
        get() = liveWindowUsedPercent != null || todayRequests > 0 || todayTokens > 0L ||
            todayAudioSec > 0.0 || todayCacheHits > 0
}

enum class AiServiceMode {
    MAGIC_EDIT,
    SUBTITLES_ONLY
}

sealed interface AiKeyVerificationState {
    data object Idle : AiKeyVerificationState
    data object Testing : AiKeyVerificationState
    data class Verified(val provider: AiProvider, val message: String) : AiKeyVerificationState
    data class Failed(val message: String) : AiKeyVerificationState
}

@Serializable
data class AiKeyframePlan(
    val property: String = "",
    val timeOffsetSec: Double = 0.0,
    val value: Double = 0.0,
    val easing: String = "ease_in_out"
)

@Serializable
data class AiClipPlan(
    val startSec: Double = 0.0,
    val endSec: Double = 0.0,
    val cropCenterX: Double = 0.5,
    val speed: Double = 1.0,
    val startZoom: Double = 1.0,
    val endZoom: Double = 1.0,
    val fadeInSec: Double = 0.0,
    val fadeOutSec: Double = 0.0,
    val transitionIn: String = "none",
    val transitionDurationSec: Double = 0.0,
    val motionPreset: String = "none",
    val shakeIntensity: Double = 0.0,
    val keyframes: List<AiKeyframePlan> = emptyList()
)

@Serializable
data class AiCaptionPlan(
    val startSec: Double = 0.0,
    val endSec: Double = 0.0,
    val text: String = "",
    val speaker: Int = 1,
    val highlightWords: List<String> = emptyList()
)

@Serializable
data class AiEditPlan(
    val mode: String = "auto",
    val clips: List<AiClipPlan> = emptyList(),
    val captions: List<AiCaptionPlan> = emptyList(),
    val operations: List<AiEditOperation> = emptyList(),
    val aspectRatio: String = "9:16",
    val colorPreset: String = "none",
    val brightness: Double = 0.0,
    val contrast: Double = 1.0,
    val saturation: Double = 1.0,
    val warmth: Double = 0.0,
    val tint: Double = 0.0,
    val highlights: Double = 0.0,
    val shadows: Double = 0.0,
    val sharpen: Double = 0.0,
    val vignette: Double = 0.0,
    val voiceGain: Double = 1.0,
    val musicVolume: Double = 0.25,
    val captionAnimation: String = "none",
    val captionFont: String = "nunito_sans",
    val targetDurationSec: Double? = null
)

@Serializable
data class TimeRangeSec(
    val startSec: Double,
    val endSec: Double
)

@Serializable
data class DetectedFace(
    val centerX: Float,
    val centerY: Float = 0.5f,
    val areaFrac: Float = 0.05f
)

@Serializable
data class FaceSample(
    val timeSec: Double,
    val centerX: Float,
    val centerY: Float = 0.5f,
    val faces: List<DetectedFace> = emptyList()
)

data class CachedAiSrtInfo(
    val mediaSignature: String,
    val cueCount: Int,
    val speakerCount: Int,
    val srtFilePath: String,
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Serializable
data class AiMediaClipDigest(
    val clipId: String,
    val displayName: String,
    val timelineStartSec: Double,
    val timelineEndSec: Double,
    val durationSec: Double,
    val hasAudio: Boolean,
    val isMuted: Boolean = false,
    val rmsDbfs: Double? = null,
    val speechRangeCount: Int = 0,
    val firstSpeechSec: Double? = null,
    val transcriptSnippet: String = "",
    val faceCount: Int = 0,
    val primaryFaceX: Float = 0.5f,
    val primaryFaceY: Float = 0.5f,
    val faceSamples: List<FaceSample> = emptyList(),
    val shotSummary: String = "",
    val isDialogueClip: Boolean = false,
    val sourceUriString: String = "",
    val trimStartSec: Double = 0.0,
    val trimEndSec: Double = 0.0,
    val silenceRanges: List<TimeRangeSec> = emptyList(),
    val speechRanges: List<TimeRangeSec> = emptyList(),
    val beatTimestampsSec: List<Double> = emptyList(),
    val subtitleCues: List<AiCaptionPlan> = emptyList(),
    val audioStartOffsetSec: Double = 0.0
)

enum class OfflineWhisperModel(
    val id: String,
    val displayName: String,
    val shortLabel: String,
    val description: String,
    val dirName: String,
    val hfBaseUrl: String,
    val numMelBins: Int,
    val numDecoderLayers: Int,
    val numHeads: Int,
    val headDim: Int,
    val encoderApproxBytes: Long,
    val encoderMinBytes: Long,
    val decoderApproxBytes: Long,
    val decoderMinBytes: Long,
    val vocabApproxBytes: Long,
    val vocabMinBytes: Long,
    val minRequiredFreeBytes: Long
) {
    BASE(
        id = "whisper_base",
        displayName = "Whisper Base",
        shortLabel = "Base",
        description = "Fastest · ~144 MB · Best for older phones",
        dirName = "ai_models/whisper_base",
        hfBaseUrl = "https://huggingface.co/onnx-community/whisper-base/resolve/main",
        numMelBins = 80,
        numDecoderLayers = 6,
        numHeads = 8,
        headDim = 64,
        encoderApproxBytes = 19_700_000L,
        encoderMinBytes = 14_000_000L,
        decoderApproxBytes = 130_000_000L,
        decoderMinBytes = 90_000_000L,
        vocabApproxBytes = 1_036_584L,
        vocabMinBytes = 800_000L,
        minRequiredFreeBytes = 240_000_000L
    ),
    SMALL(
        id = "whisper_small",
        displayName = "Whisper Small",
        shortLabel = "Small",
        description = "Balanced · ~300 MB · Great accuracy & speed",
        dirName = "ai_models/whisper_small",
        hfBaseUrl = "https://huggingface.co/onnx-community/whisper-small/resolve/main",
        numMelBins = 80,
        numDecoderLayers = 12,
        numHeads = 12,
        headDim = 64,
        encoderApproxBytes = 69_300_000L,
        encoderMinBytes = 50_000_000L,
        decoderApproxBytes = 244_300_000L,
        decoderMinBytes = 180_000_000L,
        vocabApproxBytes = 1_036_584L,
        vocabMinBytes = 800_000L,
        minRequiredFreeBytes = 420_000_000L
    ),
    LARGE_V3_TURBO(
        id = "whisper_large_v3_turbo",
        displayName = "Whisper Large v3 Turbo",
        shortLabel = "Turbo",
        description = "Best · ~760 MB · 4-layer fast decoder (128-mel)",
        dirName = "ai_models/whisper_large_v3_turbo",
        hfBaseUrl = "https://huggingface.co/onnx-community/whisper-large-v3-turbo/resolve/main",
        numMelBins = 128,
        numDecoderLayers = 4,
        numHeads = 20,
        headDim = 64,
        encoderApproxBytes = 445_600_000L,
        encoderMinBytes = 350_000_000L,
        decoderApproxBytes = 350_200_000L,
        decoderMinBytes = 260_000_000L,
        vocabApproxBytes = 1_036_584L,
        vocabMinBytes = 800_000L,
        minRequiredFreeBytes = 920_000_000L
    );

    val approxTotalBytes: Long get() = encoderApproxBytes + decoderApproxBytes + vocabApproxBytes
    val approxTotalMb: Int get() = (approxTotalBytes / (1024L * 1024L)).toInt()
    val variantLabel: String get() = "$displayName (Q4 · Multilingual)"

    companion object {
        fun fromId(id: String?): OfflineWhisperModel =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: SMALL
    }
}

sealed interface OfflineWhisperState {
    data object NotInstalled : OfflineWhisperState
    data class Downloading(
        val progress: Float,
        val bytesRead: Long,
        val totalBytes: Long,
        val currentFileLabel: String = "Whisper",
        val model: OfflineWhisperModel = OfflineWhisperModel.SMALL
    ) : OfflineWhisperState
    data class Ready(
        val sizeBytes: Long,
        val variantLabel: String = OfflineWhisperModel.SMALL.variantLabel,
        val model: OfflineWhisperModel = OfflineWhisperModel.SMALL
    ) : OfflineWhisperState
    data class Error(
        val message: String,
        val model: OfflineWhisperModel = OfflineWhisperModel.SMALL
    ) : OfflineWhisperState
}

enum class AiSubtitleScope(val label: String, val description: String) {
    ALL_SPEAKING_CLIPS(
        label = "All speaking clips",
        description = "Skips silent & ambient B-roll automatically"
    ),
    SELECTED_CLIP_ONLY(
        label = "Selected clip only",
        description = "Subtitles only the active clip"
    )
}

data class AiPlanValidationIssue(
    val opIndex: Int,
    val opName: String,
    val reason: String,
    val wasSkipped: Boolean = true
)

data class AiPendingPlanPreview(
    val prompt: String,
    val plan: AiEditPlan,
    val analysis: AiMediaAnalysis,
    val targetClipId: String,
    val usePatchMode: Boolean,
    val actionLines: List<String>,
    val validationIssues: List<AiPlanValidationIssue> = emptyList(),
    val musicCachePath: String? = null,
    val musicUriString: String? = null,
    val musicDisplayName: String? = null,
    val musicDurationMs: Long = 0L,
    val baseProjectRevision: Long = 0L,
    val operations: List<AiEditOperation> = emptyList(),
    val approvedOpIndices: Set<Int> = operations.indices.toSet(),
    val hasRevisionConflict: Boolean = false,
    val conflictMessage: String? = null,
    val cachedSrtCues: List<AiCaptionPlan> = emptyList()
) {
    fun approvedOperations(): List<AiEditOperation> =
        operations.filterIndexed { idx, _ -> idx in approvedOpIndices }
}

data class AiCopilotTurn(
    val id: String,
    val prompt: String,
    val summary: String,
    val appliedCount: Int = 0,
    val skippedCount: Int = 0,
    val timestampMs: Long = System.currentTimeMillis(),
    val isError: Boolean = false
)

data class AiMediaAnalysis(
    val durationSec: Double,
    val width: Int,
    val height: Int,
    val hasAudio: Boolean,
    val silenceRanges: List<TimeRangeSec>,
    val speechRanges: List<TimeRangeSec>,
    val beatTimestampsSec: List<Double>,
    val faceSamples: List<FaceSample>,
    val audioMp3Base64: String? = null,
    val audioMp3Bytes: ByteArray? = null,
    val spokenTranscript: String? = null,
    val fineSpeechWindows: List<TimeRangeSec> = emptyList(),
    val detectedSpeakerCount: Int = 1,
    val usedCachedSrt: Boolean = false,
    val safeZonePresetLabel: String? = null,
    val rawPcmBytes: ByteArray? = null,
    val pcmSampleRateHz: Int = 16_000,
    val videoPath: String? = null,
    val timelineSnapshotSummary: String? = null,
    val isTimelineEdited: Boolean = false,
    val clipDigests: List<AiMediaClipDigest> = emptyList(),
    val customEditingRules: String = "",
    val copilotHistory: List<String> = emptyList(),
    val audioStartOffsetSec: Double = 0.0
)

enum class AiMagicPreset(
    val label: String,
    val subtitle: String,
    val prompt: String
) {
    VIRAL_REEL(
        label = "Viral 9:16",
        subtitle = "Cuts · Face track · Captions",
        prompt = "Create a punchy vertical 9:16 reel with natural cuts removing dead air, face-centered framing, alternating punch-in zooms, 2-4 word energetic captions for real spoken words, and teal_orange color grading."
    ),
    DOCUMENTARY(
        label = "Documentary",
        subtitle = "B-roll V2 · J/L fades · Level",
        prompt = "Edit as a clean documentary sequence: keep interview A-roll on V1, move muted B-roll overlays to V2 with smooth J/L crossfades, add a crisp lower-third title for the speaker, normalize speech loudness, and keep natural film color."
    ),
    REMOVE_SILENCES(
        label = "Talking Head",
        subtitle = "Trim pauses · Cut retakes",
        prompt = "Keep all active speech segments cleanly without mid-word chops, cut dead pauses and obvious failed retakes (keep the final clean take), use subtle 1.0x/1.14x punch-ins around key points, center on faces, and normalize audio."
    ),
    PODCAST(
        label = "Podcast",
        subtitle = "Multi-speaker · Clean audio",
        prompt = "Cut as a clean multi-speaker podcast highlight: keep natural pacing at 1.0x, color-code speakers in subtitles, pan smoothly to the active speaker with face tracking, and normalize audio levels."
    ),
    BEAT_SYNC(
        label = "Beat Sync",
        subtitle = "Rhythmic cuts · Warm grade",
        prompt = "Cut a rhythmic montage aligned closely to the detected music beat timestamps with subtle speed variation (1.0x-1.25x), centered subject framing, warm_vintage color grading, and balanced musicVolume."
    ),
    AUDIO_CAPTIONS_CLEAN(
        label = "Audio & Subs",
        subtitle = "Normalize · Safe-zone subs",
        prompt = "Keep existing cuts untouched (mode: patch). Normalize audio loudness across clips, soften start/end fades, and style subtitles cleanly inside the active safe zone with speaker colors."
    )
}

sealed interface AiMagicEditState {
    data object Idle : AiMagicEditState
    data class Running(val progress: Float, val stage: String) : AiMagicEditState
    data class Completed(val plan: AiEditPlan) : AiMagicEditState
    data class Failed(val message: String) : AiMagicEditState
}

sealed interface AiSubtitlesState {
    data object Idle : AiSubtitlesState
    data class Running(val progress: Float, val stage: String) : AiSubtitlesState
    data class Completed(
        val cueCount: Int,
        val speakerCount: Int,
        val usedCache: Boolean,
        val subtitledClipCount: Int = 1,
        val skippedClipCount: Int = 0
    ) : AiSubtitlesState
    data class Failed(val message: String) : AiSubtitlesState
}

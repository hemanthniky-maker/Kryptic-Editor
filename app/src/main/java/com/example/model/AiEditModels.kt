package com.example.model

import kotlinx.serialization.Serializable

enum class AiProvider(
    val id: String,
    val displayName: String,
    val defaultModelId: String,
    val keyPortalUrl: String,
    val keyPortalLabel: String,
    val keyPlaceholder: String
) {
    GEMINI(
        id = "gemini",
        displayName = "Google Gemini",
        defaultModelId = "gemini-3.1-flash-lite",
        keyPortalUrl = "https://aistudio.google.com/apikey",
        keyPortalLabel = "Get free key at aistudio.google.com/apikey",
        keyPlaceholder = "AIza…"
    ),
    OPENCODE(
        id = "opencode",
        displayName = "OpenCode",
        defaultModelId = "opencode/big-pickle",
        keyPortalUrl = "https://opencode.ai/auth",
        keyPortalLabel = "Get key at opencode.ai/auth",
        keyPlaceholder = "oc_… or sk-…"
    );

    companion object {
        fun fromId(id: String?): AiProvider =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: GEMINI
    }
}

data class AiProviderSettings(
    val selectedProvider: AiProvider = AiProvider.GEMINI,
    val hasGeminiKey: Boolean = false,
    val geminiKeyHint: String? = null,
    val geminiModelId: String = AiProvider.GEMINI.defaultModelId,
    val hasOpenCodeKey: Boolean = false,
    val openCodeKeyHint: String? = null,
    val openCodeModelId: String = AiProvider.OPENCODE.defaultModelId
) {
    fun hasKeyFor(provider: AiProvider): Boolean = when (provider) {
        AiProvider.GEMINI -> hasGeminiKey
        AiProvider.OPENCODE -> hasOpenCodeKey
    }

    fun hintFor(provider: AiProvider): String? = when (provider) {
        AiProvider.GEMINI -> geminiKeyHint
        AiProvider.OPENCODE -> openCodeKeyHint
    }

    fun modelIdFor(provider: AiProvider): String = when (provider) {
        AiProvider.GEMINI -> geminiModelId.ifBlank { AiProvider.GEMINI.defaultModelId }
        AiProvider.OPENCODE -> openCodeModelId.ifBlank { AiProvider.OPENCODE.defaultModelId }
    }

    val hasActiveKey: Boolean get() = hasKeyFor(selectedProvider)
    val activeKeyHint: String? get() = hintFor(selectedProvider)
    val activeModelId: String get() = modelIdFor(selectedProvider)
}

@Serializable
data class AiClipPlan(
    val startSec: Double,
    val endSec: Double,
    val cropCenterX: Double = 0.5,
    val speed: Double = 1.0,
    val startZoom: Double = 1.0,
    val endZoom: Double = 1.0,
    val fadeInSec: Double = 0.0,
    val fadeOutSec: Double = 0.0
)

@Serializable
data class AiCaptionPlan(
    val startSec: Double,
    val endSec: Double,
    val text: String
)

@Serializable
data class AiEditPlan(
    val clips: List<AiClipPlan> = emptyList(),
    val captions: List<AiCaptionPlan> = emptyList(),
    val aspectRatio: String = "9:16",
    val colorPreset: String = "none",
    val brightness: Double = 0.0,
    val contrast: Double = 1.0,
    val saturation: Double = 1.0,
    val warmth: Double = 0.0,
    val voiceGain: Double = 1.0,
    val musicVolume: Double = 0.25
)

data class TimeRangeSec(
    val startSec: Double,
    val endSec: Double
)

data class FaceSample(
    val timeSec: Double,
    val centerX: Float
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
    val spokenTranscript: String? = null
)

enum class AiMagicPreset(
    val label: String,
    val prompt: String
) {
    VIRAL_REEL(
        label = "Viral 9:16 Reel + Captions",
        prompt = "Create a punchy vertical 9:16 reel with tight cuts removing dead air, face-centered framing, crisp energetic captions for key moments, and teal_orange color grading."
    ),
    REMOVE_SILENCES(
        label = "Remove Silences",
        prompt = "Keep all active speech segments tightly trimmed with zero silence gaps, keep natural 1.0x speed, preserve framing around detected faces, and use no color filter."
    ),
    BEAT_SYNC(
        label = "Beat-Sync Montage",
        prompt = "Cut a rhythmic montage aligned closely to the detected music beat timestamps with subtle speed variation (1.0x-1.25x), centered subject framing, warm_vintage color grading, and balanced musicVolume."
    )
}

sealed interface AiMagicEditState {
    data object Idle : AiMagicEditState
    data class Running(val progress: Float, val stage: String) : AiMagicEditState
    data class Completed(val plan: AiEditPlan) : AiMagicEditState
    data class Failed(val message: String) : AiMagicEditState
}

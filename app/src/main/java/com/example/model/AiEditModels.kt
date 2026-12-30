package com.example.model

import kotlinx.serialization.Serializable

@Serializable
data class AiClipPlan(
    val startSec: Double,
    val endSec: Double,
    val cropCenterX: Double = 0.5,
    val speed: Double = 1.0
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
    val faceSamples: List<FaceSample>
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
    data class Completed(val outputPath: String, val plan: AiEditPlan) : AiMagicEditState
    data class Failed(val message: String) : AiMagicEditState
}

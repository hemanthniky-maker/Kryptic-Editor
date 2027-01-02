package com.example.data

import com.example.model.AiCaptionPlan
import com.example.model.AiMediaClipDigest
import com.example.model.EditorAudioTrack
import com.example.model.EditorClip
import com.example.model.EditorProject
import com.example.model.EditorTrackType
import com.example.model.MediaAssetType
import com.example.model.SafeZonePreset
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

enum class AiRequestComplexity {
    SIMPLE_PATCH,
    COMPLEX_MULTI_STAGE
}

/**
 * Produces a compact, minified, delta-only JSON snapshot of the project timeline
 * optimized for free-tier / low-token LLM APIs (~50-65% fewer tokens than prose summaries).
 */
object AiTimelineInspector {

    private const val APPROX_CHARS_PER_TOKEN = 4
    private const val DEFAULT_TRANSCRIPT_TOKEN_BUDGET = 1500
    private const val GAP_THRESHOLD_MS = 60L
    private const val OVERLAP_THRESHOLD_MS = 25L

    private val subtitleIntentRegex = Regex(
        """\b(subtitles?|captions?|transcript|retakes?|words?|speaker|dialogue|typo|spelling|quotes?|text\s+overlays?|lower[\s-]?third|srt)\b""",
        RegexOption.IGNORE_CASE
    )

    private val complexIntentRegex = Regex(
        """\b(reel|montage|b[\s-]?roll|energetic|beat\s*sync|documentary|highlights?|viral|story|sequence|rough\s*cut|full\s*edit|music|transition|cuts?\s+and|\d+\s*(s|sec|seconds?)\s+(reel|edit|video|short))\b""",
        RegexOption.IGNORE_CASE
    )

    private val simpleOnlyIntentRegex = Regex(
        """^\s*(make|set|change|apply|turn|fix|adjust|increase|decrease|boost|lower|mute|unmute|rename|color|grade)\b.{0,80}$""",
        RegexOption.IGNORE_CASE
    )

    fun shouldIncludeFullSubtitles(userPrompt: String): Boolean {
        if (userPrompt.isBlank()) return false
        return subtitleIntentRegex.containsMatchIn(userPrompt)
    }

    /**
     * Routes simple single-intent edits (e.g., "Make subtitles yellow", "Apply teal_orange color")
     * onto the fast 1-LLM-call patch path, and complex multi-step requests onto the staged pipeline.
     */
    fun classifyRequestComplexity(
        userPrompt: String,
        project: EditorProject? = null,
        hasMusic: Boolean = false
    ): AiRequestComplexity {
        val clean = userPrompt.trim()
        if (clean.isEmpty()) return AiRequestComplexity.SIMPLE_PATCH
        val hasComplexKeyword = complexIntentRegex.containsMatchIn(clean)
        val hasTargetDuration = Regex("""\b\d{1,3}\s*(s|sec|secs|seconds?)\b""", RegexOption.IGNORE_CASE)
            .containsMatchIn(clean)
        val multiActionConnectors = clean.split(Regex("""\b(and|with|plus|then|also)\b|,""", RegexOption.IGNORE_CASE))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .size
        val clipCount = project?.clips?.size ?: 1
        return when {
            hasTargetDuration && (hasComplexKeyword || clipCount > 1) -> AiRequestComplexity.COMPLEX_MULTI_STAGE
            hasComplexKeyword && (multiActionConnectors >= 2 || hasMusic || clipCount > 1) -> AiRequestComplexity.COMPLEX_MULTI_STAGE
            multiActionConnectors >= 4 && clipCount > 1 -> AiRequestComplexity.COMPLEX_MULTI_STAGE
            simpleOnlyIntentRegex.matches(clean) && !hasComplexKeyword -> AiRequestComplexity.SIMPLE_PATCH
            else -> AiRequestComplexity.SIMPLE_PATCH
        }
    }

    fun buildCompactJsonSnapshot(
        project: EditorProject,
        safeZonePreset: SafeZonePreset = SafeZonePreset.OFF,
        clipDigests: List<AiMediaClipDigest> = emptyList(),
        userPrompt: String = "",
        includeSubtitlesOverride: Boolean? = null,
        includeDefaultFields: Boolean = false
    ): String {
        val includeFullSubs = includeSubtitlesOverride ?: shouldIncludeFullSubtitles(userPrompt)
        val digestByClipId = clipDigests.associateBy { it.clipId }
        val primaryVideoTrackId = project.tracks
            .filter { it.type == EditorTrackType.VIDEO }
            .minByOrNull { it.orderIndex }?.id
            ?: EditorClip.DEFAULT_VIDEO_TRACK_ID

        val root = JSONObject()

        // 1. Project metadata
        val fpsValue = project.clips.firstOrNull { !it.isImage && it.fps > 1f }?.fps
            ?: project.mediaAssets.firstOrNull { it.mediaType == MediaAssetType.VIDEO && it.fps > 1f }?.fps
            ?: 30f
        val projObj = JSONObject().apply {
            put("revision", project.revision)
            put("aspectRatio", project.aspectRatio.label)
            put("totalDurationSec", round2(project.totalDurationMs / 1000.0))
            if (includeDefaultFields || safeZonePreset != SafeZonePreset.OFF) {
                put("safeZone", safeZonePreset.label)
            }
            put("fps", round1(fpsValue.toDouble()))
        }
        root.put("project", projObj)

        // 2. ALL tracks including empty tracks
        val tracksArr = JSONArray()
        project.tracks.sortedWith(compareBy({ it.type.ordinal }, { it.orderIndex })).forEach { tr ->
            val obj = JSONObject().apply {
                put("id", tr.id)
                put("name", tr.name)
                put("type", tr.type.name.lowercase(Locale.US))
                put("orderIndex", tr.orderIndex)
                if (includeDefaultFields || tr.locked) put("locked", tr.locked)
                if (includeDefaultFields || tr.muted) put("muted", tr.muted)
                if (includeDefaultFields || !tr.visible) put("visible", tr.visible)
            }
            tracksArr.put(obj)
        }
        root.put("tracks", tracksArr)

        // 3. Media assets with inferred role
        val clipsByAsset = project.clips.groupBy { it.assetId }
        val audiosByAsset = project.audioTracks.groupBy { it.assetId }
        val assetsArr = JSONArray()
        project.mediaAssets.forEach { asset ->
            val digestRms = clipsByAsset[asset.assetId]
                ?.firstNotNullOfOrNull { digestByClipId[it.id]?.rmsDbfs }
            val effectiveRms = asset.rmsDbfs ?: digestRms
            val isDialogue = clipsByAsset[asset.assetId]
                ?.any { digestByClipId[it.id]?.isDialogueClip == true } == true
            val audioRefs = audiosByAsset[asset.assetId].orEmpty()
            val role = when {
                asset.mediaType == MediaAssetType.AUDIO -> {
                    val lower = asset.displayName.lowercase(Locale.US)
                    when {
                        audioRefs.any { it.duckUnderSpeech } || lower.contains("music") || lower.contains("bgm") || asset.durationMs >= 10_000L -> "music"
                        else -> "sfx"
                    }
                }
                asset.mediaType == MediaAssetType.IMAGE -> "broll"
                isDialogue -> "dialogue"
                asset.hasAudio && effectiveRms != null && effectiveRms > -42.0 &&
                    clipsByAsset[asset.assetId]?.any { it.trackId == primaryVideoTrackId } == true -> "dialogue"
                else -> "broll"
            }
            val obj = JSONObject().apply {
                put("assetId", asset.assetId)
                put("displayName", asset.displayName.take(48))
                put("mediaType", asset.mediaType.name.lowercase(Locale.US))
                put("durationSec", round2(asset.durationMs / 1000.0))
                if (asset.width > 0) put("width", asset.width)
                if (asset.height > 0) put("height", asset.height)
                if (includeDefaultFields || asset.hasAudio) put("hasAudio", asset.hasAudio)
                if (effectiveRms != null && effectiveRms.isFinite()) put("rmsDbfs", round1(effectiveRms))
                if (includeDefaultFields || !asset.isAvailable) put("isAvailable", asset.isAvailable)
                put("role", role)
            }
            assetsArr.put(obj)
        }
        root.put("mediaAssets", assetsArr)

        // 4. Placed video/image clips (omit default values to save tokens)
        val clipsArr = JSONArray()
        val sortedClips = project.clips.sortedWith(compareBy({ it.trackId }, { it.timelineStartMs }))
        sortedClips.forEach { c ->
            val obj = JSONObject().apply {
                put("id", c.id)
                c.assetId?.let { put("assetId", it) }
                put("trackId", c.trackId)
                put("timelineStartSec", round2(c.timelineStartMs / 1000.0))
                put("timelineEndSec", round2(c.timelineEndMs / 1000.0))
                if (includeDefaultFields || c.trimStartMs > 0L) put("trimStartSec", round2(c.trimStartMs / 1000.0))
                if (includeDefaultFields || c.trimEndMs != c.sourceDurationMs) put("trimEndSec", round2(c.trimEndMs / 1000.0))
                if (includeDefaultFields || abs(c.speed - 1f) > 0.005f) put("speed", round2(c.speed.toDouble()))
                if (includeDefaultFields || c.isReversed) put("isReversed", c.isReversed)
                if (includeDefaultFields || c.muted) put("muted", c.muted)
                if (includeDefaultFields || abs(c.volume - 1f) > 0.01f) put("volume", round2(c.volume.toDouble()))
                if (includeDefaultFields || abs(c.scale - 1f) > 0.005f) put("scale", round2(c.scale.toDouble()))
                if (includeDefaultFields || abs(c.offsetXFraction) > 0.005f) put("offsetX", round2(c.offsetXFraction.toDouble()))
                if (includeDefaultFields || abs(c.offsetYFraction) > 0.005f) put("offsetY", round2(c.offsetYFraction.toDouble()))
                val transName = c.transitionInType.name.lowercase(Locale.US)
                if (includeDefaultFields || transName != "none") put("transitionIn", transName)
                val colorName = c.colorGrade.presetName.lowercase(Locale.US)
                if (includeDefaultFields || colorName != "original") put("colorPreset", c.colorGrade.presetName)
                val hasKfs = c.keyframes.values.any { it.isNotEmpty() }
                if (includeDefaultFields || hasKfs) put("hasKeyframes", hasKfs)
                c.linkGroupId?.takeIf { it.isNotBlank() }?.let { put("linkGroupId", it) }
            }
            clipsArr.put(obj)
        }
        root.put("clips", clipsArr)

        // 5. Audio clips
        val audioArr = JSONArray()
        project.audioTracks.sortedWith(compareBy({ it.trackId }, { it.startOffsetMs })).forEach { a ->
            val obj = JSONObject().apply {
                put("id", a.id)
                a.assetId?.let { put("assetId", it) }
                put("trackId", a.trackId)
                put("startSec", round2(a.startOffsetMs / 1000.0))
                put("endSec", round2(a.timelineEndMs / 1000.0))
                if (includeDefaultFields || abs(a.volume - 1f) > 0.01f) put("volume", round2(a.volume.toDouble()))
                if (includeDefaultFields || a.muted) put("muted", a.muted)
                if (includeDefaultFields || a.duckUnderSpeech) put("duckUnderSpeech", a.duckUnderSpeech)
                if (includeDefaultFields || a.fadeInMs > 0L) put("fadeInSec", round2(a.fadeInMs / 1000.0))
                if (includeDefaultFields || a.fadeOutMs > 0L) put("fadeOutSec", round2(a.fadeOutMs / 1000.0))
            }
            audioArr.put(obj)
        }
        root.put("audioClips", audioArr)

        // 6. Non-subtitle text overlays
        val textsArr = JSONArray()
        project.textOverlays.filter { !it.isSubtitle }.sortedBy { it.startMs }.forEach { ov ->
            val obj = JSONObject().apply {
                put("id", ov.id)
                put("trackId", ov.trackId)
                put("startSec", round2(ov.startMs / 1000.0))
                put("endSec", round2(ov.endMs / 1000.0))
                put("x", round2(ov.normalizedX.toDouble()))
                put("y", round2(ov.normalizedY.toDouble()))
                put("text", ov.text.take(80))
                if (includeDefaultFields || ov.speakerId > 1) put("speakerId", ov.speakerId)
                put("fontKey", ov.fontKey)
                val anim = ov.animationStyle.id
                if (includeDefaultFields || anim != "none") put("animationStyle", anim)
            }
            textsArr.put(obj)
        }
        root.put("texts", textsArr)

        // 7. Subtitles: full objects only when prompt mentions subtitles/transcript, else compact summary
        val subs = project.textOverlays.filter { it.isSubtitle }.sortedBy { it.startMs }
        if (includeFullSubs) {
            val subsArr = JSONArray()
            subs.take(80).forEach { s ->
                val obj = JSONObject().apply {
                    put("id", s.id)
                    put("trackId", s.trackId)
                    put("startSec", round2(s.startMs / 1000.0))
                    put("endSec", round2(s.endMs / 1000.0))
                    put("x", round2(s.normalizedX.toDouble()))
                    put("y", round2(s.normalizedY.toDouble()))
                    put("text", s.text.replace('\n', ' ').take(72))
                    if (includeDefaultFields || s.speakerId > 1) put("speakerId", s.speakerId)
                    put("fontKey", s.fontKey)
                    val anim = s.animationStyle.id
                    if (includeDefaultFields || anim != "none") put("animationStyle", anim)
                }
                subsArr.put(obj)
            }
            root.put("subtitles", subsArr)
            if (subs.size > 80) root.put("subtitleCount", subs.size)
        } else {
            root.put("subtitleCount", subs.size)
            if (subs.isNotEmpty()) {
                val rangesArr = JSONArray()
                // Coalesce contiguous cues into compact [start,end] ranges (max 24 ranges)
                var curStart = subs.first().startMs
                var curEnd = subs.first().endMs
                val merged = mutableListOf<Pair<Long, Long>>()
                subs.drop(1).forEach { s ->
                    if (s.startMs - curEnd <= 400L) {
                        curEnd = maxOf(curEnd, s.endMs)
                    } else {
                        merged += curStart to curEnd
                        curStart = s.startMs
                        curEnd = s.endMs
                    }
                }
                merged += curStart to curEnd
                merged.take(24).forEach { (st, en) ->
                    rangesArr.put(JSONArray().put(round2(st / 1000.0)).put(round2(en / 1000.0)))
                }
                root.put("subtitleRanges", rangesArr)
            }
        }

        // 8. Diagnostics
        val gapsArr = JSONArray()
        val overlapsArr = JSONArray()
        val clipsByTrack = project.clips.groupBy { it.trackId }
        clipsByTrack.forEach { (trackId, trackClips) ->
            val ordered = trackClips.sortedBy { it.timelineStartMs }
            if (trackId == primaryVideoTrackId && ordered.isNotEmpty() && ordered.first().timelineStartMs > GAP_THRESHOLD_MS) {
                gapsArr.put(JSONObject().apply {
                    put("trackId", trackId)
                    put("startSec", 0.0)
                    put("endSec", round2(ordered.first().timelineStartMs / 1000.0))
                })
            }
            for (i in 0 until ordered.size - 1) {
                val a = ordered[i]
                val b = ordered[i + 1]
                val delta = b.timelineStartMs - a.timelineEndMs
                if (delta > GAP_THRESHOLD_MS) {
                    gapsArr.put(JSONObject().apply {
                        put("trackId", trackId)
                        put("startSec", round2(a.timelineEndMs / 1000.0))
                        put("endSec", round2(b.timelineStartMs / 1000.0))
                    })
                } else if (delta < -OVERLAP_THRESHOLD_MS) {
                    overlapsArr.put(JSONObject().apply {
                        put("trackId", trackId)
                        put("a", a.id)
                        put("b", b.id)
                        put("overlapSec", round2((-delta) / 1000.0))
                    })
                }
            }
        }

        val missingIdsArr = JSONArray()
        val seenMissing = mutableSetOf<String>()
        project.mediaAssets.filter { !it.isAvailable }.forEach { a ->
            if (seenMissing.add(a.assetId)) missingIdsArr.put(a.assetId)
        }
        project.clips.filter { it.isReversed && it.reversedCachePath.isNullOrBlank() }.forEach { c ->
            if (seenMissing.add(c.id)) missingIdsArr.put(c.id)
        }

        val dialogueRanges = project.clips
            .filter { it.trackId == primaryVideoTrackId && it.hasAudio && !it.muted }
            .map { it.timelineStartMs to it.timelineEndMs }
        val unmutedBrollArr = JSONArray()
        project.clips
            .filter { it.trackId != primaryVideoTrackId && !it.isImage && it.hasAudio && !it.muted }
            .forEach { b ->
                val overlapsDialogue = dialogueRanges.any { (ds, de) ->
                    b.timelineStartMs < de && b.timelineEndMs > ds
                }
                if (overlapsDialogue) unmutedBrollArr.put(b.id)
            }

        val diagObj = JSONObject().apply {
            put("gaps", gapsArr)
            put("overlaps", overlapsArr)
            put("missingMediaIds", missingIdsArr)
            put("unmutedBrollIds", unmutedBrollArr)
        }
        root.put("diagnostics", diagObj)

        // org.json.JSONObject.toString() emits strictly minified JSON with no indentation/newlines.
        return root.toString()
    }

    /**
     * Formats transcript cues as compact `start-end text` lines, uniformly sampling if over [maxTokenBudget].
     */
    fun buildCompactTranscript(
        cues: List<AiCaptionPlan>,
        maxTokenBudget: Int = DEFAULT_TRANSCRIPT_TOKEN_BUDGET
    ): String {
        if (cues.isEmpty()) return ""
        val lines = cues.mapNotNull { c ->
            val cleanText = c.text.replace(Regex("""\s+"""), " ").trim()
            if (cleanText.isEmpty()) null
            else {
                val spk = if (c.speaker > 1) "S${c.speaker} " else ""
                "${fmtShort(c.startSec)}-${fmtShort(c.endSec)} $spk$cleanText"
            }
        }
        return sampleLinesToBudget(lines, maxTokenBudget)
    }

    /**
     * Compacts raw transcript text to stay inside [maxTokenBudget] (~4 chars/token) using uniform line sampling.
     */
    fun buildCompactTranscriptFromText(
        rawTranscript: String,
        maxTokenBudget: Int = DEFAULT_TRANSCRIPT_TOKEN_BUDGET
    ): String {
        val lines = rawTranscript.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
        return sampleLinesToBudget(lines, maxTokenBudget)
    }

    private fun sampleLinesToBudget(lines: List<String>, maxTokenBudget: Int): String {
        if (lines.isEmpty()) return ""
        val maxChars = (maxTokenBudget * APPROX_CHARS_PER_TOKEN).coerceAtLeast(240)
        val joined = lines.joinToString("\n")
        if (joined.length <= maxChars) return joined

        val avgLineChars = (joined.length.toDouble() / lines.size.toDouble()).coerceAtLeast(16.0)
        val targetCount = ((maxChars * 0.92) / avgLineChars).toInt().coerceIn(2, lines.size)
        val sampled = mutableListOf<String>()
        for (i in 0 until targetCount) {
            val idx = if (targetCount == 1) 0 else ((i.toLong() * (lines.size - 1)) / (targetCount - 1)).toInt()
            sampled += lines[idx]
        }
        val out = sampled.joinToString("\n")
        return if (out.length <= maxChars) out else out.take(maxChars)
    }

    private fun round2(v: Double): Double = (v * 100.0).roundToInt() / 100.0
    private fun round1(v: Double): Double = (v * 10.0).roundToInt() / 10.0
    private fun fmtShort(v: Double): String = String.format(Locale.US, "%.2f", v)
}

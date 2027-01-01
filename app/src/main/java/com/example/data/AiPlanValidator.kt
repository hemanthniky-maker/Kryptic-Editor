package com.example.data

import com.example.model.AiEditOperation
import com.example.model.AiPlanValidationIssue
import com.example.model.EditorClip
import com.example.model.EditorProject
import com.example.model.EditorTrackType
import com.example.model.SafeZoneGeometry
import com.example.model.SafeZonePreset
import java.util.Locale
import kotlin.math.abs

data class AiPlanValidationResult(
    val validOps: List<AiEditOperation>,
    val issues: List<AiPlanValidationIssue>,
    val actionLines: List<String>
)

/**
 * Deterministic pre-apply validator & human-readable diff builder for AI edit operations.
 * Checks track locks, clip/text/audio IDs, finite numeric bounds, speed/trim sanity,
 * and active safe zone compliance before mutating the user's timeline.
 */
object AiPlanValidator {

    val supportedOps = setOf(
        "set_aspect_ratio",
        "split_clip",
        "trim_clip",
        "delete_clip",
        "reorder_clip",
        "set_clip_speed",
        "set_transform",
        "add_keyframe",
        "apply_motion_preset",
        "set_transition",
        "set_fades",
        "set_color",
        "add_text",
        "update_text",
        "delete_text",
        "style_subtitles",
        "edit_subtitle",
        "set_audio",
        // Extended NLE & multi-track tools
        "place_broll",
        "move_to_track",
        "duplicate_clip",
        "close_gaps",
        "reverse_clip",
        "detach_audio",
        "place_audio_sfx",
        "freeze_frame",
        "normalize_audio",
        "apply_face_pan"
    )

    fun validate(
        project: EditorProject,
        operations: List<AiEditOperation>,
        safeZonePreset: SafeZonePreset = SafeZonePreset.OFF
    ): AiPlanValidationResult {
        val valid = mutableListOf<AiEditOperation>()
        val issues = mutableListOf<AiPlanValidationIssue>()
        val actions = mutableListOf<String>()

        val lockedTrackIds = project.tracks.filter { it.locked }.map { it.id }.toSet()
        val sortedClips = project.clips.sortedBy { it.timelineStartMs }
        val nonSubTexts = project.textOverlays.filter { !it.isSubtitle }.sortedBy { it.startMs }
        val subTexts = project.textOverlays.filter { it.isSubtitle }.sortedBy { it.startMs }
        val allClipIds = sortedClips.map { it.id }

        val clipTargetedOps = setOf(
            "split_clip", "trim_clip", "delete_clip", "reorder_clip",
            "set_clip_speed", "set_transform", "apply_motion_preset",
            "set_transition", "set_fades", "set_color",
            "place_broll", "move_to_track", "duplicate_clip", "reverse_clip",
            "detach_audio", "freeze_frame", "apply_face_pan", "set_audio", "normalize_audio"
        )
        val requiresSingleClip = setOf(
            "split_clip", "trim_clip", "delete_clip", "reorder_clip",
            "place_broll", "move_to_track", "duplicate_clip", "reverse_clip",
            "detach_audio", "freeze_frame", "apply_face_pan"
        )

        var potentialNewClips = 0
        var potentialNewTexts = 0

        operations.forEachIndexed { idx, op ->
            val kind = op.op.trim().lowercase(Locale.US)
            if (kind !in supportedOps) {
                issues += AiPlanValidationIssue(idx, op.op.ifBlank { "unknown" }, "Unsupported tool operation")
                return@forEachIndexed
            }
            if (hasNonFiniteNumber(op)) {
                issues += AiPlanValidationIssue(idx, kind, "Contains invalid NaN/Infinite number")
                return@forEachIndexed
            }

            // Validate clip target existence & lock state for single-clip ops
            val resolvedClip: EditorClip? = if (kind in requiresSingleClip ||
                (kind in clipTargetedOps && (!op.clipId.isNullOrBlank() && !op.clipId.equals("all", true) || op.clipIndex != null))
            ) {
                resolveClipStrict(sortedClips, op.clipId, op.clipIndex)
            } else {
                null
            }
            val isDeferredNewClipIndex = op.clipId.isNullOrBlank() &&
                op.clipIndex != null &&
                op.clipIndex >= sortedClips.size &&
                op.clipIndex < sortedClips.size + potentialNewClips

            if (kind in requiresSingleClip) {
                if (resolvedClip == null && !isDeferredNewClipIndex) {
                    issues += AiPlanValidationIssue(
                        idx,
                        kind,
                        "Target clip not found (id=${op.clipId ?: "null"}, index=${op.clipIndex ?: "null"})"
                    )
                    return@forEachIndexed
                }
                if (resolvedClip != null && resolvedClip.trackId in lockedTrackIds) {
                    issues += AiPlanValidationIssue(
                        idx,
                        kind,
                        "Clip '${resolvedClip.displayName}' is on a locked track"
                    )
                    return@forEachIndexed
                }
            } else if (kind in clipTargetedOps) {
                val hasExplicitAudioOnly = (kind == "set_fades" || kind == "set_audio" || kind == "normalize_audio") && !op.audioId.isNullOrBlank()
                if (!hasExplicitAudioOnly && (!op.clipId.isNullOrBlank() && !op.clipId.equals("all", true) || op.clipIndex != null)) {
                    if (resolvedClip == null && !isDeferredNewClipIndex) {
                        issues += AiPlanValidationIssue(
                            idx,
                            kind,
                            "Target clip not found (id=${op.clipId ?: "null"}, index=${op.clipIndex ?: "null"})"
                        )
                        return@forEachIndexed
                    }
                    if (resolvedClip != null && resolvedClip.trackId in lockedTrackIds) {
                        issues += AiPlanValidationIssue(
                            idx,
                            kind,
                            "Clip '${resolvedClip.displayName}' is on a locked track"
                        )
                        return@forEachIndexed
                    }
                } else if (!hasExplicitAudioOnly && kind !in setOf("set_audio", "normalize_audio") &&
                    sortedClips.isNotEmpty() && sortedClips.all { it.trackId in lockedTrackIds }
                ) {
                    issues += AiPlanValidationIssue(idx, kind, "All target clips are on locked tracks")
                    return@forEachIndexed
                }
            }

            // Specific sanity checks per op
            when (kind) {
                "set_aspect_ratio" -> {
                    if (AiToolExecutor.parseAspectRatioPreset(op.aspectRatio) == null) {
                        issues += AiPlanValidationIssue(
                            idx,
                            kind,
                            "Unsupported aspect ratio '${op.aspectRatio ?: "null"}'"
                        )
                        return@forEachIndexed
                    }
                }
                "split_clip" -> {
                    val c = resolvedClip
                    if (c != null) {
                        if (c.isImage) {
                            issues += AiPlanValidationIssue(idx, kind, "Cannot split still image '${c.displayName}'")
                            return@forEachIndexed
                        }
                        val atMs = ((op.atTimelineSec ?: op.startSec) ?: -1.0) * 1000.0
                        if (atMs <= c.timelineStartMs + 250.0 || atMs >= c.timelineEndMs - 250.0) {
                            issues += AiPlanValidationIssue(
                                idx,
                                kind,
                                "Split point ${fmt2(atMs / 1000.0)}s is outside clip '${c.displayName}' (${fmt2(c.timelineStartMs / 1000.0)}-${fmt2(c.timelineEndMs / 1000.0)}s)"
                            )
                            return@forEachIndexed
                        }
                    }
                }
                "trim_clip" -> {
                    val c = resolvedClip
                    if (c != null && c.isImage) {
                        issues += AiPlanValidationIssue(idx, kind, "Cannot trim still image '${c.displayName}'")
                        return@forEachIndexed
                    }
                    val ts = op.trimStartSec
                    val te = op.trimEndSec
                    if (ts != null && te != null && te <= ts + 0.25) {
                        issues += AiPlanValidationIssue(idx, kind, "Trim end (${fmt2(te)}s) must be > trim start + 0.25s")
                        return@forEachIndexed
                    }
                }
                "delete_clip" -> {
                    // 0-clip timelines are valid; track lock already checked above.
                }
                "reorder_clip" -> {
                    if (op.toIndex == null || op.toIndex < 0) {
                        issues += AiPlanValidationIssue(idx, kind, "Missing valid destination toIndex for reorder_clip")
                        return@forEachIndexed
                    }
                }
                "set_clip_speed" -> {
                    val spd = op.speed
                    if (spd == null || spd < 0.25 || spd > 4.0) {
                        issues += AiPlanValidationIssue(idx, kind, "Speed $spd is out of range (0.25x..4.0x)")
                        return@forEachIndexed
                    }
                }
                "add_keyframe" -> {
                    if (com.example.model.AnimatableProperty.fromId(op.property) == null || op.value == null || op.timeOffsetSec == null) {
                        issues += AiPlanValidationIssue(idx, kind, "Missing valid property, value, or timeOffsetSec for add_keyframe")
                        return@forEachIndexed
                    }
                    if (!op.audioId.isNullOrBlank()) {
                        val aud = project.audioTracks.firstOrNull { it.id == op.audioId }
                        if (aud == null) {
                            issues += AiPlanValidationIssue(idx, kind, "Target audio '${op.audioId}' not found")
                            return@forEachIndexed
                        }
                        if (aud.trackId in lockedTrackIds) {
                            issues += AiPlanValidationIssue(idx, kind, "Audio '${aud.displayName}' is on a locked track")
                            return@forEachIndexed
                        }
                    } else if (!op.textId.isNullOrBlank() || op.textIndex != null) {
                        val isDeferredTextIdx = op.textId.isNullOrBlank() &&
                            op.textIndex != null &&
                            op.textIndex >= nonSubTexts.size &&
                            op.textIndex < nonSubTexts.size + potentialNewTexts
                        val txt = resolveTextStrict(project, nonSubTexts, op.textId, op.textIndex)
                        if (txt == null && !isDeferredTextIdx) {
                            issues += AiPlanValidationIssue(idx, kind, "Target text overlay not found")
                            return@forEachIndexed
                        }
                        if (txt != null && txt.trackId in lockedTrackIds) {
                            issues += AiPlanValidationIssue(idx, kind, "Text overlay track is locked")
                            return@forEachIndexed
                        }
                    } else {
                        val c = resolveClipStrict(sortedClips, op.clipId, op.clipIndex) ?: sortedClips.firstOrNull()
                        if (c == null && potentialNewClips == 0) {
                            issues += AiPlanValidationIssue(idx, kind, "Target clip not found for keyframe")
                            return@forEachIndexed
                        }
                        if (c != null && c.trackId in lockedTrackIds) {
                            issues += AiPlanValidationIssue(idx, kind, "Clip '${c.displayName}' is on a locked track")
                            return@forEachIndexed
                        }
                    }
                }
                "apply_motion_preset" -> {
                    if (op.motionPreset.isNullOrBlank()) {
                        issues += AiPlanValidationIssue(idx, kind, "Missing motionPreset")
                        return@forEachIndexed
                    }
                }
                "set_fades" -> {
                    if (!op.audioId.isNullOrBlank()) {
                        val aud = project.audioTracks.firstOrNull { it.id == op.audioId }
                        if (aud == null) {
                            issues += AiPlanValidationIssue(idx, kind, "Target audio '${op.audioId}' not found")
                            return@forEachIndexed
                        }
                        if (aud.trackId in lockedTrackIds) {
                            issues += AiPlanValidationIssue(idx, kind, "Audio '${aud.displayName}' is on a locked track")
                            return@forEachIndexed
                        }
                    }
                }
                "reverse_clip" -> {
                    if (resolvedClip?.isImage == true) {
                        issues += AiPlanValidationIssue(idx, kind, "Cannot reverse still image")
                        return@forEachIndexed
                    }
                }
                "detach_audio" -> {
                    if (resolvedClip != null && (!resolvedClip.hasAudio || resolvedClip.isImage)) {
                        issues += AiPlanValidationIssue(idx, kind, "Clip '${resolvedClip.displayName}' has no embedded audio to detach")
                        return@forEachIndexed
                    }
                    val firstAudioTrack = project.tracks.firstOrNull { it.type == EditorTrackType.AUDIO }
                    if (firstAudioTrack != null && firstAudioTrack.id in lockedTrackIds) {
                        issues += AiPlanValidationIssue(idx, kind, "Audio track '${firstAudioTrack.name}' is locked")
                        return@forEachIndexed
                    }
                }
                "freeze_frame" -> {
                    val dur = op.durationSec
                    if (dur != null && dur < 0.25) {
                        issues += AiPlanValidationIssue(idx, kind, "Freeze frame duration (${fmt2(dur)}s) must be >= 0.25s")
                        return@forEachIndexed
                    }
                }
                "place_broll", "move_to_track" -> {
                    val destName = op.targetTrack?.trim() ?: "V2"
                    val destTrack = project.tracks.firstOrNull {
                        it.type == EditorTrackType.VIDEO && (it.id == destName || it.name.equals(destName, true))
                    }
                    if (destTrack != null && destTrack.id in lockedTrackIds) {
                        issues += AiPlanValidationIssue(idx, kind, "Destination track '${destTrack.name}' is locked")
                        return@forEachIndexed
                    }
                }
                "add_text" -> {
                    if (op.text.isNullOrBlank()) {
                        issues += AiPlanValidationIssue(idx, kind, "Text overlay cannot be empty")
                        return@forEachIndexed
                    }
                    val destTextTrack = project.tracks.firstOrNull {
                        it.type == EditorTrackType.TEXT && it.id != com.example.model.EditorTextOverlay.DEFAULT_SUBTITLE_TRACK_ID
                    }
                    if (destTextTrack != null && destTextTrack.id in lockedTrackIds) {
                        issues += AiPlanValidationIssue(idx, kind, "Text track '${destTextTrack.name}' is locked")
                        return@forEachIndexed
                    }
                    if (safeZonePreset != SafeZonePreset.OFF) {
                        val firstClip = project.clips.firstOrNull()
                        val quarterTurn = (firstClip?.rotationDeg ?: 0) % 180 != 0
                        val refW = if (quarterTurn) (firstClip?.height ?: 1920) else (firstClip?.width ?: 1080)
                        val refH = if (quarterTurn) (firstClip?.width ?: 1080) else (firstClip?.height ?: 1920)
                        val insets = SafeZoneGeometry.computeInsets(safeZonePreset, project.aspectRatio, refW, refH)
                        if (insets != null) {
                            val rx = op.normalizedX
                            val ry = op.normalizedY
                            val outX = rx != null && (rx < insets.leftFrac || rx > 1f - insets.rightFrac)
                            val outY = ry != null && (ry < insets.topFrac || ry > 1f - insets.bottomFrac)
                            if (outX || outY) {
                                issues += AiPlanValidationIssue(
                                    idx,
                                    kind,
                                    "Text coordinates clamped into ${insets.label} safe zone",
                                    wasSkipped = false
                                )
                            }
                        }
                    }
                }
                "update_text", "delete_text" -> {
                    val isDeferredTextIdx = op.textId.isNullOrBlank() &&
                        op.textIndex != null &&
                        op.textIndex >= nonSubTexts.size &&
                        op.textIndex < nonSubTexts.size + potentialNewTexts
                    val match = resolveTextStrict(project, nonSubTexts, op.textId, op.textIndex)
                        ?: if (op.textId.isNullOrBlank() && op.textIndex == null) nonSubTexts.firstOrNull() else null
                    if (match == null && !isDeferredTextIdx) {
                        issues += AiPlanValidationIssue(idx, kind, "Target text overlay not found")
                        return@forEachIndexed
                    }
                    if (match != null && match.trackId in lockedTrackIds) {
                        issues += AiPlanValidationIssue(idx, kind, "Text track is locked")
                        return@forEachIndexed
                    }
                }
                "style_subtitles" -> {
                    if (subTexts.isNotEmpty() && subTexts.all { it.trackId in lockedTrackIds }) {
                        issues += AiPlanValidationIssue(idx, kind, "Subtitle track is locked")
                        return@forEachIndexed
                    }
                    val subTrackLocked = project.tracks.firstOrNull {
                        it.type == EditorTrackType.TEXT && it.id == com.example.model.EditorTextOverlay.DEFAULT_SUBTITLE_TRACK_ID
                    }?.locked == true
                    if (subTrackLocked) {
                        issues += AiPlanValidationIssue(idx, kind, "Subtitle track is locked")
                        return@forEachIndexed
                    }
                }
                "edit_subtitle" -> {
                    val targetSub = if (!op.textId.isNullOrBlank()) {
                        subTexts.firstOrNull { it.id == op.textId }
                    } else if (op.cueIndex != null) {
                        subTexts.getOrNull(op.cueIndex)
                    } else {
                        null
                    }
                    if (targetSub == null) {
                        issues += AiPlanValidationIssue(
                            idx,
                            kind,
                            "Subtitle cue not found (cueIndex=${op.cueIndex ?: "null"})"
                        )
                        return@forEachIndexed
                    }
                    if (targetSub.trackId in lockedTrackIds) {
                        issues += AiPlanValidationIssue(idx, kind, "Subtitle track is locked")
                        return@forEachIndexed
                    }
                }
                "set_audio", "normalize_audio" -> {
                    if (!op.audioId.isNullOrBlank()) {
                        val aud = project.audioTracks.firstOrNull { it.id == op.audioId }
                        if (aud == null) {
                            issues += AiPlanValidationIssue(idx, kind, "Target audio '${op.audioId}' not found")
                            return@forEachIndexed
                        }
                        if (aud.trackId in lockedTrackIds) {
                            issues += AiPlanValidationIssue(idx, kind, "Audio track is locked")
                            return@forEachIndexed
                        }
                    } else if (op.clipId.isNullOrBlank() && op.clipIndex == null) {
                        val tid = op.targetTrack?.trim()
                        if (!tid.isNullOrBlank() && !tid.equals("all", true)) {
                            val lockedMatch = project.tracks.any { (it.id == tid || it.name.equals(tid, true)) && it.locked }
                            if (lockedMatch) {
                                issues += AiPlanValidationIssue(idx, kind, "Target audio track '$tid' is locked")
                                return@forEachIndexed
                            }
                        } else {
                            val unlockedClips = sortedClips.any { it.hasAudio && it.trackId !in lockedTrackIds }
                            val unlockedAudios = project.audioTracks.any { it.trackId !in lockedTrackIds }
                            if ((sortedClips.isNotEmpty() || project.audioTracks.isNotEmpty()) && !unlockedClips && !unlockedAudios) {
                                issues += AiPlanValidationIssue(idx, kind, "All audio targets are on locked tracks")
                                return@forEachIndexed
                            }
                        }
                    }
                }
                "place_audio_sfx" -> {
                    val destName = op.targetTrack?.trim() ?: "A2"
                    val destTrack = project.tracks.firstOrNull {
                        it.type == EditorTrackType.AUDIO && (it.id == destName || it.name.equals(destName, true))
                    }
                    if (destTrack != null && destTrack.id in lockedTrackIds) {
                        issues += AiPlanValidationIssue(idx, kind, "Destination audio track '${destTrack.name}' is locked")
                        return@forEachIndexed
                    }
                    val audioTarget = if (!op.audioId.isNullOrBlank()) {
                        project.audioTracks.firstOrNull { it.id == op.audioId }
                    } else {
                        project.audioTracks.lastOrNull { a ->
                            val n = a.displayName.lowercase(Locale.US)
                            !n.contains("music") && !n.contains("bgm") && !n.contains("background")
                        }
                    }
                    if (audioTarget == null) {
                        issues += AiPlanValidationIssue(idx, kind, "No matching audio/SFX clip found to place on track")
                        return@forEachIndexed
                    }
                    if (audioTarget.trackId in lockedTrackIds) {
                        issues += AiPlanValidationIssue(idx, kind, "Source audio clip '${audioTarget.displayName}' is on a locked track")
                        return@forEachIndexed
                    }
                }
                "close_gaps" -> {
                    val tid = op.targetTrack?.trim()
                    if (!tid.isNullOrBlank() && !tid.equals("all", true) &&
                        project.tracks.any { (it.id == tid || it.name.equals(tid, true)) && it.locked }
                    ) {
                        issues += AiPlanValidationIssue(idx, kind, "Target track '$tid' is locked")
                        return@forEachIndexed
                    }
                }
            }

            valid += op
            if (kind == "split_clip" || kind == "duplicate_clip" || kind == "freeze_frame") {
                potentialNewClips++
            } else if (kind == "add_text") {
                potentialNewTexts++
            }
            actions += describeOperationHuman(op, project)
        }

        return AiPlanValidationResult(validOps = valid, issues = issues, actionLines = actions)
    }

    fun formatIssuesForRepairPrompt(issues: List<AiPlanValidationIssue>): String {
        val skipped = issues.filter { it.wasSkipped }
        if (skipped.isEmpty()) return ""
        return buildString {
            appendLine("VALIDATION ERRORS FROM PREVIOUS ATTEMPT (fix and return valid JSON only):")
            skipped.take(10).forEach { issue ->
                appendLine("- op[${issue.opIndex}] ${issue.opName}: ${issue.reason}")
            }
        }.trim()
    }

    fun describeOperationHuman(op: AiEditOperation, project: EditorProject): String {
        val kind = op.op.trim().lowercase(Locale.US)
        val sortedClips = project.clips.sortedBy { it.timelineStartMs }
        val clipName = (op.clipId?.let { id -> sortedClips.firstOrNull { it.id == id } }
            ?: op.clipIndex?.let { sortedClips.getOrNull(it) })?.displayName?.take(22)
        val targetLabel = clipName ?: if (op.clipId.equals("all", true)) "all clips" else "timeline"

        return when (kind) {
            "set_aspect_ratio" -> "Change aspect ratio to ${op.aspectRatio ?: "default"}"
            "split_clip" -> "Split $targetLabel at ${fmt2(op.atTimelineSec ?: op.startSec ?: 0.0)}s"
            "trim_clip" -> "Trim $targetLabel (${fmt2(op.trimStartSec ?: 0.0)}s–${op.trimEndSec?.let { fmt2(it) + "s" } ?: "end"})"
            "delete_clip" -> "Remove $targetLabel"
            "reorder_clip" -> "Move $targetLabel to position ${(op.toIndex ?: 0) + 1}"
            "set_clip_speed" -> "Set speed of $targetLabel to ${fmt2(op.speed ?: 1.0)}x"
            "set_transform" -> "Reframe/scale $targetLabel"
            "add_keyframe" -> "Add ${op.property ?: "motion"} keyframe at ${fmt2(op.timeOffsetSec ?: 0.0)}s"
            "apply_motion_preset" -> "Apply ${op.motionPreset?.replace('_', ' ') ?: "motion"} on $targetLabel"
            "set_transition" -> "Add ${op.transitionIn ?: "crossfade"} transition (${fmt2(op.transitionDurationSec ?: 0.45)}s) on $targetLabel"
            "set_fades" -> "Adjust fade in/out on $targetLabel"
            "set_color" -> "Color grade $targetLabel (${op.colorPreset ?: "custom"})"
            "add_text" -> if (op.lowerThirdPreset == true) "Add lower-third \"${op.text?.take(24).orEmpty()}\"" else "Add title \"${op.text?.take(24).orEmpty()}\""
            "update_text" -> "Update text overlay"
            "delete_text" -> "Delete text overlay"
            "style_subtitles" -> "Restyle subtitles (${op.fontKey ?: "current font"})"
            "edit_subtitle" -> "Edit subtitle cue #${(op.cueIndex ?: 0) + 1}"
            "set_audio" -> if (op.normalizeAudio == true) "Normalize audio loudness on $targetLabel" else "Adjust audio on $targetLabel"
            "place_broll" -> "Place B-roll $targetLabel onto ${op.targetTrack ?: "V2"} at ${fmt2(op.timelineStartSec ?: 0.0)}s (muted)"
            "move_to_track" -> "Move $targetLabel to track ${op.targetTrack ?: "V2"}"
            "duplicate_clip" -> "Duplicate $targetLabel"
            "close_gaps" -> "Close empty gaps on ${op.targetTrack ?: "all tracks"}"
            "reverse_clip" -> "${if (op.reverse == false) "Restore normal playback on" else "Reverse"} $targetLabel"
            "detach_audio" -> "Detach embedded audio from $targetLabel"
            "place_audio_sfx" -> "Move audio/SFX to ${op.targetTrack ?: "A2"} at ${fmt2(op.timelineStartSec ?: 0.0)}s"
            "freeze_frame" -> "Insert ${fmt2(op.durationSec ?: 2.0)}s freeze frame on $targetLabel"
            "normalize_audio" -> "Level loudness across ${if (op.clipId.equals("all", true) || (op.clipId == null && op.clipIndex == null)) "all speaking clips" else targetLabel}"
            "apply_face_pan" -> "Add face-tracking pan keyframes on $targetLabel"
            else -> kind.replace('_', ' ').replaceFirstChar { it.uppercase() }
        }
    }

    private fun resolveClipStrict(
        sortedClips: List<EditorClip>,
        clipId: String?,
        clipIndex: Int?
    ): EditorClip? {
        if (!clipId.isNullOrBlank()) {
            return sortedClips.firstOrNull { it.id == clipId }
        }
        if (clipIndex != null) {
            return sortedClips.getOrNull(clipIndex)
        }
        return null
    }

    private fun resolveTextStrict(
        project: EditorProject,
        nonSubTexts: List<com.example.model.EditorTextOverlay>,
        textId: String?,
        textIndex: Int?
    ): com.example.model.EditorTextOverlay? {
        if (!textId.isNullOrBlank()) {
            return project.textOverlays.firstOrNull { it.id == textId }
        }
        if (textIndex != null) {
            return nonSubTexts.getOrNull(textIndex)
        }
        return null
    }

    private fun hasNonFiniteNumber(op: AiEditOperation): Boolean {
        val doubles = listOf(
            op.atTimelineSec, op.startSec, op.endSec, op.trimStartSec, op.trimEndSec,
            op.speed, op.scale, op.endScale, op.offsetX, op.offsetY, op.freeRotationDeg,
            op.opacity, op.fadeInSec, op.fadeOutSec, op.transitionDurationSec,
            op.shakeIntensity, op.timeOffsetSec, op.value, op.brightness, op.contrast,
            op.saturation, op.warmth, op.tint, op.highlights, op.shadows, op.sharpen,
            op.vignette, op.hslHue, op.hslSaturation, op.hslLuminance, op.normalizedX,
            op.normalizedY, op.fontSizeSp, op.pillOpacity, op.volume, op.timelineStartSec,
            op.durationSec, op.jlFadeSec, op.targetDbfs
        )
        return doubles.any { it != null && !it.isFinite() }
    }

    private fun fmt2(v: Double): String = String.format(Locale.US, "%.2f", v)
}

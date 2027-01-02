package com.example.data

import com.example.model.AiCaptionPlan
import com.example.model.AiEditOperation
import com.example.model.AiEditPlan
import com.example.model.AiMediaClipDigest
import com.example.model.AiPlanValidationIssue
import com.example.model.AiToolExecutionResult
import com.example.model.AiTransactionResult
import com.example.model.AnimatableProperty
import com.example.model.AspectRatioPreset
import com.example.model.AssetStatus
import com.example.model.EasingType
import com.example.model.EditorAudioTrack
import com.example.model.EditorClip
import com.example.model.EditorColorGrade
import com.example.model.EditorColorPresets
import com.example.model.EditorFonts
import com.example.model.EditorProject
import com.example.model.EditorTextOverlay
import com.example.model.EditorTrack
import com.example.model.EditorTrackType
import com.example.model.EditorTransitionType
import com.example.model.FaceSample
import com.example.model.HslBandShift
import com.example.model.Keyframe
import com.example.model.KeyframeInterpolator
import com.example.model.MediaAssetType
import com.example.model.SafeZoneGeometry
import com.example.model.SafeZonePreset
import com.example.model.TextAnimationStyle
import com.example.util.KrypticDiagnostics
import com.example.util.SubtitleHighlightUtil
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToLong

object AiToolExecutor {

    fun buildTimelineSnapshotSummary(
        project: EditorProject,
        safeZonePreset: SafeZonePreset = SafeZonePreset.OFF,
        clipDigests: List<AiMediaClipDigest> = emptyList()
    ): String = buildString {
        val totalSec = (project.totalDurationMs / 1000.0).coerceAtLeast(0.0)
        val trackLookup = project.tracks.associateBy { it.id }
        val digestLookup = clipDigests.associateBy { it.clipId }
        appendLine("CURRENT TIMELINE SNAPSHOT:")
        appendLine(
            "Project aspect=${project.aspectRatio.label}, totalDuration=${fmt2(totalSec)}s, activeSafeZone=${safeZonePreset.label}, clips=${project.clips.size}, audioTracks=${project.audioTracks.size}, texts=${project.textOverlays.count { !it.isSubtitle }}, subtitles=${project.textOverlays.count { it.isSubtitle }}"
        )
        val lockedTracks = project.tracks.filter { it.locked }
        if (lockedTracks.isNotEmpty()) {
            appendLine("LOCKED TRACKS (do NOT edit): ${lockedTracks.joinToString(", ") { "${it.name}(${it.type.name})" }}")
        }
        if (project.clips.isNotEmpty()) {
            appendLine("CLIPS (index | id | track | name | timeline | srcTrim | speed | scale | audio | trans | color | digest):")
            project.clips.sortedBy { it.timelineStartMs }.forEachIndexed { idx, c ->
                val tStart = fmt2(c.timelineStartMs / 1000.0)
                val tEnd = fmt2(c.timelineEndMs / 1000.0)
                val sStart = fmt2(c.trimStartMs / 1000.0)
                val sEnd = fmt2(c.trimEndMs / 1000.0)
                val trackInfo = trackLookup[c.trackId]
                val trackLabel = (trackInfo?.name ?: "V1") + if (trackInfo?.locked == true) "[LOCKED]" else ""
                val digest = digestLookup[c.id]
                val digestTag = if (digest != null) {
                    val role = if (digest.isDialogueClip) "dialogue" else "b-roll/ambient"
                    val rms = digest.rmsDbfs?.let { " rms=${fmt2(it)}dB" }.orEmpty()
                    val firstSp = digest.firstSpeechSec?.let { " speech@${fmt2(it)}s" }.orEmpty()
                    val sils = if (digest.silenceRanges.isNotEmpty()) " silences=${digest.silenceRanges.size}" else ""
                    val faces = if (digest.faceCount > 0) " faces=${digest.faceCount}" else ""
                    val snip = digest.transcriptSnippet.takeIf { it.isNotBlank() }?.let { " \"\"\"${it.take(80)}\"\"\"" }.orEmpty()
                    "[$role$rms$firstSp$sils$faces$snip]"
                } else ""
                appendLine(
                    "  [$idx] id=${c.id} | $trackLabel | ${c.displayName} | ${tStart}-${tEnd}s | src=${sStart}-${sEnd}s | spd=${fmt2(c.speed.toDouble())}x | scale=${fmt2(c.scale.toDouble())} | audio=${c.hasAudio}${if (c.muted) "(muted)" else ""} | trans=${c.transitionInType.name.lowercase(Locale.US)} | color=${c.colorGrade.presetName} $digestTag"
                )
            }
        }
        if (project.audioTracks.isNotEmpty()) {
            appendLine("AUDIO CLIPS (index | id | track | name | timeline | vol | muted | duck):")
            project.audioTracks.sortedBy { it.startOffsetMs }.forEachIndexed { idx, a ->
                val aStart = fmt2(a.startOffsetMs / 1000.0)
                val aEnd = fmt2(a.timelineEndMs / 1000.0)
                val trk = trackLookup[a.trackId]
                val trkLabel = (trk?.name ?: "A1") + if (trk?.locked == true) "[LOCKED]" else ""
                appendLine(
                    "  [$idx] id=${a.id} | $trkLabel | ${a.displayName} | ${aStart}-${aEnd}s | vol=${fmt2(a.volume.toDouble())} | muted=${a.muted} | duck=${a.duckUnderSpeech}"
                )
            }
        }
        val nonSubs = project.textOverlays.filter { !it.isSubtitle }.sortedBy { it.startMs }
        if (nonSubs.isNotEmpty()) {
            appendLine("TEXT OVERLAYS (index | id | timeline | pos | font | text):")
            nonSubs.forEachIndexed { idx, ov ->
                appendLine(
                    "  [$idx] id=${ov.id} | ${fmt2(ov.startMs / 1000.0)}-${fmt2(ov.endMs / 1000.0)}s | (${fmt2(ov.normalizedX.toDouble())},${fmt2(ov.normalizedY.toDouble())}) | ${ov.fontKey} | \"${ov.text.take(40)}\""
                )
            }
        }
        val subs = project.textOverlays.filter { it.isSubtitle }.sortedBy { it.startMs }
        if (subs.isNotEmpty()) {
            val firstSub = subs.first()
            appendLine(
                "SUBTITLES (${subs.size} cues | font=${firstSub.fontKey} | size=${fmt2(firstSub.fontSizeSp.toDouble())}sp | anim=${firstSub.animationStyle.id} | pos=(${fmt2(firstSub.normalizedX.toDouble())},${fmt2(firstSub.normalizedY.toDouble())}))"
            )
            appendLine("SUBTITLE CUES (use edit_subtitle cueIndex):")
            subs.take(60).forEachIndexed { idx, s ->
                val trkLabel = trackLookup[s.trackId]?.name ?: "Sub"
                val lockTag = if (trackLookup[s.trackId]?.locked == true) "[LOCKED]" else ""
                val spkTag = if (s.speakerId > 1) " S${s.speakerId}" else ""
                appendLine(
                    "  [$idx] id=${s.id} | $trkLabel$lockTag | ${fmt2(s.startMs / 1000.0)}-${fmt2(s.endMs / 1000.0)}s$spkTag | \"${s.text.replace('\n', ' ').take(70)}\""
                )
            }
            if (subs.size > 60) {
                appendLine("  ... (${subs.size - 60} more cues)")
            }
        }
    }.trim()

    fun shouldUsePatchMode(
        plan: AiEditPlan,
        baseProject: EditorProject,
        analysisEditedFlag: Boolean,
        userPrompt: String = ""
    ): Boolean {
        val requestedTargetSec = AiPostEditVerifier.parseRequestedDurationSec(userPrompt)
        val isUneditedSingleClip = baseProject.clips.size == 1 && !analysisEditedFlag
        val wantsCutsOrReel = isUneditedSingleClip && (
            requestedTargetSec != null ||
                Regex("""\b(reel|highlight|viral|montage|cuts?|shorten|trim\s+down|remove\s+silences?|pauses?|dead\s+air)\b""", RegexOption.IGNORE_CASE)
                    .containsMatchIn(userPrompt)
            )
        val hasCuttingOp = plan.operations.any {
            it.op.trim().lowercase(Locale.US) in setOf("trim_clip", "split_clip", "delete_clip", "set_clip_speed")
        }
        val exceedsRequestedTarget = requestedTargetSec != null &&
            baseProject.totalDurationMs > (requestedTargetSec * 1150.0).toLong()
        // Multi-clip safety: NEVER allow rebuild mode to wipe an existing 2+ clip timeline.
        val usePatch = when {
            baseProject.clips.size > 1 -> true
            wantsCutsOrReel && (plan.clips.isNotEmpty() || (exceedsRequestedTarget && !hasCuttingOp)) -> false
            plan.mode.trim().lowercase(Locale.US) == "patch" && plan.operations.isNotEmpty() -> true
            plan.mode.trim().lowercase(Locale.US) == "rebuild" -> false
            plan.operations.isNotEmpty() && plan.clips.isEmpty() -> true
            analysisEditedFlag && plan.operations.isNotEmpty() -> true
            else -> false
        }
        KrypticDiagnostics.log(
            category = "ai_executor",
            action = "resolve_mode",
            details = "resolvedMode=${if (usePatch) "patch" else "rebuild"}, planMode=${plan.mode}, " +
                "baseClips=${baseProject.clips.size}, incomingClips=${plan.clips.size}, incomingOps=${plan.operations.size}, editedFlag=$analysisEditedFlag, targetSec=${requestedTargetSec ?: "-"}"
        )
        return usePatch
    }

    /**
     * Re-validates a pending AI plan preview against [currentProject] when the timeline revision
     * changed while AI was running or previewing, preventing silent overwrites.
     */
    fun revalidatePendingPreview(
        currentProject: EditorProject,
        pending: com.example.model.AiPendingPlanPreview,
        safeZonePreset: SafeZonePreset = SafeZonePreset.OFF
    ): com.example.model.AiPendingPlanPreview {
        val candidateOps = if (pending.usePatchMode) {
            pending.approvedOperations().ifEmpty {
                resolveEffectiveOperationsForMultiClip(pending.plan, currentProject)
            }
        } else {
            emptyList()
        }
        val validation = if (pending.usePatchMode) {
            AiPlanValidator.validate(currentProject, candidateOps, safeZonePreset)
        } else null
        val conflictMsg = "Timeline changed (rev ${pending.baseProjectRevision} → ${currentProject.revision}). " +
            if (validation != null) {
                val skipped = validation.issues.count { it.wasSkipped }
                "Re-validated: ${validation.validOps.size} valid" +
                    if (skipped > 0) ", $skipped skipped." else "."
            } else {
                "Review before applying or re-run AI."
            }
        val lines = validation?.actionLines ?: pending.actionLines
        val ops = validation?.validOps ?: emptyList()
        return pending.copy(
            baseProjectRevision = currentProject.revision,
            operations = ops,
            approvedOpIndices = ops.indices.toSet(),
            actionLines = lines,
            validationIssues = validation?.issues.orEmpty(),
            hasRevisionConflict = true,
            conflictMessage = conflictMsg
        )
    }

    /**
     * Returns [plan.operations] when present; otherwise, if an LLM returned a stray `"mode": "rebuild"`
     * response with empty `operations[]` on a multi-clip project, synthesizes safe non-destructive
     * global patch operations (aspect ratio, color grade, subtitle style) so all existing clips stay intact.
     */
    fun resolveEffectiveOperationsForMultiClip(
        plan: AiEditPlan,
        baseProject: EditorProject
    ): List<AiEditOperation> {
        if (plan.operations.isNotEmpty() || baseProject.clips.size <= 1) return plan.operations
        val ops = mutableListOf<AiEditOperation>()
        if (parseAspectRatioPreset(plan.aspectRatio) != null &&
            !plan.aspectRatio.equals(baseProject.aspectRatio.label, ignoreCase = true)
        ) {
            ops += AiEditOperation(op = "set_aspect_ratio", aspectRatio = plan.aspectRatio)
        }
        val colorPresetClean = plan.colorPreset.trim().lowercase(Locale.US)
        val hasCustomColor = abs(plan.brightness) > 0.005 ||
            abs(plan.contrast - 1.0) > 0.005 ||
            abs(plan.saturation - 1.0) > 0.005 ||
            abs(plan.warmth) > 0.005 ||
            abs(plan.tint) > 0.005 ||
            abs(plan.highlights) > 0.005 ||
            abs(plan.shadows) > 0.005 ||
            abs(plan.sharpen) > 0.005 ||
            abs(plan.vignette) > 0.005
        if ((colorPresetClean.isNotEmpty() && colorPresetClean != "none" && colorPresetClean != "original") || hasCustomColor) {
            ops += AiEditOperation(
                op = "set_color",
                clipId = "all",
                colorPreset = colorPresetClean.takeIf { it.isNotEmpty() && it != "none" },
                brightness = plan.brightness.takeIf { abs(it) > 0.005 },
                contrast = plan.contrast.takeIf { abs(it - 1.0) > 0.005 },
                saturation = plan.saturation.takeIf { abs(it - 1.0) > 0.005 },
                warmth = plan.warmth.takeIf { abs(it) > 0.005 },
                tint = plan.tint.takeIf { abs(it) > 0.005 },
                highlights = plan.highlights.takeIf { abs(it) > 0.005 },
                shadows = plan.shadows.takeIf { abs(it) > 0.005 },
                sharpen = plan.sharpen.takeIf { abs(it) > 0.005 },
                vignette = plan.vignette.takeIf { abs(it) > 0.005 }
            )
        }
        val animClean = plan.captionAnimation.trim().lowercase(Locale.US)
        val fontClean = plan.captionFont.trim().lowercase(Locale.US)
        if ((animClean.isNotEmpty() && animClean != "none") ||
            (fontClean.isNotEmpty() && fontClean != "nunito_sans")
        ) {
            ops += AiEditOperation(
                op = "style_subtitles",
                fontKey = fontClean.takeIf { it.isNotEmpty() },
                animationStyle = animClean.takeIf { it.isNotEmpty() }
            )
        }
        return ops
    }

    fun applyOperationsToProject(
        baseProject: EditorProject,
        operations: List<AiEditOperation>,
        captionsFallback: List<AiCaptionPlan> = emptyList(),
        safeZonePreset: SafeZonePreset = SafeZonePreset.OFF,
        musicCachePath: String? = null,
        musicUriString: String? = null,
        musicDisplayName: String? = null,
        musicDurationMs: Long = 0L,
        clipDigests: List<AiMediaClipDigest> = emptyList(),
        faceSamples: List<FaceSample> = emptyList(),
        freezeFrameDir: File? = null,
        reverseClipResolver: ((EditorClip) -> String?)? = null,
        targetClipId: String? = null,
        targetClipSourceUri: String? = null
    ): AiToolExecutionResult {
        val tx = executeTransaction(
            baseProject = baseProject,
            operations = operations,
            captionsFallback = captionsFallback,
            safeZonePreset = safeZonePreset,
            musicCachePath = musicCachePath,
            musicUriString = musicUriString,
            musicDisplayName = musicDisplayName,
            musicDurationMs = musicDurationMs,
            clipDigests = clipDigests,
            faceSamples = faceSamples,
            freezeFrameDir = freezeFrameDir,
            reverseClipResolver = reverseClipResolver,
            targetClipId = targetClipId,
            targetClipSourceUri = targetClipSourceUri
        )
        return AiToolExecutionResult(
            project = tx.afterProject,
            appliedCount = tx.appliedOps.size,
            skippedCount = tx.skippedOps.size + tx.failedOps.size,
            summaryNotes = tx.summaryNotes,
            validationIssues = tx.skippedOps + tx.failedOps,
            transaction = tx
        )
    }

    internal fun validateTimelineInvariants(project: EditorProject): String? {
        val clipIds = mutableSetOf<String>()
        val trackIds = mutableSetOf<String>()
        val audioIds = mutableSetOf<String>()
        val textIds = mutableSetOf<String>()
        val assetIds = mutableSetOf<String>()

        project.tracks.forEach { t ->
            if (t.id.isBlank()) return "Track has blank id"
            if (!trackIds.add(t.id)) return "Duplicate track id '${t.id}'"
        }
        val tracksById = project.tracks.associateBy { it.id }

        project.mediaAssets.forEach { a ->
            if (a.assetId.isBlank()) return "MediaAsset has blank assetId"
            if (!assetIds.add(a.assetId)) return "Duplicate media asset id '${a.assetId}'"
        }

        val clipLinkGroups = mutableMapOf<String, String>()
        project.clips.forEach { c ->
            if (c.id.isBlank()) return "Clip has blank id"
            if (!clipIds.add(c.id)) return "Duplicate clip id '${c.id}'"
            val tr = tracksById[c.trackId]
            if (tr == null || tr.type != EditorTrackType.VIDEO) {
                return "Clip '${c.id}' references missing or non-video track '${c.trackId}'"
            }
            if (c.sourceDurationMs <= 0L) return "Clip '${c.id}' has non-positive sourceDurationMs (${c.sourceDurationMs})"
            if (c.trimStartMs < 0L || c.trimEndMs <= c.trimStartMs) {
                return "Clip '${c.id}' has invalid trim range (${c.trimStartMs}..${c.trimEndMs})"
            }
            if (c.timelineStartMs < 0L) return "Clip '${c.id}' has negative timelineStartMs (${c.timelineStartMs})"
            if (!c.speed.isFinite() || c.speed <= 0f) return "Clip '${c.id}' has invalid speed (${c.speed})"
            if (!c.volume.isFinite() || c.volume < 0f) return "Clip '${c.id}' has invalid volume (${c.volume})"
            if (!c.opacity.isFinite() || !c.scale.isFinite() || !c.offsetXFraction.isFinite() ||
                !c.offsetYFraction.isFinite() || !c.freeRotationDeg.isFinite()
            ) {
                return "Clip '${c.id}' contains NaN/Infinite transform value"
            }
            c.keyframes.values.flatten().forEach { kf ->
                if (!kf.timeOffsetSec.isFinite() || kf.timeOffsetSec < 0.0 || !kf.value.isFinite()) {
                    return "Clip '${c.id}' contains invalid keyframe (${kf.timeOffsetSec}, ${kf.value})"
                }
            }
            val lid = c.linkGroupId
            if (!lid.isNullOrBlank()) {
                val prev = clipLinkGroups.put(lid, c.id)
                if (prev != null) return "Duplicate video linkGroupId '$lid' shared by '$prev' and '${c.id}'"
            }
        }

        val audioLinkGroups = mutableMapOf<String, String>()
        project.audioTracks.forEach { a ->
            if (a.id.isBlank()) return "Audio track item has blank id"
            if (!audioIds.add(a.id)) return "Duplicate audio id '${a.id}'"
            val tr = tracksById[a.trackId]
            if (tr == null || tr.type != EditorTrackType.AUDIO) {
                return "Audio '${a.id}' references missing or non-audio track '${a.trackId}'"
            }
            if (a.durationMs <= 0L) return "Audio '${a.id}' has non-positive durationMs (${a.durationMs})"
            if (a.trimStartMs < 0L || a.trimEndMs <= a.trimStartMs) {
                return "Audio '${a.id}' has invalid trim range (${a.trimStartMs}..${a.trimEndMs})"
            }
            if (a.startOffsetMs < 0L) return "Audio '${a.id}' has negative startOffsetMs (${a.startOffsetMs})"
            if (!a.speed.isFinite() || a.speed <= 0f) return "Audio '${a.id}' has invalid speed (${a.speed})"
            if (!a.volume.isFinite() || a.volume < 0f) return "Audio '${a.id}' has invalid volume (${a.volume})"
            a.keyframes.values.flatten().forEach { kf ->
                if (!kf.timeOffsetSec.isFinite() || kf.timeOffsetSec < 0.0 || !kf.value.isFinite()) {
                    return "Audio '${a.id}' contains invalid keyframe (${kf.timeOffsetSec}, ${kf.value})"
                }
            }
            val lid = a.linkGroupId
            if (!lid.isNullOrBlank()) {
                val prev = audioLinkGroups.put(lid, a.id)
                if (prev != null) return "Duplicate audio linkGroupId '$lid' shared by '$prev' and '${a.id}'"
                if (lid !in clipLinkGroups) {
                    return "Broken linkGroupId '$lid' on audio '${a.id}' (no matching video clip)"
                }
            }
        }

        project.textOverlays.forEach { ov ->
            if (ov.id.isBlank()) return "Text overlay has blank id"
            if (!textIds.add(ov.id)) return "Duplicate text id '${ov.id}'"
            val tr = tracksById[ov.trackId]
            if (tr == null || tr.type != EditorTrackType.TEXT) {
                return "Text '${ov.id}' references missing or non-text track '${ov.trackId}'"
            }
            if (ov.startMs < 0L || ov.endMs <= ov.startMs) {
                return "Text '${ov.id}' has invalid time range (${ov.startMs}..${ov.endMs})"
            }
            if (!ov.normalizedX.isFinite() || !ov.normalizedY.isFinite() || !ov.scale.isFinite() || !ov.opacity.isFinite()) {
                return "Text '${ov.id}' contains NaN/Infinite value"
            }
            ov.keyframes.values.flatten().forEach { kf ->
                if (!kf.timeOffsetSec.isFinite() || kf.timeOffsetSec < 0.0 || !kf.value.isFinite()) {
                    return "Text '${ov.id}' contains invalid keyframe (${kf.timeOffsetSec}, ${kf.value})"
                }
            }
        }
        return null
    }

    fun executeTransaction(
        baseProject: EditorProject,
        operations: List<AiEditOperation>,
        captionsFallback: List<AiCaptionPlan> = emptyList(),
        safeZonePreset: SafeZonePreset = SafeZonePreset.OFF,
        musicCachePath: String? = null,
        musicUriString: String? = null,
        musicDisplayName: String? = null,
        musicDurationMs: Long = 0L,
        clipDigests: List<AiMediaClipDigest> = emptyList(),
        faceSamples: List<FaceSample> = emptyList(),
        freezeFrameDir: File? = null,
        reverseClipResolver: ((EditorClip) -> String?)? = null,
        targetClipId: String? = null,
        targetClipSourceUri: String? = null,
        postOpTransform: ((opIndex: Int, op: AiEditOperation, project: EditorProject) -> EditorProject)? = null
    ): AiTransactionResult {
        val beforeProject = baseProject
        var project = baseProject.ensureTracksAndClamp()
        val validation = AiPlanValidator.validate(project, operations, safeZonePreset)
        var applied = 0
        var skipped = validation.issues.count { it.wasSkipped }
        val appliedOps = mutableListOf<AiEditOperation>()
        val failedOps = mutableListOf<AiPlanValidationIssue>()
        val skippedOps = validation.issues.filter { it.wasSkipped }.toMutableList()
        val notes = mutableListOf<String>()
        var fallbackSubsInserted = false
        val digestByClipId = clipDigests.associateBy { it.clipId }
        val digestBySourceUri = clipDigests
            .filter { it.sourceUriString.isNotBlank() && it.faceSamples.isNotEmpty() }
            .associateBy { it.sourceUriString }
        val resolvedTargetSourceUri = targetClipSourceUri?.takeIf { it.isNotBlank() }
            ?: targetClipId?.let { tid -> baseProject.clips.firstOrNull { it.id == tid }?.sourceUriString?.takeIf { it.isNotBlank() } }
        // Snapshot initial clip/text IDs and explicit tempId/createdClipId aliases for batch chaining
        val initialClipIds = project.clips.sortedBy { it.timelineStartMs }.map { it.id }
        val initialTextIds = project.textOverlays.filter { !it.isSubtitle }.sortedBy { it.startMs }.map { it.id }
        val createdClipIds = mutableListOf<String>()
        val createdTextIds = mutableListOf<String>()
        val tempClipIds = mutableMapOf<String, String>()
        val tempTextIds = mutableMapOf<String, String>()
        val tempAudioIds = mutableMapOf<String, String>()
        fun registerTempClipAliases(op: AiEditOperation, createdId: String) {
            op.tempId?.trim()?.takeIf { it.isNotEmpty() }?.let { tempClipIds[it] = createdId }
            op.createdClipId?.trim()?.takeIf { it.isNotEmpty() }?.let { tempClipIds[it] = createdId }
        }
        fun isTrackLocked(trackId: String): Boolean = project.tracks.any { it.id == trackId && it.locked }
        fun isOverlayVideoTrack(trackId: String): Boolean =
            (project.tracks.firstOrNull { it.id == trackId }?.orderIndex ?: 0) > 0

        fun primarySourceDims(): Pair<Int, Int> {
            val firstClip = project.clips.minByOrNull { it.timelineStartMs } ?: return 1080 to 1920
            val quarterTurn = firstClip.rotationDeg % 180 != 0
            val refW = (if (quarterTurn) firstClip.height else firstClip.width).coerceAtLeast(1)
            val refH = (if (quarterTurn) firstClip.width else firstClip.height).coerceAtLeast(1)
            return refW to refH
        }

        fun clampOverlaySafe(x: Float, y: Float): Pair<Float, Float> {
            val (refW, refH) = primarySourceDims()
            return clampNormalizedInsideSafeZone(x, y, safeZonePreset, project.aspectRatio, refW, refH)
        }

        fun hasUnlinkedAudioTracks(): Boolean {
            val videoLinks = project.clips.mapNotNull { it.linkGroupId }.toSet()
            return project.audioTracks.any { it.linkGroupId == null || it.linkGroupId !in videoLinks }
        }

        fun shiftAndTrimSubtitlesForEdit(
            editStartMs: Long,
            oldEndMs: Long,
            deltaMs: Long,
            deleteInsideRange: Boolean = false
        ): Boolean {
            if (deltaMs == 0L && !deleteInsideRange) return false
            var changed = false
            val updated = project.textOverlays.mapNotNull { ov ->
                if (!ov.isSubtitle || isTrackLocked(ov.trackId)) return@mapNotNull ov
                when {
                    ov.endMs <= editStartMs -> ov
                    ov.startMs >= oldEndMs -> {
                        val ns = (ov.startMs + deltaMs).coerceAtLeast(0L)
                        val ne = (ov.endMs + deltaMs).coerceAtLeast(ns + 150L)
                        if (ns != ov.startMs || ne != ov.endMs) changed = true
                        ov.copy(startMs = ns, endMs = ne)
                    }
                    deleteInsideRange -> {
                        changed = true
                        if (ov.startMs < editStartMs && (editStartMs - ov.startMs) >= 150L) {
                            ov.copy(endMs = editStartMs)
                        } else if (ov.endMs > oldEndMs && (ov.endMs - oldEndMs) >= 150L) {
                            val ns = (oldEndMs + deltaMs).coerceAtLeast(0L)
                            val ne = (ov.endMs + deltaMs).coerceAtLeast(ns + 150L)
                            ov.copy(startMs = ns, endMs = ne)
                        } else {
                            null
                        }
                    }
                    else -> {
                        val newEndBound = (oldEndMs + deltaMs).coerceAtLeast(editStartMs + 150L)
                        val ne = ov.endMs.coerceAtMost(newEndBound)
                        if (ne - ov.startMs < 150L) {
                            changed = true
                            null
                        } else {
                            if (ne != ov.endMs) changed = true
                            ov.copy(endMs = ne)
                        }
                    }
                }
            }.sortedBy { it.startMs }
            if (changed) {
                project = project.copy(textOverlays = updated)
            }
            return changed
        }

        fun stageAspectForClip(clip: EditorClip): Float {
            val isQ = clip.rotationDeg % 180 != 0
            val effW = (if (isQ) clip.height else clip.width).coerceAtLeast(1).toFloat()
            val effH = (if (isQ) clip.width else clip.height).coerceAtLeast(1).toFloat()
            return project.aspectRatio.ratio ?: (effW / effH)
        }

        fun materializeFallbackSubtitlesIfNeeded() {
            if (!fallbackSubsInserted &&
                captionsFallback.isNotEmpty() &&
                project.textOverlays.none { it.isSubtitle } &&
                project.clips.isNotEmpty()
            ) {
                fallbackSubsInserted = true
                val workingTracks = project.tracks.toMutableList()
                val subTrackId = workingTracks.firstOrNull {
                    it.type == EditorTrackType.TEXT && it.id == EditorTextOverlay.DEFAULT_SUBTITLE_TRACK_ID
                }?.id ?: EditorTextOverlay.DEFAULT_SUBTITLE_TRACK_ID.also { id ->
                    val nextOrder = (workingTracks.filter { it.type == EditorTrackType.TEXT }.maxOfOrNull { it.orderIndex } ?: -1) + 1
                    workingTracks += EditorTrack(id = id, type = EditorTrackType.TEXT, name = "Sub", orderIndex = nextOrder)
                }
                val mappedSubs = AiTimelineBuilder.remapSourceCaptionsToTimeline(
                    captions = captionsFallback,
                    timelineClips = project.clips.filter { !it.isImage }.ifEmpty { project.clips },
                    subtitleTrackId = subTrackId
                )
                if (mappedSubs.isNotEmpty()) {
                    project = project.copy(tracks = workingTracks, textOverlays = (project.textOverlays + mappedSubs).sortedBy { it.startMs })
                }
            }
        }

        for ((validIdx, op) in validation.validOps.withIndex()) {
            val appliedBefore = applied
            val skippedBefore = skipped
            val skippedOpsBefore = skippedOps.size
            val kind = op.op.trim().lowercase(Locale.US)
            when (kind) {
                "set_aspect_ratio" -> {
                    val preset = parseAspectRatioPreset(op.aspectRatio)
                    if (preset != null) {
                        project = project.copy(aspectRatio = preset)
                        val clampedClips = project.clips.map { c ->
                            if (!c.fillAspectFrame) c else {
                                val stageW = stageAspectForClip(c) * 1080f
                                val bounds = c.computeCoverAndPanBounds(stageW, 1080f, c.scale)
                                c.copy(
                                    offsetXFraction = c.offsetXFraction.coerceIn(-bounds.maxOffsetX, bounds.maxOffsetX),
                                    offsetYFraction = c.offsetYFraction.coerceIn(-bounds.maxOffsetY, bounds.maxOffsetY)
                                )
                            }
                        }
                        project = project.copy(clips = clampedClips)
                        applied++
                        notes += "aspect ${preset.label}"
                    }
                }
                "split_clip" -> {
                    val target = resolveStableClip(project, op.clipId, tempClipIds)
                    val atMs = ((op.atTimelineSec ?: op.startSec) ?: -1.0) * 1000.0
                    val splitMs = atMs.roundToLong()
                    if (target != null && !target.isImage &&
                        !isTrackLocked(target.trackId) &&
                        splitMs > target.timelineStartMs + 250L &&
                        splitMs < target.timelineEndMs - 250L
                    ) {
                        val elapsedTimelineMs = splitMs - target.timelineStartMs
                        val splitSourceMs = (target.trimStartMs + (elapsedTimelineMs * target.speed).roundToLong())
                            .coerceIn(target.trimStartMs + 250L, target.trimEndMs - 250L)
                        val totalEffSec = (target.effectiveDurationMs / 1000.0).coerceAtLeast(0.25)
                        val splitEffSec = ((splitSourceMs - target.trimStartMs) / (1000.0 * target.speed)).coerceIn(0.05, totalEffSec - 0.05)
                        val leftClipKfs = KeyframeInterpolator.sliceKeyframes(target.keyframes, 0.0, splitEffSec)
                        val rightClipKfs = KeyframeInterpolator.sliceKeyframes(target.keyframes, splitEffSec, totalEffSec)

                        val linkedAud = target.linkGroupId?.let { lid ->
                            project.audioTracks.firstOrNull { it.linkGroupId == lid }
                        }
                        val hasLinkedAudio = linkedAud != null
                        val leftLink = if (hasLinkedAudio) UUID.randomUUID().toString() else null
                        val rightLink = if (hasLinkedAudio) UUID.randomUUID().toString() else null

                        val leftClip = target.copy(
                            trimEndMs = splitSourceMs,
                            fadeOutMs = 0L,
                            linkGroupId = leftLink,
                            keyframes = leftClipKfs
                        )
                        val rightClip = target.copy(
                            id = UUID.randomUUID().toString(),
                            timelineStartMs = leftClip.timelineEndMs,
                            trimStartMs = splitSourceMs,
                            fadeInMs = 0L,
                            transitionInType = EditorTransitionType.NONE,
                            linkGroupId = rightLink,
                            keyframes = rightClipKfs
                        )
                        val newClips = project.clips.flatMap { c ->
                            if (c.id == target.id) listOf(leftClip, rightClip) else listOf(c)
                        }
                        val newAudios = if (linkedAud != null && !isTrackLocked(linkedAud.trackId)) {
                            val audTotalSec = (linkedAud.trimmedDurationMs / 1000.0).coerceAtLeast(0.25)
                            val audSplitSec = splitEffSec.coerceIn(0.05, (audTotalSec - 0.05).coerceAtLeast(0.05))
                            val leftAud = linkedAud.copy(
                                trimEndMs = splitSourceMs.coerceIn(linkedAud.trimStartMs + 250L, linkedAud.durationMs),
                                fadeOutMs = 80L,
                                linkGroupId = leftLink,
                                keyframes = KeyframeInterpolator.sliceKeyframes(linkedAud.keyframes, 0.0, audSplitSec)
                            )
                            val rightAud = linkedAud.copy(
                                id = UUID.randomUUID().toString(),
                                startOffsetMs = leftClip.timelineEndMs,
                                trimStartMs = splitSourceMs.coerceIn(0L, (linkedAud.durationMs - 250L).coerceAtLeast(0L)),
                                fadeInMs = 80L,
                                linkGroupId = rightLink,
                                keyframes = KeyframeInterpolator.sliceKeyframes(linkedAud.keyframes, audSplitSec, audTotalSec)
                            )
                            project.audioTracks.flatMap { a ->
                                if (a.id == linkedAud.id) listOf(leftAud, rightAud) else listOf(a)
                            }
                        } else {
                            project.audioTracks
                        }
                        project = project.copy(clips = newClips, audioTracks = newAudios)
                        createdClipIds += rightClip.id
                        registerTempClipAliases(op, rightClip.id)
                        if (!isOverlayVideoTrack(target.trackId)) {
                            project = packVideoTrack(project, target.trackId)
                        }
                        applied++
                        notes += "split clip"
                    }
                }
                "trim_clip" -> {
                    val target = resolveStableClip(project, op.clipId, tempClipIds)
                    if (target != null && !target.isImage && !isTrackLocked(target.trackId)) {
                        val isOverlay = isOverlayVideoTrack(target.trackId)
                        val newStart = op.trimStartSec?.let {
                            (it * 1000.0).roundToLong().coerceIn(0L, target.sourceDurationMs - 250L)
                        } ?: target.trimStartMs
                        val newEnd = op.trimEndSec?.let {
                            (it * 1000.0).roundToLong().coerceIn(newStart + 250L, target.sourceDurationMs)
                        } ?: target.trimEndMs.coerceAtLeast(newStart + 250L)
                        val deltaTrimStartEffSec = ((newStart - target.trimStartMs) / (1000.0 * target.speed))
                        val newEffDurSec = (((newEnd - newStart) / target.speed) / 1000.0).coerceAtLeast(0.25)
                        val updatedKfs = target.keyframes.mapValues { (_, list) ->
                            list.mapNotNull { kf ->
                                val shifted = kf.timeOffsetSec - deltaTrimStartEffSec
                                if (shifted in -0.05..newEffDurSec + 0.05) {
                                    kf.copy(timeOffsetSec = shifted.coerceIn(0.0, newEffDurSec))
                                } else null
                            }.sortedBy { it.timeOffsetSec }
                        }.filterValues { it.isNotEmpty() }

                        // Never ripple other overlay clips on V2+ when trimming a single B-roll overlay
                        val downstreamLinkIds = if (!isOverlay) {
                            project.clips
                                .filter { it.trackId == target.trackId && it.timelineStartMs > target.timelineStartMs }
                                .mapNotNull { it.linkGroupId }
                                .toSet()
                        } else emptySet()

                        val updatedTarget = target.copy(trimStartMs = newStart, trimEndMs = newEnd, keyframes = updatedKfs)
                        val deltaEffMs = updatedTarget.timelineEndMs - target.timelineEndMs
                        val linkedId = target.linkGroupId
                        val newClips = project.clips.map { c ->
                            when {
                                c.id == target.id -> updatedTarget
                                !isOverlay && c.trackId == target.trackId && c.timelineStartMs > target.timelineStartMs ->
                                    c.copy(timelineStartMs = (c.timelineStartMs + deltaEffMs).coerceAtLeast(0L))
                                else -> c
                            }
                        }
                        val newAudios = project.audioTracks.map { a ->
                            when {
                                linkedId != null && a.linkGroupId == linkedId && !isTrackLocked(a.trackId) ->
                                    a.copy(
                                        trimStartMs = newStart.coerceIn(0L, (a.durationMs - 250L).coerceAtLeast(0L)),
                                        trimEndMs = newEnd.coerceIn(250L, a.durationMs),
                                        keyframes = a.keyframes.mapValues { (_, list) ->
                                            list.mapNotNull { kf ->
                                                val shifted = kf.timeOffsetSec - deltaTrimStartEffSec
                                                if (shifted in -0.05..newEffDurSec + 0.05) {
                                                    kf.copy(timeOffsetSec = shifted.coerceIn(0.0, newEffDurSec))
                                                } else null
                                            }.sortedBy { it.timeOffsetSec }
                                        }.filterValues { it.isNotEmpty() }
                                    )
                                !isOverlay && a.linkGroupId != null && a.linkGroupId in downstreamLinkIds && !isTrackLocked(a.trackId) ->
                                    a.copy(startOffsetMs = (a.startOffsetMs + deltaEffMs).coerceAtLeast(0L))
                                else -> a
                            }
                        }
                        project = project.copy(clips = newClips, audioTracks = newAudios)
                        if (!isOverlay) {
                            project = packVideoTrack(project, target.trackId)
                            if (deltaEffMs != 0L) {
                                if (shiftAndTrimSubtitlesForEdit(target.timelineStartMs, target.timelineEndMs, deltaEffMs)) {
                                    notes += "synced subtitles"
                                }
                                if (hasUnlinkedAudioTracks()) {
                                    notes += "review unlinked audio timing"
                                }
                            }
                        }
                        applied++
                    }
                }
                "delete_clip" -> {
                    val target = resolveStableClip(project, op.clipId, tempClipIds)
                    if (target != null && !isTrackLocked(target.trackId)) {
                        val isOverlay = isOverlayVideoTrack(target.trackId)
                        val remaining = project.clips.filterNot { it.id == target.id }
                        val newAudios = if (target.linkGroupId != null) {
                            project.audioTracks.filterNot {
                                it.linkGroupId == target.linkGroupId && !isTrackLocked(it.trackId)
                            }
                        } else project.audioTracks
                        val nextBase = project.copy(clips = remaining, audioTracks = newAudios)
                        project = if (isOverlay) {
                            nextBase
                        } else {
                            packVideoTrack(nextBase, target.trackId)
                        }
                        if (!isOverlay) {
                            if (shiftAndTrimSubtitlesForEdit(target.timelineStartMs, target.timelineEndMs, -target.effectiveDurationMs, deleteInsideRange = true)) {
                                notes += "synced subtitles"
                            }
                            if (hasUnlinkedAudioTracks()) {
                                notes += "review unlinked audio timing"
                            }
                        }
                        applied++
                        notes += "deleted clip"
                    }
                }
                "reorder_clip" -> {
                    val target = resolveTargetClip(project, op.clipId, op.clipIndex, initialClipIds, createdClipIds, tempClipIds)
                    val toIdx = op.toIndex
                    if (target != null && toIdx != null && !isTrackLocked(target.trackId)) {
                        val sameTrack = project.clips.filter { it.trackId == target.trackId }.sortedBy { it.timelineStartMs }.toMutableList()
                        val curIdx = sameTrack.indexOfFirst { it.id == target.id }
                        if (curIdx >= 0) {
                            val clampedDest = toIdx.coerceIn(0, sameTrack.lastIndex)
                            val moved = sameTrack.removeAt(curIdx)
                            sameTrack.add(clampedDest, moved)
                            val others = project.clips.filterNot { it.trackId == target.trackId }
                            project = packVideoTrack(project.copy(clips = others + sameTrack), target.trackId)
                            applied++
                        }
                    }
                }
                "set_clip_speed" -> {
                    val targets = resolveTargetClipsOrAll(project, op.clipId, op.clipIndex, initialClipIds, createdClipIds, tempClipIds)
                        .filter { !isTrackLocked(it.trackId) && !it.isImage }
                    val spd = op.speed?.toFloat()?.coerceIn(0.25f, 4.0f)
                    if (targets.isNotEmpty() && spd != null) {
                        val targetIds = targets.map { it.id }.toSet()
                        val linkIds = targets.mapNotNull { it.linkGroupId }.toSet()
                        val oldV1Spans = targets.filterNot { isOverlayVideoTrack(it.trackId) }.sortedBy { it.timelineStartMs }
                        val updatedClips = project.clips.map { c ->
                            if (c.id !in targetIds) c else {
                                val ratio = (c.speed / spd).toDouble()
                                val newKfs = c.keyframes.mapValues { (_, list) ->
                                    list.map { kf -> kf.copy(timeOffsetSec = kf.timeOffsetSec * ratio) }
                                }
                                c.copy(speed = spd, keyframes = newKfs)
                            }
                        }
                        val updatedAudios = project.audioTracks.map { a ->
                            if (a.linkGroupId != null && a.linkGroupId in linkIds && !isTrackLocked(a.trackId)) {
                                val ratio = (a.speed / spd).toDouble()
                                val newAudKfs = a.keyframes.mapValues { (_, list) ->
                                    list.map { kf -> kf.copy(timeOffsetSec = kf.timeOffsetSec * ratio) }
                                }
                                a.copy(speed = spd, keyframes = newAudKfs)
                            } else a
                        }
                        var nextProj = project.copy(clips = updatedClips, audioTracks = updatedAudios)
                        targets.map { it.trackId }.distinct().filterNot { isOverlayVideoTrack(it) }.forEach { tid ->
                            nextProj = packVideoTrack(nextProj, tid)
                        }
                        project = nextProj
                        if (oldV1Spans.isNotEmpty()) {
                            var subChanged = false
                            val speedRatioByClip = oldV1Spans.associate { it.id to (it.speed / spd).toDouble() }
                            val newClipById = project.clips.associateBy { it.id }
                            val syncedSubs = project.textOverlays.map { ov ->
                                if (!ov.isSubtitle || isTrackLocked(ov.trackId)) return@map ov
                                val matchedOld = oldV1Spans.firstOrNull { ov.startMs >= it.timelineStartMs && ov.startMs < it.timelineEndMs }
                                if (matchedOld != null) {
                                    val newClip = newClipById[matchedOld.id] ?: return@map ov
                                    val r = speedRatioByClip[matchedOld.id] ?: 1.0
                                    val ns = newClip.timelineStartMs + ((ov.startMs - matchedOld.timelineStartMs) * r).roundToLong()
                                    val ne = (newClip.timelineStartMs + ((ov.endMs - matchedOld.timelineStartMs) * r).roundToLong())
                                        .coerceAtLeast(ns + 150L)
                                    if (ns != ov.startMs || ne != ov.endMs) subChanged = true
                                    ov.copy(startMs = ns, endMs = ne)
                                } else {
                                    val deltaBefore = oldV1Spans
                                        .filter { it.timelineEndMs <= ov.startMs }
                                        .sumOf { oldC -> (newClipById[oldC.id]?.effectiveDurationMs ?: oldC.effectiveDurationMs) - oldC.effectiveDurationMs }
                                    if (deltaBefore != 0L) {
                                        subChanged = true
                                        val ns = (ov.startMs + deltaBefore).coerceAtLeast(0L)
                                        val ne = (ov.endMs + deltaBefore).coerceAtLeast(ns + 150L)
                                        ov.copy(startMs = ns, endMs = ne)
                                    } else ov
                                }
                            }.sortedBy { it.startMs }
                            if (subChanged) {
                                project = project.copy(textOverlays = syncedSubs)
                                notes += "synced subtitles"
                            }
                            if (hasUnlinkedAudioTracks()) {
                                notes += "review unlinked audio timing"
                            }
                        }
                        applied++
                    }
                }
                "set_transform" -> {
                    val targets = resolveTargetClipsOrAll(project, op.clipId, op.clipIndex, initialClipIds, createdClipIds, tempClipIds)
                        .filter { !isTrackLocked(it.trackId) }
                    if (targets.isNotEmpty()) {
                        val targetIds = targets.map { it.id }.toSet()
                        val stageH = 1080f
                        project = project.copy(
                            clips = project.clips.map { c ->
                                if (c.id !in targetIds) return@map c
                                val stageW = stageAspectForClip(c) * stageH
                                val nextScale = op.scale?.toFloat()?.coerceIn(0.2f, 4.0f) ?: c.scale
                                val nextEndScale = op.endScale?.toFloat()?.coerceIn(0.2f, 4.0f) ?: c.endScale
                                val nextFill = op.fillAspectFrame ?: c.fillAspectFrame
                                val bounds = c.copy(fillAspectFrame = nextFill, scale = nextScale)
                                    .computeCoverAndPanBounds(stageW, stageH, nextScale)
                                val rawX = op.offsetX?.toFloat() ?: c.offsetXFraction
                                val rawY = op.offsetY?.toFloat() ?: c.offsetYFraction
                                val safeX = if (nextFill) rawX.coerceIn(-bounds.maxOffsetX, bounds.maxOffsetX) else rawX.coerceIn(-1f, 1f)
                                val safeY = if (nextFill) rawY.coerceIn(-bounds.maxOffsetY, bounds.maxOffsetY) else rawY.coerceIn(-1f, 1f)
                                val nextRot = op.rotationDeg?.let { (((it % 360) + 360) % 360 / 90) * 90 } ?: c.rotationDeg
                                val nextFreeRot = op.freeRotationDeg?.toFloat()?.coerceIn(-180f, 180f) ?: c.freeRotationDeg
                                val nextOpacity = op.opacity?.toFloat()?.coerceIn(0f, 1f) ?: c.opacity
                                c.copy(
                                    scale = nextScale,
                                    endScale = nextEndScale,
                                    offsetXFraction = safeX,
                                    offsetYFraction = safeY,
                                    rotationDeg = nextRot,
                                    freeRotationDeg = nextFreeRot,
                                    flipH = op.flipH ?: c.flipH,
                                    flipV = op.flipV ?: c.flipV,
                                    opacity = nextOpacity,
                                    fillAspectFrame = nextFill
                                )
                            }
                        )
                        applied++
                    }
                }
                "add_keyframe" -> {
                    val prop = AnimatableProperty.fromId(op.property)
                    val valFloat = op.value?.toFloat()
                    val tOff = op.timeOffsetSec
                    if (prop != null && valFloat != null && tOff != null) {
                        val easing = parseEasing(op.easing)
                        if (!op.audioId.isNullOrBlank()) {
                            val targetAudio = project.audioTracks.firstOrNull { it.id == op.audioId }
                            if (targetAudio != null && !isTrackLocked(targetAudio.trackId)) {
                                val maxSec = (targetAudio.trimmedDurationMs / 1000.0).coerceAtLeast(0.25)
                                val clamped = prop.clamp(valFloat)
                                val kf = Keyframe(timeOffsetSec = tOff.coerceIn(0.0, maxSec), value = clamped, easing = easing)
                                val nextMap = targetAudio.keyframes.toMutableMap()
                                val existing = (nextMap[prop] ?: emptyList()).filterNot { abs(it.timeOffsetSec - kf.timeOffsetSec) < 0.05 }
                                nextMap[prop] = (existing + kf).sortedBy { it.timeOffsetSec }
                                project = project.copy(
                                    audioTracks = project.audioTracks.map { if (it.id == targetAudio.id) it.copy(keyframes = nextMap) else it }
                                )
                                applied++
                            }
                        } else if (!op.textId.isNullOrBlank() || op.textIndex != null) {
                            val targetText = resolveTargetText(project, op.textId, op.textIndex, initialTextIds, createdTextIds)
                            if (targetText != null && !isTrackLocked(targetText.trackId)) {
                                val maxSec = (targetText.durationMs / 1000.0).coerceAtLeast(0.25)
                                val textClamped = when (prop) {
                                    AnimatableProperty.POSITION_X, AnimatableProperty.POSITION_Y -> valFloat.coerceIn(0.08f, 0.92f)
                                    AnimatableProperty.SCALE -> valFloat.coerceIn(0.4f, 3.0f)
                                    else -> prop.clamp(valFloat)
                                }
                                val kf = Keyframe(timeOffsetSec = tOff.coerceIn(0.0, maxSec), value = textClamped, easing = easing)
                                val nextMap = targetText.keyframes.toMutableMap()
                                val existing = (nextMap[prop] ?: emptyList()).filterNot { abs(it.timeOffsetSec - kf.timeOffsetSec) < 0.05 }
                                nextMap[prop] = (existing + kf).sortedBy { it.timeOffsetSec }
                                project = project.copy(
                                    textOverlays = project.textOverlays.map { if (it.id == targetText.id) it.copy(keyframes = nextMap) else it }
                                )
                                applied++
                            }
                        } else if (op.clipId.equals("all", ignoreCase = true)) {
                            val targets = resolveTargetClipsOrAll(project, op.clipId, op.clipIndex, initialClipIds, createdClipIds, tempClipIds)
                                .filter { !isTrackLocked(it.trackId) }
                            if (targets.isNotEmpty()) {
                                val targetIds = targets.map { it.id }.toSet()
                                val clamped = prop.clamp(valFloat)
                                project = project.copy(
                                    clips = project.clips.map { c ->
                                        if (c.id !in targetIds) c else {
                                            val maxSec = (c.effectiveDurationMs / 1000.0).coerceAtLeast(0.25)
                                            val kf = Keyframe(timeOffsetSec = tOff.coerceIn(0.0, maxSec), value = clamped, easing = easing)
                                            val nextMap = c.keyframes.toMutableMap()
                                            val existing = (nextMap[prop] ?: emptyList()).filterNot { abs(it.timeOffsetSec - kf.timeOffsetSec) < 0.05 }
                                            nextMap[prop] = (existing + kf).sortedBy { it.timeOffsetSec }
                                            c.copy(keyframes = nextMap)
                                        }
                                    }
                                )
                                applied++
                            }
                        } else {
                            val targetClip = resolveTargetClip(project, op.clipId, op.clipIndex, initialClipIds, createdClipIds, tempClipIds)
                            if (targetClip != null && !isTrackLocked(targetClip.trackId)) {
                                val maxSec = (targetClip.effectiveDurationMs / 1000.0).coerceAtLeast(0.25)
                                val clamped = prop.clamp(valFloat)
                                val kf = Keyframe(timeOffsetSec = tOff.coerceIn(0.0, maxSec), value = clamped, easing = easing)
                                val nextMap = targetClip.keyframes.toMutableMap()
                                val existing = (nextMap[prop] ?: emptyList()).filterNot { abs(it.timeOffsetSec - kf.timeOffsetSec) < 0.05 }
                                nextMap[prop] = (existing + kf).sortedBy { it.timeOffsetSec }
                                project = project.copy(
                                    clips = project.clips.map { if (it.id == targetClip.id) it.copy(keyframes = nextMap) else it }
                                )
                                applied++
                            }
                        }
                    }
                }
                "apply_motion_preset" -> {
                    val preset = op.motionPreset?.trim()?.lowercase(Locale.US).orEmpty()
                    if (!AiTimelineBuilder.isKnownMotionPreset(preset)) {
                        skipped++
                        notes += "skipped unknown motion preset '$preset'"
                    } else {
                        val targets = resolveTargetClipsOrAll(project, op.clipId, op.clipIndex, initialClipIds, createdClipIds, tempClipIds)
                            .filter { !isTrackLocked(it.trackId) }
                        if (targets.isNotEmpty()) {
                            val targetIds = targets.map { it.id }.toSet()
                            val stageH = 1080f
                            project = project.copy(
                                clips = project.clips.map { c ->
                                    if (c.id !in targetIds) return@map c
                                    val stageW = stageAspectForClip(c) * stageH
                                    val effSec = (c.effectiveDurationMs / 1000.0).coerceAtLeast(0.25)
                                    val bounds = c.computeCoverAndPanBounds(stageW, stageH, c.scale)
                                    val kfMap = c.keyframes.mapValues { it.value.toMutableList() }.toMutableMap()
                                    if (preset == "none") {
                                        kfMap.remove(AnimatableProperty.SCALE)
                                    } else {
                                        kfMap.remove(AnimatableProperty.SCALE)
                                        // Preserve existing POSITION_X / POSITION_Y face-pan keyframes on impact_shake.
                                        AiTimelineBuilder.applyMotionPresetKeyframes(
                                            preset = preset,
                                            shakeIntensity = op.shakeIntensity ?: 0.55,
                                            effDurSec = effSec,
                                            baseScale = c.scale,
                                            baseOffsetX = c.offsetXFraction,
                                            maxPanX = bounds.maxOffsetX.coerceAtLeast(0.08f),
                                            maxPanY = bounds.maxOffsetY.coerceAtLeast(0.08f),
                                            kfMap = kfMap,
                                            baseOffsetY = c.offsetYFraction,
                                            baseRotationDeg = c.freeRotationDeg,
                                            allowOverrideAutoZoom = true
                                        )
                                    }
                                    c.copy(keyframes = kfMap.mapValues { (_, list) -> list.sortedBy { it.timeOffsetSec } })
                                }
                            )
                            applied++
                        }
                    }
                }
                "set_transition" -> {
                    val clipsByTrack = project.clips.groupBy { it.trackId }.mapValues { (_, list) ->
                        list.sortedBy { it.timelineStartMs }
                    }
                    val eligibleTargetIds = resolveTargetClipsOrAll(project, op.clipId, op.clipIndex, initialClipIds, createdClipIds, tempClipIds)
                        .filter { !isTrackLocked(it.trackId) }
                        .filter { c ->
                            val trackClips = clipsByTrack[c.trackId].orEmpty()
                            val pos = trackClips.indexOfFirst { it.id == c.id }
                            pos > 0 && abs(c.timelineStartMs - trackClips[pos - 1].timelineEndMs) <= 10L
                        }
                        .map { it.id }
                        .toSet()
                    val trans = AiTimelineBuilder.mapTransitionType(op.transitionIn.orEmpty())
                    val durMs = ((op.transitionDurationSec ?: 0.45) * 1000.0).roundToLong().coerceIn(200L, 1200L)
                    if (eligibleTargetIds.isNotEmpty()) {
                        project = project.copy(
                            clips = project.clips.map { c ->
                                if (c.id in eligibleTargetIds) {
                                    c.copy(transitionInType = trans, transitionInDurationMs = durMs)
                                } else c
                            }
                        )
                        applied++
                    }
                }
                "set_fades" -> {
                    val reqFadeIn = op.fadeInSec?.let { (it.coerceIn(0.0, 2.0) * 1000.0).roundToLong() }
                    val reqFadeOut = op.fadeOutSec?.let { (it.coerceIn(0.0, 2.0) * 1000.0).roundToLong() }
                    if (!op.audioId.isNullOrBlank()) {
                        val targetAudio = project.audioTracks.firstOrNull { it.id == op.audioId }
                        if (targetAudio != null && !isTrackLocked(targetAudio.trackId)) {
                            val dur = targetAudio.trimmedDurationMs.coerceAtLeast(100L)
                            val fi = (reqFadeIn ?: targetAudio.fadeInMs).coerceIn(0L, dur)
                            val fo = (reqFadeOut ?: targetAudio.fadeOutMs).coerceIn(0L, (dur - fi).coerceAtLeast(0L))
                            project = project.copy(
                                audioTracks = project.audioTracks.map { a ->
                                    if (a.id == targetAudio.id) a.copy(fadeInMs = fi, fadeOutMs = fo) else a
                                }
                            )
                            applied++
                        }
                    } else {
                        val targets = resolveTargetClipsOrAll(project, op.clipId, op.clipIndex, initialClipIds, createdClipIds, tempClipIds)
                            .filter { !isTrackLocked(it.trackId) }
                        if (targets.isNotEmpty()) {
                            val targetIds = targets.map { it.id }.toSet()
                            val linkIds = targets.mapNotNull { it.linkGroupId }.toSet()
                            project = project.copy(
                                clips = project.clips.map { c ->
                                    if (c.id !in targetIds) c else {
                                        val dur = c.effectiveDurationMs.coerceAtLeast(100L)
                                        val fi = (reqFadeIn ?: c.fadeInMs).coerceIn(0L, dur)
                                        val fo = (reqFadeOut ?: c.fadeOutMs).coerceIn(0L, (dur - fi).coerceAtLeast(0L))
                                        c.copy(fadeInMs = fi, fadeOutMs = fo)
                                    }
                                },
                                audioTracks = project.audioTracks.map { a ->
                                    if (a.linkGroupId == null || a.linkGroupId !in linkIds || isTrackLocked(a.trackId)) a else {
                                        val dur = a.trimmedDurationMs.coerceAtLeast(100L)
                                        val fi = (reqFadeIn ?: a.fadeInMs).coerceIn(0L, dur)
                                        val fo = (reqFadeOut ?: a.fadeOutMs).coerceIn(0L, (dur - fi).coerceAtLeast(0L))
                                        a.copy(fadeInMs = fi, fadeOutMs = fo)
                                    }
                                }
                            )
                            applied++
                        }
                    }
                }
                "set_color" -> {
                    if (!op.colorPreset.isNullOrBlank() && !AiTimelineBuilder.isKnownColorPreset(op.colorPreset)) {
                        skipped++
                        notes += "skipped unknown color preset '${op.colorPreset}'"
                    } else {
                        val targets = resolveTargetClipsOrAll(project, op.clipId, op.clipIndex, initialClipIds, createdClipIds, tempClipIds)
                            .filter { !isTrackLocked(it.trackId) }
                        if (targets.isNotEmpty()) {
                            val targetIds = targets.map { it.id }.toSet()
                            project = project.copy(
                                clips = project.clips.map { c ->
                                    if (c.id !in targetIds) return@map c
                                    val baseGrade = if (!op.colorPreset.isNullOrBlank()) {
                                        AiTimelineBuilder.mapColorPresetToGrade(op.colorPreset)
                                    } else {
                                        c.colorGrade
                                    }
                                val bands = baseGrade.normalizedBands().toMutableList()
                                val bIdx = op.hslBandIndex
                                if (bIdx != null && bIdx in 0 until HslBandShift.BAND_COUNT) {
                                    val prev = bands[bIdx]
                                    bands[bIdx] = prev.copy(
                                        hue = op.hslHue?.toFloat()?.coerceIn(-1f, 1f) ?: prev.hue,
                                        saturation = op.hslSaturation?.toFloat()?.coerceIn(-1f, 1f) ?: prev.saturation,
                                        luminance = op.hslLuminance?.toFloat()?.coerceIn(-1f, 1f) ?: prev.luminance
                                    )
                                }
                                val nextGrade = baseGrade.copy(
                                    brightness = op.brightness?.toFloat()?.coerceIn(-0.5f, 0.5f) ?: baseGrade.brightness,
                                    contrast = op.contrast?.toFloat()?.coerceIn(0.5f, 1.8f) ?: baseGrade.contrast,
                                    saturation = op.saturation?.toFloat()?.coerceIn(0.0f, 2.0f) ?: baseGrade.saturation,
                                    warmth = op.warmth?.toFloat()?.coerceIn(-1.0f, 1.0f) ?: baseGrade.warmth,
                                    tint = op.tint?.toFloat()?.coerceIn(-1.0f, 1.0f) ?: baseGrade.tint,
                                    highlights = op.highlights?.toFloat()?.coerceIn(-1.0f, 1.0f) ?: baseGrade.highlights,
                                    shadows = op.shadows?.toFloat()?.coerceIn(-1.0f, 1.0f) ?: baseGrade.shadows,
                                    sharpen = op.sharpen?.toFloat()?.coerceIn(0.0f, 1.0f) ?: baseGrade.sharpen,
                                    vignette = op.vignette?.toFloat()?.coerceIn(0.0f, 1.0f) ?: baseGrade.vignette,
                                    hslBands = bands
                                )
                                c.copy(colorGrade = nextGrade)
                            }
                        )
                        applied++
                        notes += "updated color"
                        }
                    }
                }
                "add_text" -> {
                    val txt = op.text?.trim().orEmpty()
                    if (txt.isNotEmpty()) {
                        val existingTextTrack = project.tracks.firstOrNull {
                            it.type == EditorTrackType.TEXT && it.id != EditorTextOverlay.DEFAULT_SUBTITLE_TRACK_ID
                        }
                        if (existingTextTrack != null && existingTextTrack.locked) {
                            // Never insert onto a locked text track
                            skipped++
                        } else {
                            val isLowerThird = op.lowerThirdPreset == true
                            val rawStartMs = ((op.startSec ?: if (isLowerThird) 0.5 else 0.0) * 1000.0).roundToLong().coerceAtLeast(0L)
                            val rawEndMs = ((op.endSec ?: ((rawStartMs + if (isLowerThird) 3800L else 3000L) / 1000.0)) * 1000.0).roundToLong()
                            val hasMediaSpan = project.clips.isNotEmpty() || project.audioTracks.isNotEmpty()
                            val totalHorizonMs = if (hasMediaSpan) {
                                maxOf(project.totalDurationMs, 1_000L)
                            } else {
                                maxOf(rawEndMs, rawStartMs + 3_000L, 3_000L)
                            }
                            val startMs = rawStartMs.coerceIn(0L, (totalHorizonMs - 250L).coerceAtLeast(0L))
                            val endMs = rawEndMs.coerceIn(startMs + 250L, maxOf(totalHorizonMs, startMs + 250L))
                            val rawX = (op.normalizedX ?: if (isLowerThird) 0.28 else 0.5).toFloat()
                            val rawY = (op.normalizedY ?: if (isLowerThird) 0.68 else 0.24).toFloat()
                            val (safeX, safeY) = clampOverlaySafe(rawX, rawY)
                            val fontKey = AiTimelineBuilder.mapCaptionFont(op.fontKey ?: if (isLowerThird) "poppins" else "montserrat")
                            val anim = TextAnimationStyle.fromId(op.animationStyle ?: if (isLowerThird) "slide_up" else "pop")
                            val textColor = parseColorHex(op.colorHex) ?: 0xFFFFFFFFL
                            val pillColor = parseColorHex(op.pillColorHex) ?: 0xFF08080AL
                            val combinedText = if (isLowerThird && !op.subtitleLabel.isNullOrBlank()) {
                                "$txt\n${op.subtitleLabel.trim()}"
                            } else {
                                txt
                            }

                            val workingTracks = project.tracks.toMutableList()
                            val textTrackId = existingTextTrack?.id ?: EditorTextOverlay.DEFAULT_TEXT_TRACK_ID.also { id ->
                                val nextOrder = (workingTracks.filter { it.type == EditorTrackType.TEXT }.maxOfOrNull { it.orderIndex } ?: -1) + 1
                                workingTracks += EditorTrack(
                                    id = id,
                                    type = EditorTrackType.TEXT,
                                    name = "T1",
                                    orderIndex = nextOrder
                                )
                            }
                            val ov = EditorTextOverlay(
                                trackId = textTrackId,
                                text = combinedText.take(140),
                                startMs = startMs,
                                endMs = endMs,
                                normalizedX = safeX,
                                normalizedY = safeY,
                                scale = op.scale?.toFloat()?.coerceIn(0.4f, 3.0f) ?: 1f,
                                rotationDeg = op.rotationDeg?.toFloat()?.coerceIn(-180f, 180f) ?: 0f,
                                fontSizeSp = op.fontSizeSp?.toFloat()?.coerceIn(10f, 64f) ?: if (isLowerThird) 19f else 26f,
                                fontKey = fontKey,
                                colorHex = textColor,
                                hasBackgroundPill = op.hasBackgroundPill ?: true,
                                pillColorHex = pillColor,
                                pillOpacity = op.pillOpacity?.toFloat()?.coerceIn(0f, 1f) ?: if (isLowerThird) 0.85f else 0.75f,
                                isSubtitle = false,
                                opacity = op.opacity?.toFloat()?.coerceIn(0f, 1f) ?: 1f,
                                animationStyle = anim
                            )
                            createdTextIds += ov.id
                            op.tempId?.trim()?.takeIf { it.isNotEmpty() }?.let { tempTextIds[it] = ov.id }
                            project = project.copy(
                                tracks = workingTracks,
                                textOverlays = (project.textOverlays + ov).sortedBy { it.startMs }
                            )
                            applied++
                            notes += if (isLowerThird) "added lower-third" else "added text"
                        }
                    }
                }
                "update_text" -> {
                    val target = resolveStableText(project, op.textId, tempTextIds)
                    if (target != null && !isTrackLocked(target.trackId)) {
                        val hasMediaSpan = project.clips.isNotEmpty() || project.audioTracks.isNotEmpty()
                        val rawStart = op.startSec?.let { (it * 1000.0).roundToLong().coerceAtLeast(0L) } ?: target.startMs
                        val rawEnd = op.endSec?.let { (it * 1000.0).roundToLong() } ?: target.endMs
                        val maxSpanMs = if (hasMediaSpan) maxOf(project.totalDurationMs, target.endMs, 1_000L) else maxOf(rawEnd, target.endMs, 3_000L)
                        val newStart = rawStart.coerceIn(0L, (maxSpanMs - 250L).coerceAtLeast(0L))
                        val newEnd = rawEnd.coerceIn(newStart + 250L, maxOf(maxSpanMs, newStart + 250L))
                        val newDurSec = ((newEnd - newStart) / 1000.0).coerceAtLeast(0.25)
                        val remappedKfs = target.keyframes.mapValues { (_, list) ->
                            list.map { kf -> kf.copy(timeOffsetSec = kf.timeOffsetSec.coerceIn(0.0, newDurSec)) }
                                .sortedBy { it.timeOffsetSec }
                        }
                        val rawX = op.normalizedX?.toFloat() ?: target.normalizedX
                        val rawY = op.normalizedY?.toFloat() ?: target.normalizedY
                        val (safeX, safeY) = clampOverlaySafe(rawX, rawY)
                        val nextFont = op.fontKey?.let { AiTimelineBuilder.mapCaptionFont(it) } ?: target.fontKey
                        val nextColor = parseColorHex(op.colorHex) ?: target.colorHex
                        val nextPill = parseColorHex(op.pillColorHex) ?: target.pillColorHex
                        val nextAnim = op.animationStyle?.let { TextAnimationStyle.fromId(it) } ?: target.animationStyle
                        val nextText = op.text?.trim()?.takeIf { it.isNotEmpty() } ?: target.text
                        val nextHighlights = when {
                            op.highlightWords != null -> SubtitleHighlightUtil.indicesForHighlightWords(nextText, op.highlightWords)
                            nextText != target.text -> emptySet()
                            else -> target.highlightedWordIndices
                        }
                        project = project.copy(
                            textOverlays = project.textOverlays.map { ov ->
                                if (ov.id != target.id) ov else ov.copy(
                                    text = nextText,
                                    startMs = newStart,
                                    endMs = newEnd,
                                    normalizedX = safeX,
                                    normalizedY = safeY,
                                    scale = op.scale?.toFloat()?.coerceIn(0.4f, 3.0f) ?: ov.scale,
                                    rotationDeg = op.rotationDeg?.toFloat()?.coerceIn(-180f, 180f) ?: ov.rotationDeg,
                                    fontSizeSp = op.fontSizeSp?.toFloat()?.coerceIn(10f, 64f) ?: ov.fontSizeSp,
                                    fontKey = nextFont,
                                    colorHex = nextColor,
                                    hasBackgroundPill = op.hasBackgroundPill ?: ov.hasBackgroundPill,
                                    pillColorHex = nextPill,
                                    pillOpacity = op.pillOpacity?.toFloat()?.coerceIn(0f, 1f) ?: ov.pillOpacity,
                                    opacity = op.opacity?.toFloat()?.coerceIn(0f, 1f) ?: ov.opacity,
                                    animationStyle = nextAnim,
                                    highlightedWordIndices = nextHighlights,
                                    keyframes = remappedKfs
                                )
                            }
                        )
                        applied++
                    }
                }
                "delete_text" -> {
                    val target = resolveStableText(project, op.textId, tempTextIds)
                    if (target != null && !isTrackLocked(target.trackId)) {
                        project = project.copy(
                            textOverlays = project.textOverlays.filterNot { it.id == target.id }
                        )
                        applied++
                    }
                }
                "style_subtitles" -> {
                    materializeFallbackSubtitlesIfNeeded()
                    val unlockedSubs = project.textOverlays.filter { it.isSubtitle && !isTrackLocked(it.trackId) }
                    if (unlockedSubs.isNotEmpty()) {
                        val nextFont = op.fontKey?.let { AiTimelineBuilder.mapCaptionFont(it) }
                        val nextColor = parseColorHex(op.colorHex)
                        val nextPillColor = parseColorHex(op.pillColorHex)
                        val nextAnim = op.animationStyle?.let { TextAnimationStyle.fromId(it) }
                        val hasMultiSpeakers = unlockedSubs.map { it.speakerId.coerceIn(1, 6) }.distinct().size > 1
                        project = project.copy(
                            textOverlays = project.textOverlays.map { ov ->
                                if (!ov.isSubtitle || isTrackLocked(ov.trackId)) return@map ov
                                val rawX = op.normalizedX?.toFloat() ?: ov.normalizedX
                                val rawY = op.normalizedY?.toFloat() ?: ov.normalizedY
                                val (safeX, safeY) = clampOverlaySafe(rawX, rawY)
                                val resolvedColor = when {
                                    op.speakerColors == true && hasMultiSpeakers -> SrtParser.speakerColorFor(ov.speakerId)
                                    nextColor != null -> nextColor
                                    else -> ov.colorHex
                                }
                                ov.copy(
                                    normalizedX = safeX,
                                    normalizedY = safeY,
                                    fontKey = nextFont ?: ov.fontKey,
                                    fontSizeSp = op.fontSizeSp?.toFloat()?.coerceIn(10f, 64f) ?: ov.fontSizeSp,
                                    colorHex = resolvedColor,
                                    hasBackgroundPill = op.hasBackgroundPill ?: ov.hasBackgroundPill,
                                    pillColorHex = nextPillColor ?: ov.pillColorHex,
                                    pillOpacity = op.pillOpacity?.toFloat()?.coerceIn(0f, 1f) ?: ov.pillOpacity,
                                    animationStyle = nextAnim ?: ov.animationStyle,
                                    scale = op.scale?.toFloat()?.coerceIn(0.4f, 3.0f) ?: ov.scale
                                )
                            }
                        )
                        applied++
                        notes += "styled subtitles"
                    }
                }
                "edit_subtitle" -> {
                    materializeFallbackSubtitlesIfNeeded()
                    val subs = project.textOverlays.filter { it.isSubtitle }.sortedBy { it.startMs }
                    val target = if (!op.textId.isNullOrBlank()) {
                        subs.firstOrNull { it.id == op.textId }
                    } else if (op.cueIndex != null) {
                        subs.getOrNull(op.cueIndex)
                    } else {
                        null
                    }
                    if (target != null && !isTrackLocked(target.trackId)) {
                        val nextText = op.text?.trim()?.takeIf { it.isNotEmpty() } ?: target.text
                        val nextSpk = op.speakerId?.coerceIn(1, 6) ?: target.speakerId
                        val nextColor = if (op.speakerId != null) SrtParser.speakerColorFor(nextSpk) else target.colorHex
                        val nextHighlights = when {
                            op.highlightWords != null -> SubtitleHighlightUtil.indicesForHighlightWords(nextText, op.highlightWords)
                            nextText != target.text -> emptySet()
                            else -> target.highlightedWordIndices
                        }
                        val totalMs = maxOf(project.totalDurationMs, target.endMs, 1_000L)
                        val newStart = op.startSec?.let { (it * 1000.0).roundToLong().coerceIn(0L, (totalMs - 150L).coerceAtLeast(0L)) } ?: target.startMs
                        val newEnd = op.endSec?.let { (it * 1000.0).roundToLong().coerceIn(newStart + 150L, totalMs) } ?: target.endMs.coerceAtLeast(newStart + 150L)
                        project = project.copy(
                            textOverlays = project.textOverlays.map { ov ->
                                if (ov.id != target.id) ov else ov.copy(
                                    text = nextText,
                                    startMs = newStart,
                                    endMs = newEnd,
                                    speakerId = nextSpk,
                                    colorHex = nextColor,
                                    highlightedWordIndices = nextHighlights
                                )
                            }
                        )
                        applied++
                    }
                }
                "set_audio" -> {
                    val reqTrack = op.targetTrack?.trim()
                    val matchedTrackIds = if (!reqTrack.isNullOrBlank() && !reqTrack.equals("all", true)) {
                        project.tracks.filter {
                            it.type == EditorTrackType.AUDIO &&
                                (it.id == reqTrack || it.name.equals(reqTrack, true))
                        }.map { it.id }.toSet()
                    } else {
                        null
                    }
                    val hasSpecificClipRef = (!op.clipId.isNullOrBlank() && !op.clipId.equals("all", true)) || op.clipIndex != null
                    val targetClipForAudio = if (hasSpecificClipRef) {
                        resolveTargetClip(project, op.clipId, op.clipIndex, initialClipIds, createdClipIds, tempClipIds)
                    } else null
                    val targetAudio = op.audioId?.let { id -> project.audioTracks.firstOrNull { it.id == id } }
                        ?: targetClipForAudio?.linkGroupId?.let { link ->
                            project.audioTracks.firstOrNull { it.linkGroupId == link }
                        }
                    val newVol = op.volume?.toFloat()?.coerceIn(0f, 2f)
                    val newFadeIn = op.fadeInSec?.let { (it.coerceIn(0.0, 3.0) * 1000.0).roundToLong() }
                    val newFadeOut = op.fadeOutSec?.let { (it.coerceIn(0.0, 3.0) * 1000.0).roundToLong() }
                    val targetDb = (op.targetDbfs ?: -16.0).coerceIn(-30.0, -6.0)
                    val shouldNormalize = op.normalizeAudio == true

                    val targetAudioIds: Set<String> = when {
                        targetAudio != null -> setOf(targetAudio.id)
                        // When a specific video clip is targeted with no linked EditorAudioTrack, do NOT mutate unrelated audio tracks.
                        hasSpecificClipRef && op.audioId == null -> emptySet()
                        else -> project.audioTracks.filter { a ->
                            matchedTrackIds == null || a.trackId in matchedTrackIds
                        }.map { it.id }.toSet()
                    }.filterTo(mutableSetOf()) { aid ->
                        project.audioTracks.firstOrNull { it.id == aid }?.let { !isTrackLocked(it.trackId) } == true
                    }

                    if (targetAudioIds.isNotEmpty()) {
                        val linkedClipByGroup = project.clips
                            .filter { it.linkGroupId != null }
                            .associateBy { it.linkGroupId!! }
                        project = project.copy(
                            audioTracks = project.audioTracks.map { a ->
                                if (a.id !in targetAudioIds) a else {
                                    val resolvedVol = if (shouldNormalize && !a.muted) {
                                        val linkedId = a.linkGroupId?.let { linkedClipByGroup[it]?.id }
                                        val rms = digestByClipId[a.id]?.rmsDbfs ?: linkedId?.let { digestByClipId[it]?.rmsDbfs }
                                        computeNormalizedGain(rms, targetDb, fallbackVolume = a.volume)
                                    } else {
                                        newVol ?: a.volume
                                    }
                                    a.copy(
                                        volume = resolvedVol,
                                        muted = op.muted ?: a.muted,
                                        fadeInMs = newFadeIn ?: a.fadeInMs,
                                        fadeOutMs = newFadeOut ?: a.fadeOutMs,
                                        duckUnderSpeech = op.duckUnderSpeech ?: a.duckUnderSpeech
                                    )
                                }
                            },
                            clips = project.clips.map { c ->
                                val linked = c.linkGroupId != null &&
                                    !isTrackLocked(c.trackId) &&
                                    project.audioTracks.any { it.id in targetAudioIds && it.linkGroupId == c.linkGroupId }
                                if (!linked) c else {
                                    val resolvedVol = if (shouldNormalize && !c.muted) {
                                        val linkedAudId = project.audioTracks.firstOrNull { it.id in targetAudioIds && it.linkGroupId == c.linkGroupId }?.id
                                        val rms = digestByClipId[c.id]?.rmsDbfs ?: linkedAudId?.let { digestByClipId[it]?.rmsDbfs }
                                        computeNormalizedGain(rms, targetDb, fallbackVolume = c.volume)
                                    } else {
                                        newVol ?: c.volume
                                    }
                                    c.copy(
                                        volume = resolvedVol,
                                        muted = op.muted ?: c.muted,
                                        fadeInMs = newFadeIn ?: c.fadeInMs,
                                        fadeOutMs = newFadeOut ?: c.fadeOutMs
                                    )
                                }
                            }
                        )
                        applied++
                        if (shouldNormalize) notes += "normalized audio"
                    } else if (op.audioId == null && matchedTrackIds == null) {
                        val audioClips = if (hasSpecificClipRef) {
                            listOfNotNull(targetClipForAudio)
                        } else {
                            resolveTargetClipsOrAll(project, op.clipId, op.clipIndex, initialClipIds, createdClipIds, tempClipIds)
                        }.filter { it.hasAudio && !isTrackLocked(it.trackId) }
                        if (audioClips.isNotEmpty()) {
                            val clipIds = audioClips.map { it.id }.toSet()
                            project = project.copy(
                                clips = project.clips.map { c ->
                                    if (c.id !in clipIds) c else {
                                        val resolvedVol = if (shouldNormalize && !c.muted) {
                                            computeNormalizedGain(digestByClipId[c.id]?.rmsDbfs, targetDb, fallbackVolume = c.volume)
                                        } else {
                                            newVol ?: c.volume
                                        }
                                        c.copy(
                                            volume = resolvedVol,
                                            muted = op.muted ?: c.muted,
                                            fadeInMs = newFadeIn ?: c.fadeInMs,
                                            fadeOutMs = newFadeOut ?: c.fadeOutMs
                                        )
                                    }
                                }
                            )
                            applied++
                            if (shouldNormalize) notes += "normalized audio"
                        }
                    }
                }
                "normalize_audio" -> {
                    val targetDb = (op.targetDbfs ?: -16.0).coerceIn(-30.0, -6.0)
                    var normalizedAny = false
                    var skippedNoRms = 0
                    fun hasValidRms(rms: Double?): Boolean =
                        rms != null && rms.isFinite() && rms > -60.0
                    if (!op.audioId.isNullOrBlank()) {
                        val targetAud = project.audioTracks.firstOrNull { it.id == op.audioId && !isTrackLocked(it.trackId) && !it.muted }
                        if (targetAud != null) {
                            val linkedClipId = targetAud.linkGroupId?.let { lid ->
                                project.clips.firstOrNull { it.linkGroupId == lid }?.id
                            }
                            val rms = digestByClipId[targetAud.id]?.rmsDbfs
                                ?: linkedClipId?.let { digestByClipId[it]?.rmsDbfs }
                            if (hasValidRms(rms)) {
                                val gain = computeNormalizedGain(rms, targetDb, fallbackVolume = targetAud.volume)
                                project = project.copy(
                                    audioTracks = project.audioTracks.map {
                                        if (it.id == targetAud.id) it.copy(volume = gain) else it
                                    }
                                )
                                normalizedAny = true
                            } else {
                                skippedNoRms++
                            }
                        } else {
                            skippedNoRms++
                        }
                    } else {
                        val isAllScope = (op.clipId.isNullOrBlank() && op.clipIndex == null) || op.clipId.equals("all", true)
                        val clipTargets = resolveTargetClipsOrAll(project, op.clipId, op.clipIndex, initialClipIds, createdClipIds, tempClipIds)
                            .filter { !isTrackLocked(it.trackId) && it.hasAudio && !it.muted }
                        val clipTargetIds = clipTargets.map { it.id }.toSet()
                        val linkIds = clipTargets.mapNotNull { it.linkGroupId }.toSet()
                        val audioTargets = if (isAllScope) {
                            // Exclude background music/SFX that duck under speech when normalizing dialogue globally
                            project.audioTracks.filter { !isTrackLocked(it.trackId) && !it.muted && !it.duckUnderSpeech }
                        } else {
                            project.audioTracks.filter { !isTrackLocked(it.trackId) && !it.muted && it.linkGroupId != null && it.linkGroupId in linkIds }
                        }
                        if (clipTargetIds.isNotEmpty() || audioTargets.isNotEmpty()) {
                            val audioIds = audioTargets.map { it.id }.toSet()
                            var updatedClipsCount = 0
                            var updatedAudiosCount = 0
                            val nextClips = project.clips.map { c ->
                                if (c.id !in clipTargetIds) c else {
                                    val rms = digestByClipId[c.id]?.rmsDbfs
                                    if (!hasValidRms(rms)) {
                                        skippedNoRms++
                                        c
                                    } else {
                                        updatedClipsCount++
                                        val gain = computeNormalizedGain(rms, targetDb, fallbackVolume = c.volume)
                                        c.copy(volume = gain)
                                    }
                                }
                            }
                            val nextAudios = project.audioTracks.map { a ->
                                if (a.id !in audioIds) a else {
                                    val linkedClipId = a.linkGroupId?.let { lid ->
                                        project.clips.firstOrNull { it.linkGroupId == lid }?.id
                                    }
                                    val rms = digestByClipId[a.id]?.rmsDbfs
                                        ?: linkedClipId?.let { digestByClipId[it]?.rmsDbfs }
                                    if (!hasValidRms(rms)) {
                                        skippedNoRms++
                                        a
                                    } else {
                                        updatedAudiosCount++
                                        val gain = computeNormalizedGain(rms, targetDb, fallbackVolume = a.volume)
                                        a.copy(volume = gain)
                                    }
                                }
                            }
                            if (updatedClipsCount > 0 || updatedAudiosCount > 0) {
                                project = project.copy(clips = nextClips, audioTracks = nextAudios)
                                normalizedAny = true
                            }
                        }
                    }
                    if (normalizedAny) {
                        applied++
                        notes += "normalized audio"
                        KrypticDiagnostics.log("ai_executor", "op_normalize_audio", "status=applied, skippedNoRms=$skippedNoRms")
                    } else {
                        skipped++
                        val reason = if (skippedNoRms > 0) "no_rms_measurement" else "no_eligible_targets"
                        skippedOps += AiPlanValidationIssue(validIdx, kind, "normalize_audio skipped: $reason", wasSkipped = true)
                        KrypticDiagnostics.log("ai_executor", "op_normalize_audio", "status=skipped, reason=$reason")
                    }
                }
                "place_broll", "move_to_track" -> {
                    val target = if (kind == "place_broll") {
                        resolveStableClip(project, op.clipId, tempClipIds)
                    } else {
                        resolveTargetClip(project, op.clipId, op.clipIndex, initialClipIds, createdClipIds, tempClipIds)
                    }
                    if (target != null && !isTrackLocked(target.trackId)) {
                        val requestedTrackRef = op.targetTrack?.trim()?.takeIf { it.isNotEmpty() } ?: "V2"
                        val (nextTracks, destTrackId) = ensureVideoTrackByName(project.tracks, requestedTrackRef)
                        if (nextTracks.any { it.id == destTrackId && it.locked }) {
                            skipped++
                        } else {
                            val oldTrackId = target.trackId
                            val startMs = ((op.timelineStartSec ?: op.startSec ?: (target.timelineStartMs / 1000.0)) * 1000.0)
                                .roundToLong()
                                .coerceAtLeast(0L)
                            val fadeMs = if (kind == "place_broll") {
                                ((op.jlFadeSec ?: 0.25).coerceIn(0.0, 1.5) * 1000.0).roundToLong()
                            } else {
                                target.fadeInMs
                            }
                            val nextMuted = if (kind == "place_broll") (op.muteBroll ?: true) else (op.muted ?: target.muted)
                            val reqTrimEndMs = if (kind == "place_broll" && op.durationSec != null) {
                                val reqEffMs = (op.durationSec.coerceAtLeast(0.25) * 1000.0).roundToLong()
                                if (target.isImage) {
                                    (target.trimStartMs + reqEffMs.coerceIn(250L, EditorClip.MAX_IMAGE_DURATION_MS))
                                } else {
                                    val srcSpan = (reqEffMs * target.speed).roundToLong().coerceAtLeast(250L)
                                    (target.trimStartMs + srcSpan).coerceIn(target.trimStartMs + 250L, target.trimEndMs)
                                }
                            } else {
                                target.trimEndMs
                            }
                            val movedClip = target.copy(
                                trackId = destTrackId,
                                timelineStartMs = startMs,
                                trimEndMs = reqTrimEndMs,
                                muted = nextMuted,
                                fadeInMs = fadeMs,
                                fadeOutMs = if (kind == "place_broll") fadeMs else target.fadeOutMs
                            )
                            val movedLinkId = target.linkGroupId
                            val syncedAudios = if (movedLinkId != null) {
                                project.audioTracks.map { a ->
                                    if (a.linkGroupId == movedLinkId && !isTrackLocked(a.trackId)) {
                                        a.copy(
                                            muted = nextMuted,
                                            startOffsetMs = startMs,
                                            trimEndMs = reqTrimEndMs.coerceIn(a.trimStartMs + 250L, a.durationMs)
                                        )
                                    } else a
                                }
                            } else project.audioTracks
                            project = project.copy(
                                tracks = nextTracks,
                                clips = project.clips.map { if (it.id == target.id) movedClip else it },
                                audioTracks = syncedAudios
                            )
                            if (kind == "place_broll" && oldTrackId != destTrackId && !isOverlayVideoTrack(oldTrackId)) {
                                project = packVideoTrack(project, oldTrackId)
                            }
                            val destLabel = nextTracks.firstOrNull { it.id == destTrackId }?.name ?: requestedTrackRef
                            applied++
                            notes += if (kind == "place_broll") "placed B-roll on $destLabel" else "moved clip to $destLabel"
                            if (kind == "place_broll") {
                                KrypticDiagnostics.log("ai_executor", "op_place_broll", "status=applied, track=$destLabel, muted=$nextMuted")
                            }
                        }
                    } else if (kind == "place_broll") {
                        KrypticDiagnostics.log("ai_executor", "op_place_broll", "status=skipped, reason=missing_or_locked")
                    }
                }
                "duplicate_clip" -> {
                    val target = resolveStableClip(project, op.clipId, tempClipIds)
                    if (target != null && !isTrackLocked(target.trackId)) {
                        val insertStartMs = op.timelineStartSec?.let { (it * 1000.0).roundToLong().coerceAtLeast(0L) }
                            ?: target.timelineEndMs
                        val linkedAudios = target.linkGroupId?.let { lid ->
                            project.audioTracks.filter { it.linkGroupId == lid }
                        }.orEmpty()
                        val newLinkId = if (linkedAudios.isNotEmpty()) UUID.randomUUID().toString() else null
                        val dup = target.copy(
                            id = UUID.randomUUID().toString(),
                            timelineStartMs = insertStartMs,
                            linkGroupId = newLinkId
                        )
                        val clonedAudios = linkedAudios.map { a ->
                            a.copy(
                                id = UUID.randomUUID().toString(),
                                startOffsetMs = insertStartMs,
                                linkGroupId = newLinkId
                            )
                        }
                        createdClipIds += dup.id
                        registerTempClipAliases(op, dup.id)
                        project = project.copy(
                            clips = project.clips + dup,
                            audioTracks = project.audioTracks + clonedAudios
                        )
                        if (op.timelineStartSec == null && !isOverlayVideoTrack(target.trackId)) {
                            project = packVideoTrack(project, target.trackId)
                        }
                        applied++
                        notes += "duplicated clip"
                    }
                }
                "close_gaps" -> {
                    val req = op.targetTrack?.trim()
                    val v1TrackId = project.videoTracks.minByOrNull { it.orderIndex }?.id
                    val oldV1Starts = v1TrackId?.let { tid ->
                        project.clips.filter { it.trackId == tid }.sortedBy { it.timelineStartMs }
                            .associate { it.id to (it.timelineStartMs to it.timelineEndMs) }
                    }.orEmpty()
                    var packedAny = false
                    var packedV1 = false
                    if (req.isNullOrBlank() || req.equals("all", true)) {
                        project.clips.map { it.trackId }.distinct().filterNot { isTrackLocked(it) }.forEach { tid ->
                            project = packVideoTrack(project, tid)
                            if (tid == v1TrackId) packedV1 = true
                            packedAny = true
                        }
                        project.audioTracks.map { it.trackId }.distinct().filterNot { isTrackLocked(it) }.forEach { tid ->
                            project = packAudioTrack(project, tid)
                            packedAny = true
                        }
                        project.textOverlays.map { it.trackId }.distinct().filterNot { isTrackLocked(it) }.forEach { tid ->
                            project = packTextTrack(project, tid)
                            packedAny = true
                        }
                    } else {
                        val matchedTracks = project.tracks.filter {
                            (it.id == req || it.name.equals(req, true)) && !isTrackLocked(it.id)
                        }
                        matchedTracks.forEach { trk ->
                            project = when (trk.type) {
                                EditorTrackType.VIDEO -> {
                                    if (trk.id == v1TrackId) packedV1 = true
                                    packVideoTrack(project, trk.id)
                                }
                                EditorTrackType.AUDIO -> packAudioTrack(project, trk.id)
                                EditorTrackType.TEXT -> packTextTrack(project, trk.id)
                            }
                            packedAny = true
                        }
                    }
                    if (packedV1 && oldV1Starts.isNotEmpty()) {
                        val newV1ById = project.clips.associateBy { it.id }
                        var subChanged = false
                        val shiftedSubs = project.textOverlays.map { ov ->
                            if (!ov.isSubtitle || isTrackLocked(ov.trackId)) return@map ov
                            val anchor = oldV1Starts.entries.firstOrNull { (_, span) ->
                                ov.startMs >= span.first && ov.startMs < span.second
                            } ?: return@map ov
                            val delta = (newV1ById[anchor.key]?.timelineStartMs ?: anchor.value.first) - anchor.value.first
                            if (delta != 0L) {
                                subChanged = true
                                val ns = (ov.startMs + delta).coerceAtLeast(0L)
                                val ne = (ov.endMs + delta).coerceAtLeast(ns + 150L)
                                ov.copy(startMs = ns, endMs = ne)
                            } else ov
                        }.sortedBy { it.startMs }
                        if (subChanged) {
                            project = project.copy(textOverlays = shiftedSubs)
                            notes += "synced subtitles"
                        }
                        if (hasUnlinkedAudioTracks()) {
                            notes += "review unlinked audio timing"
                        }
                    }
                    if (packedAny) {
                        applied++
                        notes += "closed gaps"
                    }
                }
                "reverse_clip" -> {
                    val target = resolveTargetClip(project, op.clipId, op.clipIndex, initialClipIds, createdClipIds, tempClipIds)
                    if (target != null && !isTrackLocked(target.trackId) && !target.isImage) {
                        val nextRev = op.reverse ?: !target.isReversed
                        if (nextRev != target.isReversed) {
                            val durSec = (target.effectiveDurationMs / 1000.0).coerceAtLeast(0.25)
                            val reversedKfs = target.keyframes.mapValues { (_, list) ->
                                list.map { kf ->
                                    kf.copy(timeOffsetSec = (durSec - kf.timeOffsetSec).coerceIn(0.0, durSec))
                                }.sortedBy { it.timeOffsetSec }
                            }
                            val resolvedFromCallback = if (nextRev) {
                                reverseClipResolver?.invoke(target)?.takeIf { it.isNotBlank() }
                            } else null
                            val resolvedRevPath = if (nextRev) {
                                target.reversedCachePath?.takeIf { it.isNotBlank() && File(it).exists() }
                                    ?: resolvedFromCallback
                                    ?: freezeFrameDir?.let { File(it, "rev_${target.id}_${target.trimStartMs}_${target.trimEndMs}.mp4").absolutePath }
                                    ?: "${target.cachePath}.reversed.mp4"
                            } else {
                                null
                            }
                            val pointsToTrimmedFile = nextRev && (resolvedFromCallback != null ||
                                (resolvedRevPath != null && File(resolvedRevPath).exists() && resolvedRevPath != target.cachePath))
                            val trimmedSrcMs = target.trimmedSourceMs.coerceAtLeast(250L)
                            project = project.copy(
                                clips = project.clips.map {
                                    if (it.id == target.id) {
                                        it.copy(
                                            isReversed = nextRev,
                                            reversedCachePath = resolvedRevPath,
                                            sourceDurationMs = if (pointsToTrimmedFile) trimmedSrcMs else it.sourceDurationMs,
                                            trimStartMs = if (pointsToTrimmedFile) 0L else it.trimStartMs,
                                            trimEndMs = if (pointsToTrimmedFile) trimmedSrcMs else it.trimEndMs,
                                            keyframes = reversedKfs
                                        )
                                    } else it
                                },
                                audioTracks = if (target.linkGroupId != null) {
                                    project.audioTracks.map { aud ->
                                        if (aud.linkGroupId == target.linkGroupId && !isTrackLocked(aud.trackId)) {
                                            val audDurSec = (aud.trimmedDurationMs / 1000.0).coerceAtLeast(0.25)
                                            val audRevKfs = aud.keyframes.mapValues { (_, list) ->
                                                list.map { kf ->
                                                    kf.copy(timeOffsetSec = (audDurSec - kf.timeOffsetSec).coerceIn(0.0, audDurSec))
                                                }.sortedBy { it.timeOffsetSec }
                                            }
                                            val audTrimmedSrc = aud.trimmedSourceMs.coerceAtLeast(250L)
                                            aud.copy(
                                                isReversed = nextRev,
                                                reversedCachePath = resolvedRevPath,
                                                durationMs = if (pointsToTrimmedFile) audTrimmedSrc else aud.durationMs,
                                                trimStartMs = if (pointsToTrimmedFile) 0L else aud.trimStartMs,
                                                trimEndMs = if (pointsToTrimmedFile) audTrimmedSrc else aud.trimEndMs,
                                                keyframes = audRevKfs
                                            )
                                        } else aud
                                    }
                                } else project.audioTracks
                            )
                            applied++
                            notes += if (nextRev) "reversed clip" else "un-reversed clip"
                            KrypticDiagnostics.log("ai_executor", "op_reverse_clip", "status=applied, reversed=$nextRev, trimmedFile=$pointsToTrimmedFile")
                        } else {
                            KrypticDiagnostics.log("ai_executor", "op_reverse_clip", "status=skipped, reason=already_in_state")
                        }
                    } else {
                        KrypticDiagnostics.log("ai_executor", "op_reverse_clip", "status=skipped, reason=missing_locked_or_image")
                    }
                }
                "detach_audio" -> {
                    val target = resolveTargetClip(project, op.clipId, op.clipIndex, initialClipIds, createdClipIds, tempClipIds)
                    if (target != null && !isTrackLocked(target.trackId) && target.hasAudio && !target.isImage) {
                        val linkId = target.linkGroupId ?: UUID.randomUUID().toString()
                        val alreadyDetached = project.audioTracks.any { it.linkGroupId == linkId }
                        if (!alreadyDetached) {
                            val audTrack = project.tracks.firstOrNull { it.type == EditorTrackType.AUDIO }
                            val audTrackId = audTrack?.id ?: EditorAudioTrack.DEFAULT_AUDIO_TRACK_ID
                            if (!isTrackLocked(audTrackId)) {
                                val detached = EditorAudioTrack(
                                    assetId = target.assetId,
                                    trackId = audTrackId,
                                    sourceUriString = target.sourceUriString,
                                    cachePath = target.cachePath,
                                    displayName = "${target.displayName} (Audio)",
                                    durationMs = target.sourceDurationMs,
                                    trimStartMs = target.trimStartMs,
                                    trimEndMs = target.trimEndMs,
                                    startOffsetMs = target.timelineStartMs,
                                    speed = target.speed,
                                    volume = target.volume,
                                    muted = target.muted,
                                    fadeInMs = target.fadeInMs,
                                    fadeOutMs = target.fadeOutMs,
                                    linkGroupId = linkId
                                )
                                project = project.copy(
                                    clips = project.clips.map {
                                        if (it.id == target.id) {
                                            it.copy(muted = true, hasDetachedAudio = true, linkGroupId = linkId)
                                        } else it
                                    },
                                    audioTracks = project.audioTracks + detached
                                )
                                applied++
                                notes += "detached audio"
                                KrypticDiagnostics.log("ai_executor", "op_detach_audio", "status=applied")
                            } else {
                                KrypticDiagnostics.log("ai_executor", "op_detach_audio", "status=skipped, reason=audio_track_locked")
                            }
                        } else {
                            KrypticDiagnostics.log("ai_executor", "op_detach_audio", "status=skipped, reason=already_detached")
                        }
                    } else {
                        KrypticDiagnostics.log("ai_executor", "op_detach_audio", "status=skipped, reason=no_audio_or_locked")
                    }
                }
                "place_audio_sfx" -> {
                    val targetAud = if (!op.audioId.isNullOrBlank()) {
                        project.audioTracks.firstOrNull { it.id == op.audioId }
                    } else {
                        project.audioTracks.lastOrNull { a ->
                            val n = a.displayName.lowercase(Locale.US)
                            !n.contains("music") && !n.contains("bgm") && !n.contains("background")
                        }
                    }
                    if (targetAud != null && !isTrackLocked(targetAud.trackId)) {
                        val trackName = op.targetTrack?.trim()?.takeIf { it.isNotEmpty() } ?: "A2"
                        val (nextTracks, destTrackId) = ensureAudioTrackByName(project.tracks, trackName)
                        if (!nextTracks.any { it.id == destTrackId && it.locked }) {
                            val startMs = ((op.timelineStartSec ?: (targetAud.startOffsetMs / 1000.0)) * 1000.0)
                                .roundToLong()
                                .coerceAtLeast(0L)
                            val nextVol = op.volume?.toFloat()?.coerceIn(0f, 2f) ?: targetAud.volume
                            val nextFadeIn = op.fadeInSec?.let { (it.coerceIn(0.0, 2.0) * 1000.0).roundToLong() } ?: targetAud.fadeInMs
                            val nextFadeOut = op.fadeOutSec?.let { (it.coerceIn(0.0, 2.0) * 1000.0).roundToLong() } ?: targetAud.fadeOutMs
                            project = project.copy(
                                tracks = nextTracks,
                                audioTracks = project.audioTracks.map {
                                    if (it.id != targetAud.id) it else it.copy(
                                        trackId = destTrackId,
                                        startOffsetMs = startMs,
                                        volume = nextVol,
                                        fadeInMs = nextFadeIn,
                                        fadeOutMs = nextFadeOut
                                    )
                                }
                            )
                            val destLabel = nextTracks.firstOrNull { it.id == destTrackId }?.name ?: trackName
                            applied++
                            notes += "placed SFX on $destLabel"
                        }
                    }
                }
                "insert_clip_from_asset" -> {
                    val asset = project.findMediaAsset(op.assetId)
                    if (asset == null || !asset.isAvailable || asset.processingStatus == AssetStatus.MISSING ||
                        asset.processingStatus == AssetStatus.UNSUPPORTED || asset.mediaType == MediaAssetType.AUDIO
                    ) {
                        skipped++
                        notes += "skipped insert_clip_from_asset (invalid or unavailable asset)"
                        KrypticDiagnostics.log(
                            category = "ai_executor",
                            action = "op_insert_clip_from_asset",
                            details = "status=skipped, reason=invalid_asset"
                        )
                    } else {
                        val trackName = op.targetTrack?.trim()?.takeIf { it.isNotEmpty() } ?: "V1"
                        val (nextTracks, destTrackId) = ensureVideoTrackByName(project.tracks, trackName)
                        if (nextTracks.any { it.id == destTrackId && it.locked }) {
                            skipped++
                            notes += "skipped insert_clip_from_asset (destination track locked)"
                            KrypticDiagnostics.log(
                                category = "ai_executor",
                                action = "op_insert_clip_from_asset",
                                details = "status=skipped, reason=track_locked, track=$trackName"
                            )
                        } else {
                            val isImg = asset.mediaType == MediaAssetType.IMAGE
                            val startMs = op.timelineStartSec?.let { (it * 1000.0).roundToLong().coerceAtLeast(0L) }
                                ?: project.clips.filter { it.trackId == destTrackId }.maxOfOrNull { it.timelineEndMs }
                                ?: 0L
                            val trimStartMs = if (isImg) 0L else ((op.trimStartSec ?: 0.0) * 1000.0).roundToLong().coerceAtLeast(0L)
                            val trimEndMs = when {
                                isImg -> ((op.durationSec ?: (asset.durationMs / 1000.0).takeIf { it > 0.0 } ?: 4.0) * 1000.0)
                                    .roundToLong().coerceIn(250L, EditorClip.MAX_IMAGE_DURATION_MS)
                                op.trimEndSec != null -> (op.trimEndSec * 1000.0).roundToLong()
                                op.durationSec != null -> trimStartMs + (op.durationSec * 1000.0).roundToLong()
                                else -> asset.durationMs.coerceAtLeast(250L)
                            }
                            val speedVal = op.speed?.toFloat()?.coerceIn(0.25f, 4f) ?: 1f
                            val mutedVal = op.muteBroll ?: op.muted ?: false
                            val volVal = op.volume?.toFloat()?.coerceIn(0f, 2f) ?: 1f
                            val fadeInMs = op.fadeInSec?.let { (it.coerceIn(0.0, 2.0) * 1000.0).roundToLong() } ?: 0L
                            val fadeOutMs = op.fadeOutSec?.let { (it.coerceIn(0.0, 2.0) * 1000.0).roundToLong() } ?: 0L
                            val newClip = project.createClipFromAsset(
                                assetId = asset.assetId,
                                trackId = destTrackId,
                                timelineStartMs = startMs,
                                trimStartMs = trimStartMs,
                                trimEndMs = trimEndMs,
                                speed = speedVal,
                                volume = volVal,
                                muted = mutedVal,
                                fadeInMs = fadeInMs,
                                fadeOutMs = fadeOutMs
                            )
                            if (newClip != null) {
                                project = project.copy(
                                    tracks = nextTracks,
                                    clips = project.clips + newClip
                                )
                                createdClipIds += newClip.id
                                registerTempClipAliases(op, newClip.id)
                                val destLabel = nextTracks.firstOrNull { it.id == destTrackId }?.name ?: trackName
                                applied++
                                notes += "inserted ${asset.displayName} onto $destLabel"
                                KrypticDiagnostics.log(
                                    category = "ai_executor",
                                    action = "op_insert_clip_from_asset",
                                    details = "status=applied, track=$destLabel, type=${asset.mediaType.name}"
                                )
                            } else {
                                skipped++
                                KrypticDiagnostics.log(
                                    category = "ai_executor",
                                    action = "op_insert_clip_from_asset",
                                    details = "status=skipped, reason=create_failed"
                                )
                            }
                        }
                    }
                }
                "insert_audio_from_asset" -> {
                    val asset = project.findMediaAsset(op.assetId)
                    if (asset == null || !asset.isAvailable || asset.processingStatus == AssetStatus.MISSING ||
                        asset.processingStatus == AssetStatus.UNSUPPORTED ||
                        asset.mediaType == MediaAssetType.IMAGE ||
                        (asset.mediaType == MediaAssetType.VIDEO && !asset.hasAudio)
                    ) {
                        skipped++
                        notes += "skipped insert_audio_from_asset (invalid or unavailable audio asset)"
                        KrypticDiagnostics.log(
                            category = "ai_executor",
                            action = "op_insert_audio_from_asset",
                            details = "status=skipped, reason=invalid_asset"
                        )
                    } else {
                        val trackName = op.targetTrack?.trim()?.takeIf { it.isNotEmpty() } ?: "A1"
                        val (nextTracks, destTrackId) = ensureAudioTrackByName(project.tracks, trackName)
                        if (nextTracks.any { it.id == destTrackId && it.locked }) {
                            skipped++
                            notes += "skipped insert_audio_from_asset (destination track locked)"
                            KrypticDiagnostics.log(
                                category = "ai_executor",
                                action = "op_insert_audio_from_asset",
                                details = "status=skipped, reason=track_locked, track=$trackName"
                            )
                        } else {
                            val startMs = ((op.timelineStartSec ?: 0.0) * 1000.0).roundToLong().coerceAtLeast(0L)
                            val trimStartMs = ((op.trimStartSec ?: 0.0) * 1000.0).roundToLong().coerceAtLeast(0L)
                            val trimEndMs = when {
                                op.trimEndSec != null -> (op.trimEndSec * 1000.0).roundToLong()
                                op.durationSec != null -> trimStartMs + (op.durationSec * 1000.0).roundToLong()
                                else -> asset.durationMs.coerceAtLeast(250L)
                            }
                            val speedVal = op.speed?.toFloat()?.coerceIn(0.25f, 4f) ?: 1f
                            val volVal = op.volume?.toFloat()?.coerceIn(0f, 2f) ?: 1f
                            val fadeInMs = op.fadeInSec?.let { (it.coerceIn(0.0, 2.0) * 1000.0).roundToLong() } ?: 0L
                            val fadeOutMs = op.fadeOutSec?.let { (it.coerceIn(0.0, 2.0) * 1000.0).roundToLong() } ?: 0L
                            val newAudio = project.createAudioFromAsset(
                                assetId = asset.assetId,
                                trackId = destTrackId,
                                startOffsetMs = startMs,
                                trimStartMs = trimStartMs,
                                trimEndMs = trimEndMs,
                                speed = speedVal,
                                volume = volVal,
                                muted = op.muted ?: false,
                                duckUnderSpeech = op.duckUnderSpeech ?: false,
                                fadeInMs = fadeInMs,
                                fadeOutMs = fadeOutMs
                            )
                            if (newAudio != null) {
                                project = project.copy(
                                    tracks = nextTracks,
                                    audioTracks = project.audioTracks + newAudio
                                )
                                op.tempId?.trim()?.takeIf { it.isNotEmpty() }?.let { tempAudioIds[it] = newAudio.id }
                                val destLabel = nextTracks.firstOrNull { it.id == destTrackId }?.name ?: trackName
                                applied++
                                notes += "inserted audio ${asset.displayName} onto $destLabel"
                                KrypticDiagnostics.log(
                                    category = "ai_executor",
                                    action = "op_insert_audio_from_asset",
                                    details = "status=applied, track=$destLabel, type=${asset.mediaType.name}"
                                )
                            } else {
                                skipped++
                                KrypticDiagnostics.log(
                                    category = "ai_executor",
                                    action = "op_insert_audio_from_asset",
                                    details = "status=skipped, reason=create_failed"
                                )
                            }
                        }
                    }
                }
                "freeze_frame" -> {
                    val target = resolveStableClip(project, op.clipId, tempClipIds)
                    if (target != null && !isTrackLocked(target.trackId) && !target.isImage) {
                        val holdMs = ((op.durationSec ?: 2.0).coerceIn(0.25, 10.0) * 1000.0).roundToLong()
                        val atMs = ((op.atTimelineSec ?: (target.timelineStartMs / 1000.0)) * 1000.0)
                            .roundToLong()
                            .coerceIn(target.timelineStartMs, target.timelineEndMs)
                        val relMs = (atMs - target.timelineStartMs).coerceAtLeast(0L)
                        val srcFrameMs = (target.trimStartMs + (relMs * target.speed).roundToLong())
                            .coerceIn(target.trimStartMs, target.trimEndMs)
                        val stillPath = extractFreezeFrameJpeg(
                            videoPath = target.effectivePlaybackPath,
                            srcFrameMs = srcFrameMs,
                            outDir = freezeFrameDir
                        )
                        if (stillPath != null) {
                            val freezeClip = target.copy(
                                id = UUID.randomUUID().toString(),
                                displayName = "${target.displayName} (Freeze)",
                                sourceUriString = android.net.Uri.fromFile(File(stillPath)).toString(),
                                cachePath = stillPath,
                                isImage = true,
                                hasAudio = false,
                                muted = true,
                                fadeInMs = 0L,
                                fadeOutMs = 0L,
                                sourceDurationMs = holdMs,
                                trimStartMs = 0L,
                                trimEndMs = holdMs,
                                timelineStartMs = atMs,
                                speed = 1f,
                                linkGroupId = null,
                                transitionInType = EditorTransitionType.NONE,
                                keyframes = emptyMap()
                            )
                            val canSplit = atMs > target.timelineStartMs + 250L && atMs < target.timelineEndMs - 250L
                            val isAtStart = atMs <= target.timelineStartMs + 250L
                            val linkedAud = target.linkGroupId?.let { lid ->
                                project.audioTracks.firstOrNull { it.linkGroupId == lid }
                            }
                            if (canSplit) {
                                val totalEffSec = (target.effectiveDurationMs / 1000.0).coerceAtLeast(0.25)
                                val splitEffSec = ((srcFrameMs - target.trimStartMs) / (1000.0 * target.speed))
                                    .coerceIn(0.05, (totalEffSec - 0.05).coerceAtLeast(0.05))
                                val leftLink = if (linkedAud != null) UUID.randomUUID().toString() else null
                                val rightLink = if (linkedAud != null) UUID.randomUUID().toString() else null
                                val leftPart = target.copy(
                                    trimEndMs = srcFrameMs,
                                    fadeOutMs = 0L,
                                    linkGroupId = leftLink,
                                    keyframes = KeyframeInterpolator.sliceKeyframes(target.keyframes, 0.0, splitEffSec)
                                )
                                val rightPart = target.copy(
                                    id = UUID.randomUUID().toString(),
                                    timelineStartMs = leftPart.timelineEndMs + holdMs,
                                    trimStartMs = srcFrameMs,
                                    fadeInMs = 0L,
                                    transitionInType = EditorTransitionType.NONE,
                                    linkGroupId = rightLink,
                                    keyframes = KeyframeInterpolator.sliceKeyframes(target.keyframes, splitEffSec, totalEffSec)
                                )
                                val nextClips = project.clips.flatMap { c ->
                                    if (c.id == target.id) listOf(leftPart, freezeClip.copy(timelineStartMs = leftPart.timelineEndMs), rightPart)
                                    else listOf(c)
                                }
                                val nextAudios = if (linkedAud != null && !isTrackLocked(linkedAud.trackId)) {
                                    val audTotalSec = (linkedAud.trimmedDurationMs / 1000.0).coerceAtLeast(0.25)
                                    val audSplitSec = splitEffSec.coerceIn(0.05, (audTotalSec - 0.05).coerceAtLeast(0.05))
                                    val leftAud = linkedAud.copy(
                                        trimEndMs = srcFrameMs.coerceIn(linkedAud.trimStartMs + 250L, linkedAud.durationMs),
                                        fadeOutMs = 80L,
                                        linkGroupId = leftLink,
                                        keyframes = KeyframeInterpolator.sliceKeyframes(linkedAud.keyframes, 0.0, audSplitSec)
                                    )
                                    val rightAud = linkedAud.copy(
                                        id = UUID.randomUUID().toString(),
                                        startOffsetMs = leftPart.timelineEndMs + holdMs,
                                        trimStartMs = srcFrameMs.coerceIn(0L, (linkedAud.durationMs - 250L).coerceAtLeast(0L)),
                                        fadeInMs = 80L,
                                        linkGroupId = rightLink,
                                        keyframes = KeyframeInterpolator.sliceKeyframes(linkedAud.keyframes, audSplitSec, audTotalSec)
                                    )
                                    project.audioTracks.flatMap { a ->
                                        if (a.id == linkedAud.id) listOf(leftAud, rightAud) else listOf(a)
                                    }
                                } else project.audioTracks
                                createdClipIds += freezeClip.id
                                createdClipIds += rightPart.id
                                op.tempId?.trim()?.takeIf { it.isNotEmpty() }?.let { tempClipIds[it] = freezeClip.id }
                                op.createdClipId?.trim()?.takeIf { it.isNotEmpty() }?.let { tempClipIds[it] = rightPart.id }
                                val updated = project.copy(clips = nextClips, audioTracks = nextAudios)
                                project = if (isOverlayVideoTrack(target.trackId)) updated else packVideoTrack(updated, target.trackId)
                            } else if (isAtStart) {
                                val placedFreeze = freezeClip.copy(timelineStartMs = target.timelineStartMs)
                                val shiftedTarget = target.copy(timelineStartMs = target.timelineStartMs + holdMs)
                                val nextClips = project.clips.flatMap { c ->
                                    if (c.id == target.id) listOf(placedFreeze, shiftedTarget) else listOf(c)
                                }
                                val nextAudios = if (linkedAud != null && !isTrackLocked(linkedAud.trackId)) {
                                    project.audioTracks.map { a ->
                                        if (a.id == linkedAud.id) a.copy(startOffsetMs = shiftedTarget.timelineStartMs) else a
                                    }
                                } else project.audioTracks
                                createdClipIds += freezeClip.id
                                registerTempClipAliases(op, freezeClip.id)
                                val updated = project.copy(clips = nextClips, audioTracks = nextAudios)
                                project = if (isOverlayVideoTrack(target.trackId)) updated else packVideoTrack(updated, target.trackId)
                            } else {
                                val placedFreeze = freezeClip.copy(timelineStartMs = target.timelineEndMs)
                                val nextClips = project.clips.flatMap { c ->
                                    if (c.id == target.id) listOf(c, placedFreeze) else listOf(c)
                                }
                                createdClipIds += freezeClip.id
                                registerTempClipAliases(op, freezeClip.id)
                                val updated = project.copy(clips = nextClips)
                                project = if (isOverlayVideoTrack(target.trackId)) updated else packVideoTrack(updated, target.trackId)
                            }
                            applied++
                            notes += "added freeze frame"
                            KrypticDiagnostics.log("ai_executor", "op_freeze_frame", "status=applied, split=$canSplit, atStart=$isAtStart")
                        } else {
                            skipped++
                            notes += "skipped freeze frame (unable to extract still frame)"
                            KrypticDiagnostics.log("ai_executor", "op_freeze_frame", "status=skipped, reason=frame_extract_failed")
                        }
                    } else {
                        KrypticDiagnostics.log("ai_executor", "op_freeze_frame", "status=skipped, reason=missing_locked_or_image")
                    }
                }
                "apply_face_pan" -> {
                    val target = resolveTargetClip(project, op.clipId, op.clipIndex, initialClipIds, createdClipIds, tempClipIds)
                    val clipFaces = target?.let { t ->
                        val fromId = digestByClipId[t.id]?.faceSamples?.takeIf { it.isNotEmpty() }
                        val fromSameSource = t.sourceUriString.takeIf { it.isNotBlank() }?.let { uri ->
                            digestBySourceUri[uri]?.faceSamples?.takeIf { it.isNotEmpty() }
                        }
                        val canUseGlobalFallback = when {
                            targetClipId != null -> t.id == targetClipId ||
                                (resolvedTargetSourceUri != null && t.sourceUriString.isNotBlank() && t.sourceUriString == resolvedTargetSourceUri)
                            resolvedTargetSourceUri != null ->
                                t.sourceUriString.isNotBlank() && t.sourceUriString == resolvedTargetSourceUri
                            else -> t.id == initialClipIds.firstOrNull()
                        }
                        fromId ?: fromSameSource ?: if (canUseGlobalFallback) faceSamples else emptyList()
                    }.orEmpty()
                    if (target != null && !isTrackLocked(target.trackId)) {
                        val requestedScale = op.scale?.toFloat()?.coerceIn(1.0f, 4.0f)
                        val zoomScale = requestedScale ?: target.scale.coerceAtLeast(1.12f)
                        val stageRatio = stageAspectForClip(target)
                        val stageW = stageRatio * 1080f
                        val stageH = 1080f
                        val bounds = target.copy(fillAspectFrame = true, scale = zoomScale)
                            .computeCoverAndPanBounds(stageW, stageH, zoomScale)
                        val maxPanX = bounds.maxOffsetX.coerceAtLeast(0f)
                        val maxPanY = bounds.maxOffsetY.coerceAtLeast(0f)
                        val startSrcSec = target.trimStartMs / 1000.0
                        val endSrcSec = target.trimEndMs / 1000.0
                        val inClipSamples = clipFaces.filter { it.timeSec in startSrcSec..endSrcSec }
                        val nextMap = target.keyframes.toMutableMap()
                        var changed = false
                        if (inClipSamples.isNotEmpty()) {
                            val step = (inClipSamples.size / 6).coerceAtLeast(1)
                            val selectedSamples = inClipSamples.filterIndexed { i, _ -> i % step == 0 || i == inClipSamples.lastIndex }
                            val kfsX = selectedSamples.map { s ->
                                val offsetSec = ((s.timeSec - startSrcSec) / target.speed.toDouble())
                                    .coerceIn(0.0, (target.effectiveDurationMs / 1000.0).coerceAtLeast(0.25))
                                val targetPanX = ((0.5f - s.centerX) * 1.4f).coerceIn(-maxPanX, maxPanX)
                                Keyframe(timeOffsetSec = offsetSec, value = targetPanX, easing = EasingType.EASE_IN_OUT)
                            }
                            val kfsY = if (maxPanY > 0.005f) {
                                selectedSamples.map { s ->
                                    val offsetSec = ((s.timeSec - startSrcSec) / target.speed.toDouble())
                                        .coerceIn(0.0, (target.effectiveDurationMs / 1000.0).coerceAtLeast(0.25))
                                    val targetPanY = ((0.42f - s.centerY) * 1.2f).coerceIn(-maxPanY, maxPanY)
                                    Keyframe(timeOffsetSec = offsetSec, value = targetPanY, easing = EasingType.EASE_IN_OUT)
                                }
                            } else emptyList()
                            if (kfsX.isNotEmpty()) {
                                nextMap[AnimatableProperty.POSITION_X] = kfsX.sortedBy { it.timeOffsetSec }
                                changed = true
                            }
                            if (kfsY.isNotEmpty()) {
                                nextMap[AnimatableProperty.POSITION_Y] = kfsY.sortedBy { it.timeOffsetSec }
                                changed = true
                            }
                        }
                        if (changed || requestedScale != null) {
                            project = project.copy(
                                clips = project.clips.map {
                                    if (it.id == target.id) {
                                        val safeOffsetX = if (!changed && nextMap[AnimatableProperty.POSITION_X].isNullOrEmpty()) {
                                            0f
                                        } else {
                                            it.offsetXFraction
                                        }
                                        it.copy(
                                            scale = zoomScale,
                                            offsetXFraction = safeOffsetX,
                                            fillAspectFrame = true,
                                            keyframes = nextMap
                                        )
                                    } else it
                                }
                            )
                            applied++
                            notes += if (changed) "added face-pan keyframes" else "updated zoom scale"
                            KrypticDiagnostics.log("ai_executor", "op_apply_face_pan", "status=applied, hasFaceKfs=$changed, samples=${inClipSamples.size}")
                        } else {
                            KrypticDiagnostics.log("ai_executor", "op_apply_face_pan", "status=skipped, reason=no_face_samples_or_scale")
                        }
                    } else {
                        KrypticDiagnostics.log("ai_executor", "op_apply_face_pan", "status=skipped, reason=missing_or_locked")
                    }
                }
            }
            if (applied > appliedBefore) {
                appliedOps += op
                KrypticDiagnostics.log("ai_executor", "op_$kind", "status=applied, idx=$validIdx, clipId=${op.clipId ?: "-"}")
            } else if (skipped > skippedBefore) {
                if (skippedOps.size == skippedOpsBefore) {
                    skippedOps += AiPlanValidationIssue(
                        opIndex = validIdx,
                        opName = kind,
                        reason = notes.lastOrNull() ?: "Operation '$kind' was skipped",
                        wasSkipped = true
                    )
                }
                KrypticDiagnostics.log("ai_executor", "op_$kind", "status=skipped, idx=$validIdx, clipId=${op.clipId ?: "-"}")
            } else {
                KrypticDiagnostics.log("ai_executor", "op_$kind", "status=noop, idx=$validIdx, clipId=${op.clipId ?: "-"}")
            }
            if (postOpTransform != null) {
                project = postOpTransform(validIdx, op, project)
            }
            val invariantError = validateTimelineInvariants(project)
            if (invariantError != null) {
                val reason = "Op #$validIdx (${op.op}) violated invariant: $invariantError"
                failedOps += AiPlanValidationIssue(validIdx, kind, reason, wasSkipped = true)
                KrypticDiagnostics.logError(
                    category = "ai_executor",
                    action = "transaction_rollback",
                    message = reason
                )
                return AiTransactionResult(
                    beforeProject = beforeProject,
                    afterProject = beforeProject,
                    appliedOps = emptyList(),
                    failedOps = failedOps,
                    skippedOps = skippedOps,
                    summaryNotes = listOf("Rolled back AI batch: $reason"),
                    rolledBack = true,
                    rollbackReason = reason
                )
            }
        }

        // If user also attached background music during this patch pass and no music track exists yet, add it cleanly
        if (!musicCachePath.isNullOrBlank() && !musicUriString.isNullOrBlank()) {
            val totalMs = project.totalDurationMs.coerceAtLeast(1_000L)
            val safeDur = musicDurationMs.coerceAtLeast(400L)
            val workingTracks = project.tracks.toMutableList()
            val musicTrackId = workingTracks.filter { it.type == EditorTrackType.AUDIO }
                .firstOrNull { it.id != EditorAudioTrack.DEFAULT_AUDIO_TRACK_ID }?.id
                ?: "track_a_music_${UUID.randomUUID().toString().take(6)}".also { id ->
                    workingTracks += EditorTrack(
                        id = id,
                        type = EditorTrackType.AUDIO,
                        name = "Music",
                        orderIndex = (workingTracks.filter { it.type == EditorTrackType.AUDIO }.maxOfOrNull { it.orderIndex } ?: 0) + 1
                    )
                }
            val trimEnd = safeDur.coerceAtMost(totalMs).coerceAtLeast(250L)
            val newMusic = EditorAudioTrack(
                trackId = musicTrackId,
                sourceUriString = musicUriString,
                cachePath = musicCachePath,
                displayName = musicDisplayName ?: "AI Music",
                durationMs = safeDur,
                trimStartMs = 0L,
                trimEndMs = trimEnd,
                startOffsetMs = 0L,
                volume = 0.25f,
                muted = false,
                fadeInMs = if (trimEnd >= 1_500L) 400L else 0L,
                fadeOutMs = if (trimEnd >= 2_000L) 700L else 0L,
                duckUnderSpeech = project.clips.any { it.hasAudio }
            )
            project = project.copy(tracks = workingTracks, audioTracks = project.audioTracks + newMusic)
            applied++
        }

        // If subtitles were requested/generated on a project that had none, map captionsFallback onto current clips
        if (!fallbackSubsInserted && captionsFallback.isNotEmpty() && project.textOverlays.none { it.isSubtitle } && project.clips.isNotEmpty()) {
            materializeFallbackSubtitlesIfNeeded()
            if (project.textOverlays.any { it.isSubtitle }) applied++
        }

        val finalInvariantErr = validateTimelineInvariants(project)
        if (finalInvariantErr != null) {
            val reason = "Final timeline invariant check failed: $finalInvariantErr"
            failedOps += AiPlanValidationIssue(-1, "transaction", reason, wasSkipped = true)
            KrypticDiagnostics.logError(
                category = "ai_executor",
                action = "transaction_rollback",
                message = reason
            )
            return AiTransactionResult(
                beforeProject = beforeProject,
                afterProject = beforeProject,
                appliedOps = emptyList(),
                failedOps = failedOps,
                skippedOps = skippedOps,
                summaryNotes = listOf("Rolled back AI batch: $reason"),
                rolledBack = true,
                rollbackReason = reason
            )
        }

        project = project.copy(updatedAtMs = System.currentTimeMillis()).ensureTracksAndClamp()
        KrypticDiagnostics.log(
            category = "ai_executor",
            action = "apply_summary",
            details = "mode=patch, incomingOps=${operations.size}, validOps=${validation.validOps.size}, " +
                "appliedCount=$applied, skippedCount=$skipped, resultingClips=${project.clips.size}, " +
                "resultingSubs=${project.textOverlays.count { it.isSubtitle }}, rolledBack=false"
        )
        return AiTransactionResult(
            beforeProject = beforeProject,
            afterProject = project,
            appliedOps = appliedOps,
            failedOps = failedOps,
            skippedOps = skippedOps,
            summaryNotes = notes.distinct(),
            rolledBack = false,
            rollbackReason = null
        )
    }

    /**
     * LGPL-safe RMS loudness leveling: maps measured dBFS to a safe linear gain multiplier [0.35, 2.0].
     * Never requires GPL-only FFmpeg loudnorm libraries.
     */
    internal fun extractFreezeFrameJpeg(
        videoPath: String,
        srcFrameMs: Long,
        outDir: java.io.File?
    ): String? {
        if (outDir == null || videoPath.isBlank()) return null
        val retriever = android.media.MediaMetadataRetriever()
        return try {
            outDir.mkdirs()
            retriever.setDataSource(videoPath)
            val bmp = retriever.getFrameAtTime(
                srcFrameMs.coerceAtLeast(0L) * 1000L,
                android.media.MediaMetadataRetriever.OPTION_CLOSEST
            ) ?: return null
            val outFile = java.io.File(outDir, "freeze_${UUID.randomUUID().toString().take(8)}.jpg")
            java.io.FileOutputStream(outFile).use { fos ->
                bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, fos)
            }
            if (!bmp.isRecycled) bmp.recycle()
            outFile.takeIf { it.exists() && it.length() > 0L }?.absolutePath
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    internal fun computeNormalizedGain(
        measuredRmsDbfs: Double?,
        targetDbfs: Double = -16.0,
        fallbackVolume: Float = 1.0f
    ): Float {
        if (measuredRmsDbfs == null || !measuredRmsDbfs.isFinite() || measuredRmsDbfs <= -60.0) {
            return fallbackVolume
        }
        val deltaDb = (targetDbfs - measuredRmsDbfs).coerceIn(-9.0, 6.0)
        val linear = 10.0.pow(deltaDb / 20.0)
        return linear.toFloat().coerceIn(0.35f, 2.0f)
    }

    private fun ensureVideoTrackByName(tracks: List<EditorTrack>, nameOrId: String): Pair<List<EditorTrack>, String> {
        val existing = tracks.firstOrNull {
            it.type == EditorTrackType.VIDEO && (it.id == nameOrId || it.name.equals(nameOrId, ignoreCase = true))
        }
        if (existing != null) return tracks to existing.id
        val normalizedName = nameOrId.uppercase(Locale.US)
        val nextOrder = (tracks.filter { it.type == EditorTrackType.VIDEO }.maxOfOrNull { it.orderIndex } ?: 0) + 1
        val newId = "track_v_${normalizedName.lowercase(Locale.US)}_${UUID.randomUUID().toString().take(4)}"
        val created = EditorTrack(id = newId, type = EditorTrackType.VIDEO, name = normalizedName, orderIndex = nextOrder)
        return (tracks + created) to newId
    }

    private fun ensureAudioTrackByName(tracks: List<EditorTrack>, nameOrId: String): Pair<List<EditorTrack>, String> {
        val existing = tracks.firstOrNull {
            it.type == EditorTrackType.AUDIO && (it.id == nameOrId || it.name.equals(nameOrId, ignoreCase = true))
        }
        if (existing != null) return tracks to existing.id
        val normalizedName = nameOrId.uppercase(Locale.US)
        val nextOrder = (tracks.filter { it.type == EditorTrackType.AUDIO }.maxOfOrNull { it.orderIndex } ?: 0) + 1
        val newId = "track_a_${normalizedName.lowercase(Locale.US)}_${UUID.randomUUID().toString().take(4)}"
        val created = EditorTrack(id = newId, type = EditorTrackType.AUDIO, name = normalizedName, orderIndex = nextOrder)
        return (tracks + created) to newId
    }

    internal fun clampNormalizedInsideSafeZone(
        x: Float,
        y: Float,
        safeZonePreset: SafeZonePreset,
        aspectRatio: AspectRatioPreset = AspectRatioPreset.R_9_16,
        sourceWidth: Int = 1080,
        sourceHeight: Int = 1920
    ): Pair<Float, Float> {
        val insets = SafeZoneGeometry.computeInsets(safeZonePreset, aspectRatio, sourceWidth, sourceHeight)
            ?: return x.coerceIn(0.08f, 0.92f) to y.coerceIn(0.08f, 0.92f)
        val minX = insets.leftFrac.coerceIn(0.05f, 0.45f)
        val maxX = (1f - insets.rightFrac).coerceIn(minX + 0.05f, 0.95f)
        val minY = insets.topFrac.coerceIn(0.05f, 0.45f)
        val maxY = (1f - insets.bottomFrac).coerceIn(minY + 0.05f, 0.95f)
        return x.coerceIn(minX, maxX) to y.coerceIn(minY, maxY)
    }

    private fun resolveStableClip(
        project: EditorProject,
        clipId: String?,
        tempClipIds: Map<String, String> = emptyMap()
    ): EditorClip? {
        val raw = clipId?.trim().orEmpty()
        if (raw.isEmpty()) {
            return if (project.clips.size == 1) project.clips.first() else null
        }
        val resolvedId = tempClipIds[raw] ?: raw
        return project.clips.firstOrNull { it.id == resolvedId }
    }

    private fun resolveStableText(
        project: EditorProject,
        textId: String?,
        tempTextIds: Map<String, String> = emptyMap()
    ): EditorTextOverlay? {
        val raw = textId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val resolvedId = tempTextIds[raw] ?: raw
        return project.textOverlays.firstOrNull { it.id == resolvedId }
    }

    private fun resolveTargetClip(
        project: EditorProject,
        clipId: String?,
        clipIndex: Int?,
        initialClipIds: List<String> = emptyList(),
        createdClipIds: List<String> = emptyList(),
        tempClipIds: Map<String, String> = emptyMap()
    ): EditorClip? {
        if (!clipId.isNullOrBlank()) {
            val resolvedId = tempClipIds[clipId.trim()] ?: clipId.trim()
            return project.clips.firstOrNull { it.id == resolvedId }
        }
        if (clipIndex != null) {
            if (initialClipIds.isNotEmpty() || createdClipIds.isNotEmpty()) {
                val targetId = if (clipIndex in initialClipIds.indices) {
                    initialClipIds[clipIndex]
                } else {
                    createdClipIds.getOrNull(clipIndex - initialClipIds.size)
                }
                return targetId?.let { id -> project.clips.firstOrNull { it.id == id } }
            }
            return project.clips.sortedBy { it.timelineStartMs }.getOrNull(clipIndex)
        }
        return project.clips.sortedBy { it.timelineStartMs }.firstOrNull()
    }

    private fun resolveTargetClipsOrAll(
        project: EditorProject,
        clipId: String?,
        clipIndex: Int?,
        initialClipIds: List<String> = emptyList(),
        createdClipIds: List<String> = emptyList(),
        tempClipIds: Map<String, String> = emptyMap()
    ): List<EditorClip> {
        val sorted = project.clips.sortedBy { it.timelineStartMs }
        if (!clipId.isNullOrBlank()) {
            if (clipId.equals("all", ignoreCase = true)) return sorted
            val resolvedId = tempClipIds[clipId.trim()] ?: clipId.trim()
            return listOfNotNull(project.clips.firstOrNull { it.id == resolvedId })
        }
        if (clipIndex != null) {
            if (initialClipIds.isNotEmpty() || createdClipIds.isNotEmpty()) {
                val targetId = if (clipIndex in initialClipIds.indices) {
                    initialClipIds[clipIndex]
                } else {
                    createdClipIds.getOrNull(clipIndex - initialClipIds.size)
                }
                return listOfNotNull(targetId?.let { id -> project.clips.firstOrNull { it.id == id } })
            }
            return listOfNotNull(sorted.getOrNull(clipIndex))
        }
        return sorted
    }

    private fun resolveTargetText(
        project: EditorProject,
        textId: String?,
        textIndex: Int?,
        initialTextIds: List<String> = emptyList(),
        createdTextIds: List<String> = emptyList(),
        tempTextIds: Map<String, String> = emptyMap()
    ): EditorTextOverlay? {
        if (!textId.isNullOrBlank()) {
            val resolvedId = tempTextIds[textId.trim()] ?: textId.trim()
            return project.textOverlays.firstOrNull { it.id == resolvedId }
        }
        val nonSubs = project.textOverlays.filter { !it.isSubtitle }.sortedBy { it.startMs }
        if (textIndex != null) {
            if (initialTextIds.isNotEmpty() || createdTextIds.isNotEmpty()) {
                val targetId = if (textIndex in initialTextIds.indices) {
                    initialTextIds[textIndex]
                } else {
                    createdTextIds.getOrNull(textIndex - initialTextIds.size)
                }
                return targetId?.let { id -> nonSubs.firstOrNull { it.id == id } }
            }
            return nonSubs.getOrNull(textIndex)
        }
        return nonSubs.firstOrNull()
    }

    private fun packVideoTrack(project: EditorProject, trackId: String): EditorProject {
        val trackClips = project.clips.filter { it.trackId == trackId }.sortedBy { it.timelineStartMs }
        val otherClips = project.clips.filterNot { it.trackId == trackId }
        var cursor = 0L
        val linkOffsets = mutableMapOf<String, Long>()
        val repacked = trackClips.map { c ->
            val moved = c.copy(timelineStartMs = cursor)
            c.linkGroupId?.let { lid -> linkOffsets[lid] = cursor }
            cursor = moved.timelineEndMs
            moved
        }
        val syncedAudios = project.audioTracks.map { a ->
            val lid = a.linkGroupId
            val newStart = if (lid != null) linkOffsets[lid] else null
            if (newStart != null) a.copy(startOffsetMs = newStart) else a
        }
        return project.copy(clips = otherClips + repacked, audioTracks = syncedAudios)
    }

    private fun packAudioTrack(project: EditorProject, trackId: String): EditorProject {
        val trackAudios = project.audioTracks.filter { it.trackId == trackId }.sortedBy { it.startOffsetMs }
        val otherAudios = project.audioTracks.filterNot { it.trackId == trackId }
        var cursor = 0L
        val repacked = trackAudios.map { a ->
            val moved = a.copy(startOffsetMs = cursor)
            cursor = moved.timelineEndMs
            moved
        }
        return project.copy(audioTracks = otherAudios + repacked)
    }

    private fun packTextTrack(project: EditorProject, trackId: String): EditorProject {
        val trackTexts = project.textOverlays.filter { it.trackId == trackId }.sortedBy { it.startMs }
        val otherTexts = project.textOverlays.filterNot { it.trackId == trackId }
        var cursor = 0L
        val repacked = trackTexts.map { t ->
            val dur = t.durationMs.coerceAtLeast(150L)
            val moved = t.copy(startMs = cursor, endMs = cursor + dur)
            cursor = moved.endMs
            moved
        }
        return project.copy(textOverlays = (otherTexts + repacked).sortedBy { it.startMs })
    }

    internal fun parseAspectRatioPreset(raw: String?): AspectRatioPreset? = when (raw?.trim()?.lowercase(Locale.US)) {
        "9:16", "r_9_16", "vertical" -> AspectRatioPreset.R_9_16
        "16:9", "r_16_9", "landscape" -> AspectRatioPreset.R_16_9
        "1:1", "r_1_1", "square" -> AspectRatioPreset.R_1_1
        "4:5", "r_4_5", "portrait" -> AspectRatioPreset.R_4_5
        "4:3", "r_4_3", "classic" -> AspectRatioPreset.R_4_3
        "original", "source" -> AspectRatioPreset.ORIGINAL
        else -> null
    }

    private fun parseEasing(raw: String?): EasingType = when (raw?.trim()?.lowercase(Locale.US)) {
        "linear" -> EasingType.LINEAR
        "ease_in" -> EasingType.EASE_IN
        "ease_out" -> EasingType.EASE_OUT
        else -> EasingType.EASE_IN_OUT
    }

    internal fun parseColorHex(raw: String?): Long? {
        val cleaned = raw?.trim()?.removePrefix("#")?.removePrefix("0x")?.removePrefix("0X") ?: return null
        if (cleaned.length == 6) {
            val rgb = cleaned.toLongOrNull(16) ?: return null
            return 0xFF000000L or rgb
        }
        if (cleaned.length == 8) {
            return cleaned.toLongOrNull(16)
        }
        return null
    }

    private fun fmt2(v: Double): String = String.format(Locale.US, "%.2f", v)
}

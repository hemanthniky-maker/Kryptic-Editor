package com.example.data

import com.example.model.AiEditOperation
import com.example.model.AiMediaClipDigest
import com.example.model.EditorAudioTrack
import com.example.model.EditorClip
import com.example.model.EditorProject
import com.example.model.EditorTrackType
import com.example.model.SafeZoneGeometry
import com.example.model.SafeZonePreset
import com.example.util.KrypticDiagnostics
import java.io.File
import java.util.Locale
import kotlin.math.abs

enum class QcSeverity {
    INFO,
    WARNING,
    CRITICAL
}

data class QcIssue(
    val severity: QcSeverity,
    val code: String,
    val entityId: String? = null,
    val message: String,
    val suggestedFixOp: AiEditOperation? = null,
    val autoFixable: Boolean = false
)

data class QcReport(
    val issues: List<QcIssue>,
    val autoFixedCount: Int = 0,
    val autoFixedNotes: List<String> = emptyList(),
    val repairedProject: EditorProject,
    val needsAiRepair: Boolean = false
) {
    val criticalIssues: List<QcIssue> get() = issues.filter { it.severity == QcSeverity.CRITICAL }
    val hasCritical: Boolean get() = criticalIssues.isNotEmpty()
}

/**
 * 100% local, zero-token deterministic Post-Edit Quality Control verifier & auto-fixer.
 * Inspects an edited [EditorProject], auto-repairs deterministic issues safely on unlocked tracks,
 * logs findings via [KrypticDiagnostics], and flags unfixable critical issues for at most one AI repair pass.
 */
object AiPostEditVerifier {

    private const val PRIMARY_GAP_THRESHOLD_MS = 60L
    private const val OVERLAP_THRESHOLD_MS = 40L
    private const val MIN_CLIP_DURATION_MS = 250L
    private const val MIN_CUT_FADE_MS = 40L
    private const val AUTO_CROSS_CUT_FADE_MS = 80L
    private const val CLIPPED_DIALOGUE_VOL = 1.8f
    private const val SAFE_DIALOGUE_CAP_VOL = 1.5f
    private const val LOUD_MUSIC_VOL_THRESHOLD = 0.35f
    private const val AUTO_DUCKED_MUSIC_VOL = 0.28f
    private const val DURATION_DRIFT_WARN_FRAC = 0.15
    private const val DURATION_DRIFT_CRITICAL_FRAC = 0.30

    fun verify(
        beforeProject: EditorProject? = null,
        afterProject: EditorProject,
        safeZonePreset: SafeZonePreset = SafeZonePreset.OFF,
        clipDigests: List<AiMediaClipDigest> = emptyList(),
        targetDurationSec: Double? = null
    ): QcReport = verifyAndAutoFix(
        beforeProject = beforeProject,
        afterProject = afterProject,
        safeZonePreset = safeZonePreset,
        clipDigests = clipDigests,
        targetDurationSec = targetDurationSec,
        autoFix = false
    )

    fun verifyAndAutoFix(
        beforeProject: EditorProject? = null,
        afterProject: EditorProject,
        safeZonePreset: SafeZonePreset = SafeZonePreset.OFF,
        clipDigests: List<AiMediaClipDigest> = emptyList(),
        targetDurationSec: Double? = null,
        autoFix: Boolean = true
    ): QcReport {
        val initialIssues = inspect(
            beforeProject = beforeProject,
            project = afterProject,
            safeZonePreset = safeZonePreset,
            clipDigests = clipDigests,
            targetDurationSec = targetDurationSec
        )

        var working = afterProject
        var fixedCount = 0
        val fixedNotes = mutableListOf<String>()
        var currentIssues = initialIssues

        if (autoFix) {
            repeat(2) {
                if (currentIssues.none { it.autoFixable }) return@repeat
                val (fixedProj, count, notes) = applyLocalAutoFixes(
                    project = working,
                    issues = currentIssues,
                    safeZonePreset = safeZonePreset
                )
                if (count == 0) return@repeat
                working = fixedProj
                fixedCount += count
                fixedNotes += notes
                currentIssues = inspect(
                    beforeProject = beforeProject,
                    project = working,
                    safeZonePreset = safeZonePreset,
                    clipDigests = clipDigests,
                    targetDurationSec = targetDurationSec
                )
            }
        }

        val finalIssues = currentIssues

        logIssues(
            issues = finalIssues,
            autoFixedCount = fixedCount,
            beforeProject = beforeProject,
            afterProject = working,
            targetDurationSec = targetDurationSec
        )

        val needsAiRepair = finalIssues.any { it.severity == QcSeverity.CRITICAL && !it.autoFixable }
        return QcReport(
            issues = finalIssues,
            autoFixedCount = fixedCount,
            autoFixedNotes = fixedNotes,
            repairedProject = working,
            needsAiRepair = needsAiRepair
        )
    }

    /**
     * Runs local QC verification + auto-fix, and if unfixable critical issues remain, triggers
     * AT MOST ONE targeted repair callback. Even if critical issues persist after that single pass,
     * it stops cleanly and never loops infinitely.
     */
    suspend fun runSinglePassQcRepair(
        beforeProject: EditorProject? = null,
        initialProject: EditorProject,
        safeZonePreset: SafeZonePreset = SafeZonePreset.OFF,
        clipDigests: List<AiMediaClipDigest> = emptyList(),
        targetDurationSec: Double? = null,
        repairCallback: suspend (project: EditorProject, repairPrompt: String, criticalIssues: List<QcIssue>) -> EditorProject?
    ): Pair<QcReport, Int> {
        val firstReport = verifyAndAutoFix(
            beforeProject = beforeProject,
            afterProject = initialProject,
            safeZonePreset = safeZonePreset,
            clipDigests = clipDigests,
            targetDurationSec = targetDurationSec,
            autoFix = true
        )
        if (!firstReport.needsAiRepair) {
            return firstReport to 0
        }
        val repairPrompt = buildCompactRepairPrompt(firstReport.criticalIssues)
        val repairedByAi = repairCallback(firstReport.repairedProject, repairPrompt, firstReport.criticalIssues)
            ?: return firstReport to 1
        val secondReport = verifyAndAutoFix(
            beforeProject = beforeProject,
            afterProject = repairedByAi,
            safeZonePreset = safeZonePreset,
            clipDigests = clipDigests,
            targetDurationSec = targetDurationSec,
            autoFix = true
        )
        KrypticDiagnostics.log(
            category = "ai_qc",
            action = "single_pass_repair_done",
            details = "remainingCritical=${secondReport.criticalIssues.size}, autoFixed=${secondReport.autoFixedCount}"
        )
        // Strictly capped at 1 AI repair pass: never invoke repairCallback again.
        return secondReport.copy(needsAiRepair = false) to 1
    }

    /**
     * Builds a compact single-pass repair prompt describing only the remaining unfixable critical issues.
     */
    fun buildCompactRepairPrompt(issues: List<QcIssue>, maxItems: Int = 6): String {
        val actionable = issues.filter { it.severity == QcSeverity.CRITICAL }.take(maxItems)
        return buildString {
            append("Fix ONLY these post-edit QC issues using mode:\"patch\" and stable IDs:")
            actionable.forEach { iss ->
                val target = iss.entityId?.let { " id=$it" }.orEmpty()
                append(" [${iss.code}$target: ${iss.message}]")
            }
        }
    }

    private fun inspect(
        beforeProject: EditorProject?,
        project: EditorProject,
        safeZonePreset: SafeZonePreset,
        clipDigests: List<AiMediaClipDigest>,
        targetDurationSec: Double?
    ): List<QcIssue> {
        val issues = mutableListOf<QcIssue>()
        val tracksById = project.tracks.associateBy { it.id }
        val primaryV1 = project.tracks
            .filter { it.type == EditorTrackType.VIDEO }
            .minByOrNull { it.orderIndex }?.id
            ?: EditorClip.DEFAULT_VIDEO_TRACK_ID
        val v1Name = tracksById[primaryV1]?.name ?: "V1"
        val isTrackLocked: (String) -> Boolean = { tracksById[it]?.locked == true }
        val digestByClipId = clipDigests.associateBy { it.clipId }

        // 1. Primary V1 gaps & same-track overlaps
        project.clips.groupBy { it.trackId }.forEach { (trackId, trackClips) ->
            val ordered = trackClips.sortedBy { it.timelineStartMs }
            val trackName = tracksById[trackId]?.name ?: trackId
            if (trackId == primaryV1 && ordered.isNotEmpty() && ordered.first().timelineStartMs > PRIMARY_GAP_THRESHOLD_MS) {
                val gapMs = ordered.first().timelineStartMs
                issues += QcIssue(
                    severity = QcSeverity.WARNING,
                    code = "V1_GAP",
                    entityId = ordered.first().id,
                    message = "Leading gap of ${gapMs}ms on $v1Name",
                    suggestedFixOp = AiEditOperation(op = "close_gaps", targetTrack = v1Name),
                    autoFixable = !isTrackLocked(trackId)
                )
            }
            for (i in 0 until ordered.size - 1) {
                val a = ordered[i]
                val b = ordered[i + 1]
                val delta = b.timelineStartMs - a.timelineEndMs
                if (trackId == primaryV1 && delta > PRIMARY_GAP_THRESHOLD_MS) {
                    issues += QcIssue(
                        severity = QcSeverity.WARNING,
                        code = "V1_GAP",
                        entityId = b.id,
                        message = "Gap of ${delta}ms on $v1Name before ${b.id}",
                        suggestedFixOp = AiEditOperation(op = "close_gaps", targetTrack = v1Name),
                        autoFixable = !isTrackLocked(trackId)
                    )
                } else if (delta < -OVERLAP_THRESHOLD_MS) {
                    issues += QcIssue(
                        severity = QcSeverity.CRITICAL,
                        code = "SAME_TRACK_OVERLAP",
                        entityId = b.id,
                        message = "Overlap of ${-delta}ms between ${a.id} and ${b.id} on $trackName",
                        suggestedFixOp = AiEditOperation(op = "close_gaps", targetTrack = trackName),
                        autoFixable = false
                    )
                }

                // 5. Abrupt audio cuts at hard-cut boundaries between adjacent unmuted clips with audio
                if (abs(delta) <= PRIMARY_GAP_THRESHOLD_MS &&
                    a.hasAudio && !a.muted && b.hasAudio && !b.muted
                ) {
                    if (a.fadeOutMs < MIN_CUT_FADE_MS) {
                        issues += QcIssue(
                            severity = QcSeverity.WARNING,
                            code = "ABRUPT_AUDIO_CUT",
                            entityId = a.id,
                            message = "Hard cut out on ${a.id} has fadeOut=${a.fadeOutMs}ms (<${MIN_CUT_FADE_MS}ms)",
                            suggestedFixOp = AiEditOperation(op = "set_fades", clipId = a.id, fadeOutSec = AUTO_CROSS_CUT_FADE_MS / 1000.0),
                            autoFixable = !isTrackLocked(a.trackId)
                        )
                    }
                    if (b.fadeInMs < MIN_CUT_FADE_MS) {
                        issues += QcIssue(
                            severity = QcSeverity.WARNING,
                            code = "ABRUPT_AUDIO_CUT",
                            entityId = b.id,
                            message = "Hard cut in on ${b.id} has fadeIn=${b.fadeInMs}ms (<${MIN_CUT_FADE_MS}ms)",
                            suggestedFixOp = AiEditOperation(op = "set_fades", clipId = b.id, fadeInSec = AUTO_CROSS_CUT_FADE_MS / 1000.0),
                            autoFixable = !isTrackLocked(b.trackId)
                        )
                    }
                }
            }
        }

        // 3. Missing/unreadable media assets or missing reversedCachePath
        val assetsById = project.mediaAssets.associateBy { it.assetId }
        project.mediaAssets.filter { !it.isAvailable }.forEach { asset ->
            issues += QcIssue(
                severity = QcSeverity.CRITICAL,
                code = "MISSING_MEDIA",
                entityId = asset.assetId,
                message = "Media asset '${asset.displayName}' is unavailable",
                autoFixable = false
            )
        }
        project.clips.forEach { clip ->
            if (clip.isReversed) {
                val revPath = clip.reversedCachePath
                val missingFile = revPath.isNullOrBlank() || (!revPath.startsWith("content://") && revPath.startsWith("/") && !File(revPath).exists())
                if (missingFile) {
                    issues += QcIssue(
                        severity = QcSeverity.CRITICAL,
                        code = "MISSING_REVERSED_MEDIA",
                        entityId = clip.id,
                        message = "Reversed clip '${clip.id}' is missing reversedCachePath",
                        suggestedFixOp = AiEditOperation(op = "reverse_clip", clipId = clip.id, reverse = false),
                        autoFixable = false
                    )
                }
            } else if (clip.assetId != null && assetsById[clip.assetId]?.isAvailable == false) {
                issues += QcIssue(
                    severity = QcSeverity.CRITICAL,
                    code = "MISSING_MEDIA",
                    entityId = clip.id,
                    message = "Clip '${clip.id}' references unavailable asset '${clip.assetId}'",
                    autoFixable = false
                )
            }

            // 4. Clips shorter than 0.25s or invalid trim range
            val rawDurMs = (clip.trimEndMs - clip.trimStartMs)
            if (rawDurMs <= 0L || clip.effectiveDurationMs < MIN_CLIP_DURATION_MS) {
                issues += QcIssue(
                    severity = QcSeverity.CRITICAL,
                    code = "CLIP_TOO_SHORT",
                    entityId = clip.id,
                    message = "Clip '${clip.id}' duration ${clip.effectiveDurationMs}ms is under ${MIN_CLIP_DURATION_MS}ms",
                    autoFixable = false
                )
            }

            // 6a. Clipped dialogue volume
            if (clip.hasAudio && !clip.muted && clip.volume > CLIPPED_DIALOGUE_VOL) {
                issues += QcIssue(
                    severity = QcSeverity.WARNING,
                    code = "CLIPPED_DIALOGUE",
                    entityId = clip.id,
                    message = "Clip '${clip.id}' volume ${fmt2(clip.volume.toDouble())} may clip (>1.8x)",
                    suggestedFixOp = AiEditOperation(op = "set_audio", clipId = clip.id, volume = SAFE_DIALOGUE_CAP_VOL.toDouble()),
                    autoFixable = !isTrackLocked(clip.trackId)
                )
            }
        }

        // 6b. Loud/unducked background music relative to dialogue
        val dialogueClips = project.clips.filter {
            it.trackId == primaryV1 && !it.isImage && it.hasAudio && !it.muted
        }
        val dialogueRms = dialogueClips.mapNotNull { digestByClipId[it.id]?.rmsDbfs }.average().takeIf { !it.isNaN() }
        project.audioTracks.filter { !it.muted }.forEach { aud ->
            val isMusicLike = aud.linkGroupId == null && (
                aud.duckUnderSpeech ||
                    aud.displayName.lowercase(Locale.US).let { it.contains("music") || it.contains("bgm") } ||
                    aud.trackId != EditorAudioTrack.DEFAULT_AUDIO_TRACK_ID
                )
            if (isMusicLike && dialogueClips.isNotEmpty()) {
                val overlapsDialogue = dialogueClips.any { d ->
                    aud.startOffsetMs < d.timelineEndMs && aud.timelineEndMs > d.timelineStartMs
                }
                val isTooLoud = overlapsDialogue && (
                    aud.volume > LOUD_MUSIC_VOL_THRESHOLD ||
                        (!aud.duckUnderSpeech && aud.volume > 0.25f) ||
                        (dialogueRms != null && dialogueRms < -20.0 && aud.volume > 0.25f)
                    )
                if (isTooLoud) {
                    issues += QcIssue(
                        severity = QcSeverity.WARNING,
                        code = "LOUD_MUSIC",
                        entityId = aud.id,
                        message = "Music '${aud.id}' vol=${fmt2(aud.volume.toDouble())} duck=${aud.duckUnderSpeech} may overpower dialogue",
                        suggestedFixOp = AiEditOperation(
                            op = "set_audio",
                            audioId = aud.id,
                            volume = AUTO_DUCKED_MUSIC_VOL.toDouble(),
                            duckUnderSpeech = true
                        ),
                        autoFixable = !isTrackLocked(aud.trackId)
                    )
                }
            }
            if (aud.volume > CLIPPED_DIALOGUE_VOL) {
                issues += QcIssue(
                    severity = QcSeverity.WARNING,
                    code = "CLIPPED_AUDIO",
                    entityId = aud.id,
                    message = "Audio '${aud.id}' volume ${fmt2(aud.volume.toDouble())} may clip",
                    suggestedFixOp = AiEditOperation(op = "set_audio", audioId = aud.id, volume = SAFE_DIALOGUE_CAP_VOL.toDouble()),
                    autoFixable = !isTrackLocked(aud.trackId)
                )
            }
        }

        // 7. Captions/texts out of sync or outside SafeZoneGeometry bounds
        val totalMs = project.totalDurationMs
        val effectiveInsets = SafeZoneGeometry.computeInsets(
            preset = if (safeZonePreset == SafeZonePreset.OFF) SafeZonePreset.REELS else safeZonePreset,
            aspectRatio = project.aspectRatio
        )
        val useStrictSafeZone = safeZonePreset != SafeZonePreset.OFF
        val minX = if (useStrictSafeZone && effectiveInsets != null) (effectiveInsets.leftFrac + 0.03f) else 0.08f
        val maxX = if (useStrictSafeZone && effectiveInsets != null) (1f - effectiveInsets.rightFrac - 0.03f) else 0.92f
        val minY = if (useStrictSafeZone && effectiveInsets != null) (effectiveInsets.topFrac + 0.02f) else 0.08f
        val maxY = if (useStrictSafeZone && effectiveInsets != null) (1f - effectiveInsets.bottomFrac - 0.02f) else 0.92f

        project.textOverlays.forEach { ov ->
            if (ov.endMs <= ov.startMs || ov.startMs < 0L || (totalMs > 0L && ov.endMs > totalMs + 500L)) {
                issues += QcIssue(
                    severity = QcSeverity.WARNING,
                    code = "CAPTION_OUT_OF_SYNC",
                    entityId = ov.id,
                    message = "Overlay '${ov.id}' range ${ov.startMs}-${ov.endMs}ms exceeds timeline (${totalMs}ms)",
                    autoFixable = !isTrackLocked(ov.trackId) && totalMs >= 250L
                )
            }
            if (ov.normalizedX < minX - 0.005f || ov.normalizedX > maxX + 0.005f ||
                ov.normalizedY < minY - 0.005f || ov.normalizedY > maxY + 0.005f
            ) {
                issues += QcIssue(
                    severity = QcSeverity.WARNING,
                    code = "CAPTION_OUT_OF_BOUNDS",
                    entityId = ov.id,
                    message = "Overlay '${ov.id}' pos (${fmt2(ov.normalizedX.toDouble())},${fmt2(ov.normalizedY.toDouble())}) outside safe zone",
                    autoFixable = !isTrackLocked(ov.trackId)
                )
            }
        }

        // 8. Unmuted B-roll on V2+ overlapping dialogue
        project.clips
            .filter { it.trackId != primaryV1 && !it.isImage && it.hasAudio && !it.muted }
            .forEach { b ->
                val overlapsDialogue = dialogueClips.any { d ->
                    b.timelineStartMs < d.timelineEndMs && b.timelineEndMs > d.timelineStartMs
                }
                if (overlapsDialogue) {
                    issues += QcIssue(
                        severity = QcSeverity.WARNING,
                        code = "UNMUTED_BROLL",
                        entityId = b.id,
                        message = "B-roll '${b.id}' on non-primary track is unmuted over dialogue",
                        suggestedFixOp = AiEditOperation(op = "set_audio", clipId = b.id, muted = true),
                        autoFixable = !isTrackLocked(b.trackId)
                    )
                }
            }

        // 9. Locked track modifications
        if (beforeProject != null) {
            val lockedBeforeIds = beforeProject.tracks.filter { it.locked }.map { it.id }.toSet()
            if (lockedBeforeIds.isNotEmpty()) {
                val beforeClips = beforeProject.clips.filter { it.trackId in lockedBeforeIds }.sortedBy { it.id }
                val afterClips = project.clips.filter { it.trackId in lockedBeforeIds }.sortedBy { it.id }
                if (beforeClips != afterClips) {
                    issues += QcIssue(
                        severity = QcSeverity.CRITICAL,
                        code = "LOCKED_TRACK_MODIFIED",
                        entityId = lockedBeforeIds.firstOrNull(),
                        message = "Locked video track content was modified",
                        autoFixable = false
                    )
                }
                val beforeAud = beforeProject.audioTracks.filter { it.trackId in lockedBeforeIds }.sortedBy { it.id }
                val afterAud = project.audioTracks.filter { it.trackId in lockedBeforeIds }.sortedBy { it.id }
                if (beforeAud != afterAud) {
                    issues += QcIssue(
                        severity = QcSeverity.CRITICAL,
                        code = "LOCKED_TRACK_MODIFIED",
                        entityId = lockedBeforeIds.firstOrNull(),
                        message = "Locked audio track content was modified",
                        autoFixable = false
                    )
                }
                val beforeTxt = beforeProject.textOverlays.filter { it.trackId in lockedBeforeIds }.sortedBy { it.id }
                val afterTxt = project.textOverlays.filter { it.trackId in lockedBeforeIds }.sortedBy { it.id }
                if (beforeTxt != afterTxt) {
                    issues += QcIssue(
                        severity = QcSeverity.CRITICAL,
                        code = "LOCKED_TRACK_MODIFIED",
                        entityId = lockedBeforeIds.firstOrNull(),
                        message = "Locked text track content was modified",
                        autoFixable = false
                    )
                }
            }
        }

        // 10. Duration drift against requested targetDurationSec
        if (targetDurationSec != null && targetDurationSec > 0.5 && totalMs > 0L) {
            val actualSec = totalMs / 1000.0
            val driftFrac = abs(actualSec - targetDurationSec) / targetDurationSec
            if (driftFrac > DURATION_DRIFT_WARN_FRAC) {
                val pct = (driftFrac * 100.0).toInt()
                issues += QcIssue(
                    severity = QcSeverity.CRITICAL,
                    code = "DURATION_DRIFT",
                    entityId = project.id,
                    message = "Duration ${fmt2(actualSec)}s drifts $pct% from target ${fmt2(targetDurationSec)}s",
                    autoFixable = false
                )
            }
        }

        return issues
    }

    private fun applyLocalAutoFixes(
        project: EditorProject,
        issues: List<QcIssue>,
        safeZonePreset: SafeZonePreset
    ): Triple<EditorProject, Int, List<String>> {
        var current = project
        var fixCount = 0
        val notes = mutableListOf<String>()
        val tracksById = current.tracks.associateBy { it.id }
        val primaryV1 = current.tracks
            .filter { it.type == EditorTrackType.VIDEO }
            .minByOrNull { it.orderIndex }?.id
            ?: EditorClip.DEFAULT_VIDEO_TRACK_ID
        val isTrackLocked: (String) -> Boolean = { tracksById[it]?.locked == true }

        // A. Close V1 gaps locally (keeping linked audio aligned)
        if (issues.any { it.code == "V1_GAP" && it.autoFixable } && !isTrackLocked(primaryV1)) {
            val v1Clips = current.clips.filter { it.trackId == primaryV1 }.sortedBy { it.timelineStartMs }
            val otherClips = current.clips.filterNot { it.trackId == primaryV1 }
            var cursor = 0L
            val linkOffsets = mutableMapOf<String, Long>()
            val repacked = v1Clips.map { c ->
                val moved = c.copy(timelineStartMs = cursor)
                c.linkGroupId?.let { lid -> linkOffsets[lid] = cursor }
                cursor = moved.timelineEndMs
                moved
            }
            val syncedAudio = current.audioTracks.map { a ->
                val newStart = a.linkGroupId?.let { linkOffsets[it] }
                if (newStart != null) a.copy(startOffsetMs = newStart) else a
            }
            current = current.copy(clips = otherClips + repacked, audioTracks = syncedAudio)
            fixCount++
            notes += "closed V1 gaps"
        }

        // B. Mute unmuted V2+ B-roll over dialogue
        val unmutedBrollIds = issues.filter { it.code == "UNMUTED_BROLL" && it.autoFixable }.mapNotNull { it.entityId }.toSet()
        if (unmutedBrollIds.isNotEmpty()) {
            current = current.copy(
                clips = current.clips.map { c ->
                    if (c.id in unmutedBrollIds && !isTrackLocked(c.trackId)) c.copy(muted = true) else c
                }
            )
            fixCount += unmutedBrollIds.size
            notes += "muted ${unmutedBrollIds.size} B-roll clip(s)"
        }

        // C. Add 80ms cross-cut fades on abrupt adjacent hard cuts
        val abruptClipIds = issues.filter { it.code == "ABRUPT_AUDIO_CUT" && it.autoFixable }.mapNotNull { it.entityId }.toSet()
        if (abruptClipIds.isNotEmpty()) {
            val orderedV1 = current.clips.filter { it.trackId == primaryV1 }.sortedBy { it.timelineStartMs }
            val needFadeIn = mutableSetOf<String>()
            val needFadeOut = mutableSetOf<String>()
            for (i in 0 until orderedV1.size - 1) {
                val a = orderedV1[i]
                val b = orderedV1[i + 1]
                if (abs(b.timelineStartMs - a.timelineEndMs) <= PRIMARY_GAP_THRESHOLD_MS) {
                    if (a.id in abruptClipIds && a.fadeOutMs < MIN_CUT_FADE_MS) needFadeOut += a.id
                    if (b.id in abruptClipIds && b.fadeInMs < MIN_CUT_FADE_MS) needFadeIn += b.id
                }
            }
            if (needFadeIn.isNotEmpty() || needFadeOut.isNotEmpty()) {
                current = current.copy(
                    clips = current.clips.map { c ->
                        if (isTrackLocked(c.trackId)) c else {
                            val maxFade = (c.effectiveDurationMs / 2L).coerceAtMost(AUTO_CROSS_CUT_FADE_MS)
                            val fi = if (c.id in needFadeIn) maxOf(c.fadeInMs, maxFade) else c.fadeInMs
                            val fo = if (c.id in needFadeOut) maxOf(c.fadeOutMs, maxFade) else c.fadeOutMs
                            if (fi != c.fadeInMs || fo != c.fadeOutMs) c.copy(fadeInMs = fi, fadeOutMs = fo) else c
                        }
                    }
                )
                fixCount++
                notes += "added 80ms cut fades"
            }
        }

        // D. Cap clipped dialogue & duck loud music
        val clippedClipIds = issues.filter { it.code == "CLIPPED_DIALOGUE" && it.autoFixable }.mapNotNull { it.entityId }.toSet()
        if (clippedClipIds.isNotEmpty()) {
            current = current.copy(
                clips = current.clips.map { c ->
                    if (c.id in clippedClipIds && !isTrackLocked(c.trackId)) c.copy(volume = SAFE_DIALOGUE_CAP_VOL) else c
                }
            )
            fixCount += clippedClipIds.size
            notes += "capped clipped dialogue"
        }

        val loudMusicIds = issues.filter { it.code == "LOUD_MUSIC" && it.autoFixable }.mapNotNull { it.entityId }.toSet()
        val clippedAudioIds = issues.filter { it.code == "CLIPPED_AUDIO" && it.autoFixable }.mapNotNull { it.entityId }.toSet()
        if (loudMusicIds.isNotEmpty() || clippedAudioIds.isNotEmpty()) {
            current = current.copy(
                audioTracks = current.audioTracks.map { a ->
                    when {
                        isTrackLocked(a.trackId) -> a
                        a.id in loudMusicIds -> a.copy(
                            volume = a.volume.coerceAtMost(AUTO_DUCKED_MUSIC_VOL),
                            duckUnderSpeech = true
                        )
                        a.id in clippedAudioIds -> a.copy(volume = SAFE_DIALOGUE_CAP_VOL)
                        else -> a
                    }
                }
            )
            fixCount += (loudMusicIds + clippedAudioIds).size
            notes += "ducked loud music"
        }

        // E. Clamp captions/texts into safe zone & timeline span
        val outOfBoundsIds = issues.filter { it.code == "CAPTION_OUT_OF_BOUNDS" && it.autoFixable }.mapNotNull { it.entityId }.toSet()
        val outOfSyncIds = issues.filter { it.code == "CAPTION_OUT_OF_SYNC" && it.autoFixable }.mapNotNull { it.entityId }.toSet()
        if (outOfBoundsIds.isNotEmpty() || outOfSyncIds.isNotEmpty()) {
            val totalMs = current.totalDurationMs.coerceAtLeast(250L)
            val useStrict = safeZonePreset != SafeZonePreset.OFF
            val insets = if (useStrict) SafeZoneGeometry.computeInsets(safeZonePreset, current.aspectRatio) else null
            val minX = if (insets != null) (insets.leftFrac + 0.03f) else 0.08f
            val maxX = if (insets != null) (1f - insets.rightFrac - 0.03f) else 0.92f
            val minY = if (insets != null) (insets.topFrac + 0.02f) else 0.08f
            val maxY = if (insets != null) (1f - insets.bottomFrac - 0.02f) else 0.92f
            current = current.copy(
                textOverlays = current.textOverlays.map { ov ->
                    if (isTrackLocked(ov.trackId)) ov else {
                        val nx = if (ov.id in outOfBoundsIds) ov.normalizedX.coerceIn(minX, maxX) else ov.normalizedX
                        val ny = if (ov.id in outOfBoundsIds) ov.normalizedY.coerceIn(minY, maxY) else ov.normalizedY
                        val st = if (ov.id in outOfSyncIds) ov.startMs.coerceIn(0L, (totalMs - 250L).coerceAtLeast(0L)) else ov.startMs
                        val en = if (ov.id in outOfSyncIds) ov.endMs.coerceIn(st + 250L, totalMs) else ov.endMs
                        ov.copy(normalizedX = nx, normalizedY = ny, startMs = st, endMs = en)
                    }
                }
            )
            fixCount += (outOfBoundsIds + outOfSyncIds).size
            notes += "clamped captions to safe zone"
        }

        return Triple(current, fixCount, notes)
    }

    private fun logIssues(
        issues: List<QcIssue>,
        autoFixedCount: Int,
        beforeProject: EditorProject? = null,
        afterProject: EditorProject? = null,
        targetDurationSec: Double? = null
    ) {
        val crit = issues.count { it.severity == QcSeverity.CRITICAL }
        val warn = issues.count { it.severity == QcSeverity.WARNING }
        val metricsSuffix = if (afterProject != null) {
            val beforeDurMs = beforeProject?.totalDurationMs ?: -1L
            val afterDurMs = afterProject.totalDurationMs
            val targetStr = targetDurationSec?.let { fmt2(it) } ?: "none"
            ", beforeDurMs=$beforeDurMs, afterDurMs=$afterDurMs, targetSec=$targetStr, " +
                "clips=${afterProject.clips.size}, subs=${afterProject.textOverlays.size}, audioTracks=${afterProject.audioTracks.size}"
        } else ""
        if (issues.isEmpty() && autoFixedCount == 0) {
            KrypticDiagnostics.log("ai_qc", "verify_summary", "status=pass, autoFixed=0$metricsSuffix")
            return
        }
        val status = when {
            crit > 0 -> "critical"
            warn > 0 -> "warning"
            else -> "pass"
        }
        val summary = "status=$status, critical=$crit, warning=$warn, autoFixed=$autoFixedCount$metricsSuffix"
        if (crit > 0) {
            KrypticDiagnostics.logError("ai_qc", "verify_summary", message = summary)
        } else {
            KrypticDiagnostics.log("ai_qc", "verify_summary", summary)
        }
        issues.take(12).forEach { iss ->
            KrypticDiagnostics.log(
                category = "ai_qc",
                action = "issue_${iss.code.lowercase(Locale.US)}",
                details = "sev=${iss.severity.name}, id=${iss.entityId ?: "-"}, autoFix=${iss.autoFixable}, msg=${iss.message.take(120)}"
            )
        }
    }

    /**
     * Parses an explicit requested final duration from a user prompt (e.g., "30sec", "30s",
     * "30-second", "1 min", "1.5 minutes", "1m 30s", "0:30"). Returns null if no valid duration
     * request is found.
     */
    fun parseRequestedDurationSec(userPrompt: String): Double? {
        if (userPrompt.isBlank()) return null
        val lower = userPrompt.lowercase(Locale.US)

        // Combined minutes + seconds, e.g. "1m 30s", "1 min 15 sec", "2m10s"
        val minSecRegex = Regex("""\b(\d{1,2})\s*(?:m|min|mins|minute|minutes)\s*(\d{1,2})\s*(?:s|sec|secs|second|seconds)\b""")
        minSecRegex.find(lower)?.let { m ->
            val mins = m.groupValues[1].toDoubleOrNull() ?: 0.0
            val secs = m.groupValues[2].toDoubleOrNull() ?: 0.0
            val total = mins * 60.0 + secs
            if (total > 1.0 && total <= 3600.0 && secs < 60.0) return total
        }

        // mm:ss format, e.g. "0:30", "1:05" (avoid matching aspect ratios like 9:16 or 16:9)
        val colonRegex = Regex("""(?<!\d)(\d{1,2}):([0-5]\d)(?!\d)""")
        for (m in colonRegex.findAll(lower)) {
            val mins = m.groupValues[1].toIntOrNull() ?: continue
            val secs = m.groupValues[2].toIntOrNull() ?: continue
            val raw = m.value
            if (raw == "9:16" || raw == "16:9" || raw == "4:5" || raw == "4:3" || raw == "1:1" || raw == "16:10") continue
            val total = mins * 60.0 + secs
            if (total > 1.0 && total <= 3600.0) return total
        }

        // Decimal or integer minutes, e.g. "1.5 min", "2 minutes", "1-minute"
        val minOnlyRegex = Regex("""\b(\d{1,2}(?:\.\d{1,2})?)\s*[-\s]?\s*(?:min|mins|minute|minutes)\b""")
        minOnlyRegex.find(lower)?.let { m ->
            val total = (m.groupValues[1].toDoubleOrNull() ?: return@let) * 60.0
            if (total > 1.0 && total <= 3600.0) return total
        }

        // Decimal or integer seconds, e.g. "30s", "30 sec", "30sec", "30-second", "45 seconds"
        val secOnlyRegex = Regex("""\b(\d{1,4}(?:\.\d{1,2})?)\s*[-\s]?\s*(?:s|sec|secs|second|seconds)\b""")
        secOnlyRegex.find(lower)?.let { m ->
            val total = m.groupValues[1].toDoubleOrNull() ?: return@let
            if (total > 1.0 && total <= 3600.0) return total
        }

        return null
    }

    private fun fmt2(v: Double): String = String.format(Locale.US, "%.2f", v)
}

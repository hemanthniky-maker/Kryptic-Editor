package com.example.data

import com.example.model.AiCaptionPlan
import com.example.model.AiEditOperation
import com.example.model.AiEditPlan
import com.example.model.AiMediaClipDigest
import com.example.model.AiToolExecutionResult
import com.example.model.AnimatableProperty
import com.example.model.AspectRatioPreset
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
import com.example.model.SafeZonePreset
import com.example.model.TextAnimationStyle
import com.example.util.SubtitleHighlightUtil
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
                    val faces = if (digest.faceCount > 0) " faces=${digest.faceCount}" else ""
                    val snip = digest.transcriptSnippet.takeIf { it.isNotBlank() }?.let { " \"\"\"${it.take(80)}\"\"\"" }.orEmpty()
                    "[$role$rms$firstSp$faces$snip]"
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
        }
    }.trim()

    fun shouldUsePatchMode(
        plan: AiEditPlan,
        baseProject: EditorProject,
        analysisEditedFlag: Boolean
    ): Boolean {
        val mode = plan.mode.trim().lowercase(Locale.US)
        if (mode == "patch" && plan.operations.isNotEmpty()) return true
        if (mode == "rebuild") return false
        if (plan.operations.isNotEmpty() && plan.clips.isEmpty()) return true
        if (analysisEditedFlag && plan.operations.isNotEmpty()) return true
        if (baseProject.clips.size > 1 && plan.operations.isNotEmpty() && plan.clips.isEmpty()) return true
        return false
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
        freezeFrameDir: java.io.File? = null
    ): AiToolExecutionResult {
        var project = baseProject.ensureTracksAndClamp()
        val validation = AiPlanValidator.validate(project, operations, safeZonePreset)
        var applied = 0
        var skipped = validation.issues.count { it.wasSkipped }
        val notes = mutableListOf<String>()
        var fallbackSubsInserted = false
        val digestByClipId = clipDigests.associateBy { it.clipId }
        fun isTrackLocked(trackId: String): Boolean = project.tracks.any { it.id == trackId && it.locked }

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

        for (op in validation.validOps) {
            val kind = op.op.trim().lowercase(Locale.US)
            when (kind) {
                "set_aspect_ratio" -> {
                    val preset = parseAspectRatioPreset(op.aspectRatio)
                    if (preset != null) {
                        project = project.copy(aspectRatio = preset)
                        applied++
                        notes += "aspect ${preset.label}"
                    }
                }
                "split_clip" -> {
                    val target = resolveTargetClip(project, op.clipId, op.clipIndex)
                    val atMs = ((op.atTimelineSec ?: op.startSec) ?: -1.0) * 1000.0
                    val splitMs = atMs.roundToLong()
                    if (target != null && !target.isImage &&
                        splitMs > target.timelineStartMs + 250L &&
                        splitMs < target.timelineEndMs - 250L
                    ) {
                        val elapsedTimelineMs = splitMs - target.timelineStartMs
                        val splitSourceMs = (target.trimStartMs + (elapsedTimelineMs * target.speed).roundToLong())
                            .coerceIn(target.trimStartMs + 250L, target.trimEndMs - 250L)
                        val leftLink = if (target.hasAudio) UUID.randomUUID().toString() else null
                        val rightLink = if (target.hasAudio) UUID.randomUUID().toString() else null
                        val leftClip = target.copy(
                            trimEndMs = splitSourceMs,
                            fadeOutMs = 0L,
                            linkGroupId = leftLink
                        )
                        val rightClip = target.copy(
                            id = UUID.randomUUID().toString(),
                            timelineStartMs = leftClip.timelineEndMs,
                            trimStartMs = splitSourceMs,
                            fadeInMs = 0L,
                            transitionInType = EditorTransitionType.NONE,
                            linkGroupId = rightLink
                        )
                        val newClips = project.clips.flatMap { c ->
                            if (c.id == target.id) listOf(leftClip, rightClip) else listOf(c)
                        }
                        val linkedAud = target.linkGroupId?.let { lid ->
                            project.audioTracks.firstOrNull { it.linkGroupId == lid }
                        }
                        val newAudios = if (linkedAud != null) {
                            val leftAud = linkedAud.copy(
                                trimEndMs = splitSourceMs,
                                fadeOutMs = 80L,
                                linkGroupId = leftLink
                            )
                            val rightAud = linkedAud.copy(
                                id = UUID.randomUUID().toString(),
                                startOffsetMs = leftClip.timelineEndMs,
                                trimStartMs = splitSourceMs,
                                fadeInMs = 80L,
                                linkGroupId = rightLink
                            )
                            project.audioTracks.flatMap { a ->
                                if (a.id == linkedAud.id) listOf(leftAud, rightAud) else listOf(a)
                            }
                        } else {
                            project.audioTracks
                        }
                        project = project.copy(clips = newClips, audioTracks = newAudios)
                        applied++
                        notes += "split clip"
                    }
                }
                "trim_clip" -> {
                    val target = resolveTargetClip(project, op.clipId, op.clipIndex)
                    if (target != null && !target.isImage) {
                        val newStart = op.trimStartSec?.let {
                            (it * 1000.0).roundToLong().coerceIn(0L, target.sourceDurationMs - 250L)
                        } ?: target.trimStartMs
                        val newEnd = op.trimEndSec?.let {
                            (it * 1000.0).roundToLong().coerceIn(newStart + 250L, target.sourceDurationMs)
                        } ?: target.trimEndMs.coerceAtLeast(newStart + 250L)
                        val deltaEffMs = (((newEnd - newStart) / target.speed).roundToLong()) - target.effectiveDurationMs
                        val newClips = project.clips.map { c ->
                            when {
                                c.id == target.id -> c.copy(trimStartMs = newStart, trimEndMs = newEnd)
                                c.trackId == target.trackId && c.timelineStartMs > target.timelineStartMs ->
                                    c.copy(timelineStartMs = (c.timelineStartMs + deltaEffMs).coerceAtLeast(0L))
                                else -> c
                            }
                        }
                        val linkedId = target.linkGroupId
                        val newAudios = if (linkedId != null) {
                            project.audioTracks.map { a ->
                                if (a.linkGroupId == linkedId) a.copy(trimStartMs = newStart, trimEndMs = newEnd) else a
                            }
                        } else project.audioTracks
                        project = project.copy(clips = newClips, audioTracks = newAudios)
                        applied++
                    }
                }
                "delete_clip" -> {
                    val target = resolveTargetClip(project, op.clipId, op.clipIndex)
                    if (target != null && !isTrackLocked(target.trackId) && project.clips.size > 1) {
                        val remaining = project.clips.filterNot { it.id == target.id }
                        val newAudios = if (target.linkGroupId != null) {
                            project.audioTracks.filterNot {
                                it.linkGroupId == target.linkGroupId && !isTrackLocked(it.trackId)
                            }
                        } else project.audioTracks
                        project = packVideoTrack(project.copy(clips = remaining, audioTracks = newAudios), target.trackId)
                        applied++
                        notes += "deleted clip"
                    }
                }
                "reorder_clip" -> {
                    val target = resolveTargetClip(project, op.clipId, op.clipIndex)
                    val toIdx = op.toIndex
                    if (target != null && toIdx != null) {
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
                    val targets = resolveTargetClipsOrAll(project, op.clipId, op.clipIndex)
                        .filter { !isTrackLocked(it.trackId) && !it.isImage }
                    val spd = op.speed?.toFloat()?.coerceIn(0.25f, 4.0f)
                    if (targets.isNotEmpty() && spd != null) {
                        val targetIds = targets.map { it.id }.toSet()
                        val linkIds = targets.mapNotNull { it.linkGroupId }.toSet()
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
                                a.copy(speed = spd)
                            } else a
                        }
                        var nextProj = project.copy(clips = updatedClips, audioTracks = updatedAudios)
                        targets.map { it.trackId }.distinct().forEach { tid ->
                            nextProj = packVideoTrack(nextProj, tid)
                        }
                        project = nextProj
                        applied++
                    }
                }
                "set_transform" -> {
                    val targets = resolveTargetClipsOrAll(project, op.clipId, op.clipIndex)
                        .filter { !isTrackLocked(it.trackId) }
                    if (targets.isNotEmpty()) {
                        val targetIds = targets.map { it.id }.toSet()
                        val stageRatio = project.aspectRatio.ratio ?: 9f / 16f
                        val stageW = stageRatio * 1080f
                        val stageH = 1080f
                        project = project.copy(
                            clips = project.clips.map { c ->
                                if (c.id !in targetIds) return@map c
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
                        val clamped = prop.clamp(valFloat)
                        if (!op.textId.isNullOrBlank() || op.textIndex != null) {
                            val targetText = resolveTargetText(project, op.textId, op.textIndex)
                            if (targetText != null && !isTrackLocked(targetText.trackId)) {
                                val maxSec = (targetText.durationMs / 1000.0).coerceAtLeast(0.25)
                                val kf = Keyframe(timeOffsetSec = tOff.coerceIn(0.0, maxSec), value = clamped, easing = easing)
                                val nextMap = targetText.keyframes.toMutableMap()
                                val existing = (nextMap[prop] ?: emptyList()).filterNot { abs(it.timeOffsetSec - kf.timeOffsetSec) < 0.05 }
                                nextMap[prop] = (existing + kf).sortedBy { it.timeOffsetSec }
                                project = project.copy(
                                    textOverlays = project.textOverlays.map { if (it.id == targetText.id) it.copy(keyframes = nextMap) else it }
                                )
                                applied++
                            }
                        } else {
                            val targetClip = resolveTargetClip(project, op.clipId, op.clipIndex)
                            if (targetClip != null && !isTrackLocked(targetClip.trackId)) {
                                val maxSec = (targetClip.effectiveDurationMs / 1000.0).coerceAtLeast(0.25)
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
                    val targets = resolveTargetClipsOrAll(project, op.clipId, op.clipIndex)
                        .filter { !isTrackLocked(it.trackId) }
                    if (preset.isNotEmpty() && targets.isNotEmpty()) {
                        val targetIds = targets.map { it.id }.toSet()
                        val stageRatio = project.aspectRatio.ratio ?: 9f / 16f
                        val stageW = stageRatio * 1080f
                        val stageH = 1080f
                        project = project.copy(
                            clips = project.clips.map { c ->
                                if (c.id !in targetIds) return@map c
                                val effSec = (c.effectiveDurationMs / 1000.0).coerceAtLeast(0.25)
                                val bounds = c.computeCoverAndPanBounds(stageW, stageH, c.scale)
                                val kfMap = c.keyframes.mapValues { it.value.toMutableList() }.toMutableMap()
                                // Motion preset replaces scale/shake tracks cleanly
                                kfMap.remove(AnimatableProperty.SCALE)
                                AiTimelineBuilder.applyMotionPresetKeyframes(
                                    preset = preset,
                                    shakeIntensity = op.shakeIntensity ?: 0.55,
                                    effDurSec = effSec,
                                    baseScale = c.scale,
                                    baseOffsetX = c.offsetXFraction,
                                    maxPanX = bounds.maxOffsetX.coerceAtLeast(0.08f),
                                    maxPanY = bounds.maxOffsetY.coerceAtLeast(0.08f),
                                    kfMap = kfMap
                                )
                                c.copy(keyframes = kfMap.mapValues { (_, list) -> list.sortedBy { it.timeOffsetSec } })
                            }
                        )
                        applied++
                    }
                }
                "set_transition" -> {
                    val targets = resolveTargetClipsOrAll(project, op.clipId, op.clipIndex)
                        .filter { !isTrackLocked(it.trackId) }
                    val trans = AiTimelineBuilder.mapTransitionType(op.transitionIn.orEmpty())
                    val durMs = ((op.transitionDurationSec ?: 0.45) * 1000.0).roundToLong().coerceIn(200L, 1200L)
                    if (targets.isNotEmpty()) {
                        val targetIds = targets.map { it.id }.toSet()
                        project = project.copy(
                            clips = project.clips.map { c ->
                                if (c.id in targetIds) {
                                    c.copy(transitionInType = trans, transitionInDurationMs = durMs)
                                } else c
                            }
                        )
                        applied++
                    }
                }
                "set_fades" -> {
                    val targets = resolveTargetClipsOrAll(project, op.clipId, op.clipIndex)
                        .filter { !isTrackLocked(it.trackId) }
                    if (targets.isNotEmpty()) {
                        val targetIds = targets.map { it.id }.toSet()
                        val linkIds = targets.mapNotNull { it.linkGroupId }.toSet()
                        val reqFadeIn = op.fadeInSec?.let { (it.coerceIn(0.0, 2.0) * 1000.0).roundToLong() }
                        val reqFadeOut = op.fadeOutSec?.let { (it.coerceIn(0.0, 2.0) * 1000.0).roundToLong() }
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
                "set_color" -> {
                    val targets = resolveTargetClipsOrAll(project, op.clipId, op.clipIndex)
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
                "add_text" -> {
                    val txt = op.text?.trim().orEmpty()
                    if (txt.isNotEmpty()) {
                        val isLowerThird = op.lowerThirdPreset == true
                        val totalMs = project.totalDurationMs.coerceAtLeast(1_000L)
                        val startMs = ((op.startSec ?: if (isLowerThird) 0.5 else 0.0) * 1000.0).roundToLong().coerceIn(0L, totalMs - 250L)
                        val defaultEnd = (startMs + if (isLowerThird) 3800L else 3000L) / 1000.0
                        val endMs = ((op.endSec ?: defaultEnd) * 1000.0).roundToLong()
                            .coerceIn(startMs + 250L, totalMs)
                        val rawX = (op.normalizedX ?: if (isLowerThird) 0.28 else 0.5).toFloat()
                        val rawY = (op.normalizedY ?: if (isLowerThird) 0.68 else 0.24).toFloat()
                        val (safeX, safeY) = clampNormalizedInsideSafeZone(rawX, rawY, safeZonePreset)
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
                        val textTrackId = workingTracks.firstOrNull {
                            it.type == EditorTrackType.TEXT && it.id != EditorTextOverlay.DEFAULT_SUBTITLE_TRACK_ID
                        }?.id ?: EditorTextOverlay.DEFAULT_TEXT_TRACK_ID.also { id ->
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
                        project = project.copy(
                            tracks = workingTracks,
                            textOverlays = (project.textOverlays + ov).sortedBy { it.startMs }
                        )
                        applied++
                        notes += if (isLowerThird) "added lower-third" else "added text"
                    }
                }
                "update_text" -> {
                    val target = resolveTargetText(project, op.textId, op.textIndex)
                    if (target != null) {
                        val totalMs = project.totalDurationMs.coerceAtLeast(1_000L)
                        val newStart = op.startSec?.let { (it * 1000.0).roundToLong().coerceIn(0L, totalMs - 250L) } ?: target.startMs
                        val newEnd = op.endSec?.let { (it * 1000.0).roundToLong().coerceIn(newStart + 250L, totalMs) } ?: target.endMs.coerceAtLeast(newStart + 250L)
                        val rawX = op.normalizedX?.toFloat() ?: target.normalizedX
                        val rawY = op.normalizedY?.toFloat() ?: target.normalizedY
                        val (safeX, safeY) = clampNormalizedInsideSafeZone(rawX, rawY, safeZonePreset)
                        val nextFont = op.fontKey?.let { AiTimelineBuilder.mapCaptionFont(it) } ?: target.fontKey
                        val nextColor = parseColorHex(op.colorHex) ?: target.colorHex
                        val nextPill = parseColorHex(op.pillColorHex) ?: target.pillColorHex
                        val nextAnim = op.animationStyle?.let { TextAnimationStyle.fromId(it) } ?: target.animationStyle
                        val nextText = op.text?.trim()?.takeIf { it.isNotEmpty() } ?: target.text
                        val nextHighlights = op.highlightWords?.let {
                            SubtitleHighlightUtil.indicesForHighlightWords(nextText, it)
                        } ?: target.highlightedWordIndices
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
                                    highlightedWordIndices = nextHighlights
                                )
                            }
                        )
                        applied++
                    }
                }
                "delete_text" -> {
                    val target = resolveTargetText(project, op.textId, op.textIndex)
                    if (target != null) {
                        project = project.copy(
                            textOverlays = project.textOverlays.filterNot { it.id == target.id }
                        )
                        applied++
                    }
                }
                "style_subtitles" -> {
                    materializeFallbackSubtitlesIfNeeded()
                    val subs = project.textOverlays.filter { it.isSubtitle }
                    if (subs.isNotEmpty()) {
                        val nextFont = op.fontKey?.let { AiTimelineBuilder.mapCaptionFont(it) }
                        val nextColor = parseColorHex(op.colorHex)
                        val nextPillColor = parseColorHex(op.pillColorHex)
                        val nextAnim = op.animationStyle?.let { TextAnimationStyle.fromId(it) }
                        val hasMultiSpeakers = subs.map { it.speakerId.coerceIn(1, 6) }.distinct().size > 1
                        project = project.copy(
                            textOverlays = project.textOverlays.map { ov ->
                                if (!ov.isSubtitle || isTrackLocked(ov.trackId)) return@map ov
                                val rawX = op.normalizedX?.toFloat() ?: ov.normalizedX
                                val rawY = op.normalizedY?.toFloat() ?: ov.normalizedY
                                val (safeX, safeY) = clampNormalizedInsideSafeZone(rawX, rawY, safeZonePreset)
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
                    val target = op.textId?.let { id -> subs.firstOrNull { it.id == id } }
                        ?: op.cueIndex?.let { idx -> subs.getOrNull(idx) }
                    if (target != null && !isTrackLocked(target.trackId)) {
                        val nextText = op.text?.trim()?.takeIf { it.isNotEmpty() } ?: target.text
                        val nextSpk = op.speakerId?.coerceIn(1, 6) ?: target.speakerId
                        val nextColor = if (op.speakerId != null) SrtParser.speakerColorFor(nextSpk) else target.colorHex
                        val nextHighlights = op.highlightWords?.let {
                            SubtitleHighlightUtil.indicesForHighlightWords(nextText, it)
                        } ?: target.highlightedWordIndices
                        val totalMs = project.totalDurationMs.coerceAtLeast(1_000L)
                        val newStart = op.startSec?.let { (it * 1000.0).roundToLong().coerceIn(0L, totalMs - 150L) } ?: target.startMs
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
                    val targetAudio = op.audioId?.let { id -> project.audioTracks.firstOrNull { it.id == id } }
                        ?: op.clipId?.let { cid ->
                            val link = project.clips.firstOrNull { it.id == cid }?.linkGroupId
                            if (link != null) project.audioTracks.firstOrNull { it.linkGroupId == link } else null
                        }
                    val targetIds = (targetAudio?.let { setOf(it.id) }
                        ?: project.audioTracks.map { it.id }.toSet())
                        .filterTo(mutableSetOf()) { aid ->
                            project.audioTracks.firstOrNull { it.id == aid }?.let { !isTrackLocked(it.trackId) } == true
                        }
                    val newVol = op.volume?.toFloat()?.coerceIn(0f, 2f)
                    val newFadeIn = op.fadeInSec?.let { (it.coerceIn(0.0, 3.0) * 1000.0).roundToLong() }
                    val newFadeOut = op.fadeOutSec?.let { (it.coerceIn(0.0, 3.0) * 1000.0).roundToLong() }
                    if (targetIds.isNotEmpty()) {
                        project = project.copy(
                            audioTracks = project.audioTracks.map { a ->
                                if (a.id !in targetIds) a else a.copy(
                                    volume = newVol ?: a.volume,
                                    muted = op.muted ?: a.muted,
                                    fadeInMs = newFadeIn ?: a.fadeInMs,
                                    fadeOutMs = newFadeOut ?: a.fadeOutMs,
                                    duckUnderSpeech = op.duckUnderSpeech ?: a.duckUnderSpeech
                                )
                            },
                            clips = project.clips.map { c ->
                                val linked = c.linkGroupId != null && project.audioTracks.any { it.id in targetIds && it.linkGroupId == c.linkGroupId }
                                if (!linked) c else c.copy(
                                    volume = newVol ?: c.volume,
                                    muted = op.muted ?: c.muted
                                )
                            }
                        )
                        applied++
                    } else if (op.audioId == null) {
                        val audioClips = resolveTargetClipsOrAll(project, op.clipId, op.clipIndex).filter { it.hasAudio }
                        if (audioClips.isNotEmpty()) {
                            val clipIds = audioClips.map { it.id }.toSet()
                            project = project.copy(
                                clips = project.clips.map { c ->
                                    if (c.id !in clipIds) c else {
                                        val resolvedVol = if (op.normalizeAudio == true) {
                                            computeNormalizedGain(digestByClipId[c.id]?.rmsDbfs, op.targetDbfs ?: -16.0)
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
                            if (op.normalizeAudio == true) notes += "normalized audio"
                        }
                    }
                }
                "normalize_audio" -> {
                    val targetDb = (op.targetDbfs ?: -16.0).coerceIn(-30.0, -6.0)
                    val targets = resolveTargetClipsOrAll(project, op.clipId, op.clipIndex)
                        .filter { !isTrackLocked(it.trackId) && it.hasAudio && !it.muted }
                    if (targets.isNotEmpty()) {
                        val targetIds = targets.map { it.id }.toSet()
                        project = project.copy(
                            clips = project.clips.map { c ->
                                if (c.id !in targetIds) c else {
                                    val gain = computeNormalizedGain(digestByClipId[c.id]?.rmsDbfs, targetDb)
                                    c.copy(volume = gain)
                                }
                            }
                        )
                        applied++
                        notes += "normalized audio"
                    }
                }
                "place_broll", "move_to_track" -> {
                    val target = resolveTargetClip(project, op.clipId, op.clipIndex)
                    if (target != null) {
                        val requestedTrackName = op.targetTrack?.trim()?.uppercase(Locale.US)
                            ?: if (kind == "place_broll") "V2" else "V2"
                        val (nextTracks, destTrackId) = ensureVideoTrackByName(project.tracks, requestedTrackName)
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
                        val movedClip = target.copy(
                            trackId = destTrackId,
                            timelineStartMs = startMs,
                            muted = nextMuted,
                            fadeInMs = fadeMs,
                            fadeOutMs = if (kind == "place_broll") fadeMs else target.fadeOutMs
                        )
                        project = project.copy(
                            tracks = nextTracks,
                            clips = project.clips.map { if (it.id == target.id) movedClip else it }
                        )
                        if (kind == "place_broll" && oldTrackId != destTrackId) {
                            project = packVideoTrack(project, oldTrackId)
                        }
                        applied++
                        notes += if (kind == "place_broll") "placed B-roll on $requestedTrackName" else "moved clip to $requestedTrackName"
                    }
                }
                "duplicate_clip" -> {
                    val target = resolveTargetClip(project, op.clipId, op.clipIndex)
                    if (target != null) {
                        val insertStartMs = op.timelineStartSec?.let { (it * 1000.0).roundToLong().coerceAtLeast(0L) }
                            ?: target.timelineEndMs
                        val dup = target.copy(
                            id = UUID.randomUUID().toString(),
                            timelineStartMs = insertStartMs,
                            linkGroupId = null
                        )
                        project = project.copy(clips = project.clips + dup)
                        if (op.timelineStartSec == null) {
                            project = packVideoTrack(project, target.trackId)
                        }
                        applied++
                        notes += "duplicated clip"
                    }
                }
                "close_gaps" -> {
                    val req = op.targetTrack?.trim()
                    val trackIds = if (req.isNullOrBlank() || req.equals("all", true)) {
                        project.clips.map { it.trackId }.distinct()
                    } else {
                        project.tracks.filter {
                            it.type == EditorTrackType.VIDEO && (it.id == req || it.name.equals(req, true))
                        }.map { it.id }.ifEmpty { listOf(EditorClip.DEFAULT_VIDEO_TRACK_ID) }
                    }.filterNot { isTrackLocked(it) }
                    trackIds.forEach { tid -> project = packVideoTrack(project, tid) }
                    if (trackIds.isNotEmpty()) {
                        applied++
                        notes += "closed gaps"
                    }
                }
                "reverse_clip" -> {
                    val target = resolveTargetClip(project, op.clipId, op.clipIndex)
                    if (target != null && !isTrackLocked(target.trackId) && !target.isImage) {
                        val nextRev = op.reverse ?: !target.isReversed
                        if (nextRev != target.isReversed) {
                            val durSec = (target.effectiveDurationMs / 1000.0).coerceAtLeast(0.25)
                            val reversedKfs = target.keyframes.mapValues { (_, list) ->
                                list.map { kf ->
                                    kf.copy(timeOffsetSec = (durSec - kf.timeOffsetSec).coerceIn(0.0, durSec))
                                }.sortedBy { it.timeOffsetSec }
                            }
                            project = project.copy(
                                clips = project.clips.map {
                                    if (it.id == target.id) it.copy(isReversed = nextRev, keyframes = reversedKfs) else it
                                }
                            )
                            applied++
                            notes += if (nextRev) "reversed clip" else "un-reversed clip"
                        }
                    }
                }
                "detach_audio" -> {
                    val target = resolveTargetClip(project, op.clipId, op.clipIndex)
                    if (target != null && target.hasAudio && !target.isImage) {
                        val linkId = target.linkGroupId ?: UUID.randomUUID().toString()
                        val alreadyDetached = project.audioTracks.any { it.linkGroupId == linkId }
                        if (!alreadyDetached) {
                            val audTrackId = project.tracks.firstOrNull { it.type == EditorTrackType.AUDIO }?.id
                                ?: EditorAudioTrack.DEFAULT_AUDIO_TRACK_ID
                            val detached = EditorAudioTrack(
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
                                    if (it.id == target.id) it.copy(muted = true, linkGroupId = linkId) else it
                                },
                                audioTracks = project.audioTracks + detached
                            )
                            applied++
                            notes += "detached audio"
                        }
                    }
                }
                "place_audio_sfx" -> {
                    val targetAud = op.audioId?.let { id -> project.audioTracks.firstOrNull { it.id == id } }
                        ?: project.audioTracks.lastOrNull()
                    if (targetAud != null) {
                        val trackName = op.targetTrack?.trim()?.uppercase(Locale.US) ?: "A2"
                        val (nextTracks, destTrackId) = ensureAudioTrackByName(project.tracks, trackName)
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
                        applied++
                        notes += "placed SFX on $trackName"
                    }
                }
                "freeze_frame" -> {
                    val target = resolveTargetClip(project, op.clipId, op.clipIndex)
                    if (target != null && !isTrackLocked(target.trackId) && !target.isImage) {
                        val holdMs = ((op.durationSec ?: 2.0).coerceIn(0.5, 10.0) * 1000.0).roundToLong()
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
                                sourceUriString = android.net.Uri.fromFile(java.io.File(stillPath)).toString(),
                                cachePath = stillPath,
                                isImage = true,
                                hasAudio = false,
                                muted = true,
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
                            val nextClips = if (canSplit) {
                                val leftPart = target.copy(trimEndMs = srcFrameMs, fadeOutMs = 0L, linkGroupId = null)
                                val rightPart = target.copy(
                                    id = UUID.randomUUID().toString(),
                                    timelineStartMs = leftPart.timelineEndMs + holdMs,
                                    trimStartMs = srcFrameMs,
                                    fadeInMs = 0L,
                                    transitionInType = EditorTransitionType.NONE,
                                    linkGroupId = null
                                )
                                project.clips.flatMap { c ->
                                    if (c.id == target.id) listOf(leftPart, freezeClip.copy(timelineStartMs = leftPart.timelineEndMs), rightPart)
                                    else listOf(c)
                                }
                            } else {
                                project.clips + freezeClip
                            }
                            project = packVideoTrack(project.copy(clips = nextClips), target.trackId)
                            applied++
                            notes += "added freeze frame"
                        } else {
                            skipped++
                            notes += "skipped freeze frame (unable to extract still frame)"
                        }
                    }
                }
                "apply_face_pan" -> {
                    val target = resolveTargetClip(project, op.clipId, op.clipIndex)
                    val clipFaces = target?.let { t ->
                        digestByClipId[t.id]?.faceSamples?.takeIf { it.isNotEmpty() } ?: faceSamples
                    }.orEmpty()
                    if (target != null && !isTrackLocked(target.trackId) && clipFaces.isNotEmpty()) {
                        val stageRatio = project.aspectRatio.ratio ?: (9f / 16f)
                        val stageW = stageRatio * 1080f
                        val stageH = 1080f
                        val zoomScale = target.scale.coerceAtLeast(1.12f)
                        val bounds = target.copy(fillAspectFrame = true, scale = zoomScale)
                            .computeCoverAndPanBounds(stageW, stageH, zoomScale)
                        val maxPanX = bounds.maxOffsetX.coerceAtLeast(0f)
                        val maxPanY = bounds.maxOffsetY.coerceAtLeast(0f)
                        val startSrcSec = target.trimStartMs / 1000.0
                        val endSrcSec = target.trimEndMs / 1000.0
                        val inClipSamples = clipFaces.filter { it.timeSec in startSrcSec..endSrcSec }
                        val chosen = if (inClipSamples.isNotEmpty()) inClipSamples else clipFaces.take(6)
                        val step = (chosen.size / 6).coerceAtLeast(1)
                        val selectedSamples = chosen.filterIndexed { i, _ -> i % step == 0 || i == chosen.lastIndex }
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
                            val nextMap = target.keyframes.toMutableMap()
                            nextMap[AnimatableProperty.POSITION_X] = kfsX.sortedBy { it.timeOffsetSec }
                            if (kfsY.isNotEmpty()) {
                                nextMap[AnimatableProperty.POSITION_Y] = kfsY.sortedBy { it.timeOffsetSec }
                            }
                            project = project.copy(
                                clips = project.clips.map {
                                    if (it.id == target.id) it.copy(scale = zoomScale, fillAspectFrame = true, keyframes = nextMap) else it
                                }
                            )
                            applied++
                            notes += "added face-pan keyframes"
                        }
                    }
                }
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

        project = project.copy(updatedAtMs = System.currentTimeMillis()).ensureTracksAndClamp()
        return AiToolExecutionResult(
            project = project,
            appliedCount = applied,
            skippedCount = skipped,
            summaryNotes = notes.distinct(),
            validationIssues = validation.issues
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
                android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC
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

    internal fun computeNormalizedGain(measuredRmsDbfs: Double?, targetDbfs: Double = -16.0): Float {
        if (measuredRmsDbfs == null || !measuredRmsDbfs.isFinite() || measuredRmsDbfs <= -60.0) {
            return 1.0f
        }
        val deltaDb = (targetDbfs - measuredRmsDbfs).coerceIn(-9.0, 6.0)
        val linear = 10.0.pow(deltaDb / 20.0)
        return linear.toFloat().coerceIn(0.35f, 2.0f)
    }

    private fun ensureVideoTrackByName(tracks: List<EditorTrack>, name: String): Pair<List<EditorTrack>, String> {
        val existing = tracks.firstOrNull { it.type == EditorTrackType.VIDEO && it.name.equals(name, ignoreCase = true) }
        if (existing != null) return tracks to existing.id
        val nextOrder = (tracks.filter { it.type == EditorTrackType.VIDEO }.maxOfOrNull { it.orderIndex } ?: 0) + 1
        val newId = "track_v_${name.lowercase(Locale.US)}_${UUID.randomUUID().toString().take(4)}"
        val created = EditorTrack(id = newId, type = EditorTrackType.VIDEO, name = name, orderIndex = nextOrder)
        return (tracks + created) to newId
    }

    private fun ensureAudioTrackByName(tracks: List<EditorTrack>, name: String): Pair<List<EditorTrack>, String> {
        val existing = tracks.firstOrNull { it.type == EditorTrackType.AUDIO && it.name.equals(name, ignoreCase = true) }
        if (existing != null) return tracks to existing.id
        val nextOrder = (tracks.filter { it.type == EditorTrackType.AUDIO }.maxOfOrNull { it.orderIndex } ?: 0) + 1
        val newId = "track_a_${name.lowercase(Locale.US)}_${UUID.randomUUID().toString().take(4)}"
        val created = EditorTrack(id = newId, type = EditorTrackType.AUDIO, name = name, orderIndex = nextOrder)
        return (tracks + created) to newId
    }

    internal fun clampNormalizedInsideSafeZone(
        x: Float,
        y: Float,
        safeZonePreset: SafeZonePreset
    ): Pair<Float, Float> {
        if (safeZonePreset == SafeZonePreset.OFF) {
            return x.coerceIn(0.08f, 0.92f) to y.coerceIn(0.08f, 0.92f)
        }
        // Safe zone box keeps overlays clear of top bar (<=0.14), right social rail (>=0.80), and bottom description bar (>=0.74)
        return x.coerceIn(0.10f, 0.78f) to y.coerceIn(0.16f, 0.72f)
    }

    private fun resolveTargetClip(project: EditorProject, clipId: String?, clipIndex: Int?): EditorClip? {
        val sorted = project.clips.sortedBy { it.timelineStartMs }
        if (!clipId.isNullOrBlank()) {
            sorted.firstOrNull { it.id == clipId }?.let { return it }
        }
        if (clipIndex != null && clipIndex in sorted.indices) {
            return sorted[clipIndex]
        }
        return sorted.firstOrNull()
    }

    private fun resolveTargetClipsOrAll(project: EditorProject, clipId: String?, clipIndex: Int?): List<EditorClip> {
        val sorted = project.clips.sortedBy { it.timelineStartMs }
        if (!clipId.isNullOrBlank()) {
            if (clipId.equals("all", ignoreCase = true)) return sorted
            return listOfNotNull(sorted.firstOrNull { it.id == clipId })
        }
        if (clipIndex != null) {
            return listOfNotNull(sorted.getOrNull(clipIndex))
        }
        return sorted
    }

    private fun resolveTargetText(project: EditorProject, textId: String?, textIndex: Int?): EditorTextOverlay? {
        val nonSubs = project.textOverlays.filter { !it.isSubtitle }.sortedBy { it.startMs }
        if (!textId.isNullOrBlank()) {
            project.textOverlays.firstOrNull { it.id == textId }?.let { return it }
        }
        if (textIndex != null && textIndex in nonSubs.indices) {
            return nonSubs[textIndex]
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

    private fun parseAspectRatioPreset(raw: String?): AspectRatioPreset? = when (raw?.trim()?.lowercase(Locale.US)) {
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

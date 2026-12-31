package com.example.data

import com.example.model.AiCaptionPlan
import com.example.model.AiEditOperation
import com.example.model.AiEditPlan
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
import com.example.model.HslBandShift
import com.example.model.Keyframe
import com.example.model.SafeZonePreset
import com.example.model.TextAnimationStyle
import com.example.util.SubtitleHighlightUtil
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToLong

object AiToolExecutor {

    fun buildTimelineSnapshotSummary(
        project: EditorProject,
        safeZonePreset: SafeZonePreset = SafeZonePreset.OFF
    ): String = buildString {
        val totalSec = (project.totalDurationMs / 1000.0).coerceAtLeast(0.0)
        appendLine("CURRENT TIMELINE SNAPSHOT:")
        appendLine(
            "Project aspect=${project.aspectRatio.label}, totalDuration=${fmt2(totalSec)}s, activeSafeZone=${safeZonePreset.label}, clips=${project.clips.size}, audioTracks=${project.audioTracks.size}, texts=${project.textOverlays.count { !it.isSubtitle }}, subtitles=${project.textOverlays.count { it.isSubtitle }}"
        )
        if (project.clips.isNotEmpty()) {
            appendLine("CLIPS (index | id | timeline | srcTrim | speed | scale | transition | color):")
            project.clips.sortedBy { it.timelineStartMs }.forEachIndexed { idx, c ->
                val tStart = fmt2(c.timelineStartMs / 1000.0)
                val tEnd = fmt2(c.timelineEndMs / 1000.0)
                val sStart = fmt2(c.trimStartMs / 1000.0)
                val sEnd = fmt2(c.trimEndMs / 1000.0)
                appendLine(
                    "  [$idx] id=${c.id} | ${tStart}-${tEnd}s | src=${sStart}-${sEnd}s | spd=${fmt2(c.speed.toDouble())}x | scale=${fmt2(c.scale.toDouble())} | trans=${c.transitionInType.name.lowercase(Locale.US)} | color=${c.colorGrade.presetName}"
                )
            }
        }
        if (project.audioTracks.isNotEmpty()) {
            appendLine("AUDIO CLIPS (index | id | name | timeline | vol | muted | duck):")
            project.audioTracks.sortedBy { it.startOffsetMs }.forEachIndexed { idx, a ->
                val aStart = fmt2(a.startOffsetMs / 1000.0)
                val aEnd = fmt2(a.timelineEndMs / 1000.0)
                appendLine(
                    "  [$idx] id=${a.id} | ${a.displayName} | ${aStart}-${aEnd}s | vol=${fmt2(a.volume.toDouble())} | muted=${a.muted} | duck=${a.duckUnderSpeech}"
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
        musicDurationMs: Long = 0L
    ): AiToolExecutionResult {
        var project = baseProject.ensureTracksAndClamp()
        var applied = 0
        val notes = mutableListOf<String>()
        var fallbackSubsInserted = false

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

        for (op in operations) {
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
                    if (target != null && project.clips.size > 1) {
                        val remaining = project.clips.filterNot { it.id == target.id }
                        val newAudios = if (target.linkGroupId != null) {
                            project.audioTracks.filterNot { it.linkGroupId == target.linkGroupId }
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
                    val spd = op.speed?.toFloat()?.coerceIn(0.25f, 4.0f)
                    if (targets.isNotEmpty() && spd != null) {
                        val targetIds = targets.map { it.id }.toSet()
                        val linkIds = targets.mapNotNull { it.linkGroupId }.toSet()
                        val updatedClips = project.clips.map { c ->
                            if (c.id in targetIds && !c.isImage) c.copy(speed = spd) else c
                        }
                        val updatedAudios = project.audioTracks.map { a ->
                            if (a.linkGroupId != null && a.linkGroupId in linkIds) a.copy(speed = spd) else a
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
                            if (targetText != null) {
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
                            if (targetClip != null) {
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
                    if (targets.isNotEmpty()) {
                        val targetIds = targets.map { it.id }.toSet()
                        val linkIds = targets.mapNotNull { it.linkGroupId }.toSet()
                        val newFadeIn = op.fadeInSec?.let { (it.coerceIn(0.0, 2.0) * 1000.0).roundToLong() }
                        val newFadeOut = op.fadeOutSec?.let { (it.coerceIn(0.0, 2.0) * 1000.0).roundToLong() }
                        project = project.copy(
                            clips = project.clips.map { c ->
                                if (c.id !in targetIds) c else c.copy(
                                    fadeInMs = newFadeIn ?: c.fadeInMs,
                                    fadeOutMs = newFadeOut ?: c.fadeOutMs
                                )
                            },
                            audioTracks = project.audioTracks.map { a ->
                                if (a.linkGroupId == null || a.linkGroupId !in linkIds) a else a.copy(
                                    fadeInMs = newFadeIn ?: a.fadeInMs,
                                    fadeOutMs = newFadeOut ?: a.fadeOutMs
                                )
                            }
                        )
                        applied++
                    }
                }
                "set_color" -> {
                    val targets = resolveTargetClipsOrAll(project, op.clipId, op.clipIndex)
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
                        val totalMs = project.totalDurationMs.coerceAtLeast(1_000L)
                        val startMs = ((op.startSec ?: 0.0) * 1000.0).roundToLong().coerceIn(0L, totalMs - 250L)
                        val endMs = ((op.endSec ?: ((startMs + 3000L) / 1000.0)) * 1000.0).roundToLong()
                            .coerceIn(startMs + 250L, totalMs)
                        val rawX = (op.normalizedX ?: 0.5).toFloat()
                        val rawY = (op.normalizedY ?: 0.24).toFloat()
                        val (safeX, safeY) = clampNormalizedInsideSafeZone(rawX, rawY, safeZonePreset)
                        val fontKey = AiTimelineBuilder.mapCaptionFont(op.fontKey ?: "montserrat")
                        val anim = TextAnimationStyle.fromId(op.animationStyle)
                        val textColor = parseColorHex(op.colorHex) ?: 0xFFFFFFFFL
                        val pillColor = parseColorHex(op.pillColorHex) ?: 0xFF08080AL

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
                            text = txt.take(140),
                            startMs = startMs,
                            endMs = endMs,
                            normalizedX = safeX,
                            normalizedY = safeY,
                            scale = op.scale?.toFloat()?.coerceIn(0.4f, 3.0f) ?: 1f,
                            rotationDeg = op.rotationDeg?.toFloat()?.coerceIn(-180f, 180f) ?: 0f,
                            fontSizeSp = op.fontSizeSp?.toFloat()?.coerceIn(10f, 64f) ?: 26f,
                            fontKey = fontKey,
                            colorHex = textColor,
                            hasBackgroundPill = op.hasBackgroundPill ?: true,
                            pillColorHex = pillColor,
                            pillOpacity = op.pillOpacity?.toFloat()?.coerceIn(0f, 1f) ?: 0.75f,
                            isSubtitle = false,
                            opacity = op.opacity?.toFloat()?.coerceIn(0f, 1f) ?: 1f,
                            animationStyle = anim
                        )
                        project = project.copy(
                            tracks = workingTracks,
                            textOverlays = (project.textOverlays + ov).sortedBy { it.startMs }
                        )
                        applied++
                        notes += "added text"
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
                                if (!ov.isSubtitle) return@map ov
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
                    if (target != null) {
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
                    val targetIds = targetAudio?.let { setOf(it.id) }
                        ?: project.audioTracks.map { it.id }.toSet()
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
                                    if (c.id !in clipIds) c else c.copy(
                                        volume = newVol ?: c.volume,
                                        muted = op.muted ?: c.muted,
                                        fadeInMs = newFadeIn ?: c.fadeInMs,
                                        fadeOutMs = newFadeOut ?: c.fadeOutMs
                                    )
                                }
                            )
                            applied++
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
        return AiToolExecutionResult(project = project, appliedCount = applied, summaryNotes = notes.distinct())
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

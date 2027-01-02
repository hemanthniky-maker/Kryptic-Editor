package com.example.data

import com.example.model.AiCaptionPlan
import com.example.model.AiClipPlan
import com.example.model.AiEditPlan
import com.example.model.AnimatableProperty
import com.example.model.AspectRatioPreset
import com.example.model.EasingType
import com.example.model.EditorAudioTrack
import com.example.model.EditorClip
import com.example.model.EditorColorGrade
import com.example.model.EditorProject
import com.example.util.SubtitleHighlightUtil
import com.example.model.EditorTextOverlay
import com.example.model.EditorTrack
import com.example.model.EditorTrackType
import com.example.model.EditorTransitionType
import com.example.model.Keyframe
import com.example.model.TextAnimationStyle
import com.example.model.TimeRangeSec
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToLong

object AiTimelineBuilder {

    const val BREATH_PAD_SEC = 0.15
    const val MERGE_GAP_SEC = 0.35
    const val MIN_AUDIO_CUT_FADE_MS = 80L

    val KNOWN_MOTION_PRESETS: Set<String> = setOf(
        "none", "ken_burns", "punch_zoom", "whip_zoom", "impact_shake"
    )

    val KNOWN_COLOR_PRESETS: Set<String> = setOf(
        "none", "original", "warm_vintage", "teal_orange", "bw_contrast",
        "crisp", "noir", "amber", "slate", "vivid", "film"
    )

    fun isKnownMotionPreset(raw: String?): Boolean {
        val cleaned = raw?.trim()?.lowercase(Locale.US).orEmpty()
        return cleaned.isNotEmpty() && cleaned in KNOWN_MOTION_PRESETS
    }

    fun isKnownColorPreset(raw: String?): Boolean {
        val cleaned = raw?.trim()?.lowercase(Locale.US).orEmpty()
        return cleaned.isNotEmpty() && cleaned in KNOWN_COLOR_PRESETS
    }

    /**
     * Applies optional beat snapping, adds 0.15s natural breath padding to cut edges
     * (clamped to [0.0, videoDurationSec]), and merges adjacent cuts within 0.35s
     * to prevent choppy mid-word or micro-pause jump cuts while preserving intentional
     * hook ordering and distinct framing/motion edits.
     */
    fun smoothAndPadCuts(
        clips: List<AiClipPlan>,
        beatTimestampsSec: List<Double>,
        videoDurationSec: Double
    ): List<AiClipPlan> {
        val safeDur = videoDurationSec.coerceAtLeast(0.5)
        val raw = if (beatTimestampsSec.isNotEmpty() && safeDur > 0.5) {
            AiFfmpegMapper.snapClipsToBeats(clips, beatTimestampsSec, safeDur)
        } else {
            clips
        }.ifEmpty {
            listOf(AiClipPlan(0.0, safeDur, 0.5, 1.0))
        }

        // Preserve caller/AI ordering so an intentional hook clip placed first stays first.
        val padded = raw.map { cut ->
            val pStart = (cut.startSec - BREATH_PAD_SEC).coerceIn(0.0, (safeDur - 0.25).coerceAtLeast(0.0))
            val pEnd = (cut.endSec + BREATH_PAD_SEC).coerceIn(pStart + 0.25, safeDur)
            cut.copy(startSec = round3(pStart), endSec = round3(pEnd))
        }

        val merged = mutableListOf<AiClipPlan>()
        for (cut in padded) {
            val prev = merged.lastOrNull()
            val canMergeChronologically = prev != null &&
                cut.startSec >= prev.startSec &&
                cut.startSec <= prev.endSec + MERGE_GAP_SEC
            val sameVisualStyle = prev != null &&
                abs(prev.cropCenterX - cut.cropCenterX) <= 0.15 &&
                abs(prev.speed - cut.speed) <= 0.15 &&
                abs(prev.startZoom - cut.startZoom) <= 0.01 &&
                abs(prev.endZoom - cut.endZoom) <= 0.01 &&
                prev.motionPreset.trim().equals(cut.motionPreset.trim(), ignoreCase = true) &&
                abs(prev.shakeIntensity - cut.shakeIntensity) <= 0.01 &&
                prev.keyframes.isEmpty() && cut.keyframes.isEmpty() &&
                cut.fadeInSec <= 0.01 &&
                (cut.transitionIn.isBlank() || cut.transitionIn.equals("none", ignoreCase = true))

            if (prev != null && canMergeChronologically && sameVisualStyle) {
                val combinedEnd = maxOf(prev.endSec, cut.endSec)
                merged[merged.lastIndex] = prev.copy(
                    endSec = round3(combinedEnd),
                    cropCenterX = round3((prev.cropCenterX + cut.cropCenterX) * 0.5),
                    speed = prev.speed,
                    endZoom = cut.endZoom,
                    fadeOutSec = cut.fadeOutSec
                )
            } else {
                merged += cut
            }
        }
        return merged
    }

    /**
     * Deterministic Source-to-Timeline Caption Remapper for FFmpeg SRT generation.
     * Walks ordered edited cuts in timeline order, intersects each source-time caption
     * [cap.startSec, cap.endSec] against each kept clip [clip.startSec, clip.endSec],
     * and scales offsets by 1 / clip.speed.
     */
    fun remapSourceCaptionsForPlan(
        captions: List<AiCaptionPlan>,
        cuts: List<AiClipPlan>
    ): List<AiCaptionPlan> {
        if (captions.isEmpty() || cuts.isEmpty()) return emptyList()
        val mapped = mutableListOf<AiCaptionPlan>()
        var timelineCursorSec = 0.0

        for (cut in cuts) {
            val speed = cut.speed.coerceIn(0.25, 4.0)
            val cutOutDurSec = ((cut.endSec - cut.startSec).coerceAtLeast(0.25)) / speed

            for (cap in captions) {
                val txt = cap.text.trim()
                if (txt.isEmpty()) continue
                val overlapStart = maxOf(cut.startSec, cap.startSec)
                val overlapEnd = minOf(cut.endSec, cap.endSec)
                val srcOverlap = overlapEnd - overlapStart
                if (srcOverlap < 0.06) continue

                val outStart = timelineCursorSec + ((overlapStart - cut.startSec) / speed)
                val outEnd = timelineCursorSec + ((overlapEnd - cut.startSec) / speed)
                if (outEnd - outStart >= 0.09) {
                    mapped += AiCaptionPlan(
                        startSec = round3(outStart),
                        endSec = round3(outEnd),
                        text = txt,
                        speaker = cap.speaker.coerceIn(1, 6),
                        highlightWords = cap.highlightWords
                    )
                }
            }
            timelineCursorSec += cutOutDurSec
        }

        val sorted = mapped.sortedBy { it.startSec }
        val nonOverlapping = mutableListOf<AiCaptionPlan>()
        for (item in sorted) {
            val prev = nonOverlapping.lastOrNull()
            if (prev != null && item.startSec < prev.endSec) {
                if (item.startSec - prev.startSec >= 0.11) {
                    nonOverlapping[nonOverlapping.lastIndex] = prev.copy(endSec = round3(item.startSec))
                    if (item.endSec - item.startSec >= 0.09) {
                        nonOverlapping += item
                    }
                } else {
                    val mid = round3((prev.endSec + item.startSec) * 0.5)
                    if (mid - prev.startSec >= 0.09 && item.endSec - mid >= 0.09) {
                        nonOverlapping[nonOverlapping.lastIndex] = prev.copy(endSec = mid)
                        nonOverlapping += item.copy(startSec = mid)
                    } else if (item.endSec - prev.endSec >= 0.11) {
                        nonOverlapping += item.copy(startSec = round3(prev.endSec))
                    }
                }
            } else {
                nonOverlapping += item
            }
        }
        return nonOverlapping
    }

    /**
     * Remaps source-audio-time captions onto edited timeline V1 clips as EditorTextOverlay cues.
     * Anchors start times tightly to spoken onset without cumulative late domino drift,
     * and preserves speaker diarization + distinct multi-speaker colors.
     */
    fun remapSourceCaptionsToTimeline(
        captions: List<AiCaptionPlan>,
        timelineClips: List<EditorClip>,
        subtitleTrackId: String = EditorTextOverlay.DEFAULT_SUBTITLE_TRACK_ID,
        speechWindows: List<TimeRangeSec> = emptyList(),
        captionAnimation: TextAnimationStyle = TextAnimationStyle.NONE,
        captionFont: String = "nunito_sans"
    ): List<EditorTextOverlay> {
        if (captions.isEmpty() || timelineClips.isEmpty()) return emptyList()
        val orderedClips = timelineClips.sortedBy { it.timelineStartMs }
        val hasMultiSpeakers = captions.map { it.speaker.coerceIn(1, 6) }.distinct().size > 1
        val speechMs = speechWindows.map {
            (it.startSec * 1000.0).roundToLong() to (it.endSec * 1000.0).roundToLong()
        }
        val rawOverlays = mutableListOf<EditorTextOverlay>()

        for (clip in orderedClips) {
            val spd = clip.speed.coerceIn(0.25f, 4f)
            val clipEndMs = clip.timelineEndMs
            for (cap in captions) {
                val text = cap.text.trim()
                if (text.isEmpty()) continue
                var capStartSrcMs = (cap.startSec * 1000.0).roundToLong()
                var capEndSrcMs = (cap.endSec * 1000.0).roundToLong()

                if (speechMs.isNotEmpty()) {
                    // Gently snap leading edge within [-80ms, +120ms] if a word onset starts nearby
                    val nearStart = speechMs.minByOrNull { abs(it.first - capStartSrcMs) }
                    if (nearStart != null && (nearStart.first - capStartSrcMs) in -80L..120L &&
                        nearStart.first < capEndSrcMs - 140L
                    ) {
                        capStartSrcMs = nearStart.first
                    }
                }

                val overlapStartSrc = maxOf(clip.trimStartMs, capStartSrcMs)
                val overlapEndSrc = minOf(clip.trimEndMs, capEndSrcMs)
                if (overlapEndSrc - overlapStartSrc < 120L) continue

                val mappedStartMs = clip.timelineStartMs +
                    ((overlapStartSrc - clip.trimStartMs) / spd).roundToLong()
                val rawMappedEndMs = clip.timelineStartMs +
                    ((overlapEndSrc - clip.trimStartMs) / spd).roundToLong()
                val maxAllowedStart = (clipEndMs - 150L).coerceAtLeast(clip.timelineStartMs)
                val safeStart = mappedStartMs.coerceIn(clip.timelineStartMs, maxAllowedStart)
                val safeEnd = rawMappedEndMs.coerceAtLeast(safeStart + 180L).coerceAtMost(clipEndMs)
                if (safeEnd - safeStart < 150L) continue

                val speakerId = cap.speaker.coerceIn(1, 6)
                val highlightIndices = SubtitleHighlightUtil.indicesForHighlightWords(text, cap.highlightWords)
                rawOverlays += EditorTextOverlay(
                    trackId = subtitleTrackId,
                    text = text,
                    startMs = safeStart,
                    endMs = safeEnd,
                    normalizedX = 0.50f,
                    normalizedY = 0.78f,
                    fontKey = captionFont,
                    animationStyle = captionAnimation,
                    colorHex = if (hasMultiSpeakers) SrtParser.speakerColorFor(speakerId) else 0xFFFFFFFFL,
                    isSubtitle = true,
                    speakerId = speakerId,
                    highlightedWordIndices = highlightIndices
                )
            }
        }

        val sorted = rawOverlays.sortedBy { it.startMs }
        val nonOverlapping = mutableListOf<EditorTextOverlay>()
        for (ov in sorted) {
            val prev = nonOverlapping.lastOrNull()
            if (prev != null && ov.startMs < prev.endMs) {
                // Trim previous cue end to preserve current cue onset without domino-shifting late
                if (ov.startMs - prev.startMs >= 160L) {
                    nonOverlapping[nonOverlapping.lastIndex] = prev.copy(endMs = ov.startMs)
                    if (ov.endMs - ov.startMs >= 150L) {
                        nonOverlapping += ov
                    }
                } else {
                    val mid = (prev.endMs + ov.startMs) / 2L
                    if (mid - prev.startMs >= 150L && ov.endMs - mid >= 150L) {
                        nonOverlapping[nonOverlapping.lastIndex] = prev.copy(endMs = mid)
                        nonOverlapping += ov.copy(startMs = mid)
                    } else if (ov.endMs - prev.endMs >= 160L) {
                        nonOverlapping += ov.copy(startMs = prev.endMs)
                    }
                }
            } else {
                nonOverlapping += ov
            }
        }
        return nonOverlapping
    }

    /**
     * Translates an AiEditPlan directly onto the active project's editable multi-track timeline:
     * - Smooth, breath-padded V1 clip segments (with speed, zoom punch-ins, crop framing, fades, color)
     * - Paired A1 segments with >= 80ms cross-cut audio fades (linked via linkGroupId)
     * - Source-to-timeline remapped editable subtitle overlay blocks on dedicated Sub track
     * - Optional auto-ducking background music track
     */
    fun applyPlanToProject(
        baseProject: EditorProject,
        sourceClip: EditorClip,
        plan: AiEditPlan,
        beatTimestampsSec: List<Double> = emptyList(),
        speechWindows: List<TimeRangeSec> = emptyList(),
        musicCachePath: String? = null,
        musicUriString: String? = null,
        musicDisplayName: String? = null,
        musicDurationMs: Long = 0L,
        targetDurationOverrideSec: Double? = null,
        silenceRanges: List<TimeRangeSec> = emptyList(),
        cachedCaptionsFallback: List<AiCaptionPlan> = emptyList()
    ): EditorProject {
        val effectiveCaptions = plan.captions.ifEmpty { cachedCaptionsFallback }
        if (baseProject.clips.size > 1) {
            val safeOps = AiToolExecutor.resolveEffectiveOperationsForMultiClip(plan, baseProject)
            return AiToolExecutor.applyOperationsToProject(
                baseProject = baseProject,
                operations = safeOps,
                captionsFallback = effectiveCaptions,
                musicCachePath = musicCachePath,
                musicUriString = musicUriString,
                musicDisplayName = musicDisplayName,
                musicDurationMs = musicDurationMs,
                targetClipId = sourceClip.id,
                targetClipSourceUri = sourceClip.sourceUriString
            ).project
        }
        val srcDurationSec = (sourceClip.sourceDurationMs.coerceAtLeast(300L) / 1000.0)
        val effectiveTargetSec = (targetDurationOverrideSec ?: plan.targetDurationSec)?.takeIf { it > 1.0 }
        var smoothedClips = smoothAndPadCuts(
            clips = plan.clips,
            beatTimestampsSec = beatTimestampsSec,
            videoDurationSec = srcDurationSec
        )
        val rawKeptSec = smoothedClips.sumOf { (it.endSec - it.startSec).coerceAtLeast(0.0) / it.speed.coerceIn(0.25, 4.0) }
        val needsDurationSynthesis = effectiveTargetSec != null &&
            srcDurationSec > effectiveTargetSec * 1.15 &&
            (smoothedClips.isEmpty() || (smoothedClips.size == 1 && rawKeptSec > effectiveTargetSec * 1.15) || rawKeptSec > effectiveTargetSec * 1.25)
        if (needsDurationSynthesis) {
            val synthesized = synthesizeDurationCuts(
                videoDurationSec = srcDurationSec,
                targetDurationSec = effectiveTargetSec!!,
                speechWindows = speechWindows,
                silenceRanges = silenceRanges,
                captions = effectiveCaptions,
                beatTimestampsSec = beatTimestampsSec
            )
            if (synthesized.isNotEmpty()) {
                smoothedClips = synthesized
            }
        }

        val workingTracks = baseProject.tracks.toMutableList()
        val videoTrackId = workingTracks
            .filter { it.type == EditorTrackType.VIDEO }
            .minByOrNull { it.orderIndex }?.id
            ?: EditorClip.DEFAULT_VIDEO_TRACK_ID.also { id ->
                workingTracks += EditorTrack(
                    id = id,
                    type = EditorTrackType.VIDEO,
                    name = "V1",
                    orderIndex = 0
                )
            }

        val primaryAudioTrackId = workingTracks
            .filter { it.type == EditorTrackType.AUDIO }
            .minByOrNull { it.orderIndex }?.id
            ?: EditorAudioTrack.DEFAULT_AUDIO_TRACK_ID.also { id ->
                workingTracks += EditorTrack(
                    id = id,
                    type = EditorTrackType.AUDIO,
                    name = "A1",
                    orderIndex = 0
                )
            }

        val subtitleTrackId = workingTracks
            .firstOrNull { it.type == EditorTrackType.TEXT && it.id == EditorTextOverlay.DEFAULT_SUBTITLE_TRACK_ID }?.id
            ?: EditorTextOverlay.DEFAULT_SUBTITLE_TRACK_ID.also { id ->
                val nextOrder = (workingTracks.filter { it.type == EditorTrackType.TEXT }.maxOfOrNull { it.orderIndex } ?: -1) + 1
                workingTracks += EditorTrack(
                    id = id,
                    type = EditorTrackType.TEXT,
                    name = "Sub",
                    orderIndex = nextOrder
                )
            }

        val colorGrade = buildColorGradeFromPlan(plan)
        val aspectPreset = when (plan.aspectRatio) {
            "9:16" -> AspectRatioPreset.R_9_16
            "16:9" -> AspectRatioPreset.R_16_9
            "1:1" -> AspectRatioPreset.R_1_1
            "4:5" -> AspectRatioPreset.R_4_5
            "4:3" -> AspectRatioPreset.R_4_3
            else -> baseProject.aspectRatio
        }
        val quarterTurn = sourceClip.rotationDeg % 180 != 0
        val effSrcW = (if (quarterTurn) sourceClip.height else sourceClip.width).coerceAtLeast(1).toFloat()
        val effSrcH = (if (quarterTurn) sourceClip.width else sourceClip.height).coerceAtLeast(1).toFloat()
        val stageRatio = aspectPreset.ratio ?: (effSrcW / effSrcH)
        val stageRefW = stageRatio * 1080f
        val stageRefH = 1080f
        val voiceVol = plan.voiceGain.toFloat().coerceIn(0.5f, 1.5f)
        val targetTotalMs = effectiveTargetSec?.let { (it * 1000.0).roundToLong() }

        val newClips = mutableListOf<EditorClip>()
        val newAudios = mutableListOf<EditorAudioTrack>()
        var cursorMs = 0L

        for ((idx, cut) in smoothedClips.withIndex()) {
            if (targetTotalMs != null && cursorMs >= targetTotalMs && newClips.isNotEmpty()) break

            val trimStartMs = (cut.startSec * 1000.0).roundToLong()
                .coerceIn(0L, (sourceClip.sourceDurationMs - 250L).coerceAtLeast(0L))
            var trimEndMs = (cut.endSec * 1000.0).roundToLong()
                .coerceIn(trimStartMs + 250L, sourceClip.sourceDurationMs.coerceAtLeast(trimStartMs + 250L))
            val speed = cut.speed.toFloat().coerceIn(0.25f, 4.0f)

            if (targetTotalMs != null) {
                val remainingTimelineMs = (targetTotalMs - cursorMs).coerceAtLeast(0L)
                val estEffMs = (((trimEndMs - trimStartMs).coerceAtLeast(250L)) / speed).toLong()
                if (remainingTimelineMs in 500L until estEffMs) {
                    val cappedSrcSpan = (remainingTimelineMs * speed).toLong().coerceAtLeast(250L)
                    trimEndMs = (trimStartMs + cappedSrcSpan).coerceIn(trimStartMs + 250L, sourceClip.sourceDurationMs)
                }
            }

            val startScale = cut.startZoom.toFloat().coerceIn(0.5f, 2.0f)
            val endZoomVal = cut.endZoom.toFloat().coerceIn(0.5f, 2.0f)
            val resolvedEndScale = endZoomVal.takeIf {
                abs(it - startScale) > 0.005f || abs(it - 1.0f) > 0.005f
            }
            val effDurMs = (((trimEndMs - trimStartMs).coerceAtLeast(250L)) / speed).toLong().coerceAtLeast(250L)
            val effDurSec = (effDurMs / 1000.0).coerceAtLeast(0.25)
            val maxFadeMs = (effDurMs / 2L).coerceAtLeast(0L)
            val visualFadeInMs = (cut.fadeInSec.coerceIn(0.0, 1.0) * 1000.0).roundToLong().coerceIn(0L, maxFadeMs)
            val visualFadeOutMs = (cut.fadeOutSec.coerceIn(0.0, 1.0) * 1000.0).roundToLong().coerceIn(0L, maxFadeMs)
            val audioFadeInMs = maxOf(visualFadeInMs, MIN_AUDIO_CUT_FADE_MS).coerceIn(0L, maxFadeMs)
            val audioFadeOutMs = maxOf(visualFadeOutMs, MIN_AUDIO_CUT_FADE_MS).coerceIn(0L, maxFadeMs)
            val linkId = if (sourceClip.hasAudio) UUID.randomUUID().toString() else null

            val rawOffsetX = ((0.5 - cut.cropCenterX.coerceIn(0.0, 1.0)) * 0.8)
                .toFloat()
                .coerceIn(-0.45f, 0.45f)

            val tempForBounds = sourceClip.copy(fillAspectFrame = true, scale = startScale)
            val bounds = tempForBounds.computeCoverAndPanBounds(stageRefW, stageRefH, startScale)
            val safeOffsetX = rawOffsetX.coerceIn(-bounds.maxOffsetX, bounds.maxOffsetX)

            val resolvedTransition = if (idx == 0) {
                EditorTransitionType.NONE
            } else {
                mapTransitionType(cut.transitionIn)
            }
            val transitionDurMs = if (resolvedTransition != EditorTransitionType.NONE) {
                val desiredMs = (cut.transitionDurationSec.takeIf { it > 0.05 } ?: 0.40) * 1000.0
                desiredMs.roundToLong().coerceIn(200L, minOf(1200L, maxFadeMs.coerceAtLeast(200L)))
            } else {
                500L
            }

            // Convert AI keyframes + startZoom/endZoom + motionPreset cleanly into clip keyframes
            val kfMap = linkedMapOf<AnimatableProperty, MutableList<Keyframe>>()
            cut.keyframes.forEach { kfPlan ->
                val prop = AnimatableProperty.entries.firstOrNull {
                    it.name.equals(kfPlan.property.trim(), ignoreCase = true)
                } ?: return@forEach
                val easing = when (kfPlan.easing.trim().lowercase(Locale.US)) {
                    "linear" -> EasingType.LINEAR
                    "ease_in" -> EasingType.EASE_IN
                    "ease_out" -> EasingType.EASE_OUT
                    else -> EasingType.EASE_IN_OUT
                }
                val rawVal = kfPlan.value.toFloat()
                val clampedVal = when (prop) {
                    AnimatableProperty.POSITION_X -> rawVal.coerceIn(-bounds.maxOffsetX, bounds.maxOffsetX)
                    AnimatableProperty.POSITION_Y -> rawVal.coerceIn(-bounds.maxOffsetY, bounds.maxOffsetY)
                    else -> prop.clamp(rawVal)
                }
                kfMap.getOrPut(prop) { mutableListOf() }.add(
                    Keyframe(
                        timeOffsetSec = kfPlan.timeOffsetSec.coerceIn(0.0, effDurSec),
                        value = clampedVal,
                        easing = easing
                    )
                )
            }
            val hasExplicitScaleKfs = kfMap.containsKey(AnimatableProperty.SCALE)
            if (!hasExplicitScaleKfs && abs(endZoomVal - startScale) > 0.005f) {
                kfMap[AnimatableProperty.SCALE] = mutableListOf(
                    Keyframe(timeOffsetSec = 0.0, value = startScale, easing = EasingType.EASE_IN_OUT),
                    Keyframe(timeOffsetSec = effDurSec, value = endZoomVal, easing = EasingType.EASE_IN_OUT)
                )
            }

            applyMotionPresetKeyframes(
                preset = cut.motionPreset,
                shakeIntensity = cut.shakeIntensity,
                effDurSec = effDurSec,
                baseScale = startScale,
                baseOffsetX = safeOffsetX,
                maxPanX = bounds.maxOffsetX.coerceAtLeast(0.08f),
                maxPanY = bounds.maxOffsetY.coerceAtLeast(0.08f),
                kfMap = kfMap,
                baseOffsetY = sourceClip.offsetYFraction,
                baseRotationDeg = sourceClip.freeRotationDeg,
                allowOverrideAutoZoom = !hasExplicitScaleKfs
            )

            val clipKeyframes = kfMap.mapValues { (_, list) ->
                list.sortedBy { it.timeOffsetSec }
            }.filterValues { it.isNotEmpty() }

            val cutClip = EditorClip(
                trackId = videoTrackId,
                timelineStartMs = cursorMs,
                sourceUriString = sourceClip.sourceUriString,
                cachePath = sourceClip.cachePath,
                isReversed = sourceClip.isReversed,
                reversedCachePath = sourceClip.reversedCachePath,
                displayName = "${sourceClip.displayName.substringBeforeLast('.')} #${idx + 1}",
                isImage = false,
                sourceDurationMs = sourceClip.sourceDurationMs,
                trimStartMs = trimStartMs,
                trimEndMs = trimEndMs,
                width = sourceClip.width,
                height = sourceClip.height,
                fps = sourceClip.fps,
                hasAudio = sourceClip.hasAudio,
                speed = speed,
                volume = voiceVol,
                offsetXFraction = safeOffsetX,
                offsetYFraction = sourceClip.offsetYFraction.coerceIn(-bounds.maxOffsetY, bounds.maxOffsetY),
                scale = startScale,
                endScale = resolvedEndScale,
                rotationDeg = sourceClip.rotationDeg,
                freeRotationDeg = sourceClip.freeRotationDeg,
                flipH = sourceClip.flipH,
                flipV = sourceClip.flipV,
                fillAspectFrame = true,
                fadeInMs = visualFadeInMs,
                fadeOutMs = visualFadeOutMs,
                transitionInType = resolvedTransition,
                transitionInDurationMs = transitionDurMs,
                colorGrade = colorGrade,
                linkGroupId = linkId,
                hasDetachedAudio = sourceClip.hasAudio,
                keyframes = clipKeyframes
            )
            newClips += cutClip

            if (sourceClip.hasAudio && linkId != null) {
                val audioVolKfs = clipKeyframes[AnimatableProperty.AUDIO_VOLUME]
                newAudios += EditorAudioTrack(
                    trackId = primaryAudioTrackId,
                    sourceUriString = sourceClip.sourceUriString,
                    cachePath = sourceClip.cachePath,
                    isReversed = sourceClip.isReversed,
                    reversedCachePath = sourceClip.reversedCachePath,
                    displayName = cutClip.displayName,
                    durationMs = sourceClip.sourceDurationMs,
                    trimStartMs = trimStartMs,
                    trimEndMs = trimEndMs,
                    startOffsetMs = cursorMs,
                    volume = voiceVol,
                    muted = false,
                    fadeInMs = audioFadeInMs,
                    fadeOutMs = audioFadeOutMs,
                    linkGroupId = linkId,
                    speed = speed,
                    keyframes = if (!audioVolKfs.isNullOrEmpty()) {
                        mapOf(AnimatableProperty.AUDIO_VOLUME to audioVolKfs)
                    } else emptyMap()
                )
            }

            cursorMs = cutClip.timelineEndMs
        }

        val totalTimelineMs = cursorMs.coerceAtLeast(500L)

        // Remap source-audio caption timestamps accurately onto the cut & speed-scaled V1 timeline
        val resolvedCapAnim = TextAnimationStyle.fromId(plan.captionAnimation)
        val resolvedCapFont = mapCaptionFont(plan.captionFont)
        val newSubtitles = remapSourceCaptionsToTimeline(
            captions = effectiveCaptions,
            timelineClips = newClips,
            subtitleTrackId = subtitleTrackId,
            speechWindows = speechWindows,
            captionAnimation = resolvedCapAnim,
            captionFont = resolvedCapFont
        )

        // Optional background music track added as an editable audio clip with auto-ducking enabled
        if (!musicCachePath.isNullOrBlank() && !musicUriString.isNullOrBlank()) {
            val existingAudioTracks = workingTracks.filter { it.type == EditorTrackType.AUDIO }
            val musicTrackId = if (sourceClip.hasAudio) {
                existingAudioTracks.firstOrNull { it.id != primaryAudioTrackId }?.id
                    ?: "track_a_music_${UUID.randomUUID().toString().take(6)}".also { id ->
                        workingTracks += EditorTrack(
                            id = id,
                            type = EditorTrackType.AUDIO,
                            name = "Music",
                            orderIndex = (existingAudioTracks.maxOfOrNull { it.orderIndex } ?: 0) + 1
                        )
                    }
            } else {
                primaryAudioTrackId
            }

            val safeMusicDur = musicDurationMs.coerceAtLeast(400L)
            val resolvedMusicVol = plan.musicVolume.toFloat().coerceIn(0.0f, 0.5f)
            if (resolvedMusicVol > 0.0f) {
                var musicCursorMs = 0L
                while (musicCursorMs < totalTimelineMs) {
                    val remainingMs = (totalTimelineMs - musicCursorMs).coerceAtLeast(0L)
                    if (remainingMs < 250L && musicCursorMs > 0L) break
                    val segEndMs = safeMusicDur.coerceAtMost(remainingMs).coerceAtLeast(250L)
                    val isFirstSeg = musicCursorMs == 0L
                    val isLastSeg = musicCursorMs + segEndMs >= totalTimelineMs - 250L
                    newAudios += EditorAudioTrack(
                        trackId = musicTrackId,
                        sourceUriString = musicUriString,
                        cachePath = musicCachePath,
                        displayName = musicDisplayName ?: "AI Music",
                        durationMs = safeMusicDur,
                        trimStartMs = 0L,
                        trimEndMs = segEndMs,
                        startOffsetMs = musicCursorMs,
                        volume = resolvedMusicVol,
                        muted = false,
                        fadeInMs = if (isFirstSeg && segEndMs >= 1_500L) 400L else 0L,
                        fadeOutMs = if (isLastSeg && segEndMs >= 2_000L) 700L else 0L,
                        duckUnderSpeech = sourceClip.hasAudio
                    )
                    musicCursorMs += segEndMs
                }
            }
        }

        return baseProject.copy(
            updatedAtMs = System.currentTimeMillis(),
            aspectRatio = aspectPreset,
            tracks = workingTracks,
            clips = newClips,
            audioTracks = newAudios,
            textOverlays = newSubtitles
        ).ensureTracksAndClamp()
    }

    fun buildColorGradeFromPlan(
        plan: AiEditPlan,
        overrideToNeutralFields: Set<String> = emptySet()
    ): EditorColorGrade {
        val base = mapColorPresetToGrade(plan.colorPreset)
        val hasCustomBrightness = "brightness" in overrideToNeutralFields || abs(plan.brightness) > 0.005
        val hasCustomContrast = "contrast" in overrideToNeutralFields || abs(plan.contrast - 1.0) > 0.005
        val hasCustomSat = "saturation" in overrideToNeutralFields || abs(plan.saturation - 1.0) > 0.005
        val hasCustomWarmth = "warmth" in overrideToNeutralFields || abs(plan.warmth) > 0.005
        val hasCustomTint = "tint" in overrideToNeutralFields || abs(plan.tint) > 0.005
        val hasCustomHighlights = "highlights" in overrideToNeutralFields || abs(plan.highlights) > 0.005
        val hasCustomShadows = "shadows" in overrideToNeutralFields || abs(plan.shadows) > 0.005
        val hasCustomSharpen = "sharpen" in overrideToNeutralFields || abs(plan.sharpen) > 0.005
        val hasCustomVignette = "vignette" in overrideToNeutralFields || abs(plan.vignette) > 0.005

        return base.copy(
            brightness = if (hasCustomBrightness) plan.brightness.toFloat().coerceIn(-0.5f, 0.5f) else base.brightness,
            contrast = if (hasCustomContrast) plan.contrast.toFloat().coerceIn(0.5f, 1.8f) else base.contrast,
            saturation = if (hasCustomSat) plan.saturation.toFloat().coerceIn(0.0f, 2.0f) else base.saturation,
            warmth = if (hasCustomWarmth) plan.warmth.toFloat().coerceIn(-1.0f, 1.0f) else base.warmth,
            tint = if (hasCustomTint) plan.tint.toFloat().coerceIn(-1.0f, 1.0f) else base.tint,
            highlights = if (hasCustomHighlights) plan.highlights.toFloat().coerceIn(-1.0f, 1.0f) else base.highlights,
            shadows = if (hasCustomShadows) plan.shadows.toFloat().coerceIn(-1.0f, 1.0f) else base.shadows,
            sharpen = if (hasCustomSharpen) plan.sharpen.toFloat().coerceIn(0.0f, 1.0f) else base.sharpen,
            vignette = if (hasCustomVignette) plan.vignette.toFloat().coerceIn(0.0f, 1.0f) else base.vignette
        )
    }

    fun mapColorPresetToGrade(colorPreset: String): EditorColorGrade = when (colorPreset.trim().lowercase(Locale.US)) {
        "warm_vintage" -> EditorColorGrade(
            brightness = 0.02f,
            contrast = 1.08f,
            saturation = 0.92f,
            warmth = 0.28f,
            vignette = 0.25f,
            presetName = "Warm Vintage"
        )
        "teal_orange" -> EditorColorGrade(
            brightness = 0.01f,
            contrast = 1.12f,
            saturation = 1.15f,
            warmth = 0.14f,
            tint = -0.10f,
            presetName = "Teal & Orange"
        )
        "bw_contrast" -> EditorColorGrade(
            brightness = -0.02f,
            contrast = 1.24f,
            saturation = 0.0f,
            vignette = 0.20f,
            presetName = "B&W Contrast"
        )
        "crisp" -> com.example.model.EditorColorPresets.all.firstOrNull { it.presetName == "Crisp" }
            ?: EditorColorGrade(brightness = 0.03f, contrast = 1.15f, saturation = 1.12f, sharpen = 0.25f, presetName = "Crisp")
        "noir" -> com.example.model.EditorColorPresets.all.firstOrNull { it.presetName == "Noir" }
            ?: EditorColorGrade(brightness = -0.02f, contrast = 1.24f, saturation = 0.0f, vignette = 0.35f, presetName = "Noir")
        "amber" -> com.example.model.EditorColorPresets.all.firstOrNull { it.presetName == "Amber" }
            ?: EditorColorGrade(brightness = 0.01f, contrast = 1.18f, saturation = 1.08f, warmth = 0.28f, vignette = 0.25f, presetName = "Amber")
        "slate" -> com.example.model.EditorColorPresets.all.firstOrNull { it.presetName == "Slate" }
            ?: EditorColorGrade(brightness = 0.02f, contrast = 1.12f, saturation = 0.88f, warmth = -0.25f, vignette = 0.2f, presetName = "Slate")
        "vivid" -> com.example.model.EditorColorPresets.all.firstOrNull { it.presetName == "Vivid" }
            ?: EditorColorGrade(brightness = 0.04f, contrast = 1.08f, saturation = 1.32f, warmth = 0.1f, presetName = "Vivid")
        "film" -> com.example.model.EditorColorPresets.all.firstOrNull { it.presetName == "Film" }
            ?: EditorColorGrade(brightness = -0.03f, contrast = 0.94f, saturation = 0.78f, warmth = 0.18f, vignette = 0.45f, presetName = "Film")
        else -> EditorColorGrade(presetName = "Original")
    }

    internal fun mapTransitionType(raw: String): EditorTransitionType = when (raw.trim().lowercase(Locale.US)) {
        "crossfade", "cross_dissolve", "fade", "dissolve" -> EditorTransitionType.CROSSFADE
        "dip_black", "fade_black", "dip_to_black" -> EditorTransitionType.DIP_BLACK
        "dip_white", "flash", "dip_to_white" -> EditorTransitionType.DIP_WHITE
        "slide_left", "slide_l" -> EditorTransitionType.SLIDE_LEFT
        "slide_right", "slide_r" -> EditorTransitionType.SLIDE_RIGHT
        "wipe_left", "wipe_l" -> EditorTransitionType.WIPE_LEFT
        "zoom", "zoom_in" -> EditorTransitionType.ZOOM
        else -> EditorTransitionType.NONE
    }

    internal fun mapCaptionFont(raw: String): String {
        val normalized = raw.trim().lowercase(Locale.US).replace('-', '_').replace(' ', '_')
        val alias = when (normalized) {
            "serif" -> "playfair_display"
            "grotesk", "tech" -> "space_grotesk"
            "mono", "code" -> "roboto_mono"
            "display", "bold" -> "bungee"
            else -> normalized
        }
        return com.example.model.EditorFonts.find(alias).key
    }

    internal fun applyMotionPresetKeyframes(
        preset: String,
        shakeIntensity: Double,
        effDurSec: Double,
        baseScale: Float,
        baseOffsetX: Float,
        maxPanX: Float,
        maxPanY: Float,
        kfMap: MutableMap<AnimatableProperty, MutableList<Keyframe>>,
        baseOffsetY: Float = 0f,
        baseRotationDeg: Float = 0f,
        allowOverrideAutoZoom: Boolean = false
    ) {
        val canWriteScale = !kfMap.containsKey(AnimatableProperty.SCALE) || allowOverrideAutoZoom
        when (preset.trim().lowercase(Locale.US)) {
            "ken_burns" -> {
                if (canWriteScale) {
                    kfMap[AnimatableProperty.SCALE] = mutableListOf(
                        Keyframe(timeOffsetSec = 0.0, value = baseScale.coerceIn(0.8f, 1.4f), easing = EasingType.LINEAR),
                        Keyframe(timeOffsetSec = effDurSec, value = (baseScale + 0.10f).coerceIn(1.0f, 1.4f), easing = EasingType.LINEAR)
                    )
                }
            }
            "punch_zoom" -> {
                if (canWriteScale) {
                    val punchEnd = minOf(0.28, effDurSec)
                    kfMap[AnimatableProperty.SCALE] = mutableListOf(
                        Keyframe(timeOffsetSec = 0.0, value = (baseScale + 0.18f).coerceIn(1.05f, 1.5f), easing = EasingType.EASE_OUT),
                        Keyframe(timeOffsetSec = punchEnd, value = baseScale.coerceIn(0.8f, 1.3f), easing = EasingType.EASE_OUT)
                    )
                }
            }
            "whip_zoom" -> {
                if (canWriteScale) {
                    val whipStart = (effDurSec - 0.24).coerceAtLeast(0.0)
                    kfMap[AnimatableProperty.SCALE] = mutableListOf(
                        Keyframe(timeOffsetSec = 0.0, value = baseScale.coerceIn(0.8f, 1.3f), easing = EasingType.LINEAR),
                        Keyframe(timeOffsetSec = whipStart, value = baseScale.coerceIn(0.8f, 1.3f), easing = EasingType.EASE_IN),
                        Keyframe(timeOffsetSec = effDurSec, value = (baseScale + 0.24f).coerceIn(1.1f, 1.6f), easing = EasingType.EASE_IN)
                    )
                }
            }
            "impact_shake" -> {
                val intensity = shakeIntensity.takeIf { it > 0.05 }?.coerceIn(0.15, 1.0)?.toFloat() ?: 0.55f
                val shakeWin = minOf(0.45, effDurSec)
                val ampRot = 3.2f * intensity
                if (!kfMap.containsKey(AnimatableProperty.POSITION_X)) {
                    val ampX = (0.045f * intensity).coerceAtMost(maxPanX)
                    kfMap[AnimatableProperty.POSITION_X] = mutableListOf(
                        Keyframe(timeOffsetSec = 0.0, value = (baseOffsetX - ampX).coerceIn(-maxPanX, maxPanX), easing = EasingType.LINEAR),
                        Keyframe(timeOffsetSec = shakeWin * 0.22, value = (baseOffsetX + ampX * 0.85f).coerceIn(-maxPanX, maxPanX), easing = EasingType.LINEAR),
                        Keyframe(timeOffsetSec = shakeWin * 0.45, value = (baseOffsetX - ampX * 0.6f).coerceIn(-maxPanX, maxPanX), easing = EasingType.LINEAR),
                        Keyframe(timeOffsetSec = shakeWin * 0.72, value = (baseOffsetX + ampX * 0.3f).coerceIn(-maxPanX, maxPanX), easing = EasingType.LINEAR),
                        Keyframe(timeOffsetSec = shakeWin, value = baseOffsetX.coerceIn(-maxPanX, maxPanX), easing = EasingType.EASE_OUT)
                    )
                }
                if (!kfMap.containsKey(AnimatableProperty.POSITION_Y)) {
                    val ampY = (0.035f * intensity).coerceAtMost(maxPanY)
                    kfMap[AnimatableProperty.POSITION_Y] = mutableListOf(
                        Keyframe(timeOffsetSec = 0.0, value = (baseOffsetY + ampY).coerceIn(-maxPanY, maxPanY), easing = EasingType.LINEAR),
                        Keyframe(timeOffsetSec = shakeWin * 0.30, value = (baseOffsetY - ampY * 0.75f).coerceIn(-maxPanY, maxPanY), easing = EasingType.LINEAR),
                        Keyframe(timeOffsetSec = shakeWin * 0.65, value = (baseOffsetY + ampY * 0.35f).coerceIn(-maxPanY, maxPanY), easing = EasingType.LINEAR),
                        Keyframe(timeOffsetSec = shakeWin, value = baseOffsetY.coerceIn(-maxPanY, maxPanY), easing = EasingType.EASE_OUT)
                    )
                }
                if (!kfMap.containsKey(AnimatableProperty.ROTATION)) {
                    kfMap[AnimatableProperty.ROTATION] = mutableListOf(
                        Keyframe(timeOffsetSec = 0.0, value = baseRotationDeg - ampRot, easing = EasingType.LINEAR),
                        Keyframe(timeOffsetSec = shakeWin * 0.32, value = baseRotationDeg + ampRot * 0.75f, easing = EasingType.LINEAR),
                        Keyframe(timeOffsetSec = shakeWin * 0.68, value = baseRotationDeg - ampRot * 0.35f, easing = EasingType.LINEAR),
                        Keyframe(timeOffsetSec = shakeWin, value = baseRotationDeg, easing = EasingType.EASE_OUT)
                    )
                }
                if (canWriteScale) {
                    // Guarantee enough zoom overhang to prevent rotated corner gaps (above 1.097x at 3.2° on 9:16).
                    val rotRad = Math.toRadians(abs(ampRot).toDouble())
                    val rotCoverMin = (kotlin.math.cos(rotRad) + 2.0 * kotlin.math.sin(rotRad)).toFloat() + 0.04f
                    val peakScale = maxOf(baseScale + 0.14f * intensity, rotCoverMin).coerceIn(1.08f, 1.50f)
                    kfMap[AnimatableProperty.SCALE] = mutableListOf(
                        Keyframe(timeOffsetSec = 0.0, value = peakScale, easing = EasingType.EASE_OUT),
                        Keyframe(timeOffsetSec = shakeWin, value = baseScale.coerceIn(0.8f, 1.35f), easing = EasingType.EASE_OUT)
                    )
                }
            }
        }
    }

    internal fun synthesizeDurationCuts(
        videoDurationSec: Double,
        targetDurationSec: Double,
        speechWindows: List<TimeRangeSec>,
        silenceRanges: List<TimeRangeSec>,
        captions: List<AiCaptionPlan>,
        beatTimestampsSec: List<Double>
    ): List<AiClipPlan> {
        val safeDur = videoDurationSec.coerceAtLeast(1.0)
        val safeTarget = targetDurationSec.coerceIn(1.5, safeDur)
        if (safeDur <= safeTarget * 1.15) {
            return listOf(AiClipPlan(startSec = 0.0, endSec = round3(safeDur), startZoom = 1.0, endZoom = 1.0))
        }

        // 1. Build candidate non-silent spoken segments
        val rawCandidates: MutableList<Pair<Double, Double>> = mutableListOf()

        // Prefer speechWindows when reasonably populated
        val cleanSpeech = speechWindows
            .map { (it.startSec.coerceIn(0.0, safeDur)) to (it.endSec.coerceIn(0.0, safeDur)) }
            .filter { it.second - it.first >= 1.2 }
            .sortedBy { it.first }

        // Group adjacent captions into cohesive sentences/blocks (2.5–8s)
        val captionBlocks = mutableListOf<Pair<Double, Double>>()
        if (captions.isNotEmpty()) {
            val sortedCaps = captions
                .filter { it.endSec > it.startSec && it.text.isNotBlank() }
                .sortedBy { it.startSec }
            var blockStart = -1.0
            var blockEnd = -1.0
            for (c in sortedCaps) {
                val cs = c.startSec.coerceIn(0.0, safeDur)
                val ce = c.endSec.coerceIn(cs, safeDur)
                if (ce - cs < 0.1) continue
                if (blockStart < 0.0) {
                    blockStart = cs
                    blockEnd = ce
                } else if (cs - blockEnd <= 0.9 && (ce - blockStart) <= 7.5) {
                    blockEnd = maxOf(blockEnd, ce)
                } else {
                    if (blockEnd - blockStart >= 1.5) {
                        captionBlocks += blockStart to blockEnd
                    }
                    blockStart = cs
                    blockEnd = ce
                }
            }
            if (blockStart >= 0.0 && blockEnd - blockStart >= 1.5) {
                captionBlocks += blockStart to blockEnd
            }
        }

        if (captionBlocks.isNotEmpty()) {
            rawCandidates += captionBlocks
        } else if (cleanSpeech.isNotEmpty()) {
            // Merge very close speech windows and split overly long ones into ~4-6s chunks
            var curS = cleanSpeech.first().first
            var curE = cleanSpeech.first().second
            for (i in 1 until cleanSpeech.size) {
                val (s, e) = cleanSpeech[i]
                if (s - curE <= 0.45 && (e - curS) <= 6.5) {
                    curE = maxOf(curE, e)
                } else {
                    rawCandidates += curS to curE
                    curS = s
                    curE = e
                }
            }
            rawCandidates += curS to curE
        } else if (silenceRanges.isNotEmpty()) {
            // Complement of silenceRanges
            val sortedSil = silenceRanges
                .map { it.startSec.coerceIn(0.0, safeDur) to it.endSec.coerceIn(0.0, safeDur) }
                .filter { it.second > it.first }
                .sortedBy { it.first }
            var cursor = 0.0
            for ((ss, se) in sortedSil) {
                if (ss - cursor >= 1.5) {
                    rawCandidates += cursor to ss
                }
                cursor = maxOf(cursor, se)
            }
            if (safeDur - cursor >= 1.5) {
                rawCandidates += cursor to safeDur
            }
        }

        // Split any very long single candidate (> 7.5s) into punchy ~4.5-6.0s beats
        val splitCandidates = mutableListOf<Pair<Double, Double>>()
        for ((s, e) in rawCandidates) {
            val len = e - s
            if (len <= 7.5) {
                splitCandidates += s to e
            } else {
                val parts = ((len / 5.0).roundToLong().toInt()).coerceAtLeast(2)
                val step = len / parts
                for (p in 0 until parts) {
                    val ps = s + p * step
                    val pe = if (p == parts - 1) e else (ps + step - 0.05).coerceAtLeast(ps + 1.5)
                    splitCandidates += ps to pe.coerceAtMost(safeDur)
                }
            }
        }

        // Fallback: evenly spaced speaking blocks across the video
        if (splitCandidates.size < 2 || splitCandidates.sumOf { it.second - it.first } < safeTarget * 0.65) {
            splitCandidates.clear()
            val numCuts = (safeTarget / 5.0).roundToLong().toInt().coerceIn(3, 8)
            val segLen = (safeTarget / numCuts).coerceIn(1.8, 7.5)
            val stride = if (numCuts > 1) ((safeDur - segLen) / (numCuts - 1)).coerceAtLeast(segLen) else safeDur
            for (i in 0 until numCuts) {
                val start = (i * stride).coerceIn(0.0, (safeDur - segLen).coerceAtLeast(0.0))
                val end = (start + segLen).coerceAtMost(safeDur)
                if (end - start >= 1.5) {
                    splitCandidates += start to end
                }
            }
        }

        // Deduplicate & keep sorted non-overlapping candidates
        val ordered = mutableListOf<Pair<Double, Double>>()
        for ((s, e) in splitCandidates.sortedBy { it.first }) {
            val cs = s.coerceIn(0.0, safeDur)
            val ce = e.coerceIn(cs, safeDur)
            if (ce - cs < 1.5) continue
            val last = ordered.lastOrNull()
            if (last == null || cs >= last.second - 0.05) {
                ordered += (if (last != null) maxOf(cs, last.second) else cs) to ce
            }
        }
        if (ordered.isEmpty()) {
            return listOf(AiClipPlan(startSec = 0.0, endSec = round3(safeTarget), startZoom = 1.0, endZoom = 1.0))
        }

        // 2. Select cohesive subset spanning hook (beginning), middle beats, and ending CTA
        val selected = mutableListOf<Pair<Double, Double>>()
        val totalAvail = ordered.sumOf { it.second - it.first }
        if (totalAvail <= safeTarget * 1.12) {
            selected += ordered
        } else {
            val targetSegCount = (safeTarget / 4.8).roundToLong().toInt().coerceIn(2, ordered.size)
            val chosenIndices = sortedSetOf<Int>()
            // Always anchor hook (first) and closing (last) when we have >= 2 slots
            chosenIndices += 0
            if (targetSegCount >= 2 && ordered.size > 1) chosenIndices += ordered.lastIndex
            // Distribute remaining picks evenly across the middle
            val remainingSlots = (targetSegCount - chosenIndices.size).coerceAtLeast(0)
            if (remainingSlots > 0 && ordered.size > 2) {
                for (k in 1..remainingSlots) {
                    val idx = ((k.toDouble() / (remainingSlots + 1)) * (ordered.size - 1)).roundToLong().toInt()
                        .coerceIn(1, ordered.lastIndex - 1)
                    chosenIndices += idx
                }
            }
            var accum = 0.0
            for (idx in chosenIndices) {
                val seg = ordered[idx]
                selected += seg
                accum += (seg.second - seg.first)
            }
            // If still short of 90% target, add unused middle segments in chronological order
            if (accum < safeTarget * 0.90) {
                for (idx in ordered.indices) {
                    if (idx in chosenIndices) continue
                    val seg = ordered[idx]
                    val segLen = seg.second - seg.first
                    if (accum + segLen <= safeTarget * 1.15 || accum < safeTarget * 0.85) {
                        chosenIndices += idx
                        accum += segLen
                    }
                    if (accum >= safeTarget * 0.98) break
                }
                selected.clear()
                chosenIndices.forEach { selected += ordered[it] }
            }
            // Trim proportionally from the longest segments if slightly over 108% target
            var curSum = selected.sumOf { it.second - it.first }
            while (curSum > safeTarget * 1.08 && selected.size > 1) {
                val longestIdx = selected.indices.maxByOrNull { selected[it].second - selected[it].first } ?: break
                val (s, e) = selected[longestIdx]
                val len = e - s
                if (len <= 2.2) break
                val excess = curSum - safeTarget
                val trimBy = minOf(excess, len - 2.0)
                val newEnd = (e - trimBy).coerceAtLeast(s + 1.5)
                selected[longestIdx] = s to newEnd
                curSum = selected.sumOf { it.second - it.first }
            }
        }

        // 3. Snap cut boundaries gently toward nearby audio beats & alternate subtle punch-in zooms
        return selected.mapIndexed { idx, (s, e) ->
            val snappedStart = beatTimestampsSec.firstOrNull { kotlin.math.abs(it - s) <= 0.15 }
                ?.coerceIn(0.0, (e - 1.5).coerceAtLeast(0.0)) ?: s
            val snappedEnd = beatTimestampsSec.firstOrNull { kotlin.math.abs(it - e) <= 0.15 }
                ?.coerceIn((snappedStart + 1.5).coerceAtMost(safeDur), safeDur) ?: e
            val punchZoom = if (idx % 2 == 1) 1.12 else 1.0
            AiClipPlan(
                startSec = round3(snappedStart),
                endSec = round3(snappedEnd.coerceAtLeast(snappedStart + 1.5).coerceAtMost(safeDur)),
                speed = 1.0,
                startZoom = punchZoom,
                endZoom = punchZoom,
                transitionIn = if (idx == 0) "none" else "fade",
                fadeInSec = if (idx == 0) 0.12 else 0.08,
                fadeOutSec = if (idx == selected.lastIndex) 0.18 else 0.08
            )
        }
    }

    private fun round3(value: Double): Double =
        String.format(Locale.US, "%.3f", value).toDoubleOrNull() ?: value
}

package com.example.data

import com.example.model.AiEditPlan
import com.example.model.AspectRatioPreset
import com.example.model.EditorAudioTrack
import com.example.model.EditorClip
import com.example.model.EditorColorGrade
import com.example.model.EditorProject
import com.example.model.EditorTextOverlay
import com.example.model.EditorTrack
import com.example.model.EditorTrackType
import java.util.UUID
import kotlin.math.roundToLong

object AiTimelineBuilder {

    /**
     * Translates an AiEditPlan directly onto the active project's editable multi-track timeline:
     * - Individual trimmed video clip segments (with speed, subject-centered offset, and color grade)
     * - Paired audio segments for each cut (linked via linkGroupId)
     * - Editable subtitle overlay blocks on a dedicated subtitle track
     * - Optional background music clip trimmed to match the timeline duration
     */
    fun applyPlanToProject(
        baseProject: EditorProject,
        sourceClip: EditorClip,
        plan: AiEditPlan,
        beatTimestampsSec: List<Double> = emptyList(),
        musicCachePath: String? = null,
        musicUriString: String? = null,
        musicDisplayName: String? = null,
        musicDurationMs: Long = 0L
    ): EditorProject {
        val srcDurationSec = (sourceClip.sourceDurationMs.coerceAtLeast(300L) / 1000.0)
        val snappedClips = if (beatTimestampsSec.isNotEmpty() && srcDurationSec > 0.5) {
            AiFfmpegMapper.snapClipsToBeats(plan.clips, beatTimestampsSec, srcDurationSec)
        } else {
            plan.clips
        }.ifEmpty {
            listOf(com.example.model.AiClipPlan(0.0, srcDurationSec, 0.5, 1.0))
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

        val colorGrade = mapColorPresetToGrade(plan.colorPreset)
        val aspectPreset = when (plan.aspectRatio) {
            "9:16" -> AspectRatioPreset.R_9_16
            "16:9" -> AspectRatioPreset.R_16_9
            "1:1" -> AspectRatioPreset.R_1_1
            else -> baseProject.aspectRatio
        }

        val newClips = mutableListOf<EditorClip>()
        val newAudios = mutableListOf<EditorAudioTrack>()
        var cursorMs = 0L

        snappedClips.forEachIndexed { idx, cut ->
            val trimStartMs = (cut.startSec * 1000.0).roundToLong()
                .coerceIn(0L, (sourceClip.sourceDurationMs - 250L).coerceAtLeast(0L))
            val trimEndMs = (cut.endSec * 1000.0).roundToLong()
                .coerceIn(trimStartMs + 250L, sourceClip.sourceDurationMs.coerceAtLeast(trimStartMs + 250L))
            val speed = cut.speed.toFloat().coerceIn(0.5f, 2.5f)
            val cropOffsetX = ((0.5 - cut.cropCenterX.coerceIn(0.0, 1.0)) * 0.8)
                .toFloat()
                .coerceIn(-0.45f, 0.45f)
            val linkId = if (sourceClip.hasAudio) UUID.randomUUID().toString() else null

            val cutClip = EditorClip(
                trackId = videoTrackId,
                timelineStartMs = cursorMs,
                sourceUriString = sourceClip.sourceUriString,
                cachePath = sourceClip.effectivePlaybackPath,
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
                offsetXFraction = cropOffsetX,
                colorGrade = colorGrade,
                linkGroupId = linkId,
                hasDetachedAudio = sourceClip.hasAudio
            )
            newClips += cutClip

            if (sourceClip.hasAudio && linkId != null) {
                newAudios += EditorAudioTrack(
                    trackId = primaryAudioTrackId,
                    sourceUriString = sourceClip.sourceUriString,
                    cachePath = sourceClip.effectivePlaybackPath,
                    displayName = cutClip.displayName,
                    durationMs = sourceClip.sourceDurationMs,
                    trimStartMs = trimStartMs,
                    trimEndMs = trimEndMs,
                    startOffsetMs = cursorMs,
                    volume = 1f,
                    muted = false,
                    linkGroupId = linkId,
                    speed = speed
                )
            }

            cursorMs = cutClip.timelineEndMs
        }

        val totalTimelineMs = cursorMs.coerceAtLeast(500L)

        // Editable subtitle overlay blocks on dedicated Sub track
        val newSubtitles = plan.captions.mapNotNull { cap ->
            val text = cap.text.trim()
            if (text.isEmpty()) return@mapNotNull null
            val startMs = (cap.startSec * 1000.0).roundToLong().coerceIn(0L, (totalTimelineMs - 250L).coerceAtLeast(0L))
            val endMs = (cap.endSec * 1000.0).roundToLong().coerceIn(startMs + 250L, totalTimelineMs)
            EditorTextOverlay(
                trackId = subtitleTrackId,
                text = text,
                startMs = startMs,
                endMs = endMs,
                normalizedX = 0.5f,
                normalizedY = 0.78f,
                isSubtitle = true
            )
        }

        // Optional background music track added as an editable audio clip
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
            val musicTrimEnd = safeMusicDur.coerceAtMost(totalTimelineMs).coerceAtLeast(250L)
            newAudios += EditorAudioTrack(
                trackId = musicTrackId,
                sourceUriString = musicUriString,
                cachePath = musicCachePath,
                displayName = musicDisplayName ?: "AI Music",
                durationMs = safeMusicDur,
                trimStartMs = 0L,
                trimEndMs = musicTrimEnd,
                startOffsetMs = 0L,
                volume = plan.musicVolume.toFloat().coerceIn(0.05f, 1.0f),
                muted = false
            )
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

    fun mapColorPresetToGrade(colorPreset: String): EditorColorGrade = when (colorPreset.lowercase()) {
        "warm_vintage" -> EditorColorGrade(
            brightness = 0.02f,
            contrast = 1.08f,
            saturation = 0.92f,
            warmth = 0.30f,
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
        else -> EditorColorGrade(presetName = "Original")
    }
}

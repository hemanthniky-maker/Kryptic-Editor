package com.example

import com.example.data.AiPlanValidator
import com.example.data.AiTimelineBuilder
import com.example.data.AiToolExecutor
import com.example.data.EditorExporter
import com.example.data.KeyframeFfmpegCompiler
import com.example.model.AiCaptionPlan
import com.example.model.AiClipPlan
import com.example.model.AiEditOperation
import com.example.model.AiEditPlan
import com.example.model.AiMediaClipDigest
import com.example.model.AnimatableProperty
import com.example.model.AspectRatioPreset
import com.example.model.EasingType
import com.example.model.EditorAudioTrack
import com.example.model.EditorClip
import com.example.model.EditorColorGrade
import com.example.model.EditorProject
import com.example.model.EditorTextOverlay
import com.example.model.EditorTrack
import com.example.model.EditorTrackType
import com.example.model.EditorTransitionType
import com.example.model.HslBandShift
import com.example.model.Keyframe
import com.example.model.SafeZoneGeometry
import com.example.model.SafeZonePreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.math.abs
import kotlin.math.pow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExecutorBuilderExporterFixesTest {

    private fun baseVideoProject(
        clips: List<EditorClip> = emptyList(),
        audioTracks: List<EditorAudioTrack> = emptyList(),
        textOverlays: List<EditorTextOverlay> = emptyList(),
        tracks: List<EditorTrack> = listOf(
            EditorTrack(id = EditorClip.DEFAULT_VIDEO_TRACK_ID, type = EditorTrackType.VIDEO, name = "V1", orderIndex = 0),
            EditorTrack(id = EditorAudioTrack.DEFAULT_AUDIO_TRACK_ID, type = EditorTrackType.AUDIO, name = "A1", orderIndex = 0),
            EditorTrack(id = EditorTextOverlay.DEFAULT_SUBTITLE_TRACK_ID, type = EditorTrackType.TEXT, name = "Sub", orderIndex = 0)
        ),
        aspectRatio: AspectRatioPreset = AspectRatioPreset.R_9_16
    ) = EditorProject(
        id = "proj-test",
        title = "Parity Test",
        aspectRatio = aspectRatio,
        tracks = tracks,
        clips = clips,
        audioTracks = audioTracks,
        textOverlays = textOverlays
    )

    private fun videoClip(
        id: String,
        trackId: String = EditorClip.DEFAULT_VIDEO_TRACK_ID,
        startMs: Long = 0L,
        srcDurMs: Long = 10_000L,
        trimStartMs: Long = 0L,
        trimEndMs: Long = srcDurMs,
        linkGroupId: String? = null,
        hasAudio: Boolean = true,
        volume: Float = 1f,
        width: Int = 1080,
        height: Int = 1920,
        rotationDeg: Int = 0
    ) = EditorClip(
        id = id,
        trackId = trackId,
        timelineStartMs = startMs,
        sourceUriString = "content://media/$id",
        cachePath = "/tmp/$id.mp4",
        displayName = "$id.mp4",
        sourceDurationMs = srcDurMs,
        trimStartMs = trimStartMs,
        trimEndMs = trimEndMs,
        width = width,
        height = height,
        rotationDeg = rotationDeg,
        hasAudio = hasAudio,
        volume = volume,
        linkGroupId = linkGroupId
    )

    @Test
    fun setAudio_honorsClipIndex_doesNotMutateUnlinkedMusic_normalizesAndMirrorsFades() {
        val unlinkedClip = videoClip("c0", startMs = 0L, volume = 0.7f)
        val linkedClip = videoClip("c1", startMs = 10_000L, linkGroupId = "grp1", volume = 0.9f)
        val linkedAudio = EditorAudioTrack(
            id = "a-linked",
            trackId = EditorAudioTrack.DEFAULT_AUDIO_TRACK_ID,
            sourceUriString = "content://media/a-linked",
            cachePath = "/tmp/a.mp4",
            displayName = "Voice",
            durationMs = 10_000L,
            trimStartMs = 0L,
            trimEndMs = 10_000L,
            startOffsetMs = 10_000L,
            volume = 0.9f,
            linkGroupId = "grp1"
        )
        val bgMusic = EditorAudioTrack(
            id = "a-music",
            trackId = EditorAudioTrack.DEFAULT_AUDIO_TRACK_ID,
            sourceUriString = "content://media/music",
            cachePath = "/tmp/music.mp3",
            displayName = "Music",
            durationMs = 20_000L,
            trimStartMs = 0L,
            trimEndMs = 20_000L,
            startOffsetMs = 0L,
            volume = 0.25f,
            duckUnderSpeech = true
        )
        val proj = baseVideoProject(
            clips = listOf(unlinkedClip, linkedClip),
            audioTracks = listOf(linkedAudio, bgMusic)
        )

        // 1) Target unlinked clip by clipIndex=0 with normalizeAudio=true -> music stays untouched!
        val res1 = AiToolExecutor.applyOperationsToProject(
            baseProject = proj,
            operations = listOf(
                AiEditOperation(op = "set_audio", clipIndex = 0, normalizeAudio = true, targetDbfs = -16.0, fadeInSec = 0.4)
            ),
            clipDigests = listOf(
                AiMediaClipDigest(clipId = "c0", displayName = "c0.mp4", timelineStartSec = 0.0, timelineEndSec = 10.0, durationSec = 10.0, hasAudio = true, rmsDbfs = -22.0)
            )
        )
        val updatedC0 = res1.project.clips.first { it.id == "c0" }
        val updatedMusic = res1.project.audioTracks.first { it.id == "a-music" }
        assertEquals(0.25f, updatedMusic.volume, 0.001f)
        assertEquals(0L, updatedMusic.fadeInMs)
        assertTrue("Expected gain boost on c0, got ${updatedC0.volume}", updatedC0.volume > 1.8f)
        assertEquals(400L, updatedC0.fadeInMs)

        // 2) Target linked clip by clipIndex=1 -> fades mirror to linked video clip AND normalize applies even though audioTracks exist
        val res2 = AiToolExecutor.applyOperationsToProject(
            baseProject = proj,
            operations = listOf(
                AiEditOperation(op = "set_audio", clipIndex = 1, normalizeAudio = true, targetDbfs = -16.0, fadeInSec = 0.5, fadeOutSec = 0.6)
            ),
            clipDigests = listOf(
                AiMediaClipDigest(clipId = "c1", displayName = "c1.mp4", timelineStartSec = 10.0, timelineEndSec = 20.0, durationSec = 10.0, hasAudio = true, rmsDbfs = -10.0)
            )
        )
        val updatedC1 = res2.project.clips.first { it.id == "c1" }
        val updatedLinkedA = res2.project.audioTracks.first { it.id == "a-linked" }
        assertEquals(500L, updatedLinkedA.fadeInMs)
        assertEquals(600L, updatedLinkedA.fadeOutMs)
        assertEquals(500L, updatedC1.fadeInMs)
        assertEquals(600L, updatedC1.fadeOutMs)
        assertTrue("Expected gain cut on linked audio, got ${updatedLinkedA.volume}", updatedLinkedA.volume < 0.6f)
        assertEquals(updatedLinkedA.volume, updatedC1.volume, 0.001f)
        assertEquals(0.25f, res2.project.audioTracks.first { it.id == "a-music" }.volume, 0.001f)
    }

    @Test
    fun normalizeAudio_excludesDuckUnderSpeech_andPreservesUnmeasuredCustomVolume() {
        val c0 = videoClip("c0", startMs = 0L, volume = 0.42f) // unmeasured
        val c1 = videoClip("c1", startMs = 10_000L, volume = 1.0f) // measured
        val dialogue = EditorAudioTrack(
            id = "a-dlg",
            trackId = EditorAudioTrack.DEFAULT_AUDIO_TRACK_ID,
            sourceUriString = "content://media/dlg",
            cachePath = "/tmp/dlg.wav",
            displayName = "Dialogue",
            durationMs = 10_000L,
            trimStartMs = 0L,
            trimEndMs = 10_000L,
            volume = 0.65f,
            duckUnderSpeech = false
        )
        val bgm = EditorAudioTrack(
            id = "a-bgm",
            trackId = EditorAudioTrack.DEFAULT_AUDIO_TRACK_ID,
            sourceUriString = "content://media/bgm",
            cachePath = "/tmp/bgm.mp3",
            displayName = "BGM",
            durationMs = 15_000L,
            trimStartMs = 0L,
            trimEndMs = 15_000L,
            volume = 0.22f,
            duckUnderSpeech = true
        )
        val proj = baseVideoProject(clips = listOf(c0, c1), audioTracks = listOf(dialogue, bgm))
        val res = AiToolExecutor.applyOperationsToProject(
            baseProject = proj,
            operations = listOf(AiEditOperation(op = "normalize_audio", clipId = "all", targetDbfs = -16.0)),
            clipDigests = listOf(
                AiMediaClipDigest(clipId = "c1", displayName = "c1.mp4", timelineStartSec = 10.0, timelineEndSec = 20.0, durationSec = 10.0, hasAudio = true, rmsDbfs = -22.0)
            )
        )
        assertEquals(0.42f, res.project.clips.first { it.id == "c0" }.volume, 0.001f)
        assertTrue(res.project.clips.first { it.id == "c1" }.volume > 1.8f)
        assertEquals(0.65f, res.project.audioTracks.first { it.id == "a-dlg" }.volume, 0.001f)
        assertEquals(0.22f, res.project.audioTracks.first { it.id == "a-bgm" }.volume, 0.001f)
    }

    @Test
    fun reverseClip_resetsTrimForTrimmedFile_andReversesLinkedAudioKeyframes() {
        val tmpRev = File.createTempFile("rev_test_", ".mp4").apply { writeBytes(ByteArray(32)) }
        try {
            val clip = videoClip(
                id = "c0",
                srcDurMs = 10_000L,
                trimStartMs = 2_000L,
                trimEndMs = 6_000L,
                linkGroupId = "grp-r"
            )
            val linkedAud = EditorAudioTrack(
                id = "a-r",
                trackId = EditorAudioTrack.DEFAULT_AUDIO_TRACK_ID,
                sourceUriString = "content://media/c0",
                cachePath = "/tmp/c0.mp4",
                displayName = "c0 audio",
                durationMs = 10_000L,
                trimStartMs = 2_000L,
                trimEndMs = 6_000L,
                linkGroupId = "grp-r",
                keyframes = mapOf(
                    AnimatableProperty.AUDIO_VOLUME to listOf(
                        Keyframe(timeOffsetSec = 0.5, value = 0.2f),
                        Keyframe(timeOffsetSec = 3.0, value = 1.0f)
                    )
                )
            )
            val proj = baseVideoProject(clips = listOf(clip), audioTracks = listOf(linkedAud))
            val res = AiToolExecutor.applyOperationsToProject(
                baseProject = proj,
                operations = listOf(AiEditOperation(op = "reverse_clip", clipId = "c0", reverse = true)),
                reverseClipResolver = { tmpRev.absolutePath }
            )
            val rc = res.project.clips.first()
            val ra = res.project.audioTracks.first()
            assertTrue(rc.isReversed)
            assertEquals(0L, rc.trimStartMs)
            assertEquals(4_000L, rc.trimEndMs)
            assertEquals(4_000L, rc.sourceDurationMs)
            assertEquals(0L, ra.trimStartMs)
            assertEquals(4_000L, ra.trimEndMs)
            assertEquals(4_000L, ra.durationMs)
            val kfs = ra.keyframes[AnimatableProperty.AUDIO_VOLUME]!!
            assertEquals(1.0, kfs[0].timeOffsetSec, 0.01) // 4.0 - 3.0
            assertEquals(3.5, kfs[1].timeOffsetSec, 0.01) // 4.0 - 0.5
        } finally {
            tmpRev.delete()
        }
    }

    @Test
    fun unknownMotionAndColorPresets_areSkippedWithoutWipingExistingState() {
        val facePanX = listOf(Keyframe(timeOffsetSec = 0.0, value = 0.05f), Keyframe(timeOffsetSec = 2.0, value = -0.04f))
        val existingGrade = EditorColorGrade(brightness = 0.12f, contrast = 1.25f, presetName = "Custom")
        val clip = videoClip("c0").copy(
            keyframes = mapOf(
                AnimatableProperty.SCALE to listOf(Keyframe(timeOffsetSec = 0.0, value = 1.15f), Keyframe(timeOffsetSec = 2.0, value = 1.3f)),
                AnimatableProperty.POSITION_X to facePanX
            ),
            colorGrade = existingGrade
        )
        val proj = baseVideoProject(clips = listOf(clip))
        val res = AiToolExecutor.applyOperationsToProject(
            baseProject = proj,
            operations = listOf(
                AiEditOperation(op = "apply_motion_preset", clipId = "c0", motionPreset = "super_wobble_xyz"),
                AiEditOperation(op = "set_color", clipId = "c0", colorPreset = "neon_cyber_999")
            )
        )
        assertEquals(0, res.appliedCount)
        assertEquals(2, res.skippedCount)
        val after = res.project.clips.first()
        assertEquals(existingGrade, after.colorGrade)
        assertEquals(2, after.keyframes[AnimatableProperty.SCALE]?.size)
        assertEquals(facePanX, after.keyframes[AnimatableProperty.POSITION_X])

        // impact_shake preserves existing POSITION_X face-pan keyframes!
        val shakeRes = AiToolExecutor.applyOperationsToProject(
            baseProject = proj,
            operations = listOf(
                AiEditOperation(op = "apply_motion_preset", clipId = "c0", motionPreset = "impact_shake", shakeIntensity = 1.0)
            )
        )
        val shaken = shakeRes.project.clips.first()
        assertEquals(facePanX, shaken.keyframes[AnimatableProperty.POSITION_X])
        val peakScale = shaken.keyframes[AnimatableProperty.SCALE]!!.maxOf { it.value }
        assertTrue("Expected shake scale boost > 1.097x, got $peakScale", peakScale > 1.097f)
    }

    @Test
    fun batchIndices_deleteDoesNotFallBack_addKeyframeStrictAndAllSupported() {
        val c0 = videoClip("c0", startMs = 0L)
        val c1 = videoClip("c1", startMs = 10_000L)
        val proj = baseVideoProject(clips = listOf(c0, c1))

        val res = AiToolExecutor.applyOperationsToProject(
            baseProject = proj,
            operations = listOf(
                AiEditOperation(op = "delete_clip", clipId = "c0"),
                // Must NOT silently fall back to c1 after c0 was deleted!
                AiEditOperation(op = "set_color", clipIndex = 0, colorPreset = "noir"),
                // Missing clipId must NOT fall back to clip 0 in add_keyframe
                AiEditOperation(op = "add_keyframe", clipId = "does-not-exist", property = "scale", value = 1.4, timeOffsetSec = 1.0),
                // clipId="all" works on remaining unlocked clips
                AiEditOperation(op = "add_keyframe", clipId = "all", property = "scale", value = 1.25, timeOffsetSec = 1.5)
            )
        )
        assertEquals(1, res.project.clips.size)
        val onlyClip = res.project.clips.first()
        assertEquals("c1", onlyClip.id)
        assertEquals("Original", onlyClip.colorGrade.presetName)
        assertEquals(1, onlyClip.keyframes[AnimatableProperty.SCALE]?.size)
        assertEquals(1.25f, onlyClip.keyframes[AnimatableProperty.SCALE]!!.first().value, 0.001f)
        assertEquals(2, res.skippedCount)
    }

    @Test
    fun detachAudio_setsHasDetachedAudio_andMoveToTrackMatchesByIdAndSyncsAudio() {
        val v2Track = EditorTrack(id = "track_v2", type = EditorTrackType.VIDEO, name = "V2", orderIndex = 1)
        val c0 = videoClip("c0", startMs = 0L, hasAudio = true)
        val broll1 = videoClip("b1", trackId = "track_v2", startMs = 1_000L, srcDurMs = 5_000L)
        val broll2 = videoClip("b2", trackId = "track_v2", startMs = 7_000L, srcDurMs = 5_000L)
        val proj = baseVideoProject(
            tracks = listOf(
                EditorTrack(id = EditorClip.DEFAULT_VIDEO_TRACK_ID, type = EditorTrackType.VIDEO, name = "V1", orderIndex = 0),
                v2Track,
                EditorTrack(id = EditorAudioTrack.DEFAULT_AUDIO_TRACK_ID, type = EditorTrackType.AUDIO, name = "A1", orderIndex = 0)
            ),
            clips = listOf(c0, broll1, broll2)
        )

        // detach_audio sets hasDetachedAudio=true
        val detached = AiToolExecutor.applyOperationsToProject(
            baseProject = proj,
            operations = listOf(AiEditOperation(op = "detach_audio", clipId = "c0"))
        )
        val c0Detached = detached.project.clips.first { it.id == "c0" }
        assertTrue(c0Detached.hasDetachedAudio)
        assertTrue(c0Detached.muted)

        // move_to_track matching by track ID ("track_v2") must not create a duplicate track, and must sync linked audio!
        val moved = AiToolExecutor.applyOperationsToProject(
            baseProject = detached.project,
            operations = listOf(
                AiEditOperation(op = "place_broll", clipId = "c0", targetTrack = "track_v2", timelineStartSec = 2.0, muteBroll = true)
            )
        )
        assertEquals(2, moved.project.videoTracks.size)
        val movedAud = moved.project.audioTracks.first { it.linkGroupId == c0Detached.linkGroupId }
        assertTrue(movedAud.muted)
        assertEquals(2_000L, movedAud.startOffsetMs)

        // Trimming a single V2 overlay must NOT ripple b2
        val trimmed = AiToolExecutor.applyOperationsToProject(
            baseProject = proj,
            operations = listOf(AiEditOperation(op = "trim_clip", clipId = "b1", trimStartSec = 0.0, trimEndSec = 3.0))
        )
        assertEquals(7_000L, trimmed.project.clips.first { it.id == "b2" }.timelineStartMs)
    }

    @Test
    fun safeZoneClamp_matchesSafeZoneGeometryAcrossAspectRatios() {
        val insets16x9 = SafeZoneGeometry.computeInsets(SafeZonePreset.UNIVERSAL, AspectRatioPreset.R_16_9, 1920, 1080)!!
        val (x, y) = AiToolExecutor.clampNormalizedInsideSafeZone(0.99f, 0.99f, SafeZonePreset.UNIVERSAL, AspectRatioPreset.R_16_9, 1920, 1080)
        assertEquals(1f - insets16x9.rightFrac, x, 0.001f)
        assertEquals(1f - insets16x9.bottomFrac, y, 0.001f)
    }

    @Test
    fun validator_freezeFrameAccountsForTwoNewClipsOnMidClipSplit() {
        val c0 = videoClip("c0", startMs = 0L, srcDurMs = 10_000L)
        val proj = baseVideoProject(clips = listOf(c0))
        val validation = AiPlanValidator.validate(
            project = proj,
            operations = listOf(
                AiEditOperation(op = "freeze_frame", clipId = "c0", atTimelineSec = 4.0, durationSec = 1.5),
                AiEditOperation(op = "set_color", clipIndex = 2, colorPreset = "noir"), // rightPart -> valid
                AiEditOperation(op = "set_color", clipIndex = 3, colorPreset = "noir")  // out of range -> rejected
            )
        )
        assertEquals(2, validation.validOps.size)
        assertEquals(1, validation.issues.count { it.wasSkipped })
    }

    @Test
    fun timelineBuilder_preservesHookOrder_preventsMotionMerge_rotatesStageRatio_loopsMusic_andHighlightWords() {
        // Hook clip from end of video placed FIRST must stay first!
        val cuts = listOf(
            AiClipPlan(startSec = 8.0, endSec = 10.0, cropCenterX = 0.5, speed = 1.0, motionPreset = "punch_zoom"),
            AiClipPlan(startSec = 0.0, endSec = 2.0, cropCenterX = 0.5, speed = 1.0, startZoom = 1.0, endZoom = 1.0),
            AiClipPlan(startSec = 2.05, endSec = 4.0, cropCenterX = 0.5, speed = 1.0, startZoom = 1.0, endZoom = 1.2)
        )
        val smoothed = AiTimelineBuilder.smoothAndPadCuts(cuts, emptyList(), 12.0)
        assertEquals("Hook order must be preserved", 3, smoothed.size)
        assertTrue(smoothed[0].startSec > smoothed[1].startSec)

        // highlightWords preserved in remapSourceCaptionsForPlan
        val remapped = AiTimelineBuilder.remapSourceCaptionsForPlan(
            captions = listOf(AiCaptionPlan(0.5, 1.8, "Watch this now", speaker = 1, highlightWords = listOf("Watch"))),
            cuts = listOf(AiClipPlan(0.0, 2.0, 0.5, 1.0))
        )
        assertEquals(listOf("Watch"), remapped.first().highlightWords)

        // Rotated clip stage ratio + musicVolume == 0.0 allowed + clip flags preserved
        val rotatedClip = videoClip("c0", width = 1920, height = 1080, rotationDeg = 90).copy(
            flipH = true,
            flipV = false,
            isReversed = true,
            reversedCachePath = "/tmp/c0_rev.mp4"
        )
        val proj = baseVideoProject(clips = listOf(rotatedClip), aspectRatio = AspectRatioPreset.ORIGINAL)
        val zeroMusicProj = AiTimelineBuilder.applyPlanToProject(
            baseProject = proj,
            sourceClip = rotatedClip,
            plan = AiEditPlan(
                clips = listOf(AiClipPlan(0.0, 8.0, 0.5, 1.0, endZoom = 1.15, motionPreset = "punch_zoom")),
                aspectRatio = "original",
                musicVolume = 0.0
            ),
            musicCachePath = "/tmp/m.mp3",
            musicUriString = "content://media/m",
            musicDurationMs = 3_000L
        )
        val rebuiltClip = zeroMusicProj.clips.first()
        assertEquals(90, rebuiltClip.rotationDeg)
        assertTrue(rebuiltClip.flipH)
        assertTrue(rebuiltClip.isReversed)
        assertEquals("/tmp/c0_rev.mp4", rebuiltClip.reversedCachePath)
        assertTrue("motionPreset punch_zoom should override auto endZoom", rebuiltClip.keyframes[AnimatableProperty.SCALE]!!.first().value > 1.1f)
        assertTrue("musicVolume=0.0 must not force 0.05f music track", zeroMusicProj.audioTracks.none { it.displayName == "AI Music" || it.cachePath == "/tmp/m.mp3" })

        // Short background music loops to cover timeline duration
        val loopMusicProj = AiTimelineBuilder.applyPlanToProject(
            baseProject = proj,
            sourceClip = rotatedClip,
            plan = AiEditPlan(
                clips = listOf(AiClipPlan(0.0, 8.0, 0.5, 1.0)),
                aspectRatio = "9:16",
                musicVolume = 0.2
            ),
            musicCachePath = "/tmp/m.mp3",
            musicUriString = "content://media/m",
            musicDurationMs = 3_000L
        )
        val musicSegs = loopMusicProj.audioTracks.filter { it.cachePath == "/tmp/m.mp3" }
        assertTrue("Expected looped music segments, got ${musicSegs.size}", musicSegs.size >= 3)

        // Neutral override in buildColorGradeFromPlan resets teal_orange warmth to 0f
        val overridden = AiTimelineBuilder.buildColorGradeFromPlan(
            plan = AiEditPlan(colorPreset = "teal_orange", warmth = 0.0),
            overrideToNeutralFields = setOf("warmth")
        )
        assertEquals(0f, overridden.warmth, 0.001f)
    }

    @Test
    fun exporterAndKeyframeCompiler_parityFixesHold() {
        // 1) opacity=0f stays 0.000 (not clamped to 0.05f)
        val transparentClip = videoClip("c0").copy(opacity = 0f)
        val opChain = EditorExporter.buildTimelineVideoFilterChain(transparentClip, 1080, 1920, 30, "0.000")
        assertTrue("Expected aa=0.000, got $opChain", opChain.contains("colorchannelmixer=aa=0.000"))

        // 2) ZOOM transition scales before overlay without unsafe crop=w=outW:h=outH
        val zoomClip = videoClip("c0").copy(
            scale = 0.8f,
            fillAspectFrame = false,
            transitionInType = EditorTransitionType.ZOOM,
            transitionInDurationMs = 400L
        )
        val zoomChain = EditorExporter.buildTimelineVideoFilterChain(zoomClip, 1080, 1920, 30, "0.000")
        assertTrue(zoomChain.contains("1.35-0.35*min(1,t/"))
        assertFalse("Must not crop to fixed outW when iw < outW", zoomChain.contains("crop=w=1080:h=1920"))

        // 3) WIPE_LEFT multiplies wipe mask with existing clip alpha
        val wipeParts = EditorExporter.buildWipeLeftFilterParts(
            idx = 0, outW = 1080, outH = 1920, renderFps = 30, clipDurSec = "3.000",
            startSec = "0.000", endSec = "3.000", td = "0.400", xExpr = "0", yExpr = "0",
            vLabel = "vc0", currentVLabel = "vbase", vOutLabel = "vcomp0"
        ).joinToString(";")
        assertTrue(wipeParts.contains("alphaextract"))
        assertTrue(wipeParts.contains("blend=all_mode=multiply"))
        assertTrue(wipeParts.contains("alphamerge"))

        // 4) 8-band HSL divides by non-neutral band count & uses additive saturation; warmth/tint covers rs/rm/rh
        val bands = List(HslBandShift.BAND_COUNT) { i -> if (i == 0) HslBandShift(hue = 0.5f, saturation = 0.5f) else HslBandShift() }
        val hslClip = videoClip("c0").copy(colorGrade = EditorColorGrade(saturation = 1.0f, warmth = 0.5f, hslBands = bands))
        val hslChain = EditorExporter.buildTimelineVideoFilterChain(hslClip, 1080, 1920, 30, "0.000")
        assertTrue("Expected additive saturation ~1.225, got $hslChain", hslChain.contains("s=1.225"))
        assertTrue("Expected midtone/highlight colorbalance, got $hslChain", hslChain.contains(":rm=") && hslChain.contains(":rh="))

        // 5) KeyframeFfmpegCompiler negative timeShiftSec produces (t+1.5) instead of (t--1.5)
        val expr = KeyframeFfmpegCompiler.compileExpression(
            keyframes = listOf(
                Keyframe(timeOffsetSec = 0.0, value = 0f, easing = EasingType.EASE_IN),
                Keyframe(timeOffsetSec = 2.0, value = 1f, easing = EasingType.EASE_IN)
            ),
            defaultValue = 0f,
            timeVar = "t",
            timeShiftSec = -1.5
        )
        assertTrue("Expected (t+1.5), got $expr", expr.contains("(t+1.5)"))
        assertFalse(expr.contains("--"))

        // 6) Verify FFmpeg easing approximations match preview cubic-bezier curves within 0.015 across [0, 1]
        for (step in 0..20) {
            val u = step / 20.0
            val easeInApprox = u.pow(1.68)
            val easeOutApprox = 1.0 - (1.0 - u).pow(1.68)
            val easeInOutApprox = if (u < 0.5) 2.0 * u * u else 1.0 - 2.0 * (1.0 - u) * (1.0 - u)
            assertTrue("EASE_IN mismatch at $u", abs(easeInApprox - EasingType.EASE_IN.apply(u)) < 0.015)
            assertTrue("EASE_OUT mismatch at $u", abs(easeOutApprox - EasingType.EASE_OUT.apply(u)) < 0.015)
            assertTrue("EASE_IN_OUT mismatch at $u", abs(easeInOutApprox - EasingType.EASE_IN_OUT.apply(u)) < 0.015)
        }
        assertNotNull(AiToolExecutor.parseAspectRatioPreset("9:16"))
    }
}

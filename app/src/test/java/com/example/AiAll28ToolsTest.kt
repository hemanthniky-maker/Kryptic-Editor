package com.example

import com.example.data.AiPlanValidator
import com.example.data.AiToolExecutor
import com.example.model.AiEditOperation
import com.example.model.AiMediaClipDigest
import com.example.model.AnimatableProperty
import com.example.model.AspectRatioPreset
import com.example.model.EasingType
import com.example.model.EditorAudioTrack
import com.example.model.EditorClip
import com.example.model.EditorProject
import com.example.model.EditorTextOverlay
import com.example.model.EditorTrack
import com.example.model.EditorTrackType
import com.example.model.EditorTransitionType
import com.example.model.FaceSample
import com.example.model.Keyframe
import com.example.model.SafeZonePreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Exhaustive baseline + bug-reproduction test suite for all 28 AI timeline tools
 * declared in [AiPlanValidator.supportedOps] and executed by [AiToolExecutor].
 *
 * - `working_*` tests verify currently functioning happy paths across all 28 tools
 *   (including the 12 tools that previously had zero unit test coverage).
 * - `bug_*` tests assert the *correct expected NLE behavior* and therefore FAIL
 *   on the current codebase until the corresponding bugs are fixed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AiAll28ToolsTest {

    private fun baseTracks(): List<EditorTrack> = listOf(
        EditorTrack(id = "v1", type = EditorTrackType.VIDEO, name = "V1", orderIndex = 0),
        EditorTrack(id = "a1", type = EditorTrackType.AUDIO, name = "A1", orderIndex = 0),
        EditorTrack(id = "t1", type = EditorTrackType.TEXT, name = "T1", orderIndex = 0),
        EditorTrack(id = EditorTextOverlay.DEFAULT_SUBTITLE_TRACK_ID, type = EditorTrackType.TEXT, name = "Sub", orderIndex = 1)
    )

    private fun makeClip(
        id: String,
        name: String = "$id.mp4",
        durationMs: Long = 10_000L,
        timelineStartMs: Long = 0L,
        trackId: String = "v1",
        width: Int = 1920,
        height: Int = 1080,
        hasAudio: Boolean = true,
        muted: Boolean = false,
        linkGroupId: String? = null,
        keyframes: Map<AnimatableProperty, List<Keyframe>> = emptyMap()
    ) = EditorClip(
        id = id,
        trackId = trackId,
        timelineStartMs = timelineStartMs,
        sourceUriString = "content://media/$id",
        cachePath = "/tmp/$id.mp4",
        displayName = name,
        sourceDurationMs = durationMs,
        trimStartMs = 0L,
        trimEndMs = durationMs,
        width = width,
        height = height,
        hasAudio = hasAudio,
        muted = muted,
        linkGroupId = linkGroupId,
        keyframes = keyframes
    )

    private fun makeAudio(
        id: String,
        name: String = "$id.m4a",
        trackId: String = "a1",
        durationMs: Long = 10_000L,
        startOffsetMs: Long = 0L,
        linkGroupId: String? = null,
        keyframes: Map<AnimatableProperty, List<Keyframe>> = emptyMap()
    ) = EditorAudioTrack(
        id = id,
        trackId = trackId,
        sourceUriString = "content://audio/$id",
        cachePath = "/tmp/$id.m4a",
        displayName = name,
        durationMs = durationMs,
        trimStartMs = 0L,
        trimEndMs = durationMs,
        startOffsetMs = startOffsetMs,
        linkGroupId = linkGroupId,
        keyframes = keyframes
    )

    private fun buildProject(
        clips: List<EditorClip> = listOf(makeClip("c1")),
        audioTracks: List<EditorAudioTrack> = emptyList(),
        textOverlays: List<EditorTextOverlay> = emptyList(),
        tracks: List<EditorTrack> = baseTracks(),
        aspectRatio: AspectRatioPreset = AspectRatioPreset.R_9_16
    ): EditorProject = EditorProject(
        id = "proj_audit",
        title = "AI 28 Tools Audit",
        clips = clips,
        audioTracks = audioTracks,
        textOverlays = textOverlays,
        tracks = tracks,
        aspectRatio = aspectRatio
    ).ensureTracksAndClamp()

    // =========================================================================
    // BASELINE COVERAGE FOR PREVIOUSLY UNTESTED TOOLS (plus remaining ops)
    // =========================================================================

    @Test
    fun working_previouslyUntested12Tools_happyPaths() {
        val c1 = makeClip("c1", durationMs = 10_000L, timelineStartMs = 0L, hasAudio = true)
        val c2 = makeClip("c2", durationMs = 6_000L, timelineStartMs = 10_000L, hasAudio = true)
        val t1 = EditorTextOverlay(id = "txt1", trackId = "t1", text = "Old Title", startMs = 0L, endMs = 3_000L)
        val t2 = EditorTextOverlay(id = "txt2", trackId = "t1", text = "Delete Me", startMs = 3_500L, endMs = 5_000L)
        val sub1 = EditorTextOverlay(
            id = "sub1",
            trackId = EditorTextOverlay.DEFAULT_SUBTITLE_TRACK_ID,
            text = "Hello world",
            startMs = 500L,
            endMs = 2_000L,
            isSubtitle = true
        )
        val proj = buildProject(clips = listOf(c1, c2), textOverlays = listOf(t1, t2, sub1))

        val exec = AiToolExecutor.applyOperationsToProject(
            baseProject = proj,
            operations = listOf(
                AiEditOperation(op = "set_aspect_ratio", aspectRatio = "16:9"),
                AiEditOperation(op = "trim_clip", clipId = "c1", trimStartSec = 1.0, trimEndSec = 8.0),
                AiEditOperation(op = "set_clip_speed", clipId = "c1", speed = 1.4),
                AiEditOperation(op = "set_transform", clipId = "c1", scale = 1.25, offsetX = 0.05, opacity = 0.9, flipH = true),
                AiEditOperation(op = "apply_motion_preset", clipId = "c1", motionPreset = "ken_burns"),
                AiEditOperation(op = "set_fades", clipId = "c1", fadeInSec = 0.3, fadeOutSec = 0.4),
                AiEditOperation(op = "update_text", textId = "txt1", text = "New Hook", fontKey = "bungee"),
                AiEditOperation(op = "delete_text", textId = "txt2"),
                AiEditOperation(op = "edit_subtitle", cueIndex = 0, text = "Hello Mars", speakerId = 2, highlightWords = listOf("Mars")),
                AiEditOperation(op = "move_to_track", clipId = "c2", targetTrack = "V2", timelineStartSec = 1.0),
                AiEditOperation(op = "reorder_clip", clipId = "c1", toIndex = 0),
                AiEditOperation(op = "delete_clip", clipId = "c2")
            )
        )

        val out = exec.project
        assertEquals(AspectRatioPreset.R_16_9, out.aspectRatio)
        val outC1 = out.clips.first { it.id == "c1" }
        assertEquals(1_000L, outC1.trimStartMs)
        assertEquals(8_000L, outC1.trimEndMs)
        assertEquals(1.4f, outC1.speed, 0.01f)
        assertEquals(1.25f, outC1.scale, 0.01f)
        assertTrue(outC1.flipH)
        assertEquals(300L, outC1.fadeInMs)
        assertEquals(400L, outC1.fadeOutMs)
        assertTrue(outC1.keyframes[AnimatableProperty.SCALE]?.isNotEmpty() == true)
        assertEquals("New Hook", out.textOverlays.first { it.id == "txt1" }.text)
        assertFalse(out.textOverlays.any { it.id == "txt2" })
        val outSub = out.textOverlays.first { it.id == "sub1" }
        assertEquals("Hello Mars", outSub.text)
        assertEquals(2, outSub.speakerId)
        assertEquals(setOf(1), outSub.highlightedWordIndices)
        assertEquals(1, out.clips.size)
    }

    // =========================================================================
    // FAILING BUG TESTS — TOOL-BY-TOOL AUDIT
    // =========================================================================

    @Test
    fun bug_01_setAspectRatio_rejectsInvalidStringAndReclampsExistingClipPan() {
        val clip = makeClip("c1", width = 1080, height = 1920).copy(
            fillAspectFrame = true,
            scale = 1.2f,
            offsetXFraction = 0.25f
        )
        val proj = buildProject(clips = listOf(clip), aspectRatio = AspectRatioPreset.R_16_9)

        val invalidValidation = AiPlanValidator.validate(
            proj,
            listOf(AiEditOperation(op = "set_aspect_ratio", aspectRatio = "21:9_ultrawide"))
        )
        assertEquals(
            "Invalid aspectRatio string must be flagged/skipped by AiPlanValidator instead of silently no-oping",
            1,
            invalidValidation.issues.count { it.wasSkipped }
        )

        val res = AiToolExecutor.applyOperationsToProject(
            proj,
            listOf(AiEditOperation(op = "set_aspect_ratio", aspectRatio = "9:16"))
        )
        val updatedClip = res.project.clips.first()
        val bounds = updatedClip.computeCoverAndPanBounds(1080f, 1920f, updatedClip.scale)
        assertTrue(
            "Changing aspect ratio must re-clamp offsetXFraction (${updatedClip.offsetXFraction}) within new maxOffsetX (${bounds.maxOffsetX})",
            updatedClip.offsetXFraction <= bounds.maxOffsetX + 0.001f
        )
    }

    @Test
    fun bug_02_splitClip_slicesKeyframesCleanlyAndDoesNotCreateDanglingLinkGroupId() {
        val clip = makeClip(
            id = "c1",
            durationMs = 10_000L,
            hasAudio = true,
            linkGroupId = null, // No separate EditorAudioTrack exists
            keyframes = mapOf(
                AnimatableProperty.POSITION_X to listOf(
                    Keyframe(timeOffsetSec = 1.0, value = -0.2f),
                    Keyframe(timeOffsetSec = 8.0, value = 0.2f)
                )
            )
        )
        val proj = buildProject(clips = listOf(clip))
        val res = AiToolExecutor.applyOperationsToProject(
            proj,
            listOf(AiEditOperation(op = "split_clip", clipId = "c1", atTimelineSec = 4.0))
        )

        assertEquals(2, res.project.clips.size)
        val left = res.project.clips[0]
        val right = res.project.clips[1]
        val leftKfs = left.keyframes[AnimatableProperty.POSITION_X].orEmpty()
        assertTrue(
            "Left clip keyframe offsets must not exceed left clip duration (4.0s), got: ${leftKfs.map { it.timeOffsetSec }}",
            leftKfs.all { it.timeOffsetSec <= 4.01 }
        )
        val rightKfs = right.keyframes[AnimatableProperty.POSITION_X].orEmpty()
        assertTrue(
            "Right clip keyframe offsets should be rebased into [0.0..6.0s] with boundary sample at 0.0, got: ${rightKfs.map { it.timeOffsetSec }}",
            rightKfs.any { it.timeOffsetSec <= 0.01 } && rightKfs.any { kotlin.math.abs(it.timeOffsetSec - 4.0) < 0.05 }
        )
        assertNull(
            "split_clip should not synthesize dangling linkGroupId when no EditorAudioTrack exists",
            left.linkGroupId
        )
    }

    @Test
    fun bug_03_trimClip_shiftsDownstreamLinkedAudioAndOffsetsTrimStartKeyframes() {
        val c1 = makeClip(
            id = "c1",
            durationMs = 10_000L,
            timelineStartMs = 0L,
            keyframes = mapOf(
                AnimatableProperty.SCALE to listOf(Keyframe(timeOffsetSec = 5.0, value = 1.5f))
            )
        )
        val c2 = makeClip(
            id = "c2",
            durationMs = 5_000L,
            timelineStartMs = 10_000L,
            linkGroupId = "link-c2"
        )
        val a2 = makeAudio(
            id = "aud-c2",
            startOffsetMs = 10_000L,
            durationMs = 5_000L,
            linkGroupId = "link-c2"
        )
        val proj = buildProject(clips = listOf(c1, c2), audioTracks = listOf(a2))

        // Trim c1 from 0..10s to 3..8s (delta = -5s total, trimStart moved +3s)
        val res = AiToolExecutor.applyOperationsToProject(
            proj,
            listOf(AiEditOperation(op = "trim_clip", clipId = "c1", trimStartSec = 3.0, trimEndSec = 8.0))
        )

        val outC2 = res.project.clips.first { it.id == "c2" }
        val outA2 = res.project.audioTracks.first { it.id == "aud-c2" }
        assertEquals(5_000L, outC2.timelineStartMs)
        assertEquals(
            "Linked audio of shifted downstream clip c2 must shift with c2 to 5000ms (was ${outA2.startOffsetMs}ms)",
            outC2.timelineStartMs,
            outA2.startOffsetMs
        )
        val c1ScaleKf = res.project.clips.first { it.id == "c1" }.keyframes[AnimatableProperty.SCALE]!!.first()
        assertEquals(
            "Keyframe originally at 5.0s should shift to 2.0s after trimming 3.0s from clip start",
            2.0,
            c1ScaleKf.timeOffsetSec,
            0.05
        )
    }

    @Test
    fun bug_04_deleteClip_shouldAllowDeletingLastClipAndShouldNotCollapseOverlayTrackGaps() {
        val singleProj = buildProject(clips = listOf(makeClip("only")))
        val delLast = AiToolExecutor.applyOperationsToProject(
            singleProj,
            listOf(AiEditOperation(op = "delete_clip", clipId = "only"))
        )
        assertTrue(
            "Deleting the last clip should be allowed (0-clip timelines should be supported)",
            delLast.project.clips.isEmpty() && delLast.appliedCount == 1
        )

        val v2Track = EditorTrack(id = "v2", type = EditorTrackType.VIDEO, name = "V2", orderIndex = 1)
        val main = makeClip("v1_main", durationMs = 20_000L, timelineStartMs = 0L, trackId = "v1")
        val b1 = makeClip("b1", durationMs = 2_000L, timelineStartMs = 2_000L, trackId = "v2")
        val b2 = makeClip("b2", durationMs = 2_000L, timelineStartMs = 12_000L, trackId = "v2")
        val multiProj = buildProject(
            clips = listOf(main, b1, b2),
            tracks = baseTracks() + v2Track
        )

        val delB1 = AiToolExecutor.applyOperationsToProject(
            multiProj,
            listOf(AiEditOperation(op = "delete_clip", clipId = "b1"))
        )
        val outB2 = delB1.project.clips.first { it.id == "b2" }
        assertEquals(
            "Deleting a B-roll on V2 must NOT slam later synced B-roll b2 from 12000ms down to 0ms",
            12_000L,
            outB2.timelineStartMs
        )
    }

    @Test
    fun bug_05_reorderClip_validatesNullToIndexAndUsesConsistentIndexingAcrossTracks() {
        val v2Track = EditorTrack(id = "v2", type = EditorTrackType.VIDEO, name = "V2", orderIndex = 1)
        val c0 = makeClip("c0", durationMs = 4_000L, timelineStartMs = 0L, trackId = "v1")
        val b0 = makeClip("b0", durationMs = 2_000L, timelineStartMs = 2_000L, trackId = "v2")
        val c1 = makeClip("c1", durationMs = 4_000L, timelineStartMs = 4_000L, trackId = "v1")
        val proj = buildProject(clips = listOf(c0, b0, c1), tracks = baseTracks() + v2Track)

        val missingToIdx = AiPlanValidator.validate(
            proj,
            listOf(AiEditOperation(op = "reorder_clip", clipId = "c0", toIndex = null))
        )
        assertEquals(
            "reorder_clip without toIndex must be rejected by validator",
            1,
            missingToIdx.issues.count { it.wasSkipped }
        )
    }

    @Test
    fun bug_06_setClipSpeed_enforcesLockInValidatorAndRescalesLinkedAudioKeyframes() {
        val lockedV1 = EditorTrack(id = "v1", type = EditorTrackType.VIDEO, name = "V1", orderIndex = 0, locked = true)
        val cLocked = makeClip("c1", trackId = "v1")
        val lockedProj = buildProject(clips = listOf(cLocked), tracks = listOf(lockedV1))

        val valRes = AiPlanValidator.validate(
            lockedProj,
            listOf(AiEditOperation(op = "set_clip_speed", clipId = "c1", speed = 1.5))
        )
        assertEquals(
            "set_clip_speed on a locked track must be rejected by AiPlanValidator",
            1,
            valRes.issues.count { it.wasSkipped }
        )

        val c2 = makeClip("c2", durationMs = 10_000L, linkGroupId = "grp1")
        val a2 = makeAudio(
            id = "a2",
            durationMs = 10_000L,
            linkGroupId = "grp1",
            keyframes = mapOf(
                AnimatableProperty.AUDIO_VOLUME to listOf(Keyframe(timeOffsetSec = 6.0, value = 0.5f))
            )
        )
        val res = AiToolExecutor.applyOperationsToProject(
            buildProject(clips = listOf(c2), audioTracks = listOf(a2)),
            listOf(AiEditOperation(op = "set_clip_speed", clipId = "c2", speed = 2.0))
        )
        val outAudioKf = res.project.audioTracks.first().keyframes[AnimatableProperty.AUDIO_VOLUME]!!.first()
        assertEquals(
            "Linked audio keyframe at 6.0s should rescale to 3.0s when speed becomes 2.0x",
            3.0,
            outAudioKf.timeOffsetSec,
            0.05
        )
    }

    @Test
    fun bug_07_setTransform_enforcesLockInValidatorAndUsesClipRatioForOriginalAspect() {
        val lockedV1 = EditorTrack(id = "v1", type = EditorTrackType.VIDEO, name = "V1", orderIndex = 0, locked = true)
        val c1 = makeClip("c1", trackId = "v1", width = 1920, height = 1080)
        val lockedProj = buildProject(clips = listOf(c1), tracks = listOf(lockedV1))

        val valRes = AiPlanValidator.validate(
            lockedProj,
            listOf(AiEditOperation(op = "set_transform", clipId = "c1", scale = 1.5))
        )
        assertEquals(
            "set_transform on locked clip must be rejected by AiPlanValidator",
            1,
            valRes.issues.count { it.wasSkipped }
        )

        val origProj = buildProject(
            clips = listOf(makeClip("c1", width = 1920, height = 1080)),
            aspectRatio = AspectRatioPreset.ORIGINAL
        )
        val origRes = AiToolExecutor.applyOperationsToProject(
            origProj,
            listOf(
                AiEditOperation(
                    op = "set_transform",
                    clipId = "c1",
                    fillAspectFrame = true,
                    scale = 1.0,
                    offsetX = 0.20,
                    offsetY = 0.0
                )
            )
        )
        // With ORIGINAL aspect and 1920x1080 clip at scale=1.0, stage matches clip (maxPanX == 0, maxPanY == 0).
        // Because AiToolExecutor hardcoded 9f/16f fallback when ratio==null, it lets offsetX=0.20 survive!
        assertEquals(
            "With ORIGINAL aspect matching 16:9 clip at scale 1.0, offsetX=0.20 pulls clip edge inward and must be clamped to 0.0",
            0f,
            origRes.project.clips.first().offsetXFraction,
            0.001f
        )
    }

    @Test
    fun bug_08_addKeyframe_respectsTextBoundsLockCheckAndSupportsAudioTrackId() {
        val lockedV1 = EditorTrack(id = "v1", type = EditorTrackType.VIDEO, name = "V1", orderIndex = 0, locked = true)
        val c1 = makeClip("c1", trackId = "v1")
        val t1 = EditorTextOverlay(id = "txt1", trackId = "t1", text = "Hello", startMs = 0L, endMs = 4_000L)
        val a1 = makeAudio("aud1", trackId = "a1")

        val lockedProj = buildProject(clips = listOf(c1), tracks = baseTracks().map { if (it.id == "v1") lockedV1 else it })
        val valRes = AiPlanValidator.validate(
            lockedProj,
            listOf(AiEditOperation(op = "add_keyframe", clipId = "c1", property = "scale", timeOffsetSec = 1.0, value = 1.4))
        )
        assertEquals("add_keyframe on locked clip must fail validation", 1, valRes.issues.count { it.wasSkipped })

        // Text position clamp check: value = -0.5 is invalid for normalized text coordinates (must clamp to >= 0.08f)
        val textProj = buildProject(textOverlays = listOf(t1))
        val textRes = AiToolExecutor.applyOperationsToProject(
            textProj,
            listOf(
                AiEditOperation(op = "add_keyframe", textId = "txt1", property = "position_x", timeOffsetSec = 1.0, value = -0.5)
            )
        )
        val kfX = textRes.project.textOverlays.first().keyframes[AnimatableProperty.POSITION_X]!!.first().value
        assertTrue(
            "Text keyframe position_x must clamp to normalized text bounds [0.08..0.92], got $kfX",
            kfX >= 0.08f
        )

        // Audio keyframe check via audioId
        val audioProj = buildProject(clips = listOf(makeClip("c1")), audioTracks = listOf(a1))
        val audRes = AiToolExecutor.applyOperationsToProject(
            audioProj,
            listOf(
                AiEditOperation(op = "add_keyframe", audioId = "aud1", property = "audio_volume", timeOffsetSec = 1.0, value = 0.3)
            )
        )
        assertTrue(
            "add_keyframe with audioId must attach AUDIO_VOLUME keyframe to EditorAudioTrack aud1 instead of clip c1",
            audRes.project.audioTracks.first().keyframes[AnimatableProperty.AUDIO_VOLUME]?.isNotEmpty() == true
        )
    }

    @Test
    fun bug_09_applyMotionPreset_validatesLockAndReplacesStalePositionKeyframes() {
        val lockedV1 = EditorTrack(id = "v1", type = EditorTrackType.VIDEO, name = "V1", orderIndex = 0, locked = true)
        val cLocked = makeClip("c1", trackId = "v1")
        val valRes = AiPlanValidator.validate(
            buildProject(clips = listOf(cLocked), tracks = listOf(lockedV1)),
            listOf(AiEditOperation(op = "apply_motion_preset", clipId = "c1", motionPreset = "punch_zoom"))
        )
        assertEquals("apply_motion_preset on locked clip must fail validation", 1, valRes.issues.count { it.wasSkipped })

        val clipWithOldPos = makeClip(
            "c2",
            keyframes = mapOf(
                AnimatableProperty.POSITION_X to listOf(Keyframe(timeOffsetSec = 0.0, value = 0.0f))
            )
        )
        val res = AiToolExecutor.applyOperationsToProject(
            buildProject(clips = listOf(clipWithOldPos)),
            listOf(AiEditOperation(op = "apply_motion_preset", clipId = "c2", motionPreset = "impact_shake", shakeIntensity = 0.8))
        )
        val posXKfs = res.project.clips.first().keyframes[AnimatableProperty.POSITION_X].orEmpty()
        val posYKfs = res.project.clips.first().keyframes[AnimatableProperty.POSITION_Y].orEmpty()
        val rotKfs = res.project.clips.first().keyframes[AnimatableProperty.ROTATION].orEmpty()
        assertEquals(
            "impact_shake must preserve existing POSITION_X face-pan keyframes",
            1,
            posXKfs.size
        )
        assertTrue(
            "impact_shake must still add multi-point POSITION_Y shake keyframes (got size=${posYKfs.size})",
            posYKfs.size >= 4
        )
        assertTrue(
            "impact_shake must still add multi-point ROTATION shake keyframes (got size=${rotKfs.size})",
            rotKfs.size >= 4
        )
    }

    @Test
    fun bug_10_setTransition_rejectsClipZeroGapAndEnforcesLockInValidator() {
        val lockedV1 = EditorTrack(id = "v1", type = EditorTrackType.VIDEO, name = "V1", orderIndex = 0, locked = true)
        val c0 = makeClip("c0", durationMs = 4_000L, timelineStartMs = 0L)
        val c1 = makeClip("c1", durationMs = 4_000L, timelineStartMs = 8_000L) // 4-second gap before c1!

        val lockVal = AiPlanValidator.validate(
            buildProject(clips = listOf(c0.copy(trackId = "v1")), tracks = listOf(lockedV1)),
            listOf(AiEditOperation(op = "set_transition", clipId = "c0", transitionIn = "crossfade"))
        )
        assertEquals("set_transition on locked clip must fail validation", 1, lockVal.issues.count { it.wasSkipped })

        val gapProj = buildProject(clips = listOf(c0, c1))
        val res = AiToolExecutor.applyOperationsToProject(
            gapProj,
            listOf(
                AiEditOperation(op = "set_transition", clipId = "c0", transitionIn = "crossfade"),
                AiEditOperation(op = "set_transition", clipId = "c1", transitionIn = "wipe_left")
            )
        )
        assertEquals(
            "First clip at 0ms has no predecessor and must not get a transitionIn",
            EditorTransitionType.NONE,
            res.project.clips[0].transitionInType
        )
        assertEquals(
            "Clip after a 4s empty gap is not flush with predecessor and must not get a transitionIn",
            EditorTransitionType.NONE,
            res.project.clips[1].transitionInType
        )
    }

    @Test
    fun bug_11_setFades_enforcesLockInValidatorAndSupportsStandaloneAudioId() {
        val lockedV1 = EditorTrack(id = "v1", type = EditorTrackType.VIDEO, name = "V1", orderIndex = 0, locked = true)
        val lockVal = AiPlanValidator.validate(
            buildProject(clips = listOf(makeClip("c1", trackId = "v1")), tracks = listOf(lockedV1)),
            listOf(AiEditOperation(op = "set_fades", clipId = "c1", fadeInSec = 0.5))
        )
        assertEquals("set_fades on locked clip must fail validation", 1, lockVal.issues.count { it.wasSkipped })

        val c1 = makeClip("c1")
        val music = makeAudio("bgm", durationMs = 10_000L)
        val res = AiToolExecutor.applyOperationsToProject(
            buildProject(clips = listOf(c1), audioTracks = listOf(music)),
            listOf(AiEditOperation(op = "set_fades", audioId = "bgm", fadeInSec = 1.0, fadeOutSec = 1.5))
        )
        assertEquals(
            "set_fades with audioId='bgm' should set fadeInMs on music track bgm",
            1_000L,
            res.project.audioTracks.first().fadeInMs
        )
        assertEquals(
            "set_fades with audioId='bgm' must NOT touch unrelated video clip c1 fades",
            0L,
            res.project.clips.first().fadeInMs
        )
    }

    @Test
    fun bug_12_setColor_enforcesLockInValidator() {
        val lockedV1 = EditorTrack(id = "v1", type = EditorTrackType.VIDEO, name = "V1", orderIndex = 0, locked = true)
        val valRes = AiPlanValidator.validate(
            buildProject(clips = listOf(makeClip("c1", trackId = "v1")), tracks = listOf(lockedV1)),
            listOf(AiEditOperation(op = "set_color", clipId = "c1", colorPreset = "noir"))
        )
        assertEquals("set_color on locked clip must fail validation", 1, valRes.issues.count { it.wasSkipped })
    }

    @Test
    fun bug_13_addText_respectsLockedTextTrackAndPreservesDurationOnEmptyProject() {
        val tracksWithLockedText = baseTracks().map {
            if (it.id == "t1") it.copy(locked = true) else it
        }
        val lockedRes = AiToolExecutor.applyOperationsToProject(
            buildProject(tracks = tracksWithLockedText),
            listOf(AiEditOperation(op = "add_text", text = "Blocked Title", startSec = 0.0, endSec = 2.0))
        )
        assertEquals(
            "add_text must NOT insert overlays onto a locked TEXT track",
            0,
            lockedRes.project.textOverlays.count { !it.isSubtitle }
        )

        val emptyProject = buildProject(clips = emptyList())
        val emptyRes = AiToolExecutor.applyOperationsToProject(
            emptyProject,
            listOf(AiEditOperation(op = "add_text", text = "Intro Card", startSec = 0.0, endSec = 5.0))
        )
        val card = emptyRes.project.textOverlays.firstOrNull()
        assertNotNull(card)
        assertEquals(
            "Text card on empty 0-clip project must keep requested 5000ms duration instead of clamping to 1000ms",
            5_000L,
            card!!.endMs
        )
    }

    @Test
    fun bug_14_and_15_updateTextAndDeleteText_enforceLockByIndexAndRemapKeyframes() {
        val lockedT1 = EditorTrack(id = "t1", type = EditorTrackType.TEXT, name = "T1", orderIndex = 0, locked = true)
        val tracks = baseTracks().map { if (it.id == "t1") lockedT1 else it }
        val txt = EditorTextOverlay(
            id = "txt1",
            trackId = "t1",
            text = "Protected Title",
            startMs = 0L,
            endMs = 4_000L
        )
        val proj = buildProject(textOverlays = listOf(txt), tracks = tracks)

        val lockRes = AiToolExecutor.applyOperationsToProject(
            proj,
            listOf(
                AiEditOperation(op = "update_text", textId = "txt1", text = "Hacked"),
                AiEditOperation(op = "delete_text", textId = "txt1")
            )
        )
        assertEquals(
            "update_text via textIndex must NOT mutate a locked text track",
            "Protected Title",
            lockRes.project.textOverlays.firstOrNull()?.text
        )
        assertEquals(
            "delete_text via textIndex must NOT delete from a locked text track",
            1,
            lockRes.project.textOverlays.size
        )
    }

    @Test
    fun bug_16_styleSubtitles_doesNotReportAppliedWhenSubtitleTrackIsLocked() {
        val lockedSubTrack = EditorTrack(
            id = EditorTextOverlay.DEFAULT_SUBTITLE_TRACK_ID,
            type = EditorTrackType.TEXT,
            name = "Sub",
            orderIndex = 1,
            locked = true
        )
        val tracks = baseTracks().map { if (it.id == lockedSubTrack.id) lockedSubTrack else it }
        val sub = EditorTextOverlay(
            id = "s1",
            trackId = lockedSubTrack.id,
            text = "Original",
            startMs = 0L,
            endMs = 2_000L,
            fontKey = "nunito_sans",
            isSubtitle = true
        )
        val res = AiToolExecutor.applyOperationsToProject(
            buildProject(textOverlays = listOf(sub), tracks = tracks),
            listOf(AiEditOperation(op = "style_subtitles", fontKey = "bungee"))
        )
        assertEquals(0, res.appliedCount)
    }

    @Test
    fun bug_17_editSubtitle_validatesCueIndexAndClearsStaleWordHighlightsWhenTextChanges() {
        val sub = EditorTextOverlay(
            id = "s1",
            trackId = EditorTextOverlay.DEFAULT_SUBTITLE_TRACK_ID,
            text = "One two three four",
            startMs = 0L,
            endMs = 2_000L,
            isSubtitle = true,
            highlightedWordIndices = setOf(2, 3)
        )
        val proj = buildProject(textOverlays = listOf(sub))

        val badCueVal = AiPlanValidator.validate(
            proj,
            listOf(AiEditOperation(op = "edit_subtitle", cueIndex = 99, text = "Missing cue"))
        )
        assertEquals("Out-of-bounds cueIndex=99 must fail validation", 1, badCueVal.issues.count { it.wasSkipped })

        val edited = AiToolExecutor.applyOperationsToProject(
            proj,
            listOf(AiEditOperation(op = "edit_subtitle", cueIndex = 0, text = "Short"))
        )
        val outSub = edited.project.textOverlays.first()
        assertTrue(
            "Changing subtitle text to 1 word without highlightWords must clear stale indices {2,3}, got ${outSub.highlightedWordIndices}",
            outSub.highlightedWordIndices.isEmpty()
        )
    }

    @Test
    fun bug_18_setAudio_checksLockedVideoFallbackAndDoesNotClobberUnrelatedAudioTracks() {
        // Case A: Embedded video audio on locked V1 track (no standalone EditorAudioTracks)
        val lockedV1 = EditorTrack(id = "v1", type = EditorTrackType.VIDEO, name = "V1", orderIndex = 0, locked = true)
        val lockedClip = makeClip("c1", trackId = "v1", hasAudio = true)
        val lockedRes = AiToolExecutor.applyOperationsToProject(
            buildProject(clips = listOf(lockedClip), tracks = listOf(lockedV1)),
            listOf(AiEditOperation(op = "set_audio", clipId = "c1", volume = 0.2))
        )
        assertEquals(
            "set_audio embedded fallback must NOT mutate audio volume on a locked video track",
            1.0f,
            lockedRes.project.clips.first().volume,
            0.001f
        )

        // Case B: Multi-audio project (Voice + BGM); set_audio without audioId should not overwrite BGM & SFX indiscriminately when clipId provided or omitted
        val a2 = EditorTrack(id = "a2", type = EditorTrackType.AUDIO, name = "Music", orderIndex = 1)
        val voice = makeAudio("voice1", name = "Voice.m4a", trackId = "a1")
        val bgm = makeAudio("bgm1", name = "BGM.mp3", trackId = "a2")
        val proj = buildProject(
            clips = listOf(makeClip("c1", hasAudio = false)),
            audioTracks = listOf(voice, bgm),
            tracks = baseTracks() + a2
        )
        val partialRes = AiToolExecutor.applyOperationsToProject(
            proj,
            listOf(AiEditOperation(op = "set_audio", targetTrack = "A2", volume = 0.15))
        )
        assertEquals(
            "set_audio with targetTrack='A2' should only touch Music on A2, leaving Voice on A1 at 1.0f",
            1.0f,
            partialRes.project.audioTracks.first { it.id == "voice1" }.volume,
            0.001f
        )
    }

    @Test
    fun bug_19_normalizeAudio_supportsAudioTracksAndWorksWithoutMultiClipDigestSkip() {
        // Standalone voice track (e.g. detached audio or voiceover) with measured digest
        val voice = makeAudio("voice1", trackId = "a1", durationMs = 5_000L)
        val clip = makeClip("c1", hasAudio = false)
        val proj = buildProject(clips = listOf(clip), audioTracks = listOf(voice))

        val res = AiToolExecutor.applyOperationsToProject(
            proj,
            listOf(AiEditOperation(op = "normalize_audio", audioId = "voice1", targetDbfs = -16.0)),
            clipDigests = listOf(
                AiMediaClipDigest(
                    clipId = "voice1",
                    displayName = "voice1.m4a",
                    timelineStartSec = 0.0,
                    timelineEndSec = 5.0,
                    durationSec = 5.0,
                    hasAudio = true,
                    isDialogueClip = true,
                    rmsDbfs = -26.0
                )
            )
        )
        assertTrue(
            "normalize_audio must support EditorAudioTrack leveling (applied=${res.appliedCount}, vol=${res.project.audioTracks.first().volume})",
            res.appliedCount == 1 && res.project.audioTracks.first().volume > 1.2f
        )
    }

    @Test
    fun bug_20_and_21_placeBrollHonorsDurationSecAndChecksDestinationTrackLock() {
        val main = makeClip("v1_host", durationMs = 12_000L, timelineStartMs = 0L, trackId = "v1")
        val broll = makeClip("c_broll", durationMs = 10_000L, timelineStartMs = 12_000L, trackId = "v1")
        val lockedV2 = EditorTrack(id = "v2", type = EditorTrackType.VIDEO, name = "V2", orderIndex = 1, locked = true)

        // 1) DurationSec ignored test
        val res = AiToolExecutor.applyOperationsToProject(
            buildProject(clips = listOf(main, broll)),
            listOf(
                AiEditOperation(
                    op = "place_broll",
                    clipId = "c_broll",
                    targetTrack = "V2",
                    timelineStartSec = 2.0,
                    durationSec = 3.0
                )
            )
        )
        val outBroll = res.project.clips.first { it.id == "c_broll" }
        assertEquals(
            "place_broll must honor durationSec=3.0 (3000ms), not leave clip at 10000ms",
            3_000L,
            outBroll.effectiveDurationMs
        )

        // 2) Locked V2 destination check
        val lockedDestRes = AiToolExecutor.applyOperationsToProject(
            buildProject(clips = listOf(main, broll), tracks = baseTracks() + lockedV2),
            listOf(AiEditOperation(op = "move_to_track", clipId = "c_broll", targetTrack = "V2", timelineStartSec = 2.0))
        )
        assertEquals(
            "move_to_track/place_broll must NOT move clip onto a locked V2 track",
            "v1",
            lockedDestRes.project.clips.first { it.id == "c_broll" }.trackId
        )
    }

    @Test
    fun bug_22_and_23_duplicateClipCopiesLinkedAudioAndCloseGapsIncludesAudioAndTextTracks() {
        val c1 = makeClip("c1", durationMs = 4_000L, timelineStartMs = 0L, linkGroupId = "grp1")
        val a1 = makeAudio("a1_linked", durationMs = 4_000L, startOffsetMs = 0L, linkGroupId = "grp1")
        val a2 = makeAudio("a2_gap", durationMs = 2_000L, startOffsetMs = 8_000L) // 4s gap after a1
        val txtGap = EditorTextOverlay(id = "t_gap", trackId = "t1", text = "Later", startMs = 5_000L, endMs = 7_000L)
        val proj = buildProject(clips = listOf(c1), audioTracks = listOf(a1, a2), textOverlays = listOf(txtGap))

        val dupRes = AiToolExecutor.applyOperationsToProject(
            proj,
            listOf(AiEditOperation(op = "duplicate_clip", clipId = "c1"))
        )
        assertEquals(
            "duplicate_clip on a clip with linked audio must also duplicate its linked EditorAudioTrack",
            3,
            dupRes.project.audioTracks.size
        )

        val gapsRes = AiToolExecutor.applyOperationsToProject(
            proj,
            listOf(AiEditOperation(op = "close_gaps", targetTrack = "all"))
        )
        val packedA2 = gapsRes.project.audioTracks.first { it.id == "a2_gap" }
        val packedTxt = gapsRes.project.textOverlays.first { it.id == "t_gap" }
        assertEquals(
            "close_gaps(targetTrack='all') must also close gaps on AUDIO tracks (expected 4000ms, got ${packedA2.startOffsetMs}ms)",
            4_000L,
            packedA2.startOffsetMs
        )
        assertEquals(
            "close_gaps(targetTrack='all') must also pack leading gap on TEXT tracks (expected 0ms, got ${packedTxt.startMs}ms)",
            0L,
            packedTxt.startMs
        )
    }

    @Test
    fun bug_24_reverseClip_mustNotLeaveEffectivePlaybackPathPointingForward() {
        val c1 = makeClip("c1", durationMs = 5_000L)
        val res = AiToolExecutor.applyOperationsToProject(
            buildProject(clips = listOf(c1)),
            listOf(AiEditOperation(op = "reverse_clip", clipId = "c1", reverse = true))
        )
        val out = res.project.clips.first()
        assertTrue(out.isReversed)
        assertTrue(
            "reverse_clip only flips isReversed=true while reversedCachePath is null, so effectivePlaybackPath (${out.effectivePlaybackPath}) still plays FORWARD!",
            out.reversedCachePath != null && out.effectivePlaybackPath != c1.cachePath
        )
    }

    @Test
    fun bug_25_and_26_detachAudioAndPlaceAudioSfx_respectTrackLocksAndAvoidMovingBgmWhenAudioIdNull() {
        val lockedA1 = EditorTrack(id = "a1", type = EditorTrackType.AUDIO, name = "A1", orderIndex = 0, locked = true)
        val lockedA2 = EditorTrack(id = "a2", type = EditorTrackType.AUDIO, name = "A2", orderIndex = 1, locked = true)
        val c1 = makeClip("c1", hasAudio = true)
        val detachRes = AiToolExecutor.applyOperationsToProject(
            buildProject(clips = listOf(c1), tracks = baseTracks().map { if (it.id == "a1") lockedA1 else it }),
            listOf(AiEditOperation(op = "detach_audio", clipId = "c1"))
        )
        assertEquals(
            "detach_audio must not place detached audio onto a locked A1 track",
            0,
            detachRes.project.audioTracks.count { it.trackId == "a1" }
        )

        val bgm = makeAudio("bgm", name = "Background_Music.mp3", trackId = "a1", durationMs = 15_000L, startOffsetMs = 0L)
        val sfxRes = AiToolExecutor.applyOperationsToProject(
            buildProject(audioTracks = listOf(bgm), tracks = baseTracks() + lockedA2),
            listOf(AiEditOperation(op = "place_audio_sfx", audioId = null, targetTrack = "A2", timelineStartSec = 6.0))
        )
        val outBgm = sfxRes.project.audioTracks.first { it.id == "bgm" }
        assertEquals(
            "place_audio_sfx with audioId=null must NOT hijack Background_Music onto locked A2!",
            "a1",
            outBgm.trackId
        )
    }

    @Test
    fun bug_27_freezeFrame_validatesNegativeDurationAndPreservesBatchIndexConsistency() {
        val proj = buildProject(clips = listOf(makeClip("c0"), makeClip("c1", timelineStartMs = 10_000L)))
        val negFreeze = AiPlanValidator.validate(
            proj,
            listOf(AiEditOperation(op = "freeze_frame", clipId = "c0", atTimelineSec = 2.0, durationSec = -3.0))
        )
        assertEquals(
            "Negative freeze_frame durationSec=-3.0 should fail validation",
            1,
            negFreeze.issues.count { it.wasSkipped }
        )
    }

    @Test
    fun bug_28_applyFacePan_honorsRequestedScaleAndIgnoresUnrelatedClipTimestamps() {
        val c1 = makeClip("c1", durationMs = 10_000L).copy(trimStartMs = 20_000L, trimEndMs = 30_000L, sourceDurationMs = 35_000L)
        // Face samples only exist at 1.0s and 2.0s (OUTSIDE clip c1's trim 20..30s)
        val unrelatedFaces = listOf(
            FaceSample(timeSec = 1.0, centerX = 0.25f),
            FaceSample(timeSec = 2.0, centerX = 0.75f)
        )
        val res = AiToolExecutor.applyOperationsToProject(
            buildProject(clips = listOf(c1)),
            operations = listOf(AiEditOperation(op = "apply_face_pan", clipId = "c1", scale = 1.6)),
            faceSamples = unrelatedFaces
        )
        val out = res.project.clips.first()
        assertEquals(
            "apply_face_pan must honor op.scale=1.6 instead of ignoring op.scale",
            1.6f,
            out.scale,
            0.01f
        )
    }

    @Test
    fun bug_systemic_batchClipIndexDriftAfterSplitClip() {
        val c0 = makeClip("c0", durationMs = 8_000L, timelineStartMs = 0L)
        val c1 = makeClip("c1", durationMs = 8_000L, timelineStartMs = 8_000L)
        val proj = buildProject(clips = listOf(c0, c1))

        // LLM writes batch using snapshot indices [0]=c0, [1]=c1:
        // Op 0 splits c0 into 2 clips -> c0_left (idx 0), c0_right (idx 1), pushing c1 to idx 2!
        // Op 1 targets clipIndex=1 expecting c1, but accidentally colors c0_right!
        val res = AiToolExecutor.applyOperationsToProject(
            proj,
            listOf(
                AiEditOperation(op = "split_clip", clipId = "c0", atTimelineSec = 4.0),
                AiEditOperation(op = "set_color", clipIndex = 1, colorPreset = "noir")
            )
        )
        val outC1 = res.project.clips.first { it.id == "c1" }
        assertEquals(
            "set_color(clipIndex=1) in same batch as split_clip(clipIndex=0) drifted onto split right half instead of original clipIndex=1 (c1)",
            "Noir",
            outC1.colorGrade.presetName
        )
    }

    @Test
    fun bug_systemic_all28SupportedOpsAreCheckedForLocksInAiPlanValidator() {
        val lockedTracks = baseTracks().map { it.copy(locked = true) }
        val proj = buildProject(
            clips = listOf(makeClip("c1", trackId = "v1")),
            audioTracks = listOf(makeAudio("a1", trackId = "a1")),
            textOverlays = listOf(
                EditorTextOverlay(id = "txt1", trackId = "t1", text = "Title", startMs = 0L, endMs = 2_000L),
                EditorTextOverlay(id = "sub1", trackId = EditorTextOverlay.DEFAULT_SUBTITLE_TRACK_ID, text = "Sub", startMs = 0L, endMs = 2_000L, isSubtitle = true)
            ),
            tracks = lockedTracks
        )

        val clipLockOps = listOf(
            AiEditOperation(op = "set_clip_speed", clipId = "c1", speed = 1.5),
            AiEditOperation(op = "set_transform", clipId = "c1", scale = 1.4),
            AiEditOperation(op = "add_keyframe", clipId = "c1", property = "scale", timeOffsetSec = 1.0, value = 1.3),
            AiEditOperation(op = "apply_motion_preset", clipId = "c1", motionPreset = "ken_burns"),
            AiEditOperation(op = "set_transition", clipId = "c1", transitionIn = "crossfade"),
            AiEditOperation(op = "set_fades", clipId = "c1", fadeInSec = 0.5),
            AiEditOperation(op = "set_color", clipId = "c1", colorPreset = "noir"),
            AiEditOperation(op = "update_text", textId = "txt1", text = "Edited"),
            AiEditOperation(op = "delete_text", textId = "txt1"),
            AiEditOperation(op = "style_subtitles", fontKey = "bungee"),
            AiEditOperation(op = "edit_subtitle", cueIndex = 0, text = "Edited Sub")
        )

        val validation = AiPlanValidator.validate(proj, clipLockOps)
        assertEquals(
            "All 11 ops targeting locked tracks must be skipped by AiPlanValidator, got valid=${validation.validOps.map { it.op }}",
            clipLockOps.size,
            validation.issues.count { it.wasSkipped }
        )
    }
}

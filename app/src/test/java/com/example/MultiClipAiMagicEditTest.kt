package com.example

import com.example.data.AiDirectorService
import com.example.data.AiTimelineBuilder
import com.example.data.AiToolExecutor
import com.example.data.AiVideoAnalyzer
import com.example.model.AiCaptionPlan
import com.example.model.AiClipPlan
import com.example.model.AiEditOperation
import com.example.model.AiEditPlan
import com.example.model.AiMediaAnalysis
import com.example.model.AiMediaClipDigest
import com.example.model.AnimatableProperty
import com.example.model.AspectRatioPreset
import com.example.model.EditorClip
import com.example.model.EditorProject
import com.example.model.EditorTrack
import com.example.model.EditorTrackType
import com.example.model.EditorTransitionType
import com.example.model.FaceSample
import com.example.model.SafeZonePreset
import com.example.model.TimeRangeSec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MultiClipAiMagicEditTest {

    private fun buildProject(
        clips: List<EditorClip>,
        aspectRatio: AspectRatioPreset = AspectRatioPreset.R_16_9
    ): EditorProject = EditorProject(
        id = "proj_multiclip",
        title = "Multi-Clip Edit Test",
        aspectRatio = aspectRatio,
        tracks = listOf(
            EditorTrack(id = "v1", type = EditorTrackType.VIDEO, name = "V1", orderIndex = 0),
            EditorTrack(id = "a1", type = EditorTrackType.AUDIO, name = "A1", orderIndex = 0),
            EditorTrack(id = "t1", type = EditorTrackType.TEXT, name = "T1", orderIndex = 0)
        ),
        clips = clips
    ).ensureTracksAndClamp()

    private fun makeClip(
        id: String,
        name: String,
        durationMs: Long = 10_000L,
        timelineStartMs: Long = 0L,
        width: Int = 1920,
        height: Int = 1080,
        speed: Float = 1.0f,
        hasAudio: Boolean = true,
        muted: Boolean = false
    ) = EditorClip(
        id = id,
        sourceUriString = "content://media/$id",
        cachePath = "/tmp/$id.mp4",
        displayName = name,
        sourceDurationMs = durationMs,
        trimStartMs = 0L,
        trimEndMs = durationMs,
        timelineStartMs = timelineStartMs,
        width = width,
        height = height,
        speed = speed,
        trackId = "v1",
        hasAudio = hasAudio,
        muted = muted
    )

    @Test
    fun threeClipProject_neverLosesClipsWhenLlmReturnsRebuildMode() {
        val c0 = makeClip("c0", "Dialogue1.mp4", durationMs = 10_000L, timelineStartMs = 0L)
        val c1 = makeClip("c1", "Dialogue2.mp4", durationMs = 8_000L, timelineStartMs = 10_000L)
        val c2 = makeClip("c2", "BrollCity.mp4", durationMs = 6_000L, timelineStartMs = 18_000L, hasAudio = false)
        val project = buildProject(listOf(c0, c1, c2))

        val strayRebuildPlan = AiEditPlan(
            mode = "rebuild",
            aspectRatio = "9:16",
            colorPreset = "teal_orange",
            clips = listOf(AiClipPlan(startSec = 0.0, endSec = 5.0)),
            operations = emptyList(),
            captions = listOf(AiCaptionPlan(startSec = 0.5, endSec = 2.0, text = "Opening line"))
        )

        // 1. shouldUsePatchMode must force true on any multi-clip project even if mode=="rebuild"
        assertTrue(
            "shouldUsePatchMode must force patch mode for multi-clip timelines",
            AiToolExecutor.shouldUsePatchMode(strayRebuildPlan, project, analysisEditedFlag = false)
        )

        // 2. computeRepairPromptIfNeeded must flag rebuild mode on multi-clip timelines
        val repairPrompt = AiDirectorService.computeRepairPromptIfNeeded(
            strayRebuildPlan,
            project,
            SafeZonePreset.REELS
        )
        assertNotNull("Expected multi-clip repair prompt for stray rebuild response", repairPrompt)
        assertTrue(repairPrompt!!.contains("patch", ignoreCase = true))

        // 3. selectBetterValidatedPlan must prefer repaired patch plan over stray rebuild
        val repairedPatch = AiEditPlan(
            mode = "patch",
            aspectRatio = "9:16",
            operations = listOf(
                AiEditOperation(op = "set_aspect_ratio", aspectRatio = "9:16"),
                AiEditOperation(op = "set_color", clipId = "all", colorPreset = "teal_orange")
            )
        )
        val winner = AiDirectorService.selectBetterValidatedPlan(
            strayRebuildPlan,
            repairedPatch,
            project,
            SafeZonePreset.REELS
        )
        assertEquals("patch", winner.mode)

        // 4. Even calling AiTimelineBuilder.applyPlanToProject directly must preserve all 3 clips
        val rebuilt = AiTimelineBuilder.applyPlanToProject(
            baseProject = project,
            sourceClip = c0,
            plan = strayRebuildPlan
        )
        assertEquals("All 3 clips must be preserved", 3, rebuilt.clips.size)
        assertEquals(setOf("c0", "c1", "c2"), rebuilt.clips.map { it.id }.toSet())
        assertEquals(AspectRatioPreset.R_9_16, rebuilt.aspectRatio)
        assertEquals("Teal & Orange", rebuilt.clips.first().colorGrade.presetName)
    }

    @Test
    fun applyFacePan_onClipIndex1_doesNotCopyClip0FaceSamples() {
        val c0 = makeClip("c0", "Host.mp4", durationMs = 10_000L, timelineStartMs = 0L)
        val c1 = makeClip("c1", "GuestOrScenic.mp4", durationMs = 10_000L, timelineStartMs = 10_000L)
        val project = buildProject(listOf(c0, c1), aspectRatio = AspectRatioPreset.R_9_16)

        val clip0Faces = listOf(
            FaceSample(timeSec = 1.0, centerX = 0.22f, centerY = 0.38f),
            FaceSample(timeSec = 5.0, centerX = 0.78f, centerY = 0.40f)
        )
        val digests = listOf(
            AiMediaClipDigest(
                clipId = "c0",
                displayName = c0.displayName,
                timelineStartSec = 0.0,
                timelineEndSec = 10.0,
                durationSec = 10.0,
                hasAudio = true,
                sourceUriString = c0.sourceUriString,
                faceCount = 1,
                primaryFaceX = 0.22f,
                faceSamples = clip0Faces,
                isDialogueClip = true
            ),
            AiMediaClipDigest(
                clipId = "c1",
                displayName = c1.displayName,
                timelineStartSec = 10.0,
                timelineEndSec = 20.0,
                durationSec = 10.0,
                hasAudio = true,
                sourceUriString = c1.sourceUriString,
                faceCount = 0,
                faceSamples = emptyList(),
                isDialogueClip = false
            )
        )

        val exec = AiToolExecutor.applyOperationsToProject(
            baseProject = project,
            operations = listOf(
                AiEditOperation(op = "apply_face_pan", clipIndex = 0, scale = 1.25),
                AiEditOperation(op = "apply_face_pan", clipIndex = 1, scale = 1.15)
            ),
            clipDigests = digests,
            faceSamples = clip0Faces,
            targetClipId = "c0",
            targetClipSourceUri = c0.sourceUriString
        )

        val outC0 = exec.project.clips.first { it.id == "c0" }
        val outC1 = exec.project.clips.first { it.id == "c1" }
        assertTrue(
            "Clip 0 should receive its own POSITION_X face-pan keyframes",
            !outC0.keyframes[AnimatableProperty.POSITION_X].isNullOrEmpty()
        )
        assertNull(
            "Clip 1 must NOT copy Clip 0's POSITION_X face-pan keyframes",
            outC1.keyframes[AnimatableProperty.POSITION_X]
        )
        assertEquals("Clip 1 must stay horizontally centered at 0f", 0f, outC1.offsetXFraction, 0.001f)
        assertEquals("Clip 1 scale update should still apply", 1.15f, outC1.scale, 0.001f)
    }

    @Test
    fun singlePatchPlan_handlesPlaceBrollTrimTransitionNormalizeAndCloseGapsCoherently() {
        val c0 = makeClip("c0", "Intro.mp4", durationMs = 10_000L, timelineStartMs = 0L, speed = 1.3f)
        val c1 = makeClip("c1", "Body.mp4", durationMs = 8_000L, timelineStartMs = c0.timelineEndMs)
        val c2 = makeClip("c2", "Broll.mp4", durationMs = 6_000L, timelineStartMs = c1.timelineEndMs, hasAudio = false)
        val project = buildProject(listOf(c0, c1, c2))

        val digests = listOf(
            AiMediaClipDigest(
                clipId = "c0",
                displayName = c0.displayName,
                timelineStartSec = 0.0,
                timelineEndSec = c0.timelineEndMs / 1000.0,
                durationSec = c0.effectiveDurationMs / 1000.0,
                hasAudio = true,
                sourceUriString = c0.sourceUriString,
                rmsDbfs = -22.0,
                isDialogueClip = true
            ),
            AiMediaClipDigest(
                clipId = "c1",
                displayName = c1.displayName,
                timelineStartSec = c1.timelineStartMs / 1000.0,
                timelineEndSec = c1.timelineEndMs / 1000.0,
                durationSec = 8.0,
                hasAudio = true,
                sourceUriString = c1.sourceUriString,
                rmsDbfs = -12.0,
                isDialogueClip = true
            ),
            AiMediaClipDigest(
                clipId = "c2",
                displayName = c2.displayName,
                timelineStartSec = c2.timelineStartMs / 1000.0,
                timelineEndSec = c2.timelineEndMs / 1000.0,
                durationSec = 6.0,
                hasAudio = false,
                sourceUriString = c2.sourceUriString,
                isDialogueClip = false
            )
        )

        val exec = AiToolExecutor.applyOperationsToProject(
            baseProject = project,
            operations = listOf(
                AiEditOperation(op = "trim_clip", clipId = "c0", trimStartSec = 1.0, trimEndSec = 8.0),
                AiEditOperation(op = "set_transition", clipIndex = 1, transitionIn = "crossfade", transitionDurationSec = 0.4),
                AiEditOperation(op = "place_broll", clipId = "c2", targetTrack = "V2", timelineStartSec = 2.0, durationSec = 3.5, muteBroll = true, jlFadeSec = 0.25),
                AiEditOperation(op = "normalize_audio", clipId = "all", targetDbfs = -16.0),
                AiEditOperation(op = "close_gaps", targetTrack = "V1")
            ),
            clipDigests = digests,
            targetClipId = "c0",
            targetClipSourceUri = c0.sourceUriString
        )

        assertEquals(3, exec.project.clips.size)
        val outC0 = exec.project.clips.first { it.id == "c0" }
        val outC1 = exec.project.clips.first { it.id == "c1" }
        val outC2 = exec.project.clips.first { it.id == "c2" }

        // Contiguous V1 after speed-scaled trim + transition applied
        assertEquals(0L, outC0.timelineStartMs)
        assertEquals(outC0.timelineEndMs, outC1.timelineStartMs)
        assertEquals(EditorTransitionType.CROSSFADE, outC1.transitionInType)
        assertEquals(400L, outC1.transitionInDurationMs)

        // B-roll moved to V2, muted, trimmed to 3.5s, with J/L fades
        val v2Track = exec.project.tracks.firstOrNull { it.name == "V2" }
        assertNotNull("Expected V2 track to be created for B-roll", v2Track)
        assertEquals(v2Track!!.id, outC2.trackId)
        assertTrue(outC2.muted)
        assertEquals(2_000L, outC2.timelineStartMs)
        assertEquals(3_500L, outC2.effectiveDurationMs)
        assertEquals(250L, outC2.fadeInMs)

        // Per-clip RMS leveling boosted quiet c0 (-22dB -> >1.0) and lowered loud c1 (-12dB -> <1.0)
        assertTrue("Quiet clip c0 should be boosted", outC0.volume > 1.0f)
        assertTrue("Loud clip c1 should be attenuated", outC1.volume < 1.0f)
    }

    @Test
    fun deriveSilenceRangesAndMultiClipPromptDigest_includePerClipPausesAndPatchRule() {
        val silences = AiVideoAnalyzer.deriveSilenceRangesFromSpeechWindows(
            speechWindows = listOf(
                TimeRangeSec(1.2, 3.0),
                TimeRangeSec(4.1, 6.0)
            ),
            durationSec = 7.5,
            minSilenceSec = 0.35
        )
        assertEquals(3, silences.size)
        assertEquals(0.0, silences[0].startSec, 0.01)
        assertEquals(1.2, silences[0].endSec, 0.01)
        assertEquals(3.0, silences[1].startSec, 0.01)
        assertEquals(4.1, silences[1].endSec, 0.01)
        assertEquals(6.0, silences[2].startSec, 0.01)
        assertEquals(7.5, silences[2].endSec, 0.01)

        val digest0 = AiMediaClipDigest(
            clipId = "c0",
            displayName = "Hook.mp4",
            timelineStartSec = 0.0,
            timelineEndSec = 7.5,
            durationSec = 7.5,
            hasAudio = true,
            rmsDbfs = -19.5,
            firstSpeechSec = 1.2,
            silenceRanges = silences,
            speechRanges = listOf(TimeRangeSec(1.2, 3.0), TimeRangeSec(4.1, 6.0)),
            beatTimestampsSec = listOf(0.5, 1.5, 2.5),
            subtitleCues = listOf(AiCaptionPlan(1.2, 2.9, "Welcome back everyone")),
            isDialogueClip = true
        )
        val digest1 = AiMediaClipDigest(
            clipId = "c1",
            displayName = "MainPoint.mp4",
            timelineStartSec = 7.5,
            timelineEndSec = 17.5,
            durationSec = 10.0,
            hasAudio = true,
            rmsDbfs = -17.0,
            firstSpeechSec = 0.8,
            silenceRanges = listOf(TimeRangeSec(0.0, 0.8), TimeRangeSec(5.0, 6.2)),
            speechRanges = listOf(TimeRangeSec(0.8, 5.0), TimeRangeSec(6.2, 10.0)),
            subtitleCues = listOf(AiCaptionPlan(0.8, 3.1, "Here is the trick")),
            isDialogueClip = true
        )
        val analysis = AiMediaAnalysis(
            durationSec = 7.5,
            width = 1920,
            height = 1080,
            hasAudio = true,
            silenceRanges = silences,
            speechRanges = digest0.speechRanges,
            beatTimestampsSec = digest0.beatTimestampsSec,
            faceSamples = emptyList(),
            clipDigests = listOf(digest0, digest1),
            timelineSnapshotSummary = "CURRENT TIMELINE SNAPSHOT:\nProject clips=2"
        )

        val userPrompt = AiDirectorService.buildUserPrompt(
            userPrompt = "Make a viral 9:16 reel",
            analysis = analysis,
            hasBackgroundMusic = false,
            includeSpeechTranscript = true
        )
        assertTrue(userPrompt.contains("MULTI-CLIP TIMELINE RULE"))
        assertTrue(userPrompt.contains("silences=[[0.00,1.20], [3.00,4.10], [6.00,7.50]]"))
        assertTrue(userPrompt.contains("beats=[0.50, 1.50, 2.50]"))
        assertTrue(userPrompt.contains("Welcome back everyone"))
        assertTrue(userPrompt.contains("Here is the trick"))

        val openAiJson = AiDirectorService.buildOpenAiCompatibleRequestJson(
            modelId = "gpt-4o-mini",
            userPrompt = "Make a viral 9:16 reel",
            analysis = analysis,
            hasBackgroundMusic = false
        ).toString()
        assertTrue(openAiJson.contains("\\\"mode\\\":\\\"patch\\\""))
        assertFalse(openAiJson.contains("{\\\"mode\\\":\\\"rebuild\\\""))

        val claudeJson = AiDirectorService.buildClaudeRequestJson(
            modelId = "claude-3-5-sonnet-latest",
            userPrompt = "Make a viral 9:16 reel",
            analysis = analysis,
            hasBackgroundMusic = false
        ).toString()
        assertTrue(claudeJson.contains("\\\"mode\\\":\\\"patch\\\""))
        assertFalse(claudeJson.contains("{\\\"mode\\\":\\\"rebuild\\\""))
    }
}

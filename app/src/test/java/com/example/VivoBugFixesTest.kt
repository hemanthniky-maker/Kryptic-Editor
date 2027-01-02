package com.example

import com.example.data.AiDirectorService
import com.example.data.AiPlanValidator
import com.example.data.AiPostEditVerifier
import com.example.data.AiTimelineBuilder
import com.example.data.AiToolExecutor
import com.example.data.QcSeverity
import com.example.model.AiCaptionPlan
import com.example.model.AiClipPlan
import com.example.model.AiEditOperation
import com.example.model.AiEditPlan
import com.example.model.AiMediaAnalysis
import com.example.model.AspectRatioPreset
import com.example.model.EditorClip
import com.example.model.EditorProject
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
class VivoBugFixesTest {

    private fun makeClip(id: String, durationMs: Long = 80_000L, startMs: Long = 0L): EditorClip =
        EditorClip(
            id = id,
            sourceUriString = "content://media/$id.mp4",
            cachePath = "/tmp/$id.mp4",
            displayName = "$id.mp4",
            isImage = false,
            sourceDurationMs = durationMs,
            trimStartMs = 0L,
            trimEndMs = durationMs,
            timelineStartMs = startMs,
            width = 1080,
            height = 1920,
            fps = 30f,
            hasAudio = true
        )

    private fun makeSingleClipProject(durationMs: Long = 80_000L): EditorProject =
        EditorProject(
            id = "proj_single",
            title = "Test 80s",
            aspectRatio = AspectRatioPreset.R_9_16,
            clips = listOf(makeClip("clip_only", durationMs = durationMs))
        ).ensureTracksAndClamp()

    private fun makeTwoClipProject(): EditorProject =
        EditorProject(
            id = "proj_multi",
            title = "Test 2 clips",
            aspectRatio = AspectRatioPreset.R_9_16,
            clips = listOf(
                makeClip("clip_a", durationMs = 20_000L, startMs = 0L),
                makeClip("clip_b", durationMs = 20_000L, startMs = 20_000L)
            )
        ).ensureTracksAndClamp()

    @Test
    fun singleClipTrimWithoutClipId_bindsToSoleClipAndShortens_whileMultiClipRejects() {
        val singleProject = makeSingleClipProject(durationMs = 80_000L)
        val trimOp = AiEditOperation(
            op = "trim_clip",
            clipId = null,
            trimStartSec = 0.0,
            trimEndSec = 30.0
        )

        val singleVal = AiPlanValidator.validate(singleProject, listOf(trimOp), SafeZonePreset.OFF)
        assertEquals(1, singleVal.validOps.size)
        assertEquals("clip_only", singleVal.validOps.first().clipId)

        val exec = AiToolExecutor.applyOperationsToProject(
            baseProject = singleProject,
            operations = listOf(trimOp),
            safeZonePreset = SafeZonePreset.OFF
        )
        assertEquals(30_000L, exec.project.totalDurationMs)
        assertEquals(1, exec.appliedCount)
        assertEquals(0, exec.skippedCount)

        // Strict enforcement remains on multi-clip projects
        val multiProject = makeTwoClipProject()
        val multiVal = AiPlanValidator.validate(multiProject, listOf(trimOp), SafeZonePreset.OFF)
        assertEquals(0, multiVal.validOps.size)
        assertTrue(multiVal.issues.any { it.reason.contains("Missing required stable clipId", ignoreCase = true) })
    }

    @Test
    fun parseRequestedDurationSec_parsesCommonFormatsAndTriggersCriticalDrift() {
        assertEquals(30.0, AiPostEditVerifier.parseRequestedDurationSec("make a 30sec video")!!, 0.01)
        assertEquals(30.0, AiPostEditVerifier.parseRequestedDurationSec("cut to 30s")!!, 0.01)
        assertEquals(30.0, AiPostEditVerifier.parseRequestedDurationSec("30-second reel")!!, 0.01)
        assertEquals(60.0, AiPostEditVerifier.parseRequestedDurationSec("trim to 1 min")!!, 0.01)
        assertEquals(90.0, AiPostEditVerifier.parseRequestedDurationSec("make it 1.5 minutes")!!, 0.01)
        assertEquals(90.0, AiPostEditVerifier.parseRequestedDurationSec("1m 30s highlight")!!, 0.01)
        assertEquals(30.0, AiPostEditVerifier.parseRequestedDurationSec("target 0:30")!!, 0.01)
        assertNull(AiPostEditVerifier.parseRequestedDurationSec("convert to 9:16 vertical reel"))

        val uncut80s = makeSingleClipProject(durationMs = 80_000L)
        val targetSec = AiPostEditVerifier.parseRequestedDurationSec("make a 30sec video")
        assertNotNull(targetSec)

        val report = AiPostEditVerifier.verifyAndAutoFix(
            beforeProject = uncut80s,
            afterProject = uncut80s,
            targetDurationSec = targetSec,
            autoFix = true
        )
        assertTrue("80s vs 30s target MUST be CRITICAL", report.hasCritical)
        assertTrue(report.criticalIssues.any { it.code == "DURATION_DRIFT" && it.severity == QcSeverity.CRITICAL })

        // Even a 20% drift (> 15%) must be CRITICAL
        val drifted36s = makeSingleClipProject(durationMs = 36_000L)
        val driftReport = AiPostEditVerifier.verify(
            afterProject = drifted36s,
            targetDurationSec = 30.0
        )
        assertTrue(driftReport.criticalIssues.any { it.code == "DURATION_DRIFT" && it.severity == QcSeverity.CRITICAL })
    }

    @Test
    fun cachedSrtMaterializesOnSubTrack_evenWhenPatchHasEmptyCaptions_andStyleSubtitlesApplies() {
        val project = makeSingleClipProject(durationMs = 30_000L)
        val cachedSrt = listOf(
            AiCaptionPlan(startSec = 1.0, endSec = 3.0, text = "Hello world"),
            AiCaptionPlan(startSec = 4.0, endSec = 6.5, text = "Welcome back"),
            AiCaptionPlan(startSec = 8.0, endSec = 10.5, text = "Watch this cut")
        )
        val ops = listOf(
            AiEditOperation(op = "style_subtitles", fontKey = "bebas", colorHex = "#FFFF00", hasBackgroundPill = true)
        )

        val exec = AiToolExecutor.applyOperationsToProject(
            baseProject = project,
            operations = ops,
            captionsFallback = cachedSrt,
            safeZonePreset = SafeZonePreset.OFF
        )
        val subs = exec.project.textOverlays.filter { it.isSubtitle }
        assertEquals(3, subs.size)
        assertTrue(subs.all { it.colorHex == 0xFFFFFF00L && it.hasBackgroundPill })
    }

    @Test
    fun raw80sClip_target30sReelWithCachedSrtAndMusic_producesMultiCutsSubsDuckedMusicAndPassesQc() {
        val baseProject = makeSingleClipProject(durationMs = 80_000L)
        val srcClip = baseProject.clips.first()
        val cachedSrt = (0 until 16).map { i ->
            AiCaptionPlan(
                startSec = i * 4.8 + 0.3,
                endSec = i * 4.8 + 3.8,
                text = "Segment ${i + 1} line"
            )
        }
        val speechWindows = (0 until 16).map { i ->
            TimeRangeSec(startSec = i * 4.8 + 0.2, endSec = i * 4.8 + 4.0)
        }
        val silences = (0 until 15).map { i ->
            TimeRangeSec(startSec = i * 4.8 + 4.0, endSec = (i + 1) * 4.8 + 0.2)
        }
        // Simulate LLM omitting cuts and captions in a 1-clip plan
        val weakPlan = AiEditPlan(
            mode = "patch",
            aspectRatio = "9:16",
            colorPreset = "crisp",
            musicVolume = 0.25,
            clips = emptyList(),
            captions = emptyList(),
            operations = listOf(AiEditOperation(op = "set_color", colorPreset = "crisp"))
        )

        // Ensure unedited 1-clip + "30sec reel" routes to rebuild mode
        val usePatch = AiToolExecutor.shouldUsePatchMode(
            plan = weakPlan,
            baseProject = baseProject,
            analysisEditedFlag = false,
            userPrompt = "make a 30sec reel with captions"
        )
        assertFalse("Unedited 1-clip duration/reel request should route to rebuild", usePatch)

        val requestedTarget = AiPostEditVerifier.parseRequestedDurationSec("make a 30sec reel with captions")
        assertEquals(30.0, requestedTarget!!, 0.01)

        val rebuilt = AiTimelineBuilder.applyPlanToProject(
            baseProject = baseProject,
            sourceClip = srcClip,
            plan = weakPlan,
            speechWindows = speechWindows,
            silenceRanges = silences,
            cachedCaptionsFallback = cachedSrt,
            musicCachePath = "/tmp/bgm.mp3",
            musicUriString = "content://media/bgm.mp3",
            musicDisplayName = "music.mp3",
            musicDurationMs = 90_000L,
            targetDurationOverrideSec = requestedTarget
        )

        assertTrue("Expected multiple cut clips, got ${rebuilt.clips.size}", rebuilt.clips.size >= 2)
        val totalSec = rebuilt.totalDurationMs / 1000.0
        assertTrue("Expected total duration ~25.5-34.5s, got ${totalSec}s", totalSec in 25.5..34.5)

        val subs = rebuilt.textOverlays.filter { it.isSubtitle }
        assertTrue("Expected remapped subtitles on Sub track", subs.isNotEmpty())

        val musicTrack = rebuilt.audioTracks.firstOrNull { it.linkGroupId == null }
        assertNotNull("Expected background music track", musicTrack)
        assertTrue("Music should duck under speech", musicTrack!!.duckUnderSpeech)
        assertTrue("Music volume should be ducked <= 0.30", musicTrack.volume <= 0.30f)

        val qc = AiPostEditVerifier.verifyAndAutoFix(
            beforeProject = baseProject,
            afterProject = rebuilt,
            targetDurationSec = requestedTarget,
            autoFix = true
        )
        assertFalse("Expected no CRITICAL QC issues, got ${qc.criticalIssues}", qc.hasCritical)
    }

    @Test
    fun computeRepairPromptIfNeeded_skipsRepairWhenValidOpsExistAndOnlyOneSkipped() {
        val multiProject = makeTwoClipProject()
        val plan = AiEditPlan(
            mode = "patch",
            operations = listOf(
                AiEditOperation(op = "set_color", clipId = "clip_a", colorPreset = "crisp"),
                AiEditOperation(op = "set_color", clipId = "clip_b", colorPreset = "film"),
                AiEditOperation(op = "trim_clip", clipId = null, trimStartSec = 0.0, trimEndSec = 5.0)
            )
        )
        val repair = AiDirectorService.computeRepairPromptIfNeeded(plan, multiProject, SafeZonePreset.OFF)
        assertNull("Should not waste tokens repairing when >=1 valid op exists and only 1 failed", repair)
    }

    @Test
    fun geminiRanking_demotesExperimentalAndNonHeliumGemini4BelowStable25Flash() {
        val listJson = """
            {
              "models": [
                {"name": "models/gemini-4-experimental", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-4-pro", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-2.5-flash", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-2.5-flash-lite", "supportedGenerationMethods": ["generateContent"]}
              ]
            }
        """.trimIndent()
        val ranked = AiDirectorService.rankAvailableGeminiModels(listJson)
        assertEquals("gemini-2.5-flash", ranked.first())
    }

    @Test
    fun buildUserPrompt_injectsTargetDurationAndTrimsDuplicateProseArraysWithJsonSnapshot() {
        val analysis = AiMediaAnalysis(
            durationSec = 80.0,
            width = 1080,
            height = 1920,
            hasAudio = true,
            silenceRanges = (0 until 100).map { TimeRangeSec(it * 0.7, it * 0.7 + 0.3) },
            speechRanges = (0 until 100).map { TimeRangeSec(it * 0.7 + 0.3, it * 0.7 + 0.7) },
            beatTimestampsSec = (0 until 120).map { it * 0.6 },
            faceSamples = emptyList(),
            fineSpeechWindows = (0 until 200).map { TimeRangeSec(it * 0.4, it * 0.4 + 0.3) },
            timelineSnapshotSummary = """{"project":{"revision":1}}"""
        )
        val prompt = AiDirectorService.buildUserPrompt(
            userPrompt = "make a 30sec reel",
            analysis = analysis,
            hasBackgroundMusic = false,
            includeSpeechTranscript = false
        )
        assertTrue(prompt.contains("TARGET FINAL DURATION: 30.00s"))
        assertFalse("Should skip duplicate HIGH-RES SPEECH WINDOWS when TIMELINE_JSON + speechRanges present", prompt.contains("HIGH-RES SPEECH WINDOWS"))
    }
}

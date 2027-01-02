package com.example

import com.example.data.AiPostEditVerifier
import com.example.data.AiRequestComplexity
import com.example.data.AiTimelineInspector
import com.example.data.AiToolExecutor
import com.example.data.QcSeverity
import com.example.model.AiCaptionPlan
import com.example.model.AiEditOperation
import com.example.model.AiMediaClipDigest
import com.example.model.AspectRatioPreset
import com.example.model.AssetStatus
import com.example.model.EditorAudioTrack
import com.example.model.EditorClip
import com.example.model.EditorProject
import com.example.model.EditorTextOverlay
import com.example.model.EditorTrack
import com.example.model.EditorTrackType
import com.example.model.MediaAsset
import com.example.model.MediaAssetType
import com.example.model.SafeZonePreset
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AiInspectorAndQcTest {

    private fun tracks(): List<EditorTrack> = listOf(
        EditorTrack(id = EditorClip.DEFAULT_VIDEO_TRACK_ID, type = EditorTrackType.VIDEO, name = "V1", orderIndex = 0),
        EditorTrack(id = "track_v2", type = EditorTrackType.VIDEO, name = "V2", orderIndex = 1),
        EditorTrack(id = "track_v3_empty", type = EditorTrackType.VIDEO, name = "V3", orderIndex = 2),
        EditorTrack(id = EditorAudioTrack.DEFAULT_AUDIO_TRACK_ID, type = EditorTrackType.AUDIO, name = "A1", orderIndex = 0),
        EditorTrack(id = "track_a_music", type = EditorTrackType.AUDIO, name = "Music", orderIndex = 1),
        EditorTrack(id = EditorTextOverlay.DEFAULT_TEXT_TRACK_ID, type = EditorTrackType.TEXT, name = "T1", orderIndex = 0),
        EditorTrack(id = EditorTextOverlay.DEFAULT_SUBTITLE_TRACK_ID, type = EditorTrackType.TEXT, name = "Sub", orderIndex = 1)
    )

    private fun videoClip(
        id: String,
        trackId: String = EditorClip.DEFAULT_VIDEO_TRACK_ID,
        startMs: Long = 0L,
        durMs: Long = 5_000L,
        hasAudio: Boolean = true,
        muted: Boolean = false,
        volume: Float = 1f,
        fadeInMs: Long = 0L,
        fadeOutMs: Long = 0L,
        isReversed: Boolean = false,
        reversedCachePath: String? = null,
        linkGroupId: String? = null,
        assetId: String? = null
    ): EditorClip = EditorClip(
        id = id,
        assetId = assetId,
        trackId = trackId,
        sourceUriString = "content://media/video/$id",
        cachePath = "/tmp/$id.mp4",
        displayName = "$id.mp4",
        isImage = false,
        sourceDurationMs = maxOf(durMs, 250L),
        trimStartMs = 0L,
        trimEndMs = maxOf(durMs, 250L),
        timelineStartMs = startMs,
        width = 1080,
        height = 1920,
        fps = 30f,
        hasAudio = hasAudio,
        muted = muted,
        volume = volume,
        fadeInMs = fadeInMs,
        fadeOutMs = fadeOutMs,
        isReversed = isReversed,
        reversedCachePath = reversedCachePath,
        linkGroupId = linkGroupId
    )

    private fun musicTrack(
        id: String = "mus_1",
        volume: Float = 0.65f,
        duckUnderSpeech: Boolean = false,
        startMs: Long = 0L,
        durMs: Long = 10_000L
    ): EditorAudioTrack = EditorAudioTrack(
        id = id,
        trackId = "track_a_music",
        sourceUriString = "content://media/audio/$id",
        cachePath = "/tmp/$id.mp3",
        displayName = "bg_music.mp3",
        durationMs = durMs,
        trimStartMs = 0L,
        trimEndMs = durMs,
        startOffsetMs = startMs,
        volume = volume,
        duckUnderSpeech = duckUnderSpeech
    )

    @Test
    fun jsonInspectorIncludesEmptyTracksGapsOverlapsMissingAssetsAndOmitsDefaults() {
        val missingAsset = MediaAsset(
            assetId = "asset_missing",
            sourceUriString = "content://media/video/missing",
            cachePath = "/tmp/missing.mp4",
            displayName = "missing.mp4",
            mediaType = MediaAssetType.VIDEO,
            durationMs = 4_000L,
            isAvailable = false,
            processingStatus = AssetStatus.MISSING
        )
        val proj = EditorProject(
            id = "proj_insp",
            title = "Inspector Test",
            updatedAtMs = 1L,
            revision = 4L,
            aspectRatio = AspectRatioPreset.R_9_16,
            tracks = tracks(),
            mediaAssets = listOf(missingAsset),
            clips = listOf(
                videoClip("c0", startMs = 0L, durMs = 4_000L),
                // Gap of 1.0s before c1 on V1
                videoClip("c1", startMs = 5_000L, durMs = 4_000L),
                // Overlap of 1.0s with c1 on V1
                videoClip("c2", startMs = 8_000L, durMs = 3_000L),
                // Unmuted B-roll on V2 overlapping V1 dialogue
                videoClip("broll_1", trackId = "track_v2", startMs = 1_000L, durMs = 2_000L, hasAudio = true, muted = false)
            ),
            textOverlays = listOf(
                EditorTextOverlay(
                    id = "sub_1",
                    trackId = EditorTextOverlay.DEFAULT_SUBTITLE_TRACK_ID,
                    text = "Hello world",
                    startMs = 0L,
                    endMs = 1_500L,
                    isSubtitle = true
                )
            )
        )

        // Color prompt -> should NOT send full subtitles array, only subtitleCount + subtitleRanges
        val compactJson = AiTimelineInspector.buildCompactJsonSnapshot(
            project = proj,
            safeZonePreset = SafeZonePreset.REELS,
            userPrompt = "Apply teal_orange color grade"
        )
        assertFalse("JSON must be minified without newlines", compactJson.contains('\n'))

        val root = JSONObject(compactJson)
        assertEquals(4L, root.getJSONObject("project").getLong("revision"))
        assertEquals("Reels", root.getJSONObject("project").getString("safeZone"))

        // Empty track V3 must still appear
        val trackIds = (0 until root.getJSONArray("tracks").length())
            .map { root.getJSONArray("tracks").getJSONObject(it).getString("id") }
        assertTrue("Empty track track_v3_empty must be included", "track_v3_empty" in trackIds)

        // Default fields omitted on c0
        val c0Obj = (0 until root.getJSONArray("clips").length())
            .map { root.getJSONArray("clips").getJSONObject(it) }
            .first { it.getString("id") == "c0" }
        assertFalse(c0Obj.has("speed"))
        assertFalse(c0Obj.has("muted"))
        assertFalse(c0Obj.has("isReversed"))
        assertFalse(c0Obj.has("colorPreset"))
        assertFalse(c0Obj.has("transitionIn"))

        // Subtitles compacted when prompt doesn't mention subtitles
        assertFalse(root.has("subtitles"))
        assertEquals(1, root.getInt("subtitleCount"))
        assertTrue(root.has("subtitleRanges"))

        // Diagnostics detect gap, overlap, missing media, unmuted B-roll
        val diag = root.getJSONObject("diagnostics")
        assertEquals(1, diag.getJSONArray("gaps").length())
        assertEquals(1, diag.getJSONArray("overlaps").length())
        assertEquals("asset_missing", diag.getJSONArray("missingMediaIds").getString(0))
        assertEquals("broll_1", diag.getJSONArray("unmutedBrollIds").getString(0))

        // Subtitle prompt -> full subtitles[] included
        val subJson = AiTimelineInspector.buildCompactJsonSnapshot(
            project = proj,
            safeZonePreset = SafeZonePreset.REELS,
            userPrompt = "Make subtitles yellow and fix typos"
        )
        assertTrue(JSONObject(subJson).has("subtitles"))
    }

    @Test
    fun compactTranscriptSamplesUniformlyUnderTokenBudget() {
        val cues = (0 until 400).map { i ->
            AiCaptionPlan(
                startSec = i.toDouble(),
                endSec = i + 0.8,
                text = "Line number $i spoken clearly on camera right now"
            )
        }
        val compacted = AiTimelineInspector.buildCompactTranscript(cues, maxTokenBudget = 500)
        assertTrue("Expected compact transcript <= 2000 chars, got ${compacted.length}", compacted.length <= 2000)
        assertTrue("First line should be kept", compacted.startsWith("0.00-"))
        assertTrue("Last line should be represented", compacted.contains("399.00-") || compacted.contains("398"))
    }

    @Test
    fun complexityRouterSeparatesSimplePatchFromComplexMultiStage() {
        val singleProj = EditorProject(
            id = "p1",
            title = "Single",
            updatedAtMs = 1L,
            tracks = tracks(),
            clips = listOf(videoClip("c0"))
        )
        val multiProj = singleProj.copy(
            clips = listOf(videoClip("c0", startMs = 0L), videoClip("c1", startMs = 5_000L))
        )

        assertEquals(
            AiRequestComplexity.SIMPLE_PATCH,
            AiTimelineInspector.classifyRequestComplexity("Make subtitles yellow", singleProj)
        )
        assertEquals(
            AiRequestComplexity.SIMPLE_PATCH,
            AiTimelineInspector.classifyRequestComplexity("Apply teal_orange color", multiProj)
        )
        assertEquals(
            AiRequestComplexity.COMPLEX_MULTI_STAGE,
            AiTimelineInspector.classifyRequestComplexity(
                "Make a 40s reel with energetic cuts, B-roll, captions, and music",
                multiProj,
                hasMusic = true
            )
        )
        assertEquals(
            AiRequestComplexity.COMPLEX_MULTI_STAGE,
            AiTimelineInspector.classifyRequestComplexity(
                "Create a beat sync montage with transitions and B-roll",
                multiProj
            )
        )
    }

    @Test
    fun postEditQcDetectsAllRequiredIssuesAndAutoFixesDeterministicOnes() {
        val lockedTrack = EditorTrack(id = "track_locked", type = EditorTrackType.VIDEO, name = "VLock", orderIndex = 3, locked = true)
        val before = EditorProject(
            id = "p_qc",
            title = "QC",
            updatedAtMs = 1L,
            aspectRatio = AspectRatioPreset.R_9_16,
            tracks = tracks() + lockedTrack,
            clips = listOf(
                videoClip("locked_c", trackId = "track_locked", startMs = 0L, durMs = 3_000L, muted = false)
            )
        )

        val after = before.copy(
            clips = listOf(
                // Locked clip mutated
                videoClip("locked_c", trackId = "track_locked", startMs = 0L, durMs = 3_000L, muted = true),
                // V1 clips with gap, hard cut (0ms fade), and overlap
                videoClip("v1_a", startMs = 0L, durMs = 4_000L, fadeOutMs = 0L),
                videoClip("v1_b", startMs = 5_000L, durMs = 4_000L, fadeInMs = 0L, fadeOutMs = 0L),
                videoClip("v1_c", startMs = 8_000L, durMs = 4_000L),
                // Missing reversed file
                videoClip("rev_bad", trackId = "track_v2", startMs = 12_500L, durMs = 2_000L, isReversed = true, reversedCachePath = null, muted = true),
                // Unmuted B-roll over dialogue
                videoClip("broll_loud", trackId = "track_v2", startMs = 1_000L, durMs = 2_000L, hasAudio = true, muted = false)
            ),
            audioTracks = listOf(
                musicTrack(volume = 0.72f, duckUnderSpeech = false, startMs = 0L, durMs = 8_000L)
            ),
            textOverlays = listOf(
                EditorTextOverlay(
                    id = "cap_oob",
                    trackId = EditorTextOverlay.DEFAULT_SUBTITLE_TRACK_ID,
                    text = "Too low",
                    startMs = 0L,
                    endMs = 2_000L,
                    normalizedX = 0.96f,
                    normalizedY = 0.93f,
                    isSubtitle = true
                )
            )
        )

        val report = AiPostEditVerifier.verify(
            beforeProject = before,
            afterProject = after,
            safeZonePreset = SafeZonePreset.REELS,
            targetDurationSec = 40.0
        )
        val codes = report.issues.map { it.code }.toSet()
        assertTrue("Expected V1_GAP in $codes", "V1_GAP" in codes)
        assertTrue("Expected SAME_TRACK_OVERLAP in $codes", "SAME_TRACK_OVERLAP" in codes)
        assertTrue("Expected MISSING_REVERSED_MEDIA in $codes", "MISSING_REVERSED_MEDIA" in codes)
        assertTrue("Expected UNMUTED_BROLL in $codes", "UNMUTED_BROLL" in codes)
        assertTrue("Expected LOUD_MUSIC in $codes", "LOUD_MUSIC" in codes)
        assertTrue("Expected CAPTION_OUT_OF_BOUNDS in $codes", "CAPTION_OUT_OF_BOUNDS" in codes)
        assertTrue("Expected LOCKED_TRACK_MODIFIED in $codes", "LOCKED_TRACK_MODIFIED" in codes)
        assertTrue("Expected DURATION_DRIFT in $codes", "DURATION_DRIFT" in codes)

        // Auto-fix resolves deterministic issues locally without LLM calls
        val cleanable = EditorProject(
            id = "p_fix",
            title = "AutoFix",
            updatedAtMs = 1L,
            aspectRatio = AspectRatioPreset.R_9_16,
            tracks = tracks(),
            clips = listOf(
                videoClip("c0", startMs = 0L, durMs = 3_000L, fadeOutMs = 0L),
                videoClip("c1", startMs = 3_800L, durMs = 3_000L, fadeInMs = 0L),
                videoClip("b0", trackId = "track_v2", startMs = 500L, durMs = 2_000L, hasAudio = true, muted = false)
            ),
            audioTracks = listOf(musicTrack(volume = 0.7f, duckUnderSpeech = false)),
            textOverlays = listOf(
                EditorTextOverlay(
                    id = "s0",
                    trackId = EditorTextOverlay.DEFAULT_SUBTITLE_TRACK_ID,
                    text = "Caption",
                    startMs = 0L,
                    endMs = 2_000L,
                    normalizedY = 0.94f,
                    isSubtitle = true
                )
            )
        )
        val fixed = AiPostEditVerifier.verifyAndAutoFix(
            afterProject = cleanable,
            safeZonePreset = SafeZonePreset.REELS,
            autoFix = true
        )
        assertTrue(fixed.autoFixedCount > 0)
        assertFalse(fixed.needsAiRepair)
        val outC1 = fixed.repairedProject.clips.first { it.id == "c1" }
        assertEquals("V1 gap should be closed", 3_000L, outC1.timelineStartMs)
        assertTrue("80ms cross-cut fade should be applied", outC1.fadeInMs >= 40L)
        assertTrue("V2 B-roll should be muted", fixed.repairedProject.clips.first { it.id == "b0" }.muted)
        val outMus = fixed.repairedProject.audioTracks.first()
        assertTrue("Loud music should be ducked", outMus.duckUnderSpeech && outMus.volume <= 0.30f)
        val outSub = fixed.repairedProject.textOverlays.first()
        assertTrue("Caption should be clamped inside REELS safe zone", outSub.normalizedY <= 0.75f)
    }

    @Test
    fun singlePassQcRepairNeverLoopsInfinitely() = runBlocking {
        val broken = EditorProject(
            id = "p_loop",
            title = "Loop Guard",
            updatedAtMs = 1L,
            tracks = tracks(),
            clips = listOf(
                videoClip("rev_missing", isReversed = true, reversedCachePath = null)
            )
        )
        var repairCalls = 0
        val (report, calls) = AiPostEditVerifier.runSinglePassQcRepair(
            initialProject = broken,
            safeZonePreset = SafeZonePreset.OFF
        ) { proj, prompt, issues ->
            repairCalls++
            assertTrue(prompt.contains("MISSING_REVERSED_MEDIA"))
            assertTrue(issues.isNotEmpty())
            // Simulate AI repair failing to fix the critical issue
            proj
        }
        assertEquals("Repair callback MUST be invoked at most once", 1, repairCalls)
        assertEquals(1, calls)
        assertTrue("Critical issue remains surfaced clearly", report.hasCritical)
        assertFalse("needsAiRepair must be false after single attempt", report.needsAiRepair)
    }

    @Test
    fun normalizeAudioByAudioIdUsesLinkedClipRmsAndSkipsWhenUnmeasured() {
        val linkedClip = videoClip("c_link", linkGroupId = "lg_1", startMs = 0L, durMs = 5_000L)
        val linkedAud = EditorAudioTrack(
            id = "aud_linked",
            trackId = EditorAudioTrack.DEFAULT_AUDIO_TRACK_ID,
            sourceUriString = "content://media/audio/linked",
            cachePath = "/tmp/linked.m4a",
            displayName = "linked.m4a",
            durationMs = 5_000L,
            volume = 0.6f,
            linkGroupId = "lg_1"
        )
        val unmeasuredAud = EditorAudioTrack(
            id = "aud_unmeasured",
            trackId = "track_a_music",
            sourceUriString = "content://media/audio/unm",
            cachePath = "/tmp/unm.mp3",
            displayName = "unm.mp3",
            durationMs = 5_000L,
            volume = 0.42f
        )
        val proj = EditorProject(
            id = "p_norm",
            title = "Norm",
            updatedAtMs = 1L,
            tracks = tracks(),
            clips = listOf(linkedClip),
            audioTracks = listOf(linkedAud, unmeasuredAud)
        )
        val digests = listOf(
            AiMediaClipDigest(
                clipId = "c_link",
                displayName = "c_link.mp4",
                timelineStartSec = 0.0,
                timelineEndSec = 5.0,
                durationSec = 5.0,
                hasAudio = true,
                rmsDbfs = -22.0,
                isDialogueClip = true
            )
        )

        // 1. audioId linked to c_link uses c_link's rmsDbfs (-22 -> -16 dBFS boost)
        val linkedRes = AiToolExecutor.applyOperationsToProject(
            baseProject = proj,
            operations = listOf(AiEditOperation(op = "normalize_audio", audioId = "aud_linked", targetDbfs = -16.0)),
            clipDigests = digests
        )
        assertEquals(1, linkedRes.appliedCount)
        val boostedVol = linkedRes.project.audioTracks.first { it.id == "aud_linked" }.volume
        assertTrue("Expected boosted volume from linked clip RMS, got $boostedVol", boostedVol > 1.5f)

        // 2. audioId with no RMS measurement MUST skip (skippedCount++) and preserve volume (0.42f)
        val skipRes = AiToolExecutor.applyOperationsToProject(
            baseProject = proj,
            operations = listOf(AiEditOperation(op = "normalize_audio", audioId = "aud_unmeasured", targetDbfs = -16.0)),
            clipDigests = digests
        )
        assertEquals(0, skipRes.appliedCount)
        assertEquals(1, skipRes.skippedCount)
        assertEquals(0.42f, skipRes.project.audioTracks.first { it.id == "aud_unmeasured" }.volume, 0.001f)
        assertNotNull(skipRes.validationIssues.firstOrNull { it.reason.contains("no_rms_measurement") })
    }
}

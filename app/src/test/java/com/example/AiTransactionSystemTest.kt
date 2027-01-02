package com.example

import com.example.data.AiPlanValidator
import com.example.data.AiToolExecutor
import com.example.data.EditorStorage
import com.example.model.AiEditOperation
import com.example.model.AiEditPlan
import com.example.model.AiMediaAnalysis
import com.example.model.AiPendingPlanPreview
import com.example.model.AspectRatioPreset
import com.example.model.EditorAudioTrack
import com.example.model.EditorClip
import com.example.model.EditorProject
import com.example.model.EditorTextOverlay
import com.example.model.EditorTrack
import com.example.model.EditorTrackType
import com.example.model.EditorTransitionType
import com.example.model.SafeZonePreset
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
class AiTransactionSystemTest {

    private fun baseTracks(): List<EditorTrack> = listOf(
        EditorTrack(id = EditorClip.DEFAULT_VIDEO_TRACK_ID, type = EditorTrackType.VIDEO, name = "V1", orderIndex = 0),
        EditorTrack(id = "track_v2", type = EditorTrackType.VIDEO, name = "V2", orderIndex = 1),
        EditorTrack(id = EditorAudioTrack.DEFAULT_AUDIO_TRACK_ID, type = EditorTrackType.AUDIO, name = "A1", orderIndex = 0),
        EditorTrack(id = EditorTextOverlay.DEFAULT_TEXT_TRACK_ID, type = EditorTrackType.TEXT, name = "T1", orderIndex = 0),
        EditorTrack(id = EditorTextOverlay.DEFAULT_SUBTITLE_TRACK_ID, type = EditorTrackType.TEXT, name = "Sub", orderIndex = 1)
    )

    private fun makeClip(
        id: String,
        trackId: String = EditorClip.DEFAULT_VIDEO_TRACK_ID,
        durationMs: Long = 8_000L,
        timelineStartMs: Long = 0L,
        hasAudio: Boolean = true,
        linkGroupId: String? = null
    ): EditorClip = EditorClip(
        id = id,
        trackId = trackId,
        sourceUriString = "content://media/video/$id",
        cachePath = "/tmp/$id.mp4",
        displayName = "$id.mp4",
        isImage = false,
        sourceDurationMs = durationMs,
        trimStartMs = 0L,
        trimEndMs = durationMs,
        timelineStartMs = timelineStartMs,
        width = 1080,
        height = 1920,
        fps = 30f,
        hasAudio = hasAudio,
        linkGroupId = linkGroupId
    )

    private fun makeProject(
        clips: List<EditorClip> = listOf(makeClip("c0")),
        audioTracks: List<EditorAudioTrack> = emptyList(),
        textOverlays: List<EditorTextOverlay> = emptyList(),
        revision: Long = 1L
    ): EditorProject = EditorProject(
        id = "proj_tx_1",
        title = "TX Test",
        updatedAtMs = 1_700_000_000_000L,
        revision = revision,
        aspectRatio = AspectRatioPreset.R_9_16,
        tracks = baseTracks(),
        clips = clips,
        audioTracks = audioTracks,
        textOverlays = textOverlays
    ).ensureTracksAndClamp()

    private fun emptyAnalysis(durationSec: Double = 8.0): AiMediaAnalysis = AiMediaAnalysis(
        durationSec = durationSec,
        width = 1080,
        height = 1920,
        hasAudio = true,
        silenceRanges = emptyList(),
        speechRanges = emptyList(),
        beatTimestampsSec = emptyList(),
        faceSamples = emptyList()
    )

    @Test
    fun revisionFieldPersistsAndDefaultsToZeroForLegacyDrafts() {
        val proj = makeProject(revision = 7L)
        val encoded = EditorStorage.encodeProject(proj)
        assertEquals(7L, encoded.getLong("revision"))
        val decoded = EditorStorage.decodeProject(encoded)
        assertEquals(7L, decoded.revision)

        val legacyJson = JSONObject(encoded.toString()).apply { remove("revision") }
        val legacyDecoded = EditorStorage.decodeProject(legacyJson)
        assertEquals(0L, legacyDecoded.revision)
    }

    @Test
    fun revisionConflictDetectionRevalidatesAgainstMutatedProject() {
        val original = makeProject(
            clips = listOf(makeClip("c0", timelineStartMs = 0L), makeClip("c1", timelineStartMs = 8_000L)),
            revision = 3L
        )
        val ops = listOf(
            AiEditOperation(op = "set_color", clipId = "c0", colorPreset = "noir"),
            AiEditOperation(op = "trim_clip", clipId = "c1", trimStartSec = 1.0, trimEndSec = 6.0)
        )
        val pending = AiPendingPlanPreview(
            prompt = "Grade and trim",
            plan = AiEditPlan(mode = "patch", operations = ops),
            analysis = emptyAnalysis(),
            targetClipId = "c0",
            usePatchMode = true,
            actionLines = listOf("Color c0 Noir", "Trim c1"),
            baseProjectRevision = original.revision,
            operations = ops
        )

        // User deletes c1 and increments revision while previewing.
        val mutated = original.copy(
            revision = 5L,
            clips = listOf(original.clips.first { it.id == "c0" })
        )

        val revalidated = AiToolExecutor.revalidatePendingPreview(
            currentProject = mutated,
            pending = pending,
            safeZonePreset = SafeZonePreset.OFF
        )

        assertTrue(revalidated.hasRevisionConflict)
        assertEquals(5L, revalidated.baseProjectRevision)
        assertNotNull(revalidated.conflictMessage)
        assertTrue(revalidated.conflictMessage!!.contains("rev 3 → 5"))
        // Only c0 op remains valid; c1 trim is skipped cleanly.
        assertEquals(1, revalidated.operations.size)
        assertEquals("c0", revalidated.operations.first().clipId)
        assertEquals(1, revalidated.validationIssues.count { it.wasSkipped })
        assertEquals(setOf(0), revalidated.approvedOpIndices)
    }

    @Test
    fun strictStableIdsRejectMissingIdsAndSupportTempIdChainingAfterSplit() {
        val proj = makeProject(
            clips = listOf(makeClip("c0", durationMs = 10_000L)),
            textOverlays = listOf(
                EditorTextOverlay(
                    id = "txt_1",
                    trackId = EditorTextOverlay.DEFAULT_TEXT_TRACK_ID,
                    text = "Title",
                    startMs = 0L,
                    endMs = 3_000L
                )
            )
        )

        val missingIdOps = listOf(
            AiEditOperation(op = "split_clip", clipIndex = 0, atTimelineSec = 5.0),
            AiEditOperation(op = "trim_clip", clipIndex = 0, trimStartSec = 1.0, trimEndSec = 8.0),
            AiEditOperation(op = "delete_clip", clipIndex = 0),
            AiEditOperation(op = "duplicate_clip", clipIndex = 0),
            AiEditOperation(op = "freeze_frame", clipIndex = 0, atTimelineSec = 2.0),
            AiEditOperation(op = "place_broll", clipIndex = 0, targetTrack = "V2", timelineStartSec = 1.0, durationSec = 2.0),
            AiEditOperation(op = "update_text", textIndex = 0, text = "No ID"),
            AiEditOperation(op = "delete_text", textIndex = 0)
        )
        val validation = AiPlanValidator.validate(proj, missingIdOps)
        assertEquals("All 8 strict ops without stable IDs must be rejected", 0, validation.validOps.size)
        assertEquals(8, validation.issues.count { it.wasSkipped })

        // Valid chained split_clip(tempId = "right_half") -> set_color & set_transition
        val chainedOps = listOf(
            AiEditOperation(op = "split_clip", clipId = "c0", atTimelineSec = 4.0, tempId = "right_half"),
            AiEditOperation(op = "set_color", clipId = "right_half", colorPreset = "noir"),
            AiEditOperation(op = "set_transition", clipId = "right_half", transitionIn = "crossfade", transitionDurationSec = 0.5)
        )
        val tx = AiToolExecutor.executeTransaction(proj, chainedOps)
        assertFalse(tx.rolledBack)
        assertEquals(3, tx.appliedOps.size)
        assertEquals(2, tx.afterProject.clips.size)

        val sorted = tx.afterProject.clips.sortedBy { it.timelineStartMs }
        val left = sorted[0]
        val right = sorted[1]
        assertEquals("Original", left.colorGrade.presetName)
        assertEquals(EditorTransitionType.NONE, left.transitionInType)
        assertEquals("Noir", right.colorGrade.presetName)
        assertEquals(EditorTransitionType.CROSSFADE, right.transitionInType)
        assertEquals(500L, right.transitionInDurationMs)
    }

    @Test
    fun transactionRollsBackEntireBatchOnInvariantViolations() {
        val proj = makeProject(
            clips = listOf(makeClip("c0", durationMs = 8_000L)),
            revision = 4L
        )
        val ops = listOf(
            AiEditOperation(op = "set_color", clipId = "c0", colorPreset = "noir"),
            AiEditOperation(op = "set_clip_speed", clipId = "c0", speed = 1.5)
        )

        // 1. Duplicate clip ID
        val dupIdTx = AiToolExecutor.executeTransaction(proj, ops) { idx, _, p ->
            if (idx == 1) p.copy(clips = p.clips + p.clips.first()) else p
        }
        assertTrue(dupIdTx.rolledBack)
        assertEquals(proj, dupIdTx.afterProject)
        assertTrue(dupIdTx.rollbackReason!!.contains("Duplicate clip id"))
        assertTrue(dupIdTx.appliedOps.isEmpty())
        assertTrue(dupIdTx.failedOps.isNotEmpty())

        // 2. Broken linkGroupId on audio
        val brokenLinkTx = AiToolExecutor.executeTransaction(proj, ops) { idx, _, p ->
            if (idx == 1) {
                p.copy(
                    audioTracks = listOf(
                        EditorAudioTrack(
                            id = "a_orphan",
                            trackId = EditorAudioTrack.DEFAULT_AUDIO_TRACK_ID,
                            sourceUriString = "content://media/audio/1",
                            cachePath = "/tmp/a.m4a",
                            displayName = "a.m4a",
                            durationMs = 4_000L,
                            trimStartMs = 0L,
                            trimEndMs = 4_000L,
                            startOffsetMs = 0L,
                            linkGroupId = "missing_link_group"
                        )
                    )
                )
            } else p
        }
        assertTrue(brokenLinkTx.rolledBack)
        assertEquals(proj, brokenLinkTx.afterProject)
        assertTrue(brokenLinkTx.rollbackReason!!.contains("Broken linkGroupId"))

        // 3. Missing trackId reference
        val missingTrackTx = AiToolExecutor.executeTransaction(proj, ops) { idx, _, p ->
            if (idx == 1) {
                p.copy(clips = p.clips.map { it.copy(trackId = "track_does_not_exist") })
            } else p
        }
        assertTrue(missingTrackTx.rolledBack)
        assertEquals(proj, missingTrackTx.afterProject)
        assertTrue(missingTrackTx.rollbackReason!!.contains("missing or non-video track"))

        // 4. NaN transform value
        val nanTx = AiToolExecutor.executeTransaction(proj, ops) { idx, _, p ->
            if (idx == 1) {
                p.copy(clips = p.clips.map { it.copy(scale = Float.NaN) })
            } else p
        }
        assertTrue(nanTx.rolledBack)
        assertEquals(proj, nanTx.afterProject)
        assertTrue(nanTx.rollbackReason!!.contains("NaN"))
    }

    @Test
    fun singleBatchSnapshotRestoresExactPreAiProjectState() {
        val before = makeProject(
            clips = listOf(makeClip("c0", durationMs = 10_000L), makeClip("c1", durationMs = 6_000L, timelineStartMs = 10_000L)),
            revision = 2L
        )
        val ops = listOf(
            AiEditOperation(op = "set_color", clipId = "c0", colorPreset = "teal_orange"),
            AiEditOperation(op = "set_transition", clipId = "c1", transitionIn = "dip_black", transitionDurationSec = 0.4),
            AiEditOperation(op = "add_text", text = "Intro", startSec = 0.5, endSec = 2.5)
        )

        val tx = AiToolExecutor.executeTransaction(before, ops)
        assertFalse(tx.rolledBack)
        assertEquals(3, tx.appliedOps.size)
        // beforeProject is an untouched isolated snapshot identical to the original
        assertEquals(before, tx.beforeProject)
        assertEquals("Original", tx.beforeProject.clips.first { it.id == "c0" }.colorGrade.presetName)
        assertEquals(0, tx.beforeProject.textOverlays.size)
        // afterProject has all 3 operations applied atomically
        assertEquals("Teal & Orange", tx.afterProject.clips.first { it.id == "c0" }.colorGrade.presetName)
        assertEquals(EditorTransitionType.DIP_BLACK, tx.afterProject.clips.first { it.id == "c1" }.transitionInType)
        assertEquals(1, tx.afterProject.textOverlays.size)
    }

    @Test
    fun pendingPlanPreviewFiltersToOnlyUserApprovedOperations() {
        val proj = makeProject(
            clips = listOf(makeClip("c0", durationMs = 8_000L), makeClip("c1", durationMs = 8_000L, timelineStartMs = 8_000L)),
            revision = 1L
        )
        val ops = listOf(
            AiEditOperation(op = "set_color", clipId = "c0", colorPreset = "noir"),
            AiEditOperation(op = "set_clip_speed", clipId = "c1", speed = 2.0),
            AiEditOperation(op = "set_transition", clipId = "c1", transitionIn = "crossfade", transitionDurationSec = 0.5)
        )
        // User unchecks index 1 (speed change)
        val preview = AiPendingPlanPreview(
            prompt = "Edit both clips",
            plan = AiEditPlan(mode = "patch", operations = ops),
            analysis = emptyAnalysis(16.0),
            targetClipId = "c0",
            usePatchMode = true,
            actionLines = listOf("Color c0 Noir", "Speed c1 2x", "Crossfade c1"),
            baseProjectRevision = proj.revision,
            operations = ops,
            approvedOpIndices = setOf(0, 2)
        )

        val approved = preview.approvedOperations()
        assertEquals(2, approved.size)
        assertEquals(listOf("set_color", "set_transition"), approved.map { it.op })

        val tx = AiToolExecutor.executeTransaction(proj, approved)
        assertFalse(tx.rolledBack)
        assertEquals("Noir", tx.afterProject.clips.first { it.id == "c0" }.colorGrade.presetName)
        assertEquals(1.0f, tx.afterProject.clips.first { it.id == "c1" }.speed, 0.001f)
        assertEquals(EditorTransitionType.CROSSFADE, tx.afterProject.clips.first { it.id == "c1" }.transitionInType)
    }
}

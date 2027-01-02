package com.example

import com.example.data.AiPlanValidator
import com.example.data.AiToolExecutor
import com.example.data.EditorStorage
import com.example.model.AiEditOperation
import com.example.model.AssetStatus
import com.example.model.EditorAudioTrack
import com.example.model.EditorClip
import com.example.model.EditorProject
import com.example.model.MediaAsset
import com.example.model.MediaAssetType
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MediaAssetRegistryTest {

    @Test
    fun legacyDraftWithoutMediaAssetsLoadsAndMigratesCleanly() {
        val legacyJson = JSONObject().apply {
            put("id", "proj_legacy_1")
            put("title", "Legacy Edit")
            put("updatedAtMs", 1_700_000_000_000L)
            put("aspectRatio", "R_9_16")
            put("tracks", JSONArray())
            put("clips", JSONArray().apply {
                put(JSONObject().apply {
                    put("id", "clip_1")
                    put("sourceUriString", "content://media/video/101")
                    put("cachePath", "/tmp/video_101.mp4")
                    put("displayName", "intro.mp4")
                    put("isImage", false)
                    put("sourceDurationMs", 8_000L)
                    put("trimStartMs", 0L)
                    put("trimEndMs", 8_000L)
                    put("width", 1080)
                    put("height", 1920)
                    put("fps", 30.0)
                    put("hasAudio", true)
                })
                put(JSONObject().apply {
                    put("id", "clip_2")
                    put("sourceUriString", "content://media/video/101")
                    put("cachePath", "/tmp/video_101.mp4")
                    put("displayName", "intro.mp4")
                    put("isImage", false)
                    put("sourceDurationMs", 8_000L)
                    put("trimStartMs", 2_000L)
                    put("trimEndMs", 6_000L)
                    put("width", 1080)
                    put("height", 1920)
                    put("fps", 30.0)
                    put("hasAudio", true)
                })
            })
            put("audioTracks", JSONArray().apply {
                put(JSONObject().apply {
                    put("id", "aud_1")
                    put("sourceUriString", "content://media/audio/202")
                    put("cachePath", "/tmp/music_202.mp3")
                    put("displayName", "bgm.mp3")
                    put("durationMs", 15_000L)
                    put("trimStartMs", 0L)
                    put("trimEndMs", 15_000L)
                    put("startOffsetMs", 0L)
                })
            })
            put("texts", JSONArray())
        }

        val loaded = EditorStorage.decodeProject(legacyJson)

        assertEquals("Expected 2 deduplicated assets (1 video + 1 audio)", 2, loaded.mediaAssets.size)
        val clip1 = loaded.clips.first { it.id == "clip_1" }
        val clip2 = loaded.clips.first { it.id == "clip_2" }
        val aud1 = loaded.audioTracks.first { it.id == "aud_1" }

        assertNotNull(clip1.assetId)
        assertEquals("Duplicate source clips must share the same MediaAsset", clip1.assetId, clip2.assetId)
        assertNotNull(aud1.assetId)
        assertNotEquals(clip1.assetId, aud1.assetId)

        val videoAsset = loaded.findMediaAsset(clip1.assetId)
        assertEquals(MediaAssetType.VIDEO, videoAsset?.mediaType)
        assertEquals(AssetStatus.READY, videoAsset?.processingStatus)
        assertTrue(videoAsset?.isAvailable == true)

        val audioAsset = loaded.findMediaAsset(aud1.assetId)
        assertEquals(MediaAssetType.AUDIO, audioAsset?.mediaType)

        // Round-trip encode/decode preserves exact assetIds
        val reEncoded = EditorStorage.encodeProject(loaded)
        val reLoaded = EditorStorage.decodeProject(reEncoded)
        assertEquals(loaded.mediaAssets.map { it.assetId }, reLoaded.mediaAssets.map { it.assetId })
        assertEquals(clip1.assetId, reLoaded.clips.first { it.id == "clip_1" }.assetId)
        assertEquals(aud1.assetId, reLoaded.audioTracks.first { it.id == "aud_1" }.assetId)
    }

    @Test
    fun reusingSameMediaAssetAcrossMultipleClipsDoesNotDuplicateOrMutate() {
        val originalAsset = MediaAsset(
            assetId = "asset-vid-1",
            sourceUriString = "content://media/video/55",
            cachePath = "/tmp/shot_55.mp4",
            displayName = "shot_55.mp4",
            mediaType = MediaAssetType.VIDEO,
            durationMs = 10_000L,
            width = 1920,
            height = 1080,
            fps = 30f,
            hasAudio = true
        )
        val audioAsset = MediaAsset(
            assetId = "asset-aud-1",
            sourceUriString = "content://media/audio/77",
            cachePath = "/tmp/whoosh_77.wav",
            displayName = "whoosh_77.wav",
            mediaType = MediaAssetType.AUDIO,
            durationMs = 2_000L,
            hasAudio = true
        )

        var project = EditorProject(title = "Reuse Test")
        val (withFirst, resolved1) = project.registerOrReuseAsset(originalAsset)
        val (withDup, resolved2) = withFirst.registerOrReuseAsset(originalAsset.copy(assetId = "different-id-same-uri"))
        val (withAudio, _) = withDup.registerOrReuseAsset(audioAsset)
        project = withAudio

        assertEquals(originalAsset.assetId, resolved1.assetId)
        assertEquals(originalAsset.assetId, resolved2.assetId)
        assertEquals(2, project.mediaAssets.size)

        val existingClip = project.createClipFromAsset(
            assetId = originalAsset.assetId,
            trackId = EditorClip.DEFAULT_VIDEO_TRACK_ID,
            timelineStartMs = 0L,
            trimStartMs = 0L,
            trimEndMs = 4_000L
        )!!
        project = project.copy(clips = listOf(existingClip)).ensureTracksAndClamp()

        val exec = AiToolExecutor.applyOperationsToProject(
            baseProject = project,
            operations = listOf(
                AiEditOperation(
                    op = "insert_clip_from_asset",
                    assetId = originalAsset.assetId,
                    targetTrack = "V2",
                    timelineStartSec = 1.5,
                    trimStartSec = 3.0,
                    trimEndSec = 6.0,
                    muteBroll = true
                ),
                AiEditOperation(
                    op = "insert_audio_from_asset",
                    assetId = audioAsset.assetId,
                    targetTrack = "A2",
                    timelineStartSec = 1.5,
                    volume = 0.7,
                    duckUnderSpeech = true
                )
            )
        )

        assertEquals(2, exec.appliedCount)
        assertEquals(0, exec.skippedCount)
        assertEquals("Assets must not be duplicated", 2, exec.project.mediaAssets.size)
        assertEquals("Original asset must remain unchanged", originalAsset, exec.project.findMediaAsset(originalAsset.assetId))
        assertEquals("Existing clip must not be modified or removed", existingClip.copy(assetId = originalAsset.assetId), exec.project.clips.first { it.id == existingClip.id })
        assertEquals(2, exec.project.clips.size)
        val insertedClip = exec.project.clips.first { it.id != existingClip.id }
        assertEquals(originalAsset.assetId, insertedClip.assetId)
        assertEquals(3_000L, insertedClip.trimStartMs)
        assertEquals(6_000L, insertedClip.trimEndMs)
        assertTrue(insertedClip.muted)
        assertEquals(1, exec.project.audioTracks.size)
        assertEquals(audioAsset.assetId, exec.project.audioTracks.first().assetId)
        assertEquals(EditorAudioTrack.DEFAULT_AUDIO_TRACK_ID != exec.project.audioTracks.first().trackId, true)
    }

    @Test
    fun validatorRejectsMissingUnavailableUnsupportedAndWrongTypeAssets() {
        val missingAsset = MediaAsset(
            assetId = "asset-missing",
            sourceUriString = "content://media/video/missing",
            cachePath = "/tmp/missing.mp4",
            displayName = "missing.mp4",
            mediaType = MediaAssetType.VIDEO,
            durationMs = 4_000L,
            isAvailable = false,
            processingStatus = AssetStatus.MISSING
        )
        val unsupportedAsset = MediaAsset(
            assetId = "asset-unsupported",
            sourceUriString = "content://media/video/bad",
            cachePath = "/tmp/bad.mkv",
            displayName = "bad.mkv",
            mediaType = MediaAssetType.VIDEO,
            durationMs = 4_000L,
            processingStatus = AssetStatus.UNSUPPORTED
        )
        val audioOnlyAsset = MediaAsset(
            assetId = "asset-audio",
            sourceUriString = "content://media/audio/sfx",
            cachePath = "/tmp/sfx.mp3",
            displayName = "sfx.mp3",
            mediaType = MediaAssetType.AUDIO,
            durationMs = 1_500L,
            hasAudio = true
        )
        val imageAsset = MediaAsset(
            assetId = "asset-image",
            sourceUriString = "content://media/image/pic",
            cachePath = "/tmp/pic.jpg",
            displayName = "pic.jpg",
            mediaType = MediaAssetType.IMAGE,
            durationMs = 4_000L,
            width = 1080,
            height = 1080,
            hasAudio = false
        )

        val project = EditorProject(
            title = "Validation Test",
            mediaAssets = listOf(missingAsset, unsupportedAsset, audioOnlyAsset, imageAsset)
        )

        val result = AiPlanValidator.validate(
            project = project,
            operations = listOf(
                AiEditOperation(op = "insert_clip_from_asset", assetId = ""),
                AiEditOperation(op = "insert_clip_from_asset", assetId = "does-not-exist"),
                AiEditOperation(op = "insert_clip_from_asset", assetId = missingAsset.assetId),
                AiEditOperation(op = "insert_clip_from_asset", assetId = unsupportedAsset.assetId),
                AiEditOperation(op = "insert_clip_from_asset", assetId = audioOnlyAsset.assetId),
                AiEditOperation(op = "insert_audio_from_asset", assetId = "missing-audio-id"),
                AiEditOperation(op = "insert_audio_from_asset", assetId = imageAsset.assetId)
            )
        )

        assertEquals(0, result.validOps.size)
        assertEquals(7, result.issues.count { it.wasSkipped })
    }
}

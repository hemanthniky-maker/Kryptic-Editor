package com.example

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.data.AiPlanValidator
import com.example.data.AiToolExecutor
import com.example.data.ApiKeyManager
import com.example.data.OfflineWhisperManager
import com.example.data.WhisperAudioFrontend
import com.example.model.AiCaptionPlan
import com.example.model.AiEditOperation
import com.example.model.AiMagicPreset
import com.example.model.AiMediaClipDigest
import com.example.model.AiSubtitleScope
import com.example.model.EditorAudioTrack
import com.example.model.EditorClip
import com.example.model.EditorProject
import com.example.model.EditorTrack
import com.example.model.EditorTrackType
import com.example.model.AspectRatioPreset
import com.example.model.FaceSample
import com.example.model.OfflineWhisperModel
import com.example.model.OfflineWhisperState
import com.example.model.SafeZoneGeometry
import com.example.model.SafeZonePreset
import com.example.model.TimeRangeSec
import com.example.util.KrypticDiagnostics
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase123AiUpgradeTest {

    private fun buildProject(
        clips: List<EditorClip>,
        tracks: List<EditorTrack> = listOf(
            EditorTrack(id = "v1", type = EditorTrackType.VIDEO, name = "V1", orderIndex = 0),
            EditorTrack(id = "a1", type = EditorTrackType.AUDIO, name = "A1", orderIndex = 0),
            EditorTrack(id = "t1", type = EditorTrackType.TEXT, name = "T1", orderIndex = 0)
        ),
        audioTracks: List<EditorAudioTrack> = emptyList()
    ): EditorProject = EditorProject(
        id = "proj_test",
        title = "Phase 123 Test",
        clips = clips,
        tracks = tracks,
        audioTracks = audioTracks
    ).ensureTracksAndClamp()

    private fun makeClip(
        id: String,
        name: String,
        durationMs: Long = 10_000L,
        timelineStartMs: Long = 0L,
        trackId: String = "v1",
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
        trackId = trackId,
        hasAudio = hasAudio,
        muted = muted
    )

    // --- Phase 1: WhisperAudioFrontend ---

    @Test
    fun whisperFrontend_logMelSpectrogram_hasExpectedShapeAndFiniteValues() {
        val sampleCount = WhisperAudioFrontend.SAMPLE_RATE * 2 // 2 seconds 440Hz tone
        val samples = FloatArray(sampleCount) { i ->
            (0.4 * sin(2.0 * PI * 440.0 * i / WhisperAudioFrontend.SAMPLE_RATE)).toFloat()
        }
        val mel = WhisperAudioFrontend.computeLogMelSpectrogram(samples)
        assertEquals(WhisperAudioFrontend.N_MELS * WhisperAudioFrontend.N_FRAMES, mel.size)
        assertTrue("All mel values must be finite", mel.all { it.isFinite() })
        assertTrue("Tone should produce non-constant energy", mel.max() > mel.min())
    }

    @Test
    fun whisperFrontend_slicePcmForSpeechRanges_seeksToLateOnsetDialogue() {
        val sampleRate = WhisperAudioFrontend.SAMPLE_RATE
        val totalSec = 20
        val pcm = ByteArray(sampleRate * 2 * totalSec)
        val buf = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
        // Put recognizable amplitude only starting at 10.0s
        for (i in 0 until sampleRate * totalSec) {
            val s: Short = if (i >= sampleRate * 10) 12_000 else 0
            buf.putShort(s)
        }
        val (sliced, offsetSec) = WhisperAudioFrontend.slicePcmForSpeechRanges(
            pcmBytes = pcm,
            speechRanges = listOf(TimeRangeSec(10.0, 15.0)),
            sampleRateHz = sampleRate,
            maxDurationSec = 45.0
        )
        assertTrue("Offset should seek near 9.75s (got $offsetSec)", offsetSec in 9.5..10.0)
        assertTrue("Sliced PCM should remain sample-aligned", sliced.size % 2 == 0)
        assertTrue("Sliced PCM should contain speech after 10s", WhisperAudioFrontend.computeRmsDbfsFromPcm(sliced) > -20.0)
    }

    @Test
    fun whisperFrontend_vocabDecodeAndTimestampSegmentation_filtersAmbientHallucinations() {
        val vocabJson = """{"Hello": 100, "Ġworld": 101, "Ġfrom": 102, "ĠKryptic": 103, "Thanks": 200, "Ġfor": 201, "Ġwatching": 202}"""
        val idToToken = WhisperAudioFrontend.parseVocabJson(vocabJson)
        val decoded = WhisperAudioFrontend.decodeTokenIds(listOf(100, 101, 102, 103), idToToken)
        assertEquals("Hello world from Kryptic", decoded)

        // Verify Whisper Large v2 multilingual token IDs & helpers
        assertEquals(50257, WhisperAudioFrontend.TOKEN_EOT)
        assertEquals(50258, WhisperAudioFrontend.TOKEN_SOT)
        assertEquals(50259, WhisperAudioFrontend.TOKEN_LANG_EN)
        assertEquals(50359, WhisperAudioFrontend.TOKEN_TRANSCRIBE)
        assertEquals(50363, WhisperAudioFrontend.TOKEN_NO_TIMESTAMPS)
        assertEquals(50364, WhisperAudioFrontend.TOKEN_TIMESTAMP_BEGIN)
        assertEquals(51864, WhisperAudioFrontend.TOKEN_TIMESTAMP_END)

        val ts10 = WhisperAudioFrontend.TOKEN_TIMESTAMP_BEGIN + 500 // 10.00s
        val ts12 = WhisperAudioFrontend.TOKEN_TIMESTAMP_BEGIN + 600 // 12.00s
        val ts13 = WhisperAudioFrontend.TOKEN_TIMESTAMP_BEGIN + 650 // 13.00s
        val ts15 = WhisperAudioFrontend.TOKEN_TIMESTAMP_BEGIN + 750 // 15.00s

        val genTokens = listOf(
            ts10, 100, 101, 102, 103, ts12,
            ts13, 200, 201, 202, ts15,
            WhisperAudioFrontend.TOKEN_EOT
        )
        assertEquals(15.0, WhisperAudioFrontend.findLastTimestampSec(genTokens, 30.0) ?: -1.0, 0.01)

        // Sparse 2s speech burst inside 10s silence should retain high peak sub-window dBFS
        val sparseAudio = FloatArray(WhisperAudioFrontend.SAMPLE_RATE * 10)
        for (i in 0 until WhisperAudioFrontend.SAMPLE_RATE * 2) {
            sparseAudio[WhisperAudioFrontend.SAMPLE_RATE * 4 + i] =
                (0.25 * sin(2.0 * PI * 300.0 * i / WhisperAudioFrontend.SAMPLE_RATE)).toFloat()
        }
        assertTrue(WhisperAudioFrontend.computePeakSubWindowRmsDbfs(sparseAudio) > -20.0)

        val cues = WhisperAudioFrontend.parseTimestampedSegments(
            generatedTokens = genTokens,
            idToToken = idToToken,
            chunkOffsetSec = 0.0,
            chunkDurationSec = 30.0
        )
        assertEquals(1, cues.size)
        assertEquals("Hello world from Kryptic", cues.first().text)
        assertEquals(10.0, cues.first().startSec, 0.05)
        assertEquals(12.0, cues.first().endSec, 0.05)

        val filtered = WhisperAudioFrontend.filterHallucinatedCues(
            listOf(
                AiCaptionPlan(0.0, 1.0, "[music]"),
                AiCaptionPlan(1.0, 2.0, "♪"),
                AiCaptionPlan(2.0, 3.0, "thanks for watching"),
                AiCaptionPlan(3.0, 4.0, "Wait let me explain this"),
                AiCaptionPlan(4.0, 5.0, "Wait let me explain this")
            )
        )
        assertEquals(1, filtered.size)
        assertEquals("Wait let me explain this", filtered.first().text)
    }

    // --- Phase 1: OfflineWhisperManager lifecycle ---

    @Test
    fun offlineWhisperManager_threeModelRegistry_readyAndDeleteWorkInAppFilesDir() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val smallModel = OfflineWhisperModel.SMALL
        val dir = OfflineWhisperManager.modelDir(context, smallModel)
        assertTrue(dir.path.endsWith("whisper_small"))
        assertEquals(80, OfflineWhisperModel.BASE.numMelBins)
        assertEquals(80, OfflineWhisperModel.SMALL.numMelBins)
        assertEquals(128, OfflineWhisperModel.LARGE_V3_TURBO.numMelBins)
        assertEquals(4, OfflineWhisperModel.LARGE_V3_TURBO.numDecoderLayers)
        assertTrue(OfflineWhisperManager.requiredArtifacts(smallModel).any { it.fileName == "encoder_model_q4.onnx" })
        assertTrue(OfflineWhisperManager.requiredArtifacts(smallModel).any { it.fileName == "decoder_model_merged_q4.onnx" })
        dir.deleteRecursively()
        OfflineWhisperManager.refreshState(context, smallModel)
        assertFalse(OfflineWhisperManager.isModelReady(context, smallModel))
        assertTrue(OfflineWhisperManager.state.value is OfflineWhisperState.NotInstalled)

        // Both legacy folders are cleaned up on delete
        val legacyTinyDir = File(context.filesDir, "ai_models/whisper_tiny_en").apply { mkdirs() }
        val legacyV2Dir = File(context.filesDir, "ai_models/whisper_large_v2").apply { mkdirs() }
        File(legacyTinyDir, "dummy.bin").writeText("old")
        File(legacyV2Dir, "dummy.bin").writeText("old_v2")

        // Create sparse placeholder files meeting requiredArtifacts minBytes
        dir.mkdirs()
        OfflineWhisperManager.requiredArtifacts(smallModel).forEach { art ->
            RandomAccessFile(File(dir, art.fileName), "rw").use { raf ->
                raf.setLength(art.minBytes + 1024L)
            }
        }
        OfflineWhisperManager.refreshState(context, smallModel)
        assertTrue(OfflineWhisperManager.isModelReady(context, smallModel))
        assertTrue(smallModel in OfflineWhisperManager.installedModels(context))
        assertTrue(OfflineWhisperManager.installedSizeBytes(context, smallModel) > 0L)
        val readyState = OfflineWhisperManager.state.value as OfflineWhisperState.Ready
        assertEquals(smallModel, readyState.model)
        assertTrue(readyState.variantLabel.contains("Small"))

        runBlocking { OfflineWhisperManager.deleteModel(context, smallModel) }
        assertFalse(OfflineWhisperManager.isModelReady(context, smallModel))
        assertFalse(legacyTinyDir.exists())
        assertFalse(legacyV2Dir.exists())
        assertEquals(0L, OfflineWhisperManager.installedSizeBytes(context, smallModel))
        assertTrue(OfflineWhisperManager.state.value is OfflineWhisperState.NotInstalled)
    }

    @Test
    fun whisperAudioFrontend_supports128MelDedupsOverlapsAndClampsTail() {
        val mel128 = WhisperAudioFrontend.computeLogMelSpectrogram(FloatArray(16_000), nMels = 128)
        assertEquals(128 * WhisperAudioFrontend.N_FRAMES, mel128.size)

        // Unclosed trailing segment must NOT stretch to full 30s chunkDurationSec
        val vocab = mapOf(100 to "Hello", 101 to "world")
        val unclosedTokens = listOf(WhisperAudioFrontend.TOKEN_TIMESTAMP_BEGIN + 100, 100, 101, WhisperAudioFrontend.TOKEN_EOT)
        val tailCues = WhisperAudioFrontend.parseTimestampedSegments(
            generatedTokens = unclosedTokens,
            idToToken = vocab,
            chunkOffsetSec = 0.0,
            chunkDurationSec = 30.0
        )
        assertEquals(1, tailCues.size)
        assertTrue("Trailing cue stretched too far: ${tailCues.first().endSec}", tailCues.first().endSec < 5.0)

        // Slightly different text across overlapping chunk boundary deduplicates cleanly
        val overlapCues = listOf(
            AiCaptionPlan(startSec = 10.0, endSec = 12.0, text = "We should test this now", speaker = 1),
            AiCaptionPlan(startSec = 11.4, endSec = 13.0, text = "We should test this now please", speaker = 1),
            AiCaptionPlan(startSec = 13.5, endSec = 15.0, text = "Next sentence here", speaker = 1)
        )
        val deduped = WhisperAudioFrontend.deduplicateOverlappingCues(overlapCues)
        assertEquals(2, deduped.size)
        assertTrue(deduped.first().text.contains("please"))
    }

    @Test
    fun safeZoneGeometry_adaptsInsetsAcrossAspectRatios() {
        val vertical = SafeZoneGeometry.computeInsets(SafeZonePreset.REELS, AspectRatioPreset.R_9_16)
        assertNotNull(vertical)
        assertTrue(vertical!!.bottomFrac >= 0.22f)
        assertEquals(null, vertical.actionSafeFrac)

        val wide = SafeZoneGeometry.computeInsets(SafeZonePreset.REELS, AspectRatioPreset.R_16_9)
        assertNotNull(wide)
        assertEquals(0.05f, wide!!.actionSafeFrac)
        assertTrue(wide.bottomFrac <= 0.14f)

        val square = SafeZoneGeometry.computeInsets(SafeZonePreset.UNIVERSAL, AspectRatioPreset.R_1_1)
        assertNotNull(square)
        assertEquals(0.06f, square!!.leftFrac)

        val fourFive = SafeZoneGeometry.computeInsets(SafeZonePreset.UNIVERSAL, AspectRatioPreset.R_4_5)
        assertNotNull(fourFive)
        assertTrue(fourFive!!.label.contains("4:5"))

        val fourThree = SafeZoneGeometry.computeInsets(SafeZonePreset.UNIVERSAL, AspectRatioPreset.R_4_3)
        assertNotNull(fourThree)
        assertEquals(0.04f, fourThree!!.actionSafeFrac)

        val origLandscape = SafeZoneGeometry.computeInsets(SafeZonePreset.TIKTOK, AspectRatioPreset.ORIGINAL, 1920, 1080)
        assertTrue(origLandscape!!.label.contains("16:9"))
    }

    @Test
    fun krypticDiagnostics_redactsSecretsAndTokens() {
        val fakeGoogle = "AIza" + "SyD1234567890abcdefghijklmnop"
        val fakeOpenAi = "sk-" + "proj-99999999999999999999"
        val fakeGroq = "gsk_" + "abc123456789012345"
        val raw = "Error calling API with key $fakeGoogle and Bearer $fakeOpenAi $fakeGroq"
        val redacted = KrypticDiagnostics.redactSecrets(raw)
        assertFalse(redacted.contains(fakeGoogle))
        assertFalse(redacted.contains(fakeOpenAi))
        assertFalse(redacted.contains(fakeGroq))
        assertTrue(redacted.contains("[REDACTED]"))
    }

    // --- Phase 2: AiPlanValidator & AiToolExecutor ---

    @Test
    fun aiPlanValidator_skipsLockedTrackNaNAndOutOfBoundsOps() {
        val project = buildProject(
            clips = listOf(
                makeClip("c1", "LockedIntro.mp4", durationMs = 5_000L, timelineStartMs = 0L, trackId = "v1"),
                makeClip("c2", "MainTalk.mp4", durationMs = 10_000L, timelineStartMs = 5_000L, trackId = "v2")
            ),
            tracks = listOf(
                EditorTrack(id = "v1", type = EditorTrackType.VIDEO, name = "V1", orderIndex = 0, locked = true),
                EditorTrack(id = "v2", type = EditorTrackType.VIDEO, name = "V2", orderIndex = 1, locked = false),
                EditorTrack(id = "a1", type = EditorTrackType.AUDIO, name = "A1", orderIndex = 0),
                EditorTrack(id = "t1", type = EditorTrackType.TEXT, name = "T1", orderIndex = 0)
            )
        )

        val result = AiPlanValidator.validate(
            project = project,
            operations = listOf(
                AiEditOperation(op = "delete_clip", clipId = "c1"), // locked track
                AiEditOperation(op = "set_clip_speed", clipId = "c2", speed = Double.NaN), // NaN
                AiEditOperation(op = "split_clip", clipId = "c2", atTimelineSec = 99.0), // out of bounds
                AiEditOperation(op = "unknown_magic_op"), // unsupported
                AiEditOperation(op = "add_text", text = "Hello", normalizedX = 0.01, normalizedY = 0.02), // safe-zone note
                AiEditOperation(op = "duplicate_clip", clipId = "c2") // valid
            ),
            safeZonePreset = SafeZonePreset.TIKTOK
        )

        assertEquals(2, result.validOps.size)
        assertEquals(4, result.issues.count { it.wasSkipped })
        assertTrue(result.issues.any { !it.wasSkipped && it.reason.contains("safe zone", ignoreCase = true) })
        assertTrue(result.actionLines.any { it.contains("Duplicate") })
    }

    @Test
    fun aiToolExecutor_multiTrackAndExtendedNleOps_executeCleanly() {
        val c1 = makeClip("c1", "HostTalk.mp4", durationMs = 12_000L, timelineStartMs = 0L)
        val c2 = makeClip("c2", "BrollCity.mp4", durationMs = 6_000L, timelineStartMs = 12_000L)
        val music = EditorAudioTrack(
            id = "aud1",
            sourceUriString = "content://media/whoosh",
            cachePath = "/tmp/whoosh.wav",
            displayName = "Whoosh.wav",
            durationMs = 2_000L,
            trimStartMs = 0L,
            trimEndMs = 2_000L,
            startOffsetMs = 0L,
            trackId = "a1"
        )
        val base = buildProject(clips = listOf(c1, c2), audioTracks = listOf(music))
        val digests = listOf(
            AiMediaClipDigest(
                clipId = "c1",
                displayName = "HostTalk.mp4",
                timelineStartSec = 0.0,
                timelineEndSec = 12.0,
                durationSec = 12.0,
                hasAudio = true,
                isDialogueClip = true,
                rmsDbfs = -22.0,
                firstSpeechSec = 0.8,
                faceCount = 1,
                transcriptSnippet = "Welcome back to the channel"
            ),
            AiMediaClipDigest(
                clipId = "c2",
                displayName = "BrollCity.mp4",
                timelineStartSec = 12.0,
                timelineEndSec = 18.0,
                durationSec = 6.0,
                hasAudio = true,
                isDialogueClip = false,
                rmsDbfs = -38.0
            )
        )
        val faces = listOf(
            FaceSample(timeSec = 1.0, centerX = 0.30f),
            FaceSample(timeSec = 5.0, centerX = 0.70f)
        )

        val exec = AiToolExecutor.applyOperationsToProject(
            baseProject = base,
            operations = listOf(
                AiEditOperation(op = "place_broll", clipId = "c2", targetTrack = "V2", timelineStartSec = 2.0, durationSec = 4.0, muteBroll = true, jlFadeSec = 0.35),
                AiEditOperation(op = "normalize_audio", clipId = "c1", targetDbfs = -16.0),
                AiEditOperation(op = "apply_face_pan", clipId = "c1", scale = 1.25),
                AiEditOperation(op = "reverse_clip", clipId = "c2", reverse = true),
                AiEditOperation(op = "duplicate_clip", clipId = "c1"),
                AiEditOperation(op = "freeze_frame", clipId = "c1", atTimelineSec = 3.0, durationSec = 2.0),
                AiEditOperation(op = "detach_audio", clipId = "c1"),
                AiEditOperation(op = "place_audio_sfx", audioId = "aud1", targetTrack = "A2", timelineStartSec = 4.0),
                AiEditOperation(op = "add_text", text = "Host — Jane Doe", lowerThirdPreset = true, startSec = 1.0, endSec = 4.0),
                AiEditOperation(op = "close_gaps", targetTrack = "V1")
            ),
            clipDigests = digests,
            faceSamples = faces
        )

        val p = exec.project
        assertTrue("All 9 valid non-IO ops should apply (applied=${exec.appliedCount}, notes=${exec.summaryNotes})", exec.appliedCount >= 9)
        assertEquals(1, exec.skippedCount)
        assertTrue("Missing video freeze_frame should be safely skipped", exec.summaryNotes.any { it.contains("skipped freeze frame") })

        val broll = p.clips.firstOrNull { it.id == "c2" }
        assertNotNull(broll)
        assertTrue("B-roll should be muted", broll!!.muted)
        assertTrue("B-roll should have J/L fade", broll.fadeInMs >= 300L && broll.fadeOutMs >= 300L)
        assertTrue("B-roll should be reversed", broll.isReversed)
        assertTrue("B-roll should be moved to a second video track", broll.trackId != "v1")

        val host = p.clips.firstOrNull { it.id == "c1" }!!
        assertTrue("Normalized gain should lift -22dB toward -16dB", host.volume > 1.05f && host.volume <= 2.0f)
        assertTrue("Face pan should attach keyframes", host.keyframes.isNotEmpty())

        assertTrue("Duplicate should add a clip even when freeze_frame is safely skipped", p.clips.size >= 3)
        assertTrue("Detach audio should add audio track", p.audioTracks.size >= 2)
        val sfx = p.audioTracks.first { it.id == "aud1" }
        assertTrue("SFX should move to A2 track", sfx.trackId != "a1")
        assertEquals(4_000L, sfx.startOffsetMs)

        val lowerThird = p.textOverlays.firstOrNull { it.text.contains("Jane Doe") }
        assertNotNull(lowerThird)
        assertTrue("Lower third should sit in lower region (${lowerThird!!.normalizedY})", lowerThird.normalizedY in 0.65f..0.85f)
    }

    @Test
    fun aiToolExecutor_normalizeGainBounds_andSnapshotIncludesDigestAndLock() {
        assertEquals(2.0f, AiToolExecutor.computeNormalizedGain(-40.0, -16.0), 0.01f)
        assertEquals(0.35f, AiToolExecutor.computeNormalizedGain(-1.0, -16.0), 0.01f)
        assertEquals(1.0f, AiToolExecutor.computeNormalizedGain(null, -16.0), 0.01f)

        val project = buildProject(
            clips = listOf(makeClip("c1", "ClipOne.mp4", durationMs = 5_000L, trackId = "v1")),
            tracks = listOf(
                EditorTrack(id = "v1", type = EditorTrackType.VIDEO, name = "V1", orderIndex = 0, locked = true)
            )
        )
        val snapshot = AiToolExecutor.buildTimelineSnapshotSummary(
            project = project,
            clipDigests = listOf(
                AiMediaClipDigest(
                    clipId = "c1",
                    displayName = "ClipOne.mp4",
                    timelineStartSec = 0.0,
                    timelineEndSec = 5.0,
                    durationSec = 5.0,
                    hasAudio = true,
                    isDialogueClip = true,
                    rmsDbfs = -19.5,
                    firstSpeechSec = 10.2,
                    faceCount = 1,
                    transcriptSnippet = "Testing quoted transcript"
                )
            )
        )
        assertTrue(snapshot.contains("[LOCKED]"))
        assertTrue(snapshot.contains("speech@10.20s"))
        assertTrue(snapshot.contains("\"\"\"Testing quoted transcript\"\"\""))
    }

    // --- Phase 3: Models & ApiKeyManager persistence ---

    @Test
    fun phase3_modelsAndDataStorePersistence_workAsExpected() = runBlocking {
        assertEquals(6, AiMagicPreset.entries.size)
        assertEquals(2, AiSubtitleScope.entries.size)
        assertTrue(AiMagicPreset.entries.contains(AiMagicPreset.DOCUMENTARY))
        assertTrue(AiMagicPreset.entries.contains(AiMagicPreset.PODCAST))
        assertTrue(AiMagicPreset.entries.contains(AiMagicPreset.AUDIO_CAPTIONS_CLEAN))

        val context = ApplicationProvider.getApplicationContext<Context>()
        ApiKeyManager.setAutoUseOfflineWhisper(context, false)
        ApiKeyManager.setCustomEditingRules(context, "Keep pacing punchy. Use lower thirds.")
        ApiKeyManager.setPreviewPlanBeforeApply(context, true)

        val settings = ApiKeyManager.observeSettings(context).first()
        assertFalse(settings.autoUseOfflineWhisper)
        assertEquals("Keep pacing punchy. Use lower thirds.", settings.customEditingRules)
        assertTrue(settings.previewPlanBeforeApply)
    }
}

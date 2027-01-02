package com.example

import com.example.data.AiDirectorService
import com.example.data.AiFfmpegMapper
import com.example.data.AiTimelineBuilder
import com.example.data.AiToolExecutor
import com.example.data.AiVideoAnalyzer
import com.example.data.ApiKeyManager
import com.example.data.EditorExporter
import com.example.data.MediaProcessor
import com.example.data.SrtCue
import com.example.data.SrtParser
import com.example.model.AiCaptionPlan
import com.example.model.AiClipPlan
import com.example.model.AiEditOperation
import com.example.model.AiEditPlan
import com.example.model.AiMediaAnalysis
import com.example.model.AiProvider
import com.example.model.AnimatableProperty
import com.example.model.AspectRatioPreset
import com.example.model.DetectedFace
import com.example.model.EditorClip
import com.example.model.EditorColorPresets
import com.example.model.EditorFonts
import com.example.model.EditorProject
import com.example.model.EditorTextOverlay
import com.example.model.EditorTrackType
import com.example.model.EditorTransitionType
import com.example.model.FaceSample
import com.example.model.SafeZonePreset
import com.example.model.TextAnimationStyle
import com.example.model.TimeRangeSec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

class AiMagicEditUnitTest {

    @Test
    fun parseSilenceRanges_extractsSpeechAndTrailingSilence() {
        val log = """
            [silencedetect @ 0x1] silence_start: 1.25
            [silencedetect @ 0x1] silence_end: 2.75 | silence_duration: 1.50
            [silencedetect @ 0x1] silence_start: 8.50
        """.trimIndent()

        val (silences, speech) = AiVideoAnalyzer.parseSilenceRanges(log, totalDurationSec = 10.0)

        assertEquals(
            listOf(TimeRangeSec(1.25, 2.75), TimeRangeSec(8.50, 10.0)),
            silences
        )
        assertEquals(
            listOf(TimeRangeSec(0.0, 1.25), TimeRangeSec(2.75, 8.50)),
            speech
        )
    }

    @Test
    fun detectBeatsFromPcm_findsSyntheticBeatPulses() {
        val sampleRate = 16_000
        val durationSec = 4
        val totalSamples = sampleRate * durationSec
        val buffer = ByteBuffer.allocate(totalSamples * 2).order(ByteOrder.LITTLE_ENDIAN)
        val expectedBeats = listOf(0.5, 1.5, 2.5, 3.5)

        for (i in 0 until totalSamples) {
            val t = i.toDouble() / sampleRate
            val isPulse = expectedBeats.any { beat -> t >= beat && t <= beat + 0.08 }
            val amp = if (isPulse) 0.9 else 0.02
            val sampleVal = (amp * sin(2.0 * PI * 220.0 * t) * 32767.0).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            buffer.putShort(sampleVal.toShort())
        }

        val detected = AiVideoAnalyzer.detectBeatsFromPcm(
            pcmBytes = buffer.array(),
            sampleRateHz = sampleRate
        )

        assertTrue("Expected detected beats near $expectedBeats, got $detected", detected.size >= 3)
        expectedBeats.forEach { expected ->
            val matched = detected.any { kotlin.math.abs(it - expected) <= 0.15 }
            assertTrue("Expected beat near $expected in $detected", matched)
        }
    }

    @Test
    fun buildRequestJson_usesStructuredOutputSchemaAndAttachesAudioInlineData() {
        val analysis = AiMediaAnalysis(
            durationSec = 12.5,
            width = 1920,
            height = 1080,
            hasAudio = true,
            silenceRanges = listOf(TimeRangeSec(2.0, 3.0)),
            speechRanges = listOf(TimeRangeSec(0.0, 2.0), TimeRangeSec(3.0, 12.5)),
            beatTimestampsSec = listOf(0.5, 1.0, 1.5),
            faceSamples = listOf(FaceSample(0.0, 0.35f), FaceSample(1.0, 0.65f)),
            audioMp3Base64 = "SUQzBAAAAAA="
        )

        val payload = AiDirectorService.buildRequestJson(
            userPrompt = "Viral reel",
            analysis = analysis,
            hasBackgroundMusic = true
        ).toString()

        assertTrue(payload.contains("\"responseMimeType\":\"application/json\""))
        assertTrue(payload.contains("\"responseSchema\""))
        assertTrue(payload.contains("\"startZoom\""))
        assertTrue(payload.contains("\"endZoom\""))
        assertTrue(payload.contains("\"fadeInSec\""))
        assertTrue(payload.contains("\"voiceGain\""))
        assertTrue(payload.contains("\"brightness\""))
        assertTrue(payload.contains("\"mimeType\":\"audio/mp3\""))
        assertTrue(payload.contains("SUQzBAAAAAA="))
        assertTrue(payload.contains("\"9:16\""))
        assertTrue(payload.contains("\"teal_orange\""))
        assertTrue(payload.contains("0.35"))
    }

    @Test
    fun parseAndSanitizePlan_clampsBoundsValidatesEnumsAndGuardsHallucinatedCaptions() {
        val raw = """
            ```json
            {
              "clips": [
                {
                  "startSec": -1.0,
                  "endSec": 25.0,
                  "cropCenterX": 1.4,
                  "speed": 9.0,
                  "startZoom": 0.6,
                  "endZoom": 1.9,
                  "fadeInSec": 2.5,
                  "fadeOutSec": -0.5
                }
              ],
              "captions": [
                { "startSec": 0.0, "endSec": 99.0, "text": "Hello\nWorld" },
                { "startSec": 1.0, "endSec": 2.0, "text": "   " }
              ],
              "aspectRatio": "21:9",
              "colorPreset": "invalid_lut",
              "brightness": 0.8,
              "contrast": 2.5,
              "saturation": 3.0,
              "warmth": -0.9,
              "voiceGain": 4.0,
              "musicVolume": 0.8
            }
            ```
        """.trimIndent()

        val planNoMusic = AiDirectorService.parseAndSanitizePlan(
            rawPlanJson = raw,
            videoDurationSec = 10.0,
            hasBackgroundMusic = false,
            allowCaptions = true
        )

        assertEquals(1, planNoMusic.clips.size)
        assertEquals(0.0, planNoMusic.clips[0].startSec, 0.001)
        assertEquals(10.0, planNoMusic.clips[0].endSec, 0.001)
        assertEquals(1.0, planNoMusic.clips[0].cropCenterX, 0.001)
        assertEquals(2.0, planNoMusic.clips[0].speed, 0.001)
        assertEquals(1.0, planNoMusic.clips[0].startZoom, 0.001)
        assertEquals(1.3, planNoMusic.clips[0].endZoom, 0.001)
        assertEquals(1.0, planNoMusic.clips[0].fadeInSec, 0.001)
        assertEquals(0.0, planNoMusic.clips[0].fadeOutSec, 0.001)
        assertEquals("9:16", planNoMusic.aspectRatio)
        assertEquals("none", planNoMusic.colorPreset)
        assertEquals(0.2, planNoMusic.brightness, 0.001)
        assertEquals(1.3, planNoMusic.contrast, 0.001)
        assertEquals(1.5, planNoMusic.saturation, 0.001)
        assertEquals(-0.3, planNoMusic.warmth, 0.001)
        assertEquals(1.5, planNoMusic.voiceGain, 0.001)
        assertEquals(0.0, planNoMusic.musicVolume, 0.001)
        assertEquals(1, planNoMusic.captions.size)
        assertEquals("Hello World", planNoMusic.captions[0].text)
        assertEquals(10.0, planNoMusic.captions[0].endSec, 0.001) // Source-second clamp

        val planNoSpeechAllowed = AiDirectorService.parseAndSanitizePlan(
            rawPlanJson = raw,
            videoDurationSec = 10.0,
            hasBackgroundMusic = true,
            allowCaptions = false
        )
        assertTrue(planNoSpeechAllowed.captions.isEmpty())
        assertEquals(0.5, planNoSpeechAllowed.musicVolume, 0.001)
    }

    @Test
    fun extractCandidateText_readsGeminiResponseBody() {
        val body = """
            {
              "candidates": [{
                "content": {
                  "parts": [{ "text": "{\"clips\":[],\"captions\":[],\"aspectRatio\":\"9:16\",\"colorPreset\":\"none\",\"musicVolume\":0.0}" }]
                }
              }]
            }
        """.trimIndent()
        val text = AiDirectorService.extractCandidateText(body)
        assertTrue(text != null && text.contains("\"aspectRatio\":\"9:16\""))
    }

    @Test
    fun buildCommand_usesLgplFiltersZoomFadesVoiceGainHardwareEncoderAndMetadataStrip() {
        val plan = AiEditPlan(
            clips = listOf(
                AiClipPlan(
                    startSec = 0.0,
                    endSec = 2.0,
                    cropCenterX = 0.30,
                    speed = 1.0,
                    startZoom = 1.0,
                    endZoom = 1.15,
                    fadeInSec = 0.3,
                    fadeOutSec = 0.0
                ),
                AiClipPlan(
                    startSec = 3.5,
                    endSec = 6.0,
                    cropCenterX = 0.70,
                    speed = 2.0,
                    fadeInSec = 0.0,
                    fadeOutSec = 0.4
                )
            ),
            captions = listOf(AiCaptionPlan(0.0, 2.0, "Hook line")),
            aspectRatio = "9:16",
            colorPreset = "teal_orange",
            voiceGain = 1.25,
            musicVolume = 0.30
        )

        val args = AiFfmpegMapper.buildCommand(
            inputVideoPath = "/tmp/in.mp4",
            inputWidth = 1920,
            inputHeight = 1080,
            inputHasAudio = true,
            plan = plan,
            srtFilePath = "/tmp/captions.srt",
            backgroundMusicPath = "/tmp/music.mp3",
            stripMetadata = true,
            outputPath = "/tmp/out.mp4"
        )
        val joined = args.joinToString(" ")

        assertTrue(joined.contains("crop=ih*9/16:ih:(iw-ih*9/16)*0.3000:0"))
        assertTrue(joined.contains("crop=ih*9/16:ih:(iw-ih*9/16)*0.7000:0"))
        assertTrue(joined.contains(":eval=frame"))
        assertTrue(joined.contains("fade=t=in:st=0:d=0.300"))
        assertTrue(joined.contains("afade=t=in:st=0:d=0.300"))
        assertTrue(joined.contains("fade=t=out:"))
        assertTrue(joined.contains("afade=t=out:"))
        assertTrue(joined.contains("volume=1.25"))
        assertTrue(joined.contains("concat=n=2:v=1:a=1"))
        assertTrue(joined.contains("colorbalance="))
        assertTrue(joined.contains("subtitles='/tmp/captions.srt'"))
        assertTrue(joined.contains("amix=inputs=2"))
        assertTrue(joined.contains("atempo=2.000"))
        assertTrue(joined.contains("-map_metadata -1"))
        assertTrue(joined.contains("-c:v h264_mediacodec -b:v 8M"))
        assertTrue(joined.contains("-c:a aac"))
        assertFalse(joined.contains("eq="))
        assertFalse(joined.contains("libx264"))
        assertFalse(joined.contains("libx265"))
        assertFalse(joined.contains("vidstab"))
        assertFalse(joined.contains("hqdn3d"))
        assertFalse(joined.contains("libmp3lame"))
    }

    @Test
    fun colorPresetFiltersAndSrtFormatting_workCleanly() {
        assertNull(AiFfmpegMapper.buildColorPresetFilter("none"))
        assertTrue(AiFfmpegMapper.buildColorPresetFilter("warm_vintage")!!.contains("colorbalance="))
        assertTrue(AiFfmpegMapper.buildColorPresetFilter("bw_contrast")!!.contains("hue=s=0"))
        assertEquals("00:01:05,250", AiFfmpegMapper.formatSrtTime(65.25))

        val tmpFile = File.createTempFile("kryptic_srt_test", ".srt")
        try {
            val wrote = AiFfmpegMapper.writeSrtFile(
                listOf(AiCaptionPlan(0.5, 2.25, "First --> caption")),
                tmpFile
            )
            assertTrue(wrote)
            val content = tmpFile.readText(Charsets.UTF_8)
            assertTrue(content.contains("00:00:00,500 --> 00:00:02,250"))
            assertTrue(content.contains("First -> caption"))
        } finally {
            tmpFile.delete()
        }
    }

    @Test
    fun snapClipsToBeats_andApiKeyHint_behaveAsExpected() {
        val snapped = AiFfmpegMapper.snapClipsToBeats(
            clips = listOf(AiClipPlan(0.12, 2.95, 0.5, 1.0)),
            beatTimestampsSec = listOf(0.0, 1.5, 3.0),
            videoDurationSec = 5.0
        )
        assertEquals(0.0, snapped[0].startSec, 0.001)
        assertEquals(3.0, snapped[0].endSec, 0.001)
        assertEquals("AIza••••1234", ApiKeyManager.buildMaskedHint("AIzaSyABCDEF1234"))
        assertEquals("••••", ApiKeyManager.buildMaskedHint("short"))
    }

    @Test
    fun selectBestAvailableModel_andExtractErrorMessage_workCleanly() {
        val listModels = """
            {
              "models": [
                { "name": "models/gemini-2.5-flash-tts", "supportedGenerationMethods": ["generateContent"] },
                { "name": "models/gemini-embedding-001", "supportedGenerationMethods": ["embedContent"] },
                { "name": "models/gemini-3.1-flash-lite", "supportedGenerationMethods": ["generateContent"] },
                { "name": "models/gemini-3.1-pro", "supportedGenerationMethods": ["generateContent"] }
              ]
            }
        """.trimIndent()
        assertEquals("gemini-3.1-pro", AiDirectorService.selectBestAvailableModel(listModels))
        assertEquals(
            "gemini-3.1-flash-lite",
            AiDirectorService.selectBestAvailableModel(listModels, exclude = setOf("gemini-3.1-pro"))
        )

        val errBody = """{ "error": { "code": 404, "message": "Model not found for key SECRET123" } }"""
        assertEquals(
            "Model not found for key [REDACTED]",
            AiDirectorService.extractErrorMessage(errBody, redactKey = "SECRET123")
        )
    }

    @Test
    fun buildCommand_avoidsMissingEqFilter_andRespectsSubtitleAvailabilityFlag() {
        val plan = AiEditPlan(
            clips = listOf(AiClipPlan(startSec = 0.0, endSec = 3.0, cropCenterX = 0.5, speed = 1.0)),
            captions = listOf(AiCaptionPlan(0.0, 2.0, "Hello")),
            aspectRatio = "9:16",
            colorPreset = "warm_vintage",
            musicVolume = 0.0
        )

        val argsNoSub = AiFfmpegMapper.buildCommand(
            inputVideoPath = "/tmp/in.mp4",
            inputWidth = 1920,
            inputHeight = 1080,
            inputHasAudio = true,
            plan = plan,
            srtFilePath = "/tmp/captions.srt",
            includeSubtitlesFilter = false,
            outputPath = "/tmp/out.mp4"
        )
        val joined = argsNoSub.joinToString(" ")

        assertFalse("Must never emit missing 'eq=' filter", joined.contains("eq="))
        assertFalse("Must omit subtitles filter when unavailable", joined.contains("subtitles="))
        assertTrue(joined.contains("colorbalance="))
        assertTrue(joined.contains("hue="))
        assertTrue(joined.contains("curves="))

        listOf("warm_vintage", "teal_orange", "bw_contrast").forEach { preset ->
            val filter = AiFfmpegMapper.buildColorPresetFilter(preset)!!
            assertFalse("Preset $preset must not use eq=", filter.contains("eq="))
        }
    }

    @Test
    fun mediaProcessor_extractsConciseError_andParsesAvailableFilters() {
        val noisyLog = """
            ffmpeg version 8.1.9 Copyright (c) FFmpeg developers
            built with clang
            Input #0, mov,mp4, from '/storage/clip.mp4':
              Metadata:
                major_brand     : isom
                creation_time   : 2026-12-30T10:00:00.000000Z
              Duration: 00:00:10.00, bitrate: 12000 kb/s
              Stream #0:0(eng): Video: h264, yuv420p, 1920x1080
            [AVFilterGraph @ 0x7a] No such filter: 'eq'
            Error initializing complex filters.
        """.trimIndent()

        val concise = MediaProcessor.extractConciseError(noisyLog, exitCode = 1)
        assertFalse("Should not include Input metadata header", concise.contains("Input #0"))
        assertFalse("Should not include Stream metadata header", concise.contains("Stream #0"))
        assertTrue(
            "Expected concise filter error, got: $concise",
            concise.contains("No such filter") || concise.contains("Error initializing")
        )

        val filtersText = """
            Filters:
              T.. = Timeline support
              TSC colorbalance      V->V       Adjust color balance.
              ... curves            V->V       Adjust components curves.
              ..C hue               V->V       Adjust the hue and saturation.
        """.trimIndent()
        val parsed = MediaProcessor.parseAvailableFilters(filtersText)
        assertTrue("colorbalance" in parsed)
        assertTrue("curves" in parsed)
        assertTrue("hue" in parsed)
        assertFalse("eq" in parsed)
    }

    @Test
    fun openCodeHelpers_buildRequestExtractContentAndSelectModel() {
        val analysis = AiMediaAnalysis(
            durationSec = 8.0,
            width = 1080,
            height = 1920,
            hasAudio = true,
            silenceRanges = emptyList(),
            speechRanges = listOf(TimeRangeSec(0.0, 8.0)),
            beatTimestampsSec = listOf(1.0, 2.0),
            faceSamples = listOf(FaceSample(0.0, 0.5f))
        )

        val req = AiDirectorService.buildOpenCodeRequestJson(
            modelId = "big-pickle",
            userPrompt = "Make a punchy cut",
            analysis = analysis,
            hasBackgroundMusic = false
        ).toString()

        assertTrue(req.contains("\"model\":\"big-pickle\""))
        assertTrue(req.contains("\"type\":\"json_object\""))
        assertTrue(req.contains("\"messages\""))

        val response = """
            {
              "choices": [{
                "message": {
                  "content": "{\"clips\":[{\"startSec\":0.0,\"endSec\":3.0,\"cropCenterX\":0.5,\"speed\":1.0}],\"captions\":[],\"aspectRatio\":\"1:1\",\"colorPreset\":\"bw_contrast\",\"musicVolume\":0.0}"
                }
              }]
            }
        """.trimIndent()
        val content = AiDirectorService.extractOpenAiContentText(response)
        assertTrue(content != null && content.contains("\"bw_contrast\""))

        val modelsJson = """
            {
              "data": [
                { "id": "other-model" },
                { "id": "opencode/big-pickle" }
              ]
            }
        """.trimIndent()
        assertEquals("opencode/big-pickle", AiDirectorService.selectBestOpenCodeModel(modelsJson))
    }

    @Test
    fun aiTimelineBuilder_populatesEditableCutsSubtitlesAndMusic() {
        val sourceClip = EditorClip(
            sourceUriString = "content://media/video/1",
            cachePath = "/cache/video1.mp4",
            displayName = "sample.mp4",
            sourceDurationMs = 10_000L,
            trimStartMs = 0L,
            trimEndMs = 10_000L,
            width = 1920,
            height = 1080,
            hasAudio = true
        )
        val baseProject = EditorProject(
            title = "My Edit",
            clips = listOf(sourceClip)
        ).ensureTracksAndClamp()

        val plan = AiEditPlan(
            clips = listOf(
                AiClipPlan(
                    startSec = 0.0,
                    endSec = 2.0,
                    cropCenterX = 0.25,
                    speed = 1.0,
                    startZoom = 1.0,
                    endZoom = 1.12,
                    fadeInSec = 0.3,
                    fadeOutSec = 0.0
                ),
                AiClipPlan(
                    startSec = 4.0,
                    endSec = 8.0,
                    cropCenterX = 0.75,
                    speed = 2.0,
                    startZoom = 1.1,
                    endZoom = 1.0,
                    fadeInSec = 0.0,
                    fadeOutSec = 0.4
                )
            ),
            captions = listOf(
                AiCaptionPlan(startSec = 0.0, endSec = 1.5, text = "Hook line"),
                AiCaptionPlan(startSec = 4.0, endSec = 6.0, text = "Payoff line")
            ),
            aspectRatio = "9:16",
            colorPreset = "teal_orange",
            brightness = 0.05,
            contrast = 1.18,
            saturation = 1.22,
            warmth = 0.16,
            voiceGain = 1.25,
            musicVolume = 0.35
        )

        val updated = AiTimelineBuilder.applyPlanToProject(
            baseProject = baseProject,
            sourceClip = sourceClip,
            plan = plan,
            musicCachePath = "/cache/beat.mp3",
            musicUriString = "content://media/audio/9",
            musicDisplayName = "beat.mp3",
            musicDurationMs = 15_000L
        )

        assertEquals(AspectRatioPreset.R_9_16, updated.aspectRatio)
        assertEquals(2, updated.clips.size)
        assertEquals(0L, updated.clips[0].trimStartMs)
        assertEquals(2_150L, updated.clips[0].trimEndMs)
        assertEquals(3_850L, updated.clips[1].trimStartMs)
        assertEquals(8_150L, updated.clips[1].trimEndMs)
        assertEquals(2.0f, updated.clips[1].speed, 0.001f)
        assertEquals(1.0f, updated.clips[0].scale, 0.001f)
        assertEquals(1.12f, updated.clips[0].endScale ?: 0f, 0.001f)
        assertEquals(300L, updated.clips[0].fadeInMs)
        assertEquals(400L, updated.clips[1].fadeOutMs)
        assertEquals(1.25f, updated.clips[0].volume, 0.001f)
        assertEquals("Teal & Orange", updated.clips[0].colorGrade.presetName)
        assertEquals(0.05f, updated.clips[0].colorGrade.brightness, 0.001f)
        assertEquals(1.18f, updated.clips[0].colorGrade.contrast, 0.001f)
        assertEquals(1.22f, updated.clips[0].colorGrade.saturation, 0.001f)
        assertEquals(0.16f, updated.clips[0].colorGrade.warmth, 0.001f)
        assertTrue(updated.clips[0].offsetXFraction > 0f)
        assertTrue(updated.clips[1].offsetXFraction < 0f)
        assertEquals(2_150L, updated.clips[1].timelineStartMs)

        // Editable subtitle overlays remapped from source seconds onto Sub track
        assertEquals(2, updated.textOverlays.size)
        assertTrue(updated.textOverlays.all { it.isSubtitle && it.trackId == EditorTextOverlay.DEFAULT_SUBTITLE_TRACK_ID })
        assertEquals("Hook line", updated.textOverlays[0].text)
        assertEquals(0L, updated.textOverlays[0].startMs)
        assertEquals(1_500L, updated.textOverlays[0].endMs)
        assertEquals("Payoff line", updated.textOverlays[1].text)
        assertTrue(updated.textOverlays[1].startMs in 2_150L..2_300L)

        // 2 linked video-audio cuts with voiceGain + 1 background music track with auto-ducking
        assertEquals(3, updated.audioTracks.size)
        val voiceCut1 = updated.audioTracks.first { it.linkGroupId == updated.clips[0].linkGroupId }
        assertEquals(1.25f, voiceCut1.volume, 0.01f)
        assertTrue(voiceCut1.fadeInMs >= 300L)
        val musicTrack = updated.audioTracks.first { it.displayName == "beat.mp3" }
        assertEquals(0.35f, musicTrack.volume, 0.01f)
        assertTrue(musicTrack.duckUnderSpeech)
        assertTrue(updated.tracks.any { it.type == EditorTrackType.AUDIO && it.name == "Music" })
        assertTrue(updated.tracks.any { it.type == EditorTrackType.TEXT && it.name == "Sub" })
    }

    @Test
    fun mp3ExtractionArgs_andOpenCodeTranscriptGuard_workCleanly() {
        val args = AiVideoAnalyzer.buildMp3ExtractionArgs("/tmp/clip.mp4", "/tmp/temp_audio.mp3", 90).joinToString(" ")
        assertTrue(args.contains("-fflags +genpts"))
        assertTrue(args.contains("-vn -af aresample=async=1:first_pts=0 -ac 1 -ar 16000 -b:a 48k /tmp/temp_audio.mp3"))

        val baseAnalysis = AiMediaAnalysis(
            durationSec = 6.0,
            width = 1080,
            height = 1920,
            hasAudio = true,
            silenceRanges = emptyList(),
            speechRanges = listOf(TimeRangeSec(0.0, 6.0)),
            beatTimestampsSec = emptyList(),
            faceSamples = emptyList()
        )
        val noTranscriptPrompt = AiDirectorService.buildOpenCodeRequestJson(
            modelId = "big-pickle",
            userPrompt = "Add captions",
            analysis = baseAnalysis,
            hasBackgroundMusic = false
        ).toString()
        assertTrue(noTranscriptPrompt.contains("NONE DETECTED"))

        val withTranscriptPrompt = AiDirectorService.buildOpenCodeRequestJson(
            modelId = "big-pickle",
            userPrompt = "Add captions",
            analysis = baseAnalysis.copy(spokenTranscript = "Welcome to Kryptic Editor"),
            hasBackgroundMusic = false
        ).toString()
        assertTrue(withTranscriptPrompt.contains("Welcome to Kryptic Editor"))
    }

    @Test
    fun smoothAndPadCuts_mergesCloseSpeechAndEnforcesMinimumCutLength() {
        val raw = listOf(
            AiClipPlan(startSec = 0.2, endSec = 1.0, speed = 1.0),
            AiClipPlan(startSec = 1.25, endSec = 2.5, speed = 1.0), // gap 0.25s <= 0.35s -> merges!
            AiClipPlan(startSec = 5.0, endSec = 5.4, speed = 1.0)  // 0.4s < 2.0s -> expands to >= 2.0s
        )
        val smoothed = AiTimelineBuilder.smoothAndPadCuts(
            clips = raw,
            beatTimestampsSec = emptyList(),
            videoDurationSec = 10.0
        )
        assertEquals(2, smoothed.size)
        assertEquals(0.05, smoothed[0].startSec, 0.001)
        assertEquals(2.65, smoothed[0].endSec, 0.001)
        assertEquals(4.85, smoothed[1].startSec, 0.001)
        assertEquals(5.55, smoothed[1].endSec, 0.001)
    }

    @Test
    fun remapSourceCaptionsToTimeline_alignsAcrossSplitAndFastClips() {
        val cut1 = EditorClip(
            id = "c1",
            sourceUriString = "file:///in.mp4",
            cachePath = "/tmp/in.mp4",
            displayName = "in.mp4",
            sourceDurationMs = 10_000L,
            trimStartMs = 0L,
            trimEndMs = 2_000L,
            timelineStartMs = 0L,
            speed = 1.0f
        )
        val cut2 = EditorClip(
            id = "c2",
            sourceUriString = "file:///in.mp4",
            cachePath = "/tmp/in.mp4",
            displayName = "in.mp4",
            sourceDurationMs = 10_000L,
            trimStartMs = 4_000L,
            trimEndMs = 8_000L,
            timelineStartMs = 2_000L,
            speed = 2.0f // 4000ms source -> 2000ms timeline
        )
        val sourceCaptions = listOf(
            AiCaptionPlan(startSec = 0.5, endSec = 1.5, text = "First phrase"),
            AiCaptionPlan(startSec = 2.5, endSec = 3.5, text = "Cut dead air"), // not in clips
            AiCaptionPlan(startSec = 4.0, endSec = 6.0, text = "Fast second")
        )

        val overlays = AiTimelineBuilder.remapSourceCaptionsToTimeline(
            captions = sourceCaptions,
            timelineClips = listOf(cut1, cut2)
        )
        assertEquals(2, overlays.size)
        assertEquals("First phrase", overlays[0].text)
        assertEquals(500L, overlays[0].startMs)
        assertEquals(1_500L, overlays[0].endMs)
        assertEquals("Fast second", overlays[1].text)
        assertEquals(2_000L, overlays[1].startMs)
        assertEquals(3_000L, overlays[1].endMs) // (6000 - 4000) / 2.0 = 1000ms -> 2000 + 1000
    }

    @Test
    fun twelveProviderBuilders_andFreeWhisperProviders_workCleanly() {
        assertEquals(12, AiProvider.entries.size)
        assertEquals("auto", AiProvider.GROQ.defaultModelId)
        assertTrue(AiProvider.NVIDIA_NIM.isOpenAiCompatible)
        assertTrue(AiProvider.NVIDIA_NIM.isFreeTierHighlighted)
        assertTrue(AiProvider.REQUESTY.isOpenAiCompatible)
        assertTrue(AiProvider.CLOUDFLARE.usesWhisperTranscription)
        assertTrue(AiProvider.HUGGINGFACE.usesWhisperTranscription)
        assertTrue(AiProvider.VERCEL_AI.usesWhisperTranscription)

        val claudeReq = AiDirectorService.buildVerificationModelsRequest(
            provider = AiProvider.CLAUDE,
            baseUrl = AiProvider.CLAUDE.baseUrl,
            apiKey = "sk-ant-test"
        )
        assertEquals("sk-ant-test", claudeReq.header("x-api-key"))
        assertFalse(claudeReq.headers.names().contains("Authorization"))

        val openRouterReq = AiDirectorService.buildVerificationModelsRequest(
            provider = AiProvider.OPENROUTER,
            baseUrl = AiProvider.OPENROUTER.baseUrl,
            apiKey = "sk-or-test"
        )
        assertEquals("Bearer sk-or-test", openRouterReq.header("Authorization"))
        assertEquals("Kryptic Editor", openRouterReq.header("X-Title"))

        val nimReq = AiDirectorService.buildVerificationModelsRequest(
            provider = AiProvider.NVIDIA_NIM,
            baseUrl = AiProvider.NVIDIA_NIM.baseUrl,
            apiKey = "nvapi-test"
        )
        assertEquals("https://integrate.api.nvidia.com/v1/models", nimReq.url.toString())
        assertEquals("Bearer nvapi-test", nimReq.header("Authorization"))

        val requestyReq = AiDirectorService.buildVerificationModelsRequest(
            provider = AiProvider.REQUESTY,
            baseUrl = AiProvider.REQUESTY.baseUrl,
            apiKey = "rqsty-test"
        )
        assertEquals("https://router.requesty.ai/v1/models", requestyReq.url.toString())
        assertEquals("Bearer rqsty-test", requestyReq.header("Authorization"))
        assertEquals("Kryptic Editor", requestyReq.header("X-Title"))

        val nimModelsJson = """
            {
              "data": [
                {"id": "nvidia/nv-embedqa-e5-v5"},
                {"id": "meta/llama-3.3-70b-instruct"},
                {"id": "qwen/qwen2.5-72b-instruct"}
              ]
            }
        """.trimIndent()
        val rankedNim = AiDirectorService.rankOpenAiCompatibleChatModels(AiProvider.NVIDIA_NIM, nimModelsJson)
        assertFalse(rankedNim.any { it.contains("embed") })
        assertTrue(rankedNim.contains("meta/llama-3.3-70b-instruct"))

        val customReq = AiDirectorService.buildVerificationModelsRequest(
            provider = AiProvider.CUSTOM,
            baseUrl = "https://api.deepseek.com/v1/",
            apiKey = "ds-key"
        )
        assertEquals("https://api.deepseek.com/v1/models", customReq.url.toString())

        val whisperReq = AiDirectorService.buildWhisperMultipartRequest(
            provider = AiProvider.GROQ,
            baseUrl = AiProvider.GROQ.baseUrl,
            apiKey = "gsk_test",
            mp3Bytes = byteArrayOf(1, 2, 3)
        )
        assertEquals("https://api.groq.com/openai/v1/audio/transcriptions", whisperReq.url.toString())
        assertEquals("Bearer gsk_test", whisperReq.header("Authorization"))

        // Groq dynamic chat model ranking filters whisper/guard/tts/inactive models and ranks active LLMs first
        val groqModelsJson = """
            {
              "data": [
                {"id": "whisper-large-v3-turbo", "active": true},
                {"id": "meta-llama/llama-guard-4-12b", "active": true},
                {"id": "llama-3.3-70b-versatile", "active": false},
                {"id": "openai/gpt-oss-120b", "active": true},
                {"id": "llama-3.1-8b-instant", "active": true}
              ]
            }
        """.trimIndent()
        val rankedGroq = AiDirectorService.rankOpenAiCompatibleChatModels(AiProvider.GROQ, groqModelsJson)
        assertEquals(listOf("openai/gpt-oss-120b", "llama-3.1-8b-instant"), rankedGroq)

        // Cloudflare Account ID extraction, verification URL, Whisper request & VTT segment parsing
        assertEquals(
            "abc123def456",
            AiProvider.extractCloudflareAccountId("https://dash.cloudflare.com/accounts/abc123def456/ai/workers-ai")
        )
        val cfVerifyReq = AiDirectorService.buildVerificationModelsRequest(
            provider = AiProvider.CLOUDFLARE,
            baseUrl = AiDirectorService.resolveBaseUrl(AiProvider.CLOUDFLARE, "abc123def456"),
            apiKey = "cf_tok"
        )
        assertEquals(
            "https://api.cloudflare.com/client/v4/accounts/abc123def456/ai/models/search?per_page=100",
            cfVerifyReq.url.toString()
        )
        val cfWhisperReq = AiDirectorService.buildCloudflareWhisperRequest(
            accountId = "abc123def456",
            apiKey = "cf_tok",
            modelId = "@cf/openai/whisper-large-v3-turbo",
            mp3Bytes = byteArrayOf(1, 2, 3)
        )
        assertEquals(
            "https://api.cloudflare.com/client/v4/accounts/abc123def456/ai/run/@cf/openai/whisper-large-v3-turbo",
            cfWhisperReq.url.toString()
        )
        val cfJson = """
            {
              "success": true,
              "result": {
                "text": "Fast speech test right here",
                "segments": [
                  {"text": "Fast speech test right here", "vtt": "00:00.500 --> 00:02.500\nFast speech test right here"}
                ]
              }
            }
        """.trimIndent()
        val cfCues = AiDirectorService.parseCloudflareWhisperCues(cfJson)
        assertTrue(cfCues.isNotEmpty())
        assertEquals(0.5, cfCues.first().startSec, 0.01)

        // Hugging Face Router Whisper request & chunks parsing (Large v2 priority)
        val hfReq = AiDirectorService.buildHuggingFaceWhisperRequest(
            apiKey = "hf_test",
            modelId = "openai/whisper-large-v2",
            mp3Bytes = byteArrayOf(4, 5, 6)
        )
        assertEquals(
            "https://router.huggingface.co/hf-inference/models/openai/whisper-large-v2",
            hfReq.url.toString()
        )
        assertEquals("Bearer hf_test", hfReq.header("Authorization"))
        val hfJson = """
            {
              "text": "Hello from Hugging Face",
              "chunks": [
                {"timestamp": [0.2, 1.8], "text": "Hello from Hugging Face"}
              ]
            }
        """.trimIndent()
        val hfCues = AiDirectorService.parseHuggingFaceWhisperCues(hfJson)
        assertEquals(1, hfCues.size)
        assertEquals("Hello from Hugging Face", hfCues.first().text)
        assertEquals(0.2, hfCues.first().startSec, 0.01)

        // Vercel AI Gateway Whisper request headers
        val vercelReq = AiDirectorService.buildVercelWhisperRequest(
            apiKey = "vck_test",
            mp3Bytes = byteArrayOf(7, 8, 9)
        )
        assertEquals("https://ai-gateway.vercel.sh/v4/ai/transcription-model", vercelReq.url.toString())
        assertEquals("0.0.1", vercelReq.header("ai-gateway-protocol-version"))
        assertEquals("4", vercelReq.header("ai-transcription-model-specification-version"))
        assertEquals("openai/whisper-1", vercelReq.header("ai-model-id"))

        // Error sanitizer scrubs newly added model prefixes too
        val scrubbed = AiDirectorService.sanitizeUiErrorDetail(
            "Model @cf/meta/llama-3.1-8b-instruct or openai/gpt-oss-120b not available"
        )
        assertFalse(scrubbed.contains("llama", ignoreCase = true))
        assertFalse(scrubbed.contains("gpt-oss", ignoreCase = true))

        // Strict single-flight concurrency cap across all AI requests
        assertEquals(1, AiDirectorService.maxConcurrentRequestsForTesting())

        // Cloudflare model ranking excludes non-text-generation, tiny, lora, llama-2, and reasoning models
        val cfModelsJson = """
            {
              "result": [
                {"name": "@cf/meta/llama-2-7b-chat-int8", "task": {"name": "Text Generation"}},
                {"name": "@cf/deepseek-ai/deepseek-r1-distill-qwen-32b", "task": {"name": "Text Generation"}},
                {"name": "@cf/openai/whisper-large-v3-turbo", "task": {"name": "Automatic Speech Recognition"}},
                {"name": "@cf/meta/llama-3.1-8b-instruct-fast", "task": {"name": "Text Generation"}},
                {"name": "@cf/meta/llama-3.3-70b-instruct-fp8-fast", "task": {"name": "Text Generation"}}
              ]
            }
        """.trimIndent()
        val rankedCf = AiDirectorService.rankOpenAiCompatibleChatModels(AiProvider.CLOUDFLARE, cfModelsJson)
        assertEquals(
            listOf("@cf/meta/llama-3.3-70b-instruct-fp8-fast", "@cf/meta/llama-3.1-8b-instruct-fast"),
            rankedCf
        )

        // OpenAI-compatible JSON payload always includes explicit max_tokens so Cloudflare never truncates at 256 tokens
        val reqJson = AiDirectorService.buildOpenAiCompatibleRequestJson(
            modelId = "test-model",
            userPrompt = "Edit cleanly",
            analysis = AiMediaAnalysis(
                durationSec = 5.0,
                width = 1080,
                height = 1920,
                hasAudio = true,
                silenceRanges = emptyList(),
                speechRanges = listOf(TimeRangeSec(0.0, 5.0)),
                beatTimestampsSec = emptyList(),
                faceSamples = emptyList()
            ),
            hasBackgroundMusic = false
        )
        assertEquals("4096", reqJson["max_tokens"]?.toString())

        // Reasoning <think> blocks are stripped from all provider content extractors
        val thinkingOpenAi = """{"choices":[{"message":{"content":"<think>planning</think>{\"clips\":[]}"},"finish_reason":"stop"}]}"""
        assertEquals("{\"clips\":[]}", AiDirectorService.extractOpenAiContentText(thinkingOpenAi))
        val cfResp = """{"result":{"response":"<think>x</think>{\"clips\":[]}"}}"""
        assertEquals("{\"clips\":[]}", AiDirectorService.extractOpenAiContentText(cfResp))

        val whisperJson = """
            {
              "text": "Hello world",
              "segments": [
                { "start": 0.15, "end": 1.45, "text": " Hello world " }
              ]
            }
        """.trimIndent()
        val parsedTranscript = AiDirectorService.parseWhisperVerboseTranscript(whisperJson)
        assertTrue(parsedTranscript != null && parsedTranscript.contains("[0.15s - 1.45s] Hello world"))

        val claudeResp = """{"content":[{"type":"text","text":"<think>hmm</think>{\"clips\":[]}"}]}"""
        assertEquals("{\"clips\":[]}", AiDirectorService.extractClaudeContentText(claudeResp))

        val analysis = AiMediaAnalysis(
            durationSec = 5.0,
            width = 1080,
            height = 1920,
            hasAudio = true,
            silenceRanges = emptyList(),
            speechRanges = listOf(TimeRangeSec(0.0, 5.0)),
            beatTimestampsSec = emptyList(),
            faceSamples = emptyList()
        )
        val claudePayload = AiDirectorService.buildClaudeRequestJson(
            modelId = "claude-haiku-4-5",
            userPrompt = "Captions",
            analysis = analysis,
            hasBackgroundMusic = false
        ).toString()
        assertTrue(claudePayload.contains("\"model\":\"claude-haiku-4-5\""))
        assertTrue(claudePayload.contains("\"system\""))
    }

    @Test
    fun editorExporter_buildAudioMixFilterGraph_emitsSidechainDuckingForBgMusic() {
        val (filters, outLabel) = EditorExporter.buildAudioMixFilterGraph(
            foregroundRefs = listOf("[vAud0]"),
            duckedRefs = listOf("[a1]"),
            totalDurSec = "8.000"
        )
        val joined = filters.joinToString(";")
        assertEquals("aout", outLabel)
        assertTrue(joined.contains("sidechaincompress="))
        assertTrue(joined.contains("asplit=2[afg_mix][afg_sc]"))
        assertTrue(joined.contains("[afg_mix][abg_duck]amix=inputs=2"))
        assertFalse(joined.contains("eq="))
    }

    @Test
    fun srtParser_multiSpeakerTags_roundTripAndDistinctColors() {
        val rawSrt = """
            1
            00:00:00,100 --> 00:00:01,000
            [S1] Wait did you hear that?

            2
            00:00:01,050 --> 00:00:02,200
            [S2] Yes I already shipped it!

            3
            00:00:02,250 --> 00:00:02,420
            Speaker 2: Fast reply
        """.trimIndent()

        val cues = SrtParser.parse(rawSrt)
        assertEquals(3, cues.size)
        assertEquals(1, cues[0].speakerId)
        assertEquals("Wait did you hear that?", cues[0].text)
        assertEquals(2, cues[1].speakerId)
        assertEquals("Yes I already shipped it!", cues[1].text)
        assertEquals(2, cues[2].speakerId)
        assertEquals("Fast reply", cues[2].text)

        val serialized = SrtParser.formatSrt(cues, includeSpeakerTags = true)
        val roundTripped = SrtParser.parse(serialized)
        assertEquals(cues.size, roundTripped.size)
        assertEquals(2, roundTripped[1].speakerId)

        val overlays = SrtParser.toOverlays(roundTripped, trackId = "t_sub")
        assertEquals(SrtParser.speakerColorFor(1), overlays[0].colorHex)
        assertEquals(SrtParser.speakerColorFor(2), overlays[1].colorHex)
        assertTrue(overlays[0].colorHex != overlays[1].colorHex)
    }

    @Test
    fun parseWhisperWordCues_preservesFastSpeechWordsZeroDrops() {
        val whisperWordsJson = """
            {
              "text": "One two three four five six seven",
              "words": [
                { "word": "One", "start": 0.00, "end": 0.12 },
                { "word": "two", "start": 0.13, "end": 0.24 },
                { "word": "three", "start": 0.25, "end": 0.37 },
                { "word": "four", "start": 0.38, "end": 0.50 },
                { "word": "five", "start": 0.90, "end": 1.02 },
                { "word": "six", "start": 1.03, "end": 1.15 },
                { "word": "seven", "start": 1.16, "end": 1.29 }
              ]
            }
        """.trimIndent()

        val cues = AiDirectorService.parseWhisperWordCues(whisperWordsJson)
        val combinedWords = cues.joinToString(" ") { it.text }.split(" ").filter { it.isNotBlank() }
        assertEquals(listOf("One", "two", "three", "four", "five", "six", "seven"), combinedWords)
        assertTrue(cues.size >= 2)
        assertTrue(cues[0].endSec <= cues[1].startSec + 0.001)
    }

    @Test
    fun geminiTranscriptAndMultiFaceAndCachedSrtPrompt_workCleanly() {
        val geminiJson = """
            {
              "speakerCount": 2,
              "cues": [
                { "startSec": 0.05, "endSec": 0.90, "text": "Look at this speed", "speaker": 1 },
                { "startSec": 0.92, "endSec": 1.85, "text": "Not a single word missed", "speaker": 2 }
              ]
            }
        """.trimIndent()

        val parsed = AiDirectorService.parseGeminiTranscriptJson(geminiJson, videoDurationSec = 5.0)
        assertTrue(parsed != null)
        val (cues, speakers) = parsed!!
        assertEquals(2, speakers)
        assertEquals(2, cues.size)
        assertEquals(2, cues[1].speaker)

        val multiFaceAnalysis = AiMediaAnalysis(
            durationSec = 8.0,
            width = 1920,
            height = 1080,
            hasAudio = true,
            silenceRanges = emptyList(),
            speechRanges = listOf(TimeRangeSec(0.0, 8.0)),
            beatTimestampsSec = emptyList(),
            faceSamples = listOf(
                FaceSample(
                    timeSec = 1.0,
                    centerX = 0.25f,
                    faces = listOf(DetectedFace(0.25f, 0.08f), DetectedFace(0.75f, 0.07f))
                )
            ),
            audioMp3Base64 = null,
            spokenTranscript = "[0.05s - 0.90s] [S1] Look at this speed",
            detectedSpeakerCount = 2,
            usedCachedSrt = true
        )

        val stage2Payload = AiDirectorService.buildRequestJson(
            userPrompt = "Make a 9:16 podcast highlight",
            analysis = multiFaceAnalysis,
            hasBackgroundMusic = false
        ).toString()

        assertTrue(stage2Payload.contains("2faces[F1@0.25,F2@0.75]"))
        assertTrue(stage2Payload.contains("CACHED SRT TRANSCRIPT"))
        assertTrue(stage2Payload.contains("MULTI-SPEAKER SCENE DETECTED"))
        assertFalse(stage2Payload.contains("inlineData"))

        val stage1Payload = AiDirectorService.buildGeminiTranscribeRequestJson(
            multiFaceAnalysis.copy(audioMp3Base64 = "ZmFrZU1QMw==")
        ).toString()
        assertTrue(stage1Payload.contains("inlineData"))
        assertTrue(stage1Payload.contains("\"temperature\":0.0"))
    }

    @Test
    fun remapSourceCaptionsToTimeline_keepsFastShortWordsAndSpeakerColors() {
        val clip = EditorClip(
            id = "c1",
            sourceUriString = "file:///in.mp4",
            cachePath = "/tmp/in.mp4",
            displayName = "in.mp4",
            sourceDurationMs = 5_000L,
            trimStartMs = 0L,
            trimEndMs = 5_000L,
            timelineStartMs = 0L,
            speed = 1.0f
        )
        val captions = listOf(
            AiCaptionPlan(startSec = 0.17, endSec = 0.30, text = "Yeah!", speaker = 1),
            AiCaptionPlan(startSec = 0.32, endSec = 0.85, text = "That works", speaker = 2)
        )
        val overlays = AiTimelineBuilder.remapSourceCaptionsToTimeline(captions, listOf(clip))
        assertEquals(2, overlays.size)
        assertEquals("Yeah!", overlays[0].text)
        assertEquals(1, overlays[0].speakerId)
        assertEquals(2, overlays[1].speakerId)
        assertEquals(SrtParser.speakerColorFor(2), overlays[1].colorHex)
    }

    @Test
    fun geminiAudioRanking_thinkingStrip_andContinuationMerge_fixPartialSubtitles() {
        // Text-only or unversioned codenames like gemini-helium must rank behind real multimodal 2.5-flash
        val audioPriority = AiDirectorService.prioritizeAudioCandidatesForGemini(
            listOf("gemini-helium", "gemini-2.5-pro", "gemini-2.5-flash", "gemini-2.0-flash-lite")
        )
        assertEquals("gemini-2.5-flash", audioPriority.first())
        assertEquals("gemini-helium", audioPriority.last())

        // extractCandidateText must skip thought: true parts and keep the real JSON payload
        val thinkingBody = """
            {
              "candidates": [{
                "finishReason": "MAX_TOKENS",
                "content": {
                  "parts": [
                    { "thought": true, "text": "Let me think step by step about the audio..." },
                    { "text": "{\"speakerCount\":1,\"cues\":[{\"startSec\":0.2,\"endSec\":1.1,\"text\":\"Hello there\",\"speaker\":1}]}" }
                  ]
                }
              }]
            }
        """.trimIndent()
        val extracted = AiDirectorService.extractCandidateText(thinkingBody)
        assertTrue(extracted != null && !extracted.contains("Let me think"))
        assertTrue(extracted!!.contains("Hello there"))

        val mockAnalysis = AiMediaAnalysis(
            durationSec = 60.0,
            width = 1080,
            height = 1920,
            hasAudio = true,
            silenceRanges = emptyList(),
            speechRanges = listOf(TimeRangeSec(1.0, 58.0)),
            beatTimestampsSec = emptyList(),
            faceSamples = emptyList(),
            audioMp3Base64 = "ZmFrZQ=="
        )
        // buildGeminiTranscribeRequestJson disables thinking when supported and honors continuation offset
        val transcribeReq = AiDirectorService.buildGeminiTranscribeRequestJson(
            analysis = mockAnalysis,
            includeThinkingBudgetZero = true,
            chunkStartOffsetSec = 25.5
        ).toString()
        assertTrue(transcribeReq.contains("\"thinkingBudget\":0"))
        assertTrue(transcribeReq.contains("CONTINUATION SLICE"))
        assertTrue(transcribeReq.contains("25.50s"))

        // Truncated captions ending at 15s when expected speech ends at 58s must trigger continuation
        val partialCues = listOf(
            AiCaptionPlan(startSec = 1.0, endSec = 5.0, text = "First line"),
            AiCaptionPlan(startSec = 10.0, endSec = 15.0, text = "Stopped early")
        )
        assertTrue(
            AiDirectorService.needsGeminiContinuation(
                cues = partialCues,
                analysis = mockAnalysis,
                finishReason = "MAX_TOKENS"
            )
        )
        val merged = AiDirectorService.mergeContinuationCues(
            existing = partialCues,
            incoming = listOf(
                AiCaptionPlan(startSec = 0.0, endSec = 0.3, text = "Duplicate tail"),
                AiCaptionPlan(startSec = 0.5, endSec = 5.0, text = "Continued line")
            ),
            chunkOffsetSec = 14.8
        )
        assertEquals(3, merged.size)
        assertEquals("Continued line", merged.last().text)
        assertEquals(15.3, merged.last().startSec, 0.01)
    }

    @Test
    fun aiToolExecutor_executesPatchOperationsAndSafeZonesAndPatchSchema() {
        val baseClip = EditorClip(
            id = "clip-1",
            sourceUriString = "file:///in.mp4",
            cachePath = "/tmp/in.mp4",
            displayName = "in.mp4",
            sourceDurationMs = 10_000L,
            trimStartMs = 0L,
            trimEndMs = 10_000L,
            timelineStartMs = 0L,
            speed = 1f,
            hasAudio = true
        )
        val baseProject = EditorProject(
            title = "Test",
            clips = listOf(baseClip),
            aspectRatio = AspectRatioPreset.R_9_16
        ).ensureTracksAndClamp()

        val snapshot = AiToolExecutor.buildTimelineSnapshotSummary(baseProject, SafeZonePreset.REELS)
        assertTrue(snapshot.contains("CURRENT TIMELINE SNAPSHOT:"))
        assertTrue(snapshot.contains("id=clip-1"))
        assertTrue(snapshot.contains("activeSafeZone=Reels"))

        val ops = listOf(
            AiEditOperation(op = "split_clip", clipId = "clip-1", atTimelineSec = 4.0),
            AiEditOperation(op = "set_transition", clipIndex = 1, transitionIn = "dip_white", transitionDurationSec = 0.45),
            AiEditOperation(
                op = "set_color",
                colorPreset = "amber",
                vignette = 0.35,
                tint = -0.15,
                hslBandIndex = 1,
                hslSaturation = 0.25
            ),
            AiEditOperation(
                op = "add_text",
                text = "WATCH THIS",
                startSec = 0.0,
                endSec = 2.5,
                fontKey = "bungee",
                animationStyle = "pop",
                normalizedY = 0.95
            ),
            AiEditOperation(
                op = "style_subtitles",
                fontKey = "archivo_black",
                fontSizeSp = 34.0,
                animationStyle = "slide_up",
                normalizedY = 0.88
            ),
            AiEditOperation(
                op = "add_keyframe",
                clipIndex = 0,
                property = "scale",
                timeOffsetSec = 1.5,
                value = 1.25,
                easing = "ease_in_out"
            ),
            AiEditOperation(op = "set_audio", volume = 0.8, duckUnderSpeech = true)
        )

        val exec = AiToolExecutor.applyOperationsToProject(
            baseProject = baseProject,
            operations = ops,
            captionsFallback = listOf(AiCaptionPlan(0.2, 1.8, "Clean audio sub")),
            safeZonePreset = SafeZonePreset.REELS
        )
        assertTrue(exec.appliedCount >= 7)
        assertEquals(2, exec.project.clips.size)
        assertEquals(EditorTransitionType.DIP_WHITE, exec.project.clips[1].transitionInType)
        assertEquals(450L, exec.project.clips[1].transitionInDurationMs)
        assertEquals(0.35f, exec.project.clips[0].colorGrade.vignette, 0.01f)
        assertEquals(-0.15f, exec.project.clips[0].colorGrade.tint, 0.01f)
        assertEquals(0.25f, exec.project.clips[0].colorGrade.hslBands[1].saturation, 0.01f)
        assertTrue(exec.project.clips[0].keyframes[AnimatableProperty.SCALE]?.isNotEmpty() == true)

        val addedTitle = exec.project.textOverlays.first { !it.isSubtitle }
        assertEquals("bungee", addedTitle.fontKey)
        assertEquals(TextAnimationStyle.POP, addedTitle.animationStyle)
        // Clamped inside REELS safe zone (<= 0.76f from SafeZoneGeometry bottomFrac=0.24f)
        assertTrue(addedTitle.normalizedY <= 0.76f)

        val styledSub = exec.project.textOverlays.first { it.isSubtitle }
        assertEquals("archivo_black", styledSub.fontKey)
        assertEquals(TextAnimationStyle.SLIDE_UP, styledSub.animationStyle)
        assertTrue(styledSub.normalizedY <= 0.76f)

        // Check aligned AI JSON parsing for patch mode + newly aligned enums/fonts
        val patchJson = """
            {
              "mode": "patch",
              "clips": [],
              "captions": [],
              "aspectRatio": "9:16",
              "colorPreset": "teal_orange",
              "operations": [
                { "op": "set_transition", "clipIndex": 1, "transitionIn": "wipe_left", "transitionDurationSec": 0.4 },
                { "op": "add_text", "text": "Hook", "startSec": 0.0, "endSec": 1.5, "fontKey": "archivo_black" }
              ]
            }
        """.trimIndent()
        val parsedPatch = AiDirectorService.parseAndSanitizePlan(
            rawPlanJson = patchJson,
            videoDurationSec = 10.0,
            hasBackgroundMusic = false,
            allowCaptions = true
        )
        assertEquals("patch", parsedPatch.mode)
        assertTrue(parsedPatch.clips.isEmpty())
        assertEquals(2, parsedPatch.operations.size)
        assertTrue(AiToolExecutor.shouldUsePatchMode(parsedPatch, exec.project, analysisEditedFlag = true))
        assertEquals("teal_orange", parsedPatch.colorPreset)
        assertEquals(EditorColorPresets.all.first { it.presetName == "Crisp" }.sharpen, 0.25f, 0.01f)
        assertTrue(EditorFonts.ALL.any { it.key == "bungee" })
    }
}

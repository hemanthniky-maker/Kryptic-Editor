package com.example

import com.example.data.AiDirectorService
import com.example.data.AiFfmpegMapper
import com.example.data.AiTimelineBuilder
import com.example.data.AiVideoAnalyzer
import com.example.data.ApiKeyManager
import com.example.data.MediaProcessor
import com.example.model.AiCaptionPlan
import com.example.model.AiClipPlan
import com.example.model.AiEditPlan
import com.example.model.AiMediaAnalysis
import com.example.model.AspectRatioPreset
import com.example.model.EditorClip
import com.example.model.EditorProject
import com.example.model.EditorTextOverlay
import com.example.model.EditorTrackType
import com.example.model.FaceSample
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
              "aspectRatio": "4:3",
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
        assertEquals(5.0, planNoMusic.captions[0].endSec, 0.001) // 10s / 2.0x speed = 5s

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
        assertEquals("gemini-3.1-flash-lite", AiDirectorService.selectBestAvailableModel(listModels))
        assertEquals(
            "gemini-3.1-pro",
            AiDirectorService.selectBestAvailableModel(listModels, exclude = setOf("gemini-3.1-flash-lite"))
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
                AiCaptionPlan(startSec = 1.8, endSec = 3.5, text = "Payoff line")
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
        assertEquals(2_000L, updated.clips[0].trimEndMs)
        assertEquals(4_000L, updated.clips[1].trimStartMs)
        assertEquals(8_000L, updated.clips[1].trimEndMs)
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
        assertEquals(2_000L, updated.clips[1].timelineStartMs)

        // Editable subtitle overlays on dedicated Sub track
        assertEquals(2, updated.textOverlays.size)
        assertTrue(updated.textOverlays.all { it.isSubtitle && it.trackId == EditorTextOverlay.DEFAULT_SUBTITLE_TRACK_ID })
        assertEquals("Hook line", updated.textOverlays[0].text)
        assertEquals("Payoff line", updated.textOverlays[1].text)

        // 2 linked video-audio cuts with voiceGain + 1 background music track with ducked musicVolume
        assertEquals(3, updated.audioTracks.size)
        val voiceCut1 = updated.audioTracks.first { it.linkGroupId == updated.clips[0].linkGroupId }
        assertEquals(1.25f, voiceCut1.volume, 0.01f)
        assertEquals(300L, voiceCut1.fadeInMs)
        val musicTrack = updated.audioTracks.first { it.displayName == "beat.mp3" }
        assertEquals(0.35f, musicTrack.volume, 0.01f)
        assertTrue(updated.tracks.any { it.type == EditorTrackType.AUDIO && it.name == "Music" })
        assertTrue(updated.tracks.any { it.type == EditorTrackType.TEXT && it.name == "Sub" })
    }

    @Test
    fun mp3ExtractionArgs_andOpenCodeTranscriptGuard_workCleanly() {
        val args = AiVideoAnalyzer.buildMp3ExtractionArgs("/tmp/clip.mp4", "/tmp/temp_audio.mp3", 90).joinToString(" ")
        assertTrue(args.contains("-vn -ac 1 -ar 16000 -b:a 32k /tmp/temp_audio.mp3"))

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
}

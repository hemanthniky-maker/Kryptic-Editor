package com.example

import com.example.data.AiDirectorService
import com.example.data.AiVideoAnalyzer
import com.example.data.WhisperAudioFrontend
import com.example.model.AiCaptionPlan
import com.example.model.AiEditOperation
import com.example.model.AiMediaAnalysis
import com.example.model.AiProvider
import com.example.model.DetectedFace
import com.example.model.FaceSample
import com.example.model.OfflineWhisperModel
import com.example.model.TimeRangeSec
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WhisperAndRoutingFixesTest {

    @Test
    fun whisperTokenConfig_v3TurboIdsAndAddedTokensOverride() {
        val v3 = WhisperAudioFrontend.WhisperTokenConfig.forModel(OfflineWhisperModel.LARGE_V3_TURBO)
        assertEquals(50358, v3.langEnd)
        assertEquals(50359, v3.translate)
        assertEquals(50360, v3.transcribe)
        assertEquals(50363, v3.noSpeech)
        assertEquals(50364, v3.noTimestamps)
        assertEquals(50365, v3.timestampBegin)
        assertEquals(51865, v3.timestampEnd)

        val v2 = WhisperAudioFrontend.WhisperTokenConfig.forModel(OfflineWhisperModel.SMALL)
        assertEquals(50359, v2.transcribe)
        assertEquals(50364, v2.timestampBegin)

        val customJson = """{"<|transcribe|>": 50360, "<|notimestamps|>": 50364, "<|0.00|>": 50365, "<|30.00|>": 51865}"""
        val parsed = WhisperAudioFrontend.WhisperTokenConfig.fromAddedTokensJson(customJson, v2)
        assertEquals(50360, parsed.transcribe)
        assertEquals(50364, parsed.noTimestamps)
        assertEquals(50365, parsed.timestampBegin)
        assertEquals(51865, parsed.timestampEnd)

        val idToToken = mapOf(100 to "Hello", 101 to "Ġv3")
        val tsStart = v3.timestampBegin + 100 // 2.00s
        val tsEnd = v3.timestampBegin + 225   // 4.50s
        val tokens = listOf(tsStart, 100, 101, tsEnd, v3.eot)
        assertEquals(4.5, WhisperAudioFrontend.findLastTimestampSec(tokens, 30.0, v3) ?: -1.0, 0.01)
        val cues = WhisperAudioFrontend.parseTimestampedSegments(tokens, idToToken, 10.0, 30.0, v3)
        assertEquals(1, cues.size)
        assertEquals("Hello v3", cues.first().text)
        assertEquals(12.0, cues.first().startSec, 0.02)
        assertEquals(14.5, cues.first().endSec, 0.02)
    }

    @Test
    fun whisperFrontend_exact400FftMelShapesAndSafeCueSplitting() {
        assertEquals(400, WhisperAudioFrontend.N_FFT)
        assertEquals(400, WhisperAudioFrontend.FFT_SIZE)
        assertEquals(201, WhisperAudioFrontend.N_FREQ_BINS)

        val samples = FloatArray(WhisperAudioFrontend.SAMPLE_RATE * 2) { i ->
            (0.35 * sin(2.0 * PI * 440.0 * i / WhisperAudioFrontend.SAMPLE_RATE)).toFloat()
        }
        val mel80 = WhisperAudioFrontend.computeLogMelSpectrogram(samples, nMels = 80)
        assertEquals(80 * WhisperAudioFrontend.N_FRAMES, mel80.size)
        assertTrue(mel80.all { it.isFinite() })

        val mel128 = WhisperAudioFrontend.computeLogMelSpectrogram(samples, nMels = 128)
        assertEquals(128 * WhisperAudioFrontend.N_FRAMES, mel128.size)
        assertTrue(mel128.all { it.isFinite() })

        // Verify cue splitting never overruns cue.endSec on tight durations
        val tightCue = AiCaptionPlan(
            startSec = 1.0,
            endSec = 1.6,
            text = "one two three four five six seven eight nine ten eleven twelve"
        )
        val split = WhisperAudioFrontend.splitLongCueUsingSpeechWindows(tightCue, emptyList(), maxWords = 4)
        assertTrue(split.isNotEmpty())
        assertTrue("Split cue must never exceed original endSec", split.all { it.endSec <= tightCue.endSec + 0.001 })
        assertTrue("Split cue start must stay ordered", split.zipWithNext().all { (a, b) -> b.startSec >= a.startSec })
    }

    @Test
    fun whisperFrontend_preservesCombiningMarksAndRealShortWords() {
        val devanagari = "नमस्ते दुनिया"
        val arabic = "مَرْحَبًا بِكُمْ"
        val cues = listOf(
            AiCaptionPlan(0.0, 1.0, devanagari),
            AiCaptionPlan(1.0, 2.0, arabic),
            AiCaptionPlan(2.0, 2.5, "okay"),
            AiCaptionPlan(2.5, 3.0, "yes"),
            AiCaptionPlan(3.0, 3.5, "thank you"),
            AiCaptionPlan(3.5, 4.0, "bye"),
            AiCaptionPlan(4.0, 4.3, "I"),
            AiCaptionPlan(4.3, 4.6, "a"),
            AiCaptionPlan(4.6, 5.6, "thanks for watching"),
            AiCaptionPlan(5.6, 6.6, "[music]")
        )
        val filtered = WhisperAudioFrontend.filterHallucinatedCues(cues)
        val texts = filtered.map { it.text }
        assertTrue(devanagari in texts)
        assertTrue(arabic in texts)
        assertTrue("okay" in texts)
        assertTrue("yes" in texts)
        assertTrue("thank you" in texts)
        assertTrue("bye" in texts)
        assertTrue("I" in texts)
        assertTrue("a" in texts)
        assertFalse("thanks for watching" in texts)
        assertFalse("[music]" in texts)
    }

    @Test
    fun clusterSpeakersAndFaceCutGuard_ignoreZeroFacesAndSmoothWalkingSubject() {
        // Uniform pitch PCM (single voice) with zero-face frames at varying centerX values
        val sr = 16_000
        val sampleCount = sr * 4
        val buf = ByteBuffer.allocate(sampleCount * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until sampleCount) {
            val s = (0.3 * sin(2.0 * PI * 140.0 * i / sr) * 32767.0).toInt()
            buf.putShort(s.toShort())
        }
        val pcm = buf.array()
        val cues = listOf(
            AiCaptionPlan(0.0, 1.0, "First line", speaker = 1),
            AiCaptionPlan(1.0, 2.0, "Second line", speaker = 1),
            AiCaptionPlan(2.0, 3.0, "Third line", speaker = 1),
            AiCaptionPlan(3.0, 4.0, "Fourth line", speaker = 1)
        )
        val zeroFaceSamples = listOf(
            FaceSample(0.5, 0.2f, 0.5f, emptyList()),
            FaceSample(1.5, 0.8f, 0.5f, emptyList()),
            FaceSample(2.5, 0.2f, 0.5f, emptyList()),
            FaceSample(3.5, 0.8f, 0.5f, emptyList())
        )
        val clustered = AiVideoAnalyzer.clusterSpeakersByVoice(cues, pcm, sr, zeroFaceSamples)
        assertEquals(1, clustered.map { it.speaker }.distinct().size)

        // Smooth walking subject drifting from left (0.2) to right (0.8) across 5 seconds
        val walkingSamples = listOf(
            FaceSample(0.0, 0.20f, 0.5f, listOf(DetectedFace(0.20f, 0.5f, 0.1f))),
            FaceSample(1.0, 0.35f, 0.5f, listOf(DetectedFace(0.35f, 0.5f, 0.1f))),
            FaceSample(2.0, 0.50f, 0.5f, listOf(DetectedFace(0.50f, 0.5f, 0.1f))),
            FaceSample(3.0, 0.65f, 0.5f, listOf(DetectedFace(0.65f, 0.5f, 0.1f))),
            FaceSample(4.0, 0.80f, 0.5f, listOf(DetectedFace(0.80f, 0.5f, 0.1f)))
        )
        val walkingAnalysis = AiMediaAnalysis(
            durationSec = 4.5, width = 1080, height = 1920, hasAudio = true,
            silenceRanges = emptyList(), speechRanges = listOf(TimeRangeSec(0.0, 4.0)),
            beatTimestampsSec = emptyList(), faceSamples = walkingSamples
        )
        val afterWalkHeuristic = AiDirectorService.applyFaceCutSpeakerHeuristic(cues, walkingAnalysis)
        assertEquals(1, afterWalkHeuristic.map { it.speaker }.distinct().size)

        // True camera cut: abrupt jump from 0.22 to 0.78 within 0.5s
        val cutSamples = listOf(
            FaceSample(0.5, 0.22f, 0.5f, listOf(DetectedFace(0.22f, 0.5f, 0.1f))),
            FaceSample(1.0, 0.24f, 0.5f, listOf(DetectedFace(0.24f, 0.5f, 0.1f))),
            FaceSample(1.5, 0.78f, 0.5f, listOf(DetectedFace(0.78f, 0.5f, 0.1f))),
            FaceSample(2.5, 0.76f, 0.5f, listOf(DetectedFace(0.76f, 0.5f, 0.1f)))
        )
        val cutAnalysis = walkingAnalysis.copy(faceSamples = cutSamples)
        val afterCutHeuristic = AiDirectorService.applyFaceCutSpeakerHeuristic(cues, cutAnalysis)
        assertEquals(2, afterCutHeuristic.map { it.speaker }.distinct().size)
    }

    @Test
    fun diarizationPrompt_carriesPrevEndAndSpeakerContextAcrossChunks() {
        val analysis = AiMediaAnalysis(
            durationSec = 60.0, width = 1080, height = 1920, hasAudio = true,
            silenceRanges = emptyList(), speechRanges = emptyList(),
            beatTimestampsSec = emptyList(), faceSamples = emptyList()
        )
        val prompt = AiDirectorService.buildDiarizationUserPrompt(
            cues = listOf(AiCaptionPlan(31.2, 32.5, "Yes exactly")),
            analysis = analysis,
            indexOffset = 120,
            previousEndSec = 30.0,
            previousSpeakerContext = listOf(119 to AiCaptionPlan(28.5, 30.0, "Makes sense right?", speaker = 2))
        )
        assertTrue(prompt.contains("PREVIOUS CHUNK SPEAKER CONTEXT"))
        assertTrue(prompt.contains("119 | 28.50-30.00 | S2 | Makes sense right?"))
        assertTrue("Gap should be 1.20s from previousEndSec=30.0, not 31.20s", prompt.contains("PAUSE 1.20s"))
    }

    @Test
    fun modelRouting_ranksStrongerCloudflareAndGeminiModelsAboveLiteOrFast8B() {
        val cfJson = """
            {
              "result": [
                {"name": "@cf/meta/llama-3.1-8b-instruct-fast", "task": {"name": "Text Generation"}},
                {"name": "@cf/qwen/qwen2.5-14b-instruct", "task": {"name": "Text Generation"}},
                {"name": "@cf/meta/llama-4-scout-17b-16e-instruct", "task": {"name": "Text Generation"}},
                {"name": "@cf/meta/llama-3.3-70b-instruct-fp8-fast", "task": {"name": "Text Generation"}}
              ]
            }
        """.trimIndent()
        val cfRanked = AiDirectorService.rankOpenAiCompatibleChatModels(AiProvider.CLOUDFLARE, cfJson)
        assertEquals(
            listOf(
                "@cf/meta/llama-3.3-70b-instruct-fp8-fast",
                "@cf/meta/llama-4-scout-17b-16e-instruct",
                "@cf/qwen/qwen2.5-14b-instruct",
                "@cf/meta/llama-3.1-8b-instruct-fast"
            ),
            cfRanked
        )

        val geminiJson = """
            {
              "models": [
                {"name": "models/gemini-2.5-flash-lite", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-2.5-flash", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-2.5-pro", "supportedGenerationMethods": ["generateContent"]}
              ]
            }
        """.trimIndent()
        val gemRanked = AiDirectorService.rankAvailableGeminiModels(geminiJson)
        assertEquals(
            listOf("gemini-2.5-pro", "gemini-2.5-flash", "gemini-2.5-flash-lite"),
            gemRanked
        )
    }

    @Test
    fun errorSanitizerAndParser_preserveBareWordsUrlsAndParseCloudflareErrorsAndPerMinute() {
        val raw = "Invalid Gemini API key for https://opencode.ai/zen — whisper or claude gpt failed on @cf/meta/llama-3.1-8b-instruct and gemini-2.5-flash"
        val clean = AiDirectorService.sanitizeUiErrorDetail(raw)
        assertTrue(clean.contains("Gemini"))
        assertTrue(clean.contains("https://opencode.ai/zen"))
        assertTrue(clean.contains("whisper"))
        assertTrue(clean.contains("claude"))
        assertTrue(clean.contains("gpt"))
        assertFalse(clean.contains("llama-3.1-8b"))
        assertFalse(clean.contains("gemini-2.5-flash"))

        val cfErrorJson = """{"errors":[{"code":10000,"message":"Authentication error"}],"success":false}"""
        val cfParsed = AiDirectorService.parseApiError(cfErrorJson)
        assertEquals("Authentication error", cfParsed.detail)
        assertEquals("10000", cfParsed.code)

        val rpmJson = """{"error":{"message":"Quota exceeded: RequestsPerMinute limit: 0"}}"""
        val rpmParsed = AiDirectorService.parseApiError(rpmJson)
        assertFalse("PerMinute limit should be treated as transient rate limit, not billing quota", rpmParsed.isQuotaExhausted)
    }

    @Test
    fun providerRequestsAndContentExtraction_handleThinkingPartsAndHfWordTimestamps() {
        val hfReq = AiDirectorService.buildHuggingFaceWhisperRequest("hf_test", "openai/whisper-large-v3-turbo", byteArrayOf(1, 2, 3))
        val buf = okio.Buffer()
        hfReq.body!!.writeTo(buf)
        val hfBody = buf.readUtf8()
        assertTrue(hfBody.contains("\"return_timestamps\":\"word\""))

        val whisperReq = AiDirectorService.buildWhisperMultipartRequest(
            provider = AiProvider.GROQ,
            baseUrl = AiProvider.GROQ.baseUrl,
            apiKey = "gsk_test",
            mp3Bytes = byteArrayOf(1, 2, 3)
        )
        val wBuf = okio.Buffer()
        whisperReq.body!!.writeTo(wBuf)
        val wBody = wBuf.readUtf8()
        assertFalse("Whisper multipart must not pass imperative editing prompt", wBody.contains("name=\"prompt\""))

        val analysis = AiMediaAnalysis(
            durationSec = 5.0, width = 1080, height = 1920, hasAudio = true,
            silenceRanges = emptyList(), speechRanges = emptyList(),
            beatTimestampsSec = emptyList(), faceSamples = emptyList()
        )
        val reqObj = AiDirectorService.buildRequestJson("Edit cleanly", analysis, hasBackgroundMusic = false, modelId = "gemini-2.5-flash")
        val thinkingBudget = reqObj["generationConfig"]?.jsonObject?.get("thinkingConfig")?.jsonObject?.get("thinkingBudget")?.jsonPrimitive?.content
        assertEquals("0", thinkingBudget)

        // Gemini multi-part text concatenation + skip thought parts
        val gemResp = """
            {"candidates":[{"content":{"parts":[
                {"thought":true,"text":"internal reasoning"},
                {"text":"{\"mode\":"},
                {"text":"\"patch\"}"}
            ]}}]}
        """.trimIndent()
        assertEquals("""{"mode":"patch"}""", AiDirectorService.extractCandidateText(gemResp))

        val thoughtOnlyResp = """{"candidates":[{"content":{"parts":[{"thought":true,"text":"only thought"}]}}]}"""
        assertNull(AiDirectorService.extractCandidateText(thoughtOnlyResp))

        // Claude multi-part text concatenation + skip thinking block
        val claudeResp = """
            {"content":[
                {"type":"thinking","thinking":"secret chain"},
                {"type":"text","text":"{\"mode\":"},
                {"type":"text","text":"\"patch\"}"}
            ]}
        """.trimIndent()
        assertEquals("""{"mode":"patch"}""", AiDirectorService.extractClaudeContentText(claudeResp))

        assertNotNull(OkHttpClient())
    }

    @Test
    fun editOperationSanitizeNonFinite_replacesNaNAndInfinityWithNull() {
        val op = AiEditOperation(
            op = "set_color",
            brightness = Double.NaN,
            contrast = Double.POSITIVE_INFINITY,
            saturation = Double.NEGATIVE_INFINITY,
            warmth = 0.15,
            targetDbfs = Double.NaN
        )
        val clean = op.sanitizeNonFinite()
        assertNull(clean.brightness)
        assertNull(clean.contrast)
        assertNull(clean.saturation)
        assertNull(clean.targetDbfs)
        assertEquals(0.15, clean.warmth ?: -1.0, 0.001)
    }
}

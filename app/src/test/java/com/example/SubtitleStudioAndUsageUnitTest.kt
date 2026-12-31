package com.example

import com.example.data.AiDirectorService
import com.example.data.AiTimelineBuilder
import com.example.data.AiUsageTracker
import com.example.model.AiCaptionPlan
import com.example.model.AiMediaAnalysis
import com.example.model.AiProvider
import com.example.model.EditorClip
import com.example.util.SubtitleHighlightUtil
import okhttp3.Headers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleStudioAndUsageUnitTest {

    @Test
    fun subtitleHighlight_extractWordSpans_matchesWordsAndOffsets() {
        val text = "No action gets taken."
        val spans = SubtitleHighlightUtil.extractWordSpans(text)
        assertEquals(4, spans.size)
        assertEquals("No", spans[0].word)
        assertEquals(0, spans[0].start)
        assertEquals(2, spans[0].end)
        assertEquals("action", spans[1].word)
        assertEquals(3, spans[1].start)
        assertEquals(9, spans[1].end)
        assertEquals("taken.", spans[3].word)
        assertEquals("taken.", text.substring(spans[3].start, spans[3].end))
    }

    @Test
    fun subtitleHighlight_extractWordSpans_emptyAndWhitespaceOnly() {
        assertTrue(SubtitleHighlightUtil.extractWordSpans("").isEmpty())
        assertTrue(SubtitleHighlightUtil.extractWordSpans("   \n\t ").isEmpty())
    }

    @Test
    fun subtitleHighlight_toggleWordIndex_addsRemovesAndIgnoresNegative() {
        val s1 = SubtitleHighlightUtil.toggleWordIndex(emptySet(), 1)
        assertEquals(setOf(1), s1)
        val s2 = SubtitleHighlightUtil.toggleWordIndex(s1, 3)
        assertEquals(setOf(1, 3), s2)
        val s3 = SubtitleHighlightUtil.toggleWordIndex(s2, 1)
        assertEquals(setOf(3), s3)
        val s4 = SubtitleHighlightUtil.toggleWordIndex(s3, -1)
        assertEquals(setOf(3), s4)
    }

    @Test
    fun usageTracker_parseResetDurationSeconds_handlesCompoundFormats() {
        assertEquals(125L, AiUsageTracker.parseResetDurationSeconds("2m5s"))
        assertEquals(3661L, AiUsageTracker.parseResetDurationSeconds("1h1m1s"))
        assertEquals(42L, AiUsageTracker.parseResetDurationSeconds("42"))
        assertEquals(0L, AiUsageTracker.parseResetDurationSeconds("400ms"))
        assertEquals(12L, AiUsageTracker.parseResetDurationSeconds("12.4"))
        assertNull(AiUsageTracker.parseResetDurationSeconds(null))
        assertNull(AiUsageTracker.parseResetDurationSeconds(""))
        assertNull(AiUsageTracker.parseResetDurationSeconds("invalid"))
    }

    @Test
    fun usageTracker_extractRateLimitHeaders_picksHigherUsageWindow() {
        val headers = Headers.Builder()
            .add("x-ratelimit-limit-tokens", "10000")
            .add("x-ratelimit-remaining-tokens", "2500")
            .add("x-ratelimit-reset-tokens", "1m30s")
            .add("x-ratelimit-limit-requests", "100")
            .add("x-ratelimit-remaining-requests", "80")
            .add("x-ratelimit-reset-requests", "5m")
            .build()

        val snap = AiUsageTracker.extractRateLimitHeaders(AiProvider.GROQ, headers)
        assertNotNull(snap)
        assertEquals(75, snap!!.liveWindowUsedPercent)
        assertEquals("Token window", snap.liveWindowLabel)
        assertEquals(90L, snap.liveResetSeconds)
        assertEquals(2500L, snap.liveRemainingTokens)
        assertEquals(10000L, snap.liveLimitTokens)
        assertEquals(80L, snap.liveRemainingRequests)
        assertEquals(100L, snap.liveLimitRequests)
    }

    @Test
    fun usageTracker_extractRateLimitHeaders_returnsNullWhenMissing() {
        val headers = Headers.Builder().add("content-type", "application/json").build()
        assertNull(AiUsageTracker.extractRateLimitHeaders(AiProvider.GEMINI, headers))
    }

    @Test
    fun usageTracker_extractReportedTotalTokens_supportsGeminiAndOpenAiFormats() {
        val geminiJson = """{"usageMetadata":{"promptTokenCount":120,"candidatesTokenCount":80,"totalTokenCount":200}}"""
        assertEquals(200L, AiUsageTracker.extractReportedTotalTokens(geminiJson))

        val geminiFallbackJson = """{"usageMetadata":{"promptTokenCount":120,"candidatesTokenCount":45}}"""
        assertEquals(165L, AiUsageTracker.extractReportedTotalTokens(geminiFallbackJson))

        val openAiJson = """{"usage":{"total_tokens":512}}"""
        assertEquals(512L, AiUsageTracker.extractReportedTotalTokens(openAiJson))

        val anthropicJson = """{"usage":{"input_tokens":300,"output_tokens":150}}"""
        assertEquals(450L, AiUsageTracker.extractReportedTotalTokens(anthropicJson))

        assertEquals(0L, AiUsageTracker.extractReportedTotalTokens("not json"))
    }

    @Test
    fun usageTracker_estimateDailyUsage_marksEstimatedBasis() {
        val (groqAudioPct, groqAudioBasis) = AiUsageTracker.estimateDailyUsage(
            provider = AiProvider.GROQ,
            requests = 2,
            tokens = 0L,
            audioSec = 720.0
        )
        assertEquals(10, groqAudioPct)
        assertTrue(groqAudioBasis!!.startsWith("est."))

        val (cfPct, cfBasis) = AiUsageTracker.estimateDailyUsage(
            provider = AiProvider.CLOUDFLARE,
            requests = 20,
            tokens = 0L,
            audioSec = 0.0
        )
        assertEquals(10, cfPct)
        assertTrue(cfBasis!!.startsWith("est."))

        val (geminiPct, geminiBasis) = AiUsageTracker.estimateDailyUsage(
            provider = AiProvider.GEMINI,
            requests = 25,
            tokens = 0L,
            audioSec = 0.0
        )
        assertEquals(10, geminiPct)
        assertTrue(geminiBasis!!.startsWith("est."))
    }

    @Test
    fun diarization_buildPromptAndParseSpeakerAssignments_assignsMultiSpeakers() {
        val cues = listOf(
            AiCaptionPlan(startSec = 0.0, endSec = 1.8, text = "Why did you start this?", speaker = 1),
            AiCaptionPlan(startSec = 2.6, endSec = 4.2, text = "Because nobody else would.", speaker = 1),
            AiCaptionPlan(startSec = 4.5, endSec = 6.0, text = "That makes sense.", speaker = 1)
        )
        val analysis = AiMediaAnalysis(
            durationSec = 6.0,
            width = 1080,
            height = 1920,
            hasAudio = true,
            silenceRanges = emptyList(),
            speechRanges = emptyList(),
            beatTimestampsSec = emptyList(),
            faceSamples = emptyList()
        )

        val prompt = AiDirectorService.buildDiarizationUserPrompt(cues, analysis)
        assertTrue(prompt.contains("PAUSE 0.80s"))
        assertTrue(prompt.contains("Why did you start this?"))

        val rawResponse = """
            <think>cue 0 is interviewer, cue 1 responds after pause</think>
            ```json
            {"speakers":[[0,1],[1,2],[2,1]]}
            ```
        """.trimIndent()
        val parsed = AiDirectorService.parseSpeakerAssignmentsJson(rawResponse, cues)
        assertNotNull(parsed)
        assertEquals(listOf(1, 2, 1), parsed!!.map { it.speaker })
    }

    @Test
    fun remapSourceCaptions_enforcesFastCutMinimumFloorAndDistinctSpeakerColors() {
        val clip = EditorClip(
            sourceUriString = "file:///tmp/test.mp4",
            cachePath = "/tmp/test.mp4",
            displayName = "test.mp4",
            sourceDurationMs = 5000L,
            trimStartMs = 0L,
            trimEndMs = 5000L,
            timelineStartMs = 0L,
            trackId = "v1"
        )
        val captions = listOf(
            AiCaptionPlan(startSec = 0.0, endSec = 0.05, text = "tiny", speaker = 1), // < 120ms sliver -> skipped
            AiCaptionPlan(startSec = 1.0, endSec = 1.13, text = "First", speaker = 1), // 130ms -> floored >= 150ms
            AiCaptionPlan(startSec = 1.5, endSec = 2.5, text = "Second", speaker = 2)
        )

        val overlays = AiTimelineBuilder.remapSourceCaptionsToTimeline(captions, listOf(clip))
        assertEquals(2, overlays.size)
        assertEquals("First", overlays[0].text)
        assertTrue(overlays[0].endMs - overlays[0].startMs >= 150L)
        assertEquals(1, overlays[0].speakerId)
        assertEquals(2, overlays[1].speakerId)
        assertTrue(overlays[0].colorHex != overlays[1].colorHex)
    }

    @Test
    fun subtitleHighlight_indicesForHighlightWords_mapsAndCapsAtTwo() {
        val text = "No action gets taken today!"
        val indices = SubtitleHighlightUtil.indicesForHighlightWords(text, listOf("ACTION", "taken,", "today!"))
        assertEquals(setOf(1, 3), indices)
        assertTrue(SubtitleHighlightUtil.indicesForHighlightWords(text, listOf("a", " ")).isEmpty())
    }

    @Test
    fun faceCutSpeakerHeuristic_switchesSpeakersWhenSingleFaceFlipsSides() {
        val cues = listOf(
            AiCaptionPlan(startSec = 0.0, endSec = 2.0, text = "First speaker talking", speaker = 1),
            AiCaptionPlan(startSec = 2.5, endSec = 4.5, text = "Second speaker replying", speaker = 1),
            AiCaptionPlan(startSec = 5.0, endSec = 7.0, text = "Back to first speaker", speaker = 1)
        )
        val analysis = AiMediaAnalysis(
            durationSec = 8.0,
            width = 1080,
            height = 1920,
            hasAudio = true,
            silenceRanges = emptyList(),
            speechRanges = emptyList(),
            beatTimestampsSec = emptyList(),
            faceSamples = listOf(
                com.example.model.FaceSample(timeSec = 1.0, centerX = 0.25f),
                com.example.model.FaceSample(timeSec = 3.5, centerX = 0.78f),
                com.example.model.FaceSample(timeSec = 6.0, centerX = 0.28f)
            )
        )
        val result = AiDirectorService.applyFaceCutSpeakerHeuristic(cues, analysis)
        assertEquals(listOf(1, 2, 1), result.map { it.speaker })
    }

    @Test
    fun previewQualityAndSafeZone_cycleThroughAllPresets() {
        assertEquals(com.example.model.PreviewQuality.BALANCED, com.example.model.PreviewQuality.FAST.next())
        assertEquals(com.example.model.PreviewQuality.FULL, com.example.model.PreviewQuality.BALANCED.next())
        assertEquals(com.example.model.PreviewQuality.FAST, com.example.model.PreviewQuality.FULL.next())

        assertEquals(com.example.model.SafeZonePreset.UNIVERSAL, com.example.model.SafeZonePreset.OFF.next())
        assertEquals(com.example.model.SafeZonePreset.REELS, com.example.model.SafeZonePreset.UNIVERSAL.next())
        assertEquals(com.example.model.SafeZonePreset.OFF, com.example.model.SafeZonePreset.SHORTS.next())
    }

    @Test
    fun remapSourceCaptions_appliesAiHighlightWordsAndSafeZoneY() {
        val clip = EditorClip(
            sourceUriString = "file:///tmp/test.mp4",
            cachePath = "/tmp/test.mp4",
            displayName = "test.mp4",
            sourceDurationMs = 5000L,
            trimStartMs = 0L,
            trimEndMs = 5000L,
            timelineStartMs = 0L,
            trackId = "v1"
        )
        val captions = listOf(
            AiCaptionPlan(startSec = 0.5, endSec = 2.0, text = "No action taken", speaker = 1, highlightWords = listOf("action"))
        )
        val overlays = AiTimelineBuilder.remapSourceCaptionsToTimeline(captions, listOf(clip))
        assertEquals(1, overlays.size)
        assertEquals(setOf(1), overlays[0].highlightedWordIndices)
        assertEquals(0.72f, overlays[0].normalizedY, 0.001f)
    }
}

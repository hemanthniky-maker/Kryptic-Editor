package com.example

import com.example.data.AiDirectorService
import com.example.data.AiFfmpegMapper
import com.example.data.AiTimelineBuilder
import com.example.data.AiVideoAnalyzer
import com.example.data.EditorExporter
import com.example.data.KeyframeFfmpegCompiler
import com.example.data.MediaProcessor
import com.example.model.AiCaptionPlan
import com.example.model.AiClipPlan
import com.example.model.AiEditPlan
import com.example.model.AiKeyframePlan
import com.example.model.AiProvider
import com.example.model.AnimatableProperty
import com.example.model.AspectRatioPreset
import com.example.model.EasingType
import com.example.model.EditorAudioTrack
import com.example.model.EditorClip
import com.example.model.EditorColorGrade
import com.example.model.EditorProject
import com.example.model.FourKDownscaleOption
import com.example.model.Keyframe
import com.example.model.KeyframeInterpolator
import com.example.model.TimeRangeSec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

class KrypticUpgradesTest {

    @Test
    fun `keyframe interpolator evaluates linear, eased curves, and slices across splits`() {
        val kfs = listOf(
            Keyframe(id = "k1", timeOffsetSec = 1.0, value = 1.0f, easing = EasingType.LINEAR),
            Keyframe(id = "k2", timeOffsetSec = 3.0, value = 2.0f, easing = EasingType.EASE_IN_OUT)
        )
        assertEquals(1.0f, KeyframeInterpolator.evaluateAt(kfs, 0.5, 9f), 0.001f)
        assertEquals(2.0f, KeyframeInterpolator.evaluateAt(kfs, 4.0, 9f), 0.001f)
        assertEquals(1.5f, KeyframeInterpolator.evaluateAt(kfs, 2.0, 9f), 0.02f)

        val easeInKfs = listOf(
            Keyframe(id = "e1", timeOffsetSec = 0.0, value = 0.0f, easing = EasingType.LINEAR),
            Keyframe(id = "e2", timeOffsetSec = 2.0, value = 1.0f, easing = EasingType.EASE_IN)
        )
        val midEaseIn = KeyframeInterpolator.evaluateAt(easeInKfs, 1.0, 0f)
        assertTrue("Ease-In midpoint should lag < 0.5, got $midEaseIn", midEaseIn < 0.45f)

        val easeOutKfs = listOf(
            Keyframe(id = "o1", timeOffsetSec = 0.0, value = 0.0f, easing = EasingType.LINEAR),
            Keyframe(id = "o2", timeOffsetSec = 2.0, value = 1.0f, easing = EasingType.EASE_OUT)
        )
        val midEaseOut = KeyframeInterpolator.evaluateAt(easeOutKfs, 1.0, 0f)
        assertTrue("Ease-Out midpoint should lead > 0.5, got $midEaseOut", midEaseOut > 0.55f)

        // Toggle / upsert / easing update
        val added = KeyframeInterpolator.toggleAt(kfs, 2.0, 1.75f, EasingType.EASE_OUT, maxTimeSec = 5.0)
        assertEquals(3, added.size)
        val updated = KeyframeInterpolator.upsertAt(added, 2.02, 1.9f, maxTimeSec = 5.0)
        assertEquals(3, updated.size)
        assertEquals(1.9f, KeyframeInterpolator.findNear(updated, 2.0)!!.value, 0.001f)
        val reEased = KeyframeInterpolator.updateEasingNear(updated, 2.0, EasingType.LINEAR)
        assertEquals(EasingType.LINEAR, KeyframeInterpolator.findNear(reEased, 2.0)!!.easing)

        // Removing existing keyframe near playhead
        val removed = KeyframeInterpolator.toggleAt(reEased, 2.01, 1.0f)
        assertEquals(2, removed.size)

        // Split slicing across two halves [0..2.0] and [2.0..4.0]
        val fullTrack = mapOf(
            AnimatableProperty.SCALE to listOf(
                Keyframe(timeOffsetSec = 0.5, value = 1.0f),
                Keyframe(timeOffsetSec = 2.5, value = 1.4f),
                Keyframe(timeOffsetSec = 3.5, value = 1.1f)
            )
        )
        val leftSlice = KeyframeInterpolator.sliceKeyframes(fullTrack, 0.0, 2.0)
        val rightSlice = KeyframeInterpolator.sliceKeyframes(fullTrack, 2.0, 4.0)
        val leftKfs = leftSlice[AnimatableProperty.SCALE]!!
        val rightKfs = rightSlice[AnimatableProperty.SCALE]!!
        assertEquals(listOf(0.5, 2.0), leftKfs.map { it.timeOffsetSec })
        assertEquals(listOf(0.0, 0.5, 1.5), rightKfs.map { it.timeOffsetSec })
        assertEquals(rightKfs.first().value, leftKfs.last().value, 0.01f)
    }

    @Test
    fun `keyframe ffmpeg compiler and exporter emit valid LGPL expressions and cover-fill filters`() {
        val expr = KeyframeFfmpegCompiler.compileExpression(
            keyframes = listOf(
                Keyframe(timeOffsetSec = 0.0, value = 1.0f, easing = EasingType.LINEAR),
                Keyframe(timeOffsetSec = 2.0, value = 1.5f, easing = EasingType.EASE_IN_OUT),
                Keyframe(timeOffsetSec = 4.0, value = 1.2f, easing = EasingType.EASE_OUT)
            ),
            defaultValue = 1.0f,
            timeVar = "t",
            timeShiftSec = 1.5,
            clampMin = 0.2f,
            clampMax = 4.0f
        )
        assertTrue(expr.contains("if(lt((t-1.5)"))
        assertTrue(expr.contains("cos(PI*clip"))
        assertTrue(expr.contains("sin(PI/2*clip"))
        assertFalse(expr.contains("eq="))

        val animatedClip = EditorClip(
            sourceUriString = "file:///tmp/vid.mp4",
            cachePath = "/tmp/vid.mp4",
            displayName = "vid.mp4",
            sourceDurationMs = 5_000L,
            width = 1920,
            height = 1080,
            hasAudio = true,
            fillAspectFrame = true,
            colorGrade = EditorColorGrade(warmth = 0.15f),
            keyframes = mapOf(
                AnimatableProperty.SCALE to listOf(
                    Keyframe(timeOffsetSec = 0.0, value = 1.0f),
                    Keyframe(timeOffsetSec = 2.0, value = 1.25f)
                ),
                AnimatableProperty.ROTATION to listOf(
                    Keyframe(timeOffsetSec = 0.0, value = 0f),
                    Keyframe(timeOffsetSec = 2.0, value = 8f)
                ),
                AnimatableProperty.OPACITY to listOf(
                    Keyframe(timeOffsetSec = 0.0, value = 0.2f),
                    Keyframe(timeOffsetSec = 1.0, value = 1.0f)
                ),
                AnimatableProperty.COLOR_BRIGHTNESS to listOf(
                    Keyframe(timeOffsetSec = 0.0, value = 0.0f),
                    Keyframe(timeOffsetSec = 2.0, value = 0.15f)
                ),
                AnimatableProperty.COLOR_CONTRAST to listOf(
                    Keyframe(timeOffsetSec = 0.0, value = 1.0f),
                    Keyframe(timeOffsetSec = 2.0, value = 1.2f)
                ),
                AnimatableProperty.COLOR_SATURATION to listOf(
                    Keyframe(timeOffsetSec = 0.0, value = 1.0f),
                    Keyframe(timeOffsetSec = 2.0, value = 1.4f)
                ),
                AnimatableProperty.AUDIO_VOLUME to listOf(
                    Keyframe(timeOffsetSec = 0.0, value = 0.3f),
                    Keyframe(timeOffsetSec = 2.0, value = 1.2f)
                )
            )
        )

        val videoChain = EditorExporter.buildTimelineVideoFilterChain(
            clip = animatedClip,
            outW = 1080,
            outH = 1920,
            renderFps = 30,
            timelineStartSec = "0.000"
        )
        assertTrue(videoChain.contains("force_original_aspect_ratio=increase"))
        assertTrue(videoChain.contains("eval=frame"))
        assertTrue(videoChain.contains("rotate=a="))
        assertTrue(videoChain.contains("geq=lum="))
        assertTrue(videoChain.contains("hue="))
        assertTrue(videoChain.contains("colorbalance="))
        assertFalse("Must never use GPL/missing eq filter", Regex("""(^|[,;:\[\s])eq=""").containsMatchIn(videoChain))
        assertFalse(videoChain.contains("libx264"))

        val audioChain = EditorExporter.buildTimelineClipAudioChain(0, animatedClip)
        assertTrue(audioChain.contains(":eval=frame"))
        assertTrue(audioChain.contains("volume='clip"))

        val track = EditorAudioTrack(
            sourceUriString = "file:///tmp/bg.mp3",
            cachePath = "/tmp/bg.mp3",
            displayName = "bg.mp3",
            durationMs = 5_000L,
            keyframes = mapOf(
                AnimatableProperty.AUDIO_VOLUME to listOf(
                    Keyframe(timeOffsetSec = 0.0, value = 0.1f),
                    Keyframe(timeOffsetSec = 3.0, value = 0.6f)
                )
            )
        )
        val extraAudioChain = EditorExporter.buildExtraAudioTrackChain(1, track)
        assertTrue(extraAudioChain.contains(":eval=frame"))
    }

    @Test
    fun `aiFfmpegMapper uses full bleed cover framing and compiles clip keyframes cleanly`() {
        val plan = AiEditPlan(
            clips = listOf(
                AiClipPlan(
                    startSec = 0.0,
                    endSec = 3.0,
                    cropCenterX = 0.4,
                    speed = 1.0,
                    keyframes = listOf(
                        AiKeyframePlan(property = "scale", timeOffsetSec = 0.0, value = 1.0, easing = "ease_out"),
                        AiKeyframePlan(property = "scale", timeOffsetSec = 2.5, value = 1.18, easing = "ease_in_out"),
                        AiKeyframePlan(property = "position_x", timeOffsetSec = 0.0, value = -0.1, easing = "linear"),
                        AiKeyframePlan(property = "position_x", timeOffsetSec = 2.5, value = 0.1, easing = "ease_in_out")
                    )
                )
            ),
            captions = emptyList(),
            aspectRatio = "9:16"
        )
        val cmd = AiFfmpegMapper.buildCommand(
            inputVideoPath = "/tmp/in.mp4",
            inputWidth = 1920,
            inputHeight = 1080,
            inputHasAudio = true,
            plan = plan,
            outputPath = "/tmp/out.mp4"
        ).joinToString(" ")

        assertTrue(cmd.contains("scale=1080:1920:force_original_aspect_ratio=increase"))
        assertTrue(cmd.contains("clip((iw-1080)/2"))
        assertTrue(cmd.contains("-c:v h264_mediacodec"))
        assertFalse(cmd.contains("eq="))
        assertFalse(cmd.contains("libx264"))
    }

    @Test
    fun `4k detection, aspect-preserving downscale math, and LGPL command builder work cleanly`() {
        assertTrue(MediaProcessor.isHighRes4kOrAbove(3840, 2160))
        assertTrue(MediaProcessor.isHighRes4kOrAbove(2160, 3840))
        assertTrue(MediaProcessor.isHighRes4kOrAbove(2560, 1440))
        assertFalse(MediaProcessor.isHighRes4kOrAbove(1920, 1080))
        assertFalse(MediaProcessor.isHighRes4kOrAbove(1080, 1920))

        assertEquals(1920 to 1080, MediaProcessor.computeDownscaleDimensions(3840, 2160, 1080))
        assertEquals(1280 to 720, MediaProcessor.computeDownscaleDimensions(3840, 2160, 720))
        assertEquals(1080 to 1920, MediaProcessor.computeDownscaleDimensions(2160, 3840, 1080))
        assertEquals(3840 to 2160, MediaProcessor.computeDownscaleDimensions(3840, 2160, 2160))

        val args = MediaProcessor.buildDownscaleArgs(
            inputPath = "/tmp/raw_4k.mp4",
            outputPath = "/tmp/1080p.mp4",
            srcWidth = 3840,
            srcHeight = 2160,
            targetShortSide = 1080,
            hasAudio = true
        ).joinToString(" ")
        assertTrue(args.contains("scale=1920:1080:flags=lanczos,setsar=1"))
        assertTrue(args.contains("-c:v h264_mediacodec"))
        assertTrue(args.contains("-pix_fmt yuv420p"))
        assertTrue(args.contains("-c:a aac"))
        assertFalse(args.contains("libx264"))
        assertFalse(args.contains("eq="))
    }

    @Test
    fun `live gemini model discovery ranks helium and latest models first without leaking names in errors`() {
        val listJson = """
            {
              "models": [
                { "name": "models/gemini-2.0-flash", "supportedGenerationMethods": ["generateContent"] },
                { "name": "models/gemini-2.5-pro", "supportedGenerationMethods": ["generateContent"] },
                { "name": "models/gemini-2.5-flash-tts", "supportedGenerationMethods": ["generateContent"] },
                { "name": "models/gemini-3.1-flash-lite", "supportedGenerationMethods": ["generateContent"] },
                { "name": "models/gemini-4-helium-flash", "supportedGenerationMethods": ["generateContent"] },
                { "name": "models/imagen-3.0-generate-002", "supportedGenerationMethods": ["predict"] },
                { "name": "models/text-embedding-004", "supportedGenerationMethods": ["embedContent"] }
              ]
            }
        """.trimIndent()

        val ranked = AiDirectorService.rankAvailableGeminiModels(listJson)
        assertEquals(
            listOf(
                "gemini-4-helium-flash",
                "gemini-3.1-flash-lite",
                "gemini-2.5-pro",
                "gemini-2.0-flash"
            ),
            ranked
        )
        assertFalse(ranked.any { it.contains("tts") || it.contains("imagen") || it.contains("embedding") })
        assertEquals("auto", AiProvider.GEMINI.defaultModelId)
    }

    @Test
    fun `fine speech window detector and caption remapper prevent domino late drift`() {
        // Synthesize 4 seconds of 16kHz mono PCM with 2 crisp voiced bursts at [0.50..1.20] and [2.00..2.80]
        val sampleRate = 16_000
        val totalSamples = sampleRate * 4
        val buf = ByteBuffer.allocate(totalSamples * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until totalSamples) {
            val t = i.toDouble() / sampleRate
            val voiced = (t in 0.50..1.20) || (t in 2.00..2.80)
            val amp = if (voiced) 0.55 else 0.002
            val s = (amp * sin(2.0 * PI * 310.0 * t) * 32767.0).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            buf.putShort(s.toShort())
        }
        val windows = AiVideoAnalyzer.extractFineSpeechWindows(buf.array(), sampleRate)
        assertEquals("Expected 2 distinct voiced bursts, got $windows", 2, windows.size)
        assertTrue(kotlin.math.abs(windows[0].startSec - 0.50) <= 0.12)
        assertTrue(kotlin.math.abs(windows[1].startSec - 2.00) <= 0.12)

        // Back-to-back source captions on a 10s clip must never cascade late drift
        val clip = EditorClip(
            id = "main",
            sourceUriString = "file:///in.mp4",
            cachePath = "/tmp/in.mp4",
            displayName = "in.mp4",
            sourceDurationMs = 10_000L,
            trimStartMs = 0L,
            trimEndMs = 10_000L,
            timelineStartMs = 0L,
            speed = 1.0f
        )
        val caps = (0 until 8).map { i ->
            AiCaptionPlan(
                startSec = i * 1.0,
                endSec = i * 1.0 + 1.05, // slight overlap with next
                text = "Line ${i + 1}"
            )
        }
        val remapped = AiTimelineBuilder.remapSourceCaptionsToTimeline(
            captions = caps,
            timelineClips = listOf(clip)
        )
        assertEquals(8, remapped.size)
        // Last caption at 7.0s source MUST stay near 7.0s (not pushed to 7.8s+)
        assertTrue("Last caption start ${remapped.last().startMs} drifted too late!", remapped.last().startMs in 6_900L..7_050L)
        for (i in 0 until remapped.lastIndex) {
            assertTrue(
                "Caption $i (${remapped[i].endMs}) must not overlap next (${remapped[i + 1].startMs})",
                remapped[i].endMs <= remapped[i + 1].startMs
            )
        }
    }

    @Test
    fun `ai timeline builder enables fillAspectFrame and clamps pan within cover bounds`() {
        val src = EditorClip(
            sourceUriString = "file:///in.mp4",
            cachePath = "/tmp/in.mp4",
            displayName = "in.mp4",
            sourceDurationMs = 8_000L,
            width = 1920,
            height = 1080,
            hasAudio = true
        )
        val base = EditorProject(title = "AI Frame", clips = listOf(src)).ensureTracksAndClamp()
        val plan = AiEditPlan(
            clips = listOf(
                AiClipPlan(
                    startSec = 0.0,
                    endSec = 6.0,
                    cropCenterX = 0.0, // extreme edge request
                    speed = 1.0,
                    startZoom = 1.0,
                    endZoom = 1.15,
                    keyframes = listOf(
                        AiKeyframePlan(property = "position_y", timeOffsetSec = 1.0, value = 0.9, easing = "linear")
                    )
                )
            ),
            aspectRatio = "9:16"
        )
        val out = AiTimelineBuilder.applyPlanToProject(base, src, plan)
        val outClip = out.clips.single()
        assertTrue(outClip.fillAspectFrame)

        // Verify at 9:16 cover, pan Y bounds at 1.0x scale on 16:9->9:16 fit are ~0 (no vertical slack) so Y pan is clamped cleanly to 0
        val bounds = outClip.computeCoverAndPanBounds(1080f, 1920f, 1.0f)
        assertTrue(kotlin.math.abs(outClip.offsetXFraction) <= bounds.maxOffsetX + 0.001f)
        val clampedY = outClip.keyframes[AnimatableProperty.POSITION_Y]!!.single().value
        assertTrue("Vertical pan $clampedY must stay within [${-bounds.maxOffsetY}, ${bounds.maxOffsetY}]", kotlin.math.abs(clampedY) <= bounds.maxOffsetY + 0.001f)
        assertNotNull(outClip.keyframes[AnimatableProperty.SCALE])
    }

    @Test
    fun `429 parser distinguishes insufficient_quota from transient rate limit and scrubs model names`() {
        val quotaBody = """
            {
              "error": {
                "message": "You exceeded your current quota for gpt-4o-mini, please check your plan and billing details.",
                "type": "insufficient_quota",
                "code": "insufficient_quota"
              }
            }
        """.trimIndent()
        val parsedQuota = AiDirectorService.parseApiError(quotaBody)
        assertTrue(parsedQuota.isQuotaExhausted)
        val quotaUiMsg = AiDirectorService.format429Error(AiProvider.OPENAI, parsedQuota)
        assertTrue(quotaUiMsg.contains("quota exceeded", ignoreCase = true))
        assertTrue(quotaUiMsg.contains("billing credits", ignoreCase = true))
        assertFalse(quotaUiMsg.contains("gpt-", ignoreCase = true))

        val rpmBody = """
            {
              "error": {
                "message": "Rate limit reached for gpt-4o-mini on requests per min (RPM): Limit 3, Used 3. Please try again in 20s.",
                "type": "requests",
                "code": "rate_limit_exceeded"
              }
            }
        """.trimIndent()
        val parsedRpm = AiDirectorService.parseApiError(rpmBody)
        assertFalse(parsedRpm.isQuotaExhausted)
        val rpmUiMsg = AiDirectorService.format429Error(
            provider = AiProvider.OPENAI,
            parsed = parsedRpm,
            retryAfterSec = AiDirectorService.parseRetryAfterSec("18")
        )
        assertTrue(rpmUiMsg.contains("rate limit reached", ignoreCase = true))
        assertTrue(rpmUiMsg.contains("18s"))
        assertFalse(rpmUiMsg.contains("gpt-", ignoreCase = true))
        assertFalse(rpmUiMsg.contains("gemini-", ignoreCase = true))
    }
}

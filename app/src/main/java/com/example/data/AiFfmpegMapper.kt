package com.example.data

import android.content.Context
import com.example.model.AiCaptionPlan
import com.example.model.AiClipPlan
import com.example.model.AiEditPlan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToLong

object AiFfmpegMapper {

    suspend fun render(
        context: Context,
        inputVideoPath: String,
        inputWidth: Int,
        inputHeight: Int,
        inputHasAudio: Boolean,
        plan: AiEditPlan,
        backgroundMusicPath: String? = null,
        beatTimestampsSec: List<Double> = emptyList(),
        videoDurationSec: Double = 0.0,
        stripMetadata: Boolean = true,
        outputPath: String,
        onSessionCreated: (Long) -> Unit = {},
        onProgress: (Float, String) -> Unit = { _, _ -> }
    ): MediaProcessor.FfmpegRunResult = withContext(Dispatchers.IO) {
        val tempDir = File(context.cacheDir, "ai_render_${UUID.randomUUID().toString().take(8)}")
        tempDir.mkdirs()
        try {
            val effectiveClips = AiTimelineBuilder.smoothAndPadCuts(
                clips = plan.clips,
                beatTimestampsSec = beatTimestampsSec,
                videoDurationSec = if (videoDurationSec > 0.5) videoDurationSec else {
                    plan.clips.maxOfOrNull { it.endSec } ?: 5.0
                }
            )
            val remappedCaptions = AiTimelineBuilder.remapSourceCaptionsForPlan(plan.captions, effectiveClips)
            val effectivePlan = plan.copy(clips = effectiveClips, captions = remappedCaptions)

            val supportsSubtitles = MediaProcessor.isFilterAvailable("subtitles") ||
                MediaProcessor.isFilterAvailable("ass")
            val srtFile = if (supportsSubtitles && effectivePlan.captions.isNotEmpty()) {
                val target = File(tempDir, "captions.srt")
                if (writeSrtFile(effectivePlan.captions, target)) target else null
            } else {
                null
            }

            val expectedDurationMs = (
                effectivePlan.clips.sumOf { (it.endSec - it.startSec) / it.speed } * 1000.0
                ).roundToLong().coerceAtLeast(500L)

            val args = buildCommand(
                inputVideoPath = inputVideoPath,
                inputWidth = inputWidth,
                inputHeight = inputHeight,
                inputHasAudio = inputHasAudio,
                plan = effectivePlan,
                srtFilePath = srtFile?.absolutePath,
                backgroundMusicPath = backgroundMusicPath?.takeIf { File(it).exists() },
                stripMetadata = stripMetadata,
                outputPath = outputPath,
                includeSubtitlesFilter = supportsSubtitles && srtFile != null
            )

            onProgress(0.66f, "Rendering with hardware H.264…")
            MediaProcessor.executeCommand(
                arguments = args,
                expectedDurationMs = expectedDurationMs,
                onSessionCreated = onSessionCreated,
                onProgress = { pct ->
                    onProgress(0.66f + pct * 0.32f, "Rendering AI edit…")
                }
            )
        } finally {
            runCatching { tempDir.deleteRecursively() }
        }
    }

    /**
     * Translates an AiEditPlan into a single LGPL-safe FFmpeg argument array using
     * h264_mediacodec hardware video encoding and AAC audio encoding.
     */
    fun buildCommand(
        inputVideoPath: String,
        inputWidth: Int,
        inputHeight: Int,
        inputHasAudio: Boolean,
        plan: AiEditPlan,
        srtFilePath: String? = null,
        backgroundMusicPath: String? = null,
        stripMetadata: Boolean = true,
        outputPath: String,
        includeSubtitlesFilter: Boolean = true
    ): Array<String> {
        val clips = plan.clips.ifEmpty {
            listOf(AiClipPlan(startSec = 0.0, endSec = 5.0, cropCenterX = 0.5, speed = 1.0))
        }
        val safeMusicPath = backgroundMusicPath?.takeIf { it.isNotBlank() }
        val hasMusic = safeMusicPath != null && plan.musicVolume > 0.005
        val (outW, outH) = targetDimensions(plan.aspectRatio)

        val args = mutableListOf(
            "-hide_banner",
            "-y",
            "-i", inputVideoPath
        )

        var musicInputIndex = -1
        if (hasMusic) {
            musicInputIndex = 1
            args += listOf("-stream_loop", "-1", "-i", safeMusicPath)
        }

        val filterParts = mutableListOf<String>()
        val concatInputs = mutableListOf<String>()
        val totalOutputSec = clips.sumOf { ((it.endSec - it.startSec).coerceAtLeast(0.25)) / it.speed.coerceIn(0.5, 2.0) }
        val voiceGain = plan.voiceGain.coerceIn(0.5, 1.5)

        clips.forEachIndexed { idx, clip ->
            val start = fmt3(clip.startSec.coerceAtLeast(0.0))
            val end = fmt3(clip.endSec.coerceAtLeast(clip.startSec + 0.25))
            val speed = clip.speed.coerceIn(0.5, 2.0)
            val setPtsFactor = fmt4(1.0 / speed)
            val clipOutDurSec = ((clip.endSec - clip.startSec).coerceAtLeast(0.25)) / speed

            val cropExpr = buildCropFilter(
                aspectRatio = plan.aspectRatio,
                cropCenterX = clip.cropCenterX,
                srcWidth = inputWidth,
                srcHeight = inputHeight
            )
            val z0 = clip.startZoom.coerceIn(1.0, 1.3)
            val z1 = clip.endZoom.coerceIn(1.0, 1.3)
            val zoomStage = buildZoomPunchFilter(z0, z1, outW, outH, clipOutDurSec)

            val fadeStages = mutableListOf<String>()
            val fadeIn = clip.fadeInSec.coerceIn(0.0, minOf(1.0, clipOutDurSec * 0.45))
            val fadeOut = clip.fadeOutSec.coerceIn(0.0, minOf(1.0, clipOutDurSec * 0.45))
            if (fadeIn > 0.05) {
                fadeStages += "fade=t=in:st=0:d=${fmt3(fadeIn)}"
            }
            if (fadeOut > 0.05) {
                val stOut = (clipOutDurSec - fadeOut).coerceAtLeast(0.0)
                fadeStages += "fade=t=out:st=${fmt3(stOut)}:d=${fmt3(fadeOut)}"
            }

            val vLabel = "v$idx"
            val aLabel = "a$idx"

            val vPipeline = buildList {
                add("trim=start=$start:end=$end")
                add("setpts=$setPtsFactor*(PTS-STARTPTS)")
                add(cropExpr)
                add("scale=$outW:$outH")
                if (zoomStage != null) add(zoomStage)
                add("setsar=1")
                addAll(fadeStages)
            }.joinToString(",")
            filterParts += "[0:v]$vPipeline[$vLabel]"

            if (inputHasAudio) {
                val audioSteps = mutableListOf(
                    "atrim=start=$start:end=$end",
                    "asetpts=PTS-STARTPTS"
                )
                audioSteps += buildAtempoChain(speed)
                if (abs(voiceGain - 1.0) > 0.01) {
                    audioSteps += "volume=${fmt2(voiceGain)}"
                }
                val audioFadeIn = maxOf(fadeIn, 0.08).coerceAtMost(clipOutDurSec * 0.45)
                val audioFadeOut = maxOf(fadeOut, 0.08).coerceAtMost(clipOutDurSec * 0.45)
                if (audioFadeIn > 0.02) {
                    audioSteps += "afade=t=in:st=0:d=${fmt3(audioFadeIn)}"
                }
                if (audioFadeOut > 0.02) {
                    val stOut = (clipOutDurSec - audioFadeOut).coerceAtLeast(0.0)
                    audioSteps += "afade=t=out:st=${fmt3(stOut)}:d=${fmt3(audioFadeOut)}"
                }
                audioSteps += "aformat=sample_rates=48000:channel_layouts=stereo"
                filterParts += "[0:a]${audioSteps.joinToString(",")}[$aLabel]"
            } else {
                val clipOutDur = fmt3(clipOutDurSec)
                filterParts += "anullsrc=channel_layout=stereo:sample_rate=48000,atrim=duration=$clipOutDur,asetpts=PTS-STARTPTS[$aLabel]"
            }
            concatInputs += "[$vLabel][$aLabel]"
        }

        if (clips.size == 1) {
            filterParts += "[v0]null[vcat]"
            filterParts += "[a0]anull[acat]"
        } else {
            filterParts += "${concatInputs.joinToString("")}concat=n=${clips.size}:v=1:a=1[vcat][acat]"
        }

        val postVideoFilters = mutableListOf<String>()
        buildPlanColorFilter(plan)?.let { postVideoFilters += it }
        if (includeSubtitlesFilter && !srtFilePath.isNullOrBlank()) {
            val escaped = escapeFilterPath(srtFilePath)
            postVideoFilters += "subtitles='$escaped'"
        }

        val finalVLabel = if (postVideoFilters.isNotEmpty()) {
            filterParts += "[vcat]${postVideoFilters.joinToString(",")}[vout]"
            "vout"
        } else {
            "vcat"
        }

        val finalALabel = if (hasMusic && musicInputIndex >= 0) {
            val vol = fmt2(plan.musicVolume.coerceIn(0.0, 0.5))
            val durStr = fmt3(totalOutputSec.coerceAtLeast(0.25))
            filterParts += "[$musicInputIndex:a]atrim=duration=$durStr,asetpts=PTS-STARTPTS,aformat=sample_rates=48000:channel_layouts=stereo,volume=$vol[bgmusic]"
            if (inputHasAudio) {
                filterParts += "[acat]asplit=2[acat_mix][acat_sc]"
                filterParts += "[bgmusic][acat_sc]sidechaincompress=threshold=0.03:ratio=6:attack=25:release=350[bgduck]"
                filterParts += "[acat_mix][bgduck]amix=inputs=2:duration=first:dropout_transition=2:normalize=0[aout]"
            } else {
                filterParts += "[bgmusic]anull[aout]"
            }
            "aout"
        } else {
            "acat"
        }

        args += listOf(
            "-filter_complex", filterParts.joinToString(";"),
            "-map", "[$finalVLabel]",
            "-map", "[$finalALabel]"
        )

        if (stripMetadata) {
            args += listOf(
                "-map_metadata", "-1",
                "-map_chapters", "-1",
                "-fflags", "+bitexact"
            )
        }

        args += listOf(
            "-c:v", "h264_mediacodec",
            "-b:v", "8M",
            "-pix_fmt", "yuv420p",
            "-c:a", "aac",
            "-b:a", "192k",
            "-ar", "48000",
            "-movflags", "+faststart",
            outputPath
        )

        return args.toTypedArray()
    }

    fun buildZoomPunchFilter(
        startZoom: Double,
        endZoom: Double,
        outW: Int,
        outH: Int,
        clipDurSec: Double
    ): String? {
        val z0 = startZoom.coerceIn(1.0, 1.3)
        val z1 = endZoom.coerceIn(1.0, 1.3)
        if (abs(z0 - 1.0) <= 0.005 && abs(z1 - 1.0) <= 0.005) return null
        val dur = fmt3(clipDurSec.coerceAtLeast(0.25))
        val expr = "${fmt3(z0)}+(${fmt3(z1 - z0)})*min(1,t/$dur)"
        return "scale=w='max(16,trunc($outW*($expr)/2)*2)':h='max(16,trunc($outH*($expr)/2)*2)':eval=frame,crop=$outW:$outH:(iw-$outW)/2:(ih-$outH)/2"
    }

    /**
     * Builds the dynamic aspect-ratio crop expression using normalized subject center X.
     */
    fun buildCropFilter(
        aspectRatio: String,
        cropCenterX: Double,
        srcWidth: Int,
        srcHeight: Int
    ): String {
        val cx = cropCenterX.coerceIn(0.0, 1.0)
        val safeW = srcWidth.coerceAtLeast(1).toDouble()
        val safeH = srcHeight.coerceAtLeast(1).toDouble()
        val srcRatio = safeW / safeH

        return when (aspectRatio) {
            "9:16" -> {
                val targetRatio = 9.0 / 16.0
                if (srcRatio > targetRatio + 0.01) {
                    "crop=ih*9/16:ih:(iw-ih*9/16)*${fmt4(cx)}:0"
                } else {
                    "crop=iw:iw*16/9:0:(ih-iw*16/9)*0.5"
                }
            }
            "1:1" -> {
                if (srcRatio > 1.01) {
                    "crop=ih:ih:(iw-ih)*${fmt4(cx)}:0"
                } else {
                    "crop=iw:iw:0:(ih-iw)*0.5"
                }
            }
            "16:9" -> {
                val targetRatio = 16.0 / 9.0
                if (srcRatio > targetRatio + 0.01) {
                    "crop=ih*16/9:ih:(iw-ih*16/9)*${fmt4(cx)}:0"
                } else {
                    "crop=iw:iw*9/16:0:(ih-iw*9/16)*0.5"
                }
            }
            else -> {
                if (srcRatio > 9.0 / 16.0 + 0.01) {
                    "crop=ih*9/16:ih:(iw-ih*9/16)*${fmt4(cx)}:0"
                } else {
                    "crop=iw:iw*16/9:0:(ih-iw*16/9)*0.5"
                }
            }
        }
    }

    /**
     * LGPL-safe built-in FFmpeg color grading filters combining preset + fine Color adjustments
     * (colorbalance, hue, curves) — strictly avoids the missing/GPL 'eq' filter.
     */
    fun buildPlanColorFilter(plan: AiEditPlan): String? {
        val grade = AiTimelineBuilder.buildColorGradeFromPlan(plan)
        if (grade.isNeutral) {
            return buildColorPresetFilter(plan.colorPreset)
        }
        val stages = mutableListOf<String>()
        if (abs(grade.brightness) > 0.005f || abs(grade.contrast - 1f) > 0.005f) {
            val points = listOf(0.0, 0.25, 0.5, 0.75, 1.0).joinToString(" ") { x ->
                val y = ((x - 0.5) * grade.contrast + 0.5 + grade.brightness).coerceIn(0.0, 1.0)
                String.format(Locale.US, "%.2f/%.3f", x, y)
            }
            stages += "curves=m='$points'"
        }
        if (abs(grade.saturation - 1f) > 0.005f) {
            stages += "hue=s=${fmt2(grade.saturation.toDouble())}"
        }
        if (abs(grade.warmth) > 0.005f || abs(grade.tint) > 0.005f) {
            val rs = fmt2((grade.warmth * 0.22f + grade.tint * 0.08f).toDouble().coerceIn(-0.45, 0.45))
            val gs = fmt2((-grade.tint * 0.18f).toDouble().coerceIn(-0.45, 0.45))
            val bs = fmt2((-grade.warmth * 0.22f + grade.tint * 0.08f).toDouble().coerceIn(-0.45, 0.45))
            stages += "colorbalance=rs=$rs:gs=$gs:bs=$bs"
        }
        return stages.takeIf { it.isNotEmpty() }?.joinToString(",")
    }

    /**
     * LGPL-safe built-in FFmpeg color grading filters (colorbalance, hue, curves)
     * — intentionally avoids the GPL/missing 'eq' filter in ffmpeg-kit-full.
     */
    fun buildColorPresetFilter(colorPreset: String): String? = when (colorPreset.lowercase(Locale.US)) {
        "warm_vintage" ->
            "colorbalance=rs=0.08:gs=0.03:bs=-0.09:rm=0.06:bm=-0.06,hue=s=0.92,curves=m='0/0.02 0.25/0.24 0.75/0.78 1/0.98'"
        "teal_orange" ->
            "colorbalance=rs=-0.08:gs=0.02:bs=0.10:rh=0.10:gh=0.02:bh=-0.08,hue=s=1.15,curves=m='0/0 0.25/0.22 0.75/0.79 1/1'"
        "bw_contrast" ->
            "hue=s=0,curves=m='0/0 0.25/0.18 0.75/0.84 1/1'"
        else -> null
    }

    fun buildAtempoChain(speed: Double): List<String> {
        var remaining = speed.coerceIn(0.25, 4.0)
        val filters = mutableListOf<String>()
        while (remaining > 2.0) {
            filters += "atempo=2.0"
            remaining /= 2.0
        }
        while (remaining < 0.5) {
            filters += "atempo=0.5"
            remaining *= 2.0
        }
        filters += "atempo=${fmt3(remaining)}"
        return filters
    }

    /**
     * Gently snaps clip cut boundaries to nearby detected beat timestamps within toleranceSec.
     */
    fun snapClipsToBeats(
        clips: List<AiClipPlan>,
        beatTimestampsSec: List<Double>,
        videoDurationSec: Double,
        toleranceSec: Double = 0.22
    ): List<AiClipPlan> {
        if (beatTimestampsSec.isEmpty() || clips.isEmpty()) return clips
        return clips.map { clip ->
            val nearestStart = beatTimestampsSec.minByOrNull { abs(it - clip.startSec) }
                ?.takeIf { abs(it - clip.startSec) <= toleranceSec }
                ?: clip.startSec
            val nearestEnd = beatTimestampsSec.minByOrNull { abs(it - clip.endSec) }
                ?.takeIf { abs(it - clip.endSec) <= toleranceSec }
                ?: clip.endSec
            val safeStart = nearestStart.coerceIn(0.0, (videoDurationSec - 0.25).coerceAtLeast(0.0))
            val safeEnd = nearestEnd.coerceIn(safeStart + 0.25, videoDurationSec)
            clip.copy(
                startSec = fmt2(safeStart).toDoubleOrNull() ?: safeStart,
                endSec = fmt2(safeEnd).toDoubleOrNull() ?: safeEnd
            )
        }
    }

    fun writeSrtFile(captions: List<AiCaptionPlan>, outputFile: File): Boolean {
        val valid = captions.filter { it.text.isNotBlank() && it.endSec > it.startSec }
        if (valid.isEmpty()) return false
        val content = buildString {
            valid.forEachIndexed { idx, cap ->
                append(idx + 1).append('\n')
                append(formatSrtTime(cap.startSec))
                append(" --> ")
                append(formatSrtTime(cap.endSec))
                append('\n')
                append(cap.text.replace('\r', ' ').replace('\n', ' ').replace("-->", "->").trim())
                append("\n\n")
            }
        }
        outputFile.writeText(content, Charsets.UTF_8)
        return true
    }

    fun formatSrtTime(seconds: Double): String {
        val totalMs = (seconds.coerceAtLeast(0.0) * 1000.0).roundToLong()
        val hrs = totalMs / 3_600_000L
        val mins = (totalMs % 3_600_000L) / 60_000L
        val secs = (totalMs % 60_000L) / 1000L
        val ms = totalMs % 1000L
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", hrs, mins, secs, ms)
    }

    fun escapeFilterPath(path: String): String =
        path.replace("\\", "\\\\")
            .replace(":", "\\:")
            .replace("'", "\\'")
            .replace(",", "\\,")
            .replace(";", "\\;")
            .replace("[", "\\[")
            .replace("]", "\\]")

    private fun targetDimensions(aspectRatio: String): Pair<Int, Int> = when (aspectRatio) {
        "16:9" -> 1920 to 1080
        "1:1" -> 1080 to 1080
        else -> 1080 to 1920
    }

    private fun fmt2(value: Double): String = String.format(Locale.US, "%.2f", value)
    private fun fmt3(value: Double): String = String.format(Locale.US, "%.3f", value)
    private fun fmt4(value: Double): String = String.format(Locale.US, "%.4f", value)
}

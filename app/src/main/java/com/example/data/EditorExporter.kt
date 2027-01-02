package com.example.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.ForegroundColorSpan
import androidx.core.content.res.ResourcesCompat
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.ReturnCode
import com.example.R
import com.example.model.AnimatableProperty
import com.example.model.EditorAudioTrack
import com.example.model.EditorClip
import com.example.model.EditorExportSettings
import com.example.model.EditorFonts
import com.example.model.EditorProject
import com.example.util.KrypticDiagnostics
import com.example.model.EditorTextOverlay
import com.example.model.EditorTransitionType
import com.example.model.TextAnimationStyle
import com.example.util.FileHelper
import com.example.util.SubtitleHighlightUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.roundToLong

object EditorExporter {

    data class ExportResult(
        val succeeded: Boolean,
        val cancelled: Boolean,
        val outputUri: Uri? = null,
        val displayName: String = "",
        val destinationLabel: String = "Movies/Kryptic Editor",
        val errorMessage: String? = null
    )

    suspend fun exportProject(
        context: Context,
        project: EditorProject,
        settings: EditorExportSettings,
        onSessionCreated: (Long) -> Unit,
        onProgress: (Float, String) -> Unit
    ): ExportResult = withContext(Dispatchers.IO) {
        if (project.clips.isEmpty() && project.audioTracks.isEmpty() && project.textOverlays.isEmpty()) {
            return@withContext ExportResult(
                succeeded = false,
                cancelled = false,
                errorMessage = "Add a clip, audio, or text before exporting."
            )
        }

        return@withContext KrypticDiagnostics.measureSuspendSpan(
            category = "export",
            action = "mp4_render",
            details = "clips=${project.clips.size}, audio=${project.audioTracks.size}, text=${project.textOverlays.size}, aspect=${project.aspectRatio.label}, fps=${settings.fps.value}"
        ) {
        val tempDir = File(context.cacheDir, "editor_export_${UUID.randomUUID().toString().take(8)}")
        tempDir.mkdirs()
        val tempOutputFile = File(tempDir, "render.mp4")

        try {
            onProgress(0.02f, "Initializing render engine…")
            MediaProcessor.ensureEngineInitialized()

            val (outW, outH) = estimateOutputDimensions(project, settings)
            val totalDurationMs = project.totalDurationMs.coerceAtLeast(300L)
            val targetFps = settings.fps.value

            onProgress(0.06f, "Preparing overlays…")
            val textOrder = project.textTracks.associate { it.id to it.orderIndex }
            val activeOverlays = project.textOverlays
                .filter {
                    project.isTrackVisible(it.trackId) && it.text.isNotBlank() && it.endMs > it.startMs
                }
                .sortedWith(compareBy({ textOrder[it.trackId] ?: 0 }, { it.startMs }))

            val overlayFiles = activeOverlays.mapIndexed { idx, overlay ->
                renderOverlayPng(context, overlay, outW, outH, File(tempDir, "ov_$idx.png"))
            }

            onProgress(
                0.09f,
                if (settings.useHardwareEncoder) "Encoding (Hardware H.264)…" else "Encoding (Software H.264)…"
            )

            var run = executeRenderAttempt(
                project = project,
                settings = settings,
                useSoftwareEncoder = !settings.useHardwareEncoder,
                overlaySpecs = activeOverlays.zip(overlayFiles),
                outW = outW,
                outH = outH,
                targetFps = targetFps,
                totalDurationMs = totalDurationMs,
                outputPath = tempOutputFile.absolutePath,
                onSessionCreated = onSessionCreated,
                onProgress = { pct ->
                    onProgress(0.09f + pct * 0.84f, "Encoding MP4…")
                }
            )

            if (!run.succeeded && !run.cancelled && settings.useHardwareEncoder) {
                runCatching { tempOutputFile.delete() }
                onProgress(0.09f, "Retrying with software H.264…")
                run = executeRenderAttempt(
                    project = project,
                    settings = settings,
                    useSoftwareEncoder = true,
                    overlaySpecs = activeOverlays.zip(overlayFiles),
                    outW = outW,
                    outH = outH,
                    targetFps = targetFps,
                    totalDurationMs = totalDurationMs,
                    outputPath = tempOutputFile.absolutePath,
                    onSessionCreated = onSessionCreated,
                    onProgress = { pct ->
                        onProgress(0.09f + pct * 0.84f, "Encoding MP4 (Software)…")
                    }
                )
            }

            if (run.cancelled) {
                return@measureSuspendSpan ExportResult(succeeded = false, cancelled = true)
            }
            if (!run.succeeded || !tempOutputFile.exists() || tempOutputFile.length() == 0L) {
                return@measureSuspendSpan ExportResult(
                    succeeded = false,
                    cancelled = false,
                    errorMessage = run.errorMessage ?: "Export failed to produce a valid MP4."
                )
            }

            val destLabel = "Movies/Kryptic Editor"

            onProgress(0.95f, "Saving to $destLabel…")
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val safeTitle = project.title
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
                .trim('_', '.', '-')
                .take(36)
                .ifBlank { "kryptic_edit" }
            val exportName = "${safeTitle}_${stamp}.mp4"
            val outputUri = FileHelper.exportToMediaStore(context, tempOutputFile, exportName)

            onProgress(1f, "Export complete")
            ExportResult(
                succeeded = true,
                cancelled = false,
                outputUri = outputUri,
                displayName = exportName,
                destinationLabel = destLabel
            )
        } catch (t: Throwable) {
            ExportResult(
                succeeded = false,
                cancelled = false,
                errorMessage = t.message ?: "Unexpected export error."
            )
        } finally {
            runCatching { tempDir.deleteRecursively() }
        }
        }
    }

    fun cancel(sessionId: Long?) {
        if (sessionId != null) {
            runCatching { FFmpegKit.cancel(sessionId) }
        } else {
            runCatching { FFmpegKit.cancel() }
        }
    }

    fun estimateOutputDimensions(
        project: EditorProject,
        settings: EditorExportSettings
    ): Pair<Int, Int> {
        val first = project.clips.minByOrNull { it.timelineStartMs }
        val srcW: Int
        val srcH: Int
        if (first != null) {
            val rotated = first.rotationDeg % 180 != 0
            srcW = (if (rotated) first.height else first.width).coerceAtLeast(320)
            srcH = (if (rotated) first.width else first.height).coerceAtLeast(320)
        } else {
            srcW = 1080
            srcH = 1920
        }
        val targetRatio = project.aspectRatio.ratio ?: (srcW.toFloat() / srcH.toFloat())

        val sourceShort = minOf(srcW, srcH)
        val shortSide = settings.resolution.maxShortSide ?: minOf(sourceShort, 2160)

        val rawW: Int
        val rawH: Int
        if (targetRatio >= 1f) {
            rawH = shortSide
            rawW = (shortSide * targetRatio).roundToInt()
        } else {
            rawW = shortSide
            rawH = (shortSide / targetRatio).roundToInt()
        }

        val evenW = makeEven(rawW.coerceIn(320, 3840))
        val evenH = makeEven(rawH.coerceIn(320, 3840))
        return evenW to evenH
    }

    private fun makeEven(v: Int): Int = if (v % 2 == 0) v else v - 1

    private fun renderOverlayPng(
        context: Context,
        overlay: EditorTextOverlay,
        width: Int,
        height: Int,
        outFile: File
    ): File {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val scaleFactor = minOf(width, height) / 360f
        val textPx = (overlay.fontSizeSp * scaleFactor * 0.92f).coerceIn(22f, height * 0.14f)
        val typeface = EditorFonts.androidTypeface(context, overlay.fontKey)

        val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = overlay.colorHex.toInt()
            textSize = textPx
            this.typeface = typeface
            if (!overlay.hasBackgroundPill) {
                setShadowLayer(textPx * 0.18f, 0f, textPx * 0.06f, Color.argb(200, 0, 0, 0))
            }
        }

        val maxTextWidth = (width * 0.84f).roundToInt().coerceAtLeast(100)
        val styledText: CharSequence = if (overlay.highlightedWordIndices.isNotEmpty()) {
            val spans = SubtitleHighlightUtil.extractWordSpans(overlay.text)
            SpannableString(overlay.text).apply {
                val hlColor = overlay.highlightColorHex.toInt()
                spans.forEach { ws ->
                    if (ws.index in overlay.highlightedWordIndices) {
                        setSpan(
                            ForegroundColorSpan(hlColor),
                            ws.start,
                            ws.end,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                        )
                    }
                }
            }
        } else {
            overlay.text
        }
        val staticLayout = StaticLayout.Builder.obtain(
            styledText,
            0,
            styledText.length,
            textPaint,
            maxTextWidth
        )
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(0f, 1.15f)
            .setIncludePad(false)
            .build()

        var maxLineW = 0f
        for (line in 0 until staticLayout.lineCount) {
            maxLineW = max(maxLineW, staticLayout.getLineWidth(line))
        }
        val textBlockH = staticLayout.height.toFloat()
        val userScale = overlay.scale.coerceIn(0.4f, 3.0f)
        val rotDeg = overlay.rotationDeg.coerceIn(-180f, 180f)
        val padH = if (overlay.hasBackgroundPill) textPx * overlay.pillPaddingHFactor.coerceIn(0.1f, 1.6f) else 0f
        val padV = if (overlay.hasBackgroundPill) textPx * overlay.pillPaddingVFactor.coerceIn(0.05f, 1.0f) else 0f
        val halfBoxW = (maxLineW / 2f + padH) * userScale
        val halfBoxH = (textBlockH / 2f + padV) * userScale
        val rawCenterX = width * overlay.normalizedX.coerceIn(0.08f, 0.92f)
        val rawCenterY = height * overlay.normalizedY.coerceIn(0.08f, 0.92f)
        val centerX = if (halfBoxW * 2f < width) rawCenterX.coerceIn(halfBoxW, width - halfBoxW) else width / 2f
        val centerY = if (halfBoxH * 2f < height) rawCenterY.coerceIn(halfBoxH, height - halfBoxH) else height / 2f

        val hasScaleKfs = !overlay.keyframes[AnimatableProperty.SCALE].isNullOrEmpty()
        val hasRotKfs = !overlay.keyframes[AnimatableProperty.ROTATION].isNullOrEmpty()
        val hasScaleAnim = overlay.animationStyle == TextAnimationStyle.POP ||
            overlay.animationStyle == TextAnimationStyle.ZOOM_OUT

        canvas.save()
        if (hasScaleKfs || hasRotKfs || hasScaleAnim) {
            // Pivot scale/rotation keyframes & scale animations cleanly around image center; FFmpeg overlay positions frame
            canvas.translate(width / 2f, height / 2f)
            if (!hasRotKfs && abs(rotDeg) > 0.1f) canvas.rotate(rotDeg)
            if (!hasScaleKfs && !hasScaleAnim && abs(userScale - 1f) > 0.01f) canvas.scale(userScale, userScale)
        } else {
            canvas.translate(centerX, centerY)
            canvas.rotate(rotDeg)
            canvas.scale(userScale, userScale)
        }

        if (overlay.hasBackgroundPill) {
            val pillRect = RectF(
                -maxLineW / 2f - padH,
                -textBlockH / 2f - padV,
                maxLineW / 2f + padH,
                textBlockH / 2f + padV
            )
            val rawColor = overlay.pillColorHex.toInt()
            val alphaInt = (overlay.pillOpacity.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
            val corner = textPx * overlay.pillCornerRadiusFactor.coerceIn(0f, 1.0f)
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(alphaInt, Color.red(rawColor), Color.green(rawColor), Color.blue(rawColor))
            }
            canvas.drawRoundRect(pillRect, corner, corner, bgPaint)
        }

        canvas.translate(-maxTextWidth / 2f, -textBlockH / 2f)
        staticLayout.draw(canvas)
        canvas.restore()

        FileOutputStream(outFile).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bitmap.recycle()
        return outFile
    }

    private data class AttemptResult(
        val succeeded: Boolean,
        val cancelled: Boolean,
        val errorMessage: String? = null
    )

    private suspend fun executeRenderAttempt(
        project: EditorProject,
        settings: EditorExportSettings,
        useSoftwareEncoder: Boolean,
        overlaySpecs: List<Pair<EditorTextOverlay, File>>,
        outW: Int,
        outH: Int,
        targetFps: Int?,
        totalDurationMs: Long,
        outputPath: String,
        onSessionCreated: (Long) -> Unit,
        onProgress: (Float) -> Unit
    ): AttemptResult = suspendCancellableCoroutine { continuation ->
        val args = mutableListOf(
            "-y",
            "-hide_banner",
            "-nostdin"
        )

        fun existingClipPath(clip: EditorClip): String {
            val rev = clip.reversedCachePath
            return if (clip.isReversed && !rev.isNullOrBlank() && File(rev).exists()) rev else clip.cachePath
        }
        fun existingAudioPath(track: EditorAudioTrack): String {
            val rev = track.reversedCachePath
            return if (track.isReversed && !rev.isNullOrBlank() && File(rev).exists()) rev else track.cachePath
        }

        val videoOrder = project.videoTracks.associate { it.id to it.orderIndex }
        val visibleClips = project.clips
            .filter { project.isTrackVisible(it.trackId) && File(existingClipPath(it)).exists() }
            .sortedWith(compareBy({ videoOrder[it.trackId] ?: 0 }, { it.timelineStartMs }))

        visibleClips.forEach { clip ->
            val clipPath = existingClipPath(clip)
            if (clip.isImage) {
                args += listOf("-loop", "1", "-t", fmtSec(clip.effectiveDurationMs), "-i", clipPath)
            } else {
                val ss = fmtSec(clip.trimStartMs)
                val dur = fmtSec(clip.trimmedSourceMs)
                args += listOf("-ss", ss, "-t", dur, "-i", clipPath)
            }
        }

        val activeAudioClips = project.audioTracks.filter {
            val hasAnyVol = it.volume > 0.001f ||
                (it.keyframes[AnimatableProperty.AUDIO_VOLUME]?.any { kf -> kf.value > 0.001f } == true)
            !project.isTrackMuted(it.trackId) &&
                !it.muted &&
                hasAnyVol &&
                File(existingAudioPath(it)).exists()
        }
        val audioInputStartIdx = visibleClips.size
        activeAudioClips.forEach { track ->
            val ss = fmtSec(track.trimStartMs)
            val dur = fmtSec(track.trimmedSourceMs)
            args += listOf("-ss", ss, "-t", dur, "-i", existingAudioPath(track))
        }

        val overlayInputStartIdx = visibleClips.size + activeAudioClips.size
        overlaySpecs.forEach { (overlay, file) ->
            val hasAnimatedOv = !overlay.keyframes[AnimatableProperty.OPACITY].isNullOrEmpty() ||
                !overlay.keyframes[AnimatableProperty.SCALE].isNullOrEmpty() ||
                !overlay.keyframes[AnimatableProperty.ROTATION].isNullOrEmpty() ||
                overlay.animationStyle != TextAnimationStyle.NONE
            if (hasAnimatedOv) {
                val durMs = (overlay.endMs - overlay.startMs).coerceAtLeast(100L)
                args += listOf("-loop", "1", "-t", fmtSec(durMs), "-i", file.absolutePath)
            } else {
                args += listOf("-i", file.absolutePath)
            }
        }

        val maxClipFps = visibleClips.filterNot { it.isImage }.maxOfOrNull { it.fps } ?: 30f
        val renderFps = targetFps ?: if (maxClipFps >= 50f) 60 else 30
        val totalDurSec = fmtSec(totalDurationMs)

        val filterParts = mutableListOf<String>()
        filterParts += "color=c=black:s=${outW}x${outH}:r=$renderFps:d=$totalDurSec,format=yuv420p[vbase]"
        filterParts += "anullsrc=channel_layout=stereo:sample_rate=48000,atrim=0:$totalDurSec,asetpts=PTS-STARTPTS[abase]"

        var currentVLabel = "vbase"
        val foregroundAudioRefs = mutableListOf<String>()
        val duckedAudioRefs = mutableListOf<String>()

        // Precompute outgoing tail hold durations so adjacent clips remain visible under incoming transitions
        val tailHoldMsByClipId = mutableMapOf<String, Long>()
        visibleClips.groupBy { it.trackId }.values.forEach { trClips ->
            val sorted = trClips.sortedBy { it.timelineStartMs }
            for (k in 0 until sorted.lastIndex) {
                val cur = sorted[k]
                val nxt = sorted[k + 1]
                val flush = (nxt.timelineStartMs - cur.timelineEndMs) in -50L..120L
                val isDual = nxt.transitionInType != EditorTransitionType.NONE &&
                    nxt.transitionInType != EditorTransitionType.DIP_BLACK &&
                    nxt.transitionInType != EditorTransitionType.DIP_WHITE
                if (flush && isDual && nxt.transitionInDurationMs >= 100L) {
                    val hold = nxt.transitionInDurationMs.coerceAtMost(nxt.effectiveDurationMs / 2L)
                    tailHoldMsByClipId[cur.id] = hold
                }
            }
        }

        // Layer each visible visual clip onto its exact timeline position & track stacking order
        visibleClips.forEachIndexed { i, clip ->
            val vLabel = "vc$i"
            val vOutLabel = "vcomp$i"
            val tailHoldMs = tailHoldMsByClipId[clip.id] ?: 0L
            val startSec = fmtSec(clip.timelineStartMs)
            val endSec = fmtSec((clip.timelineEndMs + tailHoldMs).coerceAtMost(totalDurationMs))

            val vChain = buildTimelineVideoFilterChain(
                clip = clip,
                outW = outW,
                outH = outH,
                renderFps = renderFps,
                timelineStartSec = startSec,
                tailHoldSec = if (tailHoldMs > 0L) fmtSec(tailHoldMs) else null
            )
            val posXKfs = clip.keyframes[AnimatableProperty.POSITION_X].orEmpty()
            val posYKfs = clip.keyframes[AnimatableProperty.POSITION_Y].orEmpty()
            val oxExpr = if (posXKfs.isNotEmpty()) {
                KeyframeFfmpegCompiler.compileExpression(
                    keyframes = posXKfs,
                    defaultValue = clip.offsetXFraction,
                    timeVar = "t",
                    timeShiftSec = clip.timelineStartMs / 1000.0,
                    clampMin = -1f,
                    clampMax = 1f
                )
            } else {
                fmtFloat(clip.offsetXFraction.coerceIn(-1f, 1f))
            }
            val oyExpr = if (posYKfs.isNotEmpty()) {
                KeyframeFfmpegCompiler.compileExpression(
                    keyframes = posYKfs,
                    defaultValue = clip.offsetYFraction,
                    timeVar = "t",
                    timeShiftSec = clip.timelineStartMs / 1000.0,
                    clampMin = -1f,
                    clampMax = 1f
                )
            } else {
                fmtFloat(clip.offsetYFraction.coerceIn(-1f, 1f))
            }

            val transType = clip.transitionInType
            val td = fmtFloat((clip.transitionInDurationMs / 1000f).coerceAtMost((clip.effectiveDurationMs / 1000f) / 2f).coerceAtLeast(0.1f))
            val hasTrans = transType != EditorTransitionType.NONE && clip.transitionInDurationMs >= 100L

            val dxExpr = if (clip.fillAspectFrame) {
                "clip(W*($oxExpr),-max(0,(w-W)/2),max(0,(w-W)/2))"
            } else {
                "(W*($oxExpr))"
            }
            val dyExpr = if (clip.fillAspectFrame) {
                "clip(H*($oyExpr),-max(0,(h-H)/2),max(0,(h-H)/2))"
            } else {
                "(H*($oyExpr))"
            }

            val xExpr = when {
                hasTrans && transType == EditorTransitionType.SLIDE_LEFT ->
                    "(W-w)/2+$dxExpr+W*(1-min(1,max(0,(t-$startSec)/$td)))"
                hasTrans && transType == EditorTransitionType.SLIDE_RIGHT ->
                    "(W-w)/2+$dxExpr-W*(1-min(1,max(0,(t-$startSec)/$td)))"
                else -> "(W-w)/2+$dxExpr"
            }
            val yExpr = "(H-h)/2+$dyExpr"

            filterParts += "[$i:v]$vChain[$vLabel]"

            if (hasTrans && transType == EditorTransitionType.WIPE_LEFT) {
                filterParts += buildWipeLeftFilterParts(
                    idx = i,
                    outW = outW,
                    outH = outH,
                    renderFps = renderFps,
                    clipDurSec = fmtSec(clip.effectiveDurationMs + tailHoldMs),
                    startSec = startSec,
                    endSec = endSec,
                    td = td,
                    xExpr = xExpr,
                    yExpr = yExpr,
                    vLabel = vLabel,
                    currentVLabel = currentVLabel,
                    vOutLabel = vOutLabel
                )
            } else {
                filterParts += "[$currentVLabel][$vLabel]overlay=x='$xExpr':y='$yExpr':enable='between(t,$startSec,$endSec)':eof_action=pass[$vOutLabel]"
            }
            currentVLabel = vOutLabel

            val clipHasVol = clip.volume > 0.001f ||
                (clip.keyframes[AnimatableProperty.AUDIO_VOLUME]?.any { kf -> kf.value > 0.001f } == true)
            if (!clip.hasDetachedAudio && !project.isTrackMuted(clip.trackId) && !clip.isImage && clip.hasAudio && !clip.muted && clipHasVol) {
                val aLabel = "aclip$i"
                filterParts += buildTimelineClipAudioChain(i, clip) + "[$aLabel]"
                foregroundAudioRefs += "[$aLabel]"
            }
        }

        // Composite PNG text overlays cleanly across visible text tracks
        overlaySpecs.forEachIndexed { idx, (overlay, _) ->
            val inputIdx = overlayInputStartIdx + idx
            val nextLabel = "vov$idx"
            val spec = buildTextOverlayFilterSpec(
                overlay = overlay,
                totalDurationMs = totalDurationMs
            )
            val ovInputRef = if (spec.preFilterSteps.isNotEmpty()) {
                val alphaLabel = "vova$idx"
                filterParts += "[$inputIdx:v]${spec.preFilterSteps.joinToString(",")}[$alphaLabel]"
                "[$alphaLabel]"
            } else {
                "[$inputIdx:v]"
            }
            filterParts += "[$currentVLabel]${ovInputRef}overlay=x='${spec.overlayXExpr}':y='${spec.overlayYExpr}':enable='between(t,${spec.startSec},${spec.endSec})'[$nextLabel]"
            currentVLabel = nextLabel
        }

        filterParts += "[$currentVLabel]format=yuv420p[vfinal]"
        currentVLabel = "vfinal"

        // Mix extra trimmed/positioned audio clips across all unmuted audio tracks
        activeAudioClips.forEachIndexed { idx, track ->
            val inputIdx = audioInputStartIdx + idx
            val trLabel = "aext$idx"
            filterParts += buildExtraAudioTrackChain(inputIdx, track) + "[$trLabel]"
            if (track.duckUnderSpeech) {
                duckedAudioRefs += "[$trLabel]"
            } else {
                foregroundAudioRefs += "[$trLabel]"
            }
        }

        val (audioMixParts, finalALabel) = buildAudioMixFilterGraph(
            foregroundRefs = foregroundAudioRefs,
            duckedRefs = duckedAudioRefs,
            totalDurSec = totalDurSec
        )
        filterParts += audioMixParts

        args += listOf(
            "-filter_complex", filterParts.joinToString(";"),
            "-map", "[$currentVLabel]",
            "-map", "[$finalALabel]"
        )

        if (settings.stripMetadata) {
            args += listOf(
                "-map_metadata", "-1",
                "-map_chapters", "-1",
                "-fflags", "+bitexact"
            )
        }

        val targetBitrate = when {
            maxOf(outW, outH) >= 1920 -> "10M"
            maxOf(outW, outH) >= 1280 -> "6M"
            else -> "3500k"
        }
        args += if (useSoftwareEncoder) {
            listOf(
                "-c:v", "libx264",
                "-preset", "veryfast",
                "-crf", "20",
                "-pix_fmt", "yuv420p"
            )
        } else {
            listOf(
                "-c:v", "h264_mediacodec",
                "-b:v", targetBitrate,
                "-pix_fmt", "yuv420p"
            )
        }

        args += listOf("-fps_mode", "cfr", "-r", renderFps.toString())

        args += listOf(
            "-c:a", "aac",
            "-b:a", "192k",
            "-ar", "48000",
            "-movflags", "+faststart",
            outputPath
        )

        val timeRegex = Regex("""time=(\d+):(\d+):(\d+(?:\.\d+)?)""")
        val session = FFmpegKit.executeWithArgumentsAsync(
            args.toTypedArray(),
            { finished ->
                val rc = finished.returnCode
                val result = when {
                    ReturnCode.isSuccess(rc) -> AttemptResult(succeeded = true, cancelled = false)
                    ReturnCode.isCancel(rc) -> AttemptResult(succeeded = false, cancelled = true)
                    else -> {
                        val concise = MediaProcessor.extractConciseError(
                            finished.allLogsAsString.orEmpty(),
                            rc?.value
                        )
                        AttemptResult(
                            succeeded = false,
                            cancelled = false,
                            errorMessage = concise
                        )
                    }
                }
                if (continuation.isActive) {
                    continuation.resume(result)
                }
            },
            { log ->
                val line = log.message ?: return@executeWithArgumentsAsync
                timeRegex.find(line)?.let { match ->
                    val hrs = match.groupValues[1].toLongOrNull() ?: 0L
                    val min = match.groupValues[2].toLongOrNull() ?: 0L
                    val sec = match.groupValues[3].toDoubleOrNull() ?: 0.0
                    val processedMs = ((hrs * 3600L + min * 60L) * 1000L) + (sec * 1000.0).roundToLong()
                    onProgress((processedMs.toFloat() / totalDurationMs.toFloat()).coerceIn(0f, 0.99f))
                }
            },
            { stats ->
                val timeMs = stats.time.toLong().coerceAtLeast(0L)
                onProgress((timeMs.toFloat() / totalDurationMs.toFloat()).coerceIn(0f, 0.99f))
            }
        )

        val sessionId = session.sessionId
        onSessionCreated(sessionId)

        continuation.invokeOnCancellation {
            runCatching { FFmpegKit.cancel(sessionId) }
        }
    }

    internal fun buildWipeLeftFilterParts(
        idx: Int,
        outW: Int,
        outH: Int,
        renderFps: Int,
        clipDurSec: String,
        startSec: String,
        endSec: String,
        td: String,
        xExpr: String,
        yExpr: String,
        vLabel: String,
        currentVLabel: String,
        vOutLabel: String
    ): List<String> {
        val wmBg = "wmbg$idx"
        val wmFg = "wmfg$idx"
        val wMask = "wmask$idx"
        val vPlaced = "vpl$idx"
        val vCanvas = "vcan$idx"
        val vCanvasSrc = "vcans$idx"
        val vCanvasA = "vcana$idx"
        val vOrigAlpha = "voriga$idx"
        val wMaskMul = "wmul$idx"
        val vMasked = "vmask$idx"
        return listOf(
            "color=c=black:s=${outW}x${outH}:r=$renderFps:d=$clipDurSec,format=gray,setpts=PTS+$startSec/TB[$wmBg]",
            "color=c=white:s=${outW}x${outH}:r=$renderFps:d=$clipDurSec,format=gray,setpts=PTS+$startSec/TB[$wmFg]",
            "[$wmBg][$wmFg]overlay=x='-W+W*min(1,max(0,(t-$startSec)/$td))':y=0:eof_action=pass,format=gray[$wMask]",
            "color=c=black@0.0:s=${outW}x${outH}:r=$renderFps:d=$clipDurSec,format=yuva420p,setpts=PTS+$startSec/TB[$vPlaced]",
            "[$vPlaced][$vLabel]overlay=x='$xExpr':y='$yExpr':enable='between(t,$startSec,$endSec)':eof_action=pass,format=yuva420p[$vCanvas]",
            // Multiply wipe mask alpha with the clip's existing alpha so opacity, fades, and rotation transparency survive.
            "[$vCanvas]split=2[$vCanvasSrc][$vCanvasA]",
            "[$vCanvasA]alphaextract,format=gray[$vOrigAlpha]",
            "[$vOrigAlpha][$wMask]blend=all_mode=multiply:shortest=1,format=gray[$wMaskMul]",
            "[$vCanvasSrc][$wMaskMul]alphamerge[$vMasked]",
            "[$currentVLabel][$vMasked]overlay=0:0:enable='between(t,$startSec,$endSec)':eof_action=pass[$vOutLabel]"
        )
    }

    internal fun buildTimelineVideoFilterChain(
        clip: EditorClip,
        outW: Int,
        outH: Int,
        renderFps: Int,
        timelineStartSec: String,
        tailHoldSec: String? = null
    ): String {
        val steps = mutableListOf<String>()

        when (((clip.rotationDeg % 360) + 360) % 360) {
            90 -> steps += "transpose=1"
            180 -> steps += "hflip,vflip"
            270 -> steps += "transpose=2"
        }
        if (clip.flipH) steps += "hflip"
        if (clip.flipV) steps += "vflip"

        val speed = if (clip.isImage) 1f else clip.speed.coerceIn(0.25f, 4f)
        if (!clip.isImage && abs(speed - 1f) > 0.01f) {
            steps += "setpts=(PTS-STARTPTS)/${fmtFloat(speed)}"
        } else {
            steps += "setpts=PTS-STARTPTS"
        }

        if (clip.fillAspectFrame) {
            steps += "scale=$outW:$outH:force_original_aspect_ratio=increase"
            steps += "crop=trunc(iw/2)*2:trunc(ih/2)*2:(iw-trunc(iw/2)*2)/2:(ih-trunc(ih/2)*2)/2"
        } else {
            steps += "scale=$outW:$outH:force_original_aspect_ratio=decrease"
        }
        steps += "setsar=1"
        steps += "fps=$renderFps"

        val effSec = clip.effectiveDurationMs / 1000f
        val zoomTransExpr = if (clip.transitionInType == EditorTransitionType.ZOOM && clip.transitionInDurationMs >= 100L) {
            val td = fmtFloat((clip.transitionInDurationMs / 1000f).coerceAtMost(effSec / 2f).coerceAtLeast(0.1f))
            "(1.35-0.35*min(1,t/$td))"
        } else null

        val scaleKfs = clip.keyframes[AnimatableProperty.SCALE].orEmpty()
        val userScale = clip.scale.coerceIn(0.20f, 4.0f)
        val endScale = (clip.endScale ?: userScale).coerceIn(0.20f, 4.0f)
        val baseScaleExpr = when {
            scaleKfs.isNotEmpty() -> KeyframeFfmpegCompiler.compileExpression(
                keyframes = scaleKfs,
                defaultValue = userScale,
                timeVar = "t",
                timeShiftSec = 0.0,
                clampMin = 0.20f,
                clampMax = 4.0f
            )
            abs(endScale - userScale) > 0.005f -> {
                val s0 = fmtFloat(userScale)
                val s1 = fmtFloat(endScale)
                val durSec = fmtFloat((clip.effectiveDurationMs / 1000f).coerceAtLeast(0.25f))
                "($s0+($s1-$s0)*min(1,t/$durSec))"
            }
            else -> null
        }
        if (baseScaleExpr != null || zoomTransExpr != null) {
            val combined = when {
                baseScaleExpr != null && zoomTransExpr != null -> "($baseScaleExpr)*$zoomTransExpr"
                baseScaleExpr != null -> baseScaleExpr
                else -> "${fmtFloat(userScale)}*$zoomTransExpr"
            }
            steps += "scale=w='max(16,trunc(iw*($combined)/2)*2)':h='max(16,trunc(ih*($combined)/2)*2)':eval=frame"
        } else if (abs(userScale - 1f) > 0.01f) {
            val sf = fmtFloat(userScale)
            steps += "scale='max(16,trunc(iw*$sf/2)*2)':'max(16,trunc(ih*$sf/2)*2)'"
        }

        val g = clip.colorGrade
        val brightKfs = clip.keyframes[AnimatableProperty.COLOR_BRIGHTNESS].orEmpty()
        val contrastKfs = clip.keyframes[AnimatableProperty.COLOR_CONTRAST].orEmpty()
        val satKfs = clip.keyframes[AnimatableProperty.COLOR_SATURATION].orEmpty()

        if (!g.isNeutral || brightKfs.isNotEmpty() || contrastKfs.isNotEmpty() || satKfs.isNotEmpty()) {
            // Match preview ColorMatrix math in KrypticEditorViewport.buildAndroidColorMatrix
            val bands = g.normalizedBands()
            val nonNeutralCount = bands.count { !it.isNeutral }.coerceAtLeast(1)
            val avgBandHue = bands.sumOf { it.hue.toDouble() }.toFloat() / nonNeutralCount
            val avgHslSat = bands.sumOf { it.saturation.toDouble() }.toFloat() / nonNeutralCount
            val avgHslLum = bands.sumOf { it.luminance.toDouble() }.toFloat() / nonNeutralCount
            val avgHueDeg = (avgBandHue * 25f).coerceIn(-25f, 25f)

            val staticBrightness = (
                (if (brightKfs.isEmpty()) g.brightness else 0f) +
                    g.highlights * 0.12f + g.shadows * 0.16f +
                    avgHslLum * 0.18f
                ).coerceIn(-0.5f, 0.5f)
            val staticContrast = if (contrastKfs.isEmpty()) {
                (g.contrast.coerceIn(0.5f, 1.8f) + (g.highlights - g.shadows) * 0.12f).coerceIn(0.5f, 1.9f)
            } else 1f
            val hslSatOffset = avgHslSat * 0.45f
            val netSaturation = (g.saturation + hslSatOffset).coerceIn(0f, 2.0f)

            if (abs(staticBrightness) > 0.005f || abs(staticContrast - 1f) > 0.005f) {
                val curvePoints = listOf(0.0, 0.25, 0.5, 0.75, 1.0).joinToString(" ") { x ->
                    val y = ((x - 0.5) * staticContrast + 0.5 + staticBrightness).coerceIn(0.0, 1.0)
                    String.format(Locale.US, "%.2f/%.3f", x, y)
                }
                steps += "curves=m='$curvePoints'"
            }
            if (contrastKfs.isNotEmpty()) {
                val contrastExpr = KeyframeFfmpegCompiler.compileExpression(
                    keyframes = contrastKfs,
                    defaultValue = g.contrast,
                    timeVar = "T",
                    timeShiftSec = 0.0,
                    clampMin = 0.5f,
                    clampMax = 1.8f
                )
                steps += "geq=lum='clip((lum(X,Y)-128)*($contrastExpr)+128,16,235)':cb='cb(X,Y)':cr='cr(X,Y)'"
            }
            if (brightKfs.isNotEmpty() || satKfs.isNotEmpty() || abs(netSaturation - 1f) > 0.005f || abs(avgHueDeg) > 0.5f) {
                val hueParts = mutableListOf<String>()
                if (abs(avgHueDeg) > 0.5f) {
                    hueParts += "h=${fmtFloat(avgHueDeg)}"
                }
                if (satKfs.isNotEmpty()) {
                    val satExpr = KeyframeFfmpegCompiler.compileExpression(
                        keyframes = satKfs,
                        defaultValue = g.saturation,
                        timeVar = "t",
                        timeShiftSec = 0.0,
                        clampMin = 0f,
                        clampMax = 2f
                    )
                    hueParts += "s='clip(($satExpr)+(${fmtFloat(hslSatOffset)}),0,2.0)'"
                } else if (abs(netSaturation - 1f) > 0.005f) {
                    hueParts += "s=${fmtFloat(netSaturation)}"
                }
                if (brightKfs.isNotEmpty()) {
                    val bExpr = KeyframeFfmpegCompiler.compileExpression(
                        keyframes = brightKfs,
                        defaultValue = g.brightness,
                        timeVar = "t",
                        timeShiftSec = 0.0,
                        clampMin = -0.5f,
                        clampMax = 0.5f
                    )
                    hueParts += "b='($bExpr)*2.0'"
                }
                if (hueParts.isNotEmpty()) {
                    steps += "hue=${hueParts.joinToString(":")}"
                }
            }
            if (abs(g.warmth) > 0.01f || abs(g.tint) > 0.01f) {
                val w = g.warmth.coerceIn(-1f, 1f)
                val t = g.tint.coerceIn(-1f, 1f)
                val rs = fmtFloat((w * 0.18f + t * 0.08f).coerceIn(-0.45f, 0.45f))
                val gs = fmtFloat((-t * 0.16f).coerceIn(-0.45f, 0.45f))
                val bs = fmtFloat((-w * 0.18f + t * 0.08f).coerceIn(-0.45f, 0.45f))
                // Apply warmth/tint evenly across shadows, midtones, and highlights to match preview RGB offset matrix.
                steps += "colorbalance=rs=$rs:gs=$gs:bs=$bs:rm=$rs:gm=$gs:bm=$bs:rh=$rs:gh=$gs:bh=$bs"
            }
            if (g.sharpen > 0.01f) {
                val amt = fmtFloat((g.sharpen * 1.4f).coerceIn(0.1f, 1.5f))
                steps += "unsharp=5:5:$amt"
            }
            if (g.vignette > 0.01f) {
                val angle = fmtFloat((0.20f + g.vignette * 0.72f).coerceIn(0.2f, 1.0f))
                steps += "vignette=angle=$angle"
            }
        }

        // Convert to alpha-capable stream so fades, free rotation, and track opacity composite cleanly over canvas/lower tracks
        steps += "format=yuva420p"

        val rotKfs = clip.keyframes[AnimatableProperty.ROTATION].orEmpty()
        val freeDeg = clip.freeRotationDeg.coerceIn(-180f, 180f)
        if (rotKfs.isNotEmpty()) {
            val rotExpr = KeyframeFfmpegCompiler.compileExpression(
                keyframes = rotKfs,
                defaultValue = clip.freeRotationDeg,
                timeVar = "t",
                timeShiftSec = 0.0,
                clampMin = -180f,
                clampMax = 180f
            )
            steps += "rotate=a='($rotExpr)*PI/180':ow=iw:oh=ih:fillcolor=black@0.0"
        } else if (abs(freeDeg) > 0.1f) {
            val radStr = String.format(Locale.US, "%.5f", freeDeg * Math.PI / 180.0)
            steps += "rotate=$radStr:ow='rotw($radStr)':oh='roth($radStr)':fillcolor=black@0.0"
        }

        val opKfs = clip.keyframes[AnimatableProperty.OPACITY].orEmpty()
        if (opKfs.isNotEmpty()) {
            val opExpr = KeyframeFfmpegCompiler.compileExpression(
                keyframes = opKfs,
                defaultValue = clip.opacity,
                timeVar = "T",
                timeShiftSec = 0.0,
                clampMin = 0f,
                clampMax = 1f
            )
            steps += "geq=lum='lum(X,Y)':cb='cb(X,Y)':cr='cr(X,Y)':a='alpha(X,Y)*($opExpr)'"
        } else {
            val opacity = clip.opacity.coerceIn(0f, 1f)
            if (opacity < 0.99f) {
                steps += "colorchannelmixer=aa=${fmtFloat(opacity)}"
            }
        }

        if (clip.fadeInMs > 50L) {
            val d = fmtFloat((clip.fadeInMs / 1000f).coerceAtMost(effSec / 2f))
            steps += "fade=t=in:st=0:d=$d:alpha=1"
        }
        if (clip.transitionInType != EditorTransitionType.NONE && clip.transitionInDurationMs >= 100L) {
            val td = fmtFloat((clip.transitionInDurationMs / 1000f).coerceAtMost(effSec / 2f).coerceAtLeast(0.1f))
            when (clip.transitionInType) {
                EditorTransitionType.DIP_BLACK -> steps += "fade=t=in:st=0:d=$td:color=black:alpha=0"
                EditorTransitionType.DIP_WHITE -> steps += "fade=t=in:st=0:d=$td:color=white:alpha=0"
                EditorTransitionType.CROSSFADE -> steps += "fade=t=in:st=0:d=$td:alpha=1"
                // ZOOM scale factor is folded into the clip's main scale stage above so pan overhang survives and iw < outW never crashes.
                EditorTransitionType.ZOOM -> steps += "fade=t=in:st=0:d=$td:alpha=1"
                // SLIDE_LEFT, SLIDE_RIGHT, and WIPE_LEFT are animated cleanly at overlay/mask time
                EditorTransitionType.SLIDE_LEFT,
                EditorTransitionType.SLIDE_RIGHT,
                EditorTransitionType.WIPE_LEFT,
                EditorTransitionType.NONE -> Unit
            }
        }
        if (tailHoldSec != null) {
            steps += "tpad=stop_mode=clone:stop_duration=$tailHoldSec"
        }
        if (clip.fadeOutMs > 50L) {
            val dVal = (clip.fadeOutMs / 1000f).coerceAtMost(effSec / 2f)
            val tailSecFloat = tailHoldSec?.toFloatOrNull() ?: 0f
            val stVal = (effSec + tailSecFloat - dVal).coerceAtLeast(0f)
            steps += "fade=t=out:st=${fmtFloat(stVal)}:d=${fmtFloat(dVal)}:alpha=1"
        }

        steps += "settb=AVTB"
        // Shift clip's PTS to its exact timeline start timestamp so overlay matches timeline clock
        if ((clip.timelineStartMs) > 0L) {
            steps += "setpts=PTS+$timelineStartSec/TB"
        }
        return steps.joinToString(",")
    }

    internal fun buildTimelineClipAudioChain(inputIndex: Int, clip: EditorClip): String {
        val trimDurSec = fmtSec(clip.trimmedSourceMs)
        val steps = mutableListOf<String>()
        steps += "atrim=0:$trimDurSec"
        steps += "asetpts=PTS-STARTPTS"
        steps += buildAtempoStages(clip.speed.coerceIn(0.25f, 4f))
        val volKfs = clip.keyframes[AnimatableProperty.AUDIO_VOLUME].orEmpty()
        if (volKfs.isNotEmpty()) {
            val volExpr = KeyframeFfmpegCompiler.compileExpression(
                keyframes = volKfs,
                defaultValue = clip.volume,
                timeVar = "t",
                timeShiftSec = 0.0,
                clampMin = 0f,
                clampMax = 2f
            )
            steps += "volume='$volExpr':eval=frame"
        } else if (abs(clip.volume - 1f) > 0.01f) {
            steps += "volume=${fmtFloat(clip.volume.coerceIn(0f, 2f))}"
        }
        val effSecFloat = clip.effectiveDurationMs / 1000f
        if (clip.fadeInMs > 50L) {
            val d = fmtFloat((clip.fadeInMs / 1000f).coerceAtMost(effSecFloat / 2f))
            steps += "afade=t=in:st=0:d=$d"
        }
        if (clip.fadeOutMs > 50L) {
            val dVal = (clip.fadeOutMs / 1000f).coerceAtMost(effSecFloat / 2f)
            val stVal = (effSecFloat - dVal).coerceAtLeast(0f)
            steps += "afade=t=out:st=${fmtFloat(stVal)}:d=${fmtFloat(dVal)}"
        }
        steps += "aformat=sample_fmts=fltp:sample_rates=48000:channel_layouts=stereo"
        if (clip.timelineStartMs > 0L) {
            val delayMs = clip.timelineStartMs
            steps += "adelay=$delayMs|$delayMs"
        }
        return "[$inputIndex:a]${steps.joinToString(",")}"
    }

    internal fun buildExtraAudioTrackChain(inputIndex: Int, track: EditorAudioTrack): String {
        val trimDurSec = fmtSec(track.trimmedSourceMs)
        val steps = mutableListOf(
            "atrim=0:$trimDurSec",
            "asetpts=PTS-STARTPTS"
        )
        if (abs(track.speed - 1f) > 0.01f) {
            steps += buildAtempoStages(track.speed.coerceIn(0.25f, 4f))
        }
        val volKfs = track.keyframes[AnimatableProperty.AUDIO_VOLUME].orEmpty()
        if (volKfs.isNotEmpty()) {
            val volExpr = KeyframeFfmpegCompiler.compileExpression(
                keyframes = volKfs,
                defaultValue = track.volume,
                timeVar = "t",
                timeShiftSec = 0.0,
                clampMin = 0f,
                clampMax = 2f
            )
            steps += "volume='$volExpr':eval=frame"
        } else if (abs(track.volume - 1f) > 0.01f) {
            steps += "volume=${fmtFloat(track.volume.coerceIn(0f, 2f))}"
        }
        val effSecFloat = track.trimmedDurationMs / 1000f
        if (track.fadeInMs > 50L) {
            val d = fmtFloat((track.fadeInMs / 1000f).coerceAtMost(effSecFloat / 2f))
            steps += "afade=t=in:st=0:d=$d"
        }
        if (track.fadeOutMs > 50L) {
            val dVal = (track.fadeOutMs / 1000f).coerceAtMost(effSecFloat / 2f)
            val stVal = (effSecFloat - dVal).coerceAtLeast(0f)
            steps += "afade=t=out:st=${fmtFloat(stVal)}:d=${fmtFloat(dVal)}"
        }
        steps += "aformat=sample_fmts=fltp:sample_rates=48000:channel_layouts=stereo"
        if (track.startOffsetMs > 0L) {
            val delayMs = track.startOffsetMs.coerceAtLeast(0L)
            steps += "adelay=$delayMs|$delayMs"
        }
        return "[$inputIndex:a]${steps.joinToString(",")}"
    }

    private fun buildAtempoStages(speed: Float): String {
        var remaining = speed
        val stages = mutableListOf<String>()
        while (remaining > 2.0f) {
            stages += "atempo=2.0"
            remaining /= 2.0f
        }
        while (remaining < 0.5f) {
            stages += "atempo=0.5"
            remaining /= 0.5f
        }
        stages += "atempo=${fmtFloat(remaining.coerceIn(0.5f, 2.0f))}"
        return stages.joinToString(",")
    }

    internal fun buildAudioMixFilterGraph(
        foregroundRefs: List<String>,
        duckedRefs: List<String>,
        totalDurSec: String
    ): Pair<List<String>, String> {
        if (foregroundRefs.isEmpty() && duckedRefs.isEmpty()) {
            return emptyList<String>() to "abase"
        }
        val parts = mutableListOf<String>()
        if (duckedRefs.isEmpty()) {
            val inputs = listOf("[abase]") + foregroundRefs
            parts += "${inputs.joinToString("")}amix=inputs=${inputs.size}:duration=first:dropout_transition=0:normalize=0,atrim=0:$totalDurSec,asetpts=PTS-STARTPTS[aout]"
            return parts to "aout"
        }
        if (foregroundRefs.isEmpty()) {
            val inputs = listOf("[abase]") + duckedRefs
            parts += "${inputs.joinToString("")}amix=inputs=${inputs.size}:duration=first:dropout_transition=0:normalize=0,atrim=0:$totalDurSec,asetpts=PTS-STARTPTS[aout]"
            return parts to "aout"
        }
        val fgInputs = listOf("[abase]") + foregroundRefs
        parts += "${fgInputs.joinToString("")}amix=inputs=${fgInputs.size}:duration=first:dropout_transition=0:normalize=0,atrim=0:$totalDurSec,asetpts=PTS-STARTPTS[afg]"
        val bgInputStage = if (duckedRefs.size == 1) {
            "${duckedRefs[0]}apad,atrim=0:$totalDurSec,asetpts=PTS-STARTPTS[abg_in]"
        } else {
            "${duckedRefs.joinToString("")}amix=inputs=${duckedRefs.size}:duration=longest:dropout_transition=0:normalize=0,apad,atrim=0:$totalDurSec,asetpts=PTS-STARTPTS[abg_in]"
        }
        parts += bgInputStage
        parts += "[afg]asplit=2[afg_mix][afg_sc]"
        parts += "[abg_in][afg_sc]sidechaincompress=threshold=0.03:ratio=6:attack=25:release=350[abg_duck]"
        parts += "[afg_mix][abg_duck]amix=inputs=2:duration=first:dropout_transition=0:normalize=0,atrim=0:$totalDurSec,asetpts=PTS-STARTPTS[aout]"
        return parts to "aout"
    }

    internal data class TextOverlayFilterSpec(
        val preFilterSteps: List<String>,
        val overlayXExpr: String,
        val overlayYExpr: String,
        val startSec: String,
        val endSec: String
    )

    internal fun buildTextOverlayFilterSpec(
        overlay: EditorTextOverlay,
        totalDurationMs: Long
    ): TextOverlayFilterSpec {
        val clampedStart = overlay.startMs.coerceIn(0L, (totalDurationMs - 100L).coerceAtLeast(0L))
        val clampedEnd = overlay.endMs.coerceIn(clampedStart + 100L, totalDurationMs)
        val startSec = fmtSec(clampedStart)
        val endSec = fmtSec(clampedEnd)
        val durSec = ((clampedEnd - clampedStart).coerceAtLeast(100L)) / 1000.0

        val opKfs = overlay.keyframes[AnimatableProperty.OPACITY].orEmpty()
        val scaleKfs = overlay.keyframes[AnimatableProperty.SCALE].orEmpty()
        val rotKfs = overlay.keyframes[AnimatableProperty.ROTATION].orEmpty()
        val posXKfs = overlay.keyframes[AnimatableProperty.POSITION_X].orEmpty()
        val posYKfs = overlay.keyframes[AnimatableProperty.POSITION_Y].orEmpty()

        val animScaleExpr = when (overlay.animationStyle) {
            TextAnimationStyle.POP -> "if(lt(t,0.126),0.78+(t/0.126)*0.28,if(lt(t,0.18),1.06-((t-0.126)/0.054)*0.06,1))"
            TextAnimationStyle.ZOOM_OUT -> "if(lt(t,0.22),1.28-0.28*(1-pow(1-t/0.22,2)),1)"
            else -> null
        }
        val animAlphaExpr = when (overlay.animationStyle) {
            TextAnimationStyle.FADE,
            TextAnimationStyle.SLIDE_UP,
            TextAnimationStyle.SLIDE_DOWN -> "min(1,max(0,T/0.20))"
            TextAnimationStyle.POP -> "min(1,max(0,T/0.10))"
            TextAnimationStyle.ZOOM_OUT -> "min(1,max(0,T/0.14))"
            TextAnimationStyle.NONE -> null
        }
        val animSlideYExpr = when (overlay.animationStyle) {
            TextAnimationStyle.SLIDE_UP -> "+H*0.045*pow(max(0,1-(t-$startSec)/0.20),2)"
            TextAnimationStyle.SLIDE_DOWN -> "-H*0.045*pow(max(0,1-(t-$startSec)/0.20),2)"
            else -> ""
        }

        val ovSteps = mutableListOf<String>()
        val hasAnimatedOv = opKfs.isNotEmpty() || scaleKfs.isNotEmpty() || rotKfs.isNotEmpty() ||
            overlay.animationStyle != TextAnimationStyle.NONE
        if (hasAnimatedOv) {
            ovSteps += "format=rgba"
            ovSteps += "setpts=PTS-STARTPTS"
            if (scaleKfs.isNotEmpty() || animScaleExpr != null) {
                val baseScaleExpr = if (scaleKfs.isNotEmpty()) {
                    KeyframeFfmpegCompiler.compileExpression(
                        keyframes = scaleKfs.map { it.copy(timeOffsetSec = it.timeOffsetSec.coerceIn(0.0, durSec)) },
                        defaultValue = overlay.scale.coerceIn(0.4f, 3.0f),
                        timeVar = "t",
                        timeShiftSec = 0.0,
                        clampMin = 0.4f,
                        clampMax = 3.0f
                    )
                } else {
                    fmtFloat(overlay.scale.coerceIn(0.4f, 3.0f))
                }
                val sExpr = if (animScaleExpr != null) "($baseScaleExpr)*($animScaleExpr)" else baseScaleExpr
                ovSteps += "scale=w='max(16,trunc(iw*($sExpr)/2)*2)':h='max(16,trunc(ih*($sExpr)/2)*2)':eval=frame"
            }
            if (rotKfs.isNotEmpty()) {
                val rExpr = KeyframeFfmpegCompiler.compileExpression(
                    keyframes = rotKfs.map { it.copy(timeOffsetSec = it.timeOffsetSec.coerceIn(0.0, durSec)) },
                    defaultValue = overlay.rotationDeg.coerceIn(-180f, 180f),
                    timeVar = "t",
                    timeShiftSec = 0.0,
                    clampMin = -180f,
                    clampMax = 180f
                )
                ovSteps += "rotate=a='($rExpr)*PI/180':ow=iw:oh=ih:fillcolor=black@0.0"
            }
            if (opKfs.isNotEmpty() || animAlphaExpr != null) {
                val baseOpExpr = if (opKfs.isNotEmpty()) {
                    KeyframeFfmpegCompiler.compileExpression(
                        keyframes = opKfs.map { it.copy(timeOffsetSec = it.timeOffsetSec.coerceIn(0.0, durSec)) },
                        defaultValue = overlay.opacity.coerceIn(0f, 1f),
                        timeVar = "T",
                        timeShiftSec = 0.0,
                        clampMin = 0.0f,
                        clampMax = 1.0f
                    )
                } else {
                    fmtFloat(overlay.opacity.coerceIn(0f, 1f))
                }
                val rawExpr = if (animAlphaExpr != null) "($baseOpExpr)*($animAlphaExpr)" else baseOpExpr
                ovSteps += "geq=r='r(X,Y)':g='g(X,Y)':b='b(X,Y)':a='alpha(X,Y)*($rawExpr)'"
            } else if (overlay.opacity < 0.995f) {
                ovSteps += "colorchannelmixer=aa=${fmtFloat(overlay.opacity.coerceIn(0f, 1f))}"
            }
            if (clampedStart > 0L) {
                ovSteps += "setpts=PTS+$startSec/TB"
            }
        } else if (overlay.opacity < 0.995f) {
            ovSteps += "format=rgba"
            ovSteps += "colorchannelmixer=aa=${fmtFloat(overlay.opacity.coerceIn(0f, 1f))}"
        }

        val hasScaleAnim = animScaleExpr != null
        val isCenteredForPivot = scaleKfs.isNotEmpty() || rotKfs.isNotEmpty() || hasScaleAnim
        val xExpr = if (posXKfs.isNotEmpty()) {
            val shifted = posXKfs.map { kf ->
                kf.copy(timeOffsetSec = kf.timeOffsetSec.coerceIn(0.0, durSec))
            }
            val kfExpr = KeyframeFfmpegCompiler.compileExpression(
                keyframes = shifted,
                defaultValue = overlay.normalizedX.coerceIn(0.08f, 0.92f),
                timeVar = "t",
                timeShiftSec = clampedStart / 1000.0,
                clampMin = 0.08f,
                clampMax = 0.92f
            )
            val baseX = fmtFloat(if (isCenteredForPivot) 0.5f else overlay.normalizedX.coerceIn(0.08f, 0.92f))
            if (isCenteredForPivot) "(W-w)/2+(($kfExpr)-($baseX))*W" else "(($kfExpr)-($baseX))*W"
        } else if (isCenteredForPivot) {
            val dx = fmtFloat(overlay.normalizedX.coerceIn(0.08f, 0.92f) - 0.5f)
            "(W-w)/2+($dx)*W"
        } else {
            "0"
        }
        val baseYExpr = if (posYKfs.isNotEmpty()) {
            val shifted = posYKfs.map { kf ->
                kf.copy(timeOffsetSec = kf.timeOffsetSec.coerceIn(0.0, durSec))
            }
            val kfExpr = KeyframeFfmpegCompiler.compileExpression(
                keyframes = shifted,
                defaultValue = overlay.normalizedY.coerceIn(0.08f, 0.92f),
                timeVar = "t",
                timeShiftSec = clampedStart / 1000.0,
                clampMin = 0.08f,
                clampMax = 0.92f
            )
            val baseY = fmtFloat(if (isCenteredForPivot) 0.5f else overlay.normalizedY.coerceIn(0.08f, 0.92f))
            if (isCenteredForPivot) "(H-h)/2+(($kfExpr)-($baseY))*H" else "(($kfExpr)-($baseY))*H"
        } else if (isCenteredForPivot) {
            val dy = fmtFloat(overlay.normalizedY.coerceIn(0.08f, 0.92f) - 0.5f)
            "(H-h)/2+($dy)*H"
        } else {
            "0"
        }
        val yExpr = if (animSlideYExpr.isNotEmpty()) {
            if (baseYExpr == "0") animSlideYExpr.removePrefix("+") else "($baseYExpr)$animSlideYExpr"
        } else {
            baseYExpr
        }
        return TextOverlayFilterSpec(
            preFilterSteps = ovSteps,
            overlayXExpr = xExpr,
            overlayYExpr = yExpr,
            startSec = startSec,
            endSec = endSec
        )
    }

    private fun fmtSec(ms: Long): String =
        String.format(Locale.US, "%.3f", ms.coerceAtLeast(0L) / 1000.0)

    private fun fmtFloat(value: Float): String =
        String.format(Locale.US, "%.3f", value)
}

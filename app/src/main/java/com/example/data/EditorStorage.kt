package com.example.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.os.Build
import com.example.model.AnimatableProperty
import com.example.model.AspectRatioPreset
import com.example.model.EasingType
import com.example.model.EditorAudioTrack
import com.example.model.EditorClip
import com.example.model.EditorColorGrade
import com.example.model.EditorDraftSummary
import com.example.model.EditorProject
import com.example.model.EditorTextOverlay
import com.example.model.EditorTrack
import com.example.model.EditorTrackType
import com.example.model.EditorTransitionType
import com.example.model.AssetStatus
import com.example.model.HslBandShift
import com.example.model.Keyframe
import com.example.model.MediaAsset
import com.example.model.MediaAssetType
import com.example.model.TextAnimationStyle
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow

object EditorStorage {

    private const val DRAFTS_DIR = "editor_drafts"

    private fun draftsDir(context: Context): File =
        File(context.filesDir, DRAFTS_DIR).apply { mkdirs() }

    suspend fun saveDraft(context: Context, project: EditorProject): Unit =
        withContext(Dispatchers.IO) {
            val updated = project.copy(updatedAtMs = System.currentTimeMillis())
            val json = encodeProject(updated)
            val dir = draftsDir(context)
            val file = File(dir, "${updated.id}.json")
            val tmpFile = File(dir, "${updated.id}.json.tmp")
            tmpFile.writeText(json.toString())
            if (!tmpFile.renameTo(file)) {
                tmpFile.copyTo(file, overwrite = true)
                runCatching { tmpFile.delete() }
            }
        }

    suspend fun loadDraftSummaries(context: Context): List<EditorDraftSummary> =
        withContext(Dispatchers.IO) {
            val files = draftsDir(context).listFiles { f -> f.extension == "json" }.orEmpty()
            files.mapNotNull { file ->
                runCatching {
                    val project = decodeProject(JSONObject(file.readText()))
                    EditorDraftSummary(
                        id = project.id,
                        title = project.title,
                        updatedAtMs = project.updatedAtMs,
                        clipCount = project.clips.size,
                        totalDurationMs = project.totalDurationMs,
                        aspectRatioLabel = project.aspectRatio.label,
                        firstClipPath = project.clips.firstOrNull()?.cachePath
                    )
                }.getOrNull()
            }.sortedByDescending { it.updatedAtMs }
        }

    suspend fun loadDraft(context: Context, draftId: String): EditorProject? =
        withContext(Dispatchers.IO) {
            val file = File(draftsDir(context), "$draftId.json")
            if (!file.exists()) return@withContext null
            runCatching {
                decodeProject(JSONObject(file.readText()))
            }.getOrNull()
        }

    suspend fun deleteDraft(
        context: Context,
        draftId: String,
        activeProject: EditorProject? = null
    ): Unit = withContext(Dispatchers.IO) {
        val targetFile = File(draftsDir(context), "$draftId.json")
        val targetPaths = runCatching {
            if (targetFile.exists()) {
                collectProjectMediaPaths(decodeProject(JSONObject(targetFile.readText())))
            } else emptySet()
        }.getOrDefault(emptySet())

        runCatching { targetFile.delete() }

        if (targetPaths.isNotEmpty()) {
            val stillReferenced = collectAllReferencedMediaPaths(context, activeProject)
            val editorClipsCache = File(context.cacheDir, "editor_clips").absolutePath
            val legacyKrypticCache = File(context.cacheDir, "kryptic").absolutePath
            val audioCache = File(context.cacheDir, "editor_audio").absolutePath
            val reversedCache = File(context.cacheDir, "editor_reversed").absolutePath
            val proxyCache = File(context.cacheDir, "preview_proxies").absolutePath
            targetPaths.filter { path ->
                path !in stillReferenced &&
                    (path.startsWith(editorClipsCache) ||
                        path.startsWith(legacyKrypticCache) ||
                        path.startsWith(audioCache) ||
                        path.startsWith(reversedCache) ||
                        path.startsWith(proxyCache))
            }.forEach { orphanPath ->
                runCatching { File(orphanPath).delete() }
            }
        }
    }

    suspend fun cleanupOrphanEditorCache(
        context: Context,
        activeProject: EditorProject? = null
    ): Unit = withContext(Dispatchers.IO) {
        val referenced = collectAllReferencedMediaPaths(context, activeProject)
        listOf("editor_clips", "editor_audio", "editor_reversed", "preview_proxies").forEach { subDir ->
            val dir = File(context.cacheDir, subDir)
            if (dir.exists()) {
                dir.listFiles()?.forEach { f ->
                    if (f.isFile && f.absolutePath !in referenced) {
                        runCatching { f.delete() }
                    }
                }
            }
        }
        val staleCutoffMs = System.currentTimeMillis() - 7L * 24L * 60L * 60L * 1000L
        listOf("editor_thumbs", "editor_waveforms").forEach { subDir ->
            val dir = File(context.cacheDir, subDir)
            if (dir.exists()) {
                dir.listFiles()?.forEach { entry ->
                    if (entry.lastModified() < staleCutoffMs) {
                        runCatching { entry.deleteRecursively() }
                    }
                }
            }
        }
    }

    private fun sha256Short(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return buildString(24) {
            for (i in 0 until 12) {
                append(((digest[i].toInt() and 0xFF) or 0x100).toString(16).substring(1))
            }
        }
    }

    private fun collectProjectMediaPaths(project: EditorProject): Set<String> =
        (project.clips.flatMap { listOfNotNull(it.cachePath, it.reversedCachePath) } +
            project.audioTracks.flatMap { listOfNotNull(it.cachePath, it.reversedCachePath) } +
            project.mediaAssets.flatMap { listOfNotNull(it.cachePath.ifBlank { null }, it.thumbnailPath) }).toSet()

    private fun collectAllReferencedMediaPaths(
        context: Context,
        activeProject: EditorProject?
    ): Set<String> {
        val paths = mutableSetOf<String>()
        if (activeProject != null) {
            paths += collectProjectMediaPaths(activeProject)
        }
        draftsDir(context).listFiles { f -> f.extension == "json" }.orEmpty().forEach { file ->
            runCatching {
                val p = decodeProject(JSONObject(file.readText()))
                paths += collectProjectMediaPaths(p)
            }
        }
        return paths
    }

    suspend fun extractDraftThumbnail(mediaPath: String?): Bitmap? = withContext(Dispatchers.IO) {
        if (mediaPath.isNullOrBlank()) return@withContext null
        val file = File(mediaPath)
        if (!file.exists()) return@withContext null
        val ext = file.extension.lowercase()
        if (ext in setOf("jpg", "jpeg", "png", "webp", "bmp", "heic", "heif")) {
            return@withContext decodeScaledBitmap(file.absolutePath, 240, 240)
        }
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(mediaPath)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 240, 240)
            } else {
                retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    suspend fun extractImageThumb(imagePath: String): List<Bitmap> = withContext(Dispatchers.IO) {
        val bmp = decodeScaledBitmap(imagePath, 160, 160) ?: return@withContext emptyList()
        listOf(bmp)
    }

    private fun decodeScaledBitmap(path: String, reqW: Int, reqH: Int): Bitmap? {
        return runCatching {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, opts)
            var sample = 1
            while ((opts.outWidth / sample) > reqW * 2 && (opts.outHeight / sample) > reqH * 2) {
                sample *= 2
            }
            BitmapFactory.decodeFile(
                path,
                BitmapFactory.Options().apply { inSampleSize = sample.coerceAtLeast(1) }
            )
        }.getOrNull()
    }

    /**
     * Extracts cached keyframe-fast timeline thumbnails scaled proportionally to clip duration.
     * Reuses lightweight disk-cached JPEG frames keyed by file signature + count for fast previews.
     */
    suspend fun extractFilmstrip(
        context: Context? = null,
        videoPath: String,
        durationMs: Long,
        requestedCount: Int? = null
    ): List<Bitmap> = withContext(Dispatchers.IO) {
        val file = File(videoPath)
        if (!file.exists() || durationMs <= 0L) return@withContext emptyList()
        val safeCount = (requestedCount ?: (durationMs / 1100L).toInt()).coerceIn(6, 28)

        val thumbDir = context?.let { ctx ->
            val sig = sha256Short("${file.absolutePath}_${file.length()}_${file.lastModified()}_$safeCount")
            File(ctx.cacheDir, "editor_thumbs/$sig")
        }
        if (thumbDir != null && thumbDir.exists()) {
            val cachedFiles = thumbDir.listFiles { f -> f.extension == "jpg" }
                ?.sortedBy { it.nameWithoutExtension.removePrefix("f_").toIntOrNull() ?: 0 }
                .orEmpty()
            if (cachedFiles.size == safeCount) {
                val decoded = cachedFiles.mapNotNull { runCatching { BitmapFactory.decodeFile(it.absolutePath) }.getOrNull() }
                if (decoded.size == safeCount) return@withContext decoded
            }
        }

        val retriever = MediaMetadataRetriever()
        val frames = mutableListOf<Bitmap>()
        try {
            retriever.setDataSource(videoPath)
            thumbDir?.mkdirs()
            for (i in 0 until safeCount) {
                val fraction = if (safeCount == 1) 0f else i.toFloat() / safeCount.toFloat()
                val timeUs = (durationMs * 1000L * fraction).toLong().coerceAtLeast(0L)
                val bmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    retriever.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 112, 112)
                } else {
                    retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }
                if (bmp != null) {
                    frames += bmp
                    if (thumbDir != null) {
                        runCatching {
                            File(thumbDir, "f_$i.jpg").outputStream().use { out ->
                                bmp.compress(Bitmap.CompressFormat.JPEG, 78, out)
                            }
                        }
                    }
                }
            }
        } catch (_: Throwable) {
            // Leave partial or empty frames gracefully
        } finally {
            runCatching { retriever.release() }
        }
        frames
    }

    /**
     * Samples continuous PCM amplitude peaks sequentially using MediaExtractor + MediaCodec
     * (avoiding sync-keyframe seeking gaps) with silent floor & perceptual curve, cached on disk.
     */
    fun recommendedWaveformBuckets(durationMs: Long): Int {
        // ~66 buckets per second (~15ms resolution) so micro-beats, breaths, and transients read clearly at 0.5s zoom
        val target = ((durationMs.coerceAtLeast(1_000L) / 15L)).toInt()
        return target.coerceIn(400, 12_000)
    }

    suspend fun extractWaveformPeaks(
        context: Context? = null,
        filePath: String,
        bucketCount: Int = 0,
        fallbackDurationMs: Long = 0L
    ): List<Float> = withContext(Dispatchers.IO) {
        val file = File(filePath)
        if (!file.exists()) return@withContext emptyList()

        val resolvedBuckets = if (bucketCount > 0) {
            bucketCount.coerceIn(64, 12_000)
        } else {
            recommendedWaveformBuckets(fallbackDurationMs)
        }

        val waveCacheFile = context?.let { ctx ->
            val dir = File(ctx.cacheDir, "editor_waveforms").apply { mkdirs() }
            val sig = sha256Short("${file.absolutePath}_${file.length()}_${file.lastModified()}_v4_$resolvedBuckets")
            File(dir, "$sig.wave")
        }
        if (waveCacheFile != null && waveCacheFile.exists()) {
            val cached = runCatching {
                waveCacheFile.readText().split(',').mapNotNull { it.toFloatOrNull() }
            }.getOrNull()
            if (cached != null && cached.size == resolvedBuckets) return@withContext cached
        }

        val combined = extractWaveformViaMediaCodec(filePath, resolvedBuckets, fallbackDurationMs)
            ?: (if (context != null) extractWaveformViaFfmpeg(context, filePath, resolvedBuckets) else null)
            ?: return@withContext emptyList()

        val nonZeroSorted = combined.filter { it > 0.002f }.sorted()
        val refPeak = if (nonZeroSorted.isNotEmpty()) {
            val p98Idx = ((nonZeroSorted.size - 1) * 0.98f).toInt().coerceIn(0, nonZeroSorted.lastIndex)
            nonZeroSorted[p98Idx].coerceAtLeast(0.005f)
        } else {
            combined.maxOrNull()?.takeIf { it > 0.005f } ?: 1f
        }
        val result = combined.map { raw ->
            val norm = (raw / refPeak).coerceIn(0f, 1f)
            if (norm <= 0.004f) 0f
            else norm.toDouble().pow(0.56).toFloat().coerceIn(0f, 1f)
        }
        if (waveCacheFile != null) {
            runCatching { waveCacheFile.writeText(result.joinToString(",")) }
        }
        result
    }

    private fun extractWaveformViaMediaCodec(
        filePath: String,
        resolvedBuckets: Int,
        fallbackDurationMs: Long
    ): FloatArray? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        return try {
            extractor.setDataSource(filePath)
            var audioTrackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    format = f
                    break
                }
            }
            if (audioTrackIndex < 0 || format == null) return null
            extractor.selectTrack(audioTrackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            val formatDurationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                format.getLong(MediaFormat.KEY_DURATION)
            } else 0L
            val durationUs = max(formatDurationUs, fallbackDurationMs.coerceAtLeast(0L) * 1000L)
                .coerceAtLeast(1_000_000L)
            val sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                format.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8_000)
            } else 44_100
            val channelCount = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 8)
            } else 1
            val totalDurationMs = durationUs / 1_000.0

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val bucketRmsSum = DoubleArray(resolvedBuckets)
            val bucketRmsCount = IntArray(resolvedBuckets)
            val bucketMaxPeak = FloatArray(resolvedBuckets)
            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var decodedFrames = 0
            var stallIterations = 0
            var iterations = 0
            val maxIterations = 400_000

            while (!outputDone && iterations < maxIterations && stallIterations < 2_500) {
                iterations++
                var progressed = false
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(2_500)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val size = extractor.readSampleData(inBuf, 0)
                            if (size < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime.coerceAtLeast(0L), 0)
                                extractor.advance()
                            }
                            progressed = true
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(bufferInfo, 2_500)
                if (outIdx >= 0) {
                    progressed = true
                    val outBuf = codec.getOutputBuffer(outIdx)
                    if (outBuf != null && bufferInfo.size > 0) {
                        val shortBuf = outBuf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        val sampleCount = shortBuf.remaining()
                        val framesInBuf = (sampleCount / channelCount).coerceAtLeast(1)
                        val bufStartMs = bufferInfo.presentationTimeUs / 1_000.0
                        val bufDurationMs = (framesInBuf * 1_000.0) / sampleRate.toDouble()
                        val stride = max(1, sampleCount / 256)
                        val startPos = shortBuf.position()
                        val limitPos = shortBuf.limit()
                        var p = startPos
                        while (p < limitPos) {
                            val relFrac = (p - startPos).toDouble() / sampleCount.coerceAtLeast(1).toDouble()
                            val sampleMs = bufStartMs + relFrac * bufDurationMs
                            val bIdx = ((sampleMs / totalDurationMs) * resolvedBuckets)
                                .toInt().coerceIn(0, resolvedBuckets - 1)
                            val v = abs(shortBuf.get(p).toInt()) / 32768f
                            bucketRmsSum[bIdx] += (v * v).toDouble()
                            bucketRmsCount[bIdx]++
                            if (v > bucketMaxPeak[bIdx]) bucketMaxPeak[bIdx] = v
                            p += stride
                        }
                        decodedFrames++
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true
                    }
                } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    progressed = true
                }
                if (progressed) stallIterations = 0 else stallIterations++
            }

            if (decodedFrames == 0) return null
            FloatArray(resolvedBuckets) { i ->
                val rms = if (bucketRmsCount[i] > 0) {
                    kotlin.math.sqrt(bucketRmsSum[i] / bucketRmsCount[i]).toFloat()
                } else 0f
                bucketMaxPeak[i] * 0.78f + rms * 0.22f
            }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun extractWaveformViaFfmpeg(
        context: Context,
        filePath: String,
        resolvedBuckets: Int
    ): FloatArray? {
        val tmpPcm = File(context.cacheDir, "editor_waveforms/tmp_${System.nanoTime()}.pcm")
        return try {
            MediaProcessor.ensureEngineInitialized()
            val session = FFmpegKit.executeWithArguments(
                arrayOf(
                    "-hide_banner", "-loglevel", "error", "-y",
                    "-i", filePath,
                    "-vn", "-ac", "1", "-ar", "4000",
                    "-f", "s16le",
                    tmpPcm.absolutePath
                )
            )
            if (!ReturnCode.isSuccess(session.returnCode) || !tmpPcm.exists() || tmpPcm.length() < 4L) {
                return null
            }
            val totalSamples = (tmpPcm.length() / 2L).coerceAtLeast(1L)
            val bucketRmsSum = DoubleArray(resolvedBuckets)
            val bucketRmsCount = IntArray(resolvedBuckets)
            val bucketMaxPeak = FloatArray(resolvedBuckets)
            val buf = ByteArray(16 * 1024)
            var sampleIndex = 0L
            tmpPcm.inputStream().use { ins ->
                while (true) {
                    val read = ins.read(buf)
                    if (read <= 1) break
                    val bb = ByteBuffer.wrap(buf, 0, read and 1.inv()).order(ByteOrder.LITTLE_ENDIAN)
                    while (bb.remaining() >= 2) {
                        val v = abs(bb.short.toInt()) / 32768f
                        val bIdx = ((sampleIndex.toDouble() / totalSamples.toDouble()) * resolvedBuckets)
                            .toInt().coerceIn(0, resolvedBuckets - 1)
                        bucketRmsSum[bIdx] += (v * v).toDouble()
                        bucketRmsCount[bIdx]++
                        if (v > bucketMaxPeak[bIdx]) bucketMaxPeak[bIdx] = v
                        sampleIndex++
                    }
                }
            }
            FloatArray(resolvedBuckets) { i ->
                val rms = if (bucketRmsCount[i] > 0) {
                    kotlin.math.sqrt(bucketRmsSum[i] / bucketRmsCount[i]).toFloat()
                } else 0f
                bucketMaxPeak[i] * 0.78f + rms * 0.22f
            }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { tmpPcm.delete() }
        }
    }

    internal fun encodeProject(p: EditorProject): JSONObject = JSONObject().apply {
        put("id", p.id)
        put("title", p.title)
        put("updatedAtMs", p.updatedAtMs)
        put("revision", p.revision)
        put("aspectRatio", p.aspectRatio.name)
        put("mediaAssets", JSONArray().apply {
            p.mediaAssets.forEach { a ->
                put(JSONObject().apply {
                    put("assetId", a.assetId)
                    put("sourceUriString", a.sourceUriString)
                    put("cachePath", a.cachePath)
                    put("displayName", a.displayName)
                    put("mediaType", a.mediaType.name)
                    put("durationMs", a.durationMs)
                    put("width", a.width)
                    put("height", a.height)
                    put("fps", a.fps.toDouble())
                    put("rotationDeg", a.rotationDeg)
                    put("hasAudio", a.hasAudio)
                    a.rmsDbfs?.let { put("rmsDbfs", it) }
                    a.thumbnailPath?.let { put("thumbnailPath", it) }
                    put("isAvailable", a.isAvailable)
                    put("processingStatus", a.processingStatus.name)
                })
            }
        })
        put("tracks", JSONArray().apply {
            p.tracks.forEach { tr ->
                put(JSONObject().apply {
                    put("id", tr.id)
                    put("type", tr.type.name)
                    put("name", tr.name)
                    put("orderIndex", tr.orderIndex)
                    put("visible", tr.visible)
                    put("muted", tr.muted)
                    put("locked", tr.locked)
                })
            }
        })
        put("clips", JSONArray().apply {
            p.clips.forEach { c ->
                put(JSONObject().apply {
                    put("id", c.id)
                    c.assetId?.let { put("assetId", it) }
                    put("trackId", c.trackId)
                    put("timelineStartMs", c.timelineStartMs)
                    put("sourceUriString", c.sourceUriString)
                    put("cachePath", c.cachePath)
                    put("displayName", c.displayName)
                    put("isImage", c.isImage)
                    put("sourceDurationMs", c.sourceDurationMs)
                    put("trimStartMs", c.trimStartMs)
                    put("trimEndMs", c.trimEndMs)
                    put("width", c.width)
                    put("height", c.height)
                    put("fps", c.fps.toDouble())
                    put("hasAudio", c.hasAudio)
                    put("speed", c.speed.toDouble())
                    put("volume", c.volume.toDouble())
                    put("muted", c.muted)
                    put("rotationDeg", c.rotationDeg)
                    put("flipH", c.flipH)
                    put("flipV", c.flipV)
                    put("opacity", c.opacity.toDouble())
                    put("offsetXFraction", c.offsetXFraction.toDouble())
                    put("offsetYFraction", c.offsetYFraction.toDouble())
                    put("scale", c.scale.toDouble())
                    c.endScale?.let { put("endScale", it.toDouble()) }
                    put("freeRotationDeg", c.freeRotationDeg.toDouble())
                    put("fadeInMs", c.fadeInMs)
                    put("fadeOutMs", c.fadeOutMs)
                    c.linkGroupId?.let { put("linkGroupId", it) }
                    put("hasDetachedAudio", c.hasDetachedAudio)
                    put("isReversed", c.isReversed)
                    c.reversedCachePath?.let { put("reversedCachePath", it) }
                    put("grade", JSONObject().apply {
                        put("brightness", c.colorGrade.brightness.toDouble())
                        put("contrast", c.colorGrade.contrast.toDouble())
                        put("saturation", c.colorGrade.saturation.toDouble())
                        put("warmth", c.colorGrade.warmth.toDouble())
                        put("tint", c.colorGrade.tint.toDouble())
                        put("highlights", c.colorGrade.highlights.toDouble())
                        put("shadows", c.colorGrade.shadows.toDouble())
                        put("sharpen", c.colorGrade.sharpen.toDouble())
                        put("vignette", c.colorGrade.vignette.toDouble())
                        put("hslBands", JSONArray().apply {
                            c.colorGrade.normalizedBands().forEach { b ->
                                put(JSONObject().apply {
                                    put("hue", b.hue.toDouble())
                                    put("sat", b.saturation.toDouble())
                                    put("lum", b.luminance.toDouble())
                                })
                            }
                        })
                        put("presetName", c.colorGrade.presetName)
                    })
                    put("transitionInType", c.transitionInType.name)
                    put("transitionInDurationMs", c.transitionInDurationMs)
                    put("fillAspectFrame", c.fillAspectFrame)
                    if (c.keyframes.isNotEmpty()) {
                        put("keyframes", encodeKeyframes(c.keyframes))
                    }
                })
            }
        })
        put("texts", JSONArray().apply {
            p.textOverlays.forEach { t ->
                put(JSONObject().apply {
                    put("id", t.id)
                    put("trackId", t.trackId)
                    put("text", t.text)
                    put("startMs", t.startMs)
                    put("endMs", t.endMs)
                    put("normalizedX", t.normalizedX.toDouble())
                    put("normalizedY", t.normalizedY.toDouble())
                    put("scale", t.scale.toDouble())
                    put("rotationDeg", t.rotationDeg.toDouble())
                    put("fontSizeSp", t.fontSizeSp.toDouble())
                    put("fontKey", t.fontKey)
                    put("colorHex", t.colorHex)
                    put("hasBackgroundPill", t.hasBackgroundPill)
                    put("pillColorHex", t.pillColorHex)
                    put("pillOpacity", t.pillOpacity.toDouble())
                    put("pillCornerRadiusFactor", t.pillCornerRadiusFactor.toDouble())
                    put("pillPaddingHFactor", t.pillPaddingHFactor.toDouble())
                    put("pillPaddingVFactor", t.pillPaddingVFactor.toDouble())
                    put("isSubtitle", t.isSubtitle)
                    put("speakerId", t.speakerId)
                    put("opacity", t.opacity.toDouble())
                    if (t.highlightedWordIndices.isNotEmpty()) {
                        put("highlightedWordIndices", JSONArray().apply {
                            t.highlightedWordIndices.sorted().forEach { put(it) }
                        })
                    }
                    put("highlightColorHex", t.highlightColorHex)
                    put("animationStyle", t.animationStyle.id)
                    if (t.keyframes.isNotEmpty()) {
                        put("keyframes", encodeKeyframes(t.keyframes))
                    }
                })
            }
        })
        put("audioTracks", JSONArray().apply {
            p.audioTracks.forEach { a ->
                put(JSONObject().apply {
                    put("id", a.id)
                    a.assetId?.let { put("assetId", it) }
                    put("trackId", a.trackId)
                    put("sourceUriString", a.sourceUriString)
                    put("cachePath", a.cachePath)
                    put("displayName", a.displayName)
                    put("durationMs", a.durationMs)
                    put("trimStartMs", a.trimStartMs)
                    put("trimEndMs", a.trimEndMs)
                    put("startOffsetMs", a.startOffsetMs)
                    put("volume", a.volume.toDouble())
                    put("muted", a.muted)
                    put("fadeInMs", a.fadeInMs)
                    put("fadeOutMs", a.fadeOutMs)
                    a.linkGroupId?.let { put("linkGroupId", it) }
                    put("speed", a.speed.toDouble())
                    put("isReversed", a.isReversed)
                    a.reversedCachePath?.let { put("reversedCachePath", it) }
                    put("duckUnderSpeech", a.duckUnderSpeech)
                    if (a.keyframes.isNotEmpty()) {
                        put("keyframes", encodeKeyframes(a.keyframes))
                    }
                })
            }
        })
    }

    internal fun decodeProject(o: JSONObject): EditorProject {
        val mediaAssets = mutableListOf<MediaAsset>()
        val assetsArr = o.optJSONArray("mediaAssets")
        if (assetsArr != null) {
            for (i in 0 until assetsArr.length()) {
                val a = assetsArr.optJSONObject(i) ?: continue
                val mediaType = runCatching {
                    MediaAssetType.valueOf(a.optString("mediaType", MediaAssetType.VIDEO.name))
                }.getOrDefault(MediaAssetType.VIDEO)
                val status = runCatching {
                    AssetStatus.valueOf(a.optString("processingStatus", AssetStatus.READY.name))
                }.getOrDefault(AssetStatus.READY)
                val assetId = a.optString("assetId").ifBlank { java.util.UUID.randomUUID().toString() }
                mediaAssets += MediaAsset(
                    assetId = assetId,
                    sourceUriString = a.optString("sourceUriString"),
                    cachePath = a.optString("cachePath"),
                    displayName = a.optString("displayName"),
                    mediaType = mediaType,
                    durationMs = a.optLong("durationMs", 0L).coerceAtLeast(0L),
                    width = a.optInt("width", 0),
                    height = a.optInt("height", 0),
                    fps = a.optDouble("fps", 0.0).toFloat(),
                    rotationDeg = a.optInt("rotationDeg", 0),
                    hasAudio = a.optBoolean("hasAudio", false),
                    rmsDbfs = if (a.has("rmsDbfs") && !a.isNull("rmsDbfs")) a.optDouble("rmsDbfs") else null,
                    thumbnailPath = a.optString("thumbnailPath", "").ifBlank { null },
                    isAvailable = a.optBoolean("isAvailable", true),
                    processingStatus = status
                )
            }
        }

        val tracks = mutableListOf<EditorTrack>()
        val tracksArr = o.optJSONArray("tracks")
        if (tracksArr != null) {
            for (i in 0 until tracksArr.length()) {
                val tr = tracksArr.optJSONObject(i) ?: continue
                val type = runCatching {
                    EditorTrackType.valueOf(tr.optString("type", EditorTrackType.VIDEO.name))
                }.getOrDefault(EditorTrackType.VIDEO)
                tracks += EditorTrack(
                    id = tr.optString("id"),
                    type = type,
                    name = tr.optString("name", "${type.shortPrefix}1"),
                    orderIndex = tr.optInt("orderIndex", 0),
                    visible = tr.optBoolean("visible", true),
                    muted = tr.optBoolean("muted", false),
                    locked = tr.optBoolean("locked", false)
                )
            }
        }

        val clips = mutableListOf<EditorClip>()
        val clipsArr = o.optJSONArray("clips")
        var legacyCursorMs = 0L
        if (clipsArr != null) {
            for (i in 0 until clipsArr.length()) {
                val c = clipsArr.optJSONObject(i) ?: continue
                val g = c.optJSONObject("grade")
                val hasStart = c.has("timelineStartMs")
                val revPath = c.optString("reversedCachePath", "").ifBlank { null }
                val hasRev = c.optBoolean("isReversed", false) && revPath != null && File(revPath).exists()
                val clipObj = EditorClip(
                    id = c.optString("id"),
                    assetId = c.optString("assetId", "").ifBlank { null },
                    trackId = c.optString("trackId", EditorClip.DEFAULT_VIDEO_TRACK_ID).ifBlank { EditorClip.DEFAULT_VIDEO_TRACK_ID },
                    timelineStartMs = if (hasStart) c.optLong("timelineStartMs", 0L) else legacyCursorMs,
                    sourceUriString = c.optString("sourceUriString"),
                    cachePath = c.optString("cachePath"),
                    displayName = c.optString("displayName"),
                    isImage = c.optBoolean("isImage", false),
                    sourceDurationMs = c.optLong("sourceDurationMs"),
                    trimStartMs = c.optLong("trimStartMs"),
                    trimEndMs = c.optLong("trimEndMs"),
                    width = c.optInt("width", 1920),
                    height = c.optInt("height", 1080),
                    fps = c.optDouble("fps", 30.0).toFloat(),
                    hasAudio = c.optBoolean("hasAudio", true),
                    speed = c.optDouble("speed", 1.0).toFloat(),
                    volume = c.optDouble("volume", 1.0).toFloat(),
                    muted = c.optBoolean("muted", false),
                    rotationDeg = c.optInt("rotationDeg", 0),
                    flipH = c.optBoolean("flipH", false),
                    flipV = c.optBoolean("flipV", false),
                    opacity = c.optDouble("opacity", 1.0).toFloat(),
                    offsetXFraction = c.optDouble("offsetXFraction", 0.0).toFloat(),
                    offsetYFraction = c.optDouble("offsetYFraction", 0.0).toFloat(),
                    scale = c.optDouble("scale", 1.0).toFloat(),
                    endScale = if (c.has("endScale")) c.optDouble("endScale", 1.0).toFloat() else null,
                    freeRotationDeg = c.optDouble("freeRotationDeg", 0.0).toFloat(),
                    fadeInMs = c.optLong("fadeInMs", 0L),
                    fadeOutMs = c.optLong("fadeOutMs", 0L),
                    linkGroupId = c.optString("linkGroupId", "").ifBlank { null },
                    hasDetachedAudio = c.optBoolean("hasDetachedAudio", false),
                    isReversed = hasRev,
                    reversedCachePath = if (hasRev) revPath else null,
                    transitionInType = runCatching {
                        EditorTransitionType.valueOf(c.optString("transitionInType", EditorTransitionType.NONE.name))
                    }.getOrDefault(EditorTransitionType.NONE),
                    transitionInDurationMs = c.optLong("transitionInDurationMs", 500L),
                    fillAspectFrame = c.optBoolean("fillAspectFrame", false),
                    keyframes = decodeKeyframes(c.optJSONObject("keyframes")),
                    colorGrade = if (g != null) {
                        val bandsArr = g.optJSONArray("hslBands")
                        val decodedBands = List(HslBandShift.BAND_COUNT) { idx ->
                            val bo = bandsArr?.optJSONObject(idx)
                            if (bo != null) {
                                HslBandShift(
                                    hue = bo.optDouble("hue", 0.0).toFloat(),
                                    saturation = bo.optDouble("sat", 0.0).toFloat(),
                                    luminance = bo.optDouble("lum", 0.0).toFloat()
                                )
                            } else HslBandShift()
                        }
                        EditorColorGrade(
                            brightness = g.optDouble("brightness", 0.0).toFloat(),
                            contrast = g.optDouble("contrast", 1.0).toFloat(),
                            saturation = g.optDouble("saturation", 1.0).toFloat(),
                            warmth = g.optDouble("warmth", 0.0).toFloat(),
                            tint = g.optDouble("tint", 0.0).toFloat(),
                            highlights = g.optDouble("highlights", 0.0).toFloat(),
                            shadows = g.optDouble("shadows", 0.0).toFloat(),
                            sharpen = g.optDouble("sharpen", 0.0).toFloat(),
                            vignette = g.optDouble("vignette", 0.0).toFloat(),
                            hslBands = decodedBands,
                            presetName = g.optString("presetName", "Original")
                        )
                    } else EditorColorGrade()
                )
                clips += clipObj
                legacyCursorMs += clipObj.effectiveDurationMs
            }
        }

        val texts = mutableListOf<EditorTextOverlay>()
        val textsArr = o.optJSONArray("texts")
        if (textsArr != null) {
            for (i in 0 until textsArr.length()) {
                val t = textsArr.optJSONObject(i) ?: continue
                texts += EditorTextOverlay(
                    id = t.optString("id"),
                    trackId = t.optString("trackId", EditorTextOverlay.DEFAULT_TEXT_TRACK_ID).ifBlank { EditorTextOverlay.DEFAULT_TEXT_TRACK_ID },
                    text = t.optString("text"),
                    startMs = t.optLong("startMs"),
                    endMs = t.optLong("endMs"),
                    normalizedX = t.optDouble("normalizedX", 0.5).toFloat(),
                    normalizedY = t.optDouble("normalizedY", 0.78).toFloat(),
                    scale = t.optDouble("scale", 1.0).toFloat(),
                    rotationDeg = t.optDouble("rotationDeg", 0.0).toFloat(),
                    fontSizeSp = t.optDouble("fontSizeSp", 22.0).toFloat(),
                    fontKey = t.optString("fontKey", "nunito_sans").ifBlank { "nunito_sans" },
                    colorHex = t.optLong("colorHex", 0xFFFFFFFFL),
                    hasBackgroundPill = t.optBoolean("hasBackgroundPill", true),
                    pillColorHex = t.optLong("pillColorHex", 0xFF08080AL),
                    pillOpacity = t.optDouble("pillOpacity", 0.75).toFloat(),
                    pillCornerRadiusFactor = t.optDouble("pillCornerRadiusFactor", 0.36).toFloat(),
                    pillPaddingHFactor = t.optDouble("pillPaddingHFactor", 0.55).toFloat(),
                    pillPaddingVFactor = t.optDouble("pillPaddingVFactor", 0.28).toFloat(),
                    isSubtitle = t.optBoolean("isSubtitle", false),
                    speakerId = t.optInt("speakerId", 1).coerceIn(1, 6),
                    opacity = t.optDouble("opacity", 1.0).toFloat().coerceIn(0f, 1f),
                    highlightedWordIndices = buildSet {
                        val arr = t.optJSONArray("highlightedWordIndices")
                        if (arr != null) {
                            for (hi in 0 until arr.length()) {
                                val idx = arr.optInt(hi, -1)
                                if (idx >= 0) add(idx)
                            }
                        }
                    },
                    highlightColorHex = t.optLong("highlightColorHex", 0xFFFFD54FL),
                    animationStyle = TextAnimationStyle.fromId(
                        t.optString("animationStyle", TextAnimationStyle.NONE.id)
                    ),
                    keyframes = decodeKeyframes(t.optJSONObject("keyframes"))
                )
            }
        }

        val audios = mutableListOf<EditorAudioTrack>()
        val audioArr = o.optJSONArray("audioTracks")
        if (audioArr != null) {
            for (i in 0 until audioArr.length()) {
                val a = audioArr.optJSONObject(i) ?: continue
                val dur = a.optLong("durationMs").coerceAtLeast(250L)
                val revPath = a.optString("reversedCachePath", "").ifBlank { null }
                val hasRev = a.optBoolean("isReversed", false) && revPath != null && File(revPath).exists()
                audios += EditorAudioTrack(
                    id = a.optString("id"),
                    assetId = a.optString("assetId", "").ifBlank { null },
                    trackId = a.optString("trackId", EditorAudioTrack.DEFAULT_AUDIO_TRACK_ID).ifBlank { EditorAudioTrack.DEFAULT_AUDIO_TRACK_ID },
                    sourceUriString = a.optString("sourceUriString"),
                    cachePath = a.optString("cachePath"),
                    displayName = a.optString("displayName"),
                    durationMs = dur,
                    trimStartMs = a.optLong("trimStartMs", 0L),
                    trimEndMs = a.optLong("trimEndMs", dur),
                    startOffsetMs = a.optLong("startOffsetMs"),
                    volume = a.optDouble("volume", 1.0).toFloat(),
                    muted = a.optBoolean("muted", false),
                    fadeInMs = a.optLong("fadeInMs", 0L),
                    fadeOutMs = a.optLong("fadeOutMs", 0L),
                    linkGroupId = a.optString("linkGroupId", "").ifBlank { null },
                    speed = a.optDouble("speed", 1.0).toFloat(),
                    isReversed = hasRev,
                    reversedCachePath = if (hasRev) revPath else null,
                    duckUnderSpeech = a.optBoolean("duckUnderSpeech", false),
                    keyframes = decodeKeyframes(a.optJSONObject("keyframes"))
                )
            }
        }

        val ratio = runCatching {
            AspectRatioPreset.valueOf(o.optString("aspectRatio", AspectRatioPreset.ORIGINAL.name))
        }.getOrDefault(AspectRatioPreset.ORIGINAL)

        return EditorProject(
            id = o.optString("id"),
            title = o.optString("title", "Untitled Edit"),
            updatedAtMs = o.optLong("updatedAtMs"),
            revision = o.optLong("revision", 0L).coerceAtLeast(0L),
            aspectRatio = ratio,
            tracks = if (tracks.isEmpty()) EditorProject.defaultTracks() else tracks,
            clips = clips,
            textOverlays = texts,
            audioTracks = audios,
            mediaAssets = mediaAssets
        ).ensureTracksAndClamp()
    }

    private fun encodeKeyframes(tracks: Map<AnimatableProperty, List<Keyframe>>): JSONObject = JSONObject().apply {
        tracks.forEach { (prop, list) ->
            if (list.isNotEmpty()) {
                put(prop.id, JSONArray().apply {
                    list.sortedBy { it.timeOffsetSec }.forEach { kf ->
                        put(JSONObject().apply {
                            put("id", kf.id)
                            put("t", kf.timeOffsetSec)
                            put("v", kf.value.toDouble())
                            put("e", kf.easing.id)
                        })
                    }
                })
            }
        }
    }

    private fun decodeKeyframes(obj: JSONObject?): Map<AnimatableProperty, List<Keyframe>> {
        if (obj == null) return emptyMap()
        val result = mutableMapOf<AnimatableProperty, List<Keyframe>>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val rawKey = keys.next()
            val prop = AnimatableProperty.fromId(rawKey) ?: continue
            val arr = obj.optJSONArray(rawKey) ?: continue
            val list = buildList {
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val t = item.optDouble("t", Double.NaN)
                    val v = item.optDouble("v", Double.NaN)
                    if (!t.isNaN() && !v.isNaN()) {
                        val id = item.optString("id", "").ifBlank { java.util.UUID.randomUUID().toString() }
                        val easing = EasingType.fromId(item.optString("e", EasingType.EASE_IN_OUT.id))
                        add(Keyframe(id = id, timeOffsetSec = t, value = v.toFloat(), easing = easing))
                    }
                }
            }.sortedBy { it.timeOffsetSec }
            if (list.isNotEmpty()) {
                result[prop] = list
            }
        }
        return result
    }
}

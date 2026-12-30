package com.example.data

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import com.example.model.AiMediaAnalysis
import com.example.model.FaceSample
import com.example.model.TimeRangeSec
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

object AiVideoAnalyzer {

    private const val PCM_SAMPLE_RATE = 16_000
    private const val MAX_PCM_SECONDS = 180
    private const val MAX_BEATS_RETURNED = 160
    private const val MAX_FACE_SAMPLES = 90

    private val silenceStartRegex = Regex("""silence_start:\s*([0-9]+(?:\.[0-9]+)?)""")
    private val silenceEndRegex = Regex("""silence_end:\s*([0-9]+(?:\.[0-9]+)?)""")

    /**
     * Extracts speech vs. silence ranges, music beat timestamps, and sampled face X positions.
     */
    suspend fun analyze(
        context: Context,
        videoPath: String,
        durationMs: Long,
        width: Int,
        height: Int,
        hasAudio: Boolean,
        musicPath: String? = null,
        onSessionCreated: (Long) -> Unit = {},
        onProgress: (Float, String) -> Unit = { _, _ -> }
    ): AiMediaAnalysis = withContext(Dispatchers.IO) {
        val durationSec = (durationMs.coerceAtLeast(300L) / 1000.0)
        val tempDir = File(context.cacheDir, "ai_analyze_${UUID.randomUUID().toString().take(8)}")
        tempDir.mkdirs()

        try {
            // 1. Silence & speech detection via LGPL-safe FFmpeg silencedetect filter
            val (silenceRanges, speechRanges) = if (hasAudio) {
                onProgress(0.06f, "Detecting speech & silences…")
                val silenceArgs = arrayOf(
                    "-hide_banner",
                    "-nostats",
                    "-i", videoPath,
                    "-af", "silencedetect=noise=-30dB:d=0.5",
                    "-f", "null",
                    "-"
                )
                val result = MediaProcessor.executeCommand(
                    arguments = silenceArgs,
                    expectedDurationMs = durationMs,
                    onSessionCreated = onSessionCreated
                )
                if (result.cancelled) throw kotlinx.coroutines.CancellationException("Analysis cancelled")
                parseSilenceRanges(result.logs, durationSec)
            } else {
                emptyList<TimeRangeSec>() to emptyList()
            }

            coroutineContext.ensureActive()

            // 2. Beat detection via mono 16kHz PCM audio extraction + energy flux peak picking
            val beatSourcePath = musicPath?.takeIf { File(it).exists() }
                ?: videoPath.takeIf { hasAudio }
            val beats = if (beatSourcePath != null) {
                onProgress(0.22f, "Analyzing audio beats…")
                val pcmFile = File(tempDir, "audio_mono.pcm")
                val maxSec = min(MAX_PCM_SECONDS, max(1, ceil(durationSec).toInt()))
                val pcmArgs = arrayOf(
                    "-hide_banner",
                    "-nostats",
                    "-y",
                    "-i", beatSourcePath,
                    "-t", maxSec.toString(),
                    "-vn",
                    "-ac", "1",
                    "-ar", PCM_SAMPLE_RATE.toString(),
                    "-f", "s16le",
                    pcmFile.absolutePath
                )
                val pcmRun = MediaProcessor.executeCommand(
                    arguments = pcmArgs,
                    onSessionCreated = onSessionCreated
                )
                if (pcmRun.cancelled) throw kotlinx.coroutines.CancellationException("Analysis cancelled")
                if (pcmRun.succeeded && pcmFile.exists() && pcmFile.length() > 0L) {
                    val bytes = pcmFile.readBytes()
                    runCatching { pcmFile.delete() }
                    detectBeatsFromPcm(bytes, sampleRateHz = PCM_SAMPLE_RATE)
                } else {
                    emptyList()
                }
            } else {
                emptyList()
            }

            coroutineContext.ensureActive()

            // 3. Smart subject framing: sample frames every ~1 second + ML Kit Face Detection
            onProgress(0.36f, "Tracking subject faces…")
            val faceSamples = detectFaceCenters(
                videoPath = videoPath,
                durationMs = durationMs,
                onProgress = { pct ->
                    onProgress(0.36f + pct * 0.24f, "Tracking subject faces…")
                }
            )

            AiMediaAnalysis(
                durationSec = durationSec,
                width = width.coerceAtLeast(240),
                height = height.coerceAtLeast(240),
                hasAudio = hasAudio,
                silenceRanges = silenceRanges,
                speechRanges = speechRanges,
                beatTimestampsSec = beats,
                faceSamples = faceSamples
            )
        } finally {
            runCatching { tempDir.deleteRecursively() }
        }
    }

    /**
     * Parses FFmpeg silencedetect log output into (silenceRanges, speechRanges) in seconds.
     */
    fun parseSilenceRanges(
        ffmpegLog: String,
        totalDurationSec: Double
    ): Pair<List<TimeRangeSec>, List<TimeRangeSec>> {
        val safeTotal = totalDurationSec.coerceAtLeast(0.0)
        if (safeTotal <= 0.0) return emptyList<TimeRangeSec>() to emptyList()

        val silences = mutableListOf<TimeRangeSec>()
        var openStart: Double? = null

        ffmpegLog.lineSequence().forEach { line ->
            val startMatch = silenceStartRegex.find(line)
            if (startMatch != null) {
                val parsed = startMatch.groupValues[1].toDoubleOrNull()
                if (parsed != null) {
                    openStart = parsed.coerceIn(0.0, safeTotal)
                }
            }
            val endMatch = silenceEndRegex.find(line)
            if (endMatch != null) {
                val endVal = endMatch.groupValues[1].toDoubleOrNull()?.coerceIn(0.0, safeTotal)
                val startVal = openStart
                if (startVal != null && endVal != null && endVal > startVal + 0.01) {
                    silences += TimeRangeSec(
                        startSec = round2(startVal),
                        endSec = round2(endVal)
                    )
                }
                openStart = null
            }
        }

        // Handle trailing silence reaching EOF without an explicit silence_end line
        val trailingStart = openStart
        if (trailingStart != null && safeTotal > trailingStart + 0.01) {
            silences += TimeRangeSec(
                startSec = round2(trailingStart),
                endSec = round2(safeTotal)
            )
        }

        val speech = mutableListOf<TimeRangeSec>()
        var cursor = 0.0
        for (silence in silences.sortedBy { it.startSec }) {
            if (silence.startSec - cursor >= 0.05) {
                speech += TimeRangeSec(
                    startSec = round2(cursor),
                    endSec = round2(silence.startSec)
                )
            }
            cursor = max(cursor, silence.endSec)
        }
        if (safeTotal - cursor >= 0.05) {
            speech += TimeRangeSec(
                startSec = round2(cursor),
                endSec = round2(safeTotal)
            )
        }

        return silences to speech
    }

    /**
     * Computes onset/energy peaks from little-endian 16-bit mono PCM bytes and returns
     * beat timestamps in seconds.
     */
    fun detectBeatsFromPcm(
        pcmBytes: ByteArray,
        sampleRateHz: Int = PCM_SAMPLE_RATE,
        windowSize: Int = 512,
        hopSize: Int = 256,
        minBeatIntervalSec: Double = 0.25
    ): List<Double> {
        val sampleCount = pcmBytes.size / 2
        if (sampleCount < windowSize * 2 || sampleRateHz <= 0 || hopSize <= 0) return emptyList()

        val shortBuffer = ByteBuffer.wrap(pcmBytes, 0, sampleCount * 2)
            .order(ByteOrder.LITTLE_ENDIAN)
            .asShortBuffer()
        val samples = FloatArray(sampleCount) { i -> shortBuffer.get(i) / 32768f }

        val frameCount = ((sampleCount - windowSize) / hopSize) + 1
        if (frameCount < 4) return emptyList()

        val energies = FloatArray(frameCount)
        for (f in 0 until frameCount) {
            val offset = f * hopSize
            var sumSq = 0.0
            for (j in 0 until windowSize) {
                val s = samples[offset + j].toDouble()
                sumSq += s * s
            }
            energies[f] = sqrt(sumSq / windowSize).toFloat()
        }

        // Positive energy flux (onset strength)
        val flux = FloatArray(frameCount)
        for (f in 1 until frameCount) {
            val diff = energies[f] - energies[f - 1]
            flux[f] = if (diff > 0f) diff else 0f
        }

        // Sliding local adaptive threshold + local maximum peak picking
        val lookFrames = max(4, (0.6 * sampleRateHz / hopSize).toInt())
        val minGapFrames = max(1, (minBeatIntervalSec * sampleRateHz / hopSize).toInt())
        val candidatePeaks = mutableListOf<Pair<Double, Float>>()
        var lastPeakFrame = -minGapFrames

        for (f in 1 until frameCount - 1) {
            val valFlux = flux[f]
            if (valFlux <= 0.008f) continue
            if (valFlux < flux[f - 1] || valFlux < flux[f + 1]) continue

            val winStart = max(0, f - lookFrames)
            val winEnd = min(frameCount - 1, f + lookFrames)
            var sum = 0.0
            var count = 0
            for (k in winStart..winEnd) {
                sum += flux[k]
                count++
            }
            val mean = (sum / max(1, count)).toFloat()
            var varSum = 0.0
            for (k in winStart..winEnd) {
                val d = flux[k] - mean
                varSum += d * d
            }
            val std = sqrt(varSum / max(1, count)).toFloat()
            val threshold = mean + 1.35f * std

            if (valFlux > threshold && (f - lastPeakFrame) >= minGapFrames) {
                val timeSec = round2((f * hopSize).toDouble() / sampleRateHz.toDouble())
                candidatePeaks += timeSec to valFlux
                lastPeakFrame = f
            }
        }

        val selected = if (candidatePeaks.size > MAX_BEATS_RETURNED) {
            candidatePeaks
                .sortedByDescending { it.second }
                .take(MAX_BEATS_RETURNED)
                .sortedBy { it.first }
        } else {
            candidatePeaks
        }

        return selected.map { it.first }
    }

    private suspend fun detectFaceCenters(
        videoPath: String,
        durationMs: Long,
        onProgress: (Float) -> Unit
    ): List<FaceSample> {
        val totalSec = max(1, ceil(durationMs / 1000.0).toInt())
        val stepSec = max(1.0, totalSec.toDouble() / MAX_FACE_SAMPLES.toDouble())
        val sampleTimesSec = buildList {
            var t = 0.0
            val maxT = (durationMs / 1000.0).coerceAtLeast(0.0)
            while (t <= maxT && size < MAX_FACE_SAMPLES) {
                add(round2(t))
                t += stepSec
            }
            if (isEmpty()) add(0.0)
        }

        val options = FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_NONE)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_NONE)
            .setMinFaceSize(0.12f)
            .build()

        val detector = FaceDetection.getClient(options)
        val retriever = MediaMetadataRetriever()
        val samples = mutableListOf<FaceSample>()

        try {
            retriever.setDataSource(videoPath)
            sampleTimesSec.forEachIndexed { idx, timeSec ->
                coroutineContext.ensureActive()
                val timeUs = (timeSec * 1_000_000.0).toLong().coerceAtLeast(0L)
                val frame = extractScaledFrame(retriever, timeUs, maxWidth = 480)
                if (frame != null) {
                    val centerX = try {
                        detectLargestFaceCenterX(detector, frame)
                    } finally {
                        if (!frame.isRecycled) frame.recycle()
                    }
                    samples += FaceSample(timeSec = timeSec, centerX = centerX)
                } else {
                    samples += FaceSample(timeSec = timeSec, centerX = 0.5f)
                }
                onProgress((idx + 1).toFloat() / sampleTimesSec.size.toFloat())
            }
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            if (samples.isEmpty()) {
                samples += FaceSample(timeSec = 0.0, centerX = 0.5f)
            }
        } finally {
            runCatching { detector.close() }
            runCatching { retriever.release() }
        }

        return samples
    }

    private fun extractScaledFrame(
        retriever: MediaMetadataRetriever,
        timeUs: Long,
        maxWidth: Int
    ): Bitmap? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            retriever.getScaledFrameAtTime(
                timeUs,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                maxWidth,
                maxWidth
            )
        } else {
            val raw = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: return@runCatching null
            if (raw.width <= maxWidth) return@runCatching raw
            val ratio = maxWidth.toFloat() / raw.width.toFloat()
            val scaledH = (raw.height * ratio).toInt().coerceAtLeast(64)
            val scaled = Bitmap.createScaledBitmap(raw, maxWidth, scaledH, true)
            if (scaled !== raw && !raw.isRecycled) raw.recycle()
            scaled
        }
    }.getOrNull()

    private suspend fun detectLargestFaceCenterX(
        detector: com.google.mlkit.vision.face.FaceDetector,
        bitmap: Bitmap
    ): Float = suspendCancellableCoroutine { cont ->
        val inputImage = InputImage.fromBitmap(bitmap, 0)
        detector.process(inputImage)
            .addOnSuccessListener { faces ->
                val largest = faces.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }
                val normalizedX = if (largest != null && bitmap.width > 0) {
                    (largest.boundingBox.exactCenterX() / bitmap.width.toFloat()).coerceIn(0f, 1f)
                } else {
                    0.5f
                }
                if (cont.isActive) cont.resume(normalizedX)
            }
            .addOnFailureListener {
                if (cont.isActive) cont.resume(0.5f)
            }
    }

    private fun round2(value: Double): Double =
        String.format(Locale.US, "%.2f", value).toDoubleOrNull() ?: value
}

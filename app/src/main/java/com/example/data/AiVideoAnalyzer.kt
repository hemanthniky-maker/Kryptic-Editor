package com.example.data

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.AudioFormat
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Base64
import com.example.model.AiMediaAnalysis
import com.example.model.AiProvider
import com.example.model.DetectedFace
import com.example.model.FaceSample
import com.example.model.TimeRangeSec
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
    private const val MAX_AUDIO_MP3_BYTES = 8 * 1024 * 1024
    private const val MAX_BEATS_RETURNED = 160
    private const val MAX_FACE_SAMPLES = 90

    private val silenceStartRegex = Regex("""silence_start:\s*([0-9]+(?:\.[0-9]+)?)""")
    private val silenceEndRegex = Regex("""silence_end:\s*([0-9]+(?:\.[0-9]+)?)""")

    fun buildMp3ExtractionArgs(
        inputVideoPath: String,
        outputMp3Path: String,
        maxDurationSec: Int = MAX_PCM_SECONDS
    ): Array<String> = arrayOf(
        "-hide_banner",
        "-nostats",
        "-y",
        "-fflags", "+genpts",
        "-avoid_negative_ts", "make_zero",
        "-i", inputVideoPath,
        "-t", maxDurationSec.coerceIn(1, MAX_PCM_SECONDS).toString(),
        "-vn",
        "-af", "aresample=async=1:first_pts=0",
        "-ac", "1",
        "-ar", PCM_SAMPLE_RATE.toString(),
        "-b:a", "48k",
        outputMp3Path
    )

    /**
     * Extracts speech vs. silence ranges, compact MP3/transcript audio context,
     * music beat timestamps, and multi-face X positions.
     */
    suspend fun analyze(
        context: Context,
        videoPath: String,
        durationMs: Long,
        width: Int,
        height: Int,
        hasAudio: Boolean,
        provider: AiProvider = AiProvider.GEMINI,
        musicPath: String? = null,
        skipAudioExtraction: Boolean = false,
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
                    "-fflags", "+genpts",
                    "-avoid_negative_ts", "make_zero",
                    "-i", videoPath,
                    "-af", "aresample=async=1:first_pts=0,silencedetect=noise=-32dB:d=0.35",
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

            val maxSec = min(MAX_PCM_SECONDS, max(1, ceil(durationSec).toInt()))

            // 2. Beat detection via mono 16kHz PCM audio extraction + energy flux peak picking
            val beatSourcePath = musicPath?.takeIf { File(it).exists() }
                ?: videoPath.takeIf { hasAudio }
            var videoPcmBytes: ByteArray? = null
            val beats = if (beatSourcePath != null) {
                onProgress(0.18f, "Analyzing audio beats…")
                val pcmFile = File(tempDir, "audio_mono.pcm")
                val pcmArgs = arrayOf(
                    "-hide_banner",
                    "-nostats",
                    "-y",
                    "-fflags", "+genpts",
                    "-avoid_negative_ts", "make_zero",
                    "-i", beatSourcePath,
                    "-t", maxSec.toString(),
                    "-vn",
                    "-af", "aresample=async=1:first_pts=0",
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
                    if (beatSourcePath == videoPath) {
                        videoPcmBytes = bytes
                    }
                    runCatching { pcmFile.delete() }
                    detectBeatsFromPcm(bytes, sampleRateHz = PCM_SAMPLE_RATE)
                } else {
                    emptyList()
                }
            } else {
                emptyList()
            }

            coroutineContext.ensureActive()

            // 3. Real audio listening:
            //    - Gemini / OpenAI / Groq: extract compact 16kHz mono MP3
            //      (Gemini attaches MP3 inlineData; OpenAI & Groq transcribe via Whisper endpoint)
            //    - Claude / OpenCode / OpenRouter / Custom: extract speech via Android SpeechRecognizer pipe
            var audioMp3Base64: String? = null
            var audioMp3Bytes: ByteArray? = null
            var spokenTranscript: String? = null
            if (!skipAudioExtraction && hasAudio && (speechRanges.isNotEmpty() || provider.supportsAudioUpload)) {
                if (provider.supportsAudioUpload) {
                    onProgress(0.28f, "Extracting speech audio…")
                    val mp3File = File(tempDir, "temp_audio.mp3")
                    val mp3Args = buildMp3ExtractionArgs(
                        inputVideoPath = videoPath,
                        outputMp3Path = mp3File.absolutePath,
                        maxDurationSec = maxSec
                    )
                    val mp3Run = MediaProcessor.executeCommand(
                        arguments = mp3Args,
                        expectedDurationMs = durationMs,
                        onSessionCreated = onSessionCreated
                    )
                    if (mp3Run.cancelled) throw kotlinx.coroutines.CancellationException("Analysis cancelled")
                    if (mp3Run.succeeded && mp3File.exists() && mp3File.length() in 1L..MAX_AUDIO_MP3_BYTES.toLong()) {
                        val bytes = mp3File.readBytes()
                        audioMp3Bytes = bytes
                        if (provider == AiProvider.GEMINI) {
                            audioMp3Base64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                        }
                    }
                    runCatching { mp3File.delete() }
                } else if (speechRanges.isNotEmpty()) {
                    onProgress(0.28f, "Transcribing spoken audio…")
                    val pcmForSpeech = videoPcmBytes ?: extractMonoPcmBytes(
                        videoPath = videoPath,
                        tempDir = tempDir,
                        maxSec = min(60, maxSec),
                        onSessionCreated = onSessionCreated
                    )
                    if (pcmForSpeech != null && pcmForSpeech.isNotEmpty()) {
                        spokenTranscript = transcribeSpeechFromPcm(context, pcmForSpeech)
                    }
                }
            }

            coroutineContext.ensureActive()

            // 4. Smart multi-speaker subject framing: sample frames + ML Kit multi-face detection
            onProgress(0.38f, "Tracking subject faces…")
            val faceSamples = detectFaceCenters(
                videoPath = videoPath,
                durationMs = durationMs,
                onProgress = { pct ->
                    onProgress(0.38f + pct * 0.24f, "Tracking subject faces…")
                }
            )

            val fineSpeechWindows = if (hasAudio) {
                val pcm = videoPcmBytes ?: extractMonoPcmBytes(
                    videoPath = videoPath,
                    tempDir = tempDir,
                    maxSec = maxSec,
                    onSessionCreated = onSessionCreated
                )?.also { videoPcmBytes = it }
                if (pcm != null && pcm.isNotEmpty()) {
                    extractFineSpeechWindows(pcm, PCM_SAMPLE_RATE)
                } else {
                    emptyList()
                }
            } else {
                emptyList()
            }

            val maxVisibleFaces = faceSamples.maxOfOrNull { it.faces.size }?.coerceAtLeast(1) ?: 1

            AiMediaAnalysis(
                durationSec = durationSec,
                width = width.coerceAtLeast(240),
                height = height.coerceAtLeast(240),
                hasAudio = hasAudio,
                silenceRanges = silenceRanges,
                speechRanges = speechRanges,
                beatTimestampsSec = beats,
                faceSamples = faceSamples,
                audioMp3Base64 = audioMp3Base64,
                audioMp3Bytes = audioMp3Bytes,
                spokenTranscript = spokenTranscript,
                fineSpeechWindows = fineSpeechWindows,
                detectedSpeakerCount = maxVisibleFaces
            )
        } finally {
            runCatching { tempDir.deleteRecursively() }
        }
    }

    private suspend fun extractMonoPcmBytes(
        videoPath: String,
        tempDir: File,
        maxSec: Int,
        onSessionCreated: (Long) -> Unit
    ): ByteArray? {
        val pcmFile = File(tempDir, "speech_mono.pcm")
        val args = arrayOf(
            "-hide_banner",
            "-nostats",
            "-y",
            "-fflags", "+genpts",
            "-avoid_negative_ts", "make_zero",
            "-i", videoPath,
            "-t", maxSec.coerceAtLeast(1).toString(),
            "-vn",
            "-af", "aresample=async=1:first_pts=0",
            "-ac", "1",
            "-ar", PCM_SAMPLE_RATE.toString(),
            "-f", "s16le",
            pcmFile.absolutePath
        )
        val run = MediaProcessor.executeCommand(arguments = args, onSessionCreated = onSessionCreated)
        if (run.cancelled) throw kotlinx.coroutines.CancellationException("Analysis cancelled")
        return if (run.succeeded && pcmFile.exists() && pcmFile.length() > 0L) {
            pcmFile.readBytes().also { runCatching { pcmFile.delete() } }
        } else {
            null
        }
    }

    /**
     * Streams 16kHz 16-bit mono PCM bytes through Android 13+ EXTRA_AUDIO_SOURCE pipe
     * without requiring microphone permissions. Returns null cleanly when unsupported.
     */
    private suspend fun transcribeSpeechFromPcm(
        context: Context,
        pcmBytes: ByteArray
    ): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || pcmBytes.isEmpty()) {
            return null
        }
        return withTimeoutOrNull(10_000L) {
            withContext(Dispatchers.Main) {
                val pipe = runCatching { ParcelFileDescriptor.createPipe() }.getOrNull()
                    ?: return@withContext null
                val readEnd = pipe[0]
                val writeEnd = pipe[1]

                val recognizer = runCatching {
                    if (SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
                        SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                    } else if (SpeechRecognizer.isRecognitionAvailable(context)) {
                        SpeechRecognizer.createSpeechRecognizer(context)
                    } else {
                        null
                    }
                }.getOrNull()

                if (recognizer == null) {
                    runCatching { readEnd.close() }
                    runCatching { writeEnd.close() }
                    return@withContext null
                }

                // Limit stream to first 45 seconds so SpeechRecognizer finishes briskly
                val maxBytes = min(pcmBytes.size, PCM_SAMPLE_RATE * 2 * 45)
                val writerJob = launch(Dispatchers.IO) {
                    runCatching {
                        ParcelFileDescriptor.AutoCloseOutputStream(writeEnd).use { out ->
                            out.write(pcmBytes, 0, maxBytes)
                            out.flush()
                        }
                    }
                }

                try {
                    suspendCancellableCoroutine<String?> { cont ->
                        recognizer.setRecognitionListener(object : RecognitionListener {
                            override fun onReadyForSpeech(params: Bundle?) {}
                            override fun onBeginningOfSpeech() {}
                            override fun onRmsChanged(rmsdB: Float) {}
                            override fun onBufferReceived(buffer: ByteArray?) {}
                            override fun onEndOfSpeech() {}
                            override fun onPartialResults(partialResults: Bundle?) {}
                            override fun onEvent(eventType: Int, params: Bundle?) {}
                            override fun onError(error: Int) {
                                if (cont.isActive) cont.resume(null)
                            }
                            override fun onResults(results: Bundle?) {
                                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                val top = matches?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                                if (cont.isActive) cont.resume(top)
                            }
                        })

                        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                            putExtra(
                                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                            )
                            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, readEnd)
                            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, PCM_SAMPLE_RATE)
                            putExtra(
                                RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING,
                                AudioFormat.ENCODING_PCM_16BIT
                            )
                        }
                        recognizer.startListening(intent)
                        cont.invokeOnCancellation {
                            runCatching { recognizer.cancel() }
                        }
                    }
                } catch (_: Throwable) {
                    null
                } finally {
                    writerJob.cancel()
                    runCatching { recognizer.destroy() }
                    runCatching { readEnd.close() }
                    runCatching { writeEnd.close() }
                }
            }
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
            .setMinFaceSize(0.08f)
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
                    val detectedFaces = try {
                        detectAllFacesInFrame(detector, frame)
                    } finally {
                        if (!frame.isRecycled) frame.recycle()
                    }
                    val primaryX = detectedFaces.maxByOrNull { it.areaFrac }?.centerX ?: 0.5f
                    samples += FaceSample(timeSec = timeSec, centerX = primaryX, faces = detectedFaces)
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

    private suspend fun detectAllFacesInFrame(
        detector: com.google.mlkit.vision.face.FaceDetector,
        bitmap: Bitmap
    ): List<DetectedFace> = suspendCancellableCoroutine { cont ->
        val inputImage = InputImage.fromBitmap(bitmap, 0)
        val frameArea = (bitmap.width * bitmap.height).coerceAtLeast(1).toFloat()
        detector.process(inputImage)
            .addOnSuccessListener { faces ->
                val list = faces
                    .filter { bitmap.width > 0 && bitmap.height > 0 }
                    .map { face ->
                        val box = face.boundingBox
                        val cx = (box.exactCenterX() / bitmap.width.toFloat()).coerceIn(0f, 1f)
                        val area = ((box.width().coerceAtLeast(1) * box.height().coerceAtLeast(1)).toFloat() / frameArea)
                            .coerceIn(0.001f, 1f)
                        DetectedFace(centerX = round2(cx.toDouble()).toFloat(), areaFrac = area)
                    }
                    .sortedBy { it.centerX }
                    .take(4)
                if (cont.isActive) cont.resume(list)
            }
            .addOnFailureListener {
                if (cont.isActive) cont.resume(emptyList())
            }
    }

    fun extractFineSpeechWindows(
        pcmBytes: ByteArray,
        sampleRateHz: Int = PCM_SAMPLE_RATE,
        windowMs: Int = 50
    ): List<TimeRangeSec> {
        val sampleCount = pcmBytes.size / 2
        val hopSamples = ((sampleRateHz * windowMs) / 1000).coerceAtLeast(160)
        if (sampleCount < hopSamples * 2) return emptyList()

        val shortBuffer = ByteBuffer.wrap(pcmBytes, 0, sampleCount * 2)
            .order(ByteOrder.LITTLE_ENDIAN)
            .asShortBuffer()
        val windowCount = sampleCount / hopSamples
        val rmsValues = FloatArray(windowCount)
        for (w in 0 until windowCount) {
            val base = w * hopSamples
            var sumSq = 0.0
            for (j in 0 until hopSamples) {
                val s = shortBuffer.get(base + j) / 32768.0
                sumSq += s * s
            }
            rmsValues[w] = sqrt(sumSq / hopSamples).toFloat()
        }

        val sortedRms = rmsValues.sortedArray()
        val noiseFloor = sortedRms[(sortedRms.size * 0.20f).toInt().coerceIn(0, sortedRms.lastIndex)]
        val peakRms = sortedRms[(sortedRms.size * 0.95f).toInt().coerceIn(0, sortedRms.lastIndex)]
        val enterThreshold = max(0.012f, noiseFloor * 2.2f + (peakRms - noiseFloor) * 0.14f)
        val exitThreshold = max(0.008f, enterThreshold * 0.65f)

        val rawRanges = mutableListOf<TimeRangeSec>()
        var inSpeech = false
        var startSec = 0.0
        val winSec = hopSamples.toDouble() / sampleRateHz.toDouble()

        for (w in 0 until windowCount) {
            val rms = rmsValues[w]
            if (!inSpeech && rms >= enterThreshold) {
                inSpeech = true
                startSec = max(0.0, w * winSec - 0.04)
            } else if (inSpeech && rms < exitThreshold) {
                val nextLoud = (w + 1 < windowCount && rmsValues[w + 1] >= exitThreshold) ||
                    (w + 2 < windowCount && rmsValues[w + 2] >= exitThreshold)
                if (!nextLoud) {
                    val endSec = (w + 1) * winSec + 0.05
                    if (endSec - startSec >= 0.15) {
                        rawRanges += TimeRangeSec(round2(startSec), round2(endSec))
                    }
                    inSpeech = false
                }
            }
        }
        if (inSpeech) {
            val endSec = windowCount * winSec
            if (endSec - startSec >= 0.15) {
                rawRanges += TimeRangeSec(round2(startSec), round2(endSec))
            }
        }

        val merged = mutableListOf<TimeRangeSec>()
        for (r in rawRanges) {
            val prev = merged.lastOrNull()
            if (prev != null && r.startSec - prev.endSec <= 0.18) {
                merged[merged.lastIndex] = prev.copy(endSec = max(prev.endSec, r.endSec))
            } else {
                merged += r
            }
        }
        return merged.take(300)
    }

    private fun round2(value: Double): Double =
        String.format(Locale.US, "%.2f", value).toDoubleOrNull() ?: value
}

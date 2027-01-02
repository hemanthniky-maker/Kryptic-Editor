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
import com.example.model.AiCaptionPlan
import com.example.model.AiMediaAnalysis
import com.example.model.AiMediaClipDigest
import com.example.model.AiProvider
import com.example.model.DetectedFace
import com.example.model.EditorClip
import com.example.model.EditorTextOverlay
import com.example.model.FaceSample
import com.example.model.TimeRangeSec
import com.example.util.KrypticDiagnostics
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
    private const val MAX_CLOUD_AUDIO_SECONDS = 300
    private const val MAX_LOCAL_PCM_SECONDS = 1800
    private const val MAX_AUDIO_MP3_BYTES = 8 * 1024 * 1024
    private const val MAX_BEATS_RETURNED = 160
    private const val MAX_FACE_SAMPLES = 240

    private val silenceStartRegex = Regex("""silence_start:\s*([0-9]+(?:\.[0-9]+)?)""")
    private val silenceEndRegex = Regex("""silence_end:\s*([0-9]+(?:\.[0-9]+)?)""")

    fun buildMp3ExtractionArgs(
        inputVideoPath: String,
        outputMp3Path: String,
        maxDurationSec: Int = MAX_CLOUD_AUDIO_SECONDS,
        startSec: Double = 0.0
    ): Array<String> = buildList {
        add("-hide_banner")
        add("-nostats")
        add("-y")
        add("-fflags")
        add("+genpts")
        add("-avoid_negative_ts")
        add("make_zero")
        if (startSec > 0.01) {
            add("-ss")
            add(String.format(Locale.US, "%.2f", startSec))
        }
        add("-i")
        add(inputVideoPath)
        add("-t")
        add(maxDurationSec.coerceIn(1, MAX_CLOUD_AUDIO_SECONDS).toString())
        add("-vn")
        add("-af")
        add("aresample=async=1:first_pts=0")
        add("-ac")
        add("1")
        add("-ar")
        add(PCM_SAMPLE_RATE.toString())
        add("-b:a")
        add("48k")
        add(outputMp3Path)
    }.toTypedArray()

    suspend fun extractMp3SliceBase64(
        context: Context,
        videoPath: String,
        startSec: Double,
        durationSec: Double,
        onSessionCreated: (Long) -> Unit = {}
    ): String? = withContext(Dispatchers.IO) {
        val tempDir = File(context.cacheDir, "ai_slice_${UUID.randomUUID().toString().take(8)}")
        tempDir.mkdirs()
        try {
            val mp3File = File(tempDir, "slice.mp3")
            val windowSec = ceil(durationSec.coerceIn(1.0, MAX_CLOUD_AUDIO_SECONDS.toDouble())).toInt()
            val args = buildMp3ExtractionArgs(
                inputVideoPath = videoPath,
                outputMp3Path = mp3File.absolutePath,
                maxDurationSec = windowSec,
                startSec = startSec.coerceAtLeast(0.0)
            )
            val run = MediaProcessor.executeCommand(
                arguments = args,
                expectedDurationMs = (windowSec * 1000L),
                onSessionCreated = onSessionCreated
            )
            if (run.cancelled) throw kotlinx.coroutines.CancellationException("Analysis cancelled")
            if (run.succeeded && mp3File.exists() && mp3File.length() in 1L..MAX_AUDIO_MP3_BYTES.toLong()) {
                Base64.encodeToString(mp3File.readBytes(), Base64.NO_WRAP)
            } else {
                KrypticDiagnostics.log(
                    category = "ai_analyzer",
                    action = "mp3_slice_failed",
                    details = "startSec=${round2(startSec)}, winSec=$windowSec, ok=${run.succeeded}, bytes=${mp3File.length()}"
                )
                null
            }
        } finally {
            runCatching { tempDir.deleteRecursively() }
        }
    }

    /**
     * Probes the container-level delta (`audioStream.start_time - videoStream.start_time`) in seconds
     * so extracted audio cues stay locked to the video timeline even when audio has an edit-list delay.
     */
    fun probeAudioStartOffsetSec(videoPath: String): Double {
        if (videoPath.isBlank()) return 0.0
        return runCatching {
            val info = com.arthenica.ffmpegkit.FFprobeKit.getMediaInformation(videoPath)?.mediaInformation
                ?: return@runCatching 0.0
            val streams = info.streams ?: return@runCatching 0.0
            val videoStart = streams.firstOrNull { it.type.equals("video", ignoreCase = true) }
                ?.allProperties?.optString("start_time")?.toDoubleOrNull() ?: 0.0
            val audioStart = streams.firstOrNull { it.type.equals("audio", ignoreCase = true) }
                ?.allProperties?.optString("start_time")?.toDoubleOrNull() ?: return@runCatching 0.0
            val delta = audioStart - videoStart
            if (delta.isFinite()) delta.coerceIn(-2.0, 2.0) else 0.0
        }.getOrDefault(0.0)
    }

    /**
     * Extracts speech vs. silence ranges, compact MP3/transcript audio context,
     * music beat timestamps, and multi-face X positions.
     * When [fastSubtitleMode] is true, skips silencedetect, beat detection, and the 240-frame ML Kit
     * face scan so cloud subtitle generation finishes dramatically faster.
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
        fastSubtitleMode: Boolean = false,
        onSessionCreated: (Long) -> Unit = {},
        onProgress: (Float, String) -> Unit = { _, _ -> }
    ): AiMediaAnalysis = withContext(Dispatchers.IO) {
        val durationSec = (durationMs.coerceAtLeast(300L) / 1000.0)
        val audioOffsetSec = if (hasAudio) probeAudioStartOffsetSec(videoPath) else 0.0
        val tempDir = File(context.cacheDir, "ai_analyze_${UUID.randomUUID().toString().take(8)}")
        tempDir.mkdirs()

        try {
            if (fastSubtitleMode) {
                val maxSec = min(MAX_CLOUD_AUDIO_SECONDS, max(1, ceil(durationSec).toInt()))
                var videoPcmBytes: ByteArray? = null
                var fineSpeechWindows: List<TimeRangeSec> = emptyList()
                var audioMp3Base64: String? = null
                var audioMp3Bytes: ByteArray? = null

                if (hasAudio && !skipAudioExtraction && provider.supportsAudioUpload) {
                    onProgress(0.18f, "Extracting speech audio…")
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
                    } else {
                        KrypticDiagnostics.log(
                            category = "ai_analyzer",
                            action = "fast_mp3_extract_failed",
                            details = "provider=${provider.id}, durationMs=$durationMs, maxSec=$maxSec, ok=${mp3Run.succeeded}, bytes=${mp3File.length()}"
                        )
                    }
                    runCatching { mp3File.delete() }

                    coroutineContext.ensureActive()
                    // Light PCM extraction solely for pause-aware speech window alignment & silent-clip skip
                    onProgress(0.36f, "Mapping speech timing…")
                    val pcm = extractMonoPcmBytes(
                        videoPath = videoPath,
                        tempDir = tempDir,
                        maxSec = maxSec,
                        onSessionCreated = onSessionCreated
                    )
                    if (pcm != null && pcm.isNotEmpty()) {
                        videoPcmBytes = pcm
                        fineSpeechWindows = extractFineSpeechWindows(pcm, PCM_SAMPLE_RATE)
                    }
                }

                val fastRms = videoPcmBytes?.takeIf { it.isNotEmpty() }?.let {
                    round2(WhisperAudioFrontend.computeRmsDbfsFromPcm(it))
                }
                val fastTruncated = ceil(durationSec).toInt() > MAX_CLOUD_AUDIO_SECONDS
                KrypticDiagnostics.log(
                    category = "ai_analyzer",
                    action = "analyze_fast_complete",
                    details = "durationMs=$durationMs, maxSec=$maxSec, truncated=$fastTruncated, " +
                        "audioStartOffsetSec=${round2(audioOffsetSec)}, silences=0, speech=0, " +
                        "fineSpeech=${fineSpeechWindows.size}, beats=0, faces=0, speakers=1, rmsDbfs=$fastRms, isNonDialogue=${fineSpeechWindows.isEmpty()}"
                )
                return@withContext AiMediaAnalysis(
                    durationSec = durationSec,
                    width = width.coerceAtLeast(240),
                    height = height.coerceAtLeast(240),
                    hasAudio = hasAudio,
                    silenceRanges = emptyList(),
                    speechRanges = fineSpeechWindows,
                    beatTimestampsSec = emptyList(),
                    faceSamples = emptyList(),
                    audioMp3Base64 = audioMp3Base64,
                    audioMp3Bytes = audioMp3Bytes,
                    spokenTranscript = null,
                    fineSpeechWindows = fineSpeechWindows,
                    detectedSpeakerCount = 1,
                    rawPcmBytes = videoPcmBytes,
                    pcmSampleRateHz = PCM_SAMPLE_RATE,
                    videoPath = videoPath,
                    audioStartOffsetSec = audioOffsetSec
                )
            }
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
                if (!result.succeeded) {
                    KrypticDiagnostics.log(
                        category = "ai_analyzer",
                        action = "silencedetect_failed",
                        details = "durationMs=$durationMs, err=${result.logs.takeLast(120).replace('\n', ' ')}"
                    )
                }
                parseSilenceRanges(result.logs, durationSec)
            } else {
                emptyList<TimeRangeSec>() to emptyList()
            }

            coroutineContext.ensureActive()

            val maxSec = min(MAX_CLOUD_AUDIO_SECONDS, max(1, ceil(durationSec).toInt()))
            val cloudAudioTruncated = ceil(durationSec).toInt() > MAX_CLOUD_AUDIO_SECONDS
            if (cloudAudioTruncated) {
                KrypticDiagnostics.log(
                    category = "ai_analyzer",
                    action = "audio_capped",
                    details = "durationMs=$durationMs, cappedMaxSec=$maxSec, limit=$MAX_CLOUD_AUDIO_SECONDS"
                )
            }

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
                    KrypticDiagnostics.log(
                        category = "ai_analyzer",
                        action = "beat_pcm_extract_failed",
                        details = "durationMs=$durationMs, maxSec=$maxSec, isMusic=${beatSourcePath == musicPath}"
                    )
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
                    } else {
                        KrypticDiagnostics.log(
                            category = "ai_analyzer",
                            action = "mp3_extract_failed",
                            details = "provider=${provider.id}, durationMs=$durationMs, maxSec=$maxSec, ok=${mp3Run.succeeded}, bytes=${mp3File.length()}"
                        )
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
                        spokenTranscript = transcribeSpeechFromPcm(
                            context = context,
                            pcmBytes = pcmForSpeech,
                            speechRanges = speechRanges
                        )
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
            val rmsDbfs = videoPcmBytes?.takeIf { it.isNotEmpty() }?.let {
                round2(WhisperAudioFrontend.computeRmsDbfsFromPcm(it))
            }
            val isNonDialogue = hasAudio && speechRanges.isEmpty() && fineSpeechWindows.isEmpty() && (rmsDbfs == null || rmsDbfs < -48.0)

            KrypticDiagnostics.log(
                category = "ai_analyzer",
                action = "analyze_complete",
                details = "durationMs=$durationMs, maxSec=$maxSec, truncated=$cloudAudioTruncated, " +
                    "audioStartOffsetSec=${round2(audioOffsetSec)}, silences=${silenceRanges.size}, " +
                    "speech=${speechRanges.size}, fineSpeech=${fineSpeechWindows.size}, beats=${beats.size}, " +
                    "faces=${faceSamples.size}, detectedSpeakerCount=$maxVisibleFaces, rmsDbfs=$rmsDbfs, isNonDialogue=$isNonDialogue"
            )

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
                detectedSpeakerCount = maxVisibleFaces,
                rawPcmBytes = videoPcmBytes,
                pcmSampleRateHz = PCM_SAMPLE_RATE,
                videoPath = videoPath,
                audioStartOffsetSec = audioOffsetSec
            )
        } finally {
            runCatching { tempDir.deleteRecursively() }
        }
    }

    suspend fun extractMonoPcmForClip(
        context: Context,
        videoPath: String,
        durationMs: Long,
        onSessionCreated: (Long) -> Unit = {}
    ): ByteArray? = withContext(Dispatchers.IO) {
        val tempDir = File(context.cacheDir, "ai_pcm_${UUID.randomUUID().toString().take(8)}")
        tempDir.mkdirs()
        try {
            val maxSec = min(MAX_LOCAL_PCM_SECONDS, max(1, ceil(durationMs.coerceAtLeast(300L) / 1000.0).toInt()))
            extractMonoPcmBytes(videoPath, tempDir, maxSec, onSessionCreated)
        } finally {
            runCatching { tempDir.deleteRecursively() }
        }
    }

    /**
     * Derives silence gaps (>= [minSilenceSec]) across [0.0, durationSec] from active speech windows
     * so per-clip multi-clip analysis gets accurate pause timestamps with zero extra FFmpeg passes.
     */
    fun deriveSilenceRangesFromSpeechWindows(
        speechWindows: List<TimeRangeSec>,
        durationSec: Double,
        minSilenceSec: Double = 0.35
    ): List<TimeRangeSec> {
        val safeDur = durationSec.coerceAtLeast(0.0)
        if (safeDur <= 0.0) return emptyList()
        if (speechWindows.isEmpty()) {
            return if (safeDur >= minSilenceSec) listOf(TimeRangeSec(0.0, round2(safeDur))) else emptyList()
        }
        val sorted = speechWindows
            .filter { it.endSec > it.startSec }
            .sortedBy { it.startSec }
        val silences = mutableListOf<TimeRangeSec>()
        var cursor = 0.0
        for (w in sorted) {
            val ws = w.startSec.coerceIn(0.0, safeDur)
            val we = w.endSec.coerceIn(ws, safeDur)
            if (ws - cursor >= minSilenceSec) {
                silences += TimeRangeSec(round2(cursor), round2(ws))
            }
            cursor = max(cursor, we)
        }
        if (safeDur - cursor >= minSilenceSec) {
            silences += TimeRangeSec(round2(cursor), round2(safeDur))
        }
        return silences
    }

    /**
     * Scans ALL clips on the timeline (reusing cached SRT, silences, speech windows, beats,
     * loudness, audio offset, and face data) so the AI Director sees accurate per-clip
     * editing metadata for every clip on a multi-clip project.
     */
    suspend fun buildProjectMediaDigest(
        context: Context,
        clips: List<EditorClip>,
        existingProjectSubtitles: List<EditorTextOverlay> = emptyList(),
        onSessionCreated: (Long) -> Unit = {},
        onProgress: (Float, String) -> Unit = { _, _ -> }
    ): List<AiMediaClipDigest> = withContext(Dispatchers.IO) {
        if (clips.isEmpty()) return@withContext emptyList()
        val sorted = clips.sortedBy { it.timelineStartMs }
        sorted.mapIndexed { idx, clip ->
            coroutineContext.ensureActive()
            onProgress(
                ((idx.toFloat()) / sorted.size.toFloat()).coerceIn(0f, 1f),
                "Scanning clip ${idx + 1}/${sorted.size}: ${clip.displayName.take(18)}…"
            )
            if (clip.isImage) {
                return@mapIndexed AiMediaClipDigest(
                    clipId = clip.id,
                    displayName = clip.displayName,
                    timelineStartSec = round2(clip.timelineStartMs / 1000.0),
                    timelineEndSec = round2(clip.timelineEndMs / 1000.0),
                    durationSec = round2(clip.effectiveDurationMs / 1000.0),
                    hasAudio = false,
                    isMuted = true,
                    shotSummary = "Still image",
                    sourceUriString = clip.sourceUriString,
                    trimStartSec = round2(clip.trimStartMs / 1000.0),
                    trimEndSec = round2(clip.trimEndMs / 1000.0)
                )
            }
            val srcDurSec = (clip.sourceDurationMs.coerceAtLeast(300L) / 1000.0)
            val sig = AiTranscriptCache.computeMediaSignature(clip.effectivePlaybackPath, clip.sourceDurationMs)
            val cachedSrt = AiTranscriptCache.loadCachedSrtBySignature(context, sig)
            var features = AiTranscriptCache.loadCachedMediaFeatures(context, sig)
            var computedShotSummary = features?.shotSummary.orEmpty()
            var sampledFaces: List<FaceSample> = features?.faceSamples.orEmpty()
            var clipAudioOffset = features?.audioStartOffsetSec ?: 0.0
            val needsAudioScan = clip.hasAudio && (
                features == null ||
                    (features.speechRanges.isEmpty() && features.fineSpeechWindows.isEmpty() && features.isNonDialogue != true) ||
                    (features.silenceRanges.isEmpty() && features.beatTimestampsSec.isEmpty() && features.isNonDialogue != true)
                )
            if (needsAudioScan) {
                val digestMaxMs = clip.sourceDurationMs.coerceAtMost(180_000L)
                if (clip.sourceDurationMs > 180_000L) {
                    KrypticDiagnostics.log(
                        category = "ai_analyzer",
                        action = "digest_audio_capped",
                        details = "clipIdx=$idx, durationMs=${clip.sourceDurationMs}, cappedMaxSec=180"
                    )
                }
                val pcm = extractMonoPcmForClip(
                    context = context,
                    videoPath = clip.effectivePlaybackPath,
                    durationMs = digestMaxMs,
                    onSessionCreated = onSessionCreated
                )
                if (pcm != null && pcm.isNotEmpty()) {
                    val rmsDb = WhisperAudioFrontend.computeRmsDbfsFromPcm(pcm)
                    val fineSpeech = extractFineSpeechWindows(pcm, PCM_SAMPLE_RATE)
                    val derivedSilences = features?.silenceRanges?.takeIf { it.isNotEmpty() }
                        ?: deriveSilenceRangesFromSpeechWindows(fineSpeech, srcDurSec)
                    val derivedBeats = features?.beatTimestampsSec?.takeIf { it.isNotEmpty() }
                        ?: detectBeatsFromPcm(pcm, sampleRateHz = PCM_SAMPLE_RATE)
                    val digestFaces = if (sampledFaces.isEmpty()) {
                        detectFaceCenters(
                            videoPath = clip.effectivePlaybackPath,
                            durationMs = clip.sourceDurationMs,
                            maxSamples = 12,
                            onProgress = {}
                        )
                    } else {
                        sampledFaces
                    }
                    sampledFaces = digestFaces
                    if (computedShotSummary.isBlank()) {
                        computedShotSummary = summarizeClipVisuals(clip, digestFaces)
                    }
                    if (kotlin.math.abs(clipAudioOffset) < 0.001) {
                        clipAudioOffset = probeAudioStartOffsetSec(clip.effectivePlaybackPath)
                    }
                    val tmpAnalysis = AiMediaAnalysis(
                        durationSec = srcDurSec,
                        width = clip.width.coerceAtLeast(240),
                        height = clip.height.coerceAtLeast(240),
                        hasAudio = clip.hasAudio,
                        silenceRanges = derivedSilences,
                        speechRanges = features?.speechRanges?.takeIf { it.isNotEmpty() } ?: fineSpeech,
                        beatTimestampsSec = derivedBeats,
                        faceSamples = digestFaces,
                        fineSpeechWindows = fineSpeech,
                        audioStartOffsetSec = clipAudioOffset
                    )
                    AiTranscriptCache.saveCachedMediaFeatures(
                        context = context,
                        signature = sig,
                        analysis = tmpAnalysis,
                        rmsDbfs = rmsDb,
                        shotSummary = computedShotSummary
                    )
                    features = AiTranscriptCache.loadCachedMediaFeatures(context, sig)
                }
            }
            if (sampledFaces.isEmpty() || computedShotSummary.isBlank()) {
                val visualSamples = if (sampledFaces.isEmpty()) {
                    detectFaceCenters(
                        videoPath = clip.effectivePlaybackPath,
                        durationMs = clip.sourceDurationMs,
                        maxSamples = 8,
                        onProgress = {}
                    )
                } else sampledFaces
                sampledFaces = visualSamples
                if (computedShotSummary.isBlank()) {
                    computedShotSummary = summarizeClipVisuals(clip, visualSamples)
                }
            }
            val speechRanges = features?.speechRanges?.ifEmpty { features.fineSpeechWindows } ?: emptyList()
            val silenceRanges = features?.silenceRanges?.takeIf { it.isNotEmpty() }
                ?: if (clip.hasAudio && speechRanges.isNotEmpty()) {
                    deriveSilenceRangesFromSpeechWindows(speechRanges, srcDurSec)
                } else {
                    emptyList()
                }
            val beatTimestamps = features?.beatTimestampsSec.orEmpty()
            val primaryFaceSample = sampledFaces.maxByOrNull { it.faces.size }

            // Per-clip subtitle cues: prefer cached SRT (source seconds); else map overlapping existing timeline subtitles into source seconds
            val clipSubtitleCues: List<AiCaptionPlan> = if (cachedSrt != null && cachedSrt.cues.isNotEmpty()) {
                cachedSrt.cues.take(40).map { cue ->
                    AiCaptionPlan(
                        startSec = round2(cue.startMs / 1000.0),
                        endSec = round2(cue.endMs / 1000.0),
                        text = cue.text,
                        speaker = cue.speakerId.coerceIn(1, 6)
                    )
                }
            } else if (existingProjectSubtitles.isNotEmpty()) {
                val spd = clip.speed.coerceIn(0.25f, 4f)
                existingProjectSubtitles
                    .filter { it.isSubtitle && it.text.isNotBlank() && it.endMs > clip.timelineStartMs && it.startMs < clip.timelineEndMs }
                    .sortedBy { it.startMs }
                    .take(40)
                    .mapNotNull { ov ->
                        val ovStart = maxOf(ov.startMs, clip.timelineStartMs)
                        val ovEnd = minOf(ov.endMs, clip.timelineEndMs)
                        if (ovEnd - ovStart < 100L) return@mapNotNull null
                        val srcStartSec = (clip.trimStartMs + ((ovStart - clip.timelineStartMs) * spd)) / 1000.0
                        val srcEndSec = (clip.trimStartMs + ((ovEnd - clip.timelineStartMs) * spd)) / 1000.0
                        AiCaptionPlan(
                            startSec = round2(srcStartSec.coerceIn(0.0, srcDurSec)),
                            endSec = round2(srcEndSec.coerceIn(srcStartSec + 0.08, srcDurSec)),
                            text = ov.text.replace('\n', ' ').trim(),
                            speaker = ov.speakerId.coerceIn(1, 6)
                        )
                    }
            } else {
                emptyList()
            }

            val hasSpeechFromSrt = clipSubtitleCues.isNotEmpty()
            val isLikelyDialogue = hasSpeechFromSrt ||
                (features?.isNonDialogue != true && clip.hasAudio && !clip.muted && speechRanges.isNotEmpty() && (features?.rmsDbfs ?: -20.0) > -42.0)

            KrypticDiagnostics.log(
                category = "ai_analyzer",
                action = "digest_clip_stats",
                details = "clipIdx=$idx, durationMs=${clip.sourceDurationMs}, " +
                    "audioStartOffsetSec=${round2(clipAudioOffset)}, silences=${silenceRanges.size}, " +
                    "speech=${speechRanges.size}, fineSpeech=${features?.fineSpeechWindows?.size ?: 0}, " +
                    "beats=${beatTimestamps.size}, faces=${sampledFaces.size}, " +
                    "detectedSpeakerCount=${primaryFaceSample?.faces?.size?.coerceAtLeast(1) ?: 1}, " +
                    "rmsDbfs=${features?.rmsDbfs?.let { round2(it) }}, isNonDialogue=${features?.isNonDialogue == true}, cachedSrt=${cachedSrt != null}"
            )

            AiMediaClipDigest(
                clipId = clip.id,
                displayName = clip.displayName,
                timelineStartSec = round2(clip.timelineStartMs / 1000.0),
                timelineEndSec = round2(clip.timelineEndMs / 1000.0),
                durationSec = round2(clip.effectiveDurationMs / 1000.0),
                hasAudio = clip.hasAudio,
                isMuted = clip.muted,
                rmsDbfs = features?.rmsDbfs?.let { round2(it) },
                speechRangeCount = speechRanges.size,
                firstSpeechSec = speechRanges.minByOrNull { it.startSec }?.startSec?.let { round2(it) },
                transcriptSnippet = clipSubtitleCues.take(3).joinToString(" ") { it.text }.take(140),
                faceCount = primaryFaceSample?.faces?.size ?: 0,
                primaryFaceX = primaryFaceSample?.centerX ?: 0.5f,
                primaryFaceY = primaryFaceSample?.centerY ?: 0.5f,
                faceSamples = sampledFaces.take(16),
                shotSummary = computedShotSummary,
                isDialogueClip = isLikelyDialogue,
                sourceUriString = clip.sourceUriString,
                trimStartSec = round2(clip.trimStartMs / 1000.0),
                trimEndSec = round2(clip.trimEndMs / 1000.0),
                silenceRanges = silenceRanges.take(24),
                speechRanges = speechRanges.take(24),
                beatTimestampsSec = beatTimestamps.take(32),
                subtitleCues = clipSubtitleCues,
                audioStartOffsetSec = clipAudioOffset
            )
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
            KrypticDiagnostics.log(
                category = "ai_analyzer",
                action = "pcm_extract_failed",
                details = "maxSec=$maxSec, ok=${run.succeeded}, bytes=${pcmFile.length()}"
            )
            null
        }
    }

    /**
     * Streams 16kHz 16-bit mono PCM bytes through Android 13+ EXTRA_AUDIO_SOURCE pipe
     * without requiring microphone permissions. Seeks into active speech windows so
     * late-onset dialogue (0:10+) is captured cleanly. Returns null cleanly when unsupported.
     */
    private suspend fun transcribeSpeechFromPcm(
        context: Context,
        pcmBytes: ByteArray,
        speechRanges: List<TimeRangeSec> = emptyList()
    ): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || pcmBytes.isEmpty()) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                KrypticDiagnostics.log("ai_analyzer", "speech_recognizer_unsupported", "sdk=${Build.VERSION.SDK_INT}")
            }
            return null
        }
        val (slicedPcm, _) = WhisperAudioFrontend.slicePcmForSpeechRanges(
            pcmBytes = pcmBytes,
            speechRanges = speechRanges,
            sampleRateHz = PCM_SAMPLE_RATE,
            maxDurationSec = 45.0
        )
        if (slicedPcm.isEmpty()) return null

        val result = withTimeoutOrNull(12_000L) {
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
                    KrypticDiagnostics.log("ai_analyzer", "speech_recognizer_unavailable", "sdk=${Build.VERSION.SDK_INT}")
                    runCatching { readEnd.close() }
                    runCatching { writeEnd.close() }
                    return@withContext null
                }

                val writerJob = launch(Dispatchers.IO) {
                    runCatching {
                        ParcelFileDescriptor.AutoCloseOutputStream(writeEnd).use { out ->
                            out.write(slicedPcm, 0, slicedPcm.size)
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
                                KrypticDiagnostics.log("ai_analyzer", "speech_recognizer_error", "code=$error")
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
                } catch (t: Throwable) {
                    KrypticDiagnostics.logError("ai_analyzer", "speech_recognizer_exception", t)
                    null
                } finally {
                    writerJob.cancel()
                    runCatching { recognizer.destroy() }
                    runCatching { readEnd.close() }
                    runCatching { writeEnd.close() }
                }
            }
        }
        if (result == null) {
            KrypticDiagnostics.log("ai_analyzer", "speech_recognizer_empty_or_timeout", "bytes=${slicedPcm.size}")
        }
        return result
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
        maxSamples: Int = MAX_FACE_SAMPLES,
        onProgress: (Float) -> Unit
    ): List<FaceSample> {
        val totalSec = max(1, ceil(durationMs / 1000.0).toInt())
        val safeMaxSamples = maxSamples.coerceIn(1, MAX_FACE_SAMPLES)
        val stepSec = max(1.0, totalSec.toDouble() / safeMaxSamples.toDouble())
        val sampleTimesSec = buildList {
            var t = 0.0
            val maxT = (durationMs / 1000.0).coerceAtLeast(0.0)
            while (t <= maxT && size < safeMaxSamples) {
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

        var failedFrames = 0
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
                    val primary = detectedFaces.maxByOrNull { it.areaFrac }
                    samples += FaceSample(
                        timeSec = timeSec,
                        centerX = primary?.centerX ?: 0.5f,
                        centerY = primary?.centerY ?: 0.5f,
                        faces = detectedFaces
                    )
                } else {
                    failedFrames++
                    samples += FaceSample(timeSec = timeSec, centerX = 0.5f, centerY = 0.5f)
                }
                onProgress((idx + 1).toFloat() / sampleTimesSec.size.toFloat())
            }
            if (failedFrames > 0) {
                KrypticDiagnostics.log(
                    category = "ai_analyzer",
                    action = "frame_extract_partial_failure",
                    details = "failed=$failedFrames/${sampleTimesSec.size}, durationMs=$durationMs"
                )
            }
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            KrypticDiagnostics.logError("ai_analyzer", "face_scan_failed", t, "durationMs=$durationMs")
            if (samples.isEmpty()) {
                samples += FaceSample(timeSec = 0.0, centerX = 0.5f, centerY = 0.5f)
            }
        } finally {
            runCatching { detector.close() }
            runCatching { retriever.release() }
        }

        return samples
    }

    private fun summarizeClipVisuals(clip: EditorClip, faceSamples: List<FaceSample>): String {
        val orientation = when {
            clip.width > clip.height * 1.15 -> "landscape"
            clip.height > clip.width * 1.15 -> "portrait"
            else -> "square"
        }
        val maxFaces = faceSamples.maxOfOrNull { it.faces.size } ?: 0
        val faceDesc = when {
            maxFaces >= 2 -> "${maxFaces} faces"
            maxFaces == 1 -> "1 face"
            else -> "no faces (B-roll/scenic)"
        }
        val retriever = MediaMetadataRetriever()
        val lumaMotion = runCatching {
            retriever.setDataSource(clip.effectivePlaybackPath)
            val durUs = (clip.sourceDurationMs.coerceAtLeast(300L) * 1000L)
            val f1 = extractScaledFrame(retriever, (durUs * 0.25).toLong(), maxWidth = 120)
            val f2 = extractScaledFrame(retriever, (durUs * 0.75).toLong(), maxWidth = 120)
            try {
                if (f1 != null && f2 != null) {
                    val l1 = computeAvgLuma(f1)
                    val l2 = computeAvgLuma(f2)
                    val avgLuma = (l1 + l2) * 0.5f
                    val brightness = when {
                        avgLuma < 0.28f -> "dark"
                        avgLuma > 0.72f -> "bright"
                        else -> "balanced"
                    }
                    val delta = computeFrameDiff(f1, f2)
                    val motion = when {
                        delta > 0.16f -> "high-motion"
                        delta > 0.06f -> "moderate-motion"
                        else -> "static"
                    }
                    "$brightness, $motion"
                } else ""
            } finally {
                f1?.let { if (!it.isRecycled) it.recycle() }
                f2?.let { if (!it.isRecycled) it.recycle() }
            }
        }.getOrDefault("")
        runCatching { retriever.release() }
        return listOf(orientation, faceDesc, lumaMotion).filter { it.isNotBlank() }.joinToString(", ")
    }

    private fun computeAvgLuma(bitmap: Bitmap): Float {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return 0.5f
        val stepX = max(1, w / 24)
        val stepY = max(1, h / 24)
        var sum = 0.0
        var count = 0
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val px = bitmap.getPixel(x, y)
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                sum += (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
                count++
                x += stepX
            }
            y += stepY
        }
        return if (count > 0) (sum / count).toFloat() else 0.5f
    }

    private fun computeFrameDiff(a: Bitmap, b: Bitmap): Float {
        val w = min(a.width, b.width)
        val h = min(a.height, b.height)
        if (w <= 0 || h <= 0) return 0f
        val stepX = max(1, w / 24)
        val stepY = max(1, h / 24)
        var diffSum = 0.0
        var count = 0
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val pa = a.getPixel(x, y)
                val pb = b.getPixel(x, y)
                val dr = kotlin.math.abs(((pa shr 16) and 0xFF) - ((pb shr 16) and 0xFF))
                val dg = kotlin.math.abs(((pa shr 8) and 0xFF) - ((pb shr 8) and 0xFF))
                val db = kotlin.math.abs((pa and 0xFF) - (pb and 0xFF))
                diffSum += (dr + dg + db) / (3.0 * 255.0)
                count++
                x += stepX
            }
            y += stepY
        }
        return if (count > 0) (diffSum / count).toFloat() else 0f
    }

    private fun extractScaledFrame(
        retriever: MediaMetadataRetriever,
        timeUs: Long,
        maxWidth: Int
    ): Bitmap? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            retriever.getScaledFrameAtTime(
                timeUs,
                MediaMetadataRetriever.OPTION_CLOSEST,
                maxWidth,
                maxWidth
            ) ?: retriever.getScaledFrameAtTime(
                timeUs,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                maxWidth,
                maxWidth
            )
        } else {
            val raw = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                ?: retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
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
                        val cy = (box.exactCenterY() / bitmap.height.toFloat()).coerceIn(0f, 1f)
                        val area = ((box.width().coerceAtLeast(1) * box.height().coerceAtLeast(1)).toFloat() / frameArea)
                            .coerceIn(0.001f, 1f)
                        DetectedFace(
                            centerX = round2(cx.toDouble()).toFloat(),
                            centerY = round2(cy.toDouble()).toFloat(),
                            areaFrac = area
                        )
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

    /**
     * Deterministic on-device multi-speaker clustering using fundamental voice pitch (F0),
     * spectral brightness (zero-crossing rate), pause gaps, and optional ML Kit face-side cuts.
     * Never requires extra API calls or network bandwidth, making it reliable across all providers.
     */
    fun clusterSpeakersByVoice(
        cues: List<AiCaptionPlan>,
        pcmBytes: ByteArray?,
        sampleRateHz: Int = PCM_SAMPLE_RATE,
        faceSamples: List<FaceSample> = emptyList()
    ): List<AiCaptionPlan> {
        if (cues.size < 2) return cues

        data class CueAcousticFeatures(
            val idx: Int,
            val pitchNorm: Double,
            val zcrNorm: Double,
            val pitchHz: Double,
            val faceX: Float?,
            val hasVoice: Boolean
        )

        val sampleCount = (pcmBytes?.size ?: 0) / 2
        val samples = if (pcmBytes != null && sampleCount > 0 && sampleRateHz >= 8000) {
            val sb = ByteBuffer.wrap(pcmBytes, 0, sampleCount * 2)
                .order(ByteOrder.LITTLE_ENDIAN)
                .asShortBuffer()
            FloatArray(sampleCount) { i -> sb.get(i) / 32768f }
        } else null

        val singleFaces = faceSamples.filter { it.faces.size == 1 }
        val faceXs = singleFaces.map { it.centerX }
        val hasClearFaceFlip = singleFaces.size >= 2 &&
            ((faceXs.maxOrNull() ?: 0.5f) - (faceXs.minOrNull() ?: 0.5f)) >= 0.24f
        val faceMidpoint = if (hasClearFaceFlip) {
            ((faceXs.minOrNull() ?: 0.5f) + (faceXs.maxOrNull() ?: 0.5f)) / 2f
        } else 0.5f

        val features = cues.mapIndexed { idx, cue ->
            val midTime = (cue.startSec + cue.endSec) * 0.5
            val nearFace = if (hasClearFaceFlip) {
                singleFaces.minByOrNull { kotlin.math.abs(it.timeSec - midTime) }?.centerX
            } else null

            if (samples == null) {
                return@mapIndexed CueAcousticFeatures(
                    idx = idx,
                    pitchNorm = 0.5,
                    zcrNorm = 0.5,
                    pitchHz = 0.0,
                    faceX = nearFace,
                    hasVoice = false
                )
            }

            val sIdx = (cue.startSec * sampleRateHz).toInt().coerceIn(0, (samples.size - 1).coerceAtLeast(0))
            val eIdx = (cue.endSec * sampleRateHz).toInt().coerceIn(sIdx, samples.size)
            // Use a 40ms analysis frame so after subtracting maxLag (~13.3ms at 75Hz),
            // acLen stays >= 26.7ms for reliable F0 autocorrelation across low voices.
            val frameLen = (sampleRateHz * 0.040).toInt().coerceAtLeast(320)
            val hopLen = (frameLen / 2).coerceAtLeast(160)
            if (eIdx - sIdx < frameLen) {
                return@mapIndexed CueAcousticFeatures(idx, 0.5, 0.5, 0.0, nearFace, false)
            }

            val minLag = (sampleRateHz / 320.0).toInt().coerceAtLeast(20)
            val maxLag = (sampleRateHz / 75.0).toInt().coerceAtLeast(minLag + 4)
            val pitches = mutableListOf<Double>()
            val zcrs = mutableListOf<Double>()

            var pos = sIdx
            while (pos + frameLen <= eIdx) {
                var energy = 0.0
                var zc = 0
                for (j in 0 until frameLen) {
                    val v = samples[pos + j]
                    energy += v * v
                    if (j > 0 && ((v >= 0f && samples[pos + j - 1] < 0f) || (v < 0f && samples[pos + j - 1] >= 0f))) {
                        zc++
                    }
                }
                val rms = sqrt(energy / frameLen)
                if (rms >= 0.015) {
                    zcrs += zc.toDouble() / frameLen.toDouble()
                    var bestLag = -1
                    var bestCorr = 0.0
                    var zeroLag = 0.0
                    val acLen = frameLen - maxLag
                    if (acLen > 64) {
                        for (j in 0 until acLen) {
                            val v = samples[pos + j].toDouble()
                            zeroLag += v * v
                        }
                        if (zeroLag > 1e-6) {
                            val maxLoopLag = min(maxLag, frameLen - 32)
                            val corrVals = DoubleArray(maxLoopLag + 1)
                            for (lag in minLag..maxLoopLag) {
                                var num = 0.0
                                var lagSq = 0.0
                                for (j in 0 until acLen) {
                                    val a = samples[pos + j].toDouble()
                                    val b = samples[pos + j + lag].toDouble()
                                    num += a * b
                                    lagSq += b * b
                                }
                                val norm = num / sqrt(zeroLag * lagSq + 1e-9)
                                corrVals[lag] = norm
                                if (norm > bestCorr) {
                                    bestCorr = norm
                                    bestLag = lag
                                }
                            }
                            if (bestCorr >= 0.42) {
                                val cutoff = bestCorr * 0.94
                                for (lag in minLag..maxLoopLag) {
                                    val cur = corrVals[lag]
                                    val prev = if (lag > minLag) corrVals[lag - 1] else cur
                                    val next = if (lag < maxLoopLag) corrVals[lag + 1] else cur
                                    if (cur >= cutoff && cur >= prev && cur >= next) {
                                        bestLag = lag
                                        break
                                    }
                                }
                                if (bestLag > 0) {
                                    pitches += sampleRateHz.toDouble() / bestLag.toDouble()
                                }
                            }
                        }
                    }
                }
                pos += hopLen
            }

            if (pitches.isEmpty() && zcrs.isEmpty()) {
                CueAcousticFeatures(idx, 0.5, 0.5, 0.0, nearFace, false)
            } else {
                val sortedP = pitches.sorted()
                val medPitch = if (sortedP.isNotEmpty()) sortedP[sortedP.size / 2] else 145.0
                val meanZcr = if (zcrs.isNotEmpty()) zcrs.average() else 0.08
                CueAcousticFeatures(
                    idx = idx,
                    pitchNorm = ((medPitch - 75.0) / 225.0).coerceIn(0.0, 1.0),
                    zcrNorm = (meanZcr / 0.25).coerceIn(0.0, 1.0),
                    pitchHz = medPitch,
                    faceX = nearFace,
                    hasVoice = pitches.isNotEmpty()
                )
            }
        }

        val voiced = features.filter { it.hasVoice }
        val scores = voiced.map { it.pitchNorm * 0.72 + it.zcrNorm * 0.28 }.sorted()
        val hasAcousticSplit = if (scores.size >= 4) {
            val lowScore = scores[(scores.size * 0.15).toInt().coerceIn(0, scores.lastIndex)]
            val highScore = scores[(scores.size * 0.85).toInt().coerceIn(0, scores.lastIndex)]
            val pitchesSorted = voiced.map { it.pitchHz }.sorted()
            val lowHz = pitchesSorted[(pitchesSorted.size * 0.15).toInt().coerceIn(0, pitchesSorted.lastIndex)]
            val highHz = pitchesSorted[(pitchesSorted.size * 0.85).toInt().coerceIn(0, pitchesSorted.lastIndex)]
            (highScore - lowScore) >= 0.16 || (highHz - lowHz) >= 24.0
        } else false

        if (!hasAcousticSplit && !hasClearFaceFlip) {
            return cues
        }

        if (!hasAcousticSplit && hasClearFaceFlip) {
            val firstSideLeft = (features.first().faceX ?: faceMidpoint) < faceMidpoint
            return cues.mapIndexed { idx, cue ->
                val isLeft = (features[idx].faceX ?: faceMidpoint) < faceMidpoint
                cue.copy(speaker = if (isLeft == firstSideLeft) 1 else 2)
            }
        }

        // 2-means clustering seeded with 15th & 85th percentile voice features
        val orderedVoiced = voiced.sortedBy { it.pitchNorm * 0.72 + it.zcrNorm * 0.28 }
        var c0Pitch = orderedVoiced[(orderedVoiced.size * 0.15).toInt().coerceIn(0, orderedVoiced.lastIndex)].pitchNorm
        var c0Zcr = orderedVoiced[(orderedVoiced.size * 0.15).toInt().coerceIn(0, orderedVoiced.lastIndex)].zcrNorm
        var c1Pitch = orderedVoiced[(orderedVoiced.size * 0.85).toInt().coerceIn(0, orderedVoiced.lastIndex)].pitchNorm
        var c1Zcr = orderedVoiced[(orderedVoiced.size * 0.85).toInt().coerceIn(0, orderedVoiced.lastIndex)].zcrNorm

        val labels = IntArray(features.size) { 0 }
        repeat(8) {
            for (i in features.indices) {
                val f = features[i]
                if (!f.hasVoice) continue
                val d0 = (f.pitchNorm - c0Pitch) * (f.pitchNorm - c0Pitch) * 1.6 +
                    (f.zcrNorm - c0Zcr) * (f.zcrNorm - c0Zcr) * 0.6
                val d1 = (f.pitchNorm - c1Pitch) * (f.pitchNorm - c1Pitch) * 1.6 +
                    (f.zcrNorm - c1Zcr) * (f.zcrNorm - c1Zcr) * 0.6
                labels[i] = if (d0 <= d1) 0 else 1
            }
            val g0 = features.indices.filter { features[it].hasVoice && labels[it] == 0 }
            val g1 = features.indices.filter { features[it].hasVoice && labels[it] == 1 }
            if (g0.isNotEmpty()) {
                c0Pitch = g0.map { features[it].pitchNorm }.average()
                c0Zcr = g0.map { features[it].zcrNorm }.average()
            }
            if (g1.isNotEmpty()) {
                c1Pitch = g1.map { features[it].pitchNorm }.average()
                c1Zcr = g1.map { features[it].zcrNorm }.average()
            }
        }

        // Fill unvoiced cues & enforce pause continuity smoothing so rapid mid-sentence words don't flicker
        for (i in features.indices) {
            if (!features[i].hasVoice) {
                labels[i] = if (i > 0) labels[i - 1] else 0
            }
        }
        for (i in 1 until features.lastIndex) {
            val cueDur = (cues[i].endSec - cues[i].startSec).coerceAtLeast(0.0)
            val prevGap = (cues[i].startSec - cues[i - 1].endSec).coerceAtLeast(0.0)
            val nextGap = (cues[i + 1].startSec - cues[i].endSec).coerceAtLeast(0.0)
            val pitchDiffPrev = kotlin.math.abs(features[i].pitchHz - features[i - 1].pitchHz)
            val sameFaceSide = if (hasClearFaceFlip && features[i].faceX != null && features[i - 1].faceX != null) {
                (features[i].faceX!! < faceMidpoint) == (features[i - 1].faceX!! < faceMidpoint)
            } else true
            if (labels[i - 1] == labels[i + 1] &&
                labels[i] != labels[i - 1] &&
                cueDur < 0.55 &&
                pitchDiffPrev < 35.0 &&
                prevGap < 0.25 &&
                nextGap < 0.25 &&
                sameFaceSide
            ) {
                labels[i] = labels[i - 1]
            }
        }

        val count0 = labels.count { it == 0 }
        val count1 = labels.count { it == 1 }
        val minShare = minOf(count0, count1).toDouble() / labels.size.coerceAtLeast(1).toDouble()
        if (minShare < 0.12 && !hasClearFaceFlip) {
            return cues
        }

        val firstLabel = labels.first()
        return cues.mapIndexed { idx, cue ->
            val spk = if (labels[idx] == firstLabel) 1 else 2
            cue.copy(speaker = spk)
        }
    }

    private fun round2(value: Double): Double =
        String.format(Locale.US, "%.2f", value).toDoubleOrNull() ?: value
}

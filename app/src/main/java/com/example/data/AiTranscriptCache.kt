package com.example.data

import android.content.Context
import com.example.model.AiCaptionPlan
import com.example.model.AiMediaAnalysis
import com.example.model.CachedAiSrtInfo
import com.example.model.FaceSample
import com.example.model.TimeRangeSec
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToLong

@Serializable
data class CachedMediaFeatures(
    val mediaSignature: String,
    val width: Int,
    val height: Int,
    val hasAudio: Boolean,
    val durationSec: Double,
    val silenceRanges: List<TimeRangeSec> = emptyList(),
    val speechRanges: List<TimeRangeSec> = emptyList(),
    val fineSpeechWindows: List<TimeRangeSec> = emptyList(),
    val beatTimestampsSec: List<Double> = emptyList(),
    val faceSamples: List<FaceSample> = emptyList(),
    val rmsDbfs: Double? = null,
    val isNonDialogue: Boolean? = null,
    val shotSummary: String? = null,
    val audioStartOffsetSec: Double = 0.0
)

data class CachedTranscriptData(
    val info: CachedAiSrtInfo,
    val cues: List<SrtCue>,
    val promptTranscript: String
)

object AiTranscriptCache {

    private const val CACHE_ROOT_DIR = "ai_transcripts"
    private const val SRT_FILE_NAME = "subtitles.srt"
    private const val FEATURES_FILE_NAME = "media_features.json"

    private val jsonCodec = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun cacheDirForSignature(context: Context, signature: String): File =
        File(File(context.filesDir, CACHE_ROOT_DIR), signature).apply { mkdirs() }

    fun computeMediaSignature(videoPath: String, durationMs: Long): String {
        val file = File(videoPath)
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("dur=$durationMs".toByteArray(Charsets.UTF_8))
        if (!file.exists() || !file.isFile) {
            digest.update("path=$videoPath".toByteArray(Charsets.UTF_8))
        } else {
            val len = file.length()
            digest.update("len=$len".toByteArray(Charsets.UTF_8))
            runCatching {
                RandomAccessFile(file, "r").use { raf ->
                    val chunkSize = 65_536
                    val buf = ByteArray(chunkSize)
                    val offsets = listOf(
                        0L,
                        (len / 2L).coerceAtLeast(0L),
                        (len - chunkSize).coerceAtLeast(0L)
                    ).distinct()
                    for (off in offsets) {
                        raf.seek(off)
                        val toRead = min(chunkSize.toLong(), (len - off).coerceAtLeast(0L)).toInt()
                        if (toRead > 0) {
                            val read = raf.read(buf, 0, toRead)
                            if (read > 0) digest.update(buf, 0, read)
                        }
                    }
                }
            }
        }
        return digest.digest().take(12).joinToString("") { b ->
            String.format(Locale.US, "%02x", b)
        }
    }

    fun srtFileFor(context: Context, signature: String): File =
        File(cacheDirForSignature(context, signature), SRT_FILE_NAME)

    fun featuresFileFor(context: Context, signature: String): File =
        File(cacheDirForSignature(context, signature), FEATURES_FILE_NAME)

    fun loadCachedSrt(context: Context, videoPath: String, durationMs: Long): CachedTranscriptData? {
        val sig = computeMediaSignature(videoPath, durationMs)
        return loadCachedSrtBySignature(context, sig)
    }

    fun loadCachedSrtBySignature(context: Context, signature: String): CachedTranscriptData? {
        val srtFile = File(File(context.filesDir, CACHE_ROOT_DIR), "$signature/$SRT_FILE_NAME")
        if (!srtFile.exists() || srtFile.length() == 0L) return null
        val raw = runCatching { srtFile.readText(Charsets.UTF_8) }.getOrNull().orEmpty()
        val cues = SrtParser.parse(raw)
        if (cues.isEmpty()) return null
        val speakerCount = cues.map { it.speakerId.coerceIn(1, 6) }.distinct().size.coerceAtLeast(1)
        return CachedTranscriptData(
            info = CachedAiSrtInfo(
                mediaSignature = signature,
                cueCount = cues.size,
                speakerCount = speakerCount,
                srtFilePath = srtFile.absolutePath,
                updatedAtMs = srtFile.lastModified()
            ),
            cues = cues,
            promptTranscript = formatCuesForPrompt(cues)
        )
    }

    fun saveCachedSrt(
        context: Context,
        signature: String,
        captions: List<AiCaptionPlan>
    ): CachedTranscriptData? {
        val cues = captions.mapNotNull { cap ->
            val clean = cap.text.replace('\r', ' ').replace('\n', ' ').trim()
            if (clean.isEmpty()) return@mapNotNull null
            val startMs = (cap.startSec.coerceAtLeast(0.0) * 1000.0).roundToLong()
            val endMs = (cap.endSec.coerceAtLeast(cap.startSec + 0.12) * 1000.0).roundToLong()
            SrtCue(
                startMs = startMs,
                endMs = endMs,
                text = clean,
                speakerId = cap.speaker.coerceIn(1, 6)
            )
        }
        return saveCachedSrtCues(context, signature, cues)
    }

    fun saveCachedSrtCues(
        context: Context,
        signature: String,
        cues: List<SrtCue>
    ): CachedTranscriptData? {
        val srtText = SrtParser.formatSrt(cues, includeSpeakerTags = true)
        if (srtText.isBlank()) return null
        val file = srtFileFor(context, signature)
        file.writeText(srtText, Charsets.UTF_8)
        val parsed = SrtParser.parse(srtText)
        if (parsed.isEmpty()) return null
        val speakerCount = parsed.map { it.speakerId.coerceIn(1, 6) }.distinct().size.coerceAtLeast(1)
        return CachedTranscriptData(
            info = CachedAiSrtInfo(
                mediaSignature = signature,
                cueCount = parsed.size,
                speakerCount = speakerCount,
                srtFilePath = file.absolutePath,
                updatedAtMs = file.lastModified()
            ),
            cues = parsed,
            promptTranscript = formatCuesForPrompt(parsed)
        )
    }

    fun clearCachedSrt(context: Context, signature: String) {
        val srtFile = File(File(context.filesDir, CACHE_ROOT_DIR), "$signature/$SRT_FILE_NAME")
        runCatching { if (srtFile.exists()) srtFile.delete() }
    }

    fun loadCachedMediaFeatures(context: Context, signature: String): CachedMediaFeatures? {
        val file = File(File(context.filesDir, CACHE_ROOT_DIR), "$signature/$FEATURES_FILE_NAME")
        if (!file.exists() || file.length() == 0L) return null
        return runCatching {
            jsonCodec.decodeFromString(CachedMediaFeatures.serializer(), file.readText(Charsets.UTF_8))
        }.getOrNull()
    }

    fun saveCachedMediaFeatures(
        context: Context,
        signature: String,
        analysis: AiMediaAnalysis,
        rmsDbfs: Double? = null,
        isNonDialogue: Boolean? = null,
        shotSummary: String? = null
    ) {
        val existing = loadCachedMediaFeatures(context, signature)
        val payload = CachedMediaFeatures(
            mediaSignature = signature,
            width = analysis.width,
            height = analysis.height,
            hasAudio = analysis.hasAudio,
            durationSec = analysis.durationSec,
            silenceRanges = analysis.silenceRanges,
            speechRanges = analysis.speechRanges,
            fineSpeechWindows = analysis.fineSpeechWindows,
            beatTimestampsSec = analysis.beatTimestampsSec,
            faceSamples = analysis.faceSamples,
            rmsDbfs = rmsDbfs ?: existing?.rmsDbfs,
            isNonDialogue = isNonDialogue ?: existing?.isNonDialogue,
            shotSummary = shotSummary ?: existing?.shotSummary,
            audioStartOffsetSec = if (kotlin.math.abs(analysis.audioStartOffsetSec) > 0.001) {
                analysis.audioStartOffsetSec
            } else {
                existing?.audioStartOffsetSec ?: 0.0
            }
        )
        runCatching {
            featuresFileFor(context, signature).writeText(
                jsonCodec.encodeToString(CachedMediaFeatures.serializer(), payload),
                Charsets.UTF_8
            )
        }
    }

    fun markNonDialogueClip(context: Context, signature: String, isNonDialogue: Boolean) {
        val existing = loadCachedMediaFeatures(context, signature) ?: return
        runCatching {
            featuresFileFor(context, signature).writeText(
                jsonCodec.encodeToString(
                    CachedMediaFeatures.serializer(),
                    existing.copy(isNonDialogue = isNonDialogue)
                ),
                Charsets.UTF_8
            )
        }
    }

    fun saveCachedShotSummary(context: Context, signature: String, summary: String) {
        val existing = loadCachedMediaFeatures(context, signature) ?: return
        runCatching {
            featuresFileFor(context, signature).writeText(
                jsonCodec.encodeToString(
                    CachedMediaFeatures.serializer(),
                    existing.copy(shotSummary = summary.take(240))
                ),
                Charsets.UTF_8
            )
        }
    }

    fun formatCuesForPrompt(cues: List<SrtCue>): String {
        val hasMulti = cues.any { it.speakerId > 1 }
        return cues.joinToString("\n") { cue ->
            val s = String.format(Locale.US, "%.2f", cue.startMs / 1000.0)
            val e = String.format(Locale.US, "%.2f", cue.endMs / 1000.0)
            if (hasMulti) {
                "[${s}s - ${e}s] [S${cue.speakerId.coerceIn(1, 6)}] ${cue.text}"
            } else {
                "[${s}s - ${e}s] ${cue.text}"
            }
        }
    }
}

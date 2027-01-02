package com.example.data

import com.example.model.AiCaptionPlan
import com.example.model.TimeRangeSec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure Kotlin audio frontend & tokenizer utilities for Whisper Large v2 (Multilingual):
 * - 80-bin Slaney log-Mel spectrogram matching OpenAI Whisper (16 kHz, n_fft=400, hop=160, 30s pad)
 * - GPT-2 byte-level BPE reverse vocabulary decoder for `vocab.json`
 * - Timestamp token segmenter (`<|0.00|>` .. `<|30.00|>`) into punchy subtitle cues
 * - Ambient/silence hallucination filter & sub-window speech energy helpers
 * - Late-onset PCM slicer for seeking into active speech windows (`0:10+`)
 */
object WhisperAudioFrontend {

    const val SAMPLE_RATE = 16_000
    const val CHUNK_SECONDS = 30
    const val CHUNK_SAMPLES = SAMPLE_RATE * CHUNK_SECONDS // 480_000
    const val N_FFT = 400
    const val FFT_SIZE = N_FFT // exact Whisper 400-sample STFT
    private const val BLUESTEIN_M = 1024 // next power of 2 >= 2 * N_FFT - 1
    const val HOP_LENGTH = 160
    const val N_MELS = 80
    const val N_FRAMES = 3000 // CHUNK_SAMPLES / HOP_LENGTH
    const val N_FREQ_BINS = N_FFT / 2 + 1 // 201 (matches OpenAI Whisper n_fft=400)

    // OpenAI whisper-large-v2 exact multilingual special token IDs (config.json / generation_config.json)
    const val TOKEN_EOT = 50257 // <|endoftext|>
    const val TOKEN_SOT = 50258 // <|startoftranscript|>
    const val TOKEN_LANG_EN = 50259 // <|en|>
    const val TOKEN_LANG_BEGIN = 50259 // first language token (<|en|>)
    const val TOKEN_LANG_END = 50357 // last language token (<|su|>)
    const val TOKEN_TRANSLATE = 50358 // <|translate|>
    const val TOKEN_TRANSCRIBE = 50359 // <|transcribe|>
    const val TOKEN_START_OF_LM = 50360
    const val TOKEN_START_OF_PREV = 50361
    const val TOKEN_NO_SPEECH = 50362 // <|nospeech|>
    const val TOKEN_NO_TIMESTAMPS = 50363 // <|notimestamps|>
    const val TOKEN_TIMESTAMP_BEGIN = 50364 // <|0.00|>
    const val TOKEN_TIMESTAMP_END = 51864 // <|30.00|>
    const val TOKEN_SPACE = 220 // single space in begin_suppress_tokens

    /**
     * Model-aware special token IDs. Whisper Large v3 / v3-turbo adds `<|yue|>` at 50358,
     * shifting translate/transcribe/no_speech/no_timestamps/timestamps up by +1.
     */
    data class WhisperTokenConfig(
        val eot: Int = TOKEN_EOT,
        val sot: Int = TOKEN_SOT,
        val langBegin: Int = TOKEN_LANG_BEGIN,
        val langEnd: Int = TOKEN_LANG_END,
        val langEn: Int = TOKEN_LANG_EN,
        val translate: Int = TOKEN_TRANSLATE,
        val transcribe: Int = TOKEN_TRANSCRIBE,
        val startOfLm: Int = TOKEN_START_OF_LM,
        val startOfPrev: Int = TOKEN_START_OF_PREV,
        val noSpeech: Int = TOKEN_NO_SPEECH,
        val noTimestamps: Int = TOKEN_NO_TIMESTAMPS,
        val timestampBegin: Int = TOKEN_TIMESTAMP_BEGIN,
        val timestampEnd: Int = TOKEN_TIMESTAMP_END,
        val space: Int = TOKEN_SPACE
    ) {
        companion object {
            val V2_MULTILINGUAL = WhisperTokenConfig()
            val V3_TURBO = WhisperTokenConfig(
                eot = 50257,
                sot = 50258,
                langBegin = 50259,
                langEnd = 50358,
                langEn = 50259,
                translate = 50359,
                transcribe = 50360,
                startOfLm = 50361,
                startOfPrev = 50362,
                noSpeech = 50363,
                noTimestamps = 50364,
                timestampBegin = 50365,
                timestampEnd = 51865,
                space = 220
            )

            fun forModel(model: com.example.model.OfflineWhisperModel): WhisperTokenConfig =
                if (model == com.example.model.OfflineWhisperModel.LARGE_V3_TURBO) V3_TURBO else V2_MULTILINGUAL

            /**
             * Overrides token IDs from `added_tokens.json` (`{"<|transcribe|>": 50360, ...}`) or
             * `vocab.json` when special tokens are explicitly listed.
             */
            fun fromTokenMap(tokenToId: Map<String, Int>, fallback: WhisperTokenConfig): WhisperTokenConfig {
                val eot = tokenToId["<|endoftext|>"] ?: fallback.eot
                val sot = tokenToId["<|startoftranscript|>"] ?: fallback.sot
                val langEn = tokenToId["<|en|>"] ?: fallback.langEn
                val translate = tokenToId["<|translate|>"] ?: fallback.translate
                val transcribe = tokenToId["<|transcribe|>"] ?: fallback.transcribe
                val startOfLm = tokenToId["<|startoflm|>"] ?: fallback.startOfLm
                val startOfPrev = tokenToId["<|startofprev|>"] ?: fallback.startOfPrev
                val noSpeech = tokenToId["<|nospeech|>"] ?: fallback.noSpeech
                val noTimestamps = tokenToId["<|notimestamps|>"] ?: fallback.noTimestamps
                val tsBegin = tokenToId["<|0.00|>"] ?: fallback.timestampBegin
                val tsEnd = tokenToId["<|30.00|>"] ?: (tsBegin + 1500)
                val langEnd = (translate - 1).coerceAtLeast(langEn)
                return WhisperTokenConfig(
                    eot = eot,
                    sot = sot,
                    langBegin = langEn,
                    langEnd = langEnd,
                    langEn = langEn,
                    translate = translate,
                    transcribe = transcribe,
                    startOfLm = startOfLm,
                    startOfPrev = startOfPrev,
                    noSpeech = noSpeech,
                    noTimestamps = noTimestamps,
                    timestampBegin = tsBegin,
                    timestampEnd = tsEnd,
                    space = fallback.space
                )
            }

            fun fromAddedTokensJson(jsonText: String, fallback: WhisperTokenConfig): WhisperTokenConfig {
                val json = Json { ignoreUnknownKeys = true; isLenient = true }
                val root = runCatching { json.parseToJsonElement(jsonText).jsonObject }.getOrNull()
                    ?: return fallback
                val map = HashMap<String, Int>(root.size)
                for ((k, v) in root) {
                    val id = v.jsonPrimitive.intOrNull ?: continue
                    map[k] = id
                }
                return if (map.isEmpty()) fallback else fromTokenMap(map, fallback)
            }
        }
    }

    private class SparseMelBand(
        val startBin: Int,
        val endBin: Int,
        val weights: FloatArray
    )

    private val hannWindow: FloatArray by lazy {
        FloatArray(N_FFT) { n ->
            (0.5 * (1.0 - cos(2.0 * PI * n / N_FFT))).toFloat()
        }
    }

    private val melFilterbankCache = java.util.concurrent.ConcurrentHashMap<Int, Array<SparseMelBand>>()

    private fun getMelFilterbank(nMels: Int): Array<SparseMelBand> =
        melFilterbankCache.getOrPut(nMels) {
            buildSparseWhisperMelFilterbank(
                sampleRate = SAMPLE_RATE,
                nFft = N_FFT,
                nMels = nMels
            )
        }

    private val fftCos: FloatArray by lazy {
        FloatArray(BLUESTEIN_M / 2) { k -> cos(-2.0 * PI * k / BLUESTEIN_M).toFloat() }
    }

    private val fftSin: FloatArray by lazy {
        FloatArray(BLUESTEIN_M / 2) { k -> sin(-2.0 * PI * k / BLUESTEIN_M).toFloat() }
    }

    private val chirpCos: FloatArray by lazy {
        val mod = 2L * N_FFT.toLong()
        FloatArray(N_FFT) { n ->
            val sq = (n.toLong() * n.toLong()) % mod
            cos(-PI * sq.toDouble() / N_FFT.toDouble()).toFloat()
        }
    }

    private val chirpSin: FloatArray by lazy {
        val mod = 2L * N_FFT.toLong()
        FloatArray(N_FFT) { n ->
            val sq = (n.toLong() * n.toLong()) % mod
            sin(-PI * sq.toDouble() / N_FFT.toDouble()).toFloat()
        }
    }

    private val bluesteinBReal: FloatArray by lazy { computeBluesteinKernel().first }
    private val bluesteinBImag: FloatArray by lazy { computeBluesteinKernel().second }

    private fun computeBluesteinKernel(): Pair<FloatArray, FloatArray> {
        val bR = FloatArray(BLUESTEIN_M)
        val bI = FloatArray(BLUESTEIN_M)
        bR[0] = chirpCos[0]
        bI[0] = -chirpSin[0]
        for (k in 1 until N_FFT) {
            val cr = chirpCos[k]
            val ci = -chirpSin[k]
            bR[k] = cr
            bI[k] = ci
            bR[BLUESTEIN_M - k] = cr
            bI[BLUESTEIN_M - k] = ci
        }
        fftRadix2(bR, bI)
        return bR to bI
    }

    private val byteDecoder: Map<Char, Int> by lazy { buildGpt2ByteDecoder() }

    private val hallucinationPatterns = setOf(
        "thank you for watching",
        "thanks for watching",
        "thank you so much for watching",
        "please subscribe",
        "like and subscribe",
        "subscribe to my channel",
        "see you in the next video",
        "subtitles by",
        "captions by",
        "amara.org",
        "www.",
        "transcribed by"
    )

    private val bracketNoiseRegex = Regex("""^\s*[\[(].*[\])]\s*$""")
    private val nonWordRegex = Regex("""[^\p{L}\p{M}\p{N}\s']+""")
    private val multiSpaceRegex = Regex("""\s+""")

    /**
     * Converts little-endian 16-bit mono PCM bytes to normalized float samples in [-1f, 1f].
     */
    fun pcm16ToFloatArray(pcmBytes: ByteArray, offsetBytes: Int = 0, lengthBytes: Int = pcmBytes.size - offsetBytes): FloatArray {
        val safeOffset = offsetBytes.coerceIn(0, pcmBytes.size)
        val safeLen = lengthBytes.coerceIn(0, pcmBytes.size - safeOffset)
        val sampleCount = safeLen / 2
        if (sampleCount <= 0) return FloatArray(0)
        val buf = ByteBuffer.wrap(pcmBytes, safeOffset, sampleCount * 2)
            .order(ByteOrder.LITTLE_ENDIAN)
            .asShortBuffer()
        return FloatArray(sampleCount) { i -> buf.get(i) / 32768f }
    }

    /**
     * Computes RMS loudness in dBFS for a float sample slice. Returns -96.0 for pure silence.
     */
    fun computeRmsDbfs(samples: FloatArray, startIdx: Int = 0, endIdx: Int = samples.size): Double {
        val s = startIdx.coerceIn(0, samples.size)
        val e = endIdx.coerceIn(s, samples.size)
        val count = e - s
        if (count <= 0) return -96.0
        var sumSq = 0.0
        for (i in s until e) {
            val v = samples[i].toDouble()
            sumSq += v * v
        }
        val rms = sqrt(sumSq / count)
        if (rms <= 1e-6) return -96.0
        return (20.0 * log10(rms)).coerceIn(-96.0, 0.0)
    }

    /**
     * Computes RMS loudness in dBFS directly from 16-bit mono PCM bytes.
     */
    fun computeRmsDbfsFromPcm(pcmBytes: ByteArray): Double {
        val count = pcmBytes.size / 2
        if (count <= 0) return -96.0
        val buf = ByteBuffer.wrap(pcmBytes, 0, count * 2)
            .order(ByteOrder.LITTLE_ENDIAN)
            .asShortBuffer()
        var sumSq = 0.0
        for (i in 0 until count) {
            val v = buf.get(i) / 32768.0
            sumSq += v * v
        }
        val rms = sqrt(sumSq / count)
        if (rms <= 1e-6) return -96.0
        return (20.0 * log10(rms)).coerceIn(-96.0, 0.0)
    }

    /**
     * Computes the loudest 1-second sub-window RMS dBFS across a chunk so sparse speech
     * inside an otherwise quiet 30s window is never misclassified as silence.
     */
    fun computePeakSubWindowRmsDbfs(
        samples: FloatArray,
        startIdx: Int = 0,
        endIdx: Int = samples.size,
        windowSamples: Int = SAMPLE_RATE
    ): Double {
        val s = startIdx.coerceIn(0, samples.size)
        val e = endIdx.coerceIn(s, samples.size)
        if (e <= s || windowSamples <= 0) return -96.0
        var bestDb = -96.0
        val hop = (windowSamples / 2).coerceAtLeast(SAMPLE_RATE / 4)
        var pos = s
        while (pos < e) {
            val wEnd = min(e, pos + windowSamples)
            val db = computeRmsDbfs(samples, pos, wEnd)
            if (db > bestDb) bestDb = db
            if (wEnd >= e) break
            pos += hop
        }
        return bestDb
    }

    /**
     * Returns the last emitted Whisper timestamp token inside a chunk (in seconds), or null if none.
     */
    fun findLastTimestampSec(
        generatedTokens: List<Int>,
        chunkDurationSec: Double,
        tokenConfig: WhisperTokenConfig = WhisperTokenConfig.V2_MULTILINGUAL
    ): Double? {
        var lastTs: Double? = null
        for (tok in generatedTokens) {
            if (tok == tokenConfig.eot) break
            if (tok in tokenConfig.timestampBegin..tokenConfig.timestampEnd) {
                lastTs = ((tok - tokenConfig.timestampBegin) * 0.02).coerceIn(0.0, chunkDurationSec)
            }
        }
        return lastTs
    }

    /**
     * Slices PCM bytes starting from the earliest active speech window so on-device
     * SpeechRecognizer fallback never misses late-onset dialogue starting at 0:10+.
     * Returns Pair(slicedPcmBytes, startOffsetSec).
     */
    fun slicePcmForSpeechRanges(
        pcmBytes: ByteArray,
        speechRanges: List<TimeRangeSec>,
        sampleRateHz: Int = SAMPLE_RATE,
        maxDurationSec: Double = 45.0
    ): Pair<ByteArray, Double> {
        if (pcmBytes.isEmpty() || sampleRateHz <= 0) return ByteArray(0) to 0.0
        val bytesPerSec = sampleRateHz * 2
        val maxBytes = max(bytesPerSec, (maxDurationSec * bytesPerSec).toInt())
        val firstSpeech = speechRanges
            .filter { it.endSec > it.startSec + 0.1 }
            .minByOrNull { it.startSec }

        val startSec = if (firstSpeech != null && firstSpeech.startSec > 0.35) {
            (firstSpeech.startSec - 0.25).coerceAtLeast(0.0)
        } else {
            0.0
        }
        var startByte = (startSec * bytesPerSec).toInt()
        // Keep 16-bit sample alignment (even byte boundary)
        if (startByte % 2 != 0) startByte -= 1
        startByte = startByte.coerceIn(0, (pcmBytes.size - 2).coerceAtLeast(0))
        val endByte = min(pcmBytes.size, startByte + maxBytes)
        val alignedEnd = if ((endByte - startByte) % 2 != 0) endByte - 1 else endByte
        if (alignedEnd <= startByte) return pcmBytes.copyOf(min(pcmBytes.size, maxBytes)) to 0.0
        return pcmBytes.copyOfRange(startByte, alignedEnd) to (startByte.toDouble() / bytesPerSec.toDouble())
    }

    /**
     * Computes Whisper-compatible log-Mel spectrogram tensor flattened in row-major `[1, nMels, 3000]`.
     * Supports 80 mel bins (Base/Small) and 128 mel bins (Large v3 Turbo).
     * Input audio is padded or truncated to 30s (480,000 samples at 16 kHz).
     */
    fun computeLogMelSpectrogram(samples: FloatArray, nMels: Int = N_MELS): FloatArray {
        val safeMels = if (nMels == 128) 128 else N_MELS
        val filterbank = getMelFilterbank(safeMels)
        val padded = FloatArray(CHUNK_SAMPLES)
        val copyLen = min(samples.size, CHUNK_SAMPLES)
        if (copyLen > 0) {
            System.arraycopy(samples, 0, padded, 0, copyLen)
        }

        // Reflect padding for center=True STFT (pad = N_FFT / 2 = 200)
        val pad = N_FFT / 2
        val aReal = FloatArray(BLUESTEIN_M)
        val aImag = FloatArray(BLUESTEIN_M)
        val magSq = FloatArray(N_FREQ_BINS)
        val logMel = FloatArray(safeMels * N_FRAMES)
        var maxVal = Float.NEGATIVE_INFINITY
        val invM = 1f / BLUESTEIN_M.toFloat()

        for (frame in 0 until N_FRAMES) {
            val center = frame * HOP_LENGTH
            for (i in 0 until N_FFT) {
                var idx = center - pad + i
                if (idx < 0) idx = -idx
                if (idx >= padded.size) idx = padded.size - 2 - (idx - padded.size)
                idx = idx.coerceIn(0, padded.lastIndex)
                val windowed = padded[idx] * hannWindow[i]
                aReal[i] = windowed * chirpCos[i]
                aImag[i] = windowed * chirpSin[i]
            }
            for (i in N_FFT until BLUESTEIN_M) {
                aReal[i] = 0f
                aImag[i] = 0f
            }

            // Bluestein exact 400-point DFT via radix-2 convolution of length 1024
            fftRadix2(aReal, aImag)
            for (i in 0 until BLUESTEIN_M) {
                val ar = aReal[i]
                val ai = aImag[i]
                val br = bluesteinBReal[i]
                val bi = bluesteinBImag[i]
                aReal[i] = ar * br - ai * bi
                // Negate imaginary part in-place to prepare for conjugate-FFT inverse transform
                aImag[i] = -(ar * bi + ai * br)
            }
            fftRadix2(aReal, aImag)

            for (k in 0 until N_FREQ_BINS) {
                val cr = aReal[k] * invM
                val ci = -aImag[k] * invM
                val chR = chirpCos[k]
                val chI = chirpSin[k]
                val r = cr * chR - ci * chI
                val im = cr * chI + ci * chR
                magSq[k] = r * r + im * im
            }

            for (m in 0 until safeMels) {
                val band = filterbank[m]
                val w = band.weights
                var sum = 0f
                var j = 0
                for (k in band.startBin..band.endBin) {
                    sum += w[j++] * magSq[k]
                }
                val clamped = max(sum, 1e-10f)
                val logVal = log10(clamped.toDouble()).toFloat()
                logMel[m * N_FRAMES + frame] = logVal
                if (logVal > maxVal) maxVal = logVal
            }
        }

        // Whisper log-mel normalization: clamp floor to max-8.0, then (x + 4.0) / 4.0
        val floor = if (maxVal.isFinite()) maxVal - 8.0f else -10.0f
        for (i in logMel.indices) {
            val v = max(logMel[i], floor)
            logMel[i] = (v + 4.0f) / 4.0f
        }
        return logMel
    }

    /**
     * Parses `vocab.json` (`{"token": id}`) into an `id -> rawToken` map.
     */
    fun parseVocabJson(vocabJsonText: String): Map<Int, String> {
        val json = Json { ignoreUnknownKeys = true; isLenient = true }
        val root = runCatching { json.parseToJsonElement(vocabJsonText).jsonObject }.getOrNull()
            ?: return emptyMap()
        val result = HashMap<Int, String>(root.size)
        for ((tokenStr, idElem) in root) {
            val id = idElem.jsonPrimitive.intOrNull ?: continue
            result[id] = tokenStr
        }
        return result
    }

    /**
     * Decodes a sequence of non-special GPT-2 byte-level BPE tokens back into a UTF-8 string.
     */
    fun decodeTokenIds(
        tokenIds: List<Int>,
        idToToken: Map<Int, String>,
        tokenConfig: WhisperTokenConfig = WhisperTokenConfig.V2_MULTILINGUAL
    ): String {
        val out = ByteArrayOutputStream()
        for (id in tokenIds) {
            if (id >= tokenConfig.eot) continue
            val raw = idToToken[id] ?: continue
            for (ch in raw) {
                val b = byteDecoder[ch]
                if (b != null) {
                    out.write(b)
                } else {
                    val utf8 = ch.toString().toByteArray(Charsets.UTF_8)
                    out.write(utf8)
                }
            }
        }
        return out.toString(Charsets.UTF_8.name())
            .replace('\n', ' ')
            .replace(multiSpaceRegex, " ")
            .trim()
    }

    /**
     * Parses a Whisper chunk's generated token sequence (containing timestamp tokens `<|0.00|>`..`<|30.00|>`)
     * into timed `AiCaptionPlan` cues offset by `chunkOffsetSec`.
     */
    fun parseTimestampedSegments(
        generatedTokens: List<Int>,
        idToToken: Map<Int, String>,
        chunkOffsetSec: Double,
        chunkDurationSec: Double,
        tokenConfig: WhisperTokenConfig = WhisperTokenConfig.V2_MULTILINGUAL
    ): List<AiCaptionPlan> {
        if (generatedTokens.isEmpty()) return emptyList()
        val rawSegments = mutableListOf<Triple<Double, Double, String>>()
        var curStart: Double? = null
        val curWords = mutableListOf<Int>()

        for (tok in generatedTokens) {
            if (tok == tokenConfig.eot) break
            if (tok in tokenConfig.timestampBegin..tokenConfig.timestampEnd) {
                val ts = ((tok - tokenConfig.timestampBegin) * 0.02).coerceIn(0.0, chunkDurationSec)
                if (curStart == null) {
                    curStart = ts
                } else if (curWords.isNotEmpty() && ts > curStart + 0.08) {
                    val text = decodeTokenIds(curWords, idToToken, tokenConfig)
                    if (text.isNotBlank() && !isLikelyHallucinatedOrNonSpeech(text)) {
                        rawSegments += Triple(curStart, ts, text)
                    }
                    curWords.clear()
                    curStart = ts
                } else {
                    curStart = ts
                }
            } else if (tok < tokenConfig.eot) {
                curWords += tok
            }
        }
        // Flush trailing text if Whisper stopped cleanly without closing timestamp
        if (curWords.isNotEmpty()) {
            val text = decodeTokenIds(curWords, idToToken, tokenConfig)
            val start = curStart ?: 0.0
            if (text.isNotBlank() && !isLikelyHallucinatedOrNonSpeech(text)) {
                val estWordCount = text.split(multiSpaceRegex).count { it.isNotBlank() }.coerceAtLeast(1)
                val estimatedEnd = (start + max(0.8, estWordCount * 0.42))
                    .coerceAtMost(chunkDurationSec.coerceAtLeast(start + 0.4))
                rawSegments += Triple(start, estimatedEnd, text)
            }
        }

        // Split long Whisper segments (> 6 words) into punchy 2-5 word subtitle cues
        val cues = mutableListOf<AiCaptionPlan>()
        for ((relStart, relEnd, rawText) in rawSegments) {
            val cleaned = rawText.trim()
            if (cleaned.isEmpty()) continue
            val words = cleaned.split(multiSpaceRegex).filter { it.isNotBlank() }
            if (words.isEmpty()) continue
            val absStart = chunkOffsetSec + relStart
            val absEnd = (chunkOffsetSec + relEnd).coerceAtLeast(absStart + 0.35)
            val segDur = (absEnd - absStart).coerceAtLeast(0.35)
            val maxWordsPerCue = 5
            if (words.size <= maxWordsPerCue) {
                cues += AiCaptionPlan(
                    startSec = round2(absStart),
                    endSec = round2(absEnd),
                    text = cleaned,
                    speaker = 1
                )
            } else {
                val totalChars = words.sumOf { it.length.coerceAtLeast(1) }.toDouble()
                var cursor = absStart
                val groups = words.chunked(maxWordsPerCue)
                groups.forEachIndexed { idx, group ->
                    if (cursor >= absEnd) return@forEachIndexed
                    val share = group.sumOf { it.length.coerceAtLeast(1) }.toDouble() / totalChars
                    val cueEnd = if (idx == groups.lastIndex) {
                        absEnd
                    } else {
                        (cursor + segDur * share).coerceAtLeast(cursor + 0.25).coerceAtMost(absEnd)
                    }
                    val cueText = group.joinToString(" ")
                    if (!isLikelyHallucinatedOrNonSpeech(cueText)) {
                        cues += AiCaptionPlan(
                            startSec = round2(cursor),
                            endSec = round2(cueEnd),
                            text = cueText,
                            speaker = 1
                        )
                    }
                    cursor = cueEnd
                }
            }
        }
        return cues
    }

    /**
     * Filters common Whisper phantom outputs triggered by tractor engines, wind, music, or silence.
     */
    fun isLikelyHallucinatedOrNonSpeech(rawText: String, isSingleCueInClip: Boolean = false): Boolean {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return true
        if (trimmed.contains('♪') || trimmed.contains('♫') || trimmed.contains('♬')) return true
        if (bracketNoiseRegex.matches(trimmed)) return true
        if (trimmed.startsWith("*") && trimmed.endsWith("*")) return true

        val normalized = trimmed.lowercase(Locale.US)
            .replace(nonWordRegex, " ")
            .replace(multiSpaceRegex, " ")
            .trim()
        if (normalized.isEmpty()) return true
        if (normalized in hallucinationPatterns) return true
        if (isSingleCueInClip && normalized in setOf("music", "applause", "laughter", "silence", "inaudible")) {
            return true
        }
        // Catch repetitive loops like "the the the the" or "go go go go"
        val tokens = normalized.split(' ').filter { it.isNotBlank() }
        if (tokens.size >= 4) {
            val distinctRatio = tokens.distinct().size.toDouble() / tokens.size.toDouble()
            if (distinctRatio <= 0.35) return true
        }
        return false
    }

    /**
     * Deduplicates cues that overlap in time across Whisper chunk boundaries (even when text differs slightly).
     */
    fun deduplicateOverlappingCues(cues: List<AiCaptionPlan>): List<AiCaptionPlan> {
        if (cues.size <= 1) return cues
        val sorted = cues.sortedWith(compareBy<AiCaptionPlan> { it.startSec }.thenBy { it.endSec })
        val result = mutableListOf<AiCaptionPlan>()
        for (cue in sorted) {
            val prev = result.lastOrNull()
            if (prev == null) {
                result += cue
                continue
            }
            val prevWords = normalizeWords(prev.text)
            val curWords = normalizeWords(cue.text)
            val timeGap = cue.startSec - prev.endSec
            val overlapSec = min(prev.endSec, cue.endSec) - max(prev.startSec, cue.startSec)
            val minDur = min(
                (prev.endSec - prev.startSec).coerceAtLeast(0.05),
                (cue.endSec - cue.startSec).coerceAtLeast(0.05)
            )
            val exactMatch = prev.text.equals(cue.text, ignoreCase = true)
            if (exactMatch && abs(cue.startSec - prev.startSec) < 2.0) {
                continue
            }
            val overlapRatio = (overlapSec / minDur).coerceAtLeast(0.0)
            if (prevWords.isNotEmpty() && curWords.isNotEmpty() && (overlapSec > 0.05 || timeGap < 0.65)) {
                val intersection = prevWords.intersect(curWords).size.toDouble()
                val union = prevWords.union(curWords).size.toDouble().coerceAtLeast(1.0)
                val jaccard = intersection / union
                val containment = intersection / min(prevWords.size, curWords.size).toDouble().coerceAtLeast(1.0)
                val isDuplicate = (jaccard >= 0.60 && (overlapRatio >= 0.25 || timeGap < 0.5)) ||
                    (containment >= 0.85 && overlapRatio >= 0.35)
                if (isDuplicate) {
                    // Keep the cue with more complete text while anchoring cleanly to prev.startSec
                    val better = if (curWords.size > prevWords.size) {
                        cue.copy(startSec = min(prev.startSec, cue.startSec), endSec = max(prev.endSec, cue.endSec))
                    } else {
                        prev.copy(endSec = max(prev.endSec, cue.endSec))
                    }
                    result[result.lastIndex] = better
                    continue
                }
            }
            // Clamp tiny negative overlap between distinct consecutive cues so lines never stack
            val adjustedCue = if (cue.startSec < prev.endSec && cue.startSec >= prev.startSec + 0.15) {
                result[result.lastIndex] = prev.copy(endSec = round2(cue.startSec.coerceAtLeast(prev.startSec + 0.15)))
                cue
            } else {
                cue
            }
            result += adjustedCue
        }
        return result
    }

    /**
     * Splits a long cue at real acoustic speech-window gaps inside `[cue.startSec, cue.endSec]` when available,
     * falling back to proportional word-length timing when no pause gap overlaps the cue.
     */
    fun splitLongCueUsingSpeechWindows(
        cue: AiCaptionPlan,
        speechWindows: List<TimeRangeSec>,
        maxWords: Int = 5
    ): List<AiCaptionPlan> {
        val words = cue.text.trim().split(multiSpaceRegex).filter { it.isNotBlank() }
        if (words.size <= maxWords) return listOf(cue)

        val inside = speechWindows
            .map { max(cue.startSec, it.startSec) to min(cue.endSec, it.endSec) }
            .filter { (s, e) -> e - s >= 0.12 }
            .sortedBy { it.first }

        val targetGroups = words.chunked(maxWords)
        if (inside.size >= targetGroups.size) {
            // Merge adjacent windows down to targetGroups.size using the largest gaps as split points
            val gaps = (0 until inside.lastIndex).map { i ->
                i to (inside[i + 1].first - inside[i].second)
            }.sortedByDescending { it.second }
                .take(targetGroups.size - 1)
                .map { it.first }
                .sorted()

            val groupBounds = mutableListOf<Pair<Double, Double>>()
            var startWinIdx = 0
            for (splitAfterIdx in gaps) {
                groupBounds += inside[startWinIdx].first to inside[splitAfterIdx].second
                startWinIdx = splitAfterIdx + 1
            }
            groupBounds += inside[startWinIdx].first to inside.last().second

            if (groupBounds.size == targetGroups.size) {
                return targetGroups.mapIndexed { idx, group ->
                    val (s, e) = groupBounds[idx]
                    cue.copy(
                        startSec = round2(s),
                        endSec = round2(e.coerceAtLeast(s + 0.25)),
                        text = group.joinToString(" ")
                    )
                }
            }
        }

        // Fallback: proportional character share
        val segDur = (cue.endSec - cue.startSec).coerceAtLeast(0.35)
        val totalChars = words.sumOf { it.length.coerceAtLeast(1) }.toDouble()
        var cursor = cue.startSec
        return targetGroups.mapIndexedNotNull { idx, group ->
            if (cursor >= cue.endSec) return@mapIndexedNotNull null
            val share = group.sumOf { it.length.coerceAtLeast(1) }.toDouble() / totalChars
            val cueEnd = if (idx == targetGroups.lastIndex) {
                cue.endSec
            } else {
                (cursor + segDur * share).coerceAtLeast(cursor + 0.25).coerceAtMost(cue.endSec)
            }
            val built = cue.copy(
                startSec = round2(cursor),
                endSec = round2(cueEnd),
                text = group.joinToString(" ")
            )
            cursor = cueEnd
            built
        }
    }

    private fun normalizeWords(text: String): Set<String> =
        text.lowercase(Locale.US)
            .replace(nonWordRegex, " ")
            .replace(multiSpaceRegex, " ")
            .trim()
            .split(' ')
            .filter { it.isNotBlank() }
            .toSet()

    /**
     * Filters a full list of cues produced for a clip so ambient noise clips yield an empty list
     * and chunk-boundary overlaps are cleanly deduplicated.
     */
    fun filterHallucinatedCues(cues: List<AiCaptionPlan>): List<AiCaptionPlan> {
        val isSingle = cues.size == 1
        val filtered = cues.filterNot { isLikelyHallucinatedOrNonSpeech(it.text, isSingleCueInClip = isSingle) }
        return deduplicateOverlappingCues(filtered)
    }

    private fun fftRadix2(real: FloatArray, imag: FloatArray) {
        val n = real.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = real[i]; real[i] = real[j]; real[j] = tr
                val ti = imag[i]; imag[i] = imag[j]; imag[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val half = len shr 1
            val step = n / len
            var i = 0
            while (i < n) {
                for (k in 0 until half) {
                    val twIdx = k * step
                    val wr = fftCos[twIdx]
                    val wi = fftSin[twIdx]
                    val uR = real[i + k]
                    val uI = imag[i + k]
                    val vR = real[i + k + half] * wr - imag[i + k + half] * wi
                    val vI = real[i + k + half] * wi + imag[i + k + half] * wr
                    real[i + k] = uR + vR
                    imag[i + k] = uI + vI
                    real[i + k + half] = uR - vR
                    imag[i + k + half] = uI - vI
                }
                i += len
            }
            len = len shl 1
        }
    }

    /**
     * Builds the Slaney-normalized 80-mel triangular filterbank identical to librosa / OpenAI Whisper.
     */
    private fun buildSparseWhisperMelFilterbank(
        sampleRate: Int,
        nFft: Int,
        nMels: Int
    ): Array<SparseMelBand> {
        val nFreqs = nFft / 2 + 1
        val freqBins = DoubleArray(nFreqs) { k -> (k.toDouble() * sampleRate) / nFft.toDouble() }
        val fMinMel = hzToMelSlaney(0.0)
        val fMaxMel = hzToMelSlaney(sampleRate / 2.0)
        val melPoints = DoubleArray(nMels + 2) { i ->
            fMinMel + (fMaxMel - fMinMel) * i.toDouble() / (nMels + 1).toDouble()
        }
        val hzPoints = DoubleArray(nMels + 2) { i -> melToHzSlaney(melPoints[i]) }
        return Array(nMels) { m ->
            val fLeft = hzPoints[m]
            val fCenter = hzPoints[m + 1]
            val fRight = hzPoints[m + 2]
            val enorm = 2.0 / (fRight - fLeft).coerceAtLeast(1e-9)
            var first = -1
            var last = -1
            val dense = FloatArray(nFreqs)
            for (k in 0 until nFreqs) {
                val f = freqBins[k]
                if (f < fLeft || f > fRight) continue
                val w = if (f <= fCenter) {
                    (f - fLeft) / (fCenter - fLeft).coerceAtLeast(1e-9)
                } else {
                    (fRight - f) / (fRight - fCenter).coerceAtLeast(1e-9)
                }
                val scaled = (w * enorm).toFloat()
                if (scaled > 0f) {
                    dense[k] = scaled
                    if (first < 0) first = k
                    last = k
                }
            }
            if (first < 0) {
                SparseMelBand(0, -1, FloatArray(0))
            } else {
                SparseMelBand(first, last, dense.copyOfRange(first, last + 1))
            }
        }
    }

    private fun hzToMelSlaney(hz: Double): Double {
        val fSp = 200.0 / 3.0
        val minLogHz = 1000.0
        val minLogMel = minLogHz / fSp
        val logStep = ln(6.4) / 27.0
        return if (hz >= minLogHz) minLogMel + ln(hz / minLogHz) / logStep else hz / fSp
    }

    private fun melToHzSlaney(mel: Double): Double {
        val fSp = 200.0 / 3.0
        val minLogHz = 1000.0
        val minLogMel = minLogHz / fSp
        val logStep = ln(6.4) / 27.0
        return if (mel >= minLogMel) minLogHz * kotlin.math.exp(logStep * (mel - minLogMel)) else fSp * mel
    }

    private fun buildGpt2ByteDecoder(): Map<Char, Int> {
        val bs = mutableListOf<Int>()
        for (b in '!'.code..'~'.code) bs += b
        for (b in '¡'.code..'¬'.code) bs += b
        for (b in '®'.code..'ÿ'.code) bs += b
        val cs = bs.toMutableList()
        var n = 0
        for (b in 0..255) {
            if (b !in bs) {
                bs += b
                cs += 256 + n
                n++
            }
        }
        return HashMap<Char, Int>(256).apply {
            for (i in bs.indices) put(cs[i].toChar(), bs[i])
        }
    }

    private fun round2(v: Double): Double =
        String.format(Locale.US, "%.2f", v).toDoubleOrNull() ?: v
}

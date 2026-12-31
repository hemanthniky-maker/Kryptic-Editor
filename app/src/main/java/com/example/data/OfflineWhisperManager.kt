package com.example.data

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import com.example.model.AiCaptionPlan
import com.example.model.OfflineWhisperState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlin.math.min

/**
 * Manages the on-demand downloadable Whisper Tiny (EN, INT8 quantized ~42 MB) offline speech model.
 * Model weights are NOT bundled inside the APK — they are downloaded only when the user taps
 * Download inside AI Settings / AI Subtitles, stored privately in `filesDir/ai_models/whisper_tiny_en/`,
 * and executed locally via ONNX Runtime (`com.microsoft.onnxruntime:onnxruntime-android`).
 */
object OfflineWhisperManager {

    private const val MODEL_DIR_NAME = "ai_models/whisper_tiny_en"
    private const val ENCODER_FILE = "encoder_model_quantized.onnx"
    private const val DECODER_FILE = "decoder_model_merged_quantized.onnx"
    private const val VOCAB_FILE = "vocab.json"
    private const val HF_BASE = "https://huggingface.co/onnx-community/whisper-tiny.en/resolve/main"

    private const val MIN_ENCODER_BYTES = 5_000_000L
    private const val MIN_DECODER_BYTES = 15_000_000L
    private const val MIN_VOCAB_BYTES = 200_000L
    const val APPROX_TOTAL_BYTES = 42_000_000L

    private const val NUM_DECODER_LAYERS = 4
    private const val NUM_HEADS = 6
    private const val HEAD_DIM = 64
    private const val MAX_DECODE_TOKENS = 384
    private const val CHUNK_OVERLAP_SEC = 1.0
    private const val SILENCE_SKIP_DBFS = -54.0

    data class ModelArtifact(
        val fileName: String,
        val url: String,
        val minBytes: Long,
        val approxBytes: Long,
        val label: String
    )

    internal val requiredArtifacts = listOf(
        ModelArtifact(
            fileName = ENCODER_FILE,
            url = "$HF_BASE/onnx/$ENCODER_FILE",
            minBytes = MIN_ENCODER_BYTES,
            approxBytes = 10_200_000L,
            label = "Encoder (10 MB)"
        ),
        ModelArtifact(
            fileName = DECODER_FILE,
            url = "$HF_BASE/onnx/$DECODER_FILE",
            minBytes = MIN_DECODER_BYTES,
            approxBytes = 30_800_000L,
            label = "Decoder (31 MB)"
        ),
        ModelArtifact(
            fileName = VOCAB_FILE,
            url = "$HF_BASE/$VOCAB_FILE",
            minBytes = MIN_VOCAB_BYTES,
            approxBytes = 836_000L,
            label = "Vocabulary (0.8 MB)"
        )
    )

    private val _state = MutableStateFlow<OfflineWhisperState>(OfflineWhisperState.NotInstalled)
    val state: StateFlow<OfflineWhisperState> = _state.asStateFlow()

    private val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sessionMutex = Mutex()
    private var downloadJob: Job? = null

    @Volatile
    private var activeCall: okhttp3.Call? = null

    @Volatile
    private var cachedEnv: OrtEnvironment? = null

    @Volatile
    private var cachedEncoder: OrtSession? = null

    @Volatile
    private var cachedDecoder: OrtSession? = null

    @Volatile
    private var cachedVocab: Map<Int, String>? = null

    private val downloadClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    fun modelDir(context: Context): File = File(context.filesDir, MODEL_DIR_NAME)

    fun isModelReady(context: Context): Boolean {
        val dir = modelDir(context)
        return requiredArtifacts.all { art ->
            val f = File(dir, art.fileName)
            f.exists() && f.isFile && f.length() >= art.minBytes
        }
    }

    fun installedSizeBytes(context: Context): Long {
        val dir = modelDir(context)
        if (!dir.exists()) return 0L
        return requiredArtifacts.sumOf { File(dir, it.fileName).takeIf { f -> f.exists() }?.length() ?: 0L }
    }

    fun refreshState(context: Context) {
        if (downloadJob?.isActive == true) return
        _state.value = if (isModelReady(context)) {
            OfflineWhisperState.Ready(
                sizeBytes = installedSizeBytes(context),
                variantLabel = "Whisper Tiny EN (INT8)"
            )
        } else {
            OfflineWhisperState.NotInstalled
        }
    }

    fun startDownload(context: Context) {
        if (downloadJob?.isActive == true) return
        val appCtx = context.applicationContext
        val dir = modelDir(appCtx)
        dir.mkdirs()

        _state.value = OfflineWhisperState.Downloading(
            progress = 0.01f,
            bytesRead = 0L,
            totalBytes = APPROX_TOTAL_BYTES,
            currentFileLabel = "Starting download…"
        )

        downloadJob = managerScope.launch {
            try {
                var completedBytes = 0L
                val totalApprox = requiredArtifacts.sumOf { it.approxBytes }

                for (artifact in requiredArtifacts) {
                    coroutineContext.ensureActive()
                    val dest = File(dir, artifact.fileName)
                    if (dest.exists() && dest.length() >= artifact.minBytes) {
                        completedBytes += dest.length()
                        continue
                    }
                    val part = File(dir, "${artifact.fileName}.part")
                    if (part.exists()) runCatching { part.delete() }

                    val downloaded = downloadArtifactWithRetry(
                        artifact = artifact,
                        partFile = part,
                        completedBefore = completedBytes,
                        totalExpected = maxOf(totalApprox, completedBytes + artifact.approxBytes)
                    )
                    if (downloaded < artifact.minBytes) {
                        runCatching { part.delete() }
                        throw IOException("Downloaded ${artifact.label} was incomplete ($downloaded bytes). Please retry.")
                    }
                    if (dest.exists()) dest.delete()
                    if (!part.renameTo(dest)) {
                        part.copyTo(dest, overwrite = true)
                        part.delete()
                    }
                    completedBytes += dest.length()
                }

                if (!isModelReady(appCtx)) {
                    throw IOException("Whisper Tiny files failed verification. Please try again.")
                }

                closeSessionsInternal()
                _state.value = OfflineWhisperState.Ready(
                    sizeBytes = installedSizeBytes(appCtx),
                    variantLabel = "Whisper Tiny EN (INT8)"
                )
            } catch (_: CancellationException) {
                cleanupPartFiles(dir)
                refreshState(appCtx)
            } catch (t: Throwable) {
                cleanupPartFiles(dir)
                val msg = t.message?.takeIf { it.isNotBlank() }
                    ?: "Download failed. Check your connection and retry."
                _state.value = OfflineWhisperState.Error(msg)
            } finally {
                activeCall = null
            }
        }
    }

    fun cancelDownload(context: Context) {
        activeCall?.cancel()
        activeCall = null
        downloadJob?.cancel()
        downloadJob = null
        cleanupPartFiles(modelDir(context))
        refreshState(context)
    }

    suspend fun deleteModel(context: Context) = withContext(Dispatchers.IO) {
        cancelDownload(context)
        sessionMutex.withLock {
            closeSessionsInternal()
        }
        runCatching {
            val dir = modelDir(context)
            if (dir.exists()) dir.deleteRecursively()
        }
        _state.value = OfflineWhisperState.NotInstalled
    }

    private suspend fun downloadArtifactWithRetry(
        artifact: ModelArtifact,
        partFile: File,
        completedBefore: Long,
        totalExpected: Long,
        maxAttempts: Int = 2
    ): Long {
        var lastError: Throwable? = null
        repeat(maxAttempts) { attempt ->
            coroutineContext.ensureActive()
            try {
                return streamDownloadFile(artifact, partFile, completedBefore, totalExpected)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                lastError = t
                runCatching { partFile.delete() }
                if (attempt + 1 < maxAttempts) {
                    kotlinx.coroutines.delay(900L)
                }
            }
        }
        throw lastError ?: IOException("Failed to download ${artifact.label}")
    }

    private suspend fun streamDownloadFile(
        artifact: ModelArtifact,
        partFile: File,
        completedBefore: Long,
        totalExpected: Long
    ): Long {
        val request = Request.Builder()
            .url(artifact.url)
            .header("User-Agent", "KrypticEditor-Android/1.0")
            .get()
            .build()
        val call = downloadClient.newCall(request)
        activeCall = call
        call.execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("HTTP ${response.code} downloading ${artifact.label}")
            }
            val body = response.body ?: throw IOException("Empty response for ${artifact.label}")
            val contentLen = body.contentLength().takeIf { it > 0L } ?: artifact.approxBytes
            val estTotal = maxOf(totalExpected, completedBefore + contentLen)
            var fileRead = 0L
            var lastEmit = 0L
            body.byteStream().use { input ->
                FileOutputStream(partFile).use { out ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buf)
                        if (read < 0) break
                        out.write(buf, 0, read)
                        fileRead += read
                        val now = System.currentTimeMillis()
                        if (now - lastEmit >= 120L) {
                            lastEmit = now
                            val overall = completedBefore + fileRead
                            val frac = (overall.toFloat() / estTotal.toFloat()).coerceIn(0.01f, 0.99f)
                            _state.value = OfflineWhisperState.Downloading(
                                progress = frac,
                                bytesRead = overall,
                                totalBytes = estTotal,
                                currentFileLabel = artifact.label
                            )
                        }
                    }
                    out.flush()
                }
            }
            return fileRead
        }
    }

    private fun cleanupPartFiles(dir: File) {
        if (!dir.exists()) return
        dir.listFiles { f -> f.name.endsWith(".part") }?.forEach { f ->
            runCatching { f.delete() }
        }
    }

    private fun closeSessionsInternal() {
        runCatching { cachedEncoder?.close() }
        runCatching { cachedDecoder?.close() }
        cachedEncoder = null
        cachedDecoder = null
        cachedVocab = null
    }

    private suspend fun ensureLoadedLocked(context: Context): Boolean = withContext(Dispatchers.IO) {
        if (!isModelReady(context)) return@withContext false
        if (cachedEncoder != null && cachedDecoder != null && cachedVocab != null) return@withContext true

        val dir = modelDir(context)
        val env = cachedEnv ?: OrtEnvironment.getEnvironment().also { cachedEnv = it }
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(2, 4))
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
        }
        val vocabText = File(dir, VOCAB_FILE).readText(Charsets.UTF_8)
        val vocab = WhisperAudioFrontend.parseVocabJson(vocabText)
        if (vocab.isEmpty()) return@withContext false

        val encoder = env.createSession(File(dir, ENCODER_FILE).absolutePath, opts)
        val decoder = env.createSession(File(dir, DECODER_FILE).absolutePath, opts)
        cachedVocab = vocab
        cachedEncoder = encoder
        cachedDecoder = decoder
        true
    }

    /**
     * Transcribes 16 kHz mono 16-bit PCM bytes across the ENTIRE clip using 30s windows with 1s overlap.
     * Skips near-silent windows cleanly so late-onset dialogue (0:10+, 2:00+) is always captured and
     * ambient/silent B-roll returns an empty list with minimal CPU cost.
     */
    suspend fun transcribePcm(
        context: Context,
        pcmBytes: ByteArray,
        onProgress: (Float, String) -> Unit = { _, _ -> }
    ): Result<List<AiCaptionPlan>> = withContext(Dispatchers.Default) {
        if (pcmBytes.size < WhisperAudioFrontend.SAMPLE_RATE / 4) {
            return@withContext Result.success(emptyList())
        }
        sessionMutex.withLock {
            runCatching {
                val loaded = ensureLoadedLocked(context)
                if (!loaded) {
                    throw IllegalStateException("Offline Whisper Tiny model is not downloaded yet.")
                }
                val env = cachedEnv ?: error("ONNX Runtime environment unavailable.")
                val encoder = cachedEncoder ?: error("Whisper encoder unavailable.")
                val decoder = cachedDecoder ?: error("Whisper decoder unavailable.")
                val vocab = cachedVocab ?: error("Whisper vocabulary unavailable.")

                val samples = WhisperAudioFrontend.pcm16ToFloatArray(pcmBytes)
                val totalSec = samples.size.toDouble() / WhisperAudioFrontend.SAMPLE_RATE.toDouble()
                val chunkSamples = WhisperAudioFrontend.CHUNK_SAMPLES
                val stepSamples = ((WhisperAudioFrontend.CHUNK_SECONDS - CHUNK_OVERLAP_SEC) * WhisperAudioFrontend.SAMPLE_RATE).toInt()
                val allCues = mutableListOf<AiCaptionPlan>()

                var startIdx = 0
                val totalChunks = maxOf(1, ((samples.size - 1) / stepSamples) + 1)
                var chunkIndex = 0

                while (startIdx < samples.size) {
                    coroutineContext.ensureActive()
                    val endIdx = min(samples.size, startIdx + chunkSamples)
                    val chunkOffsetSec = startIdx.toDouble() / WhisperAudioFrontend.SAMPLE_RATE.toDouble()
                    val chunkDurSec = (endIdx - startIdx).toDouble() / WhisperAudioFrontend.SAMPLE_RATE.toDouble()
                    val rmsDbfs = WhisperAudioFrontend.computeRmsDbfs(samples, startIdx, endIdx)

                    onProgress(
                        (chunkIndex.toFloat() / totalChunks.toFloat()).coerceIn(0.05f, 0.95f),
                        "Whisper Tiny transcribing ${chunkIndex + 1}/$totalChunks…"
                    )

                    if (chunkDurSec >= 0.35 && rmsDbfs > SILENCE_SKIP_DBFS) {
                        val slice = samples.copyOfRange(startIdx, endIdx)
                        val generated = runWhisperChunk(env, encoder, decoder, slice)
                        val chunkCues = WhisperAudioFrontend.parseTimestampedSegments(
                            generatedTokens = generated,
                            idToToken = vocab,
                            chunkOffsetSec = chunkOffsetSec,
                            chunkDurationSec = chunkDurSec
                        )
                        allCues += chunkCues
                    }
                    chunkIndex++
                    if (endIdx >= samples.size) break
                    startIdx += stepSamples
                }

                WhisperAudioFrontend.filterHallucinatedCues(allCues)
                    .filter { it.startSec < totalSec && it.endSec > it.startSec + 0.05 }
            }
        }
    }

    private fun runWhisperChunk(
        env: OrtEnvironment,
        encoder: OrtSession,
        decoder: OrtSession,
        samples: FloatArray
    ): List<Int> {
        val mel = WhisperAudioFrontend.computeLogMelSpectrogram(samples)
        val melShape = longArrayOf(1L, WhisperAudioFrontend.N_MELS.toLong(), WhisperAudioFrontend.N_FRAMES.toLong())
        val encoderInputName = encoder.inputNames.firstOrNull() ?: "input_features"
        val melTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(mel), melShape)

        var encoderHiddenTensor: OnnxTensor? = null
        var ownedEncoderResult: OrtSession.Result? = null
        try {
            ownedEncoderResult = encoder.run(mapOf(encoderInputName to melTensor))
            val encOutVal = ownedEncoderResult[0].value as? Array<Array<FloatArray>>
                ?: return emptyList()
            encoderHiddenTensor = OnnxTensor.createTensor(env, encOutVal)

            val pastNames = decoder.inputNames.filter { it.startsWith("past_key_values.") }.sorted()
            val presentCache = mutableMapOf<String, OnnxTensor>()
            val initialPlaceholders = mutableListOf<OnnxTensor>()
            val closedPlaceholders = mutableSetOf<OnnxTensor>()
            val ownedStepResults = mutableListOf<OrtSession.Result>()

            try {
                // Initialize empty past_key_values [1, 6, 0, 64]
                val emptyShape = longArrayOf(1L, NUM_HEADS.toLong(), 0L, HEAD_DIM.toLong())
                for (name in pastNames) {
                    val emptyTensor = OnnxTensor.createTensor(env, FloatBuffer.allocate(0), emptyShape)
                    presentCache[name] = emptyTensor
                    initialPlaceholders += emptyTensor
                }

                // Initial prompt tokens: <|startoftranscript|>, <|transcribe|> (timestamp mode enabled)
                var currentTokens = longArrayOf(
                    WhisperAudioFrontend.TOKEN_SOT.toLong(),
                    WhisperAudioFrontend.TOKEN_TRANSCRIBE.toLong()
                )
                val generated = mutableListOf<Int>()

                for (step in 0 until MAX_DECODE_TOKENS) {
                    val useCache = step > 0
                    val inputs = mutableMapOf<String, OnnxTensor>()
                    val inputIdsTensor = OnnxTensor.createTensor(
                        env,
                        LongBuffer.wrap(currentTokens),
                        longArrayOf(1L, currentTokens.size.toLong())
                    )
                    val useCacheTensor = OnnxTensor.createTensor(
                        env,
                        ByteBuffer.wrap(byteArrayOf(if (useCache) 1 else 0)),
                        longArrayOf(1L),
                        ai.onnxruntime.OnnxJavaType.BOOL
                    )
                    inputs["input_ids"] = inputIdsTensor
                    inputs["encoder_hidden_states"] = encoderHiddenTensor
                    if ("use_cache_branch" in decoder.inputNames) {
                        inputs["use_cache_branch"] = useCacheTensor
                    }
                    for ((k, v) in presentCache) {
                        inputs[k] = v
                    }

                    val stepResult = try {
                        decoder.run(inputs)
                    } finally {
                        inputIdsTensor.close()
                        useCacheTensor.close()
                    }
                    ownedStepResults += stepResult

                    val logitsVal = stepResult[0].value as? Array<Array<FloatArray>> ?: break
                    val lastLogits = logitsVal[0][logitsVal[0].lastIndex]
                    val nextToken = argmaxWithSimpleRepetitionGuard(lastLogits, generated)

                    if (nextToken == WhisperAudioFrontend.TOKEN_EOT) break
                    generated += nextToken
                    currentTokens = longArrayOf(nextToken.toLong())

                    // Update past_key_values from present.* outputs (outputs[1..])
                    for (i in pastNames.indices) {
                        val keyName = pastNames[i]
                        if (!useCache || keyName.contains(".decoder.")) {
                            val outIdx = i + 1
                            if (outIdx < stepResult.size()) {
                                val nextTensorVal = stepResult[outIdx] as? OnnxTensor
                                if (nextTensorVal != null) {
                                    if (!useCache) {
                                        presentCache[keyName]?.let { old ->
                                            if (closedPlaceholders.add(old)) {
                                                runCatching { old.close() }
                                            }
                                        }
                                    }
                                    presentCache[keyName] = nextTensorVal
                                }
                            }
                        }
                    }
                }
                return generated
            } finally {
                // Close any empty placeholder tensors that were not already closed after step 0
                initialPlaceholders.forEach { t ->
                    if (closedPlaceholders.add(t)) {
                        runCatching { t.close() }
                    }
                }
                ownedStepResults.forEach { res -> runCatching { res.close() } }
            }
        } finally {
            runCatching { encoderHiddenTensor?.close() }
            runCatching { ownedEncoderResult?.close() }
            runCatching { melTensor.close() }
        }
    }

    private fun argmaxWithSimpleRepetitionGuard(logits: FloatArray, generated: List<Int>): Int {
        var bestIdx = WhisperAudioFrontend.TOKEN_EOT
        var bestVal = Float.NEGATIVE_INFINITY
        val recentCount = generated.takeLast(8).groupingBy { it }.eachCount()
        val recentTsCount = generated.takeLast(6)
            .filter { it >= WhisperAudioFrontend.TOKEN_TIMESTAMP_BEGIN }
            .groupingBy { it }
            .eachCount()
        val lastToken = generated.lastOrNull()

        for (i in logits.indices) {
            // Suppress <|notimestamps|> and <|startoftranscript|> during generation
            if (i == WhisperAudioFrontend.TOKEN_SOT || i == WhisperAudioFrontend.TOKEN_NO_TIMESTAMPS) continue
            var score = logits[i]
            val seen = recentCount[i] ?: 0
            if (seen >= 3 && i < WhisperAudioFrontend.TOKEN_EOT) {
                score -= 2.5f * (seen - 2)
            }
            if (i in WhisperAudioFrontend.TOKEN_TIMESTAMP_BEGIN..WhisperAudioFrontend.TOKEN_TIMESTAMP_END) {
                val tsSeen = recentTsCount[i] ?: 0
                if (tsSeen >= 2) {
                    score -= 4.0f * (tsSeen - 1)
                }
                if (lastToken == i) {
                    score -= 6.0f
                }
            }
            if (score > bestVal) {
                bestVal = score
                bestIdx = i
            }
        }
        return bestIdx
    }
}

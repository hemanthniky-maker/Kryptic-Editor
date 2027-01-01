package com.example.data

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.os.StatFs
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
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlin.math.min

/**
 * Manages the on-demand downloadable **Whisper Large v2** (Multilingual, 4-bit block quantized ~1.17 GB)
 * offline speech model.
 *
 * Weights are NEVER bundled inside the APK — they are downloaded only when the user taps Download
 * inside AI Settings / AI Subtitles, stored privately in `filesDir/ai_models/whisper_large_v2/`,
 * and executed locally via ONNX Runtime (`com.microsoft.onnxruntime:onnxruntime-android`) using
 * memory-safe sequential passes (Encoder pass -> release encoder -> Decoder pass -> release decoder)
 * so 1.2 GB of weights never remain pinned in RAM alongside video playback or FFmpeg export.
 */
object OfflineWhisperManager {

    private const val MODEL_DIR_NAME = "ai_models/whisper_large_v2"
    private const val LEGACY_TINY_DIR_NAME = "ai_models/whisper_tiny_en"

    private const val ENCODER_FILE = "encoder_model_q4.onnx"
    private const val DECODER_FILE = "decoder_model_merged_q4.onnx"
    private const val VOCAB_FILE = "vocab.json"
    private const val HF_BASE = "https://huggingface.co/onnx-community/whisper-large-v2-ONNX/resolve/main"

    private const val MIN_ENCODER_BYTES = 380_000_000L
    private const val MIN_DECODER_BYTES = 700_000_000L
    private const val MIN_VOCAB_BYTES = 800_000L
    private const val MIN_REQUIRED_FREE_BYTES = 1_350_000_000L
    const val APPROX_TOTAL_BYTES = 1_222_468_866L
    const val VARIANT_LABEL = "Whisper Large v2 (Q4 · Multilingual)"

    // Whisper Large v2 transformer dimensions (config.json)
    private const val NUM_DECODER_LAYERS = 32
    private const val NUM_HEADS = 20
    private const val HEAD_DIM = 64
    private const val MAX_DECODE_TOKENS = 440 // leaves room for 3 prompt tokens within max_target_positions=448
    private const val ENCODE_DECODE_BATCH_CHUNKS = 4
    private const val CHUNK_SILENCE_MEAN_DBFS = -64.0
    private const val CHUNK_SILENCE_PEAK_1S_DBFS = -50.0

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
            approxBytes = 424_178_651L,
            label = "Encoder (405 MB)"
        ),
        ModelArtifact(
            fileName = DECODER_FILE,
            url = "$HF_BASE/onnx/$DECODER_FILE",
            minBytes = MIN_DECODER_BYTES,
            approxBytes = 797_253_631L,
            label = "Decoder (760 MB)"
        ),
        ModelArtifact(
            fileName = VOCAB_FILE,
            url = "$HF_BASE/$VOCAB_FILE",
            minBytes = MIN_VOCAB_BYTES,
            approxBytes = 1_036_584L,
            label = "Vocabulary (1.0 MB)"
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

    private val downloadClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(180, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    fun modelDir(context: Context): File = File(context.filesDir, MODEL_DIR_NAME)

    private fun legacyTinyDir(context: Context): File = File(context.filesDir, LEGACY_TINY_DIR_NAME)

    private fun cleanupLegacyTinyDir(context: Context) {
        runCatching {
            val old = legacyTinyDir(context)
            if (old.exists()) old.deleteRecursively()
        }
    }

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
                variantLabel = VARIANT_LABEL
            )
        } else {
            OfflineWhisperState.NotInstalled
        }
    }

    fun startDownload(context: Context) {
        if (downloadJob?.isActive == true) return
        val appCtx = context.applicationContext
        cleanupLegacyTinyDir(appCtx)
        val dir = modelDir(appCtx)
        dir.mkdirs()

        // Verify internal storage capacity before starting a ~1.17 GB download
        val remainingNeeded = requiredArtifacts.sumOf { art ->
            val f = File(dir, art.fileName)
            if (f.exists() && f.length() >= art.minBytes) 0L else art.approxBytes
        }
        if (remainingNeeded > 0L) {
            val availBytes = runCatching { StatFs(dir.absolutePath).availableBytes }.getOrDefault(Long.MAX_VALUE)
            val neededWithBuffer = min(MIN_REQUIRED_FREE_BYTES, remainingNeeded + 120_000_000L)
            if (availBytes < neededWithBuffer) {
                val availGb = String.format(java.util.Locale.US, "%.2f", availBytes / (1024.0 * 1024.0 * 1024.0))
                val reqGb = String.format(java.util.Locale.US, "%.2f", neededWithBuffer / (1024.0 * 1024.0 * 1024.0))
                _state.value = OfflineWhisperState.Error(
                    "Need ~$reqGb GB free storage for Whisper Large v2 (only $availGb GB free)."
                )
                return
            }
        }

        _state.value = OfflineWhisperState.Downloading(
            progress = 0.01f,
            bytesRead = 0L,
            totalBytes = APPROX_TOTAL_BYTES,
            currentFileLabel = "Starting Whisper Large v2…"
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
                    throw IOException("Whisper Large v2 files failed verification. Please try again.")
                }

                _state.value = OfflineWhisperState.Ready(
                    sizeBytes = installedSizeBytes(appCtx),
                    variantLabel = VARIANT_LABEL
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
            cleanupLegacyTinyDir(context)
            runCatching {
                val dir = modelDir(context)
                if (dir.exists()) dir.deleteRecursively()
            }
        }
        _state.value = OfflineWhisperState.NotInstalled
    }

    private suspend fun downloadArtifactWithRetry(
        artifact: ModelArtifact,
        partFile: File,
        completedBefore: Long,
        totalExpected: Long,
        maxAttempts: Int = 3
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
                    kotlinx.coroutines.delay(1200L)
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
                    val buf = ByteArray(64 * 1024)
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

    private fun createSessionOptions(): OrtSession.SessionOptions =
        OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(2, 6))
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            setMemoryPatternOptimization(true)
        }

    private data class ChunkWindow(
        val startIdx: Int,
        val endIdx: Int,
        val offsetSec: Double,
        val durSec: Double
    )

    private data class EncodedChunk(
        val window: ChunkWindow,
        val hiddenStates: Array<Array<FloatArray>>
    )

    /**
     * Splits PCM samples into <=30s speech-active windows aligned at natural quiet pauses between 20s..29.5s
     * so words are not clipped mid-syllable at chunk boundaries.
     */
    private fun buildActiveChunkWindows(samples: FloatArray): List<ChunkWindow> {
        val sr = WhisperAudioFrontend.SAMPLE_RATE
        val maxSamples = WhisperAudioFrontend.CHUNK_SAMPLES
        val minCutOffset = (sr * 20).coerceAtMost(maxSamples - sr)
        val maxCutOffset = (sr * 29.5).toInt().coerceAtMost(maxSamples)
        val subWin = sr / 4 // 250ms RMS probe for pause detection
        val overlapBack = (sr * 0.45).toInt()

        val windows = mutableListOf<ChunkWindow>()
        var startIdx = 0
        while (startIdx < samples.size) {
            val hardEnd = min(samples.size, startIdx + maxSamples)
            val chosenEnd = if (hardEnd >= samples.size) {
                samples.size
            } else {
                // Find the quietest 250ms pause inside [start + 20s .. start + 29.5s]
                var bestEnd = (startIdx + maxCutOffset).coerceAtMost(samples.size)
                var bestDb = Double.POSITIVE_INFINITY
                var probe = startIdx + minCutOffset
                while (probe + subWin <= startIdx + maxCutOffset) {
                    val db = WhisperAudioFrontend.computeRmsDbfs(samples, probe, probe + subWin)
                    if (db < bestDb) {
                        bestDb = db
                        bestEnd = probe + subWin / 2
                    }
                    probe += subWin / 2
                }
                bestEnd.coerceIn(startIdx + sr, hardEnd)
            }

            val durSec = (chosenEnd - startIdx).toDouble() / sr.toDouble()
            if (durSec >= 0.35) {
                val meanDb = WhisperAudioFrontend.computeRmsDbfs(samples, startIdx, chosenEnd)
                val peak1sDb = WhisperAudioFrontend.computePeakSubWindowRmsDbfs(samples, startIdx, chosenEnd)
                if (meanDb > CHUNK_SILENCE_MEAN_DBFS || peak1sDb > CHUNK_SILENCE_PEAK_1S_DBFS) {
                    windows += ChunkWindow(
                        startIdx = startIdx,
                        endIdx = chosenEnd,
                        offsetSec = startIdx.toDouble() / sr.toDouble(),
                        durSec = durSec
                    )
                }
            }
            if (chosenEnd >= samples.size) break
            startIdx = maxOf(startIdx + sr, chosenEnd - overlapBack)
        }
        return windows
    }

    /**
     * Transcribes 16 kHz mono 16-bit PCM bytes across the ENTIRE clip using Whisper Large v2 (Q4).
     * Processes chunks in sequential batches (Encoder pass -> close encoder -> Decoder pass -> close decoder)
     * so encoder + decoder weights never co-exist in RAM simultaneously.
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
                val appCtx = context.applicationContext
                if (!isModelReady(appCtx)) {
                    throw IllegalStateException("Offline Whisper Large v2 model is not downloaded yet.")
                }
                val dir = modelDir(appCtx)
                val env = cachedEnv ?: OrtEnvironment.getEnvironment().also { cachedEnv = it }
                val vocabText = File(dir, VOCAB_FILE).readText(Charsets.UTF_8)
                val vocab = WhisperAudioFrontend.parseVocabJson(vocabText)
                if (vocab.isEmpty()) {
                    throw IllegalStateException("Whisper Large v2 vocabulary failed to load.")
                }

                val samples = WhisperAudioFrontend.pcm16ToFloatArray(pcmBytes)
                val totalSec = samples.size.toDouble() / WhisperAudioFrontend.SAMPLE_RATE.toDouble()
                val activeWindows = buildActiveChunkWindows(samples)
                if (activeWindows.isEmpty()) {
                    return@runCatching emptyList()
                }

                val encoderPath = File(dir, ENCODER_FILE).absolutePath
                val decoderPath = File(dir, DECODER_FILE).absolutePath
                val allCues = mutableListOf<AiCaptionPlan>()
                val batches = activeWindows.chunked(ENCODE_DECODE_BATCH_CHUNKS)
                var processedCount = 0

                for (batch in batches) {
                    coroutineContext.ensureActive()

                    // Pass 1: Encode batch then immediately close encoder to free ~405 MB RAM
                    val encodedBatch = mutableListOf<EncodedChunk>()
                    createSessionOptions().use { opts ->
                        env.createSession(encoderPath, opts).use { encoder ->
                            for (win in batch) {
                                coroutineContext.ensureActive()
                                onProgress(
                                    ((processedCount + encodedBatch.size).toFloat() / (activeWindows.size * 2f)).coerceIn(0.05f, 0.9f),
                                    "Whisper Large v2 encoding ${processedCount + encodedBatch.size + 1}/${activeWindows.size}…"
                                )
                                val slice = samples.copyOfRange(win.startIdx, win.endIdx)
                                val hidden = runEncoder(env, encoder, slice)
                                if (hidden != null) {
                                    encodedBatch += EncodedChunk(win, hidden)
                                }
                            }
                        }
                    }

                    if (encodedBatch.isEmpty()) {
                        processedCount += batch.size
                        continue
                    }

                    // Pass 2: Decode batch then immediately close decoder to free ~760 MB RAM
                    val overflowWindows = mutableListOf<ChunkWindow>()
                    createSessionOptions().use { opts ->
                        env.createSession(decoderPath, opts).use { decoder ->
                            for (item in encodedBatch) {
                                coroutineContext.ensureActive()
                                val stepIndex = processedCount + 1
                                onProgress(
                                    ((activeWindows.size + processedCount).toFloat() / (activeWindows.size * 2f)).coerceIn(0.1f, 0.96f),
                                    "Whisper Large v2 transcribing $stepIndex/${activeWindows.size}…"
                                )
                                val generated = runDecoder(env, decoder, item.hiddenStates)
                                val chunkCues = WhisperAudioFrontend.parseTimestampedSegments(
                                    generatedTokens = generated,
                                    idToToken = vocab,
                                    chunkOffsetSec = item.window.offsetSec,
                                    chunkDurationSec = item.window.durSec
                                )
                                allCues += chunkCues

                                // Check if Whisper stopped significantly early while trailing speech remains
                                val lastTsSec = WhisperAudioFrontend.findLastTimestampSec(generated, item.window.durSec)
                                if (lastTsSec != null && lastTsSec < item.window.durSec - 3.5 && lastTsSec >= 1.5) {
                                    val remStart = item.window.startIdx +
                                        (lastTsSec * WhisperAudioFrontend.SAMPLE_RATE).toInt()
                                    val remEnd = item.window.endIdx
                                    if (remEnd - remStart >= WhisperAudioFrontend.SAMPLE_RATE) {
                                        val remPeakDb = WhisperAudioFrontend.computePeakSubWindowRmsDbfs(samples, remStart, remEnd)
                                        if (remPeakDb > -48.0) {
                                            overflowWindows += ChunkWindow(
                                                startIdx = remStart,
                                                endIdx = remEnd,
                                                offsetSec = remStart.toDouble() / WhisperAudioFrontend.SAMPLE_RATE.toDouble(),
                                                durSec = (remEnd - remStart).toDouble() / WhisperAudioFrontend.SAMPLE_RATE.toDouble()
                                            )
                                        }
                                    }
                                }
                                processedCount++
                            }
                        }
                    }

                    // Transcribe any early-EOT tail windows cleanly
                    if (overflowWindows.isNotEmpty()) {
                        val overflowEncoded = mutableListOf<EncodedChunk>()
                        createSessionOptions().use { opts ->
                            env.createSession(encoderPath, opts).use { encoder ->
                                for (ow in overflowWindows) {
                                    coroutineContext.ensureActive()
                                    val hidden = runEncoder(env, encoder, samples.copyOfRange(ow.startIdx, ow.endIdx))
                                    if (hidden != null) overflowEncoded += EncodedChunk(ow, hidden)
                                }
                            }
                        }
                        if (overflowEncoded.isNotEmpty()) {
                            createSessionOptions().use { opts ->
                                env.createSession(decoderPath, opts).use { decoder ->
                                    for (item in overflowEncoded) {
                                        coroutineContext.ensureActive()
                                        val generated = runDecoder(env, decoder, item.hiddenStates)
                                        allCues += WhisperAudioFrontend.parseTimestampedSegments(
                                            generatedTokens = generated,
                                            idToToken = vocab,
                                            chunkOffsetSec = item.window.offsetSec,
                                            chunkDurationSec = item.window.durSec
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                WhisperAudioFrontend.filterHallucinatedCues(allCues)
                    .filter { it.startSec < totalSec && it.endSec > it.startSec + 0.05 }
            }
        }
    }

    private fun runEncoder(
        env: OrtEnvironment,
        encoder: OrtSession,
        samples: FloatArray
    ): Array<Array<FloatArray>>? {
        val mel = WhisperAudioFrontend.computeLogMelSpectrogram(samples)
        val melShape = longArrayOf(1L, WhisperAudioFrontend.N_MELS.toLong(), WhisperAudioFrontend.N_FRAMES.toLong())
        val encoderInputName = encoder.inputNames.firstOrNull() ?: "input_features"
        val melTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(mel), melShape)
        return try {
            encoder.run(mapOf(encoderInputName to melTensor)).use { res ->
                @Suppress("UNCHECKED_CAST")
                res[0].value as? Array<Array<FloatArray>>
            }
        } finally {
            runCatching { melTensor.close() }
        }
    }

    private fun runDecoder(
        env: OrtEnvironment,
        decoder: OrtSession,
        encOutVal: Array<Array<FloatArray>>
    ): List<Int> {
        val encoderHiddenTensor = OnnxTensor.createTensor(env, encOutVal)
        val pastNames = decoder.inputNames.filter { it.startsWith("past_key_values.") }
        val presentCache = mutableMapOf<String, OnnxTensor>()
        val initialPlaceholders = mutableListOf<OnnxTensor>()
        val closedPlaceholders = mutableSetOf<OnnxTensor>()
        val ownedStepResults = mutableListOf<OrtSession.Result>()

        try {
            // Initialize empty past_key_values [1, 20, 0, 64]
            val emptyShape = longArrayOf(1L, NUM_HEADS.toLong(), 0L, HEAD_DIM.toLong())
            for (name in pastNames) {
                val emptyTensor = OnnxTensor.createTensor(env, FloatBuffer.allocate(0), emptyShape)
                presentCache[name] = emptyTensor
                initialPlaceholders += emptyTensor
            }

            // Whisper Large v2 multilingual prompt sequence via KV cache:
            // step 0: [<|startoftranscript|>] (useCache=false) -> auto-detect language token [50259..50357]
            // step 1: [detectedLangToken] (useCache=true) -> next forced token <|transcribe|> (50359)
            // step 2: [<|transcribe|>] (useCache=true) -> predicts first timestamp / text token
            var currentTokens = longArrayOf(WhisperAudioFrontend.TOKEN_SOT.toLong())
            var detectedLangToken = WhisperAudioFrontend.TOKEN_LANG_EN
            val generated = mutableListOf<Int>()
            var lastTimestampToken: Int? = null
            var hasEmittedTextToken = false
            val totalSteps = MAX_DECODE_TOKENS + 2

            for (step in 0 until totalSteps) {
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

                @Suppress("UNCHECKED_CAST")
                val logitsVal = stepResult[0].value as? Array<Array<FloatArray>> ?: break
                val lastLogits = logitsVal[0][logitsVal[0].lastIndex]

                // Update past_key_values by exact output tensor name ("past_key_values.*" -> "present.*")
                // so multi-digit layer indices (0..31) are never scrambled by lexicographic sorting.
                for (keyName in pastNames) {
                    if (!useCache || keyName.contains(".decoder.")) {
                        val presentName = keyName.replaceFirst("past_key_values.", "present.")
                        val nextTensorVal = stepResult.get(presentName).orElse(null) as? OnnxTensor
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

                when (step) {
                    0 -> {
                        // Auto-detect language from logits
                        detectedLangToken = pickLanguageToken(lastLogits)
                        currentTokens = longArrayOf(detectedLangToken.toLong())
                    }
                    1 -> {
                        currentTokens = longArrayOf(WhisperAudioFrontend.TOKEN_TRANSCRIBE.toLong())
                    }
                    else -> {
                        val nextToken = argmaxWithWhisperGuards(
                            logits = lastLogits,
                            generated = generated,
                            isFirstGeneratedStep = (step == 2),
                            hasEmittedTextToken = hasEmittedTextToken,
                            lastTimestampToken = lastTimestampToken
                        )
                        if (nextToken == WhisperAudioFrontend.TOKEN_EOT) break
                        if (nextToken in WhisperAudioFrontend.TOKEN_TIMESTAMP_BEGIN..WhisperAudioFrontend.TOKEN_TIMESTAMP_END) {
                            lastTimestampToken = nextToken
                        } else if (nextToken < WhisperAudioFrontend.TOKEN_EOT) {
                            hasEmittedTextToken = true
                        }
                        generated += nextToken
                        currentTokens = longArrayOf(nextToken.toLong())
                    }
                }
            }
            return generated
        } finally {
            initialPlaceholders.forEach { t ->
                if (closedPlaceholders.add(t)) {
                    runCatching { t.close() }
                }
            }
            ownedStepResults.forEach { res -> runCatching { res.close() } }
            runCatching { encoderHiddenTensor.close() }
        }
    }

    private fun pickLanguageToken(logits: FloatArray): Int {
        var bestId = WhisperAudioFrontend.TOKEN_LANG_EN
        var bestVal = Float.NEGATIVE_INFINITY
        val end = min(logits.lastIndex, WhisperAudioFrontend.TOKEN_LANG_END)
        for (id in WhisperAudioFrontend.TOKEN_LANG_BEGIN..end) {
            val v = logits[id]
            if (v > bestVal) {
                bestVal = v
                bestId = id
            }
        }
        return bestId
    }

    private fun argmaxWithWhisperGuards(
        logits: FloatArray,
        generated: List<Int>,
        isFirstGeneratedStep: Boolean,
        hasEmittedTextToken: Boolean,
        lastTimestampToken: Int?
    ): Int {
        var bestIdx = WhisperAudioFrontend.TOKEN_EOT
        var bestVal = Float.NEGATIVE_INFINITY
        val recentCount = generated.takeLast(8).groupingBy { it }.eachCount()
        val recentTsCount = generated.takeLast(6)
            .filter { it >= WhisperAudioFrontend.TOKEN_TIMESTAMP_BEGIN }
            .groupingBy { it }
            .eachCount()
        val lastToken = generated.lastOrNull()

        for (i in logits.indices) {
            // Suppress all non-speech control tokens (SOT, lang tags, translate, transcribe, prev, nospeech, notimestamps)
            if (i in WhisperAudioFrontend.TOKEN_SOT..WhisperAudioFrontend.TOKEN_NO_TIMESTAMPS) continue
            if (isFirstGeneratedStep && (i == WhisperAudioFrontend.TOKEN_SPACE || i == WhisperAudioFrontend.TOKEN_EOT)) {
                continue
            }
            // Prevent empty early-EOT collapse before any spoken token has been produced
            if (!hasEmittedTextToken && i == WhisperAudioFrontend.TOKEN_EOT && generated.size < 4) {
                continue
            }
            // Enforce monotonic timestamps inside a 30s chunk
            if (lastTimestampToken != null &&
                i in WhisperAudioFrontend.TOKEN_TIMESTAMP_BEGIN until lastTimestampToken
            ) {
                continue
            }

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

package com.example.data

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.os.StatFs
import com.example.model.AiCaptionPlan
import com.example.model.OfflineWhisperModel
import com.example.model.OfflineWhisperState
import com.example.model.TimeRangeSec
import com.example.util.KrypticDiagnostics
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
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlin.math.min

/**
 * Manages on-demand downloadable **Whisper** ONNX offline speech models:
 * - [OfflineWhisperModel.BASE] (~144 MB, 80-mel, 6 decoder layers)
 * - [OfflineWhisperModel.SMALL] (~300 MB, 80-mel, 12 decoder layers)
 * - [OfflineWhisperModel.LARGE_V3_TURBO] (~760 MB, 128-mel, 4 decoder layers)
 *
 * Weights are NEVER bundled inside the APK — they are downloaded only when the user taps Download,
 * stored privately under `filesDir/ai_models/<model_id>/`, and executed locally via ONNX Runtime
 * using memory-safe sequential passes (Encoder pass -> close encoder -> Decoder pass -> close decoder).
 */
object OfflineWhisperManager {

    private const val LEGACY_TINY_DIR_NAME = "ai_models/whisper_tiny_en"
    private const val LEGACY_LARGE_V2_DIR_NAME = "ai_models/whisper_large_v2"

    private const val ENCODER_FILE = "encoder_model_q4.onnx"
    private const val DECODER_FILE = "decoder_model_merged_q4.onnx"
    private const val VOCAB_FILE = "vocab.json"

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

    internal fun requiredArtifacts(model: OfflineWhisperModel): List<ModelArtifact> = listOf(
        ModelArtifact(
            fileName = ENCODER_FILE,
            url = "${model.hfBaseUrl}/onnx/$ENCODER_FILE",
            minBytes = model.encoderMinBytes,
            approxBytes = model.encoderApproxBytes,
            label = "${model.shortLabel} Encoder (${model.encoderApproxBytes / (1024L * 1024L)} MB)"
        ),
        ModelArtifact(
            fileName = DECODER_FILE,
            url = "${model.hfBaseUrl}/onnx/$DECODER_FILE",
            minBytes = model.decoderMinBytes,
            approxBytes = model.decoderApproxBytes,
            label = "${model.shortLabel} Decoder (${model.decoderApproxBytes / (1024L * 1024L)} MB)"
        ),
        ModelArtifact(
            fileName = VOCAB_FILE,
            url = "${model.hfBaseUrl}/$VOCAB_FILE",
            minBytes = model.vocabMinBytes,
            approxBytes = model.vocabApproxBytes,
            label = "Vocabulary (1.0 MB)"
        )
    )

    private val _state = MutableStateFlow<OfflineWhisperState>(OfflineWhisperState.NotInstalled)
    val state: StateFlow<OfflineWhisperState> = _state.asStateFlow()

    private val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sessionMutex = Mutex()
    private var downloadJob: Job? = null

    @Volatile
    private var downloadingModel: OfflineWhisperModel? = null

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

    fun modelDir(
        context: Context,
        model: OfflineWhisperModel = OfflineWhisperModel.SMALL
    ): File = File(context.filesDir, model.dirName)

    internal fun legacyDirs(context: Context): List<File> = listOf(
        File(context.filesDir, LEGACY_TINY_DIR_NAME),
        File(context.filesDir, LEGACY_LARGE_V2_DIR_NAME)
    )

    fun cleanupLegacyDirs(context: Context) {
        legacyDirs(context).forEach { old ->
            runCatching {
                if (old.exists()) old.deleteRecursively()
            }
        }
    }

    fun isModelReady(
        context: Context,
        model: OfflineWhisperModel = OfflineWhisperModel.SMALL
    ): Boolean {
        val dir = modelDir(context, model)
        return requiredArtifacts(model).all { art ->
            val f = File(dir, art.fileName)
            f.exists() && f.isFile && f.length() >= art.minBytes
        }
    }

    fun installedModels(context: Context): Set<OfflineWhisperModel> =
        OfflineWhisperModel.entries.filter { isModelReady(context, it) }.toSet()

    fun installedSizeBytes(
        context: Context,
        model: OfflineWhisperModel = OfflineWhisperModel.SMALL
    ): Long {
        val dir = modelDir(context, model)
        if (!dir.exists()) return 0L
        return requiredArtifacts(model).sumOf { art ->
            File(dir, art.fileName).takeIf { f -> f.exists() }?.length() ?: 0L
        }
    }

    fun resolveBestInstalledModel(
        context: Context,
        preferred: OfflineWhisperModel
    ): OfflineWhisperModel? {
        if (isModelReady(context, preferred)) return preferred
        return listOf(
            OfflineWhisperModel.LARGE_V3_TURBO,
            OfflineWhisperModel.SMALL,
            OfflineWhisperModel.BASE
        ).firstOrNull { isModelReady(context, it) }
    }

    fun refreshState(
        context: Context,
        selectedModel: OfflineWhisperModel = OfflineWhisperModel.SMALL
    ) {
        if (downloadJob?.isActive == true && downloadingModel == selectedModel) return
        if (downloadJob?.isActive == true) return
        _state.value = if (isModelReady(context, selectedModel)) {
            OfflineWhisperState.Ready(
                sizeBytes = installedSizeBytes(context, selectedModel),
                variantLabel = selectedModel.variantLabel,
                model = selectedModel
            )
        } else {
            OfflineWhisperState.NotInstalled
        }
    }

    fun startDownload(
        context: Context,
        model: OfflineWhisperModel = OfflineWhisperModel.SMALL
    ) {
        if (downloadJob?.isActive == true) return
        val appCtx = context.applicationContext
        cleanupLegacyDirs(appCtx)
        val dir = modelDir(appCtx, model)
        dir.mkdirs()

        val artifacts = requiredArtifacts(model)
        val remainingNeeded = artifacts.sumOf { art ->
            val f = File(dir, art.fileName)
            if (f.exists() && f.length() >= art.minBytes) 0L else art.approxBytes
        }
        if (remainingNeeded > 0L) {
            val availBytes = runCatching { StatFs(dir.absolutePath).availableBytes }.getOrDefault(Long.MAX_VALUE)
            val neededWithBuffer = min(model.minRequiredFreeBytes, remainingNeeded + 80_000_000L)
            if (availBytes < neededWithBuffer) {
                val availMb = availBytes / (1024L * 1024L)
                val reqMb = neededWithBuffer / (1024L * 1024L)
                val msg = "Need ~${reqMb} MB free storage for ${model.displayName} (only ${availMb} MB free)."
                KrypticDiagnostics.log("whisper", "download_low_storage", "model=${model.id}, availMb=$availMb, reqMb=$reqMb")
                _state.value = OfflineWhisperState.Error(msg, model = model)
                return
            }
        }

        downloadingModel = model
        KrypticDiagnostics.log("whisper", "download_start", "model=${model.id}, approxMb=${model.approxTotalMb}")
        _state.value = OfflineWhisperState.Downloading(
            progress = 0.01f,
            bytesRead = 0L,
            totalBytes = model.approxTotalBytes,
            currentFileLabel = "Starting ${model.displayName}…",
            model = model
        )

        downloadJob = managerScope.launch {
            val startNs = System.nanoTime()
            try {
                var completedBytes = 0L
                val totalApprox = artifacts.sumOf { it.approxBytes }

                for (artifact in artifacts) {
                    coroutineContext.ensureActive()
                    val dest = File(dir, artifact.fileName)
                    if (dest.exists() && dest.length() >= artifact.minBytes) {
                        completedBytes += dest.length()
                        continue
                    }
                    val part = File(dir, "${artifact.fileName}.part")
                    if (part.exists()) runCatching { part.delete() }

                    val downloaded = downloadArtifactWithRetry(
                        model = model,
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

                if (!isModelReady(appCtx, model)) {
                    throw IOException("${model.displayName} files failed verification. Please try again.")
                }

                val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                val finalSize = installedSizeBytes(appCtx, model)
                KrypticDiagnostics.log(
                    category = "whisper",
                    action = "download_complete",
                    details = "model=${model.id}, sizeBytes=$finalSize",
                    durationMs = elapsedMs
                )
                _state.value = OfflineWhisperState.Ready(
                    sizeBytes = finalSize,
                    variantLabel = model.variantLabel,
                    model = model
                )
            } catch (_: CancellationException) {
                cleanupPartFiles(dir)
                KrypticDiagnostics.log("whisper", "download_cancelled", "model=${model.id}")
                downloadingModel = null
                refreshState(appCtx, model)
            } catch (t: Throwable) {
                cleanupPartFiles(dir)
                val msg = t.message?.takeIf { it.isNotBlank() }
                    ?: "Download failed. Check your connection and retry."
                KrypticDiagnostics.logError("whisper", "download_failed", t, "model=${model.id}")
                _state.value = OfflineWhisperState.Error(msg, model = model)
            } finally {
                activeCall = null
                downloadingModel = null
            }
        }
    }

    fun cancelDownload(
        context: Context,
        model: OfflineWhisperModel = downloadingModel ?: OfflineWhisperModel.SMALL
    ) {
        activeCall?.cancel()
        activeCall = null
        downloadJob?.cancel()
        downloadJob = null
        downloadingModel = null
        cleanupPartFiles(modelDir(context, model))
        refreshState(context, model)
    }

    suspend fun deleteModel(
        context: Context,
        model: OfflineWhisperModel = OfflineWhisperModel.SMALL
    ) = withContext(Dispatchers.IO) {
        cancelDownload(context, model)
        sessionMutex.withLock {
            cleanupLegacyDirs(context)
            runCatching {
                val dir = modelDir(context, model)
                if (dir.exists()) dir.deleteRecursively()
            }
        }
        KrypticDiagnostics.log("whisper", "model_deleted", "model=${model.id}")
        _state.value = OfflineWhisperState.NotInstalled
    }

    private suspend fun downloadArtifactWithRetry(
        model: OfflineWhisperModel,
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
                return streamDownloadFile(model, artifact, partFile, completedBefore, totalExpected)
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
        model: OfflineWhisperModel,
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
                                currentFileLabel = artifact.label,
                                model = model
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

    private fun buildActiveChunkWindows(samples: FloatArray): List<ChunkWindow> {
        val sr = WhisperAudioFrontend.SAMPLE_RATE
        val maxSamples = WhisperAudioFrontend.CHUNK_SAMPLES
        val minCutOffset = (sr * 20).coerceAtMost(maxSamples - sr)
        val maxCutOffset = (sr * 29.5).toInt().coerceAtMost(maxSamples)
        val subWin = sr / 4
        val overlapBack = (sr * 0.45).toInt()

        val windows = mutableListOf<ChunkWindow>()
        var startIdx = 0
        while (startIdx < samples.size) {
            val hardEnd = min(samples.size, startIdx + maxSamples)
            val chosenEnd = if (hardEnd >= samples.size) {
                samples.size
            } else {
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
     * Transcribes 16 kHz mono 16-bit PCM bytes using the selected [OfflineWhisperModel].
     * Applies overlap deduplication and speech-gap-aware cue splitting across chunk boundaries.
     */
    suspend fun transcribePcm(
        context: Context,
        pcmBytes: ByteArray,
        model: OfflineWhisperModel = OfflineWhisperModel.SMALL,
        speechWindows: List<TimeRangeSec> = emptyList(),
        onProgress: (Float, String) -> Unit = { _, _ -> }
    ): Result<List<AiCaptionPlan>> = withContext(Dispatchers.Default) {
        if (pcmBytes.size < WhisperAudioFrontend.SAMPLE_RATE / 4) {
            return@withContext Result.success(emptyList())
        }
        sessionMutex.withLock {
            KrypticDiagnostics.measureSuspendSpan(
                category = "whisper",
                action = "transcribe_pcm",
                details = "model=${model.id}, pcmBytes=${pcmBytes.size}, melBins=${model.numMelBins}"
            ) {
                runCatching {
                    val appCtx = context.applicationContext
                    val resolvedModel = resolveBestInstalledModel(appCtx, model)
                        ?: throw IllegalStateException("Offline Whisper model is not downloaded yet.")
                    val dir = modelDir(appCtx, resolvedModel)
                    val env = cachedEnv ?: OrtEnvironment.getEnvironment().also { cachedEnv = it }
                    val vocabText = File(dir, VOCAB_FILE).readText(Charsets.UTF_8)
                    val vocab = WhisperAudioFrontend.parseVocabJson(vocabText)
                    if (vocab.isEmpty()) {
                        throw IllegalStateException("${resolvedModel.displayName} vocabulary failed to load.")
                    }
                    val tokenToId = HashMap<String, Int>(vocab.size)
                    for ((id, tok) in vocab) tokenToId[tok] = id
                    val baseTokenConfig = WhisperAudioFrontend.WhisperTokenConfig.forModel(resolvedModel)
                    val addedTokensFile = File(dir, "added_tokens.json")
                    val tokenConfig = when {
                        addedTokensFile.exists() && addedTokensFile.length() > 2L -> {
                            runCatching {
                                WhisperAudioFrontend.WhisperTokenConfig.fromAddedTokensJson(
                                    addedTokensFile.readText(Charsets.UTF_8),
                                    baseTokenConfig
                                )
                            }.getOrDefault(baseTokenConfig)
                        }
                        tokenToId.containsKey("<|transcribe|>") || tokenToId.containsKey("<|0.00|>") -> {
                            WhisperAudioFrontend.WhisperTokenConfig.fromTokenMap(tokenToId, baseTokenConfig)
                        }
                        else -> baseTokenConfig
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
                    val encodedChunks = mutableListOf<EncodedChunk>()
                    var lockedLangToken: Int? = null
                    var skippedNoSpeechChunks = 0

                    // Pass 1: load encoder session ONCE across all chunks
                    createSessionOptions().use { opts ->
                        env.createSession(encoderPath, opts).use { encoder ->
                            for ((idx, win) in activeWindows.withIndex()) {
                                coroutineContext.ensureActive()
                                onProgress(
                                    (idx.toFloat() / (activeWindows.size * 2f)).coerceIn(0.05f, 0.48f),
                                    "${resolvedModel.displayName} encoding ${idx + 1}/${activeWindows.size}…"
                                )
                                val slice = samples.copyOfRange(win.startIdx, win.endIdx)
                                val hidden = runEncoder(env, encoder, slice, resolvedModel.numMelBins)
                                if (hidden != null) {
                                    encodedChunks += EncodedChunk(win, hidden)
                                }
                            }
                        }
                    }

                    if (encodedChunks.isEmpty()) {
                        return@runCatching emptyList()
                    }

                    // Pass 2: load decoder session ONCE across all encoded chunks
                    val overflowWindows = mutableListOf<ChunkWindow>()
                    createSessionOptions().use { opts ->
                        env.createSession(decoderPath, opts).use { decoder ->
                            for ((idx, item) in encodedChunks.withIndex()) {
                                coroutineContext.ensureActive()
                                onProgress(
                                    ((activeWindows.size + idx).toFloat() / (activeWindows.size * 2f)).coerceIn(0.50f, 0.94f),
                                    "${resolvedModel.displayName} transcribing ${idx + 1}/${encodedChunks.size}…"
                                )
                                val chunkPeakDb = WhisperAudioFrontend.computePeakSubWindowRmsDbfs(
                                    samples, item.window.startIdx, item.window.endIdx
                                )
                                val decoded = runDecoder(
                                    env = env,
                                    decoder = decoder,
                                    encOutVal = item.hiddenStates,
                                    model = resolvedModel,
                                    tokenConfig = tokenConfig,
                                    lockedLangToken = lockedLangToken,
                                    chunkPeakRmsDbfs = chunkPeakDb
                                )
                                if (decoded.skippedAsNoSpeech) {
                                    skippedNoSpeechChunks++
                                    continue
                                }
                                if (lockedLangToken == null && decoded.tokens.isNotEmpty()) {
                                    lockedLangToken = decoded.detectedLangToken
                                }
                                val chunkCues = WhisperAudioFrontend.parseTimestampedSegments(
                                    generatedTokens = decoded.tokens,
                                    idToToken = vocab,
                                    chunkOffsetSec = item.window.offsetSec,
                                    chunkDurationSec = item.window.durSec,
                                    tokenConfig = tokenConfig
                                )
                                allCues += chunkCues

                                val lastTsSec = WhisperAudioFrontend.findLastTimestampSec(
                                    decoded.tokens,
                                    item.window.durSec,
                                    tokenConfig = tokenConfig
                                )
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
                            }
                        }
                    }

                    // Handle overflow windows in a single encoder + decoder reuse pass
                    if (overflowWindows.isNotEmpty()) {
                        val overflowEncoded = mutableListOf<EncodedChunk>()
                        createSessionOptions().use { opts ->
                            env.createSession(encoderPath, opts).use { encoder ->
                                for (ow in overflowWindows) {
                                    coroutineContext.ensureActive()
                                    val hidden = runEncoder(
                                        env,
                                        encoder,
                                        samples.copyOfRange(ow.startIdx, ow.endIdx),
                                        resolvedModel.numMelBins
                                    )
                                    if (hidden != null) overflowEncoded += EncodedChunk(ow, hidden)
                                }
                            }
                        }
                        if (overflowEncoded.isNotEmpty()) {
                            createSessionOptions().use { opts ->
                                env.createSession(decoderPath, opts).use { decoder ->
                                    for (item in overflowEncoded) {
                                        coroutineContext.ensureActive()
                                        val chunkPeakDb = WhisperAudioFrontend.computePeakSubWindowRmsDbfs(
                                            samples, item.window.startIdx, item.window.endIdx
                                        )
                                        val decoded = runDecoder(
                                            env = env,
                                            decoder = decoder,
                                            encOutVal = item.hiddenStates,
                                            model = resolvedModel,
                                            tokenConfig = tokenConfig,
                                            lockedLangToken = lockedLangToken,
                                            chunkPeakRmsDbfs = chunkPeakDb
                                        )
                                        if (decoded.skippedAsNoSpeech) {
                                            skippedNoSpeechChunks++
                                            continue
                                        }
                                        allCues += WhisperAudioFrontend.parseTimestampedSegments(
                                            generatedTokens = decoded.tokens,
                                            idToToken = vocab,
                                            chunkOffsetSec = item.window.offsetSec,
                                            chunkDurationSec = item.window.durSec,
                                            tokenConfig = tokenConfig
                                        )
                                    }
                                }
                            }
                        }
                    }

                    val filtered = WhisperAudioFrontend.filterHallucinatedCues(allCues)
                    val deduped = WhisperAudioFrontend.deduplicateOverlappingCues(filtered)
                    val refined = if (speechWindows.isNotEmpty()) {
                        deduped.flatMap { WhisperAudioFrontend.splitLongCueUsingSpeechWindows(it, speechWindows, maxWords = 5) }
                    } else {
                        deduped
                    }
                    val finalCues = refined.filter { it.startSec < totalSec && it.endSec > it.startSec + 0.05 }
                    val totalChars = finalCues.sumOf { it.text.length }
                    val lockedLangLabel = lockedLangToken?.let { vocab[it] } ?: "auto"
                    KrypticDiagnostics.log(
                        category = "offline_whisper",
                        action = "transcribe_summary",
                        details = "cues=${finalCues.size}, chars=$totalChars, skippedNoSpeechChunks=$skippedNoSpeechChunks, lockedLang=$lockedLangLabel"
                    )
                    finalCues
                }
            }
        }
    }

    private data class DecoderOutcome(
        val tokens: List<Int>,
        val detectedLangToken: Int,
        val skippedAsNoSpeech: Boolean = false
    )

    private fun runEncoder(
        env: OrtEnvironment,
        encoder: OrtSession,
        samples: FloatArray,
        numMelBins: Int
    ): Array<Array<FloatArray>>? {
        val mel = WhisperAudioFrontend.computeLogMelSpectrogram(samples, nMels = numMelBins)
        val melShape = longArrayOf(1L, numMelBins.toLong(), WhisperAudioFrontend.N_FRAMES.toLong())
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

    private fun cloneFloatOnnxTensor(env: OrtEnvironment, source: OnnxTensor): OnnxTensor? {
        val srcBuf = source.floatBuffer ?: return null
        val dup = srcBuf.duplicate()
        dup.rewind()
        val copy = FloatBuffer.allocate(dup.remaining())
        copy.put(dup)
        copy.flip()
        val shape = source.info.shape
        return OnnxTensor.createTensor(env, copy, shape)
    }

    private fun computeTokenSoftmaxProb(logits: FloatArray, targetToken: Int): Float {
        if (targetToken !in logits.indices || logits.isEmpty()) return 0f
        var maxLogit = Float.NEGATIVE_INFINITY
        for (v in logits) {
            if (v > maxLogit) maxLogit = v
        }
        var sumExp = 0.0
        for (v in logits) {
            sumExp += kotlin.math.exp((v - maxLogit).toDouble())
        }
        if (sumExp <= 0.0) return 0f
        return (kotlin.math.exp((logits[targetToken] - maxLogit).toDouble()) / sumExp).toFloat()
    }

    private fun runDecoder(
        env: OrtEnvironment,
        decoder: OrtSession,
        encOutVal: Array<Array<FloatArray>>,
        model: OfflineWhisperModel,
        tokenConfig: WhisperAudioFrontend.WhisperTokenConfig,
        lockedLangToken: Int? = null,
        chunkPeakRmsDbfs: Double = -20.0
    ): DecoderOutcome {
        val encoderHiddenTensor = OnnxTensor.createTensor(env, encOutVal)
        val pastNames = decoder.inputNames.filter { it.startsWith("past_key_values.") }
        val presentCache = mutableMapOf<String, OnnxTensor>()

        try {
            // Initialize empty past_key_values matching the active Whisper model head/dim shape
            val emptyShape = longArrayOf(1L, model.numHeads.toLong(), 0L, model.headDim.toLong())
            for (name in pastNames) {
                presentCache[name] = OnnxTensor.createTensor(env, FloatBuffer.allocate(0), emptyShape)
            }

            var currentTokens = longArrayOf(tokenConfig.sot.toLong())
            var detectedLangToken = lockedLangToken ?: tokenConfig.langEn
            val generated = mutableListOf<Int>()
            var lastTimestampToken: Int? = null
            var hasEmittedTextToken = false
            var inOpenSegment = false
            var justClosedSegment = false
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

                // Close every OrtSession.Result immediately after copying needed KV tensors
                // so logits (~91 MB cumulative) and stale KV caches are freed each step.
                val shouldBreak = try {
                    decoder.run(inputs).use { stepResult ->
                        @Suppress("UNCHECKED_CAST")
                        val logitsVal = stepResult[0].value as? Array<Array<FloatArray>> ?: return@use true
                        val lastLogits = logitsVal[0][logitsVal[0].lastIndex]

                        if (step == 0) {
                            val noSpeechProb = computeTokenSoftmaxProb(lastLogits, tokenConfig.noSpeech)
                            if (noSpeechProb > 0.60f && chunkPeakRmsDbfs < -24.0) {
                                return DecoderOutcome(
                                    tokens = emptyList(),
                                    detectedLangToken = detectedLangToken,
                                    skippedAsNoSpeech = true
                                )
                            }
                        }

                        for (keyName in pastNames) {
                            if (!useCache || keyName.contains(".decoder.")) {
                                val presentName = keyName.replaceFirst("past_key_values.", "present.")
                                val nextTensorVal = stepResult.get(presentName).orElse(null) as? OnnxTensor
                                if (nextTensorVal != null) {
                                    val cloned = cloneFloatOnnxTensor(env, nextTensorVal)
                                    if (cloned != null) {
                                        val previous = presentCache.put(keyName, cloned)
                                        if (previous != null) {
                                            runCatching { previous.close() }
                                        }
                                    }
                                }
                            }
                        }

                        when (step) {
                            0 -> {
                                detectedLangToken = lockedLangToken ?: pickLanguageToken(lastLogits, tokenConfig)
                                currentTokens = longArrayOf(detectedLangToken.toLong())
                            }
                            1 -> {
                                currentTokens = longArrayOf(tokenConfig.transcribe.toLong())
                            }
                            else -> {
                                val nextToken = argmaxWithWhisperGuards(
                                    logits = lastLogits,
                                    generated = generated,
                                    tokenConfig = tokenConfig,
                                    isFirstGeneratedStep = (step == 2),
                                    hasEmittedTextToken = hasEmittedTextToken,
                                    lastTimestampToken = lastTimestampToken,
                                    inOpenSegment = inOpenSegment,
                                    justClosedSegment = justClosedSegment
                                )
                                if (nextToken == tokenConfig.eot) return@use true
                                if (nextToken in tokenConfig.timestampBegin..tokenConfig.timestampEnd) {
                                    lastTimestampToken = nextToken
                                    if (inOpenSegment) {
                                        inOpenSegment = false
                                        justClosedSegment = true
                                    } else {
                                        inOpenSegment = true
                                        justClosedSegment = false
                                    }
                                } else if (nextToken < tokenConfig.eot) {
                                    hasEmittedTextToken = true
                                    justClosedSegment = false
                                }
                                generated += nextToken
                                currentTokens = longArrayOf(nextToken.toLong())
                            }
                        }
                        false
                    }
                } finally {
                    inputIdsTensor.close()
                    useCacheTensor.close()
                }
                if (shouldBreak) break
            }
            return DecoderOutcome(tokens = generated, detectedLangToken = detectedLangToken)
        } finally {
            presentCache.values.forEach { t -> runCatching { t.close() } }
            presentCache.clear()
            runCatching { encoderHiddenTensor.close() }
        }
    }

    private fun pickLanguageToken(
        logits: FloatArray,
        tokenConfig: WhisperAudioFrontend.WhisperTokenConfig
    ): Int {
        var bestId = tokenConfig.langEn
        var bestVal = Float.NEGATIVE_INFINITY
        val end = min(logits.lastIndex, tokenConfig.langEnd)
        for (id in tokenConfig.langBegin..end) {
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
        tokenConfig: WhisperAudioFrontend.WhisperTokenConfig,
        isFirstGeneratedStep: Boolean,
        hasEmittedTextToken: Boolean,
        lastTimestampToken: Int?,
        inOpenSegment: Boolean,
        justClosedSegment: Boolean
    ): Int {
        var bestIdx = tokenConfig.eot
        var bestVal = Float.NEGATIVE_INFINITY
        val recentCount = generated.takeLast(8).groupingBy { it }.eachCount()
        val recentTsCount = generated.takeLast(6)
            .filter { it >= tokenConfig.timestampBegin }
            .groupingBy { it }
            .eachCount()
        val lastToken = generated.lastOrNull()
        val lastWasTimestamp = lastToken != null && lastToken in tokenConfig.timestampBegin..tokenConfig.timestampEnd

        for (i in logits.indices) {
            if (i in tokenConfig.sot..tokenConfig.noTimestamps) continue
            val isTs = i in tokenConfig.timestampBegin..tokenConfig.timestampEnd
            // Enforce timestamp pairing grammar:
            // - First generated token must open with a timestamp (never space/EOT/bare text).
            // - Immediately after a closing timestamp, only a new timestamp >= lastTimestampToken or EOT is valid.
            // - Immediately after an opening timestamp, force text (or EOT) to prevent empty timestamp pairs.
            if (isFirstGeneratedStep && !isTs) continue
            if (justClosedSegment && !isTs && i != tokenConfig.eot) continue
            if (inOpenSegment && lastWasTimestamp && isTs) continue
            if (!hasEmittedTextToken && i == tokenConfig.eot && generated.size < 4) continue
            if (lastTimestampToken != null && i in tokenConfig.timestampBegin until lastTimestampToken) continue

            var score = logits[i]
            val seen = recentCount[i] ?: 0
            if (seen >= 3 && i < tokenConfig.eot) {
                score -= 2.5f * (seen - 2)
            }
            if (isTs) {
                val tsSeen = recentTsCount[i] ?: 0
                if (tsSeen >= 2) {
                    score -= 4.0f * (tsSeen - 1)
                }
                if (lastToken == i && !justClosedSegment) {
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

    @Suppress("unused")
    private fun formatMb(bytes: Long): String =
        String.format(Locale.US, "%.0f MB", bytes / (1024.0 * 1024.0))
}

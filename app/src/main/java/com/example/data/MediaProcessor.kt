package com.example.data

import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.ReturnCode
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.roundToLong

object MediaProcessor {

    private val initLock = Any()
    private val timeRegex = Regex("""time=(\d+):(\d+):(\d+(?:\.\d+)?)""")

    @Volatile
    private var engineInitDone = false

    private var engineInitFailure: Throwable? = null

    @Volatile
    private var cachedFilters: Set<String>? = null

    data class FfmpegRunResult(
        val succeeded: Boolean,
        val cancelled: Boolean,
        val logs: String,
        val errorMessage: String? = null
    )

    /**
     * Checks at runtime whether a given FFmpeg filter (e.g., "subtitles", "ass", "curves")
     * is compiled into the bundled FFmpegKit native binary.
     */
    fun isFilterAvailable(filterName: String): Boolean {
        val normalized = filterName.trim().lowercase()
        if (normalized.isEmpty()) return false
        val known = cachedFilters ?: synchronized(initLock) {
            cachedFilters ?: runCatching {
                ensureEngineInitialized()
                val session = FFmpegKit.executeWithArguments(arrayOf("-hide_banner", "-filters"))
                val parsed = parseAvailableFilters(session.allLogsAsString.orEmpty())
                cachedFilters = parsed
                parsed
            }.getOrDefault(emptySet())
        }
        return normalized in known
    }

    internal fun parseAvailableFilters(filtersOutput: String): Set<String> {
        val regex = Regex("""^\s*[T.][S.][C.]\s+([a-zA-Z0-9_]+)\s+""")
        return filtersOutput.lineSequence()
            .mapNotNull { line -> regex.find(line)?.groupValues?.get(1)?.lowercase() }
            .toSet()
    }

    /**
     * Extracts a single concise, user-friendly error line from FFmpeg logs,
     * stripping verbose version banners and stream metadata dumps.
     */
    fun extractConciseError(logs: String, exitCode: Int? = null): String {
        val lines = logs.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()

        val skipPrefixes = listOf(
            "Input #",
            "Output #",
            "Stream #",
            "Metadata:",
            "Duration:",
            "libav",
            "built with",
            "configuration:",
            "ffmpeg version",
            "Press [q]",
            "Stream mapping:",
            "encoder",
            "handler_name",
            "vendor_id",
            "major_brand",
            "minor_version",
            "compatible_brands",
            "creation_time",
            "com.android",
            "frame=",
            "size="
        )
        val priorityKeywords = listOf(
            "no such filter",
            "avfiltergraph",
            "error initializing",
            "error opening",
            "error setting",
            "invalid argument",
            "invalid data",
            "cannot ",
            "could not ",
            "failed",
            "conversion failed",
            "permission denied",
            "no such file"
        )

        val prioritized = lines.lastOrNull { line ->
            val lower = line.lowercase()
            priorityKeywords.any { lower.contains(it) } &&
                skipPrefixes.none { lower.startsWith(it.lowercase()) }
        }
        val fallbackLine = lines.lastOrNull { line ->
            val lower = line.lowercase()
            skipPrefixes.none { lower.startsWith(it.lowercase()) }
        }

        val chosen = (prioritized ?: fallbackLine)?.take(180)
        return chosen ?: "FFmpeg failed (code ${exitCode ?: -1})."
    }

    /**
     * Loads native FFmpeg/FFmpegKit libraries in dependency order on a single
     * synchronized path to prevent concurrent <clinit> races on FFmpegKitConfig.
     */
    fun ensureEngineInitialized() {
        if (engineInitDone) {
            engineInitFailure?.let { throw it }
            return
        }
        synchronized(initLock) {
            if (engineInitDone) {
                engineInitFailure?.let { throw it }
                return
            }
            try {
                val orderedLibs = listOf(
                    "c++_shared",
                    "avutil",
                    "swscale",
                    "swresample",
                    "avcodec",
                    "avformat",
                    "avfilter",
                    "avdevice",
                    "ffmpegkit_abidetect",
                    "ffmpegkit"
                )
                for (lib in orderedLibs) {
                    runCatching { System.loadLibrary(lib) }
                }
                FFmpegKitConfig.getVersion()
                engineInitFailure = null
            } catch (t: Throwable) {
                engineInitFailure = t
                throw t
            } finally {
                engineInitDone = true
            }
        }
    }

    /**
     * Executes an LGPL-safe FFmpeg command with structured argument array (no shell parsing),
     * live progress reporting, full log capture, and cooperative coroutine cancellation.
     */
    suspend fun executeCommand(
        arguments: Array<String>,
        expectedDurationMs: Long = 0L,
        onSessionCreated: (Long) -> Unit = {},
        onLogLine: ((String) -> Unit)? = null,
        onProgress: ((Float) -> Unit)? = null
    ): FfmpegRunResult {
        ensureEngineInitialized()
        return suspendCancellableCoroutine { continuation ->
            val logBuffer = StringBuilder()
            val session = FFmpegKit.executeWithArgumentsAsync(
                arguments,
                { finished ->
                    val rc = finished.returnCode
                    val fullLogs = synchronized(logBuffer) { logBuffer.toString() }
                        .ifBlank { finished.allLogsAsString.orEmpty() }
                    val result = when {
                        ReturnCode.isSuccess(rc) -> FfmpegRunResult(
                            succeeded = true,
                            cancelled = false,
                            logs = fullLogs
                        )
                        ReturnCode.isCancel(rc) -> FfmpegRunResult(
                            succeeded = false,
                            cancelled = true,
                            logs = fullLogs
                        )
                        else -> FfmpegRunResult(
                            succeeded = false,
                            cancelled = false,
                            logs = fullLogs,
                            errorMessage = extractConciseError(fullLogs, rc?.value)
                        )
                    }
                    if (continuation.isActive) {
                        continuation.resume(result)
                    }
                },
                { log ->
                    val line = log.message ?: return@executeWithArgumentsAsync
                    synchronized(logBuffer) {
                        if (logBuffer.length < 512_000) {
                            logBuffer.append(line)
                            if (!line.endsWith('\n')) logBuffer.append('\n')
                        }
                    }
                    onLogLine?.invoke(line)
                    if (expectedDurationMs > 0L && onProgress != null) {
                        timeRegex.find(line)?.let { match ->
                            val hrs = match.groupValues[1].toLongOrNull() ?: 0L
                            val min = match.groupValues[2].toLongOrNull() ?: 0L
                            val sec = match.groupValues[3].toDoubleOrNull() ?: 0.0
                            val processedMs = ((hrs * 3600L + min * 60L) * 1000L) +
                                (sec * 1000.0).roundToLong()
                            onProgress((processedMs.toFloat() / expectedDurationMs.toFloat()).coerceIn(0f, 0.99f))
                        }
                    }
                },
                { stats ->
                    if (expectedDurationMs > 0L && onProgress != null) {
                        val timeMs = stats.time.toLong().coerceAtLeast(0L)
                        onProgress((timeMs.toFloat() / expectedDurationMs.toFloat()).coerceIn(0f, 0.99f))
                    }
                }
            )

            val sessionId = session.sessionId
            onSessionCreated(sessionId)

            continuation.invokeOnCancellation {
                runCatching { FFmpegKit.cancel(sessionId) }
                runCatching { FFmpegKitConfig.clearSessions() }
            }
        }
    }

    fun cancelSession(sessionId: Long?) {
        if (sessionId != null) {
            runCatching { FFmpegKit.cancel(sessionId) }
        } else {
            runCatching { FFmpegKit.cancel() }
        }
    }
}

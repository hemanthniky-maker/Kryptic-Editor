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

    data class FfmpegRunResult(
        val succeeded: Boolean,
        val cancelled: Boolean,
        val logs: String,
        val errorMessage: String? = null
    )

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
                        else -> {
                            val tail = fullLogs
                                .lines()
                                .takeLast(10)
                                .joinToString("\n")
                                .trim()
                            FfmpegRunResult(
                                succeeded = false,
                                cancelled = false,
                                logs = fullLogs,
                                errorMessage = tail.ifBlank {
                                    "FFmpeg command failed (code ${rc?.value ?: -1})."
                                }
                            )
                        }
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

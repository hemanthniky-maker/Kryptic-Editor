package com.example.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Lightweight, privacy-safe in-app session diagnostics logger.
 *
 * Writes structured JSONL events to `filesDir/diagnostics/session_*.jsonl` on a single background
 * coroutine channel so UI interactions and frame rendering are never blocked. API keys and bearer
 * tokens are scrubbed before persistence.
 */
object KrypticDiagnostics {

    private const val DIR_NAME = "diagnostics"
    private const val MAX_SESSION_FILES = 5
    private const val MAX_LOG_BYTES = 2_000_000L
    private const val SCRUB_COALESCE_MS = 800L

    data class TimingSummaryEntry(
        val key: String,
        val count: Int,
        val totalMs: Long,
        val maxMs: Long
    )

    private val initialized = AtomicBoolean(false)
    private val crashInstalled = AtomicBoolean(false)
    private val eventCount = AtomicInteger(0)
    private val _eventCountFlow = MutableStateFlow(0)
    val eventCountFlow: StateFlow<Int> = _eventCountFlow.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val channel = Channel<String>(capacity = 512, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    @Volatile
    private var sessionFile: File? = null

    @Volatile
    private var sessionStartMs: Long = System.currentTimeMillis()

    @Volatile
    private var sessionStartElapsed: Long = safeElapsedRealtime()

    @Volatile
    private var appVersionLabel: String = "unknown"

    @Volatile
    internal var eventListener: ((category: String, action: String, details: String, durationMs: Long?) -> Unit)? = null

    @PublishedApi
    internal fun safeElapsedRealtime(): Long = try {
        SystemClock.elapsedRealtime()
    } catch (_: RuntimeException) {
        System.nanoTime() / 1_000_000L
    }

    private val lastCoalescedMs = ConcurrentHashMap<String, Long>()
    private val timingTotals = ConcurrentHashMap<String, TimingSummaryEntry>()
    private val recentErrors = ArrayDeque<String>(24)
    private val errorsLock = Any()

    private val secretPatterns = listOf(
        Regex("""AIza[0-9A-Za-z\-_]{16,}"""),
        Regex("""sk-[0-9A-Za-z\-_]{16,}"""),
        Regex("""gsk_[0-9A-Za-z\-_]{16,}"""),
        Regex("""hf_[0-9A-Za-z\-_]{16,}"""),
        Regex("""vck_[0-9A-Za-z\-_]{16,}"""),
        Regex("""cfut_[0-9A-Za-z\-_]{16,}"""),
        Regex("""nvapi-[0-9A-Za-z\-_]{16,}"""),
        Regex("""rqsty-[0-9A-Za-z\-_]{16,}"""),
        Regex("""oc_[0-9A-Za-z\-_]{16,}"""),
        Regex("""(?i)(bearer\s+)[0-9A-Za-z.\-_~+/=]{12,}"""),
        Regex("""(?i)(api[_-]?key|x-goog-api-key|authorization)["'\s:=]+[0-9A-Za-z.\-_~+/=]{10,}""")
    )

    fun init(context: Context) {
        val appCtx = context.applicationContext
        if (!initialized.compareAndSet(false, true)) return

        sessionStartMs = System.currentTimeMillis()
        sessionStartElapsed = safeElapsedRealtime()
        appVersionLabel = runCatching {
            val pi = appCtx.packageManager.getPackageInfo(appCtx.packageName, 0)
            "${pi.versionName ?: "?"} (${pi.longVersionCode})"
        }.getOrDefault("unknown")

        val dir = File(appCtx.filesDir, DIR_NAME).apply { mkdirs() }
        pruneOldSessions(dir)
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(sessionStartMs))
        sessionFile = File(dir, "session_$stamp.jsonl")

        scope.launch {
            for (line in channel) {
                runCatching {
                    val file = sessionFile ?: return@runCatching
                    if (file.exists() && file.length() > MAX_LOG_BYTES) return@runCatching
                    file.appendText(line + "\n", Charsets.UTF_8)
                }
            }
        }

        installCrashHandler()
        log(
            category = "lifecycle",
            action = "session_start",
            details = "device=${Build.MANUFACTURER} ${Build.MODEL}, sdk=${Build.VERSION.SDK_INT}, app=$appVersionLabel"
        )
    }

    private fun installCrashHandler() {
        if (!crashInstalled.compareAndSet(false, true)) return
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                val sanitizedStack = redactSecrets(sw.toString()).take(3500)
                val line = formatJsonLine(
                    category = "crash",
                    action = "uncaught_exception",
                    durationMs = null,
                    details = "thread=${thread.name}\n$sanitizedStack"
                )
                sessionFile?.appendText(line + "\n", Charsets.UTF_8)
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    fun redactSecrets(raw: String): String {
        var out = raw
        secretPatterns.forEach { regex ->
            out = regex.replace(out) { m ->
                if (m.groupValues.size > 1 && m.groupValues[1].isNotEmpty()) {
                    "${m.groupValues[1]}[REDACTED]"
                } else {
                    "[REDACTED]"
                }
            }
        }
        return out
    }

    fun log(
        category: String,
        action: String,
        details: String = "",
        durationMs: Long? = null,
        coalesceKey: String? = null
    ) {
        if (coalesceKey != null) {
            val now = safeElapsedRealtime()
            val prev = lastCoalescedMs[coalesceKey] ?: 0L
            if (now - prev < SCRUB_COALESCE_MS) return
            lastCoalescedMs[coalesceKey] = now
        }
        val cleanDetails = redactSecrets(details)
        eventListener?.invoke(category, action, cleanDetails, durationMs)
        if (durationMs != null && durationMs >= 0L) {
            val key = "$category:$action"
            timingTotals.compute(key) { _, old ->
                if (old == null) TimingSummaryEntry(key, 1, durationMs, durationMs)
                else old.copy(
                    count = old.count + 1,
                    totalMs = old.totalMs + durationMs,
                    maxMs = maxOf(old.maxMs, durationMs)
                )
            }
        }
        if (category == "error" || category == "crash") {
            synchronized(errorsLock) {
                if (recentErrors.size >= 24) recentErrors.removeFirst()
                recentErrors.addLast("$category:$action — ${cleanDetails.take(240)}")
            }
        }
        val jsonLine = formatJsonLine(category, action, durationMs, cleanDetails)
        channel.trySend(jsonLine)
        val count = eventCount.incrementAndGet()
        _eventCountFlow.value = count
    }

    fun logError(category: String, action: String, throwable: Throwable? = null, message: String = "") {
        val detail = buildString {
            if (message.isNotBlank()) append(message)
            if (throwable != null) {
                if (isNotEmpty()) append(" | ")
                append("${throwable.javaClass.simpleName}: ${throwable.message.orEmpty()}")
            }
        }
        log(category = "error", action = "$category:$action", details = detail)
    }

    inline fun <T> measureSpan(
        category: String,
        action: String,
        details: String = "",
        block: () -> T
    ): T {
        val start = safeElapsedRealtime()
        return try {
            val result = block()
            val elapsed = (safeElapsedRealtime() - start).coerceAtLeast(0L)
            log(category = category, action = action, details = details, durationMs = elapsed)
            result
        } catch (t: Throwable) {
            val elapsed = (safeElapsedRealtime() - start).coerceAtLeast(0L)
            log(
                category = "error",
                action = "$category:$action",
                details = "${details.take(180)} | failed=${t.javaClass.simpleName}: ${t.message.orEmpty()}",
                durationMs = elapsed
            )
            throw t
        }
    }

    suspend fun <T> measureSuspendSpan(
        category: String,
        action: String,
        details: String = "",
        block: suspend () -> T
    ): T {
        val start = safeElapsedRealtime()
        return try {
            val result = block()
            val elapsed = (safeElapsedRealtime() - start).coerceAtLeast(0L)
            log(category = category, action = action, details = details, durationMs = elapsed)
            result
        } catch (t: Throwable) {
            val elapsed = (safeElapsedRealtime() - start).coerceAtLeast(0L)
            log(
                category = "error",
                action = "$category:$action",
                details = "${details.take(180)} | failed=${t.javaClass.simpleName}: ${t.message.orEmpty()}",
                durationMs = elapsed
            )
            throw t
        }
    }

    suspend fun buildReportText(context: Context): String = withContext(Dispatchers.IO) {
        // Flush any queued log lines directly to disk before reading sessionFile
        runCatching {
            val file = sessionFile
            if (file != null && (!file.exists() || file.length() <= MAX_LOG_BYTES)) {
                val pending = mutableListOf<String>()
                while (true) {
                    val line = channel.tryReceive().getOrNull() ?: break
                    pending += line
                }
                if (pending.isNotEmpty()) {
                    file.parentFile?.mkdirs()
                    file.appendText(pending.joinToString(separator = "\n", postfix = "\n"), Charsets.UTF_8)
                }
            }
        }

        val elapsedSec = ((safeElapsedRealtime() - sessionStartElapsed).coerceAtLeast(0L)) / 1000.0
        val header = buildString {
            appendLine("=== Kryptic Editor Session Diagnostics Report ===")
            appendLine("Generated: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())}")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, SDK ${Build.VERSION.SDK_INT})")
            appendLine("App: $appVersionLabel")
            appendLine(String.format(Locale.US, "Session Duration: %.1fs | Events Logged: %d", elapsedSec, eventCount.get()))
            appendLine()
            val sortedTimings = timingTotals.values.sortedByDescending { it.totalMs }.take(25)
            if (sortedTimings.isNotEmpty()) {
                appendLine("--- Timing Summary (Slowest First) ---")
                sortedTimings.forEach { t ->
                    val avg = if (t.count > 0) t.totalMs / t.count else 0L
                    appendLine("${t.key}: count=${t.count}, total=${t.totalMs}ms, avg=${avg}ms, max=${t.maxMs}ms")
                }
                appendLine()
            }
            val errs = synchronized(errorsLock) { recentErrors.toList() }
            if (errs.isNotEmpty()) {
                appendLine("--- Recent Errors ---")
                errs.forEach { appendLine("• $it") }
                appendLine()
            }
            val prevCrashBlock = runCatching {
                val dir = File(context.applicationContext.filesDir, DIR_NAME)
                val currentPath = sessionFile?.absolutePath
                val prevFile = dir.listFiles { f ->
                    f.isFile && f.name.startsWith("session_") && f.name.endsWith(".jsonl") && f.absolutePath != currentPath
                }?.maxByOrNull { it.lastModified() }
                if (prevFile != null && prevFile.exists()) {
                    val crashLines = prevFile.readLines(Charsets.UTF_8)
                        .filter { it.contains("\"cat\":\"crash\"") }
                        .takeLast(5)
                    if (crashLines.isNotEmpty()) {
                        buildString {
                            appendLine("--- Previous Session Crash ---")
                            appendLine("Source: ${prevFile.name}")
                            crashLines.forEach { appendLine(redactSecrets(it)) }
                        }
                    } else null
                } else null
            }.getOrNull()
            if (!prevCrashBlock.isNullOrBlank()) {
                append(prevCrashBlock)
                appendLine()
            }
            appendLine("--- Raw Event Log (JSONL, secrets redacted) ---")
        }
        val body = runCatching {
            sessionFile?.takeIf { it.exists() }?.readText(Charsets.UTF_8).orEmpty()
        }.getOrDefault("")
        header + body
    }

    suspend fun writeReportToUri(context: Context, destUri: Uri): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val report = buildReportText(context)
            context.contentResolver.openOutputStream(destUri)?.use { out ->
                out.write(report.toByteArray(Charsets.UTF_8))
                out.flush()
            } ?: error("Could not open destination file for diagnostics report.")
            Unit
        }
    }

    suspend fun buildShareReportIntent(context: Context): Result<Intent> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(context.cacheDir, "diagnostics_export").apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val outFile = File(dir, "kryptic_diagnostics_$stamp.txt")
            outFile.writeText(buildReportText(context), Charsets.UTF_8)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "Kryptic Editor Diagnostics ($stamp)")
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }

    fun suggestedReportFilename(): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        return "kryptic_diagnostics_$stamp.txt"
    }

    suspend fun clearLogs(context: Context) = withContext(Dispatchers.IO) {
        runCatching {
            File(context.filesDir, DIR_NAME).listFiles()?.forEach { it.delete() }
            timingTotals.clear()
            synchronized(errorsLock) { recentErrors.clear() }
            lastCoalescedMs.clear()
            eventCount.set(0)
            _eventCountFlow.value = 0
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            sessionFile = File(File(context.filesDir, DIR_NAME).apply { mkdirs() }, "session_$stamp.jsonl")
        }
    }

    private fun pruneOldSessions(dir: File) {
        val files = dir.listFiles { f -> f.name.startsWith("session_") && f.name.endsWith(".jsonl") }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        files.drop(MAX_SESSION_FILES - 1).forEach { runCatching { it.delete() } }
    }

    private fun formatJsonLine(
        category: String,
        action: String,
        durationMs: Long?,
        details: String
    ): String {
        val relMs = (safeElapsedRealtime() - sessionStartElapsed).coerceAtLeast(0L)
        val ts = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        return buildString {
            append('{')
            append("\"ts\":\"").append(ts).append("\",")
            append("\"tMs\":").append(relMs).append(',')
            append("\"cat\":\"").append(escapeJson(category)).append("\",")
            append("\"act\":\"").append(escapeJson(action)).append('"')
            if (durationMs != null) {
                append(",\"durMs\":").append(durationMs)
            }
            if (details.isNotEmpty()) {
                append(",\"msg\":\"").append(escapeJson(details.take(1600))).append('"')
            }
            append('}')
        }
    }

    private fun escapeJson(s: String): String = buildString(s.length + 8) {
        for (ch in s) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) append(' ') else append(ch)
            }
        }
    }
}

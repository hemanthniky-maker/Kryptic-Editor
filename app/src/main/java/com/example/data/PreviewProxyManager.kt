package com.example.data

import android.content.Context
import com.example.model.EditorClip
import com.example.model.PreviewQuality
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

object PreviewProxyManager {

    @Volatile
    private var activeSessionId: Long? = null

    fun cacheKey(sourcePath: String, targetShortSidePx: Int): String =
        "$sourcePath@$targetShortSidePx"

    fun shouldGenerateProxy(width: Int, height: Int, quality: PreviewQuality): Boolean {
        val targetSide = quality.targetShortSidePx ?: return false
        val shortSide = minOf(width.coerceAtLeast(0), height.coerceAtLeast(0))
        if (shortSide <= 0) return false
        // Generate when source is noticeably larger than proxy target (saves decode time & GOP latency)
        return shortSide > targetSide + 40
    }

    fun getCachedProxyFile(context: Context, sourcePath: String, quality: PreviewQuality): File? {
        val targetSide = quality.targetShortSidePx ?: return null
        val dir = File(context.cacheDir, "preview_proxies")
        val file = proxyFileFor(dir, sourcePath, targetSide)
        return file.takeIf { it.exists() && it.length() > 16_384L }
    }

    fun buildProxyArgs(
        inputPath: String,
        outputPath: String,
        srcWidth: Int,
        srcHeight: Int,
        targetShortSide: Int,
        hasAudio: Boolean
    ): Array<String> {
        val (outW, outH) = MediaProcessor.computeDownscaleDimensions(srcWidth, srcHeight, targetShortSide)
        val bitrate = if (targetShortSide <= 540) "2500k" else "4000k"
        val args = mutableListOf(
            "-hide_banner",
            "-nostdin",
            "-y",
            "-threads", "2",
            "-i", inputPath,
            "-vf", "scale=$outW:$outH:flags=fast_bilinear,setsar=1",
            "-c:v", "h264_mediacodec",
            "-g", "12",
            "-bf", "0",
            "-b:v", bitrate,
            "-pix_fmt", "yuv420p"
        )
        if (hasAudio) {
            args += listOf("-c:a", "aac", "-b:a", "128k", "-ar", "48000")
        } else {
            args += "-an"
        }
        args += listOf("-movflags", "+faststart", outputPath)
        return args.toTypedArray()
    }

    fun cancelActiveProxy() {
        val id = activeSessionId
        if (id != null) {
            activeSessionId = null
            MediaProcessor.cancelSession(id)
        }
    }

    suspend fun getOrCreateProxy(
        context: Context,
        clip: EditorClip,
        quality: PreviewQuality
    ): String? = withContext(Dispatchers.IO) {
        if (clip.isImage) return@withContext null
        val targetSide = quality.targetShortSidePx ?: return@withContext null
        val sourcePath = clip.effectivePlaybackPath
        if (sourcePath.isBlank() || !File(sourcePath).exists()) return@withContext null
        if (!shouldGenerateProxy(clip.width, clip.height, quality)) return@withContext null

        val dir = File(context.cacheDir, "preview_proxies").apply { mkdirs() }
        pruneOldCacheFilesIfNeeded(dir)

        val finalFile = proxyFileFor(dir, sourcePath, targetSide)
        if (finalFile.exists() && finalFile.length() > 16_384L) {
            return@withContext finalFile.absolutePath
        }

        val tempFile = File(dir, "${finalFile.name}.tmp")
        runCatching { if (tempFile.exists()) tempFile.delete() }

        val args = buildProxyArgs(
            inputPath = sourcePath,
            outputPath = tempFile.absolutePath,
            srcWidth = clip.width,
            srcHeight = clip.height,
            targetShortSide = targetSide,
            hasAudio = clip.hasAudio
        )

        var sessionId: Long? = null
        try {
            val res = MediaProcessor.executeCommand(
                arguments = args,
                expectedDurationMs = clip.sourceDurationMs.coerceAtLeast(500L),
                onSessionCreated = { sid ->
                    sessionId = sid
                    activeSessionId = sid
                }
            )
            if (activeSessionId == sessionId) {
                activeSessionId = null
            }
            if (res.succeeded && tempFile.exists() && tempFile.length() > 16_384L) {
                if (finalFile.exists()) finalFile.delete()
                if (tempFile.renameTo(finalFile)) {
                    return@withContext finalFile.absolutePath
                }
            }
            runCatching { tempFile.delete() }
            null
        } catch (ce: CancellationException) {
            val sid = sessionId
            if (activeSessionId == sid) activeSessionId = null
            MediaProcessor.cancelSession(sid)
            runCatching { tempFile.delete() }
            throw ce
        } catch (_: Throwable) {
            val sid = sessionId
            if (activeSessionId == sid) activeSessionId = null
            runCatching { tempFile.delete() }
            null
        }
    }

    private fun proxyFileFor(dir: File, sourcePath: String, targetSide: Int): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(sourcePath.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(20)
        return File(dir, "proxy_${digest}_${targetSide}.mp4")
    }

    private fun pruneOldCacheFilesIfNeeded(dir: File, maxBytes: Long = 512L * 1024L * 1024L) {
        val files = dir.listFiles()?.filter { it.isFile && !it.name.endsWith(".tmp") } ?: return
        var total = files.sumOf { it.length() }
        if (total <= maxBytes) return
        files.sortedBy { it.lastModified() }.forEach { f ->
            if (total <= maxBytes * 3 / 4) return
            val len = f.length()
            if (f.delete()) total -= len
        }
    }
}

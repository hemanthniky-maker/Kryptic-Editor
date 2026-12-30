package com.example.data

import com.arthenica.ffmpegkit.FFmpegKitConfig

object MediaProcessor {

    private val initLock = Any()

    @Volatile
    private var engineInitDone = false

    private var engineInitFailure: Throwable? = null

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
}

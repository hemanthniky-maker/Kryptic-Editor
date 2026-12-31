package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.data.AiDirectorService
import com.example.data.AiTranscriptCache
import com.example.data.AiUsageTracker
import com.example.data.AiVideoAnalyzer
import com.example.data.MediaProcessor
import com.example.model.AiCaptionPlan
import com.example.model.AiEditPlan
import com.example.model.AiMediaAnalysis
import com.example.model.AiProvider
import com.example.model.AiServiceMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface AiServiceJobState {
    data object Idle : AiServiceJobState
    data class Running(val progress: Float, val stage: String, val mode: AiServiceMode = AiServiceMode.MAGIC_EDIT) : AiServiceJobState
    data class Completed(
        val plan: AiEditPlan,
        val analysis: AiMediaAnalysis,
        val targetClipId: String,
        val musicCachePath: String?,
        val musicUriString: String?,
        val musicDisplayName: String?,
        val musicDurationMs: Long
    ) : AiServiceJobState
    data class SubtitlesCompleted(
        val captions: List<AiCaptionPlan>,
        val speakerCount: Int,
        val usedCachedSrt: Boolean,
        val targetClipId: String
    ) : AiServiceJobState
    data class Failed(val message: String, val mode: AiServiceMode = AiServiceMode.MAGIC_EDIT) : AiServiceJobState
}

data class AiServiceRequest(
    val provider: AiProvider,
    val apiKey: String,
    val modelId: String?,
    val customBaseUrl: String? = null,
    val userPrompt: String,
    val targetClipId: String,
    val videoPath: String,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val hasAudio: Boolean,
    val musicCachePath: String?,
    val musicUriString: String?,
    val musicDisplayName: String?,
    val musicDurationMs: Long,
    val forceRetranscribe: Boolean = false,
    val existingProjectSubtitles: List<AiCaptionPlan> = emptyList(),
    val mode: AiServiceMode = AiServiceMode.MAGIC_EDIT,
    val detectMultiSpeaker: Boolean = true,
    val safeZonePresetLabel: String? = null,
    val timelineSnapshotSummary: String? = null,
    val isTimelineEdited: Boolean = false
)

class AiProcessingService : Service() {

    inner class LocalBinder : Binder() {
        fun getService(): AiProcessingService = this@AiProcessingService
    }

    private val binder = LocalBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var activeJob: Job? = null

    @Volatile
    private var activeFfmpegSessionId: Long? = null

    private val _jobState = MutableStateFlow<AiServiceJobState>(AiServiceJobState.Idle)
    val jobState: StateFlow<AiServiceJobState> = _jobState.asStateFlow()

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            cancelCurrentJob()
        }
        return START_NOT_STICKY
    }

    private var activeMode: AiServiceMode = AiServiceMode.MAGIC_EDIT

    fun startAiJob(request: AiServiceRequest) {
        activeJob?.cancel()
        MediaProcessor.cancelSession(activeFfmpegSessionId)
        activeFfmpegSessionId = null
        activeMode = request.mode

        val label = if (request.mode == AiServiceMode.SUBTITLES_ONLY) "Preparing AI Subtitles…" else "Preparing AI Magic Edit…"
        val initialNote = buildNotification(label, 4)
        promoteToForeground(initialNote)
        _jobState.value = AiServiceJobState.Running(0.04f, "Preparing media…", request.mode)

        activeJob = serviceScope.launch {
            try {
                val mediaSig = AiTranscriptCache.computeMediaSignature(
                    videoPath = request.videoPath,
                    durationMs = request.durationMs
                )
                var cachedSrt = if (!request.forceRetranscribe) {
                    AiTranscriptCache.loadCachedSrtBySignature(applicationContext, mediaSig)
                } else {
                    null
                }
                if (cachedSrt == null &&
                    !request.forceRetranscribe &&
                    request.mode == AiServiceMode.MAGIC_EDIT &&
                    request.existingProjectSubtitles.isNotEmpty()
                ) {
                    cachedSrt = AiTranscriptCache.saveCachedSrt(
                        context = applicationContext,
                        signature = mediaSig,
                        captions = request.existingProjectSubtitles
                    )
                }

                // Fast path for dedicated AI Subtitles when cached SRT already exists
                if (request.mode == AiServiceMode.SUBTITLES_ONLY && cachedSrt != null) {
                    AiUsageTracker.recordCacheHit(applicationContext, request.provider)
                    updateProgress(0.92f, "Loading saved SRT (${cachedSrt.info.cueCount} cues)…")
                    val cachedCaptions = cachedSrt.cues.map { cue ->
                        AiCaptionPlan(
                            startSec = cue.startMs / 1000.0,
                            endSec = cue.endMs / 1000.0,
                            text = cue.text,
                            speaker = if (request.detectMultiSpeaker) cue.speakerId.coerceIn(1, 6) else 1
                        )
                    }
                    val spkCount = cachedCaptions.map { it.speaker.coerceIn(1, 6) }.distinct().size.coerceAtLeast(1)
                    val spkNote = if (spkCount > 1) " · $spkCount speakers" else ""
                    _jobState.value = AiServiceJobState.SubtitlesCompleted(
                        captions = cachedCaptions,
                        speakerCount = spkCount,
                        usedCachedSrt = true,
                        targetClipId = request.targetClipId
                    )
                    postResultNotification(
                        title = "AI Subtitles ready",
                        message = "Loaded ${cachedCaptions.size} subtitle cues$spkNote from saved SRT.",
                        isError = false
                    )
                    finishForeground()
                    return@launch
                }

                val hasMusic = request.mode == AiServiceMode.MAGIC_EDIT && !request.musicCachePath.isNullOrBlank()
                val cachedFeatures = if (!hasMusic) {
                    AiTranscriptCache.loadCachedMediaFeatures(applicationContext, mediaSig)
                } else {
                    null
                }

                val rawAnalysis = if (cachedFeatures != null && (cachedSrt != null || !request.hasAudio)) {
                    updateProgress(0.45f, "Reusing saved SRT & media analysis…")
                    val faceSpeakers = cachedFeatures.faceSamples.maxOfOrNull { it.faces.size }?.coerceAtLeast(1) ?: 1
                    AiMediaAnalysis(
                        durationSec = cachedFeatures.durationSec,
                        width = cachedFeatures.width,
                        height = cachedFeatures.height,
                        hasAudio = cachedFeatures.hasAudio,
                        videoPath = request.videoPath,
                        silenceRanges = cachedFeatures.silenceRanges,
                        speechRanges = cachedFeatures.speechRanges,
                        beatTimestampsSec = cachedFeatures.beatTimestampsSec,
                        faceSamples = cachedFeatures.faceSamples,
                        fineSpeechWindows = cachedFeatures.fineSpeechWindows,
                        detectedSpeakerCount = faceSpeakers,
                        safeZonePresetLabel = request.safeZonePresetLabel,
                        timelineSnapshotSummary = request.timelineSnapshotSummary,
                        isTimelineEdited = request.isTimelineEdited
                    )
                } else {
                    AiVideoAnalyzer.analyze(
                        context = applicationContext,
                        videoPath = request.videoPath,
                        durationMs = request.durationMs,
                        width = request.width,
                        height = request.height,
                        hasAudio = request.hasAudio,
                        provider = request.provider,
                        musicPath = if (request.mode == AiServiceMode.MAGIC_EDIT) request.musicCachePath else null,
                        skipAudioExtraction = (cachedSrt != null),
                        onSessionCreated = { activeFfmpegSessionId = it },
                        onProgress = { pct, stage ->
                            updateProgress(pct, stage)
                        }
                    ).also { analyzed ->
                        if (!hasMusic) {
                            AiTranscriptCache.saveCachedMediaFeatures(applicationContext, mediaSig, analyzed)
                        }
                    }.copy(
                        safeZonePresetLabel = request.safeZonePresetLabel,
                        timelineSnapshotSummary = request.timelineSnapshotSummary,
                        isTimelineEdited = request.isTimelineEdited
                    )
                }

                if (request.mode == AiServiceMode.SUBTITLES_ONLY) {
                    val subResult = AiDirectorService.transcribeSubtitlesOnly(
                        context = applicationContext,
                        provider = request.provider,
                        apiKey = request.apiKey,
                        modelId = request.modelId,
                        customBaseUrl = request.customBaseUrl,
                        analysis = rawAnalysis,
                        detectMultiSpeaker = request.detectMultiSpeaker,
                        onStageProgress = { pct, stage -> updateProgress(pct, stage) }
                    )
                    val (captions, spkCount) = subResult.getOrElse { err ->
                        val errMsg = err.message ?: "Unable to generate subtitles."
                        _jobState.value = AiServiceJobState.Failed(
                            message = errMsg,
                            mode = AiServiceMode.SUBTITLES_ONLY
                        )
                        postResultNotification(
                            title = "AI Subtitles failed",
                            message = errMsg,
                            isError = true
                        )
                        finishForeground()
                        return@launch
                    }
                    AiTranscriptCache.saveCachedSrt(applicationContext, mediaSig, captions)
                    updateProgress(0.96f, "Adding ${captions.size} subtitles…")
                    val spkNote = if (spkCount > 1) " · $spkCount speakers" else ""
                    _jobState.value = AiServiceJobState.SubtitlesCompleted(
                        captions = captions,
                        speakerCount = spkCount,
                        usedCachedSrt = false,
                        targetClipId = request.targetClipId
                    )
                    postResultNotification(
                        title = "AI Subtitles ready",
                        message = "Generated ${captions.size} subtitle cues$spkNote.",
                        isError = false
                    )
                    finishForeground()
                    return@launch
                }

                val analysis = if (cachedSrt != null) {
                    AiUsageTracker.recordCacheHit(applicationContext, request.provider)
                    updateProgress(0.64f, "Reusing saved SRT (${cachedSrt.info.cueCount} cues · audio skipped)…")
                    rawAnalysis.copy(
                        audioMp3Base64 = null,
                        audioMp3Bytes = null,
                        spokenTranscript = cachedSrt.promptTranscript,
                        detectedSpeakerCount = maxOf(rawAnalysis.detectedSpeakerCount, cachedSrt.info.speakerCount),
                        usedCachedSrt = true
                    )
                } else {
                    rawAnalysis
                }

                val providerName = request.provider.displayName
                updateProgress(0.68f, "Directing edit with $providerName…")

                var transcriptSaved = false
                val planResult = AiDirectorService.generateEditPlan(
                    context = applicationContext,
                    provider = request.provider,
                    apiKey = request.apiKey,
                    modelId = request.modelId,
                    customBaseUrl = request.customBaseUrl,
                    userPrompt = request.userPrompt,
                    analysis = analysis,
                    hasBackgroundMusic = hasMusic,
                    onTranscriptGenerated = { captions, _ ->
                        if (captions.isNotEmpty()) {
                            AiTranscriptCache.saveCachedSrt(applicationContext, mediaSig, captions)
                            transcriptSaved = true
                        }
                    },
                    onStageProgress = { pct, stage ->
                        updateProgress(pct, stage)
                    }
                )

                val plan = planResult.getOrElse { err ->
                    val errMsg = err.message ?: "Unable to generate AI edit plan."
                    _jobState.value = AiServiceJobState.Failed(
                        message = errMsg,
                        mode = AiServiceMode.MAGIC_EDIT
                    )
                    postResultNotification(
                        title = "AI Magic Edit failed",
                        message = errMsg,
                        isError = true
                    )
                    finishForeground()
                    return@launch
                }

                if (!transcriptSaved &&
                    cachedSrt == null &&
                    !plan.mode.equals("patch", ignoreCase = true) &&
                    plan.captions.isNotEmpty()
                ) {
                    AiTranscriptCache.saveCachedSrt(applicationContext, mediaSig, plan.captions)
                }

                updateProgress(0.96f, "Applying timeline edits…")
                _jobState.value = AiServiceJobState.Completed(
                    plan = plan,
                    analysis = analysis.copy(audioMp3Base64 = null, audioMp3Bytes = null, rawPcmBytes = null),
                    targetClipId = request.targetClipId,
                    musicCachePath = request.musicCachePath,
                    musicUriString = request.musicUriString,
                    musicDisplayName = request.musicDisplayName,
                    musicDurationMs = request.musicDurationMs
                )
                val summaryMsg = if (plan.operations.isNotEmpty() && plan.clips.isEmpty()) {
                    "Applied ${plan.operations.size} timeline tool edits (${plan.aspectRatio})."
                } else {
                    "Applied ${plan.clips.size} cuts and ${plan.captions.size} captions (${plan.aspectRatio})."
                }
                postResultNotification(
                    title = "AI Magic Edit complete",
                    message = summaryMsg,
                    isError = false
                )
            } catch (_: CancellationException) {
                _jobState.value = AiServiceJobState.Idle
            } catch (t: Throwable) {
                val errMsg = t.message ?: "AI processing encountered an unexpected error."
                _jobState.value = AiServiceJobState.Failed(
                    message = errMsg,
                    mode = activeMode
                )
                postResultNotification(
                    title = if (activeMode == AiServiceMode.SUBTITLES_ONLY) "AI Subtitles failed" else "AI Magic Edit failed",
                    message = errMsg,
                    isError = true
                )
            } finally {
                activeFfmpegSessionId = null
                finishForeground()
            }
        }
    }

    fun cancelCurrentJob() {
        activeJob?.cancel()
        activeJob = null
        MediaProcessor.cancelSession(activeFfmpegSessionId)
        activeFfmpegSessionId = null
        _jobState.value = AiServiceJobState.Idle
        finishForeground()
    }

    fun acknowledgeTerminalState() {
        if (_jobState.value !is AiServiceJobState.Running) {
            _jobState.value = AiServiceJobState.Idle
        }
    }

    override fun onDestroy() {
        activeJob?.cancel()
        MediaProcessor.cancelSession(activeFfmpegSessionId)
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun updateProgress(progress: Float, stage: String) {
        val clamped = progress.coerceIn(0f, 1f)
        _jobState.value = AiServiceJobState.Running(clamped, stage, activeMode)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm?.notify(NOTIFICATION_ID, buildNotification(stage, (clamped * 100).toInt()))
    }

    private fun promoteToForeground(notification: Notification) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }
    }

    private fun finishForeground() {
        runCatching {
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
        runCatching {
            stopSelf()
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "AI Magic Edit Processing",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps AI video analysis running smoothly when switching apps."
                setShowBadge(false)
            }
            val alertChannel = NotificationChannel(
                RESULT_CHANNEL_ID,
                "AI Job Completion & Errors",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Alerts you when AI Magic Edit or AI Subtitles finish or fail."
                enableVibration(true)
                setShowBadge(true)
            }
            nm.createNotificationChannel(channel)
            nm.createNotificationChannel(alertChannel)
        }
    }

    private fun postResultNotification(title: String, message: String, isError: Boolean) {
        ensureNotificationChannel()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            2,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, RESULT_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(if (isError) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(if (isError) NotificationCompat.CATEGORY_ERROR else NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(true)
            .setContentIntent(openPending)
            .build()
        runCatching {
            nm.notify(RESULT_NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(stage: String, percent: Int): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val cancelIntent = Intent(this, AiProcessingService::class.java).apply {
            action = ACTION_CANCEL
        }
        val cancelPending = PendingIntent.getService(
            this,
            1,
            cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = if (activeMode == AiServiceMode.SUBTITLES_ONLY) {
            "Kryptic Editor · AI Subtitles"
        } else {
            "Kryptic Editor · AI Magic Edit"
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(stage)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, percent.coerceIn(0, 100), false)
            .setContentIntent(openPending)
            .addAction(0, "Cancel", cancelPending)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "kryptic_ai_processing"
        private const val RESULT_CHANNEL_ID = "kryptic_ai_alerts"
        private const val NOTIFICATION_ID = 4207
        private const val RESULT_NOTIFICATION_ID = 4208
        const val ACTION_CANCEL = "com.example.action.CANCEL_AI_EDIT"
    }
}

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
import com.example.data.AiVideoAnalyzer
import com.example.data.MediaProcessor
import com.example.model.AiEditPlan
import com.example.model.AiMediaAnalysis
import com.example.model.AiProvider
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
    data class Running(val progress: Float, val stage: String) : AiServiceJobState
    data class Completed(
        val plan: AiEditPlan,
        val analysis: AiMediaAnalysis,
        val targetClipId: String,
        val musicCachePath: String?,
        val musicUriString: String?,
        val musicDisplayName: String?,
        val musicDurationMs: Long
    ) : AiServiceJobState
    data class Failed(val message: String) : AiServiceJobState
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
    val musicDurationMs: Long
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

    fun startAiJob(request: AiServiceRequest) {
        activeJob?.cancel()
        MediaProcessor.cancelSession(activeFfmpegSessionId)
        activeFfmpegSessionId = null

        val initialNote = buildNotification("Preparing AI Magic Edit…", 4)
        promoteToForeground(initialNote)
        _jobState.value = AiServiceJobState.Running(0.04f, "Preparing media…")

        activeJob = serviceScope.launch {
            try {
                val analysis = AiVideoAnalyzer.analyze(
                    context = applicationContext,
                    videoPath = request.videoPath,
                    durationMs = request.durationMs,
                    width = request.width,
                    height = request.height,
                    hasAudio = request.hasAudio,
                    provider = request.provider,
                    musicPath = request.musicCachePath,
                    onSessionCreated = { activeFfmpegSessionId = it },
                    onProgress = { pct, stage ->
                        updateProgress(pct, stage)
                    }
                )

                val providerName = request.provider.displayName
                updateProgress(0.68f, "Directing edit with $providerName…")

                val planResult = AiDirectorService.generateEditPlan(
                    context = applicationContext,
                    provider = request.provider,
                    apiKey = request.apiKey,
                    modelId = request.modelId,
                    customBaseUrl = request.customBaseUrl,
                    userPrompt = request.userPrompt,
                    analysis = analysis,
                    hasBackgroundMusic = !request.musicCachePath.isNullOrBlank()
                )

                val plan = planResult.getOrElse { err ->
                    _jobState.value = AiServiceJobState.Failed(
                        err.message ?: "Unable to generate AI edit plan."
                    )
                    finishForeground()
                    return@launch
                }

                updateProgress(0.96f, "Applying timeline edits…")
                _jobState.value = AiServiceJobState.Completed(
                    plan = plan,
                    analysis = analysis.copy(audioMp3Base64 = null, audioMp3Bytes = null),
                    targetClipId = request.targetClipId,
                    musicCachePath = request.musicCachePath,
                    musicUriString = request.musicUriString,
                    musicDisplayName = request.musicDisplayName,
                    musicDurationMs = request.musicDurationMs
                )
            } catch (_: CancellationException) {
                _jobState.value = AiServiceJobState.Idle
            } catch (t: Throwable) {
                _jobState.value = AiServiceJobState.Failed(
                    t.message ?: "AI Magic Edit encountered an unexpected error."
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
        _jobState.value = AiServiceJobState.Running(clamped, stage)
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
            nm.createNotificationChannel(channel)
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

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Kryptic Editor · AI Magic Edit")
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
        private const val NOTIFICATION_ID = 4207
        const val ACTION_CANCEL = "com.example.action.CANCEL_AI_EDIT"
    }
}

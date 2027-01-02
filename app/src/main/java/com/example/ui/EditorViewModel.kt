package com.example.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFprobeKit
import com.arthenica.ffmpegkit.ReturnCode
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.example.data.AiDirectorService
import com.example.data.AiPlanValidator
import com.example.data.AiPostEditVerifier
import com.example.data.AiTimelineBuilder
import com.example.data.AiTimelineInspector
import com.example.data.AiToolExecutor
import com.example.data.AiTranscriptCache
import com.example.data.AiUsageTracker
import com.example.data.AiVideoAnalyzer
import com.example.data.ApiKeyManager
import com.example.data.EditorExporter
import com.example.data.EditorStorage
import com.example.data.MediaProcessor
import com.example.data.OfflineWhisperManager
import com.example.data.PreviewProxyManager
import com.example.data.SrtCue
import com.example.data.SrtParser
import com.example.model.AiCaptionPlan
import com.example.model.AiCopilotTurn
import com.example.model.AiEditOperation
import com.example.model.AiKeyVerificationState
import com.example.model.AiMagicEditState
import com.example.model.AiPendingPlanPreview
import com.example.model.AiProvider
import com.example.model.AiServiceMode
import com.example.model.AiSubtitleScope
import com.example.model.AiSubtitlesState
import com.example.model.OfflineWhisperModel
import com.example.util.KrypticDiagnostics
import com.example.model.AnimatableProperty
import com.example.model.AspectRatioPreset
import com.example.model.CachedAiSrtInfo
import com.example.model.EasingType
import com.example.model.EditorAudioTrack
import com.example.model.EditorClip
import com.example.service.AiProcessingService
import com.example.service.AiServiceJobState
import com.example.service.AiServiceRequest
import com.example.service.AiSubtitleClipTarget
import com.example.model.EditorColorGrade
import com.example.model.EditorExportSettings
import com.example.model.EditorExportState
import com.example.model.EditorProject
import com.example.model.EditorSheetType
import com.example.model.EditorTextOverlay
import com.example.model.EditorToolTab
import com.example.model.EditorTrack
import com.example.model.EditorTrackType
import com.example.model.EditorTransitionType
import com.example.model.EditorUiState
import com.example.model.FourKDownscaleOption
import com.example.model.FourKTranscodeState
import com.example.model.AssetStatus
import com.example.model.Keyframe
import com.example.model.KeyframeInterpolator
import com.example.model.MediaAsset
import com.example.model.MediaAssetType
import com.example.model.NewProjectConfig
import com.example.model.Pending4kImportPrompt
import com.example.model.PreviewQuality
import com.example.model.TextAnimationStyle
import com.example.model.evaluateProperty
import com.example.model.timelineItemKey
import com.example.util.FileHelper
import com.example.util.SubtitleHighlightUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToLong
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import kotlin.math.abs

sealed interface EditorEvent {
    data class ShowMessage(val message: String) : EditorEvent
}

class EditorViewModel(application: Application) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(EditorUiState())
    val uiState: StateFlow<EditorUiState> = _uiState.asStateFlow()

    private val _filmstrips = MutableStateFlow<Map<String, List<Bitmap>>>(emptyMap())
    val filmstrips: StateFlow<Map<String, List<Bitmap>>> = _filmstrips.asStateFlow()

    private val _waveforms = MutableStateFlow<Map<String, List<Float>>>(emptyMap())
    val waveforms: StateFlow<Map<String, List<Float>>> = _waveforms.asStateFlow()

    private val _draftThumbnails = MutableStateFlow<Map<String, Bitmap>>(emptyMap())
    val draftThumbnails: StateFlow<Map<String, Bitmap>> = _draftThumbnails.asStateFlow()

    private val _event = MutableStateFlow<EditorEvent?>(null)
    val event: StateFlow<EditorEvent?> = _event.asStateFlow()

    private data class UndoSnapshot(
        val project: EditorProject,
        val copilotHistory: List<AiCopilotTurn>,
        val label: String = ""
    )

    private val undoStack = ArrayDeque<UndoSnapshot>()
    private val redoStack = ArrayDeque<UndoSnapshot>()
    private val maxHistory = 30

    private var continuousEditBaseline: UndoSnapshot? = null
    private var lastSavedProject: EditorProject? = null

    private var exportJob: Job? = null
    private var activeExportSessionId: Long? = null
    private var verifyJob: Job? = null
    private var proxyJob: Job? = null
    private var pending4kDecision: CompletableDeferred<Pair<FourKDownscaleOption, Boolean>>? = null
    private var active4kSessionId: Long? = null

    private var aiService: AiProcessingService? = null
    private var aiServiceBound: Boolean = false
    private var aiServiceObserverJob: Job? = null
    private var pendingServiceRequest: AiServiceRequest? = null
    private var openAiSheetAfterKeySaved: Boolean = false
    private var openAiSubtitlesAfterKeySaved: Boolean = false

    private val aiServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val svc = (binder as? AiProcessingService.LocalBinder)?.getService() ?: return
            aiService = svc
            aiServiceBound = true
            observeAiServiceState(svc)
            val queued = pendingServiceRequest
            if (queued != null) {
                pendingServiceRequest = null
                svc.startAiJob(queued)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            aiService = null
            aiServiceBound = false
            aiServiceObserverJob?.cancel()
            aiServiceObserverJob = null
        }
    }

    init {
        val am = getApplication<Application>().getSystemService(android.app.ActivityManager::class.java)
        val initialQuality = if (am?.isLowRamDevice == true) {
            PreviewQuality.FAST
        } else {
            PreviewQuality.FULL
        }
        _uiState.update { it.copy(previewQuality = initialQuality) }
        refreshDrafts()
        observeAiProviderSettings()
        observeOfflineWhisperState()
        observeAiUsage()
        bindAiServiceIfNeeded(startForeground = false)
    }

    fun cyclePreviewQuality() {
        _uiState.update { it.copy(previewQuality = it.previewQuality.next()) }
        scheduleLazyPreviewProxyGeneration()
    }

    fun cycleSafeZonePreset() {
        _uiState.update { it.copy(safeZonePreset = it.safeZonePreset.next()) }
    }

    fun setScrubbing(scrubbing: Boolean) {
        if (_uiState.value.isScrubbing != scrubbing) {
            _uiState.update { it.copy(isScrubbing = scrubbing) }
            if (scrubbing) {
                cancelLazyPreviewProxyGeneration()
            } else {
                scheduleLazyPreviewProxyGeneration()
            }
        }
    }

    private fun cancelLazyPreviewProxyGeneration() {
        proxyJob?.cancel()
        proxyJob = null
        PreviewProxyManager.cancelActiveProxy()
    }

    private fun scheduleLazyPreviewProxyGeneration() {
        val state = _uiState.value
        val project = state.project ?: return
        val quality = state.previewQuality
        if (quality == PreviewQuality.FULL ||
            state.isPlaying ||
            state.isScrubbing ||
            state.isAiBusy ||
            state.exportState is EditorExportState.Rendering
        ) {
            if (state.isPlaying || state.isScrubbing || state.isAiBusy || state.exportState is EditorExportState.Rendering) {
                cancelLazyPreviewProxyGeneration()
            }
            return
        }
        val targetSide = quality.targetShortSidePx ?: return
        val candidates = project.clips
            .filter { !it.isImage && PreviewProxyManager.shouldGenerateProxy(it.width, it.height, quality) }
            .distinctBy { it.effectivePlaybackPath }
        if (candidates.isEmpty()) return

        proxyJob?.cancel()
        proxyJob = viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            for (clip in candidates) {
                val cur = _uiState.value
                if (cur.isPlaying || cur.isScrubbing || cur.isAiBusy ||
                    cur.exportState is EditorExportState.Rendering ||
                    cur.previewQuality != quality
                ) {
                    break
                }
                val srcPath = clip.effectivePlaybackPath
                val cacheKey = PreviewProxyManager.cacheKey(srcPath, targetSide)
                val existingMapped = cur.previewProxyPaths[cacheKey]
                if (!existingMapped.isNullOrBlank() && File(existingMapped).exists()) continue

                val proxyPath = PreviewProxyManager.getOrCreateProxy(app, clip, quality)
                if (!proxyPath.isNullOrBlank()) {
                    _uiState.update { st ->
                        st.copy(previewProxyPaths = st.previewProxyPaths + (cacheKey to proxyPath))
                    }
                }
            }
        }
    }

    private fun observeAiUsage() {
        viewModelScope.launch {
            val app = getApplication<Application>()
            AiUsageTracker.observeUsageMap(app).collect { map ->
                _uiState.update { it.copy(aiUsageMap = map) }
            }
        }
    }

    fun consumeEvent() {
        _event.value = null
    }

    private fun emit(event: EditorEvent) {
        _event.value = event
    }

    fun refreshDrafts() {
        viewModelScope.launch {
            val app = getApplication<Application>()
            val summaries = EditorStorage.loadDraftSummaries(app)
            _uiState.update { it.copy(savedDrafts = summaries) }
            summaries.forEach { summary ->
                if (!_draftThumbnails.value.containsKey(summary.id) && !summary.firstClipPath.isNullOrBlank()) {
                    val bmp = EditorStorage.extractDraftThumbnail(summary.firstClipPath)
                    if (bmp != null) {
                        _draftThumbnails.update { it + (summary.id to bmp) }
                    }
                }
            }
        }
    }

    fun setPendingNewProjectConfig(config: NewProjectConfig?) {
        _uiState.update { it.copy(pendingNewProjectConfig = config) }
    }

    fun openOrAddClips(
        uris: List<Uri>,
        targetTrackId: String? = null
    ) {
        if (uris.isEmpty() || _uiState.value.isAiBusy) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingMedia = true) }
            val app = getApplication<Application>()
            val existing = _uiState.value.project
            val resolvedTrackId = targetTrackId
                ?: existing?.videoTracks?.firstOrNull()?.id
                ?: EditorClip.DEFAULT_VIDEO_TRACK_ID
            var cursorMs = existing?.clips
                ?.filter { it.trackId == resolvedTrackId }
                ?.maxOfOrNull { it.timelineEndMs }
                ?: 0L

            var workingTracks = (existing?.tracks ?: EditorProject.defaultTracks()).toMutableList()
            val vTracksSorted = workingTracks.filter { it.type == EditorTrackType.VIDEO }.sortedBy { it.orderIndex }
            val vIndex = vTracksSorted.indexOfFirst { it.id == resolvedTrackId }.coerceAtLeast(0)
            val aTracksSorted = workingTracks.filter { it.type == EditorTrackType.AUDIO }.sortedBy { it.orderIndex }
            val defaultPairedAudioTrackId = if (vIndex < aTracksSorted.size) {
                aTracksSorted[vIndex].id
            } else {
                val created = EditorTrack(
                    id = "track_a_${UUID.randomUUID().toString().take(6)}",
                    type = EditorTrackType.AUDIO,
                    name = "A${aTracksSorted.size + 1}",
                    orderIndex = (aTracksSorted.maxOfOrNull { it.orderIndex } ?: 0) + 1
                )
                workingTracks += created
                created.id
            }

            val existingAudioClips = (existing?.audioTracks ?: emptyList()).toMutableList()
            val workingAssets = (existing?.mediaAssets ?: emptyList()).toMutableList()
            val imported = mutableListOf<EditorClip>()
            val importedAudios = mutableListOf<EditorAudioTrack>()
            var batch4kChoice: FourKDownscaleOption? = null

            fun registerOrReuseWorkingAsset(
                sourceUriString: String,
                cachePath: String,
                displayName: String,
                mediaType: MediaAssetType,
                durationMs: Long,
                width: Int = 0,
                height: Int = 0,
                fps: Float = 0f,
                rotationDeg: Int = 0,
                hasAudio: Boolean = false
            ): MediaAsset {
                val match = workingAssets.firstOrNull { a ->
                    a.mediaType == mediaType && (
                        (sourceUriString.isNotBlank() && a.sourceUriString == sourceUriString) ||
                            (cachePath.isNotBlank() && a.cachePath == cachePath) ||
                            (a.displayName == displayName &&
                                a.durationMs == durationMs &&
                                a.width == width &&
                                a.height == height)
                        )
                }
                if (match != null) return match
                val created = MediaAsset(
                    assetId = UUID.randomUUID().toString(),
                    sourceUriString = sourceUriString,
                    cachePath = cachePath,
                    displayName = displayName,
                    mediaType = mediaType,
                    durationMs = durationMs.coerceAtLeast(250L),
                    width = width,
                    height = height,
                    fps = fps,
                    rotationDeg = rotationDeg,
                    hasAudio = hasAudio,
                    isAvailable = true,
                    processingStatus = AssetStatus.READY
                )
                workingAssets += created
                return created
            }

            for ((uriIndex, uri) in uris.withIndex()) {
                runCatching {
                    val uriStr = uri.toString()
                    val displayName = FileHelper.queryDisplayName(app, uri)
                    val fileSize = FileHelper.queryFileSize(app, uri)
                    val existingByUri = workingAssets.firstOrNull { a ->
                        a.sourceUriString == uriStr &&
                            a.mediaType != MediaAssetType.AUDIO &&
                            a.cachePath.isNotBlank() &&
                            File(a.cachePath).exists()
                    }
                    var workingFile = if (existingByUri != null) {
                        File(existingByUri.cachePath)
                    } else {
                        FileHelper.copyUriToEditorCache(app, uri, displayName)
                    }
                    val isImg = if (existingByUri != null) {
                        existingByUri.mediaType == MediaAssetType.IMAGE
                    } else {
                        isImageMedia(app, uri, displayName, workingFile)
                    }
                    val clip = if (isImg) {
                        val bounds = if (existingByUri != null && existingByUri.width > 0 && existingByUri.height > 0) {
                            existingByUri.width to existingByUri.height
                        } else {
                            readImageBounds(workingFile.absolutePath)
                                ?: run {
                                    if (existingByUri == null) runCatching { workingFile.delete() }
                                    error("Unable to read image from $displayName.")
                                }
                        }
                        val asset = existingByUri ?: registerOrReuseWorkingAsset(
                            sourceUriString = uriStr,
                            cachePath = workingFile.absolutePath,
                            displayName = displayName,
                            mediaType = MediaAssetType.IMAGE,
                            durationMs = 4_000L,
                            width = bounds.first.coerceAtLeast(240),
                            height = bounds.second.coerceAtLeast(240),
                            fps = 30f,
                            hasAudio = false
                        )
                        EditorClip(
                            assetId = asset.assetId,
                            trackId = resolvedTrackId,
                            timelineStartMs = cursorMs,
                            sourceUriString = asset.sourceUriString,
                            cachePath = asset.cachePath,
                            displayName = asset.displayName,
                            isImage = true,
                            sourceDurationMs = 4_000L,
                            trimStartMs = 0L,
                            trimEndMs = 4_000L,
                            width = asset.width.coerceAtLeast(240),
                            height = asset.height.coerceAtLeast(240),
                            fps = 30f,
                            hasAudio = false
                        )
                    } else if (existingByUri != null) {
                        val dur = existingByUri.durationMs.coerceAtLeast(300L)
                        val linkId = if (existingByUri.hasAudio) UUID.randomUUID().toString() else null
                        val videoClip = EditorClip(
                            assetId = existingByUri.assetId,
                            trackId = resolvedTrackId,
                            timelineStartMs = cursorMs,
                            sourceUriString = existingByUri.sourceUriString,
                            cachePath = existingByUri.cachePath,
                            displayName = existingByUri.displayName,
                            isImage = false,
                            sourceDurationMs = dur,
                            trimStartMs = 0L,
                            trimEndMs = dur,
                            width = existingByUri.width.coerceAtLeast(240),
                            height = existingByUri.height.coerceAtLeast(240),
                            fps = existingByUri.fps.takeIf { it > 0f } ?: 30f,
                            hasAudio = existingByUri.hasAudio,
                            linkGroupId = linkId,
                            hasDetachedAudio = existingByUri.hasAudio
                        )
                        if (existingByUri.hasAudio && linkId != null) {
                            val clipStart = videoClip.timelineStartMs
                            val clipEnd = videoClip.timelineEndMs
                            val targetAudioId = chooseFreeOrCreateAudioTrack(
                                tracks = workingTracks,
                                existingAudios = existingAudioClips + importedAudios,
                                preferredTrackId = defaultPairedAudioTrackId,
                                startMs = clipStart,
                                endMs = clipEnd
                            )
                            importedAudios += EditorAudioTrack(
                                assetId = existingByUri.assetId,
                                trackId = targetAudioId,
                                sourceUriString = existingByUri.sourceUriString,
                                cachePath = existingByUri.cachePath,
                                displayName = existingByUri.displayName,
                                durationMs = dur,
                                trimStartMs = 0L,
                                trimEndMs = dur,
                                startOffsetMs = clipStart,
                                volume = 1f,
                                muted = false,
                                linkGroupId = linkId
                            )
                        }
                        videoClip
                    } else {
                        val lastError = StringBuilder()
                        var meta = readVideoMetadata(workingFile.absolutePath, lastError)
                            ?: run {
                                runCatching { workingFile.delete() }
                                val detail = lastError.toString().trim().takeIf { it.isNotEmpty() }?.let { " ($it)" }.orEmpty()
                                error("Unable to read valid video stream from $displayName$detail.")
                            }

                        if (MediaProcessor.isHighRes4kOrAbove(meta.width, meta.height)) {
                            val chosenOption = batch4kChoice ?: run {
                                val deferred = CompletableDeferred<Pair<FourKDownscaleOption, Boolean>>()
                                pending4kDecision = deferred
                                _uiState.update {
                                    it.copy(
                                        pending4kImportPrompt = Pending4kImportPrompt(
                                            displayName = displayName,
                                            width = meta.width,
                                            height = meta.height,
                                            durationMs = meta.durationMs,
                                            fileSizeBytes = fileSize,
                                            remaining4kCount = (uris.size - uriIndex - 1).coerceAtLeast(0)
                                        )
                                    )
                                }
                                val (opt, applyAll) = try {
                                    deferred.await()
                                } finally {
                                    pending4kDecision = null
                                    _uiState.update { it.copy(pending4kImportPrompt = null) }
                                }
                                if (applyAll) batch4kChoice = opt
                                opt
                            }

                            val targetShortSide = chosenOption.maxShortSide
                            if (targetShortSide != null) {
                                val downscaledFile = File(
                                    workingFile.parentFile,
                                    "${workingFile.nameWithoutExtension}_${targetShortSide}p.mp4"
                                )
                                _uiState.update {
                                    it.copy(
                                        fourKTranscodeState = FourKTranscodeState.Running(
                                            displayName = displayName,
                                            targetLabel = chosenOption.label,
                                            progress = 0.02f
                                        )
                                    )
                                }
                                val run = try {
                                    MediaProcessor.downscaleVideo(
                                        inputPath = workingFile.absolutePath,
                                        outputPath = downscaledFile.absolutePath,
                                        srcWidth = meta.width,
                                        srcHeight = meta.height,
                                        targetShortSide = targetShortSide,
                                        hasAudio = meta.hasAudio,
                                        expectedDurationMs = meta.durationMs,
                                        onSessionCreated = { sid -> active4kSessionId = sid },
                                        onProgress = { pct ->
                                            _uiState.update { st ->
                                                st.copy(
                                                    fourKTranscodeState = FourKTranscodeState.Running(
                                                        displayName = displayName,
                                                        targetLabel = chosenOption.label,
                                                        progress = pct.coerceIn(0.02f, 0.99f)
                                                    )
                                                )
                                            }
                                        }
                                    )
                                } finally {
                                    active4kSessionId = null
                                    _uiState.update { it.copy(fourKTranscodeState = FourKTranscodeState.Idle) }
                                }

                                if (run.cancelled) {
                                    runCatching { downscaledFile.delete() }
                                    emit(EditorEvent.ShowMessage("Downscale cancelled; kept original 4K copy."))
                                } else if (run.succeeded && downscaledFile.exists() && downscaledFile.length() > 0L) {
                                    val downMeta = readVideoMetadata(downscaledFile.absolutePath, StringBuilder())
                                    if (downMeta != null) {
                                        runCatching { workingFile.delete() }
                                        workingFile = downscaledFile
                                        meta = downMeta
                                    } else {
                                        runCatching { downscaledFile.delete() }
                                    }
                                } else {
                                    runCatching { downscaledFile.delete() }
                                    emit(EditorEvent.ShowMessage(run.errorMessage ?: "Downscale failed; kept original 4K copy."))
                                }
                            }
                        }

                        val dur = meta.durationMs.coerceAtLeast(300L)
                        val asset = existingByUri ?: registerOrReuseWorkingAsset(
                            sourceUriString = uriStr,
                            cachePath = workingFile.absolutePath,
                            displayName = displayName,
                            mediaType = MediaAssetType.VIDEO,
                            durationMs = dur,
                            width = meta.width.coerceAtLeast(240),
                            height = meta.height.coerceAtLeast(240),
                            fps = meta.fps,
                            hasAudio = meta.hasAudio
                        )
                        val linkId = if (asset.hasAudio) UUID.randomUUID().toString() else null
                        val videoClip = EditorClip(
                            assetId = asset.assetId,
                            trackId = resolvedTrackId,
                            timelineStartMs = cursorMs,
                            sourceUriString = asset.sourceUriString,
                            cachePath = asset.cachePath,
                            displayName = asset.displayName,
                            isImage = false,
                            sourceDurationMs = dur,
                            trimStartMs = 0L,
                            trimEndMs = dur,
                            width = asset.width.coerceAtLeast(240),
                            height = asset.height.coerceAtLeast(240),
                            fps = asset.fps,
                            hasAudio = asset.hasAudio,
                            linkGroupId = linkId,
                            hasDetachedAudio = asset.hasAudio
                        )
                        if (asset.hasAudio && linkId != null) {
                            val clipStart = videoClip.timelineStartMs
                            val clipEnd = videoClip.timelineEndMs
                            val targetAudioId = chooseFreeOrCreateAudioTrack(
                                tracks = workingTracks,
                                existingAudios = existingAudioClips + importedAudios,
                                preferredTrackId = defaultPairedAudioTrackId,
                                startMs = clipStart,
                                endMs = clipEnd
                            )
                            val linkedAudio = EditorAudioTrack(
                                assetId = asset.assetId,
                                trackId = targetAudioId,
                                sourceUriString = asset.sourceUriString,
                                cachePath = asset.cachePath,
                                displayName = asset.displayName,
                                durationMs = dur,
                                trimStartMs = 0L,
                                trimEndMs = dur,
                                startOffsetMs = clipStart,
                                volume = 1f,
                                muted = false,
                                linkGroupId = linkId
                            )
                            importedAudios += linkedAudio
                        }
                        videoClip
                    }
                    cursorMs = clip.timelineEndMs
                    clip
                }.onSuccess { clip ->
                    imported += clip
                }.onFailure { err ->
                    emit(EditorEvent.ShowMessage(err.message ?: "Failed to import clip."))
                }
            }

            if (imported.isEmpty()) {
                _uiState.update { it.copy(isLoadingMedia = false) }
                return@launch
            }

            val currentAfterImport = _uiState.value.project
            val pending = _uiState.value.pendingNewProjectConfig
            val updatedProject = if (currentAfterImport == null) {
                undoStack.clear()
                redoStack.clear()
                continuousEditBaseline = null
                lastSavedProject = null
                val rawDisplayName = imported.first().displayName
                    .substringBeforeLast('.')
                    .trim()
                val isNumericPickerId = rawDisplayName.isEmpty() || Regex("^\\d+$").matches(rawDisplayName)
                val baseTitle = pending?.title?.trim()?.take(28)?.ifBlank { null }
                    ?: if (isNumericPickerId) "Untitled Edit"
                    else rawDisplayName.take(28).ifBlank { "Untitled Edit" }
                KrypticDiagnostics.log(
                    category = "import",
                    action = "project_created",
                    details = "clips=${imported.size}, rawNumericId=$isNumericPickerId, title=$baseTitle"
                )
                EditorProject(
                    title = baseTitle,
                    aspectRatio = pending?.aspectRatio ?: AspectRatioPreset.ORIGINAL,
                    tracks = workingTracks,
                    clips = imported,
                    audioTracks = importedAudios,
                    mediaAssets = workingAssets
                ).ensureTracksAndClamp()
            } else {
                flushContinuousEditIfNeeded()
                pushUndoSnapshot(currentAfterImport)
                val mergedTracks = (currentAfterImport.tracks + workingTracks).distinctBy { it.id }
                val mergedAssets = (currentAfterImport.mediaAssets + workingAssets).distinctBy { it.assetId }
                currentAfterImport.copy(
                    updatedAtMs = System.currentTimeMillis(),
                    revision = currentAfterImport.revision + 1L,
                    tracks = mergedTracks,
                    clips = currentAfterImport.clips + imported,
                    audioTracks = currentAfterImport.audioTracks + importedAudios,
                    mediaAssets = mergedAssets
                ).ensureTracksAndClamp()
            }

            _uiState.update {
                it.copy(
                    project = updatedProject,
                    pendingNewProjectConfig = null,
                    exportSettings = if (currentAfterImport == null && pending != null) {
                        it.exportSettings.copy(resolution = pending.resolution)
                    } else it.exportSettings,
                    activeClipId = null,
                    activeAudioClipId = null,
                    activeTextId = null,
                    selectedTimelineKeys = emptySet(),
                    activeTool = if (currentAfterImport == null) null else it.activeTool,
                    activeSheet = if (currentAfterImport == null) null else it.activeSheet,
                    isToolSheetExpanded = if (currentAfterImport == null) false else it.isToolSheetExpanded,
                    isLoadingMedia = false,
                    hasUnsavedChanges = true,
                    canUndo = undoStack.isNotEmpty(),
                    canRedo = redoStack.isNotEmpty()
                )
            }

            imported.forEach { clip -> loadClipVisuals(clip) }
            importedAudios.forEach { aud -> loadAudioWaveform(aud.id, aud.effectivePlaybackPath, aud.durationMs) }
        }
    }

    fun addAudioTrack(uri: Uri, targetTrackId: String? = null) {
        val current = _uiState.value.project ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingMedia = true) }
            val app = getApplication<Application>()
            runCatching {
                val uriStr = uri.toString()
                val name = FileHelper.queryDisplayName(app, uri)
                val existingAsset = current.mediaAssets.firstOrNull { a ->
                    a.mediaType == MediaAssetType.AUDIO &&
                        a.sourceUriString == uriStr &&
                        a.cachePath.isNotBlank() &&
                        File(a.cachePath).exists()
                }
                val cached = if (existingAsset != null) {
                    File(existingAsset.cachePath)
                } else {
                    copyAudioToCache(app, uri, name)
                }
                val durationMs = existingAsset?.durationMs?.coerceAtLeast(400L)
                    ?: readAudioDurationMs(cached.absolutePath).coerceAtLeast(400L)
                val preferredTrackId = targetTrackId
                    ?: findBestAudioTrackForRange(current, _uiState.value.playheadMs, durationMs)
                if (current.isTrackLocked(preferredTrackId)) {
                    error("Target audio track is locked.")
                }
                val startMs = resolveNonOverlappingStart(
                    intervals = current.audioTracks
                        .filter { it.trackId == preferredTrackId }
                        .map { it.startOffsetMs to it.timelineEndMs },
                    requestedStartMs = _uiState.value.playheadMs.coerceAtLeast(0L),
                    itemDurationMs = durationMs
                )
                val asset = existingAsset ?: MediaAsset(
                    assetId = UUID.randomUUID().toString(),
                    sourceUriString = uriStr,
                    cachePath = cached.absolutePath,
                    displayName = name,
                    mediaType = MediaAssetType.AUDIO,
                    durationMs = durationMs,
                    hasAudio = true,
                    isAvailable = true,
                    processingStatus = AssetStatus.READY
                )
                asset to EditorAudioTrack(
                    assetId = asset.assetId,
                    trackId = preferredTrackId,
                    sourceUriString = asset.sourceUriString,
                    cachePath = asset.cachePath,
                    displayName = asset.displayName,
                    durationMs = durationMs,
                    trimStartMs = 0L,
                    trimEndMs = durationMs,
                    startOffsetMs = startMs
                )
            }.onSuccess { (asset, track) ->
                val latestProject = _uiState.value.project ?: current
                val (withAsset, resolvedAsset) = latestProject.registerOrReuseAsset(asset)
                val linkedTrack = if (track.assetId == resolvedAsset.assetId) track else track.copy(assetId = resolvedAsset.assetId)
                commitProject(
                    withAsset.copy(audioTracks = withAsset.audioTracks + linkedTrack).ensureTracksAndClamp(),
                    activeClipId = null,
                    activeAudioClipId = linkedTrack.id,
                    activeTextId = null,
                    selectedTimelineKeys = setOf(timelineItemKey(EditorTrackType.AUDIO, linkedTrack.id))
                )
                _uiState.update {
                    it.copy(
                        activeTool = if (it.isToolSheetExpanded) EditorToolTab.AUDIO else null,
                        activeSheet = if (it.isToolSheetExpanded) EditorSheetType.AUDIO else null
                    )
                }
                loadAudioWaveform(linkedTrack.id, linkedTrack.effectivePlaybackPath, linkedTrack.durationMs)
                emit(EditorEvent.ShowMessage("Added audio: ${linkedTrack.displayName}"))
            }.onFailure { err ->
                emit(EditorEvent.ShowMessage(err.message ?: "Unable to import audio track."))
            }
            _uiState.update { it.copy(isLoadingMedia = false) }
        }
    }

    fun openDraft(draftId: String) {
        if (_uiState.value.isAiBusy) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingMedia = true) }
            val loaded = EditorStorage.loadDraft(getApplication(), draftId)
            if (loaded == null) {
                _uiState.update { it.copy(isLoadingMedia = false) }
                emit(EditorEvent.ShowMessage("Could not open saved draft."))
                return@launch
            }
            val validClips = loaded.clips.filter { File(it.cachePath).exists() }
            val validAudios = loaded.audioTracks.filter { File(it.cachePath).exists() }
            if (validClips.isEmpty() && validAudios.isEmpty() && loaded.textOverlays.isEmpty() && loaded.clips.isNotEmpty()) {
                _uiState.update { it.copy(isLoadingMedia = false) }
                emit(EditorEvent.ShowMessage("Cached clips for this draft were cleared by Android."))
                return@launch
            }
            val skippedClips = loaded.clips.size - validClips.size
            val skippedAudios = loaded.audioTracks.size - validAudios.size
            val sanitized = loaded.copy(
                clips = validClips,
                audioTracks = validAudios
            ).ensureTracksAndClamp()
            undoStack.clear()
            redoStack.clear()
            continuousEditBaseline = null
            lastSavedProject = sanitized
            _uiState.update {
                it.copy(
                    project = sanitized,
                    pendingNewProjectConfig = null,
                    activeClipId = null,
                    activeAudioClipId = null,
                    activeTextId = null,
                    selectedTimelineKeys = emptySet(),
                    activeTool = null,
                    activeSheet = null,
                    playheadMs = 0L,
                    isPlaying = false,
                    isLoadingMedia = false,
                    hasUnsavedChanges = false,
                    canUndo = false,
                    canRedo = false,
                    isToolSheetExpanded = false,
                    exportState = EditorExportState.Idle
                )
            }
            sanitized.clips.forEach { loadClipVisuals(it) }
            sanitized.audioTracks.forEach { loadAudioWaveform(it.id, it.effectivePlaybackPath, it.durationMs) }
            scheduleLazyPreviewProxyGeneration()
            if (skippedClips > 0 || skippedAudios > 0) {
                emit(EditorEvent.ShowMessage("Opened draft ($skippedClips clip(s) and $skippedAudios audio track(s) missing from cache)."))
            }
        }
    }

    fun saveDraft(showToast: Boolean = true) {
        flushContinuousEditIfNeeded()
        val project = _uiState.value.project ?: return
        viewModelScope.launch {
            runCatching {
                EditorStorage.saveDraft(getApplication(), project)
            }.onSuccess {
                lastSavedProject = project
                _uiState.update { it.copy(hasUnsavedChanges = false) }
                refreshDrafts()
                if (showToast) {
                    emit(EditorEvent.ShowMessage("Draft saved locally"))
                }
            }.onFailure { err ->
                emit(EditorEvent.ShowMessage("Failed to save draft: ${err.message ?: "storage error"}"))
            }
        }
    }

    fun deleteDraft(draftId: String) {
        if (_uiState.value.isAiBusy) return
        viewModelScope.launch {
            val active = _uiState.value.project
            EditorStorage.deleteDraft(getApplication(), draftId, activeProject = active)
            _draftThumbnails.update { it - draftId }
            refreshDrafts()
            emit(EditorEvent.ShowMessage("Draft deleted"))
        }
    }

    fun saveAndCloseProject() {
        if (_uiState.value.isAiBusy) return
        flushContinuousEditIfNeeded()
        val project = _uiState.value.project
        if (project != null && (project.clips.isNotEmpty() || project.audioTracks.isNotEmpty() || project.textOverlays.isNotEmpty())) {
            viewModelScope.launch {
                EditorStorage.saveDraft(getApplication(), project)
                refreshDrafts()
            }
        }
        resetWorkspaceState()
    }

    fun discardAndCloseProject() {
        if (_uiState.value.isAiBusy) return
        continuousEditBaseline = null
        resetWorkspaceState()
        viewModelScope.launch {
            EditorStorage.cleanupOrphanEditorCache(getApplication(), activeProject = null)
        }
    }

    fun closeProject() {
        saveAndCloseProject()
    }

    private fun resetWorkspaceState() {
        undoStack.clear()
        redoStack.clear()
        continuousEditBaseline = null
        lastSavedProject = null
        _filmstrips.value = emptyMap()
        _waveforms.value = emptyMap()
        _uiState.update {
            it.copy(
                project = null,
                activeClipId = null,
                activeAudioClipId = null,
                activeTextId = null,
                selectedTimelineKeys = emptySet(),
                isMultiSelectMode = false,
                activeTool = null,
                activeSheet = null,
                playheadMs = 0L,
                isPlaying = false,
                hasUnsavedChanges = false,
                canUndo = false,
                canRedo = false,
                isToolSheetExpanded = false,
                showExportSheet = false,
                exportState = EditorExportState.Idle,
                aiCopilotHistory = emptyList(),
                aiPendingPlanPreview = null
            )
        }
    }

    fun undo() {
        if (_uiState.value.isAiBusy) return
        flushContinuousEditIfNeeded()
        val current = _uiState.value.project ?: return
        val currentHistory = _uiState.value.aiCopilotHistory
        val prevEntry = undoStack.removeLastOrNull() ?: return
        val prev = prevEntry.project
        redoStack.addLast(UndoSnapshot(current, currentHistory))
        _uiState.update {
            val activeClip = if (it.activeClipId != null) prev.clips.firstOrNull { c -> c.id == it.activeClipId } else null
            val activeAudio = if (it.activeAudioClipId != null) prev.audioTracks.firstOrNull { a -> a.id == it.activeAudioClipId }?.id else null
            val activeText = if (it.activeTextId != null) prev.textOverlays.firstOrNull { t -> t.id == it.activeTextId }?.id else null
            val hasVisualOrText = activeClip != null || activeText != null
            val hasAny = hasVisualOrText || activeAudio != null
            val safeTool = if (!it.isToolSheetExpanded || it.activeTool == null) {
                null
            } else {
                when (it.activeTool) {
                    EditorToolTab.EDIT -> if (hasAny) EditorToolTab.EDIT else null
                    EditorToolTab.TRANSFORM -> if (hasVisualOrText) EditorToolTab.TRANSFORM else null
                    EditorToolTab.STYLE -> if (hasVisualOrText) EditorToolTab.STYLE else null
                    EditorToolTab.TEXT -> EditorToolTab.TEXT
                    EditorToolTab.AUDIO -> EditorToolTab.AUDIO
                }
            }
            val safeSheet = if (!it.isToolSheetExpanded || it.activeSheet == null) {
                null
            } else {
                when (it.activeSheet) {
                    EditorSheetType.SPEED -> if (activeClip != null && !activeClip.isImage) it.activeSheet else null
                    EditorSheetType.DURATION -> if (activeClip != null && activeClip.isImage) it.activeSheet else null
                    EditorSheetType.COLOR,
                    EditorSheetType.TRANSFORM -> if (activeClip != null) it.activeSheet else null
                    EditorSheetType.AUDIO,
                    EditorSheetType.FADES -> if (activeClip != null || activeAudio != null) it.activeSheet else null
                    EditorSheetType.TRIM -> if ((activeClip != null && !activeClip.isImage) || activeAudio != null) it.activeSheet else null
                    EditorSheetType.TEXT_STYLE,
                    EditorSheetType.TEXT_TRANSFORM,
                    EditorSheetType.TEXT_TIMING -> if (activeText != null) it.activeSheet else null
                }
            }
            val keepExpanded = it.isToolSheetExpanded && (safeTool != null || safeSheet != null)
            val validKeys = pruneSelectedKeys(prev, it.selectedTimelineKeys)
            it.copy(
                project = prev,
                aiCopilotHistory = prevEntry.copilotHistory,
                activeClipId = if (validKeys.size >= 2) null else activeClip?.id,
                activeAudioClipId = if (validKeys.size >= 2) null else activeAudio,
                activeTextId = if (validKeys.size >= 2) null else activeText,
                selectedTimelineKeys = validKeys,
                activeTool = if (keepExpanded && validKeys.size < 2) safeTool else null,
                activeSheet = if (keepExpanded && validKeys.size < 2) safeSheet else null,
                isToolSheetExpanded = keepExpanded && validKeys.size < 2,
                playheadMs = it.playheadMs.coerceIn(0L, prev.totalDurationMs),
                hasUnsavedChanges = prev != lastSavedProject,
                canUndo = undoStack.isNotEmpty(),
                canRedo = redoStack.isNotEmpty()
            )
        }
    }

    fun redo() {
        if (_uiState.value.isAiBusy) return
        flushContinuousEditIfNeeded()
        val current = _uiState.value.project ?: return
        val currentHistory = _uiState.value.aiCopilotHistory
        val nextEntry = redoStack.removeLastOrNull() ?: return
        val next = nextEntry.project
        undoStack.addLast(UndoSnapshot(current, currentHistory))
        _uiState.update {
            val activeClip = if (it.activeClipId != null) next.clips.firstOrNull { c -> c.id == it.activeClipId } else null
            val activeAudio = if (it.activeAudioClipId != null) next.audioTracks.firstOrNull { a -> a.id == it.activeAudioClipId }?.id else null
            val activeText = if (it.activeTextId != null) next.textOverlays.firstOrNull { t -> t.id == it.activeTextId }?.id else null
            val hasVisualOrText = activeClip != null || activeText != null
            val hasAny = hasVisualOrText || activeAudio != null
            val safeTool = if (!it.isToolSheetExpanded || it.activeTool == null) {
                null
            } else {
                when (it.activeTool) {
                    EditorToolTab.EDIT -> if (hasAny) EditorToolTab.EDIT else null
                    EditorToolTab.TRANSFORM -> if (hasVisualOrText) EditorToolTab.TRANSFORM else null
                    EditorToolTab.STYLE -> if (hasVisualOrText) EditorToolTab.STYLE else null
                    EditorToolTab.TEXT -> EditorToolTab.TEXT
                    EditorToolTab.AUDIO -> EditorToolTab.AUDIO
                }
            }
            val safeSheet = if (!it.isToolSheetExpanded || it.activeSheet == null) {
                null
            } else {
                when (it.activeSheet) {
                    EditorSheetType.SPEED -> if (activeClip != null && !activeClip.isImage) it.activeSheet else null
                    EditorSheetType.DURATION -> if (activeClip != null && activeClip.isImage) it.activeSheet else null
                    EditorSheetType.COLOR,
                    EditorSheetType.TRANSFORM -> if (activeClip != null) it.activeSheet else null
                    EditorSheetType.AUDIO,
                    EditorSheetType.FADES -> if (activeClip != null || activeAudio != null) it.activeSheet else null
                    EditorSheetType.TRIM -> if ((activeClip != null && !activeClip.isImage) || activeAudio != null) it.activeSheet else null
                    EditorSheetType.TEXT_STYLE,
                    EditorSheetType.TEXT_TRANSFORM,
                    EditorSheetType.TEXT_TIMING -> if (activeText != null) it.activeSheet else null
                }
            }
            val keepExpanded = it.isToolSheetExpanded && (safeTool != null || safeSheet != null)
            val validKeys = pruneSelectedKeys(next, it.selectedTimelineKeys)
            it.copy(
                project = next,
                aiCopilotHistory = nextEntry.copilotHistory,
                activeClipId = if (validKeys.size >= 2) null else activeClip?.id,
                activeAudioClipId = if (validKeys.size >= 2) null else activeAudio,
                activeTextId = if (validKeys.size >= 2) null else activeText,
                selectedTimelineKeys = validKeys,
                activeTool = if (keepExpanded && validKeys.size < 2) safeTool else null,
                activeSheet = if (keepExpanded && validKeys.size < 2) safeSheet else null,
                isToolSheetExpanded = keepExpanded && validKeys.size < 2,
                playheadMs = it.playheadMs.coerceIn(0L, next.totalDurationMs),
                hasUnsavedChanges = next != lastSavedProject,
                canUndo = undoStack.isNotEmpty(),
                canRedo = redoStack.isNotEmpty()
            )
        }
    }

    fun commitContinuousEdit() {
        flushContinuousEditIfNeeded()
    }

    private fun captureContinuousBaselineIfNeeded(project: EditorProject) {
        if (continuousEditBaseline == null) {
            continuousEditBaseline = UndoSnapshot(project, _uiState.value.aiCopilotHistory)
        }
    }

    private fun flushContinuousEditIfNeeded() {
        val baseline = continuousEditBaseline ?: return
        continuousEditBaseline = null
        val current = _uiState.value.project ?: return
        if (baseline.project != current) {
            pushUndoSnapshot(baseline.project, baseline.copilotHistory)
            val bumped = current.copy(revision = current.revision + 1L)
            _uiState.update {
                it.copy(
                    project = bumped,
                    hasUnsavedChanges = bumped != lastSavedProject,
                    canUndo = undoStack.isNotEmpty(),
                    canRedo = redoStack.isNotEmpty()
                )
            }
        }
    }

    fun selectClip(clipId: String) {
        val project = _uiState.value.project ?: return
        val targetClip = project.clips.firstOrNull { it.id == clipId } ?: return
        val range = targetClip.timelineStartMs to targetClip.timelineEndMs
        _uiState.update {
            val nextTool = if (!it.isToolSheetExpanded) {
                null
            } else if (it.activeTool == EditorToolTab.TEXT || it.activeTool == EditorToolTab.AUDIO) {
                EditorToolTab.EDIT
            } else {
                it.activeTool
            }
            val nextSheet = if (!it.isToolSheetExpanded) {
                null
            } else when (it.activeSheet) {
                EditorSheetType.COLOR,
                EditorSheetType.TRANSFORM,
                EditorSheetType.FADES,
                EditorSheetType.AUDIO -> it.activeSheet
                EditorSheetType.SPEED,
                EditorSheetType.TRIM -> if (!targetClip.isImage) it.activeSheet else EditorSheetType.DURATION
                EditorSheetType.DURATION -> if (targetClip.isImage) it.activeSheet else EditorSheetType.TRIM
                else -> null
            }
            val keepExpanded = it.isToolSheetExpanded && if (it.activeSheet != null) nextSheet != null else (nextSheet != null || nextTool != null)
            val nextPlayhead = if (it.playheadMs in range.first..range.second) {
                it.playheadMs
            } else {
                range.first
            }
            it.copy(
                activeClipId = clipId,
                activeAudioClipId = null,
                activeTextId = null,
                selectedTimelineKeys = setOf(timelineItemKey(EditorTrackType.VIDEO, clipId)),
                activeTool = if (keepExpanded) nextTool else null,
                activeSheet = if (keepExpanded) nextSheet else null,
                isToolSheetExpanded = keepExpanded,
                playheadMs = nextPlayhead
            )
        }
    }

    fun selectAudioClip(audioClipId: String?) {
        _uiState.update {
            val track = if (audioClipId != null) {
                it.project?.audioTracks?.firstOrNull { a -> a.id == audioClipId }
            } else null
            val nextTool = if (!it.isToolSheetExpanded) {
                null
            } else if (audioClipId != null) {
                when (it.activeTool) {
                    EditorToolTab.EDIT, EditorToolTab.AUDIO -> it.activeTool
                    else -> EditorToolTab.AUDIO
                }
            } else {
                if (it.activeTool == EditorToolTab.AUDIO) EditorToolTab.AUDIO else null
            }
            val nextSheet = if (!it.isToolSheetExpanded || audioClipId == null) {
                null
            } else when (it.activeSheet) {
                EditorSheetType.AUDIO,
                EditorSheetType.FADES,
                EditorSheetType.SPEED,
                EditorSheetType.TRIM -> it.activeSheet
                else -> null
            }
            val keepExpanded = it.isToolSheetExpanded && if (it.activeSheet != null) nextSheet != null else (nextSheet != null || nextTool != null)
            val resolvedClipId = if (audioClipId != null) null else it.activeClipId
            val nextKeys = when {
                audioClipId != null -> setOf(timelineItemKey(EditorTrackType.AUDIO, audioClipId))
                resolvedClipId != null -> setOf(timelineItemKey(EditorTrackType.VIDEO, resolvedClipId))
                else -> emptySet()
            }
            it.copy(
                activeClipId = resolvedClipId,
                activeAudioClipId = audioClipId,
                activeTextId = null,
                selectedTimelineKeys = nextKeys,
                activeTool = if (keepExpanded) nextTool else null,
                activeSheet = if (keepExpanded) nextSheet else null,
                isToolSheetExpanded = keepExpanded,
                playheadMs = if (track != null && it.playheadMs !in track.startOffsetMs..track.timelineEndMs) {
                    track.startOffsetMs
                } else {
                    it.playheadMs
                }
            )
        }
    }

    fun selectTextOverlay(textId: String?) {
        _uiState.update {
            val ov = if (textId != null) {
                it.project?.textOverlays?.firstOrNull { t -> t.id == textId }
            } else null
            val nextTool = if (!it.isToolSheetExpanded) {
                null
            } else if (textId != null) {
                when (it.activeTool) {
                    EditorToolTab.EDIT, EditorToolTab.TRANSFORM, EditorToolTab.STYLE, EditorToolTab.TEXT -> it.activeTool
                    else -> EditorToolTab.TEXT
                }
            } else {
                if (it.activeTool == EditorToolTab.TEXT) EditorToolTab.TEXT else null
            }
            val nextSheet = if (!it.isToolSheetExpanded || textId == null) {
                null
            } else when (it.activeSheet) {
                EditorSheetType.TEXT_STYLE,
                EditorSheetType.TEXT_TRANSFORM,
                EditorSheetType.TEXT_TIMING -> it.activeSheet
                else -> null
            }
            val keepExpanded = it.isToolSheetExpanded && if (it.activeSheet != null) nextSheet != null else (nextSheet != null || nextTool != null)
            val resolvedClipId = if (textId != null) null else it.activeClipId
            val nextKeys = when {
                textId != null -> setOf(timelineItemKey(EditorTrackType.TEXT, textId))
                resolvedClipId != null -> setOf(timelineItemKey(EditorTrackType.VIDEO, resolvedClipId))
                else -> emptySet()
            }
            it.copy(
                activeClipId = resolvedClipId,
                activeTextId = textId,
                activeAudioClipId = null,
                selectedTimelineKeys = nextKeys,
                activeTool = if (keepExpanded) nextTool else null,
                activeSheet = if (keepExpanded) nextSheet else null,
                isToolSheetExpanded = keepExpanded,
                playheadMs = if (ov != null && it.playheadMs !in ov.startMs..ov.endMs) {
                    ov.startMs
                } else {
                    it.playheadMs
                }
            )
        }
    }

    /**
     * Handles tapping a timeline item:
     * - Normal tap (`allowMultiSelect = false`) selects only that item (unless already in multi-select mode).
     * - When `allowMultiSelect = true` (e.g. a clip's contextual menu is open) OR 2+ items are already selected,
     *   tapping adds/toggles the item in the multi-selection set.
     */
    fun toggleMultiSelectMode() {
        setMultiSelectMode(!_uiState.value.isMultiSelectMode)
    }

    fun setMultiSelectMode(enabled: Boolean) {
        _uiState.update { state ->
            if (enabled) {
                val seededKeys = state.selectedTimelineKeys.ifEmpty {
                    buildSet {
                        state.activeClipId?.let { add(timelineItemKey(EditorTrackType.VIDEO, it)) }
                        state.activeAudioClipId?.let { add(timelineItemKey(EditorTrackType.AUDIO, it)) }
                        state.activeTextId?.let { add(timelineItemKey(EditorTrackType.TEXT, it)) }
                    }
                }
                state.copy(
                    isMultiSelectMode = true,
                    selectedTimelineKeys = seededKeys,
                    activeTool = null,
                    activeSheet = null,
                    isToolSheetExpanded = false
                )
            } else {
                state.copy(isMultiSelectMode = false)
            }
        }
    }

    fun tapTimelineItem(type: EditorTrackType, id: String, allowMultiSelect: Boolean = false) {
        val project = _uiState.value.project ?: return
        val exists = when (type) {
            EditorTrackType.VIDEO -> project.clips.any { it.id == id }
            EditorTrackType.AUDIO -> project.audioTracks.any { it.id == id }
            EditorTrackType.TEXT -> project.textOverlays.any { it.id == id }
        }
        if (!exists) return

        val state = _uiState.value
        val inMultiSelect = allowMultiSelect || state.isMultiSelectMode || state.selectedTimelineKeys.size >= 2
        if (!inMultiSelect) {
            when (type) {
                EditorTrackType.VIDEO -> selectClip(id)
                EditorTrackType.AUDIO -> selectAudioClip(id)
                EditorTrackType.TEXT -> selectTextOverlay(id)
            }
            return
        }

        val baseKeys = state.selectedTimelineKeys.ifEmpty {
            buildSet {
                state.activeClipId?.let { add(timelineItemKey(EditorTrackType.VIDEO, it)) }
                state.activeAudioClipId?.let { add(timelineItemKey(EditorTrackType.AUDIO, it)) }
                state.activeTextId?.let { add(timelineItemKey(EditorTrackType.TEXT, it)) }
            }
        }
        val tappedKey = timelineItemKey(type, id)
        val nextKeys = if (tappedKey in baseKeys) baseKeys - tappedKey else baseKeys + tappedKey

        when (nextKeys.size) {
            0 -> {
                if (state.isMultiSelectMode) {
                    _uiState.update {
                        it.copy(
                            activeClipId = null,
                            activeAudioClipId = null,
                            activeTextId = null,
                            selectedTimelineKeys = emptySet(),
                            activeTool = null,
                            activeSheet = null,
                            isToolSheetExpanded = false
                        )
                    }
                } else {
                    clearSelection()
                }
            }
            1 -> {
                val remainingKey = nextKeys.first()
                when {
                    remainingKey.startsWith("video:") -> selectClip(remainingKey.removePrefix("video:"))
                    remainingKey.startsWith("audio:") -> selectAudioClip(remainingKey.removePrefix("audio:"))
                    remainingKey.startsWith("text:") -> selectTextOverlay(remainingKey.removePrefix("text:"))
                }
                if (state.isMultiSelectMode || allowMultiSelect) {
                    _uiState.update {
                        it.copy(
                            isMultiSelectMode = true,
                            activeTool = null,
                            activeSheet = null,
                            isToolSheetExpanded = false
                        )
                    }
                }
            }
            else -> {
                flushContinuousEditIfNeeded()
                _uiState.update {
                    it.copy(
                        isMultiSelectMode = state.isMultiSelectMode || allowMultiSelect,
                        activeClipId = null,
                        activeAudioClipId = null,
                        activeTextId = null,
                        selectedTimelineKeys = nextKeys,
                        activeTool = null,
                        activeSheet = null,
                        isToolSheetExpanded = false
                    )
                }
            }
        }
    }

    /**
     * Ensures a long-pressed clip is selected for its contextual menu WITHOUT toggling off
     * an existing multi-selection that already includes it.
     */
    fun ensureItemSelectedForMenu(type: EditorTrackType, id: String) {
        val state = _uiState.value
        val key = timelineItemKey(type, id)
        if (key in state.selectedTimelineKeys || state.isItemSelected(type, id)) {
            return
        }
        when (type) {
            EditorTrackType.VIDEO -> selectClip(id)
            EditorTrackType.AUDIO -> selectAudioClip(id)
            EditorTrackType.TEXT -> selectTextOverlay(id)
        }
    }

    fun deleteSelectedTimelineItems() {
        val state = _uiState.value
        if (state.selectedTimelineKeys.isEmpty()) return
        deleteTimelineItemsByKeys(state.selectedTimelineKeys)
    }

    private fun deleteTimelineItemsByKeys(keys: Set<String>) {
        flushContinuousEditIfNeeded()
        val project = _uiState.value.project ?: return
        val videoIdsToDelete = project.clips
            .filter { timelineItemKey(EditorTrackType.VIDEO, it.id) in keys && !project.isTrackLocked(it.trackId) }
            .map { it.id }
            .toMutableSet()
        val audioIdsToDelete = project.audioTracks
            .filter { timelineItemKey(EditorTrackType.AUDIO, it.id) in keys && !project.isTrackLocked(it.trackId) }
            .map { it.id }
            .toMutableSet()
        val textIdsToDelete = project.textOverlays
            .filter { timelineItemKey(EditorTrackType.TEXT, it.id) in keys && !project.isTrackLocked(it.trackId) }
            .map { it.id }
            .toSet()

        if (videoIdsToDelete.isEmpty() && audioIdsToDelete.isEmpty() && textIdsToDelete.isEmpty()) {
            notifyTrackLocked()
            return
        }

        val deletedLinkGroups = project.clips
            .filter { it.id in videoIdsToDelete }
            .mapNotNull { it.linkGroupId }
            .toSet()

        val remainingClips = project.clips.filterNot { it.id in videoIdsToDelete }
        val remainingAudios = project.audioTracks.filterNot { aud ->
            aud.id in audioIdsToDelete ||
                (aud.linkGroupId != null && aud.linkGroupId in deletedLinkGroups && !project.isTrackLocked(aud.trackId))
        }.map { aud ->
            if (aud.linkGroupId != null && aud.linkGroupId in deletedLinkGroups) {
                aud.copy(linkGroupId = null)
            } else aud
        }
        val remainingTexts = project.textOverlays.filterNot { it.id in textIdsToDelete }

        val deletedCount = videoIdsToDelete.size + audioIdsToDelete.size + textIdsToDelete.size
        commitProject(
            project.copy(
                clips = remainingClips,
                audioTracks = remainingAudios,
                textOverlays = remainingTexts
            ).ensureTracksAndClamp(),
            activeClipId = null,
            activeAudioClipId = null,
            activeTextId = null,
            selectedTimelineKeys = emptySet()
        )
        _uiState.update {
            it.copy(
                isMultiSelectMode = false,
                activeTool = null,
                activeSheet = null,
                isToolSheetExpanded = false
            )
        }
        emit(EditorEvent.ShowMessage("Deleted $deletedCount item(s)"))
    }

    fun clearSelection() {
        flushContinuousEditIfNeeded()
        _uiState.update { state ->
            state.copy(
                activeClipId = null,
                activeAudioClipId = null,
                activeTextId = null,
                selectedTimelineKeys = emptySet(),
                isMultiSelectMode = false,
                activeTool = null,
                activeSheet = null,
                isToolSheetExpanded = false
            )
        }
    }

    fun clearSubSelection() {
        _uiState.update { state ->
            val keepTool = if (state.isToolSheetExpanded && state.activeClip != null &&
                state.activeTool != EditorToolTab.AUDIO && state.activeTool != EditorToolTab.TEXT
            ) {
                state.activeTool
            } else {
                null
            }
            val keepSheet = if (state.isToolSheetExpanded && state.activeClip != null &&
                state.activeSheet != EditorSheetType.TEXT_STYLE &&
                state.activeSheet != EditorSheetType.TEXT_TRANSFORM &&
                state.activeSheet != EditorSheetType.TEXT_TIMING
            ) {
                state.activeSheet
            } else {
                null
            }
            val keepExpanded = state.isToolSheetExpanded && (keepTool != null || keepSheet != null)
            val clipKey = state.activeClipId?.let { setOf(timelineItemKey(EditorTrackType.VIDEO, it)) } ?: emptySet()
            state.copy(
                activeAudioClipId = null,
                activeTextId = null,
                selectedTimelineKeys = clipKey,
                activeTool = if (keepExpanded) keepTool else null,
                activeSheet = if (keepExpanded) keepSheet else null,
                isToolSheetExpanded = keepExpanded
            )
        }
    }

    fun notifyTrackLocked() {
        emit(EditorEvent.ShowMessage("Track is locked — unlock it from the track header"))
    }

    fun openSheet(sheet: EditorSheetType) {
        val current = _uiState.value
        if (!current.isSheetEligible(sheet)) {
            emit(EditorEvent.ShowMessage("Select a matching clip on the timeline first"))
            return
        }
        val project = current.project
        val locked = when {
            current.activeClip != null -> project?.isTrackLocked(current.activeClip!!.trackId) == true
            current.activeAudioClip != null -> project?.isTrackLocked(current.activeAudioClip!!.trackId) == true
            current.activeText != null -> project?.isTrackLocked(current.activeText!!.trackId) == true
            else -> false
        }
        if (locked) {
            notifyTrackLocked()
            return
        }
        if (current.isToolSheetExpanded && current.activeSheet == sheet) {
            closeSheet()
            return
        }
        val mappedTool = when (sheet) {
            EditorSheetType.SPEED, EditorSheetType.DURATION, EditorSheetType.TRIM, EditorSheetType.FADES -> EditorToolTab.EDIT
            EditorSheetType.COLOR -> EditorToolTab.STYLE
            EditorSheetType.TRANSFORM -> EditorToolTab.TRANSFORM
            EditorSheetType.AUDIO -> EditorToolTab.AUDIO
            EditorSheetType.TEXT_STYLE, EditorSheetType.TEXT_TRANSFORM, EditorSheetType.TEXT_TIMING -> EditorToolTab.TEXT
        }
        _uiState.update { state ->
            state.copy(
                activeTool = mappedTool,
                activeSheet = sheet,
                isToolSheetExpanded = true
            )
        }
    }

    fun closeSheet() {
        flushContinuousEditIfNeeded()
        _uiState.update { it.copy(activeSheet = null, activeTool = null, isToolSheetExpanded = false) }
    }

    fun setActiveTool(tool: EditorToolTab) {
        val current = _uiState.value
        if (!current.isToolEligible(tool)) {
            val msg = when (tool) {
                EditorToolTab.EDIT -> "Select a clip on the timeline first"
                EditorToolTab.TRANSFORM -> "Select a video, photo, or text layer first"
                EditorToolTab.STYLE -> "Select a video, photo, or text layer first"
                else -> "Select a clip first"
            }
            emit(EditorEvent.ShowMessage(msg))
            return
        }
        if (current.isToolSheetExpanded && current.activeTool == tool) {
            closeSheet()
            return
        }
        val mappedSheet = when (tool) {
            EditorToolTab.EDIT -> when {
                current.activeClip != null && !current.activeClip!!.isImage -> EditorSheetType.TRIM
                current.activeClip != null && current.activeClip!!.isImage -> EditorSheetType.DURATION
                current.activeAudioClip != null -> EditorSheetType.TRIM
                current.activeText != null -> EditorSheetType.TEXT_TIMING
                else -> null
            }
            EditorToolTab.TRANSFORM -> when {
                current.activeText != null -> EditorSheetType.TEXT_TRANSFORM
                current.activeClip != null -> EditorSheetType.TRANSFORM
                else -> null
            }
            EditorToolTab.STYLE -> when {
                current.activeText != null -> EditorSheetType.TEXT_STYLE
                current.activeClip != null -> EditorSheetType.COLOR
                else -> null
            }
            EditorToolTab.TEXT -> if (current.activeText != null) EditorSheetType.TEXT_STYLE else null
            EditorToolTab.AUDIO -> if (current.activeAudioClip != null || current.activeClip != null) EditorSheetType.AUDIO else null
        }
        _uiState.update { state ->
            state.copy(
                activeTool = tool,
                activeSheet = mappedSheet,
                isToolSheetExpanded = true
            )
        }
    }

    fun setToolSheetExpanded(expanded: Boolean) {
        if (!expanded) {
            closeSheet()
            return
        }
        _uiState.update { state ->
            val validSheet = state.activeSheet?.takeIf { state.isSheetEligible(it) }
            val validTool = state.activeTool?.takeIf { state.isToolEligible(it) }
            val keep = validSheet != null || validTool != null
            state.copy(
                isToolSheetExpanded = keep,
                activeSheet = if (keep) validSheet else null,
                activeTool = if (keep) validTool else null
            )
        }
    }

    fun toggleSnapEnabled() {
        _uiState.update { it.copy(snapEnabled = !it.snapEnabled) }
    }

    fun setPlayheadMs(ms: Long) {
        val maxMs = _uiState.value.project?.totalDurationMs ?: 0L
        _uiState.update { it.copy(playheadMs = ms.coerceIn(0L, maxMs)) }
    }

    fun stepPlayhead(deltaMs: Long) {
        setPlayheadMs(_uiState.value.playheadMs + deltaMs)
    }

    fun setPlaying(playing: Boolean) {
        if (playing && _uiState.value.isAiBusy) return
        _uiState.update { it.copy(isPlaying = playing) }
        if (playing) cancelLazyPreviewProxyGeneration() else scheduleLazyPreviewProxyGeneration()
    }

    fun togglePlaying() {
        val state = _uiState.value
        if (state.isAiBusy) return
        val maxMs = state.project?.totalDurationMs ?: 0L
        if (maxMs <= 0L) return
        val resetPos = if (!state.isPlaying && state.playheadMs >= maxMs - 150L) 0L else state.playheadMs
        val nextPlaying = !state.isPlaying
        _uiState.update { it.copy(isPlaying = nextPlaying, playheadMs = resetPos) }
        if (nextPlaying) cancelLazyPreviewProxyGeneration() else scheduleLazyPreviewProxyGeneration()
    }

    fun togglePreviewMuted() {
        _uiState.update { it.copy(isPreviewMuted = !it.isPreviewMuted) }
    }

    fun setTimelineZoom(pxPerSec: Float) {
        _uiState.update { it.copy(timelineZoomPxPerSec = pxPerSec.coerceIn(0.25f, 2400f)) }
    }

    fun renameProject(newTitle: String) {
        val clean = newTitle.trim().take(40).ifBlank { return }
        val current = _uiState.value.project ?: return
        commitProject(current.copy(title = clean))
    }

    fun setAspectRatio(preset: AspectRatioPreset) {
        val current = _uiState.value.project ?: return
        commitProject(current.copy(aspectRatio = preset))
    }

    fun trimActiveClip(newStartMs: Long, newEndMs: Long, recordUndo: Boolean = false) {
        val clip = _uiState.value.activeClip ?: return
        trimClipById(clip.id, newStartMs, newEndMs, recordUndo)
    }

    fun trimClipByDelta(clipId: String, isLeft: Boolean, deltaSourceMs: Long) {
        val project = _uiState.value.project ?: return
        val clip = project.clips.firstOrNull { it.id == clipId } ?: return
        if (project.isTrackLocked(clip.trackId)) return

        if (clip.isImage) {
            val otherClipsOnTrack = project.clips.filter { it.trackId == clip.trackId && it.id != clip.id }
            if (isLeft) {
                val anchorEnd = clip.timelineEndMs
                val prevEnd = otherClipsOnTrack
                    .filter { it.timelineEndMs <= clip.timelineStartMs }
                    .maxOfOrNull { it.timelineEndMs } ?: 0L
                val minStart = maxOf(prevEnd, anchorEnd - EditorClip.MAX_IMAGE_DURATION_MS)
                val maxStart = (anchorEnd - 250L).coerceAtLeast(minStart)
                val nextStart = (clip.timelineStartMs + deltaSourceMs).coerceIn(minStart, maxStart)
                val nextDur = (anchorEnd - nextStart).coerceIn(250L, EditorClip.MAX_IMAGE_DURATION_MS)
                updateClipById(clipId, false) {
                    it.copy(timelineStartMs = nextStart, trimStartMs = 0L, trimEndMs = nextDur)
                }
            } else {
                val nextStart = otherClipsOnTrack
                    .filter { it.timelineStartMs >= clip.timelineEndMs }
                    .minOfOrNull { it.timelineStartMs }
                val maxDur = if (nextStart != null) {
                    (nextStart - clip.timelineStartMs).coerceIn(250L, EditorClip.MAX_IMAGE_DURATION_MS)
                } else EditorClip.MAX_IMAGE_DURATION_MS
                val nextDur = (clip.effectiveDurationMs + deltaSourceMs).coerceIn(250L, maxDur)
                updateClipById(clipId, false) {
                    it.copy(trimStartMs = 0L, trimEndMs = nextDur)
                }
            }
            return
        }

        val targetStart = if (isLeft) {
            (clip.trimStartMs + deltaSourceMs).coerceIn(0L, clip.trimEndMs - 250L)
        } else clip.trimStartMs
        val targetEnd = if (isLeft) clip.trimEndMs else {
            (clip.trimEndMs + deltaSourceMs).coerceIn(clip.trimStartMs + 250L, clip.sourceDurationMs)
        }
        trimClipById(clipId, targetStart, targetEnd, recordUndo = false)
    }

    fun resetClipTrim(clipId: String) {
        val project = _uiState.value.project ?: return
        val clip = project.clips.firstOrNull { it.id == clipId } ?: return
        if (project.isTrackLocked(clip.trackId)) return
        if (clip.isImage) {
            setImageDuration(4_000L, recordUndo = true)
            return
        }
        val otherClipsOnTrack = project.clips.filter { it.trackId == clip.trackId && it.id != clip.id }
        val nextStart = otherClipsOnTrack
            .filter { it.timelineStartMs >= clip.timelineEndMs }
            .minOfOrNull { it.timelineStartMs }
        val fullDurEff = (clip.sourceDurationMs / clip.speed.coerceIn(0.25f, 4f)).toLong()
        val allowedEnd = if (nextStart != null && clip.timelineStartMs + fullDurEff > nextStart) {
            val allowedEff = (nextStart - clip.timelineStartMs).coerceAtLeast(250L)
            (allowedEff * clip.speed).toLong().coerceIn(250L, clip.sourceDurationMs)
        } else {
            clip.sourceDurationMs
        }
        val groupId = clip.linkGroupId
        val nextProject = project.copy(
            clips = project.clips.map { if (it.id == clipId) it.copy(trimStartMs = 0L, trimEndMs = allowedEnd) else it },
            audioTracks = if (groupId != null) {
                project.audioTracks.map { aud ->
                    if (aud.linkGroupId == groupId && !project.isTrackLocked(aud.trackId)) {
                        aud.copy(trimStartMs = 0L, trimEndMs = allowedEnd.coerceIn(250L, aud.durationMs))
                    } else aud
                }
            } else project.audioTracks
        )
        commitProject(nextProject, activeClipId = clipId)
    }

    fun trimClipById(clipId: String, newStartMs: Long, newEndMs: Long, recordUndo: Boolean) {
        val project = _uiState.value.project ?: return
        val clip = project.clips.firstOrNull { it.id == clipId } ?: return
        if (project.isTrackLocked(clip.trackId)) return

        val maxDur = if (clip.isImage) EditorClip.MAX_IMAGE_DURATION_MS else clip.sourceDurationMs.coerceAtLeast(250L)
        val clampedStart = newStartMs.coerceIn(0L, (maxDur - 250L).coerceAtLeast(0L))
        var clampedEnd = newEndMs.coerceIn(clampedStart + 250L, maxDur)

        val candidateTemp = clip.copy(trimStartMs = clampedStart, trimEndMs = clampedEnd)
        val newEff = candidateTemp.effectiveDurationMs

        val rightTrimming = abs(newEndMs - clip.trimEndMs) >= abs(newStartMs - clip.trimStartMs)
        val otherClipsOnTrack = project.clips.filter { it.trackId == clip.trackId && it.id != clip.id }

        val nextTimelineStart = if (rightTrimming) {
            val nextStart = otherClipsOnTrack
                .filter { it.timelineStartMs >= clip.timelineEndMs }
                .minOfOrNull { it.timelineStartMs }
            if (nextStart != null && clip.timelineStartMs + newEff > nextStart) {
                val allowedEff = (nextStart - clip.timelineStartMs).coerceAtLeast(250L)
                val allowedSourceSpan = if (clip.isImage) allowedEff else (allowedEff * clip.speed).toLong().coerceAtLeast(250L)
                clampedEnd = (clampedStart + allowedSourceSpan).coerceIn(clampedStart + 250L, maxDur)
            }
            clip.timelineStartMs
        } else {
            val anchorEnd = clip.timelineEndMs
            val prevEnd = otherClipsOnTrack
                .filter { it.timelineEndMs <= clip.timelineStartMs }
                .maxOfOrNull { it.timelineEndMs } ?: 0L
            (anchorEnd - newEff).coerceAtLeast(prevEnd)
        }

        val finalSourceStart = if (!rightTrimming) {
            val actualEff = (clip.timelineEndMs - nextTimelineStart).coerceAtLeast(250L)
            val actualSpan = if (clip.isImage) actualEff else (actualEff * clip.speed).toLong().coerceAtLeast(250L)
            (clampedEnd - actualSpan).coerceIn(0L, clampedEnd - 250L)
        } else {
            clampedStart
        }

        val finalTimelineStart = if (rightTrimming) clip.timelineStartMs else nextTimelineStart
        val groupId = clip.linkGroupId

        if (!recordUndo) captureContinuousBaselineIfNeeded(project)
        val updatedClips = project.clips.map {
            if (it.id == clipId) {
                it.copy(trimStartMs = finalSourceStart, trimEndMs = clampedEnd, timelineStartMs = finalTimelineStart)
            } else it
        }
        val updatedAudios = if (groupId != null) {
            project.audioTracks.map { aud ->
                if (aud.linkGroupId == groupId && !project.isTrackLocked(aud.trackId)) {
                    aud.copy(
                        trimStartMs = finalSourceStart.coerceIn(0L, (aud.durationMs - 250L).coerceAtLeast(0L)),
                        trimEndMs = clampedEnd.coerceIn(250L, aud.durationMs),
                        startOffsetMs = finalTimelineStart
                    )
                } else aud
            }
        } else project.audioTracks

        val nextProj = project.copy(
            clips = updatedClips,
            audioTracks = updatedAudios,
            updatedAtMs = System.currentTimeMillis()
        ).ensureTracksAndClamp()

        if (recordUndo) {
            commitProject(nextProj, activeClipId = clipId)
        } else {
            _uiState.update {
                it.copy(
                    project = nextProj,
                    playheadMs = it.playheadMs.coerceIn(0L, nextProj.totalDurationMs),
                    hasUnsavedChanges = nextProj != lastSavedProject
                )
            }
        }
    }

    /**
     * Moves a video/image clip freely in timeline space and/or onto another VIDEO track.
     * Moves any linked paired audio track in lockstep unless unlinked, and shifts any Option B
     * cross-track group members together while preserving each member's track & relative offsets.
     */
    fun moveClip(
        clipId: String,
        targetTrackId: String,
        requestedStartMs: Long,
        recordUndo: Boolean
    ) {
        if (_uiState.value.isAiBusy) return
        val project = _uiState.value.project ?: return
        val clip = project.clips.firstOrNull { it.id == clipId } ?: return
        if (project.isTrackLocked(clip.trackId) || project.isTrackLocked(targetTrackId)) return
        val targetTrack = project.videoTracks.firstOrNull { it.id == targetTrackId } ?: return

        val intervals = project.clips
            .filter { it.trackId == targetTrack.id && it.id != clip.id }
            .map { it.timelineStartMs to it.timelineEndMs }
        val resolvedStart = resolveNonOverlappingStart(
            intervals = intervals,
            requestedStartMs = requestedStartMs.coerceAtLeast(0L),
            itemDurationMs = clip.effectiveDurationMs
        )

        if (!recordUndo) captureContinuousBaselineIfNeeded(project)
        val linkId = clip.linkGroupId
        val updatedClips = project.clips.map {
            if (it.id == clipId) it.copy(trackId = targetTrack.id, timelineStartMs = resolvedStart) else it
        }
        val updatedAudios = if (linkId != null) {
            project.audioTracks.map { aud ->
                if (aud.linkGroupId == linkId && !project.isTrackLocked(aud.trackId)) {
                    val audIntervals = project.audioTracks
                        .filter { it.trackId == aud.trackId && it.id != aud.id }
                        .map { it.startOffsetMs to it.timelineEndMs }
                    val safeAudStart = resolveNonOverlappingStart(
                        intervals = audIntervals,
                        requestedStartMs = resolvedStart,
                        itemDurationMs = aud.trimmedDurationMs
                    )
                    aud.copy(startOffsetMs = safeAudStart)
                } else aud
            }
        } else project.audioTracks
        val lockedLinkedAudio = linkId != null && project.audioTracks.any {
            it.linkGroupId == linkId && project.isTrackLocked(it.trackId)
        }
        val nextProj = project.copy(
            clips = updatedClips,
            audioTracks = updatedAudios,
            updatedAtMs = System.currentTimeMillis()
        ).ensureTracksAndClamp()

        if (recordUndo) {
            val preserveMulti = _uiState.value.selectedTimelineKeys.size >= 2
            commitProject(
                nextProj,
                activeClipId = if (preserveMulti) null else clipId,
                selectedTimelineKeys = if (preserveMulti) _uiState.value.selectedTimelineKeys else null
            )
            if (lockedLinkedAudio) {
                emit(EditorEvent.ShowMessage("Linked audio track is locked — moved video only."))
            }
        } else {
            _uiState.update {
                it.copy(
                    project = nextProj,
                    playheadMs = it.playheadMs.coerceIn(0L, nextProj.totalDurationMs),
                    hasUnsavedChanges = nextProj != lastSavedProject
                )
            }
        }
    }

    /**
     * Atomically shifts all selected items across tracks by a clamped common deltaMs so relative sync
     * and non-overlapping constraints with unselected items on the same tracks are preserved.
     */
    fun moveSelectedTimelineItems(
        keys: Set<String> = _uiState.value.selectedTimelineKeys,
        deltaMs: Long,
        recordUndo: Boolean = false
    ) {
        if (_uiState.value.isAiBusy || keys.isEmpty()) return
        val project = _uiState.value.project ?: return

        val selectedClipIds = project.clips
            .filter { timelineItemKey(EditorTrackType.VIDEO, it.id) in keys && !project.isTrackLocked(it.trackId) }
            .map { it.id }
            .toMutableSet()
        val selectedAudioIds = project.audioTracks
            .filter { timelineItemKey(EditorTrackType.AUDIO, it.id) in keys && !project.isTrackLocked(it.trackId) }
            .map { it.id }
            .toMutableSet()
        val selectedTextIds = project.textOverlays
            .filter { timelineItemKey(EditorTrackType.TEXT, it.id) in keys && !project.isTrackLocked(it.trackId) }
            .map { it.id }
            .toSet()

        // Include unlocked linked peers so A/V link sync stays intact during multi-drag
        val linkedGroupIds = buildSet {
            project.clips.filter { it.id in selectedClipIds }.mapNotNull { it.linkGroupId }.forEach { add(it) }
            project.audioTracks.filter { it.id in selectedAudioIds }.mapNotNull { it.linkGroupId }.forEach { add(it) }
        }
        if (linkedGroupIds.isNotEmpty()) {
            project.clips.filter { it.linkGroupId in linkedGroupIds && !project.isTrackLocked(it.trackId) }
                .forEach { selectedClipIds += it.id }
            project.audioTracks.filter { it.linkGroupId in linkedGroupIds && !project.isTrackLocked(it.trackId) }
                .forEach { selectedAudioIds += it.id }
        }

        if (selectedClipIds.isEmpty() && selectedAudioIds.isEmpty() && selectedTextIds.isEmpty()) {
            if (recordUndo) notifyTrackLocked()
            return
        }

        val safeDelta = computeClampedMultiDelta(
            project = project,
            selectedClipIds = selectedClipIds,
            selectedAudioIds = selectedAudioIds,
            selectedTextIds = selectedTextIds,
            deltaMs = deltaMs
        )

        if (safeDelta == 0L && !recordUndo) return

        if (!recordUndo) captureContinuousBaselineIfNeeded(project)

        val nextProj = project.copy(
            clips = project.clips.map { c ->
                if (c.id in selectedClipIds) c.copy(timelineStartMs = (c.timelineStartMs + safeDelta).coerceAtLeast(0L)) else c
            },
            audioTracks = project.audioTracks.map { a ->
                if (a.id in selectedAudioIds) a.copy(startOffsetMs = (a.startOffsetMs + safeDelta).coerceAtLeast(0L)) else a
            },
            textOverlays = project.textOverlays.map { t ->
                if (t.id in selectedTextIds) {
                    val nextS = (t.startMs + safeDelta).coerceAtLeast(0L)
                    t.copy(startMs = nextS, endMs = nextS + t.durationMs)
                } else t
            },
            updatedAtMs = System.currentTimeMillis()
        ).ensureTracksAndClamp()

        if (recordUndo) {
            commitProject(
                nextProj,
                activeClipId = if (keys.size >= 2) null else _uiState.value.activeClipId,
                activeAudioClipId = if (keys.size >= 2) null else _uiState.value.activeAudioClipId,
                activeTextId = if (keys.size >= 2) null else _uiState.value.activeTextId,
                selectedTimelineKeys = keys
            )
        } else {
            _uiState.update {
                it.copy(
                    project = nextProj,
                    playheadMs = it.playheadMs.coerceIn(0L, nextProj.totalDurationMs),
                    hasUnsavedChanges = nextProj != lastSavedProject
                )
            }
        }
    }

    /**
     * Swaps two video/photo clips on the same track (preserving sequence gaps cleanly without overlap)
     * or across two VIDEO tracks, keeping linked audio clips synchronized when unlocked.
     */
    fun swapClips(sourceClipId: String, targetClipId: String) {
        if (_uiState.value.isAiBusy) return
        if (sourceClipId == targetClipId) return
        val project = _uiState.value.project ?: return
        val src = project.clips.firstOrNull { it.id == sourceClipId } ?: return
        val dst = project.clips.firstOrNull { it.id == targetClipId } ?: return
        if (project.isTrackLocked(src.trackId) || project.isTrackLocked(dst.trackId)) return

        val updatedStartByClipId = mutableMapOf<String, Long>()
        val updatedTrackByClipId = mutableMapOf<String, String>()

        if (src.trackId == dst.trackId) {
            val lane = project.clips.filter { it.trackId == src.trackId }.sortedBy { it.timelineStartMs }
            val srcIdx = lane.indexOfFirst { it.id == src.id }
            val dstIdx = lane.indexOfFirst { it.id == dst.id }
            if (srcIdx < 0 || dstIdx < 0 || srcIdx == dstIdx) return

            val lo = minOf(srcIdx, dstIdx)
            val hi = maxOf(srcIdx, dstIdx)
            val gapsAfter = (lo until hi).map { idx ->
                (lane[idx + 1].timelineStartMs - lane[idx].timelineEndMs).coerceAtLeast(0L)
            }
            val reordered = lane.toMutableList().apply {
                val tmp = this[srcIdx]
                this[srcIdx] = this[dstIdx]
                this[dstIdx] = tmp
            }
            var cursor = lane[lo].timelineStartMs
            for (k in lo..hi) {
                val c = reordered[k]
                updatedStartByClipId[c.id] = cursor
                cursor += c.effectiveDurationMs
                if (k < hi) cursor += gapsAfter[k - lo]
            }
        } else {
            val dstIntervals = project.clips
                .filter { it.trackId == dst.trackId && it.id != dst.id && it.id != src.id }
                .map { it.timelineStartMs to it.timelineEndMs }
            val srcNewStart = resolveNonOverlappingStart(
                intervals = dstIntervals,
                requestedStartMs = dst.timelineStartMs,
                itemDurationMs = src.effectiveDurationMs
            )
            val srcIntervals = project.clips
                .filter { it.trackId == src.trackId && it.id != src.id && it.id != dst.id }
                .map { it.timelineStartMs to it.timelineEndMs }
            val dstNewStart = resolveNonOverlappingStart(
                intervals = srcIntervals,
                requestedStartMs = src.timelineStartMs,
                itemDurationMs = dst.effectiveDurationMs
            )
            updatedTrackByClipId[src.id] = dst.trackId
            updatedStartByClipId[src.id] = srcNewStart
            updatedTrackByClipId[dst.id] = src.trackId
            updatedStartByClipId[dst.id] = dstNewStart
        }

        val updatedClips = project.clips.map { c ->
            val nextTrack = updatedTrackByClipId[c.id] ?: c.trackId
            val nextStart = updatedStartByClipId[c.id] ?: c.timelineStartMs
            if (nextTrack != c.trackId || nextStart != c.timelineStartMs) {
                c.copy(trackId = nextTrack, timelineStartMs = nextStart)
            } else c
        }

        // Keep any linked audio tracks synchronized with moved clips
        val movedLinkStarts = updatedClips
            .filter { it.id in updatedStartByClipId && it.linkGroupId != null }
            .associate { it.linkGroupId!! to it.timelineStartMs }
        var workingAudios = project.audioTracks
        if (movedLinkStarts.isNotEmpty()) {
            movedLinkStarts.forEach { (linkId, newClipStart) ->
                workingAudios = workingAudios.map { aud ->
                    if (aud.linkGroupId == linkId && !project.isTrackLocked(aud.trackId)) {
                        val otherIntervals = workingAudios
                            .filter { it.trackId == aud.trackId && it.id != aud.id && it.linkGroupId !in movedLinkStarts.keys }
                            .map { it.startOffsetMs to it.timelineEndMs }
                        val resolvedAudStart = resolveNonOverlappingStart(
                            intervals = otherIntervals,
                            requestedStartMs = newClipStart,
                            itemDurationMs = aud.trimmedDurationMs
                        )
                        aud.copy(startOffsetMs = resolvedAudStart)
                    } else aud
                }
            }
        }

        val lockedPartner = movedLinkStarts.keys.any { lid ->
            project.audioTracks.any { it.linkGroupId == lid && project.isTrackLocked(it.trackId) }
        }
        val nextProj = project.copy(
            clips = updatedClips,
            audioTracks = workingAudios,
            updatedAtMs = System.currentTimeMillis()
        ).ensureTracksAndClamp()
        commitProject(
            nextProj,
            activeClipId = sourceClipId,
            activeAudioClipId = null,
            activeTextId = null
        )
        if (lockedPartner) {
            emit(EditorEvent.ShowMessage("Linked audio track is locked — swapped video only."))
        }
    }

    fun splitAtPlayhead() {
        if (_uiState.value.isAiBusy) return
        flushContinuousEditIfNeeded()
        val state = _uiState.value
        val project = state.project ?: return
        if (state.activeAudioClip != null) {
            splitAudioAtPlayhead()
            return
        }
        if (state.activeText != null) {
            splitTextAtPlayhead()
            return
        }
        // Prefer active clip if playhead is inside it, else topmost visible clip at playhead
        val activeClip = state.activeClip?.takeIf {
            state.playheadMs >= it.timelineStartMs && state.playheadMs < it.timelineEndMs && !project.isTrackLocked(it.trackId)
        }
        val pair = if (activeClip != null) {
            val local = (state.playheadMs - activeClip.timelineStartMs).coerceIn(0L, activeClip.effectiveDurationMs)
            val srcPos = if (activeClip.isImage) local else (activeClip.trimStartMs + (local * activeClip.speed).toLong())
            activeClip to srcPos
        } else {
            project.clipAtTimelineMs(state.playheadMs)
        } ?: return

        val (clip, sourceSplitMs) = pair
        if (project.isTrackLocked(clip.trackId)) {
            emit(EditorEvent.ShowMessage("Track is locked."))
            return
        }
        if (sourceSplitMs - clip.trimStartMs < 260L || clip.trimEndMs - sourceSplitMs < 260L) {
            emit(EditorEvent.ShowMessage("Move playhead further inside the clip to split."))
            return
        }
        val idx = project.clips.indexOfFirst { it.id == clip.id }
        if (idx < 0) return

        val secondLinkId = if (clip.linkGroupId != null) UUID.randomUUID().toString() else null
        val totalEffSec = (clip.effectiveDurationMs / 1000.0).coerceAtLeast(0.25)
        val firstEffSecTemp = if (clip.isImage) {
            ((sourceSplitMs - clip.trimStartMs).coerceAtLeast(250L)) / 1000.0
        } else {
            (((sourceSplitMs - clip.trimStartMs).coerceAtLeast(250L)) / clip.speed.coerceIn(0.25f, 4f)) / 1000.0
        }
        val firstKeyframes = KeyframeInterpolator.sliceKeyframes(clip.keyframes, 0.0, firstEffSecTemp)
        val secondKeyframes = KeyframeInterpolator.sliceKeyframes(clip.keyframes, firstEffSecTemp, totalEffSec)

        val firstPart = clip.copy(
            trimEndMs = sourceSplitMs,
            fadeOutMs = 0L,
            keyframes = firstKeyframes
        )
        val secondTimelineStart = clip.timelineStartMs + firstPart.effectiveDurationMs
        val secondPart = if (clip.isImage) {
            val remainingDur = (clip.effectiveDurationMs - firstPart.effectiveDurationMs).coerceAtLeast(250L)
            clip.copy(
                id = UUID.randomUUID().toString(),
                timelineStartMs = secondTimelineStart,
                trimStartMs = 0L,
                trimEndMs = remainingDur,
                fadeInMs = 0L,
                transitionInType = EditorTransitionType.NONE,
                linkGroupId = secondLinkId,
                keyframes = secondKeyframes
            )
        } else {
            clip.copy(
                id = UUID.randomUUID().toString(),
                timelineStartMs = secondTimelineStart,
                trimStartMs = sourceSplitMs,
                trimEndMs = clip.trimEndMs,
                fadeInMs = 0L,
                transitionInType = EditorTransitionType.NONE,
                linkGroupId = secondLinkId,
                keyframes = secondKeyframes
            )
        }

        _filmstrips.value[clip.id]?.let { frames ->
            _filmstrips.update { it + (secondPart.id to frames) }
        }
        _waveforms.value[clip.id]?.let { peaks ->
            _waveforms.update { it + (secondPart.id to peaks) }
        }

        val updatedClips = project.clips.toMutableList().apply {
            removeAt(idx)
            add(idx, firstPart)
            add(idx + 1, secondPart)
        }

        val updatedAudios = if (clip.linkGroupId != null && secondLinkId != null) {
            val resultAud = mutableListOf<EditorAudioTrack>()
            project.audioTracks.forEach { aud ->
                if (aud.linkGroupId == clip.linkGroupId &&
                    sourceSplitMs - aud.trimStartMs >= 260L &&
                    aud.trimEndMs - sourceSplitMs >= 260L
                ) {
                    val audTotalSec = (aud.trimmedDurationMs / 1000.0).coerceAtLeast(0.25)
                    val firstAud = aud.copy(
                        trimEndMs = sourceSplitMs,
                        fadeOutMs = 0L,
                        keyframes = KeyframeInterpolator.sliceKeyframes(aud.keyframes, 0.0, firstEffSecTemp)
                    )
                    val secondAud = aud.copy(
                        id = UUID.randomUUID().toString(),
                        trimStartMs = sourceSplitMs,
                        startOffsetMs = secondTimelineStart,
                        fadeInMs = 0L,
                        linkGroupId = secondLinkId,
                        keyframes = KeyframeInterpolator.sliceKeyframes(aud.keyframes, firstEffSecTemp, audTotalSec)
                    )
                    _waveforms.value[aud.id]?.let { p -> _waveforms.update { it + (secondAud.id to p) } }
                    resultAud += firstAud
                    resultAud += secondAud
                } else {
                    resultAud += aud
                }
            }
            resultAud
        } else project.audioTracks

        commitProject(
            project.copy(clips = updatedClips, audioTracks = updatedAudios).ensureTracksAndClamp(),
            activeClipId = secondPart.id,
            activeAudioClipId = null,
            activeTextId = null,
            selectedTimelineKeys = setOf(timelineItemKey(EditorTrackType.VIDEO, secondPart.id))
        )
        loadClipVisuals(secondPart)
    }

    fun splitAudioAtPlayhead() {
        if (_uiState.value.isAiBusy) return
        flushContinuousEditIfNeeded()
        val state = _uiState.value
        val project = state.project ?: return
        val audio = state.activeAudioClip?.takeIf {
            state.playheadMs >= it.startOffsetMs && state.playheadMs < it.timelineEndMs
        } ?: project.audioTracks.firstOrNull {
            !project.isTrackLocked(it.trackId) && state.playheadMs >= it.startOffsetMs && state.playheadMs < it.timelineEndMs
        } ?: return

        if (project.isTrackLocked(audio.trackId)) {
            emit(EditorEvent.ShowMessage("Track is locked."))
            return
        }
        val localEff = (state.playheadMs - audio.startOffsetMs).coerceIn(0L, audio.trimmedDurationMs)
        val speed = audio.speed.coerceIn(0.25f, 4f)
        val sourceSplitMs = audio.trimStartMs + (localEff * speed).toLong()
        if (sourceSplitMs - audio.trimStartMs < 260L || audio.trimEndMs - sourceSplitMs < 260L) {
            emit(EditorEvent.ShowMessage("Move playhead further inside the audio clip to split."))
            return
        }
        val idx = project.audioTracks.indexOfFirst { it.id == audio.id }
        if (idx < 0) return

        val firstEffDur = ((sourceSplitMs - audio.trimStartMs) / speed).toLong().coerceAtLeast(250L)
        val secondStartMs = audio.startOffsetMs + firstEffDur
        val secondEffDur = ((audio.trimEndMs - sourceSplitMs) / speed).toLong().coerceAtLeast(250L)
        val firstEffSec = firstEffDur / 1000.0
        val totalEffSec = (audio.trimmedDurationMs / 1000.0).coerceAtLeast(0.25)

        // Unlink split halves safely so editing one half doesn't distort the video clip
        val firstPart = audio.copy(
            trimEndMs = sourceSplitMs,
            fadeOutMs = audio.fadeOutMs.coerceAtMost(firstEffDur / 2L),
            fadeInMs = audio.fadeInMs.coerceAtMost(firstEffDur / 2L),
            linkGroupId = null,
            keyframes = KeyframeInterpolator.sliceKeyframes(audio.keyframes, 0.0, firstEffSec)
        )
        val secondPart = audio.copy(
            id = UUID.randomUUID().toString(),
            trimStartMs = sourceSplitMs,
            trimEndMs = audio.trimEndMs,
            startOffsetMs = secondStartMs,
            fadeInMs = 0L,
            fadeOutMs = audio.fadeOutMs.coerceAtMost(secondEffDur / 2L),
            linkGroupId = null,
            keyframes = KeyframeInterpolator.sliceKeyframes(audio.keyframes, firstEffSec, totalEffSec)
        )
        _waveforms.value[audio.id]?.let { peaks ->
            _waveforms.update { it + (secondPart.id to peaks) }
        }
        val updatedAudios = project.audioTracks.toMutableList().apply {
            removeAt(idx)
            add(idx, firstPart)
            add(idx + 1, secondPart)
        }
        val unlinkedClips = if (audio.linkGroupId != null) {
            project.clips.map { if (it.linkGroupId == audio.linkGroupId) it.copy(linkGroupId = null) else it }
        } else project.clips

        commitProject(
            project.copy(clips = unlinkedClips, audioTracks = updatedAudios).ensureTracksAndClamp(),
            activeClipId = null,
            activeAudioClipId = secondPart.id,
            activeTextId = null,
            selectedTimelineKeys = setOf(timelineItemKey(EditorTrackType.AUDIO, secondPart.id))
        )
        if (audio.linkGroupId != null) {
            emit(EditorEvent.ShowMessage("Audio split & unlinked from video."))
        }
    }

    fun splitTextAtPlayhead() {
        if (_uiState.value.isAiBusy) return
        flushContinuousEditIfNeeded()
        val state = _uiState.value
        val project = state.project ?: return
        val ov = state.activeText?.takeIf {
            state.playheadMs >= it.startMs && state.playheadMs < it.endMs
        } ?: project.textOverlays.firstOrNull {
            !project.isTrackLocked(it.trackId) && state.playheadMs >= it.startMs && state.playheadMs < it.endMs
        } ?: return

        if (project.isTrackLocked(ov.trackId)) {
            emit(EditorEvent.ShowMessage("Track is locked."))
            return
        }
        val splitMs = state.playheadMs
        if (splitMs - ov.startMs < 260L || ov.endMs - splitMs < 260L) {
            emit(EditorEvent.ShowMessage("Move playhead further inside the text clip to split."))
            return
        }
        val idx = project.textOverlays.indexOfFirst { it.id == ov.id }
        if (idx < 0) return

        val firstPart = ov.copy(endMs = splitMs)
        val secondPart = ov.copy(
            id = UUID.randomUUID().toString(),
            startMs = splitMs,
            endMs = ov.endMs
        )
        val updatedTexts = project.textOverlays.toMutableList().apply {
            removeAt(idx)
            add(idx, firstPart)
            add(idx + 1, secondPart)
        }
        commitProject(
            project.copy(textOverlays = updatedTexts).ensureTracksAndClamp(),
            activeClipId = null,
            activeAudioClipId = null,
            activeTextId = secondPart.id,
            selectedTimelineKeys = setOf(timelineItemKey(EditorTrackType.TEXT, secondPart.id))
        )
    }

    fun setAudioSpeed(speed: Float, recordUndo: Boolean = false) {
        val active = _uiState.value.activeAudioClip ?: return
        val project = _uiState.value.project ?: return
        if (project.isTrackLocked(active.trackId)) return
        val clamped = speed.coerceIn(0.25f, 4f)
        if (!recordUndo) captureContinuousBaselineIfNeeded(project)
        val groupId = active.linkGroupId
        val updatedAudios = project.audioTracks.map {
            if (it.id == active.id) {
                val factor = it.speed.coerceIn(0.25f, 4f) / clamped
                val rescaledKfs = it.keyframes.mapValues { (_, list) ->
                    list.map { kf -> kf.copy(timeOffsetSec = (kf.timeOffsetSec * factor).coerceAtLeast(0.0)) }
                }
                it.copy(speed = clamped, keyframes = rescaledKfs)
            } else it
        }
        val updatedClips = if (groupId != null) {
            project.clips.map { c ->
                if (c.linkGroupId == groupId && !c.isImage && !project.isTrackLocked(c.trackId)) {
                    val factor = c.speed.coerceIn(0.25f, 4f) / clamped
                    val rescaledKfs = c.keyframes.mapValues { (_, list) ->
                        list.map { kf -> kf.copy(timeOffsetSec = (kf.timeOffsetSec * factor).coerceAtLeast(0.0)) }
                    }
                    c.copy(speed = clamped, keyframes = rescaledKfs)
                } else c
            }
        } else project.clips
        val nextProj = project.copy(
            clips = updatedClips,
            audioTracks = updatedAudios,
            updatedAtMs = System.currentTimeMillis()
        ).ensureTracksAndClamp()
        if (recordUndo) {
            commitProject(nextProj, activeClipId = null, activeAudioClipId = active.id)
        } else {
            _uiState.update {
                it.copy(
                    project = nextProj,
                    playheadMs = it.playheadMs.coerceIn(0L, nextProj.totalDurationMs),
                    hasUnsavedChanges = nextProj != lastSavedProject
                )
            }
        }
    }

    fun setClipTransition(
        clipId: String,
        type: EditorTransitionType,
        durationMs: Long,
        applyToAll: Boolean = false
    ) {
        if (_uiState.value.isAiBusy) return
        val project = _uiState.value.project ?: return
        val target = project.clips.firstOrNull { it.id == clipId } ?: return
        if (project.isTrackLocked(target.trackId)) return
        val safeDur = durationMs.coerceIn(200L, 1_500L)
        val updated = if (applyToAll) {
            val byTrack = project.clips.groupBy { it.trackId }
            project.clips.map { c ->
                if (project.isTrackLocked(c.trackId)) return@map c
                val sorted = byTrack[c.trackId].orEmpty().sortedBy { it.timelineStartMs }
                val idx = sorted.indexOfFirst { it.id == c.id }
                val prev = if (idx > 0) sorted[idx - 1] else null
                val isFlush = prev != null && abs(c.timelineStartMs - prev.timelineEndMs) <= 10L
                if (isFlush) {
                    val maxAllowed = minOf(prev.effectiveDurationMs / 2L, c.effectiveDurationMs / 2L).coerceAtLeast(200L)
                    c.copy(
                        transitionInType = type,
                        transitionInDurationMs = safeDur.coerceAtMost(maxAllowed)
                    )
                } else c
            }
        } else {
            val maxAllowed = (target.effectiveDurationMs / 2L).coerceAtLeast(200L)
            project.clips.map { c ->
                if (c.id == clipId) {
                    c.copy(
                        transitionInType = type,
                        transitionInDurationMs = safeDur.coerceAtMost(maxAllowed)
                    )
                } else c
            }
        }
        commitProject(project.copy(clips = updated).ensureTracksAndClamp(), activeClipId = _uiState.value.activeClipId)
    }

    fun closeGap(
        trackId: String,
        gapStartMs: Long,
        gapEndMs: Long,
        rippleAllTracks: Boolean = false
    ) {
        if (_uiState.value.isAiBusy) return
        flushContinuousEditIfNeeded()
        val project = _uiState.value.project ?: return
        val gapMs = (gapEndMs - gapStartMs).coerceAtLeast(0L)
        if (gapMs <= 10L) return
        val track = project.tracks.firstOrNull { it.id == trackId } ?: return
        if (track.locked) {
            emit(EditorEvent.ShowMessage("Track is locked."))
            return
        }

        val updatedClips: List<EditorClip>
        val updatedAudios: List<EditorAudioTrack>
        val updatedTexts: List<EditorTextOverlay>

        var skippedLockedTracks = 0
        if (rippleAllTracks) {
            skippedLockedTracks = project.tracks.count { it.locked }
            updatedClips = project.clips.map { c ->
                if (project.isTrackLocked(c.trackId)) {
                    c
                } else when {
                    c.timelineStartMs >= gapEndMs - 10L -> {
                        c.copy(timelineStartMs = (c.timelineStartMs - gapMs).coerceAtLeast(0L))
                    }
                    c.timelineStartMs > gapStartMs -> {
                        val overlap = (c.timelineStartMs - gapStartMs).coerceAtMost(gapMs)
                        c.copy(timelineStartMs = (c.timelineStartMs - overlap).coerceAtLeast(0L))
                    }
                    c.timelineStartMs <= gapStartMs && c.timelineEndMs > gapStartMs + 250L -> {
                        val overlapEff = minOf(gapEndMs, c.timelineEndMs) - gapStartMs
                        if (overlapEff > 10L) {
                            val shrinkSrc = if (c.isImage) overlapEff else (overlapEff * c.speed.coerceIn(0.25f, 4f)).toLong()
                            val nextTrimEnd = (c.trimEndMs - shrinkSrc).coerceAtLeast(c.trimStartMs + 250L)
                            c.copy(trimEndMs = nextTrimEnd)
                        } else c
                    }
                    else -> c
                }
            }
            updatedAudios = project.audioTracks.map { a ->
                if (project.isTrackLocked(a.trackId)) {
                    a
                } else when {
                    a.startOffsetMs >= gapEndMs - 10L -> {
                        a.copy(startOffsetMs = (a.startOffsetMs - gapMs).coerceAtLeast(0L))
                    }
                    a.startOffsetMs > gapStartMs -> {
                        val overlap = (a.startOffsetMs - gapStartMs).coerceAtMost(gapMs)
                        a.copy(startOffsetMs = (a.startOffsetMs - overlap).coerceAtLeast(0L))
                    }
                    a.startOffsetMs <= gapStartMs && a.timelineEndMs > gapStartMs + 250L -> {
                        val overlapEff = minOf(gapEndMs, a.timelineEndMs) - gapStartMs
                        if (overlapEff > 10L) {
                            val shrinkSrc = (overlapEff * a.speed.coerceIn(0.25f, 4f)).toLong()
                            val nextTrimEnd = (a.trimEndMs - shrinkSrc).coerceAtLeast(a.trimStartMs + 250L)
                            a.copy(trimEndMs = nextTrimEnd)
                        } else a
                    }
                    else -> a
                }
            }
            updatedTexts = project.textOverlays.map { t ->
                if (project.isTrackLocked(t.trackId)) {
                    t
                } else when {
                    t.startMs >= gapEndMs - 10L -> {
                        val shift = gapMs.coerceAtMost(t.startMs)
                        t.copy(startMs = t.startMs - shift, endMs = t.endMs - shift)
                    }
                    t.startMs > gapStartMs -> {
                        val shift = (t.startMs - gapStartMs).coerceAtMost(gapMs)
                        t.copy(startMs = t.startMs - shift, endMs = (t.endMs - shift).coerceAtLeast(t.startMs - shift + 250L))
                    }
                    t.startMs <= gapStartMs && t.endMs > gapStartMs + 250L -> {
                        val overlap = minOf(gapEndMs, t.endMs) - gapStartMs
                        t.copy(endMs = (t.endMs - overlap).coerceAtLeast(t.startMs + 250L))
                    }
                    else -> t
                }
            }
        } else {
            val shiftedLinkGroups = mutableSetOf<String>()
            updatedClips = when (track.type) {
                EditorTrackType.VIDEO -> project.clips.map { c ->
                    if (c.trackId == trackId && c.timelineStartMs >= gapEndMs - 10L) {
                        c.linkGroupId?.let { shiftedLinkGroups += it }
                        c.copy(timelineStartMs = (c.timelineStartMs - gapMs).coerceAtLeast(0L))
                    } else c
                }
                else -> project.clips
            }
            updatedAudios = when (track.type) {
                EditorTrackType.AUDIO -> project.audioTracks.map { a ->
                    if (a.trackId == trackId && a.startOffsetMs >= gapEndMs - 10L) {
                        a.copy(startOffsetMs = (a.startOffsetMs - gapMs).coerceAtLeast(0L))
                    } else a
                }
                EditorTrackType.VIDEO -> project.audioTracks.map { a ->
                    if (a.linkGroupId in shiftedLinkGroups && !project.isTrackLocked(a.trackId)) {
                        a.copy(startOffsetMs = (a.startOffsetMs - gapMs).coerceAtLeast(0L))
                    } else a
                }
                else -> project.audioTracks
            }
            updatedTexts = when (track.type) {
                EditorTrackType.TEXT -> project.textOverlays.map { t ->
                    if (t.trackId == trackId && t.startMs >= gapEndMs - 10L) {
                        val shift = gapMs.coerceAtMost(t.startMs)
                        t.copy(startMs = t.startMs - shift, endMs = t.endMs - shift)
                    } else t
                }
                else -> project.textOverlays
            }
        }
        commitProject(
            project.copy(
                clips = updatedClips,
                audioTracks = updatedAudios,
                textOverlays = updatedTexts
            ).ensureTracksAndClamp()
        )
        val msg = when {
            rippleAllTracks && skippedLockedTracks > 0 -> "Rippled unlocked tracks ($skippedLockedTracks locked skipped)"
            rippleAllTracks -> "Closed gap across all tracks"
            else -> "Closed gap"
        }
        emit(EditorEvent.ShowMessage(msg))
    }

    fun leadingSpaceMs(trackId: String): Long {
        val project = _uiState.value.project ?: return 0L
        val track = project.tracks.firstOrNull { it.id == trackId } ?: return 0L
        val firstStart = when (track.type) {
            EditorTrackType.VIDEO -> project.clips.filter { it.trackId == trackId }.minOfOrNull { it.timelineStartMs } ?: 0L
            EditorTrackType.AUDIO -> project.audioTracks.filter { it.trackId == trackId }.minOfOrNull { it.startOffsetMs } ?: 0L
            EditorTrackType.TEXT -> project.textOverlays.filter { it.trackId == trackId }.minOfOrNull { it.startMs } ?: 0L
        }
        return if (firstStart > 10L) firstStart else 0L
    }

    fun clearLeadingSpace(trackId: String, rippleAllTracks: Boolean = false) {
        if (_uiState.value.isAiBusy) return
        val project = _uiState.value.project ?: return
        val track = project.tracks.firstOrNull { it.id == trackId } ?: return
        if (track.locked) {
            emit(EditorEvent.ShowMessage("Track is locked."))
            return
        }
        val leadMs = leadingSpaceMs(trackId)
        if (leadMs <= 10L) {
            emit(EditorEvent.ShowMessage("${track.name} already starts at 0:00"))
            return
        }
        closeGap(trackId = trackId, gapStartMs = 0L, gapEndMs = leadMs, rippleAllTracks = rippleAllTracks)
    }

    fun closeAllGaps(trackId: String) {
        if (_uiState.value.isAiBusy) return
        flushContinuousEditIfNeeded()
        val project = _uiState.value.project ?: return
        val track = project.tracks.firstOrNull { it.id == trackId } ?: return
        if (track.locked) {
            emit(EditorEvent.ShowMessage("Track is locked."))
            return
        }

        var closedCount = 0
        val updatedClips: List<EditorClip>
        val updatedAudios: List<EditorAudioTrack>
        val updatedTexts: List<EditorTextOverlay>

        when (track.type) {
            EditorTrackType.VIDEO -> {
                val sorted = project.clips.filter { it.trackId == trackId }.sortedBy { it.timelineStartMs }
                if (sorted.size < 2) return
                val newStarts = mutableMapOf<String, Long>()
                val linkedShift = mutableMapOf<String, Long>()
                var cursorMs = sorted.first().timelineStartMs
                sorted.forEach { clip ->
                    val gap = clip.timelineStartMs - cursorMs
                    if (gap > 10L) {
                        closedCount++
                        val nextStart = cursorMs
                        newStarts[clip.id] = nextStart
                        clip.linkGroupId?.let { linkedShift[it] = gap }
                        cursorMs = nextStart + clip.effectiveDurationMs
                    } else {
                        cursorMs = maxOf(cursorMs, clip.timelineEndMs)
                    }
                }
                if (closedCount == 0) {
                    emit(EditorEvent.ShowMessage("No gaps to close on ${track.name}"))
                    return
                }
                updatedClips = project.clips.map { c ->
                    newStarts[c.id]?.let { c.copy(timelineStartMs = it.coerceAtLeast(0L)) } ?: c
                }
                updatedAudios = project.audioTracks.map { a ->
                    val delta = a.linkGroupId?.let { linkedShift[it] }
                    if (delta != null && !project.isTrackLocked(a.trackId)) {
                        a.copy(startOffsetMs = (a.startOffsetMs - delta).coerceAtLeast(0L))
                    } else a
                }
                updatedTexts = project.textOverlays
            }
            EditorTrackType.AUDIO -> {
                val sorted = project.audioTracks.filter { it.trackId == trackId }.sortedBy { it.startOffsetMs }
                if (sorted.size < 2) return
                val newStarts = mutableMapOf<String, Long>()
                val linkedShift = mutableMapOf<String, Long>()
                var cursorMs = sorted.first().startOffsetMs
                sorted.forEach { aud ->
                    val gap = aud.startOffsetMs - cursorMs
                    if (gap > 10L) {
                        closedCount++
                        val nextStart = cursorMs
                        newStarts[aud.id] = nextStart
                        aud.linkGroupId?.let { linkedShift[it] = gap }
                        cursorMs = nextStart + aud.trimmedDurationMs
                    } else {
                        cursorMs = maxOf(cursorMs, aud.timelineEndMs)
                    }
                }
                if (closedCount == 0) {
                    emit(EditorEvent.ShowMessage("No gaps to close on ${track.name}"))
                    return
                }
                updatedAudios = project.audioTracks.map { a ->
                    newStarts[a.id]?.let { a.copy(startOffsetMs = it.coerceAtLeast(0L)) } ?: a
                }
                updatedClips = project.clips.map { c ->
                    val delta = c.linkGroupId?.let { linkedShift[it] }
                    if (delta != null && !project.isTrackLocked(c.trackId)) {
                        c.copy(timelineStartMs = (c.timelineStartMs - delta).coerceAtLeast(0L))
                    } else c
                }
                updatedTexts = project.textOverlays
            }
            EditorTrackType.TEXT -> {
                val sorted = project.textOverlays.filter { it.trackId == trackId }.sortedBy { it.startMs }
                if (sorted.size < 2) return
                val newStarts = mutableMapOf<String, Long>()
                var cursorMs = sorted.first().startMs
                sorted.forEach { ov ->
                    val gap = ov.startMs - cursorMs
                    if (gap > 10L) {
                        closedCount++
                        newStarts[ov.id] = cursorMs
                        cursorMs += ov.durationMs
                    } else {
                        cursorMs = maxOf(cursorMs, ov.endMs)
                    }
                }
                if (closedCount == 0) {
                    emit(EditorEvent.ShowMessage("No gaps to close on ${track.name}"))
                    return
                }
                updatedClips = project.clips
                updatedAudios = project.audioTracks
                updatedTexts = project.textOverlays.map { t ->
                    newStarts[t.id]?.let { ns ->
                        val dur = t.durationMs
                        t.copy(startMs = ns.coerceAtLeast(0L), endMs = ns.coerceAtLeast(0L) + dur)
                    } ?: t
                }
            }
        }

        commitProject(
            project.copy(
                clips = updatedClips,
                audioTracks = updatedAudios,
                textOverlays = updatedTexts
            ).ensureTracksAndClamp()
        )
        emit(EditorEvent.ShowMessage("Closed $closedCount gap${if (closedCount == 1) "" else "s"} on ${track.name}"))
    }

    fun duplicateActiveClip() {
        val active = _uiState.value.activeClip ?: return
        duplicateClipById(active.id)
    }

    fun duplicateClipById(clipId: String) {
        if (_uiState.value.isAiBusy) return
        flushContinuousEditIfNeeded()
        val project = _uiState.value.project ?: return
        val active = project.clips.firstOrNull { it.id == clipId } ?: return
        if (project.isTrackLocked(active.trackId)) {
            emit(EditorEvent.ShowMessage("Track is locked."))
            return
        }

        val intervals = project.clips
            .filter { it.trackId == active.trackId }
            .map { it.timelineStartMs to it.timelineEndMs }
        val startPos = resolveNonOverlappingStart(
            intervals = intervals,
            requestedStartMs = active.timelineEndMs,
            itemDurationMs = active.effectiveDurationMs
        )
        val cloneLinkId = if (active.linkGroupId != null) UUID.randomUUID().toString() else null
        val clone = active.copy(
            id = UUID.randomUUID().toString(),
            timelineStartMs = startPos,
            linkGroupId = cloneLinkId
        )
        val clonedAudio = if (active.linkGroupId != null && cloneLinkId != null) {
            project.audioTracks.firstOrNull { it.linkGroupId == active.linkGroupId }?.let { linked ->
                val audIntervals = project.audioTracks
                    .filter { it.trackId == linked.trackId }
                    .map { it.startOffsetMs to it.timelineEndMs }
                val audStart = resolveNonOverlappingStart(
                    intervals = audIntervals,
                    requestedStartMs = startPos,
                    itemDurationMs = linked.trimmedDurationMs
                )
                val audClone = linked.copy(
                    id = UUID.randomUUID().toString(),
                    startOffsetMs = audStart,
                    linkGroupId = cloneLinkId
                )
                _waveforms.value[linked.id]?.let { peaks ->
                    _waveforms.update { it + (audClone.id to peaks) }
                }
                audClone
            }
        } else null

        _filmstrips.value[active.id]?.let { frames ->
            _filmstrips.update { it + (clone.id to frames) }
        }
        _waveforms.value[active.id]?.let { peaks ->
            _waveforms.update { it + (clone.id to peaks) }
        }
        commitProject(
            project.copy(
                clips = project.clips + clone,
                audioTracks = if (clonedAudio != null) project.audioTracks + clonedAudio else project.audioTracks
            ).ensureTracksAndClamp(),
            activeClipId = clone.id,
            activeAudioClipId = null,
            activeTextId = null,
            selectedTimelineKeys = setOf(timelineItemKey(EditorTrackType.VIDEO, clone.id))
        )
        loadClipVisuals(clone)
    }

    fun deleteActiveClip() {
        if (_uiState.value.isAiBusy) return
        val active = _uiState.value.activeClip ?: return
        deleteClipById(active.id)
    }

    fun deleteClipById(clipId: String) {
        if (_uiState.value.isAiBusy) return
        flushContinuousEditIfNeeded()
        val project = _uiState.value.project ?: return
        val active = project.clips.firstOrNull { it.id == clipId } ?: return
        if (project.isTrackLocked(active.trackId)) {
            emit(EditorEvent.ShowMessage("Track is locked."))
            return
        }
        val remaining = project.clips.filterNot { it.id == active.id }
        val remainingAudios = if (active.linkGroupId != null) {
            project.audioTracks.filterNot {
                it.linkGroupId == active.linkGroupId && !project.isTrackLocked(it.trackId)
            }.map { aud ->
                if (aud.linkGroupId == active.linkGroupId) aud.copy(linkGroupId = null) else aud
            }
        } else project.audioTracks
        val nextActive = remaining
            .sortedBy { abs(it.timelineStartMs - active.timelineStartMs) }
            .firstOrNull()?.id
        commitProject(
            project.copy(clips = remaining, audioTracks = remainingAudios).ensureTracksAndClamp(),
            activeClipId = nextActive,
            activeAudioClipId = null,
            activeTextId = null,
            selectedTimelineKeys = nextActive?.let { setOf(timelineItemKey(EditorTrackType.VIDEO, it)) } ?: emptySet()
        )
    }

    fun nudgeActiveTimelineItem(deltaMs: Long) {
        flushContinuousEditIfNeeded()
        val state = _uiState.value
        val project = state.project ?: return
        state.activeClip?.let { clip ->
            if (project.isTrackLocked(clip.trackId)) return
            moveClip(clip.id, clip.trackId, (clip.timelineStartMs + deltaMs).coerceAtLeast(0L), recordUndo = true)
            return
        }
        state.activeAudioClip?.let { audio ->
            if (project.isTrackLocked(audio.trackId)) return
            moveAudioClip(audio.id, audio.trackId, (audio.startOffsetMs + deltaMs).coerceAtLeast(0L), recordUndo = true)
            return
        }
        state.activeText?.let { text ->
            if (project.isTrackLocked(text.trackId)) return
            moveTextOverlay(text.id, text.trackId, (text.startMs + deltaMs).coerceAtLeast(0L), text.durationMs, recordUndo = true)
        }
    }

    fun moveActiveClip(direction: Int) {
        nudgeActiveTimelineItem(direction.toLong() * 100L)
    }

    fun setClipSpeed(speed: Float, recordUndo: Boolean = false) {
        val active = _uiState.value.activeClip ?: return
        val project = _uiState.value.project ?: return
        if (project.isTrackLocked(active.trackId)) return
        if (active.isImage) return
        val clamped = speed.coerceIn(0.25f, 4f)
        if (!recordUndo) captureContinuousBaselineIfNeeded(project)
        val groupId = active.linkGroupId
        val updatedClips = project.clips.map { c ->
            if (c.id == active.id) {
                val factor = c.speed.coerceIn(0.25f, 4f) / clamped
                val rescaledKfs = c.keyframes.mapValues { (_, list) ->
                    list.map { kf -> kf.copy(timeOffsetSec = (kf.timeOffsetSec * factor).coerceAtLeast(0.0)) }
                }
                c.copy(speed = clamped, keyframes = rescaledKfs)
            } else c
        }
        val updatedAudios = if (groupId != null) {
            project.audioTracks.map { aud ->
                if (aud.linkGroupId == groupId && !project.isTrackLocked(aud.trackId)) {
                    val factor = aud.speed.coerceIn(0.25f, 4f) / clamped
                    val rescaledKfs = aud.keyframes.mapValues { (_, list) ->
                        list.map { kf -> kf.copy(timeOffsetSec = (kf.timeOffsetSec * factor).coerceAtLeast(0.0)) }
                    }
                    aud.copy(speed = clamped, keyframes = rescaledKfs)
                } else aud
            }
        } else project.audioTracks
        val nextProj = project.copy(
            clips = updatedClips,
            audioTracks = updatedAudios,
            updatedAtMs = System.currentTimeMillis()
        ).ensureTracksAndClamp()
        if (recordUndo) {
            commitProject(nextProj, activeClipId = active.id)
        } else {
            _uiState.update {
                it.copy(
                    project = nextProj,
                    playheadMs = it.playheadMs.coerceIn(0L, nextProj.totalDurationMs),
                    hasUnsavedChanges = nextProj != lastSavedProject
                )
            }
        }
    }

    fun setImageDuration(durationMs: Long, recordUndo: Boolean = false) {
        val active = _uiState.value.activeClip ?: return
        val project = _uiState.value.project ?: return
        if (!active.isImage || project.isTrackLocked(active.trackId)) return
        val clampedDur = durationMs.coerceIn(500L, EditorClip.MAX_IMAGE_DURATION_MS)
        val nextStart = project.clips
            .filter { it.trackId == active.trackId && it.id != active.id && it.timelineStartMs >= active.timelineEndMs }
            .minOfOrNull { it.timelineStartMs }
        val safeDur = if (nextStart != null) {
            clampedDur.coerceAtMost((nextStart - active.timelineStartMs).coerceAtLeast(500L))
        } else clampedDur
        updateClipById(active.id, recordUndo) {
            it.copy(trimStartMs = 0L, trimEndMs = safeDur)
        }
    }

    fun setClipVolume(volume: Float, recordUndo: Boolean = false) {
        val active = _uiState.value.activeClip ?: return
        val project = _uiState.value.project ?: return
        if (project.isTrackLocked(active.trackId)) return
        val safeVol = volume.coerceIn(0f, 1.5f)
        val isMute = safeVol <= 0.001f
        val groupId = active.linkGroupId
        val localSec = currentLocalSecFor(active)
        val maxSec = (active.effectiveDurationMs / 1000.0).coerceAtLeast(0.25)
        if (!recordUndo) captureContinuousBaselineIfNeeded(project)
        val updatedClips = project.clips.map { clip ->
            if (clip.id != active.id) return@map clip
            val existingKfs = clip.keyframes[AnimatableProperty.AUDIO_VOLUME]
            val nextKeyframes = if (!existingKfs.isNullOrEmpty()) {
                clip.keyframes + (AnimatableProperty.AUDIO_VOLUME to KeyframeInterpolator.upsertAt(
                    keyframes = existingKfs,
                    timeOffsetSec = localSec,
                    value = safeVol,
                    maxTimeSec = maxSec
                ))
            } else clip.keyframes
            clip.copy(volume = safeVol, muted = isMute, keyframes = nextKeyframes)
        }
        val updatedAudios = if (groupId != null) {
            project.audioTracks.map { aud ->
                if (aud.linkGroupId != groupId) return@map aud
                val existingAudKfs = aud.keyframes[AnimatableProperty.AUDIO_VOLUME]
                val nextAudKfs = if (!existingAudKfs.isNullOrEmpty()) {
                    aud.keyframes + (AnimatableProperty.AUDIO_VOLUME to KeyframeInterpolator.upsertAt(
                        keyframes = existingAudKfs,
                        timeOffsetSec = localSec,
                        value = safeVol,
                        maxTimeSec = (aud.trimmedDurationMs / 1000.0).coerceAtLeast(0.25)
                    ))
                } else aud.keyframes
                aud.copy(volume = safeVol, muted = isMute, keyframes = nextAudKfs)
            }
        } else project.audioTracks
        val nextProj = project.copy(clips = updatedClips, audioTracks = updatedAudios, updatedAtMs = System.currentTimeMillis()).ensureTracksAndClamp()
        if (recordUndo) {
            commitProject(nextProj, activeClipId = active.id)
        } else {
            _uiState.update { it.copy(project = nextProj, hasUnsavedChanges = nextProj != lastSavedProject) }
        }
    }

    fun toggleClipMuted() {
        val active = _uiState.value.activeClip ?: return
        toggleClipMutedById(active.id)
    }

    fun toggleClipMutedById(clipId: String) {
        val project = _uiState.value.project ?: return
        val active = project.clips.firstOrNull { it.id == clipId } ?: return
        if (project.isTrackLocked(active.trackId)) return
        val nextMuted = !active.muted
        val restoredVol = if (!nextMuted && active.volume <= 0.01f) 1f else active.volume
        val groupId = active.linkGroupId
        commitProject(
            project.copy(
                clips = project.clips.map { if (it.id == clipId) it.copy(muted = nextMuted, volume = restoredVol) else it },
                audioTracks = if (groupId != null) {
                    project.audioTracks.map { aud -> if (aud.linkGroupId == groupId) aud.copy(muted = nextMuted, volume = restoredVol) else aud }
                } else project.audioTracks
            ),
            activeClipId = clipId
        )
    }

    fun unlinkClip(clipId: String) {
        val project = _uiState.value.project ?: return
        val clip = project.clips.firstOrNull { it.id == clipId } ?: return
        val groupId = clip.linkGroupId ?: return
        commitProject(
            project.copy(
                clips = project.clips.map { if (it.linkGroupId == groupId) it.copy(linkGroupId = null) else it },
                audioTracks = project.audioTracks.map { if (it.linkGroupId == groupId) it.copy(linkGroupId = null) else it }
            ),
            activeClipId = clipId
        )
        emit(EditorEvent.ShowMessage("Unlinked audio from ${clip.displayName}"))
    }

    fun unlinkAudioClip(audioId: String) {
        val project = _uiState.value.project ?: return
        val audio = project.audioTracks.firstOrNull { it.id == audioId } ?: return
        val groupId = audio.linkGroupId ?: return
        commitProject(
            project.copy(
                clips = project.clips.map { if (it.linkGroupId == groupId) it.copy(linkGroupId = null) else it },
                audioTracks = project.audioTracks.map { if (it.linkGroupId == groupId) it.copy(linkGroupId = null) else it }
            ),
            activeClipId = null,
            activeAudioClipId = audioId
        )
        emit(EditorEvent.ShowMessage("Audio clip unlinked from video"))
    }

    fun toggleReverseActiveClip() {
        val active = _uiState.value.activeClip ?: return
        val project = _uiState.value.project ?: return
        if (active.isImage || project.isTrackLocked(active.trackId)) return
        if (active.id in _uiState.value.reversingClipIds) return

        val cachedRev = active.reversedCachePath
        if (active.isReversed || (!cachedRev.isNullOrBlank() && File(cachedRev).exists())) {
            val nextRev = !active.isReversed
            val isTrimmedCache = active.isReversed && active.trimStartMs == 0L && active.trimEndMs < active.sourceDurationMs - 50L
            val newTrimStart = if (isTrimmedCache) {
                active.trimStartMs
            } else {
                (active.sourceDurationMs - active.trimEndMs).coerceIn(0L, (active.sourceDurationMs - 250L).coerceAtLeast(0L))
            }
            val newTrimEnd = if (isTrimmedCache) {
                active.trimEndMs
            } else {
                (active.sourceDurationMs - active.trimStartMs).coerceIn(newTrimStart + 250L, active.sourceDurationMs)
            }
            val revDurSec = (active.effectiveDurationMs / 1000.0).coerceAtLeast(0.25)
            val revKfs = active.keyframes.mapValues { (_, list) ->
                list.map { kf -> kf.copy(timeOffsetSec = (revDurSec - kf.timeOffsetSec).coerceIn(0.0, revDurSec)) }
                    .sortedBy { it.timeOffsetSec }
            }
            val groupId = active.linkGroupId
            val nextProject = project.copy(
                clips = project.clips.map {
                    if (it.id == active.id) {
                        it.copy(isReversed = nextRev, trimStartMs = newTrimStart, trimEndMs = newTrimEnd, keyframes = revKfs)
                    } else it
                },
                audioTracks = if (groupId != null) {
                    project.audioTracks.map { aud ->
                        if (aud.linkGroupId == groupId && !project.isTrackLocked(aud.trackId)) {
                            val audDurSec = (aud.trimmedDurationMs / 1000.0).coerceAtLeast(0.25)
                            val audRevKfs = aud.keyframes.mapValues { (_, list) ->
                                list.map { kf -> kf.copy(timeOffsetSec = (audDurSec - kf.timeOffsetSec).coerceIn(0.0, audDurSec)) }
                                    .sortedBy { it.timeOffsetSec }
                            }
                            aud.copy(
                                isReversed = nextRev,
                                reversedCachePath = cachedRev ?: aud.reversedCachePath,
                                trimStartMs = newTrimStart.coerceIn(0L, (aud.durationMs - 250L).coerceAtLeast(0L)),
                                trimEndMs = newTrimEnd.coerceIn(250L, aud.durationMs),
                                keyframes = audRevKfs
                            )
                        } else aud
                    }
                } else project.audioTracks
            ).ensureTracksAndClamp()
            commitProject(nextProject, activeClipId = active.id)
            nextProject.clips.firstOrNull { it.id == active.id }?.let { updatedClip ->
                _filmstrips.update { it - updatedClip.id }
                loadClipVisuals(updatedClip)
            }
            if (groupId != null) {
                nextProject.audioTracks.firstOrNull { it.linkGroupId == groupId }?.let { updatedAud ->
                    loadAudioWaveform(updatedAud.id, updatedAud.effectivePlaybackPath, updatedAud.durationMs)
                }
            }
            return
        }

        _uiState.update { it.copy(reversingClipIds = it.reversingClipIds + active.id) }
        viewModelScope.launch {
            val app = getApplication<Application>()
            val revDir = File(app.cacheDir, "editor_reversed").apply { mkdirs() }
            val srcFile = File(active.cachePath)
            val trimStart = active.trimStartMs.coerceAtLeast(0L)
            val trimEnd = active.trimEndMs.coerceIn(trimStart + 250L, active.sourceDurationMs)
            val isTrimmedSegment = trimStart > 50L || trimEnd < active.sourceDurationMs - 50L
            val segDurMs = if (isTrimmedSegment) (trimEnd - trimStart).coerceAtLeast(250L) else active.sourceDurationMs
            val sig = "${srcFile.name}_${srcFile.length()}_${active.hasAudio}_${if (isTrimmedSegment) "${trimStart}_${trimEnd}" else "full"}".hashCode().toUInt().toString(16)
            val outFile = File(revDir, "rev_$sig.mp4")

            val result = withContext(Dispatchers.IO) {
                if (outFile.exists() && outFile.length() > 1024L) {
                    Result.success(outFile.absolutePath to isTrimmedSegment)
                } else {
                    runCatching {
                        MediaProcessor.ensureEngineInitialized()
                        val chunkMs = 10_000L
                        val revStartMs = if (isTrimmedSegment) trimStart else 0L
                        val totalMs = segDurMs.coerceAtLeast(250L)
                        if (totalMs <= 12_000L) {
                            reverseSegmentToFile(
                                srcPath = active.cachePath,
                                startMs = revStartMs,
                                durationMs = totalMs,
                                hasAudio = active.hasAudio,
                                outFile = outFile
                            )
                        } else {
                            val tmpDir = File(revDir, "chunks_$sig").apply {
                                deleteRecursively()
                                mkdirs()
                            }
                            try {
                                val chunkFiles = mutableListOf<File>()
                                var cursor = revStartMs
                                val endAt = revStartMs + totalMs
                                var idx = 0
                                while (cursor < endAt) {
                                    val dur = minOf(chunkMs, endAt - cursor)
                                    val chunkOut = File(tmpDir, String.format(Locale.US, "c_%04d.mp4", idx++))
                                    reverseSegmentToFile(
                                        srcPath = active.cachePath,
                                        startMs = cursor,
                                        durationMs = dur,
                                        hasAudio = active.hasAudio,
                                        outFile = chunkOut
                                    )
                                    chunkFiles += chunkOut
                                    cursor += dur
                                }
                                val listFile = File(tmpDir, "concat.txt")
                                listFile.writeText(chunkFiles.asReversed().joinToString("\n") {
                                    "file '${it.absolutePath.replace("'", "'\\''")}'"
                                })
                                val concatArgs = arrayOf(
                                    "-y", "-hide_banner", "-nostdin",
                                    "-f", "concat", "-safe", "0",
                                    "-i", listFile.absolutePath,
                                    "-c", "copy",
                                    outFile.absolutePath
                                )
                                val session = FFmpegKit.executeWithArguments(concatArgs)
                                if (!ReturnCode.isSuccess(session.returnCode) || !outFile.exists() || outFile.length() == 0L) {
                                    runCatching { outFile.delete() }
                                    error("Reverse concat failed.")
                                }
                            } finally {
                                runCatching { tmpDir.deleteRecursively() }
                            }
                        }
                        outFile.absolutePath to isTrimmedSegment
                    }
                }
            }

            result.onSuccess { (revPath, wasTrimmedSeg) ->
                val latest = _uiState.value.project
                val latestClip = latest?.clips?.firstOrNull { it.id == active.id }
                if (latest != null && latestClip != null) {
                    val newTrimStart = if (wasTrimmedSeg) {
                        0L
                    } else {
                        (latestClip.sourceDurationMs - latestClip.trimEndMs)
                            .coerceIn(0L, (latestClip.sourceDurationMs - 250L).coerceAtLeast(0L))
                    }
                    val newTrimEnd = if (wasTrimmedSeg) {
                        latestClip.trimmedSourceMs
                    } else {
                        (latestClip.sourceDurationMs - latestClip.trimStartMs)
                            .coerceIn(newTrimStart + 250L, latestClip.sourceDurationMs)
                    }
                    val revDurSec = (latestClip.effectiveDurationMs / 1000.0).coerceAtLeast(0.25)
                    val revKfs = latestClip.keyframes.mapValues { (_, list) ->
                        list.map { kf -> kf.copy(timeOffsetSec = (revDurSec - kf.timeOffsetSec).coerceIn(0.0, revDurSec)) }
                            .sortedBy { it.timeOffsetSec }
                    }
                    val groupId = latestClip.linkGroupId
                    val updatedProj = latest.copy(
                        clips = latest.clips.map {
                            if (it.id == latestClip.id) {
                                it.copy(
                                    isReversed = true,
                                    reversedCachePath = revPath,
                                    trimStartMs = newTrimStart,
                                    trimEndMs = newTrimEnd,
                                    keyframes = revKfs
                                )
                            } else it
                        },
                        audioTracks = if (groupId != null) {
                            latest.audioTracks.map { aud ->
                                if (aud.linkGroupId == groupId && !latest.isTrackLocked(aud.trackId)) {
                                    val audDurSec = (aud.trimmedDurationMs / 1000.0).coerceAtLeast(0.25)
                                    val audRevKfs = aud.keyframes.mapValues { (_, list) ->
                                        list.map { kf -> kf.copy(timeOffsetSec = (audDurSec - kf.timeOffsetSec).coerceIn(0.0, audDurSec)) }
                                            .sortedBy { it.timeOffsetSec }
                                    }
                                    aud.copy(
                                        isReversed = true,
                                        reversedCachePath = revPath,
                                        trimStartMs = newTrimStart.coerceIn(0L, (aud.durationMs - 250L).coerceAtLeast(0L)),
                                        trimEndMs = newTrimEnd.coerceIn(250L, aud.durationMs),
                                        keyframes = audRevKfs
                                    )
                                } else aud
                            }
                        } else latest.audioTracks
                    ).ensureTracksAndClamp()
                    commitProject(updatedProj, activeClipId = latestClip.id)
                    updatedProj.clips.firstOrNull { it.id == latestClip.id }?.let { updatedClip ->
                        _filmstrips.update { it - updatedClip.id }
                        loadClipVisuals(updatedClip)
                    }
                    if (groupId != null) {
                        updatedProj.audioTracks.firstOrNull { it.linkGroupId == groupId }?.let { updatedAud ->
                            loadAudioWaveform(updatedAud.id, updatedAud.effectivePlaybackPath, updatedAud.durationMs)
                        }
                    }
                    emit(EditorEvent.ShowMessage("Clip reversed"))
                }
            }.onFailure { err ->
                emit(EditorEvent.ShowMessage(err.message ?: "Unable to reverse clip."))
            }

            _uiState.update { it.copy(reversingClipIds = it.reversingClipIds - active.id) }
        }
    }

    fun setClipFades(fadeInMs: Long, fadeOutMs: Long, recordUndo: Boolean = false) {
        val active = _uiState.value.activeClip ?: return
        setClipFadesById(active.id, fadeInMs, fadeOutMs, recordUndo)
    }

    fun setClipFadesById(clipId: String, fadeInMs: Long, fadeOutMs: Long, recordUndo: Boolean = false) {
        val project = _uiState.value.project ?: return
        val clip = project.clips.firstOrNull { it.id == clipId } ?: return
        if (project.isTrackLocked(clip.trackId)) return
        val maxFade = (clip.effectiveDurationMs / 2L).coerceAtLeast(0L)
        updateClipById(clip.id, recordUndo) {
            it.copy(
                fadeInMs = fadeInMs.coerceIn(0L, maxFade),
                fadeOutMs = fadeOutMs.coerceIn(0L, maxFade)
            )
        }
    }

    fun setAudioFadesById(audioId: String, fadeInMs: Long, fadeOutMs: Long, recordUndo: Boolean = false) {
        val project = _uiState.value.project ?: return
        val audio = project.audioTracks.firstOrNull { it.id == audioId } ?: return
        if (project.isTrackLocked(audio.trackId)) return
        val maxFade = (audio.trimmedDurationMs / 2L).coerceAtLeast(0L)
        updateAudioTrack(audio.id, recordUndo) {
            it.copy(
                fadeInMs = fadeInMs.coerceIn(0L, maxFade),
                fadeOutMs = fadeOutMs.coerceIn(0L, maxFade)
            )
        }
    }

    fun resetActiveClipSpeed() {
        setClipSpeed(1f, recordUndo = true)
    }

    fun resetActiveClipColor() {
        val active = _uiState.value.activeClip ?: return
        val project = _uiState.value.project ?: return
        if (project.isTrackLocked(active.trackId)) return
        updateClipById(active.id, true) {
            val cleanedKfs = it.keyframes - setOf(
                AnimatableProperty.COLOR_BRIGHTNESS,
                AnimatableProperty.COLOR_CONTRAST,
                AnimatableProperty.COLOR_SATURATION
            )
            it.copy(colorGrade = EditorColorGrade(), keyframes = cleanedKfs)
        }
    }

    fun resetActiveClipAudio() {
        val active = _uiState.value.activeClip ?: return
        val project = _uiState.value.project ?: return
        if (project.isTrackLocked(active.trackId)) return
        val groupId = active.linkGroupId
        val nextClips = project.clips.map {
            if (it.id == active.id) it.copy(volume = 1f, muted = false, keyframes = it.keyframes - AnimatableProperty.AUDIO_VOLUME) else it
        }
        val nextAuds = if (groupId != null) {
            project.audioTracks.map {
                if (it.linkGroupId == groupId) it.copy(volume = 1f, muted = false, keyframes = it.keyframes - AnimatableProperty.AUDIO_VOLUME) else it
            }
        } else project.audioTracks
        commitProject(project.copy(clips = nextClips, audioTracks = nextAuds).ensureTracksAndClamp(), activeClipId = active.id)
    }

    fun resetActiveClipFades() {
        val active = _uiState.value.activeClip ?: return
        setClipFadesById(active.id, 0L, 0L, recordUndo = true)
    }

    fun resetActiveAudioSpeed() {
        setAudioSpeed(1f, recordUndo = true)
    }

    fun resetActiveAudioVolume() {
        val active = _uiState.value.activeAudioClip ?: return
        updateAudioTrack(active.id, recordUndo = true) {
            it.copy(volume = 1.0f, muted = false, duckUnderSpeech = false, keyframes = it.keyframes - AnimatableProperty.AUDIO_VOLUME)
        }
    }

    fun resetActiveAudioFades() {
        val active = _uiState.value.activeAudioClip ?: return
        setAudioFadesById(active.id, 0L, 0L, recordUndo = true)
    }

    fun resetActiveTextStyle() {
        val active = _uiState.value.activeText ?: return
        updateTextOverlay(active.id, recordUndo = true) {
            it.copy(
                fontKey = "nunito_sans",
                colorHex = 0xFFFFFFFFL,
                hasBackgroundPill = true,
                pillColorHex = 0xFF08080AL,
                pillOpacity = 0.75f,
                pillCornerRadiusFactor = 0.36f,
                pillPaddingHFactor = 0.55f,
                pillPaddingVFactor = 0.28f,
                animationStyle = TextAnimationStyle.NONE
            )
        }
    }

    fun rotateActiveClip90() {
        val active = _uiState.value.activeClip ?: return
        val project = _uiState.value.project ?: return
        if (project.isTrackLocked(active.trackId)) return
        updateClipById(active.id, true) { it.copy(rotationDeg = (it.rotationDeg + 90) % 360) }
    }

    fun toggleActiveFlipH() {
        val active = _uiState.value.activeClip ?: return
        val project = _uiState.value.project ?: return
        if (project.isTrackLocked(active.trackId)) return
        updateClipById(active.id, true) { it.copy(flipH = !it.flipH) }
    }

    fun toggleActiveFlipV() {
        val active = _uiState.value.activeClip ?: return
        val project = _uiState.value.project ?: return
        if (project.isTrackLocked(active.trackId)) return
        updateClipById(active.id, true) { it.copy(flipV = !it.flipV) }
    }

    fun toggleActiveFillAspectFrame() {
        val active = _uiState.value.activeClip ?: return
        val project = _uiState.value.project ?: return
        if (project.isTrackLocked(active.trackId)) return
        updateClipById(active.id, true) { clip ->
            val nextFill = !clip.fillAspectFrame
            clip.copy(
                fillAspectFrame = nextFill,
                offsetXFraction = if (nextFill) clip.offsetXFraction else clip.offsetXFraction,
                offsetYFraction = if (nextFill) clip.offsetYFraction else clip.offsetYFraction
            )
        }
    }

    fun setActiveOpacity(opacity: Float, recordUndo: Boolean = false) {
        val active = _uiState.value.activeClip ?: return
        val project = _uiState.value.project ?: return
        if (project.isTrackLocked(active.trackId)) return
        val clamped = opacity.coerceIn(0.0f, 1f)
        val localSec = currentLocalSecFor(active)
        val maxSec = (active.effectiveDurationMs / 1000.0).coerceAtLeast(0.25)
        updateClipById(active.id, recordUndo) { clip ->
            val existingKfs = clip.keyframes[AnimatableProperty.OPACITY]
            val nextKeyframes = if (!existingKfs.isNullOrEmpty()) {
                clip.keyframes + (AnimatableProperty.OPACITY to KeyframeInterpolator.upsertAt(
                    keyframes = existingKfs,
                    timeOffsetSec = localSec,
                    value = clamped,
                    maxTimeSec = maxSec
                ))
            } else clip.keyframes
            clip.copy(opacity = clamped, keyframes = nextKeyframes)
        }
    }

    fun updateActiveClipTransform(
        recordUndo: Boolean = false,
        transform: (EditorClip) -> EditorClip
    ) {
        val active = _uiState.value.activeClip ?: return
        val project = _uiState.value.project ?: return
        if (project.isTrackLocked(active.trackId)) return
        val localSec = currentLocalSecFor(active)
        val maxSec = (active.effectiveDurationMs / 1000.0).coerceAtLeast(0.25)
        updateClipById(active.id, recordUndo) { clip ->
            val evalBase = clip.copy(
                scale = clip.effectiveScaleAt(localSec),
                offsetXFraction = clip.effectivePositionXAt(localSec),
                offsetYFraction = clip.effectivePositionYAt(localSec),
                freeRotationDeg = clip.effectiveFreeRotationAt(localSec),
                opacity = clip.effectiveOpacityAt(localSec)
            )
            val next = transform(evalBase)
            var nextKfs = next.keyframes

            fun syncProp(prop: AnimatableProperty, prevVal: Float, newVal: Float) {
                val track = nextKfs[prop]
                if (!track.isNullOrEmpty() && abs(newVal - prevVal) > 0.0005f) {
                    val safeVal = if (prop == AnimatableProperty.SCALE) newVal.coerceIn(0.20f, 4.0f) else prop.clamp(newVal)
                    nextKfs = nextKfs + (prop to KeyframeInterpolator.upsertAt(
                        keyframes = track,
                        timeOffsetSec = localSec,
                        value = safeVal,
                        maxTimeSec = maxSec
                    ))
                }
            }

            syncProp(AnimatableProperty.SCALE, evalBase.scale, next.scale)
            syncProp(AnimatableProperty.POSITION_X, evalBase.offsetXFraction, next.offsetXFraction)
            syncProp(AnimatableProperty.POSITION_Y, evalBase.offsetYFraction, next.offsetYFraction)
            syncProp(AnimatableProperty.ROTATION, evalBase.freeRotationDeg, next.freeRotationDeg)
            syncProp(AnimatableProperty.OPACITY, evalBase.opacity, next.opacity)

            val hasScaleKfs = !nextKfs[AnimatableProperty.SCALE].isNullOrEmpty()
            val hasX = !nextKfs[AnimatableProperty.POSITION_X].isNullOrEmpty()
            val hasY = !nextKfs[AnimatableProperty.POSITION_Y].isNullOrEmpty()
            val hasRot = !nextKfs[AnimatableProperty.ROTATION].isNullOrEmpty()
            val hasOp = !nextKfs[AnimatableProperty.OPACITY].isNullOrEmpty()

            val resolvedEndScale = if (abs(next.scale - evalBase.scale) > 0.002f && next.endScale == evalBase.endScale) {
                null
            } else {
                next.endScale?.coerceIn(0.20f, 4.0f)
            }
            next.copy(
                offsetXFraction = (if (hasX) clip.offsetXFraction else next.offsetXFraction).coerceIn(-1f, 1f),
                offsetYFraction = (if (hasY) clip.offsetYFraction else next.offsetYFraction).coerceIn(-1f, 1f),
                scale = (if (hasScaleKfs) clip.scale else next.scale).coerceIn(0.20f, 4.0f),
                endScale = resolvedEndScale,
                freeRotationDeg = (if (hasRot) clip.freeRotationDeg else next.freeRotationDeg).coerceIn(-180f, 180f),
                opacity = (if (hasOp) clip.opacity else next.opacity).coerceIn(0.0f, 1f),
                keyframes = nextKfs
            )
        }
    }

    fun resetActiveClipTransform() {
        val active = _uiState.value.activeClip ?: return
        val project = _uiState.value.project ?: return
        if (project.isTrackLocked(active.trackId)) return
        updateClipById(active.id, true) {
            it.copy(
                offsetXFraction = 0f,
                offsetYFraction = 0f,
                scale = 1f,
                endScale = null,
                freeRotationDeg = 0f,
                rotationDeg = 0,
                flipH = false,
                flipV = false,
                opacity = 1f,
                fillAspectFrame = false,
                keyframes = it.keyframes - setOf(
                    AnimatableProperty.SCALE,
                    AnimatableProperty.POSITION_X,
                    AnimatableProperty.POSITION_Y,
                    AnimatableProperty.ROTATION,
                    AnimatableProperty.OPACITY
                )
            )
        }
    }

    fun updateActiveColorGrade(transform: (EditorColorGrade) -> EditorColorGrade, recordUndo: Boolean = false) {
        val active = _uiState.value.activeClip ?: return
        val project = _uiState.value.project ?: return
        if (project.isTrackLocked(active.trackId)) return
        val localSec = currentLocalSecFor(active)
        val maxSec = (active.effectiveDurationMs / 1000.0).coerceAtLeast(0.25)
        updateClipById(active.id, recordUndo) { clip ->
            val evalGrade = clip.effectiveColorGradeAt(localSec)
            val nextGrade = transform(evalGrade)
            var nextKfs = clip.keyframes

            fun syncColorProp(prop: AnimatableProperty, prevVal: Float, newVal: Float) {
                val track = nextKfs[prop]
                if (!track.isNullOrEmpty() && abs(newVal - prevVal) > 0.0005f) {
                    nextKfs = nextKfs + (prop to KeyframeInterpolator.upsertAt(
                        keyframes = track,
                        timeOffsetSec = localSec,
                        value = prop.clamp(newVal),
                        maxTimeSec = maxSec
                    ))
                }
            }

            syncColorProp(AnimatableProperty.COLOR_BRIGHTNESS, evalGrade.brightness, nextGrade.brightness)
            syncColorProp(AnimatableProperty.COLOR_CONTRAST, evalGrade.contrast, nextGrade.contrast)
            syncColorProp(AnimatableProperty.COLOR_SATURATION, evalGrade.saturation, nextGrade.saturation)

            val resolvedGrade = nextGrade.copy(
                brightness = if (!nextKfs[AnimatableProperty.COLOR_BRIGHTNESS].isNullOrEmpty()) clip.colorGrade.brightness else nextGrade.brightness,
                contrast = if (!nextKfs[AnimatableProperty.COLOR_CONTRAST].isNullOrEmpty()) clip.colorGrade.contrast else nextGrade.contrast,
                saturation = if (!nextKfs[AnimatableProperty.COLOR_SATURATION].isNullOrEmpty()) clip.colorGrade.saturation else nextGrade.saturation
            )
            clip.copy(colorGrade = resolvedGrade, keyframes = nextKfs)
        }
    }

    private fun currentLocalSecFor(clip: EditorClip): Double =
        ((_uiState.value.playheadMs - clip.timelineStartMs).coerceIn(0L, clip.effectiveDurationMs)) / 1000.0

    private fun currentLocalSecFor(audio: EditorAudioTrack): Double =
        ((_uiState.value.playheadMs - audio.startOffsetMs).coerceIn(0L, audio.trimmedDurationMs)) / 1000.0

    private fun currentLocalSecFor(text: EditorTextOverlay): Double =
        ((_uiState.value.playheadMs - text.startMs).coerceIn(0L, text.durationMs)) / 1000.0

    fun resolvePending4kImport(option: FourKDownscaleOption, applyToAll: Boolean = false) {
        pending4kDecision?.complete(option to applyToAll)
    }

    fun cancel4kTranscode() {
        MediaProcessor.cancelSession(active4kSessionId)
    }

    fun toggleKeyframeAtPlayhead(property: AnimatableProperty) {
        val state = _uiState.value
        val project = state.project ?: return
        val clip = state.activeClip
        if (clip != null && (property != AnimatableProperty.AUDIO_VOLUME || clip.hasAudio)) {
            if (project.isTrackLocked(clip.trackId)) {
                emit(EditorEvent.ShowMessage("Track is locked."))
                return
            }
            val localSec = currentLocalSecFor(clip)
            val maxSec = (clip.effectiveDurationMs / 1000.0).coerceAtLeast(0.25)
            val currentVal = when (property) {
                AnimatableProperty.SCALE -> clip.effectiveScaleAt(localSec)
                AnimatableProperty.POSITION_X -> clip.effectivePositionXAt(localSec)
                AnimatableProperty.POSITION_Y -> clip.effectivePositionYAt(localSec)
                AnimatableProperty.ROTATION -> clip.effectiveFreeRotationAt(localSec)
                AnimatableProperty.OPACITY -> clip.effectiveOpacityAt(localSec)
                AnimatableProperty.COLOR_BRIGHTNESS -> clip.effectiveColorGradeAt(localSec).brightness
                AnimatableProperty.COLOR_CONTRAST -> clip.effectiveColorGradeAt(localSec).contrast
                AnimatableProperty.COLOR_SATURATION -> clip.effectiveColorGradeAt(localSec).saturation
                AnimatableProperty.AUDIO_VOLUME -> clip.effectiveVolumeAt(localSec)
            }
            val updatedList = KeyframeInterpolator.toggleAt(
                keyframes = clip.keyframes[property].orEmpty(),
                timeOffsetSec = localSec,
                value = if (property == AnimatableProperty.SCALE) currentVal.coerceIn(0.20f, 4.0f) else property.clamp(currentVal),
                maxTimeSec = maxSec
            )
            val updatedClipKfs = if (updatedList.isEmpty()) clip.keyframes - property else clip.keyframes + (property to updatedList)
            val nextClips = project.clips.map { if (it.id == clip.id) it.copy(keyframes = updatedClipKfs) else it }
            val nextAudios = if (property == AnimatableProperty.AUDIO_VOLUME && clip.linkGroupId != null) {
                project.audioTracks.map { aud ->
                    if (aud.linkGroupId != clip.linkGroupId) aud else {
                        val audKfs = if (updatedList.isEmpty()) aud.keyframes - property else aud.keyframes + (property to updatedList)
                        aud.copy(keyframes = audKfs)
                    }
                }
            } else project.audioTracks
            commitProject(
                project.copy(clips = nextClips, audioTracks = nextAudios).ensureTracksAndClamp(),
                activeClipId = clip.id
            )
            return
        }

        val audio = state.activeAudioClip
        if (audio != null && property == AnimatableProperty.AUDIO_VOLUME) {
            if (project.isTrackLocked(audio.trackId)) {
                emit(EditorEvent.ShowMessage("Track is locked."))
                return
            }
            val localSec = currentLocalSecFor(audio)
            val maxSec = (audio.trimmedDurationMs / 1000.0).coerceAtLeast(0.25)
            val updatedList = KeyframeInterpolator.toggleAt(
                keyframes = audio.keyframes[property].orEmpty(),
                timeOffsetSec = localSec,
                value = property.clamp(audio.effectiveVolumeAt(localSec)),
                maxTimeSec = maxSec
            )
            val nextAudKfs = if (updatedList.isEmpty()) audio.keyframes - property else audio.keyframes + (property to updatedList)
            val nextAudios = project.audioTracks.map { if (it.id == audio.id) it.copy(keyframes = nextAudKfs) else it }
            commitProject(
                project.copy(audioTracks = nextAudios).ensureTracksAndClamp(),
                activeClipId = null,
                activeAudioClipId = audio.id
            )
            return
        }

        val text = state.activeText
        if (text != null && property in setOf(
                AnimatableProperty.SCALE,
                AnimatableProperty.POSITION_X,
                AnimatableProperty.POSITION_Y,
                AnimatableProperty.ROTATION,
                AnimatableProperty.OPACITY
            )
        ) {
            if (project.isTrackLocked(text.trackId)) {
                emit(EditorEvent.ShowMessage("Track is locked."))
                return
            }
            val localSec = currentLocalSecFor(text)
            val maxSec = (text.durationMs / 1000.0).coerceAtLeast(0.25)
            val currentVal = when (property) {
                AnimatableProperty.SCALE -> text.effectiveScaleAt(localSec)
                AnimatableProperty.POSITION_X -> text.effectivePositionXAt(localSec)
                AnimatableProperty.POSITION_Y -> text.effectivePositionYAt(localSec)
                AnimatableProperty.ROTATION -> text.effectiveRotationAt(localSec)
                AnimatableProperty.OPACITY -> text.effectiveOpacityAt(localSec)
                else -> return
            }
            val updatedList = KeyframeInterpolator.toggleAt(
                keyframes = text.keyframes[property].orEmpty(),
                timeOffsetSec = localSec,
                value = currentVal,
                maxTimeSec = maxSec
            )
            val nextKfs = if (updatedList.isEmpty()) text.keyframes - property else text.keyframes + (property to updatedList)
            val nextTexts = project.textOverlays.map { if (it.id == text.id) it.copy(keyframes = nextKfs) else it }
            commitProject(
                project.copy(textOverlays = nextTexts).ensureTracksAndClamp(),
                activeClipId = null,
                activeAudioClipId = null,
                activeTextId = text.id
            )
        }
    }

    fun setKeyframeEasingAtPlayhead(property: AnimatableProperty, easing: EasingType) {
        val state = _uiState.value
        val project = state.project ?: return
        val clip = state.activeClip
        if (clip != null && !project.isTrackLocked(clip.trackId)) {
            val localSec = currentLocalSecFor(clip)
            val existing = clip.keyframes[property].orEmpty()
            val updatedList = KeyframeInterpolator.updateEasingNear(existing, localSec, easing)
            if (updatedList != existing) {
                val nextClips = project.clips.map {
                    if (it.id == clip.id) it.copy(keyframes = it.keyframes + (property to updatedList)) else it
                }
                commitProject(project.copy(clips = nextClips).ensureTracksAndClamp(), activeClipId = clip.id)
            }
            return
        }
        val audio = state.activeAudioClip
        if (audio != null && property == AnimatableProperty.AUDIO_VOLUME && !project.isTrackLocked(audio.trackId)) {
            val localSec = currentLocalSecFor(audio)
            val existing = audio.keyframes[property].orEmpty()
            val updatedList = KeyframeInterpolator.updateEasingNear(existing, localSec, easing)
            if (updatedList != existing) {
                val nextAuds = project.audioTracks.map {
                    if (it.id == audio.id) it.copy(keyframes = it.keyframes + (property to updatedList)) else it
                }
                commitProject(
                    project.copy(audioTracks = nextAuds).ensureTracksAndClamp(),
                    activeClipId = null,
                    activeAudioClipId = audio.id
                )
            }
            return
        }
        val text = state.activeText
        if (text != null && !project.isTrackLocked(text.trackId)) {
            val localSec = currentLocalSecFor(text)
            val existing = text.keyframes[property].orEmpty()
            val updatedList = KeyframeInterpolator.updateEasingNear(existing, localSec, easing)
            if (updatedList != existing) {
                val nextTexts = project.textOverlays.map {
                    if (it.id == text.id) it.copy(keyframes = it.keyframes + (property to updatedList)) else it
                }
                commitProject(
                    project.copy(textOverlays = nextTexts).ensureTracksAndClamp(),
                    activeClipId = null,
                    activeAudioClipId = null,
                    activeTextId = text.id
                )
            }
        }
    }

    fun moveKeyframe(
        property: AnimatableProperty,
        oldOffsetSec: Double,
        newOffsetSec: Double,
        recordUndo: Boolean
    ) {
        val state = _uiState.value
        val project = state.project ?: return
        val tol = KeyframeInterpolator.MATCH_TOLERANCE_SEC

        fun shiftMap(
            map: Map<AnimatableProperty, List<Keyframe>>,
            maxDurSec: Double
        ): Map<AnimatableProperty, List<Keyframe>> {
            val list = map[property].orEmpty()
            val idx = list.indexOfFirst { abs(it.timeOffsetSec - oldOffsetSec) <= tol }
            if (idx < 0) return map
            val clampedNew = newOffsetSec.coerceIn(0.0, maxDurSec.coerceAtLeast(0.1))
            val updated = list.toMutableList().also {
                it[idx] = it[idx].copy(timeOffsetSec = clampedNew)
            }.sortedBy { it.timeOffsetSec }
            return map + (property to updated)
        }

        val clip = state.activeClip
        if (clip != null && !project.isTrackLocked(clip.trackId)) {
            val maxSec = clip.effectiveDurationMs / 1000.0
            val nextMap = shiftMap(clip.keyframes, maxSec)
            if (nextMap != clip.keyframes || recordUndo) {
                val nextProj = project.copy(
                    clips = project.clips.map { if (it.id == clip.id) it.copy(keyframes = nextMap) else it }
                )
                if (recordUndo) {
                    commitProject(nextProj, activeClipId = clip.id)
                } else {
                    _uiState.update { it.copy(project = nextProj, hasUnsavedChanges = true) }
                }
            }
            return
        }
        val audio = state.activeAudioClip
        if (audio != null && !project.isTrackLocked(audio.trackId)) {
            val maxSec = audio.trimmedDurationMs / 1000.0
            val nextMap = shiftMap(audio.keyframes, maxSec)
            if (nextMap != audio.keyframes || recordUndo) {
                val nextProj = project.copy(
                    audioTracks = project.audioTracks.map { if (it.id == audio.id) it.copy(keyframes = nextMap) else it }
                )
                if (recordUndo) {
                    commitProject(nextProj, activeClipId = null, activeAudioClipId = audio.id)
                } else {
                    _uiState.update { it.copy(project = nextProj, hasUnsavedChanges = true) }
                }
            }
            return
        }
        val text = state.activeText
        if (text != null && !project.isTrackLocked(text.trackId)) {
            val maxSec = text.durationMs / 1000.0
            val nextMap = shiftMap(text.keyframes, maxSec)
            if (nextMap != text.keyframes || recordUndo) {
                val nextProj = project.copy(
                    textOverlays = project.textOverlays.map { if (it.id == text.id) it.copy(keyframes = nextMap) else it }
                )
                if (recordUndo) {
                    commitProject(nextProj, activeClipId = null, activeAudioClipId = null, activeTextId = text.id)
                } else {
                    _uiState.update { it.copy(project = nextProj, hasUnsavedChanges = true) }
                }
            }
        }
    }

    fun clearKeyframes(property: AnimatableProperty?) {
        val state = _uiState.value
        val project = state.project ?: return

        fun clearMap(map: Map<AnimatableProperty, List<Keyframe>>): Map<AnimatableProperty, List<Keyframe>> =
            if (property == null) emptyMap() else map - property

        val clip = state.activeClip
        if (clip != null && !project.isTrackLocked(clip.trackId) && clip.keyframes.isNotEmpty()) {
            val nextClips = project.clips.map {
                if (it.id == clip.id) it.copy(keyframes = clearMap(it.keyframes)) else it
            }
            commitProject(project.copy(clips = nextClips), activeClipId = clip.id)
            emit(EditorEvent.ShowMessage(if (property == null) "Cleared all keyframes" else "Cleared ${property.label} keyframes"))
            return
        }
        val audio = state.activeAudioClip
        if (audio != null && !project.isTrackLocked(audio.trackId) && audio.keyframes.isNotEmpty()) {
            val nextAuds = project.audioTracks.map {
                if (it.id == audio.id) it.copy(keyframes = clearMap(it.keyframes)) else it
            }
            commitProject(project.copy(audioTracks = nextAuds), activeClipId = null, activeAudioClipId = audio.id)
            emit(EditorEvent.ShowMessage(if (property == null) "Cleared all keyframes" else "Cleared ${property.label} keyframes"))
            return
        }
        val text = state.activeText
        if (text != null && !project.isTrackLocked(text.trackId) && text.keyframes.isNotEmpty()) {
            val nextTexts = project.textOverlays.map {
                if (it.id == text.id) it.copy(keyframes = clearMap(it.keyframes)) else it
            }
            commitProject(project.copy(textOverlays = nextTexts), activeClipId = null, activeAudioClipId = null, activeTextId = text.id)
            emit(EditorEvent.ShowMessage(if (property == null) "Cleared all keyframes" else "Cleared ${property.label} keyframes"))
        }
    }

    fun jumpToAdjacentKeyframe(isNext: Boolean, property: AnimatableProperty? = null) {
        val state = _uiState.value
        val clip = state.activeClip
        if (clip != null) {
            val localSec = currentLocalSecFor(clip)
            val times = if (property != null) {
                clip.keyframes[property].orEmpty().map { it.timeOffsetSec }
            } else {
                KeyframeInterpolator.allUniqueTimestampsSec(clip.keyframes)
            }
            val targetSec = if (isNext) {
                times.filter { it > localSec + KeyframeInterpolator.MATCH_TOLERANCE_SEC }.minOrNull()
            } else {
                times.filter { it < localSec - KeyframeInterpolator.MATCH_TOLERANCE_SEC }.maxOrNull()
            } ?: return
            setPlayheadMs(clip.timelineStartMs + (targetSec * 1000.0).roundToLong())
            return
        }
        val audio = state.activeAudioClip
        if (audio != null) {
            val localSec = currentLocalSecFor(audio)
            val times = if (property != null) {
                audio.keyframes[property].orEmpty().map { it.timeOffsetSec }
            } else {
                KeyframeInterpolator.allUniqueTimestampsSec(audio.keyframes)
            }
            val targetSec = if (isNext) {
                times.filter { it > localSec + KeyframeInterpolator.MATCH_TOLERANCE_SEC }.minOrNull()
            } else {
                times.filter { it < localSec - KeyframeInterpolator.MATCH_TOLERANCE_SEC }.maxOrNull()
            } ?: return
            setPlayheadMs(audio.startOffsetMs + (targetSec * 1000.0).roundToLong())
            return
        }
        val text = state.activeText ?: return
        val localSec = currentLocalSecFor(text)
        val times = if (property != null) {
            text.keyframes[property].orEmpty().map { it.timeOffsetSec }
        } else {
            KeyframeInterpolator.allUniqueTimestampsSec(text.keyframes)
        }
        val targetSec = if (isNext) {
            times.filter { it > localSec + KeyframeInterpolator.MATCH_TOLERANCE_SEC }.minOrNull()
        } else {
            times.filter { it < localSec - KeyframeInterpolator.MATCH_TOLERANCE_SEC }.maxOrNull()
        } ?: return
        setPlayheadMs(text.startMs + (targetSec * 1000.0).roundToLong())
    }

    fun seekToClipRelativeSec(timelineStartMs: Long, localSec: Double) {
        setPlayheadMs(timelineStartMs + (localSec.coerceAtLeast(0.0) * 1000.0).roundToLong())
    }

    fun applyColorPreset(preset: EditorColorGrade) {
        val active = _uiState.value.activeClip ?: return
        val project = _uiState.value.project ?: return
        if (project.isTrackLocked(active.trackId)) return
        updateClipById(active.id, true) { it.copy(colorGrade = preset) }
    }

    fun applyColorGradeToAllClips() {
        flushContinuousEditIfNeeded()
        val active = _uiState.value.activeClip ?: return
        val project = _uiState.value.project ?: return
        val targetGrade = active.colorGrade
        var updatedAny = false
        val updated = project.clips.map { clip ->
            if (!project.isTrackLocked(clip.trackId) && clip.id != active.id) {
                updatedAny = true
                clip.copy(colorGrade = targetGrade)
            } else {
                clip
            }
        }
        if (updatedAny) {
            commitProject(project.copy(clips = updated), activeClipId = active.id)
        }
        emit(EditorEvent.ShowMessage("Applied adjustments to all clips"))
    }

    fun resetActiveTextTransform() {
        val active = _uiState.value.activeText ?: return
        val project = _uiState.value.project ?: return
        if (project.isTrackLocked(active.trackId)) return
        updateTextOverlay(active.id, recordUndo = true) {
            it.copy(
                normalizedX = 0.5f,
                normalizedY = 0.78f,
                scale = 1f,
                rotationDeg = 0f,
                opacity = 1f,
                keyframes = emptyMap()
            )
        }
    }

    fun addTextOverlay(text: String, targetTrackId: String? = null) {
        val clean = text.trim()
        if (clean.isBlank()) return
        val project = _uiState.value.project ?: return
        val trackId = targetTrackId
            ?: project.textTracks.firstOrNull()?.id
            ?: EditorTextOverlay.DEFAULT_TEXT_TRACK_ID
        if (project.isTrackLocked(trackId)) {
            emit(EditorEvent.ShowMessage("Text track is locked."))
            return
        }
        val start = _uiState.value.playheadMs.coerceAtLeast(0L)
        val desiredEnd = start + 3_000L
        val intervals = project.textOverlays
            .filter { it.trackId == trackId }
            .map { it.startMs to it.endMs }
        val resolvedStart = resolveNonOverlappingStart(intervals, start, desiredEnd - start)
        val overlay = EditorTextOverlay(
            trackId = trackId,
            text = clean,
            startMs = resolvedStart,
            endMs = resolvedStart + 3_000L
        )
        commitProject(
            project.copy(textOverlays = project.textOverlays + overlay).ensureTracksAndClamp(),
            activeClipId = null,
            activeAudioClipId = null,
            activeTextId = overlay.id,
            selectedTimelineKeys = setOf(timelineItemKey(EditorTrackType.TEXT, overlay.id))
        )
        _uiState.update {
            it.copy(
                activeTextId = overlay.id,
                activeAudioClipId = null,
                activeClipId = null,
                selectedTimelineKeys = setOf(timelineItemKey(EditorTrackType.TEXT, overlay.id)),
                activeTool = if (it.isToolSheetExpanded) EditorToolTab.TEXT else null,
                activeSheet = if (it.isToolSheetExpanded) EditorSheetType.TEXT_STYLE else null
            )
        }
    }

    fun importSrt(uri: Uri) {
        val project = _uiState.value.project ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingMedia = true) }
            val app = getApplication<Application>()
            runCatching {
                val raw = withContext(Dispatchers.IO) {
                    app.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                        ?: error("Unable to open subtitle file.")
                }
                val cues = SrtParser.parse(raw)
                if (cues.isEmpty()) error("No valid subtitle cues found in file.")
                cues
            }.onSuccess { cues ->
                val latest = _uiState.value.project ?: project
                val hasSubTrack = latest.tracks.any { it.id == EditorTextOverlay.DEFAULT_SUBTITLE_TRACK_ID }
                val tracksWithSub = if (hasSubTrack) {
                    latest.tracks
                } else {
                    val nextTextOrder = maxOf((latest.textTracks.maxOfOrNull { it.orderIndex } ?: 0) + 10, 100)
                    latest.tracks + EditorTrack(
                        id = EditorTextOverlay.DEFAULT_SUBTITLE_TRACK_ID,
                        type = EditorTrackType.TEXT,
                        name = "SUB",
                        orderIndex = nextTextOrder
                    )
                }
                val overlays = SrtParser.toOverlays(cues, trackId = EditorTextOverlay.DEFAULT_SUBTITLE_TRACK_ID)
                val minStart = overlays.minOf { it.startMs }
                val maxEnd = overlays.maxOf { it.endMs }
                val keptTexts = latest.textOverlays.filterNot {
                    it.trackId == EditorTextOverlay.DEFAULT_SUBTITLE_TRACK_ID &&
                        it.startMs < maxEnd && it.endMs > minStart
                }
                commitProject(
                    latest.copy(
                        tracks = tracksWithSub,
                        textOverlays = (keptTexts + overlays).sortedBy { it.startMs }
                    ).ensureTracksAndClamp(),
                    activeClipId = null,
                    activeAudioClipId = null,
                    activeTextId = overlays.firstOrNull()?.id
                )
                _uiState.update {
                    it.copy(
                        activeTool = if (it.isToolSheetExpanded) EditorToolTab.TEXT else null,
                        activeSheet = if (it.isToolSheetExpanded) EditorSheetType.TEXT_STYLE else null,
                        playheadMs = overlays.firstOrNull()?.startMs ?: it.playheadMs
                    )
                }
                val videoClips = latest.clips.filter { !it.isImage }
                val singleUneditedClip = videoClips.singleOrNull()?.takeIf {
                    it.trimStartMs == 0L && abs(it.speed - 1f) < 0.01f
                }
                if (singleUneditedClip != null) {
                    withContext(Dispatchers.IO) {
                        val sig = AiTranscriptCache.computeMediaSignature(
                            singleUneditedClip.effectivePlaybackPath,
                            singleUneditedClip.sourceDurationMs
                        )
                        AiTranscriptCache.saveCachedSrtCues(app, sig, cues)
                    }
                    refreshCachedAiSrtInfo(singleUneditedClip)
                }
                emit(EditorEvent.ShowMessage("Imported ${overlays.size} subtitles"))
            }.onFailure { err ->
                emit(EditorEvent.ShowMessage(err.message ?: "Failed to import SRT file."))
            }
            _uiState.update { it.copy(isLoadingMedia = false) }
        }
    }

    fun applyStyleToAllSubtitles(sourceOverlayId: String) {
        val project = _uiState.value.project ?: return
        val src = project.textOverlays.firstOrNull { it.id == sourceOverlayId } ?: return
        val srcDurSec = (src.durationMs / 1000.0).coerceAtLeast(0.1)
        val updated = project.textOverlays.map { ov ->
            if (ov.isSubtitle || ov.trackId == EditorTextOverlay.DEFAULT_SUBTITLE_TRACK_ID) {
                val targetDurSec = (ov.durationMs / 1000.0).coerceAtLeast(0.1)
                val scaledKeyframes = if (src.keyframes.isEmpty()) {
                    emptyMap()
                } else {
                    src.keyframes.mapValues { (_, kfs) ->
                        kfs.map { kf ->
                            val frac = (kf.timeOffsetSec / srcDurSec).coerceIn(0.0, 1.0)
                            val remappedSec = kotlin.math.round((frac * targetDurSec) * 1000.0) / 1000.0
                            kf.copy(
                                id = java.util.UUID.randomUUID().toString(),
                                timeOffsetSec = remappedSec.coerceIn(0.0, targetDurSec)
                            )
                        }
                    }
                }
                ov.copy(
                    normalizedX = src.normalizedX,
                    normalizedY = src.normalizedY,
                    scale = src.scale,
                    rotationDeg = src.rotationDeg,
                    fontSizeSp = src.fontSizeSp,
                    fontKey = src.fontKey,
                    colorHex = src.colorHex,
                    hasBackgroundPill = src.hasBackgroundPill,
                    pillColorHex = src.pillColorHex,
                    pillOpacity = src.pillOpacity,
                    pillCornerRadiusFactor = src.pillCornerRadiusFactor,
                    pillPaddingHFactor = src.pillPaddingHFactor,
                    pillPaddingVFactor = src.pillPaddingVFactor,
                    animationStyle = src.animationStyle,
                    keyframes = scaledKeyframes
                )
            } else ov
        }
        commitProject(
            project.copy(textOverlays = updated).ensureTracksAndClamp(),
            activeClipId = null,
            activeAudioClipId = null,
            activeTextId = sourceOverlayId
        )
        emit(EditorEvent.ShowMessage("Applied subtitle style to all cues"))
    }

    fun updateTextOverlay(id: String, recordUndo: Boolean = false, transform: (EditorTextOverlay) -> EditorTextOverlay) {
        val project = _uiState.value.project ?: return
        val target = project.textOverlays.firstOrNull { it.id == id } ?: return
        if (project.isTrackLocked(target.trackId)) return
        if (!recordUndo) captureContinuousBaselineIfNeeded(project)
        val updated = project.textOverlays.map { prev ->
            if (prev.id != id) {
                prev
            } else {
                val rawNext = transform(prev)
                if (rawNext.keyframes.isEmpty() || rawNext.keyframes != prev.keyframes) {
                    rawNext
                } else {
                    val localSec = ((_uiState.value.playheadMs - rawNext.startMs).coerceIn(0L, rawNext.durationMs)) / 1000.0
                    val maxSec = (rawNext.durationMs / 1000.0).coerceAtLeast(0.25)
                    var nextKfs = rawNext.keyframes
                    var restoredBase = rawNext
                    fun syncProp(prop: AnimatableProperty, changed: Boolean, newVal: Float, restoreBase: EditorTextOverlay.() -> EditorTextOverlay) {
                        if (!changed) return
                        val track = nextKfs[prop]
                        if (!track.isNullOrEmpty()) {
                            nextKfs = nextKfs + (prop to KeyframeInterpolator.upsertAt(track, localSec, newVal, maxTimeSec = maxSec))
                            restoredBase = restoredBase.restoreBase()
                        }
                    }
                    syncProp(AnimatableProperty.POSITION_X, abs(rawNext.normalizedX - prev.normalizedX) > 1e-4f, rawNext.normalizedX.coerceIn(0.08f, 0.92f)) { copy(normalizedX = prev.normalizedX) }
                    syncProp(AnimatableProperty.POSITION_Y, abs(rawNext.normalizedY - prev.normalizedY) > 1e-4f, rawNext.normalizedY.coerceIn(0.08f, 0.92f)) { copy(normalizedY = prev.normalizedY) }
                    syncProp(AnimatableProperty.SCALE, abs(rawNext.scale - prev.scale) > 1e-4f, rawNext.scale.coerceIn(0.4f, 3.0f)) { copy(scale = prev.scale) }
                    syncProp(AnimatableProperty.ROTATION, abs(rawNext.rotationDeg - prev.rotationDeg) > 1e-3f, rawNext.rotationDeg.coerceIn(-180f, 180f)) { copy(rotationDeg = prev.rotationDeg) }
                    syncProp(AnimatableProperty.OPACITY, abs(rawNext.opacity - prev.opacity) > 1e-4f, rawNext.opacity.coerceIn(0f, 1f)) { copy(opacity = prev.opacity) }
                    restoredBase.copy(keyframes = nextKfs)
                }
            }
        }
        val newProj = project.copy(textOverlays = updated, updatedAtMs = System.currentTimeMillis()).ensureTracksAndClamp()
        if (recordUndo) {
            commitProject(newProj, activeTextId = id)
        } else {
            _uiState.update {
                it.copy(
                    project = newProj,
                    hasUnsavedChanges = newProj != lastSavedProject
                )
            }
        }
    }

    fun moveTextOverlay(
        id: String,
        targetTrackId: String,
        requestedStartMs: Long,
        newDurationMs: Long? = null,
        recordUndo: Boolean = false
    ) {
        val project = _uiState.value.project ?: return
        val target = project.textOverlays.firstOrNull { it.id == id } ?: return
        if (project.isTrackLocked(target.trackId) || project.isTrackLocked(targetTrackId)) return
        val track = project.textTracks.firstOrNull { it.id == targetTrackId } ?: return
        val span = (newDurationMs ?: target.durationMs).coerceAtLeast(250L)
        val intervals = project.textOverlays
            .filter { it.trackId == track.id && it.id != id }
            .map { it.startMs to it.endMs }
        val safeStart = resolveNonOverlappingStart(intervals, requestedStartMs.coerceAtLeast(0L), span)
        updateTextOverlay(id, recordUndo) {
            it.copy(trackId = track.id, startMs = safeStart, endMs = safeStart + span)
        }
    }

    fun trimTextByDelta(id: String, isLeft: Boolean, deltaMs: Long) {
        val project = _uiState.value.project ?: return
        val ov = project.textOverlays.firstOrNull { it.id == id } ?: return
        if (project.isTrackLocked(ov.trackId)) return
        val others = project.textOverlays.filter { it.trackId == ov.trackId && it.id != ov.id }
        if (isLeft) {
            val maxStart = (ov.endMs - 250L).coerceAtLeast(0L)
            val prevEnd = (others.filter { it.endMs <= ov.startMs }.maxOfOrNull { it.endMs } ?: 0L)
                .coerceAtMost(maxStart)
            val nextStart = (ov.startMs + deltaMs).coerceIn(prevEnd, maxStart)
            updateTextOverlay(id, false) { it.copy(startMs = nextStart) }
        } else {
            val minEnd = ov.startMs + 250L
            val nextStart = others.filter { it.startMs >= ov.endMs }.minOfOrNull { it.startMs }
            val maxEnd = (nextStart ?: Long.MAX_VALUE).coerceAtLeast(minEnd)
            val nextEnd = (ov.endMs + deltaMs).coerceIn(minEnd, maxEnd)
            updateTextOverlay(id, false) { it.copy(endMs = nextEnd) }
        }
    }

    fun duplicateTextOverlay(id: String) {
        val project = _uiState.value.project ?: return
        val target = project.textOverlays.firstOrNull { it.id == id } ?: return
        if (project.isTrackLocked(target.trackId)) return
        val span = target.durationMs
        val intervals = project.textOverlays
            .filter { it.trackId == target.trackId }
            .map { it.startMs to it.endMs }
        val nextStart = resolveNonOverlappingStart(intervals, target.endMs, span)
        val clone = target.copy(
            id = UUID.randomUUID().toString(),
            startMs = nextStart,
            endMs = nextStart + span
        )
        commitProject(
            project.copy(textOverlays = project.textOverlays + clone).ensureTracksAndClamp(),
            activeClipId = null,
            activeAudioClipId = null,
            activeTextId = clone.id,
            selectedTimelineKeys = setOf(timelineItemKey(EditorTrackType.TEXT, clone.id))
        )
    }

    fun deleteTextOverlay(id: String) {
        val project = _uiState.value.project ?: return
        val target = project.textOverlays.firstOrNull { it.id == id } ?: return
        if (project.isTrackLocked(target.trackId)) return
        val updated = project.textOverlays.filterNot { it.id == id }
        val wasActive = _uiState.value.activeTextId == id
        val remainingKeys = _uiState.value.selectedTimelineKeys - timelineItemKey(EditorTrackType.TEXT, id)
        commitProject(
            project.copy(textOverlays = updated).ensureTracksAndClamp(),
            activeTextId = if (wasActive) null else _uiState.value.activeTextId,
            selectedTimelineKeys = remainingKeys
        )
        if (wasActive) {
            _uiState.update { it.copy(activeTool = null, activeSheet = null, isToolSheetExpanded = false) }
        }
    }

    fun updateAudioTrack(id: String, recordUndo: Boolean = false, transform: (EditorAudioTrack) -> EditorAudioTrack) {
        val project = _uiState.value.project ?: return
        val existing = project.audioTracks.firstOrNull { it.id == id } ?: return
        if (project.isTrackLocked(existing.trackId)) return
        if (!recordUndo) captureContinuousBaselineIfNeeded(project)
        val localSec = currentLocalSecFor(existing)
        val maxSec = (existing.trimmedDurationMs / 1000.0).coerceAtLeast(0.25)
        val updated = project.audioTracks.map { tr ->
            if (tr.id != id) return@map tr
            val evalBase = tr.copy(volume = tr.effectiveVolumeAt(localSec))
            val next = transform(evalBase)
            val volKfs = next.keyframes[AnimatableProperty.AUDIO_VOLUME]
            if (!volKfs.isNullOrEmpty() && abs(next.volume - evalBase.volume) > 0.0005f) {
                next.copy(
                    volume = tr.volume,
                    keyframes = next.keyframes + (AnimatableProperty.AUDIO_VOLUME to KeyframeInterpolator.upsertAt(
                        keyframes = volKfs,
                        timeOffsetSec = localSec,
                        value = AnimatableProperty.AUDIO_VOLUME.clamp(next.volume),
                        maxTimeSec = maxSec
                    ))
                )
            } else {
                next
            }
        }
        val newProj = project.copy(audioTracks = updated, updatedAtMs = System.currentTimeMillis()).ensureTracksAndClamp()
        if (recordUndo) {
            commitProject(newProj, activeClipId = null, activeAudioClipId = id)
        } else {
            _uiState.update {
                it.copy(
                    project = newProj,
                    hasUnsavedChanges = newProj != lastSavedProject
                )
            }
        }
    }

    fun trimAudioClipByDelta(id: String, isLeft: Boolean, deltaMs: Long) {
        val project = _uiState.value.project ?: return
        val track = project.audioTracks.firstOrNull { it.id == id } ?: return
        if (project.isTrackLocked(track.trackId)) return
        if (isLeft) {
            val nextStart = (track.trimStartMs + deltaMs).coerceIn(0L, track.trimEndMs - 250L)
            trimAudioClip(id, nextStart, track.trimEndMs, recordUndo = false)
        } else {
            val nextEnd = (track.trimEndMs + deltaMs).coerceIn(track.trimStartMs + 250L, track.durationMs)
            trimAudioClip(id, track.trimStartMs, nextEnd, recordUndo = false)
        }
    }

    fun resetAudioClipTrim(id: String) {
        val project = _uiState.value.project ?: return
        val track = project.audioTracks.firstOrNull { it.id == id } ?: return
        if (project.isTrackLocked(track.trackId)) return
        val others = project.audioTracks.filter { it.trackId == track.trackId && it.id != track.id }
        val nextStart = others
            .filter { it.startOffsetMs >= track.timelineEndMs }
            .minOfOrNull { it.startOffsetMs }
        val fullEff = (track.durationMs / track.speed.coerceIn(0.25f, 4f)).toLong()
        val allowedEnd = if (nextStart != null && track.startOffsetMs + fullEff > nextStart) {
            val allowedEff = (nextStart - track.startOffsetMs).coerceAtLeast(250L)
            (allowedEff * track.speed).toLong().coerceIn(250L, track.durationMs)
        } else track.durationMs
        val groupId = track.linkGroupId
        val nextProject = project.copy(
            audioTracks = project.audioTracks.map { if (it.id == id) it.copy(trimStartMs = 0L, trimEndMs = allowedEnd) else it },
            clips = if (groupId != null) {
                project.clips.map { c ->
                    if (c.linkGroupId == groupId && !c.isImage && !project.isTrackLocked(c.trackId)) {
                        c.copy(trimStartMs = 0L, trimEndMs = allowedEnd.coerceIn(250L, c.sourceDurationMs))
                    } else c
                }
            } else project.clips
        )
        commitProject(nextProject, activeClipId = null, activeAudioClipId = id)
    }

    fun trimAudioClip(
        id: String,
        newTrimStartMs: Long,
        newTrimEndMs: Long,
        recordUndo: Boolean = false
    ) {
        val project = _uiState.value.project ?: return
        val track = project.audioTracks.firstOrNull { it.id == id } ?: return
        if (project.isTrackLocked(track.trackId)) return

        val maxDur = track.durationMs.coerceAtLeast(250L)
        val clampedStart = newTrimStartMs.coerceIn(0L, (maxDur - 250L).coerceAtLeast(0L))
        var clampedEnd = newTrimEndMs.coerceIn(clampedStart + 250L, maxDur)

        val rightTrimming = abs(newTrimEndMs - track.trimEndMs) >= abs(newTrimStartMs - track.trimStartMs)
        val others = project.audioTracks.filter { it.trackId == track.trackId && it.id != track.id }
        val speed = track.speed.coerceIn(0.25f, 4f)
        val newEff = ((clampedEnd - clampedStart).coerceAtLeast(250L) / speed).toLong().coerceAtLeast(250L)

        val nextOffset = if (rightTrimming) {
            val nextStart = others
                .filter { it.startOffsetMs >= track.timelineEndMs }
                .minOfOrNull { it.startOffsetMs }
            if (nextStart != null && track.startOffsetMs + newEff > nextStart) {
                val allowedEff = (nextStart - track.startOffsetMs).coerceAtLeast(250L)
                val allowedSource = (allowedEff * speed).toLong().coerceAtLeast(250L)
                clampedEnd = (clampedStart + allowedSource).coerceIn(clampedStart + 250L, maxDur)
            }
            track.startOffsetMs
        } else {
            val anchorEnd = track.timelineEndMs
            val prevEnd = others
                .filter { it.timelineEndMs <= track.startOffsetMs }
                .maxOfOrNull { it.timelineEndMs } ?: 0L
            (anchorEnd - newEff).coerceAtLeast(prevEnd)
        }

        val finalTrimStart = if (!rightTrimming) {
            val actualEff = (track.timelineEndMs - nextOffset).coerceAtLeast(250L)
            val actualSpan = (actualEff * speed).toLong().coerceAtLeast(250L)
            (clampedEnd - actualSpan).coerceIn(0L, clampedEnd - 250L)
        } else clampedStart
        val finalOffset = if (rightTrimming) track.startOffsetMs else nextOffset
        val groupId = track.linkGroupId

        if (!recordUndo) captureContinuousBaselineIfNeeded(project)
        val updatedAudios = project.audioTracks.map {
            if (it.id == id) it.copy(trimStartMs = finalTrimStart, trimEndMs = clampedEnd, startOffsetMs = finalOffset) else it
        }
        val updatedClips = if (groupId != null) {
            project.clips.map { c ->
                if (c.linkGroupId == groupId && !c.isImage && !project.isTrackLocked(c.trackId)) {
                    c.copy(
                        trimStartMs = finalTrimStart.coerceIn(0L, (c.sourceDurationMs - 250L).coerceAtLeast(0L)),
                        trimEndMs = clampedEnd.coerceIn(250L, c.sourceDurationMs),
                        timelineStartMs = finalOffset
                    )
                } else c
            }
        } else project.clips

        val nextProj = project.copy(
            audioTracks = updatedAudios,
            clips = updatedClips,
            updatedAtMs = System.currentTimeMillis()
        ).ensureTracksAndClamp()

        if (recordUndo) {
            commitProject(nextProj, activeClipId = null, activeAudioClipId = id)
        } else {
            _uiState.update {
                it.copy(
                    project = nextProj,
                    playheadMs = it.playheadMs.coerceIn(0L, nextProj.totalDurationMs),
                    hasUnsavedChanges = nextProj != lastSavedProject
                )
            }
        }
    }

    fun moveAudioClip(
        id: String,
        targetTrackId: String,
        requestedStartMs: Long,
        recordUndo: Boolean = false
    ) {
        val project = _uiState.value.project ?: return
        val audio = project.audioTracks.firstOrNull { it.id == id } ?: return
        if (project.isTrackLocked(audio.trackId) || project.isTrackLocked(targetTrackId)) return
        val track = project.audioTimelineTracks.firstOrNull { it.id == targetTrackId } ?: return

        val intervals = project.audioTracks
            .filter { it.trackId == track.id && it.id != audio.id }
            .map { it.startOffsetMs to it.timelineEndMs }
        val resolvedStart = resolveNonOverlappingStart(
            intervals = intervals,
            requestedStartMs = requestedStartMs.coerceAtLeast(0L),
            itemDurationMs = audio.trimmedDurationMs
        )
        if (!recordUndo) captureContinuousBaselineIfNeeded(project)

        val linkId = audio.linkGroupId
        val updatedAudios = project.audioTracks.map {
            if (it.id == id) it.copy(trackId = track.id, startOffsetMs = resolvedStart) else it
        }
        val updatedClips = if (linkId != null) {
            project.clips.map { c ->
                if (c.linkGroupId == linkId && !project.isTrackLocked(c.trackId)) {
                    val clipIntervals = project.clips
                        .filter { it.trackId == c.trackId && it.id != c.id }
                        .map { it.timelineStartMs to it.timelineEndMs }
                    val safeClipStart = resolveNonOverlappingStart(
                        intervals = clipIntervals,
                        requestedStartMs = resolvedStart,
                        itemDurationMs = c.effectiveDurationMs
                    )
                    c.copy(timelineStartMs = safeClipStart)
                } else c
            }
        } else project.clips
        val lockedLinkedClip = linkId != null && project.clips.any {
            it.linkGroupId == linkId && project.isTrackLocked(it.trackId)
        }
        val nextProj = project.copy(
            audioTracks = updatedAudios,
            clips = updatedClips,
            updatedAtMs = System.currentTimeMillis()
        ).ensureTracksAndClamp()

        if (recordUndo) {
            val preserveMulti = _uiState.value.selectedTimelineKeys.size >= 2
            commitProject(
                nextProj,
                activeClipId = null,
                activeAudioClipId = if (preserveMulti) null else id,
                selectedTimelineKeys = if (preserveMulti) _uiState.value.selectedTimelineKeys else null
            )
            if (lockedLinkedClip) {
                emit(EditorEvent.ShowMessage("Linked video track is locked — moved audio only."))
            }
        } else {
            _uiState.update {
                it.copy(
                    project = nextProj,
                    playheadMs = it.playheadMs.coerceIn(0L, nextProj.totalDurationMs),
                    hasUnsavedChanges = nextProj != lastSavedProject
                )
            }
        }
    }

    /**
     * Swaps two audio clips on the same AUDIO track (preserving gaps cleanly) or across two AUDIO tracks.
     */
    fun swapAudioClips(sourceAudioId: String, targetAudioId: String) {
        if (sourceAudioId == targetAudioId) return
        val project = _uiState.value.project ?: return
        val src = project.audioTracks.firstOrNull { it.id == sourceAudioId } ?: return
        val dst = project.audioTracks.firstOrNull { it.id == targetAudioId } ?: return
        if (project.isTrackLocked(src.trackId) || project.isTrackLocked(dst.trackId)) return

        val updatedStartByAudioId = mutableMapOf<String, Long>()
        val updatedTrackByAudioId = mutableMapOf<String, String>()

        if (src.trackId == dst.trackId) {
            val lane = project.audioTracks.filter { it.trackId == src.trackId }.sortedBy { it.startOffsetMs }
            val srcIdx = lane.indexOfFirst { it.id == src.id }
            val dstIdx = lane.indexOfFirst { it.id == dst.id }
            if (srcIdx < 0 || dstIdx < 0 || srcIdx == dstIdx) return

            val lo = minOf(srcIdx, dstIdx)
            val hi = maxOf(srcIdx, dstIdx)
            val gapsAfter = (lo until hi).map { idx ->
                (lane[idx + 1].startOffsetMs - lane[idx].timelineEndMs).coerceAtLeast(0L)
            }
            val reordered = lane.toMutableList().apply {
                val tmp = this[srcIdx]
                this[srcIdx] = this[dstIdx]
                this[dstIdx] = tmp
            }
            var cursor = lane[lo].startOffsetMs
            for (k in lo..hi) {
                val a = reordered[k]
                updatedStartByAudioId[a.id] = cursor
                cursor += a.trimmedDurationMs
                if (k < hi) cursor += gapsAfter[k - lo]
            }
        } else {
            val dstIntervals = project.audioTracks
                .filter { it.trackId == dst.trackId && it.id != dst.id && it.id != src.id }
                .map { it.startOffsetMs to it.timelineEndMs }
            val srcNewStart = resolveNonOverlappingStart(
                intervals = dstIntervals,
                requestedStartMs = dst.startOffsetMs,
                itemDurationMs = src.trimmedDurationMs
            )
            val srcIntervals = project.audioTracks
                .filter { it.trackId == src.trackId && it.id != src.id && it.id != dst.id }
                .map { it.startOffsetMs to it.timelineEndMs }
            val dstNewStart = resolveNonOverlappingStart(
                intervals = srcIntervals,
                requestedStartMs = src.startOffsetMs,
                itemDurationMs = dst.trimmedDurationMs
            )
            updatedTrackByAudioId[src.id] = dst.trackId
            updatedStartByAudioId[src.id] = srcNewStart
            updatedTrackByAudioId[dst.id] = src.trackId
            updatedStartByAudioId[dst.id] = dstNewStart
        }

        val updatedAudios = project.audioTracks.map { a ->
            val nextTrack = updatedTrackByAudioId[a.id] ?: a.trackId
            val nextStart = updatedStartByAudioId[a.id] ?: a.startOffsetMs
            if (nextTrack != a.trackId || nextStart != a.startOffsetMs) {
                a.copy(trackId = nextTrack, startOffsetMs = nextStart)
            } else a
        }

        val movedLinkStarts = updatedAudios
            .filter { it.id in updatedStartByAudioId && it.linkGroupId != null }
            .associate { it.linkGroupId!! to it.startOffsetMs }
        var workingClips = project.clips
        if (movedLinkStarts.isNotEmpty()) {
            movedLinkStarts.forEach { (linkId, newAudioStart) ->
                workingClips = workingClips.map { c ->
                    if (c.linkGroupId == linkId && !project.isTrackLocked(c.trackId)) {
                        val otherIntervals = workingClips
                            .filter { it.trackId == c.trackId && it.id != c.id && it.linkGroupId !in movedLinkStarts.keys }
                            .map { it.timelineStartMs to it.timelineEndMs }
                        val resolvedClipStart = resolveNonOverlappingStart(
                            intervals = otherIntervals,
                            requestedStartMs = newAudioStart,
                            itemDurationMs = c.effectiveDurationMs
                        )
                        c.copy(timelineStartMs = resolvedClipStart)
                    } else c
                }
            }
        }

        val lockedPartner = movedLinkStarts.keys.any { lid ->
            project.clips.any { it.linkGroupId == lid && project.isTrackLocked(it.trackId) }
        }
        val nextProj = project.copy(
            clips = workingClips,
            audioTracks = updatedAudios,
            updatedAtMs = System.currentTimeMillis()
        ).ensureTracksAndClamp()
        commitProject(
            nextProj,
            activeClipId = null,
            activeAudioClipId = sourceAudioId,
            activeTextId = null
        )
        if (lockedPartner) {
            emit(EditorEvent.ShowMessage("Linked video track is locked — swapped audio only."))
        }
    }

    fun duplicateAudioClip(id: String) {
        val project = _uiState.value.project ?: return
        val audio = project.audioTracks.firstOrNull { it.id == id } ?: return
        if (project.isTrackLocked(audio.trackId)) return

        val intervals = project.audioTracks
            .filter { it.trackId == audio.trackId }
            .map { it.startOffsetMs to it.timelineEndMs }
        val startPos = resolveNonOverlappingStart(
            intervals = intervals,
            requestedStartMs = audio.timelineEndMs,
            itemDurationMs = audio.trimmedDurationMs
        )
        val clone = audio.copy(
            id = UUID.randomUUID().toString(),
            startOffsetMs = startPos,
            linkGroupId = null
        )
        _waveforms.value[audio.id]?.let { peaks ->
            _waveforms.update { it + (clone.id to peaks) }
        }
        commitProject(
            project.copy(audioTracks = project.audioTracks + clone).ensureTracksAndClamp(),
            activeClipId = null,
            activeAudioClipId = clone.id,
            activeTextId = null,
            selectedTimelineKeys = setOf(timelineItemKey(EditorTrackType.AUDIO, clone.id))
        )
    }

    fun toggleAudioTrackMuted(id: String) {
        val project = _uiState.value.project ?: return
        val track = project.audioTracks.firstOrNull { it.id == id } ?: return
        if (project.isTrackLocked(track.trackId)) return
        val nextMuted = !track.muted
        val restoredVol = if (!nextMuted && track.volume <= 0.01f) 1.0f else track.volume
        updateAudioTrack(id, recordUndo = true) { it.copy(muted = nextMuted, volume = restoredVol) }
    }

    fun deleteAudioTrack(id: String) {
        if (_uiState.value.isAiBusy) return
        val project = _uiState.value.project ?: return
        val target = project.audioTracks.firstOrNull { it.id == id } ?: return
        if (project.isTrackLocked(target.trackId)) return
        val updated = project.audioTracks.filterNot { it.id == id }
        val groupId = target.linkGroupId
        val updatedClips = if (groupId != null) {
            project.clips.map { if (it.linkGroupId == groupId) it.copy(linkGroupId = null, hasDetachedAudio = true) else it }
        } else project.clips
        val wasActive = _uiState.value.activeAudioClipId == id
        val remainingKeys = _uiState.value.selectedTimelineKeys - timelineItemKey(EditorTrackType.AUDIO, id)
        commitProject(
            project.copy(audioTracks = updated, clips = updatedClips).ensureTracksAndClamp(),
            activeAudioClipId = if (wasActive) null else _uiState.value.activeAudioClipId,
            selectedTimelineKeys = remainingKeys
        )
        if (wasActive) {
            _uiState.update { it.copy(activeTool = null, activeSheet = null, isToolSheetExpanded = false) }
        }
    }

    fun addTrack(type: EditorTrackType) {
        if (_uiState.value.isAiBusy) return
        val project = _uiState.value.project ?: return
        val existingOfType = project.tracks.filter { it.type == type }
        val nonSubText = if (type == EditorTrackType.TEXT) {
            existingOfType.filter { it.id != EditorTextOverlay.DEFAULT_SUBTITLE_TRACK_ID }
        } else {
            existingOfType
        }
        val nextOrder = (nonSubText.maxOfOrNull { it.orderIndex } ?: 0) + 1
        val nextNum = nonSubText.size + 1
        val newTrack = EditorTrack(
            id = "track_${type.shortPrefix.lowercase(Locale.US)}_${UUID.randomUUID().toString().take(6)}",
            type = type,
            name = "${type.shortPrefix}$nextNum",
            orderIndex = nextOrder
        )
        val extraAudioTrack = if (type == EditorTrackType.VIDEO && project.audioTimelineTracks.size < nextNum) {
            val aExisting = project.audioTimelineTracks
            val aNextOrder = (aExisting.maxOfOrNull { it.orderIndex } ?: 0) + 1
            EditorTrack(
                id = "track_a_${UUID.randomUUID().toString().take(6)}",
                type = EditorTrackType.AUDIO,
                name = "A${aExisting.size + 1}",
                orderIndex = aNextOrder
            )
        } else null
        val newTracks = if (extraAudioTrack != null) {
            project.tracks + newTrack + extraAudioTrack
        } else {
            project.tracks + newTrack
        }
        commitProject(project.copy(tracks = newTracks).ensureTracksAndClamp())
        val msg = if (extraAudioTrack != null) {
            "Added Video ${newTrack.name} & Audio ${extraAudioTrack.name}"
        } else {
            "Added ${type.label} track ${newTrack.name}"
        }
        emit(EditorEvent.ShowMessage(msg))
    }

    fun removeTrack(trackId: String) {
        if (_uiState.value.isAiBusy) return
        val project = _uiState.value.project ?: return
        val target = project.tracks.firstOrNull { it.id == trackId } ?: return
        if (target.locked) {
            emit(EditorEvent.ShowMessage("Unlock ${target.name} before removing it."))
            return
        }
        val sameType = project.tracks.filter { it.type == target.type }
        if (target.type != EditorTrackType.TEXT && sameType.size <= 1) {
            emit(EditorEvent.ShowMessage("At least one ${target.type.label} track is required."))
            return
        }
        val remainingClips = project.clips.filterNot { it.trackId == trackId }
        val remainingTracks = project.tracks.filterNot { it.id == trackId }
        val remainingAudios = project.audioTracks.filterNot { it.trackId == trackId }
        val remainingTexts = project.textOverlays.filterNot { it.trackId == trackId }
        val state = _uiState.value
        val activeClipRemoved = state.activeClipId != null && remainingClips.none { it.id == state.activeClipId }
        val activeAudioRemoved = state.activeAudioClipId != null && remainingAudios.none { it.id == state.activeAudioClipId }
        val activeTextRemoved = state.activeTextId != null && remainingTexts.none { it.id == state.activeTextId }
        val nextActiveClipId = if (activeClipRemoved) null else state.activeClipId
        val nextActiveAudioId = if (activeAudioRemoved) null else state.activeAudioClipId
        val nextActiveTextId = if (activeTextRemoved) null else state.activeTextId
        commitProject(
            project.copy(
                tracks = remainingTracks,
                clips = remainingClips,
                audioTracks = remainingAudios,
                textOverlays = remainingTexts
            ).ensureTracksAndClamp(),
            activeClipId = nextActiveClipId,
            activeAudioClipId = nextActiveAudioId,
            activeTextId = nextActiveTextId
        )
        if (activeClipRemoved || activeAudioRemoved || activeTextRemoved) {
            _uiState.update { it.copy(activeTool = null, activeSheet = null, isToolSheetExpanded = false) }
        }
    }

    fun toggleTrackVisibility(trackId: String) {
        val project = _uiState.value.project ?: return
        val updated = project.tracks.map { tr ->
            if (tr.id == trackId) tr.copy(visible = !tr.visible) else tr
        }
        commitProject(project.copy(tracks = updated))
    }

    fun toggleTrackMute(trackId: String) {
        val project = _uiState.value.project ?: return
        val updated = project.tracks.map { tr ->
            if (tr.id == trackId) tr.copy(muted = !tr.muted) else tr
        }
        commitProject(project.copy(tracks = updated))
    }

    fun toggleTrackLock(trackId: String) {
        val project = _uiState.value.project ?: return
        val updated = project.tracks.map { tr ->
            if (tr.id == trackId) tr.copy(locked = !tr.locked) else tr
        }
        commitProject(project.copy(tracks = updated))
    }

    fun openExportSheet() {
        flushContinuousEditIfNeeded()
        _uiState.update {
            val cleanState = if (it.exportState is EditorExportState.Rendering) it.exportState else EditorExportState.Idle
            it.copy(showExportSheet = true, isPlaying = false, exportState = cleanState)
        }
    }

    fun dismissExportSheet() {
        if (_uiState.value.exportState is EditorExportState.Rendering) return
        _uiState.update { it.copy(showExportSheet = false, exportState = EditorExportState.Idle) }
    }

    fun updateExportSettings(transform: (EditorExportSettings) -> EditorExportSettings) {
        _uiState.update { it.copy(exportSettings = transform(it.exportSettings)) }
    }

    fun startExport() {
        if (_uiState.value.isAiBusy) return
        cancelLazyPreviewProxyGeneration()
        val project = _uiState.value.project ?: return
        val settings = _uiState.value.exportSettings
        if (exportJob?.isActive == true) return

        exportJob = viewModelScope.launch {
            EditorStorage.saveDraft(getApplication(), project)
            lastSavedProject = project
            _uiState.update {
                it.copy(
                    isPlaying = false,
                    hasUnsavedChanges = false,
                    exportState = EditorExportState.Rendering(0.02f, "Starting render…")
                )
            }

            val result = EditorExporter.exportProject(
                context = getApplication(),
                project = project,
                settings = settings,
                onSessionCreated = { id -> activeExportSessionId = id },
                onProgress = { pct, stage ->
                    _uiState.update {
                        it.copy(exportState = EditorExportState.Rendering(pct, stage))
                    }
                }
            )
            activeExportSessionId = null

            when {
                result.succeeded && result.outputUri != null -> {
                    _uiState.update {
                        it.copy(
                            exportState = EditorExportState.Completed(
                                outputUri = result.outputUri,
                                displayName = result.displayName,
                                destinationLabel = result.destinationLabel,
                                metadataStripped = settings.stripMetadata
                            )
                        )
                    }
                }

                result.cancelled -> {
                    _uiState.update { it.copy(exportState = EditorExportState.Idle) }
                    emit(EditorEvent.ShowMessage("Export cancelled"))
                }

                else -> {
                    _uiState.update {
                        it.copy(
                            exportState = EditorExportState.Failed(
                                result.errorMessage ?: "Export failed."
                            )
                        )
                    }
                }
            }
        }
    }

    fun cancelExport() {
        EditorExporter.cancel(activeExportSessionId)
        exportJob?.cancel()
        activeExportSessionId = null
        _uiState.update { it.copy(exportState = EditorExportState.Idle) }
    }

    fun resetExportState() {
        _uiState.update { it.copy(exportState = EditorExportState.Idle) }
    }

    private fun updateClipById(
        clipId: String,
        recordUndo: Boolean,
        transform: (EditorClip) -> EditorClip
    ) {
        val project = _uiState.value.project ?: return
        if (!recordUndo) captureContinuousBaselineIfNeeded(project)
        val updated = project.clips.map { if (it.id == clipId) transform(it) else it }
        val newProj = project.copy(clips = updated, updatedAtMs = System.currentTimeMillis()).ensureTracksAndClamp()
        if (recordUndo) {
            commitProject(newProj, activeClipId = clipId)
        } else {
            _uiState.update {
                it.copy(
                    project = newProj,
                    playheadMs = it.playheadMs.coerceIn(0L, newProj.totalDurationMs),
                    hasUnsavedChanges = newProj != lastSavedProject
                )
            }
        }
    }

    private fun commitProject(
        updated: EditorProject,
        activeClipId: String? = _uiState.value.activeClipId,
        activeAudioClipId: String? = _uiState.value.activeAudioClipId,
        activeTextId: String? = _uiState.value.activeTextId,
        selectedTimelineKeys: Set<String>? = null
    ) {
        continuousEditBaseline = null
        val current = _uiState.value.project
        if (current != null) pushUndoSnapshot(current)
        val nextRev = (current?.revision ?: updated.revision) + 1L
        val stamped = updated.ensureTracksAndClamp().copy(
            updatedAtMs = System.currentTimeMillis(),
            revision = nextRev
        )
        _uiState.update {
            val safeActive = if (activeClipId != null) {
                stamped.clips.firstOrNull { c -> c.id == activeClipId }?.id
            } else null
            val safeAudio = if (activeAudioClipId != null) {
                stamped.audioTracks.firstOrNull { a -> a.id == activeAudioClipId }?.id
            } else null
            val safeText = if (activeTextId != null) {
                stamped.textOverlays.firstOrNull { t -> t.id == activeTextId }?.id
            } else null
            val resolvedKeys = when {
                selectedTimelineKeys != null -> pruneSelectedKeys(stamped, selectedTimelineKeys)
                it.selectedTimelineKeys.size >= 2 -> pruneSelectedKeys(stamped, it.selectedTimelineKeys)
                else -> buildSet {
                    safeActive?.let { id -> add(timelineItemKey(EditorTrackType.VIDEO, id)) }
                    safeAudio?.let { id -> add(timelineItemKey(EditorTrackType.AUDIO, id)) }
                    safeText?.let { id -> add(timelineItemKey(EditorTrackType.TEXT, id)) }
                }
            }
            it.copy(
                project = stamped,
                activeClipId = if (resolvedKeys.size >= 2) null else safeActive,
                activeAudioClipId = if (resolvedKeys.size >= 2) null else safeAudio,
                activeTextId = if (resolvedKeys.size >= 2) null else safeText,
                selectedTimelineKeys = resolvedKeys,
                playheadMs = it.playheadMs.coerceIn(0L, stamped.totalDurationMs),
                hasUnsavedChanges = stamped != lastSavedProject,
                canUndo = undoStack.isNotEmpty(),
                canRedo = redoStack.isNotEmpty()
            )
        }
    }

    private fun pruneSelectedKeys(project: EditorProject, keys: Set<String>): Set<String> {
        if (keys.isEmpty()) return emptySet()
        val videoIds = project.clips.map { it.id }.toSet()
        val audioIds = project.audioTracks.map { it.id }.toSet()
        val textIds = project.textOverlays.map { it.id }.toSet()
        return keys.filterTo(mutableSetOf()) { key ->
            when {
                key.startsWith("video:") -> key.removePrefix("video:") in videoIds
                key.startsWith("audio:") -> key.removePrefix("audio:") in audioIds
                key.startsWith("text:") -> key.removePrefix("text:") in textIds
                else -> false
            }
        }
    }

    private fun reverseSegmentToFile(
        srcPath: String,
        startMs: Long,
        durationMs: Long,
        hasAudio: Boolean,
        outFile: File
    ) {
        val ssSec = String.format(Locale.US, "%.3f", startMs.coerceAtLeast(0L) / 1000.0)
        val durSec = String.format(Locale.US, "%.3f", durationMs.coerceAtLeast(250L) / 1000.0)
        fun buildArgs(useSoftware: Boolean): Array<String> {
            val args = mutableListOf(
                "-y", "-hide_banner", "-nostdin",
                "-ss", ssSec,
                "-t", durSec,
                "-i", srcPath,
                "-vf", "reverse"
            )
            if (hasAudio) {
                args += listOf("-af", "areverse")
            }
            if (useSoftware) {
                args += listOf("-c:v", "libx264", "-preset", "ultrafast", "-crf", "23", "-pix_fmt", "yuv420p")
            } else {
                args += listOf("-c:v", "h264_mediacodec", "-b:v", "8M", "-pix_fmt", "yuv420p")
            }
            if (hasAudio) {
                args += listOf("-c:a", "aac", "-b:a", "160k", outFile.absolutePath)
            } else {
                args += listOf("-an", outFile.absolutePath)
            }
            return args.toTypedArray()
        }
        var session = FFmpegKit.executeWithArguments(buildArgs(useSoftware = false))
        if (!ReturnCode.isSuccess(session.returnCode) || !outFile.exists() || outFile.length() == 0L) {
            runCatching { outFile.delete() }
            session = FFmpegKit.executeWithArguments(buildArgs(useSoftware = true))
        }
        if (!ReturnCode.isSuccess(session.returnCode) || !outFile.exists() || outFile.length() == 0L) {
            runCatching { outFile.delete() }
            error("Reverse encoding failed.")
        }
    }

    private fun pushUndoSnapshot(
        snapshot: EditorProject,
        copilotHistory: List<AiCopilotTurn> = _uiState.value.aiCopilotHistory,
        label: String = ""
    ) {
        undoStack.addLast(UndoSnapshot(snapshot, copilotHistory, label))
        while (undoStack.size > maxHistory) undoStack.removeFirst()
        redoStack.clear()
    }

    private fun chooseFreeOrCreateAudioTrack(
        tracks: MutableList<EditorTrack>,
        existingAudios: List<EditorAudioTrack>,
        preferredTrackId: String,
        startMs: Long,
        endMs: Long
    ): String {
        val candidates = tracks.filter { it.type == EditorTrackType.AUDIO }.sortedBy { it.orderIndex }
        val orderedCandidates = listOfNotNull(candidates.firstOrNull { it.id == preferredTrackId }) +
            candidates.filter { it.id != preferredTrackId }
        val free = orderedCandidates.firstOrNull { tr ->
            existingAudios
                .filter { it.trackId == tr.id }
                .none { existing -> startMs < existing.timelineEndMs && endMs > existing.startOffsetMs }
        }
        if (free != null) return free.id

        val nextOrder = (candidates.maxOfOrNull { it.orderIndex } ?: 0) + 1
        val created = EditorTrack(
            id = "track_a_${UUID.randomUUID().toString().take(6)}",
            type = EditorTrackType.AUDIO,
            name = "A${candidates.size + 1}",
            orderIndex = nextOrder
        )
        tracks += created
        return created.id
    }

    private fun findBestAudioTrackForRange(project: EditorProject, startMs: Long, durationMs: Long): String {
        val candidates = project.audioTimelineTracks
        val free = candidates.firstOrNull { tr ->
            project.audioTracks
                .filter { it.trackId == tr.id }
                .none { existing ->
                    startMs < existing.timelineEndMs && (startMs + durationMs) > existing.startOffsetMs
                }
        }
        return free?.id ?: candidates.firstOrNull()?.id ?: EditorAudioTrack.DEFAULT_AUDIO_TRACK_ID
    }

    private fun loadClipVisuals(clip: EditorClip) {
        val playPath = clip.effectivePlaybackPath
        viewModelScope.launch {
            if (!_filmstrips.value.containsKey(clip.id)) {
                val existingFromSameSource = _uiState.value.project?.clips
                    ?.firstOrNull { it.id != clip.id && it.effectivePlaybackPath == playPath }
                    ?.let { _filmstrips.value[it.id] }
                val frames = existingFromSameSource ?: if (clip.isImage) {
                    EditorStorage.extractImageThumb(playPath)
                } else {
                    EditorStorage.extractFilmstrip(
                        context = getApplication(),
                        videoPath = playPath,
                        durationMs = clip.sourceDurationMs
                    )
                }
                if (frames.isNotEmpty()) {
                    _filmstrips.update { it + (clip.id to frames) }
                }
            }
            if (clip.hasAudio && !clip.hasDetachedAudio && !clip.isImage && !_waveforms.value.containsKey(clip.id)) {
                val existingPeaks = _uiState.value.project?.clips
                    ?.firstOrNull { it.id != clip.id && it.effectivePlaybackPath == playPath }
                    ?.let { _waveforms.value[it.id] }
                val peaks = existingPeaks ?: EditorStorage.extractWaveformPeaks(
                    context = getApplication(),
                    filePath = playPath,
                    bucketCount = 0,
                    fallbackDurationMs = clip.sourceDurationMs
                )
                if (peaks.isNotEmpty()) {
                    _waveforms.update { it + (clip.id to peaks) }
                }
            }
        }
    }

    private fun loadAudioWaveform(audioClipId: String, filePath: String, durationMs: Long) {
        viewModelScope.launch {
            val peaks = EditorStorage.extractWaveformPeaks(
                context = getApplication(),
                filePath = filePath,
                bucketCount = 0,
                fallbackDurationMs = durationMs
            )
            if (peaks.isNotEmpty()) {
                _waveforms.update { it + (audioClipId to peaks) }
            }
        }
    }

    private fun isImageMedia(app: Application, uri: Uri, displayName: String, cachedFile: File): Boolean {
        val mime = runCatching { app.contentResolver.getType(uri) }.getOrNull().orEmpty()
        if (mime.startsWith("image/", ignoreCase = true)) return true
        val ext = displayName.substringAfterLast('.', cachedFile.extension).lowercase(Locale.US)
        return ext in setOf("jpg", "jpeg", "png", "webp", "bmp", "heic", "heif")
    }

    private suspend fun readImageBounds(path: String): Pair<Int, Int>? = withContext(Dispatchers.IO) {
        runCatching {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, opts)
            if (opts.outWidth > 0 && opts.outHeight > 0) opts.outWidth to opts.outHeight else null
        }.getOrNull()
    }

    private data class VideoMeta(
        val durationMs: Long,
        val width: Int,
        val height: Int,
        val fps: Float,
        val hasAudio: Boolean
    )

    /**
     * 3-tier video metadata probe so files that play on-device never fail import due to
     * strict MediaMetadataRetriever failures:
     *   1) MediaMetadataRetriever
     *   2) MediaExtractor
     *   3) FFprobeKit (handles exotic containers, 10-bit HEVC, AV1, non-standard moov atoms)
     */
    private suspend fun readVideoMetadata(path: String, errorOut: StringBuilder? = null): VideoMeta? = withContext(Dispatchers.IO) {
        // Tier 1: MediaMetadataRetriever
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(path)
            val dur = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val rawW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val rawH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            if (dur > 0L && rawW > 0 && rawH > 0) {
                val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                val hasAudio = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)?.equals("yes", true) ?: false
                val captureFps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toFloatOrNull()
                    ?: readVideoFpsFallback(path)
                return@withContext if (rot == 90 || rot == 270) {
                    VideoMeta(dur, rawH, rawW, captureFps, hasAudio)
                } else {
                    VideoMeta(dur, rawW, rawH, captureFps, hasAudio)
                }
            }
        } catch (t: Throwable) {
            errorOut?.append("MMR: ${t.javaClass.simpleName}")
        } finally {
            runCatching { retriever.release() }
        }

        // Tier 2: MediaExtractor fallback
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(path)
            var width = 0
            var height = 0
            var rotation = 0
            var durationMs = 0L
            var fps = 30f
            var hasAudio = false
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/") && width == 0) {
                    if (f.containsKey(MediaFormat.KEY_WIDTH)) width = f.getInteger(MediaFormat.KEY_WIDTH)
                    if (f.containsKey(MediaFormat.KEY_HEIGHT)) height = f.getInteger(MediaFormat.KEY_HEIGHT)
                    if (f.containsKey(MediaFormat.KEY_ROTATION)) rotation = f.getInteger(MediaFormat.KEY_ROTATION)
                    if (f.containsKey(MediaFormat.KEY_DURATION)) durationMs = f.getLong(MediaFormat.KEY_DURATION) / 1000L
                    if (f.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                        fps = f.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat().coerceIn(15f, 120f)
                    }
                } else if (mime.startsWith("audio/")) {
                    hasAudio = true
                }
            }
            if (durationMs > 0L && width > 0 && height > 0) {
                return@withContext if (rotation == 90 || rotation == 270) {
                    VideoMeta(durationMs, height, width, fps, hasAudio)
                } else {
                    VideoMeta(durationMs, width, height, fps, hasAudio)
                }
            }
        } catch (t: Throwable) {
            if (errorOut != null && errorOut.isNotEmpty()) errorOut.append("; ")
            errorOut?.append("MX: ${t.javaClass.simpleName}")
        } finally {
            runCatching { extractor.release() }
        }

        // Tier 3: FFprobeKit fallback
        try {
            MediaProcessor.ensureEngineInitialized()
            val probe = FFprobeKit.getMediaInformation(path)
            val info = probe?.mediaInformation
            val streams = info?.streams.orEmpty()
            val vStream = streams.firstOrNull { it.type?.equals("video", ignoreCase = true) == true }
            if (vStream != null) {
                val rawW = vStream.width?.toInt() ?: 0
                val rawH = vStream.height?.toInt() ?: 0
                val durSec = info?.duration?.toDoubleOrNull()
                    ?: vStream.getStringProperty("duration")?.toDoubleOrNull()
                    ?: 0.0
                val durMs = (durSec * 1000.0).toLong()
                val rot = vStream.tags?.optString("rotate")?.toIntOrNull()
                    ?: vStream.getAllProperties()?.optJSONArray("side_data_list")
                        ?.let { arr ->
                            (0 until arr.length())
                                .mapNotNull { arr.optJSONObject(it)?.optInt("rotation", Int.MIN_VALUE)?.takeIf { r -> r != Int.MIN_VALUE } }
                                .firstOrNull()
                        } ?: 0
                val fps = parseFrameRate(vStream.averageFrameRate ?: vStream.realFrameRate)
                val hasAudio = streams.any { it.type?.equals("audio", ignoreCase = true) == true }
                if (rawW > 0 && rawH > 0 && durMs > 0L) {
                    return@withContext if (abs(rot) % 180 == 90) {
                        VideoMeta(durMs, rawH, rawW, fps, hasAudio)
                    } else {
                        VideoMeta(durMs, rawW, rawH, fps, hasAudio)
                    }
                } else {
                    val codec = vStream.codec ?: "unknown"
                    if (errorOut != null && errorOut.isNotEmpty()) errorOut.append("; ")
                    errorOut?.append("codec=$codec ${rawW}x${rawH}")
                }
            }
        } catch (t: Throwable) {
            if (errorOut != null && errorOut.isNotEmpty()) errorOut.append("; ")
            errorOut?.append("FP: ${t.javaClass.simpleName}")
        }
        null
    }

    private fun parseFrameRate(rateStr: String?): Float {
        if (rateStr.isNullOrBlank()) return 30f
        val parts = rateStr.split("/")
        return if (parts.size == 2) {
            val num = parts[0].toFloatOrNull() ?: 30f
            val den = parts[1].toFloatOrNull() ?: 1f
            if (den > 0f) (num / den).coerceIn(15f, 120f) else 30f
        } else {
            rateStr.toFloatOrNull()?.coerceIn(15f, 120f) ?: 30f
        }
    }

    private fun readVideoFpsFallback(path: String): Float {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(path)
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/") && f.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                    return f.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat().coerceIn(15f, 120f)
                }
            }
            30f
        } catch (_: Throwable) {
            30f
        } finally {
            runCatching { extractor.release() }
        }
    }

    private suspend fun readAudioDurationMs(path: String): Long = withContext(Dispatchers.IO) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(path)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 5000L
        } catch (_: Throwable) {
            5000L
        } finally {
            runCatching { retriever.release() }
        }
    }

    private suspend fun copyAudioToCache(context: Application, uri: Uri, displayName: String): File =
        withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "editor_audio").apply { mkdirs() }
            val allowedExts = setOf("mp3", "m4a", "aac", "wav", "ogg", "flac", "opus", "webm", "3gp")
            val rawExt = displayName.substringAfterLast('.', "m4a").lowercase(Locale.US).filter { it.isLetterOrDigit() }
            val ext = if (rawExt in allowedExts) rawExt else "m4a"
            val target = File(dir, "aud_${UUID.randomUUID().toString().take(8)}.$ext")
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(target).use { out ->
                    input.copyTo(out, bufferSize = 64 * 1024)
                }
            } ?: error("Unable to open selected audio file.")
            target
        }

    // --- AI Magic Edit (BYOK Gemini / OpenCode + ForegroundService + Editable Timeline) ---

    private fun observeAiProviderSettings() {
        val app = getApplication<Application>()
        viewModelScope.launch {
            ApiKeyManager.observeSettings(app).collect { settings ->
                _uiState.update {
                    it.copy(
                        aiProviderSettings = settings,
                        installedWhisperModels = OfflineWhisperManager.installedModels(app)
                    )
                }
                OfflineWhisperManager.refreshState(app, settings.selectedWhisperModel)
            }
        }
    }

    private fun observeOfflineWhisperState() {
        val app = getApplication<Application>()
        val selected = _uiState.value.aiProviderSettings.selectedWhisperModel
        OfflineWhisperManager.refreshState(app, selected)
        _uiState.update { it.copy(installedWhisperModels = OfflineWhisperManager.installedModels(app)) }
        viewModelScope.launch {
            OfflineWhisperManager.state.collect { whisperState ->
                _uiState.update {
                    it.copy(
                        offlineWhisperState = whisperState,
                        installedWhisperModels = OfflineWhisperManager.installedModels(app)
                    )
                }
            }
        }
    }

    fun selectOfflineWhisperModel(model: OfflineWhisperModel) {
        val app = getApplication<Application>()
        KrypticDiagnostics.log("whisper", "model_selected", "model=${model.id}")
        viewModelScope.launch {
            ApiKeyManager.setSelectedWhisperModel(app, model)
            _uiState.update {
                it.copy(
                    aiProviderSettings = it.aiProviderSettings.copy(selectedWhisperModel = model),
                    installedWhisperModels = OfflineWhisperManager.installedModels(app)
                )
            }
            OfflineWhisperManager.refreshState(app, model)
        }
    }

    fun startOfflineWhisperDownload() {
        val model = _uiState.value.aiProviderSettings.selectedWhisperModel
        OfflineWhisperManager.startDownload(getApplication<Application>(), model)
    }

    fun cancelOfflineWhisperDownload() {
        val model = _uiState.value.aiProviderSettings.selectedWhisperModel
        OfflineWhisperManager.cancelDownload(getApplication<Application>(), model)
    }

    fun deleteOfflineWhisperModel() {
        val app = getApplication<Application>()
        val model = _uiState.value.aiProviderSettings.selectedWhisperModel
        viewModelScope.launch {
            OfflineWhisperManager.deleteModel(app, model)
            _uiState.update { it.copy(installedWhisperModels = OfflineWhisperManager.installedModels(app)) }
            emit(EditorEvent.ShowMessage("Deleted offline ${model.displayName} model."))
        }
    }

    fun setAutoUseOfflineWhisper(enabled: Boolean) {
        viewModelScope.launch {
            ApiKeyManager.setAutoUseOfflineWhisper(getApplication<Application>(), enabled)
        }
    }

    fun setCustomEditingRules(rules: String) {
        viewModelScope.launch {
            ApiKeyManager.setCustomEditingRules(getApplication<Application>(), rules)
        }
    }

    fun setPreviewPlanBeforeApply(enabled: Boolean) {
        viewModelScope.launch {
            ApiKeyManager.setPreviewPlanBeforeApply(getApplication<Application>(), enabled)
        }
    }

    fun setAiSubtitleScope(scope: AiSubtitleScope) {
        _uiState.update { it.copy(aiSubtitleScope = scope) }
    }

    fun clearCopilotHistory() {
        _uiState.update { it.copy(aiCopilotHistory = emptyList()) }
    }

    fun dismissPendingAiPlan() {
        _uiState.update { it.copy(aiPendingPlanPreview = null, aiMagicState = AiMagicEditState.Idle) }
    }

    fun togglePendingAiOp(index: Int) {
        _uiState.update { state ->
            val pending = state.aiPendingPlanPreview ?: return@update state
            if (index !in pending.operations.indices) return@update state
            val nextApproved = if (index in pending.approvedOpIndices) {
                pending.approvedOpIndices - index
            } else {
                pending.approvedOpIndices + index
            }
            state.copy(aiPendingPlanPreview = pending.copy(approvedOpIndices = nextApproved))
        }
    }

    fun confirmPendingAiPlan() {
        val pending = _uiState.value.aiPendingPlanPreview ?: return
        val currentProject = _uiState.value.project ?: return
        if (currentProject.revision != pending.baseProjectRevision) {
            val revalidated = AiToolExecutor.revalidatePendingPreview(
                currentProject = currentProject,
                pending = pending,
                safeZonePreset = _uiState.value.safeZonePreset
            )
            _uiState.update { it.copy(aiPendingPlanPreview = revalidated) }
            emit(EditorEvent.ShowMessage(revalidated.conflictMessage ?: "Timeline changed; please review updated AI plan."))
            return
        }
        val approvedOps = if (pending.usePatchMode) pending.approvedOperations() else null
        if (pending.usePatchMode && pending.operations.isNotEmpty() && approvedOps.isNullOrEmpty()) {
            emit(EditorEvent.ShowMessage("Select at least one operation to apply."))
            return
        }
        _uiState.update { it.copy(aiPendingPlanPreview = null) }
        commitAiPlanToTimeline(
            result = AiServiceJobState.Completed(
                plan = pending.plan,
                analysis = pending.analysis,
                targetClipId = pending.targetClipId,
                musicCachePath = pending.musicCachePath,
                musicUriString = pending.musicUriString,
                musicDisplayName = pending.musicDisplayName,
                musicDurationMs = pending.musicDurationMs,
                baseProjectRevision = pending.baseProjectRevision,
                cachedSrtCues = pending.cachedSrtCues
            ),
            promptLabel = pending.prompt,
            approvedOpsOverride = approvedOps,
            expectedRevision = pending.baseProjectRevision
        )
    }

    private fun bindAiServiceIfNeeded(startForeground: Boolean) {
        val app = getApplication<Application>()
        val intent = Intent(app, AiProcessingService::class.java)
        if (startForeground) {
            runCatching {
                ContextCompat.startForegroundService(app, intent)
            }.onFailure {
                runCatching { app.startService(intent) }
            }
        }
        if (!aiServiceBound) {
            runCatching {
                aiServiceBound = app.bindService(intent, aiServiceConnection, Context.BIND_AUTO_CREATE)
            }
        }
    }

    private fun observeAiServiceState(svc: AiProcessingService) {
        aiServiceObserverJob?.cancel()
        aiServiceObserverJob = viewModelScope.launch {
            svc.jobState.collect { svcState ->
                when (svcState) {
                    is AiServiceJobState.Idle -> {
                        if (_uiState.value.aiMagicState is AiMagicEditState.Running ||
                            _uiState.value.aiSubtitlesState is AiSubtitlesState.Running
                        ) {
                            _uiState.update {
                                it.copy(
                                    aiMagicState = if (it.aiMagicState is AiMagicEditState.Running) AiMagicEditState.Idle else it.aiMagicState,
                                    aiSubtitlesState = if (it.aiSubtitlesState is AiSubtitlesState.Running) AiSubtitlesState.Idle else it.aiSubtitlesState
                                )
                            }
                        }
                    }
                    is AiServiceJobState.Running -> {
                        if (svcState.mode == AiServiceMode.SUBTITLES_ONLY) {
                            _uiState.update {
                                it.copy(
                                    aiSubtitlesState = AiSubtitlesState.Running(
                                        progress = svcState.progress,
                                        stage = svcState.stage
                                    )
                                )
                            }
                        } else {
                            _uiState.update {
                                it.copy(
                                    aiMagicState = AiMagicEditState.Running(
                                        progress = svcState.progress,
                                        stage = svcState.stage
                                    )
                                )
                            }
                        }
                    }
                    is AiServiceJobState.Failed -> {
                        KrypticDiagnostics.log(
                            category = "ai",
                            action = "job_failed",
                            details = "mode=${svcState.mode.name}, msg=${svcState.message.take(240)}"
                        )
                        if (svcState.mode == AiServiceMode.SUBTITLES_ONLY) {
                            _uiState.update {
                                it.copy(aiSubtitlesState = AiSubtitlesState.Failed(svcState.message))
                            }
                        } else {
                            _uiState.update {
                                it.copy(aiMagicState = AiMagicEditState.Failed(svcState.message))
                            }
                        }
                        svc.acknowledgeTerminalState()
                    }
                    is AiServiceJobState.Completed -> {
                        applyCompletedAiPlan(svcState)
                        svc.acknowledgeTerminalState()
                    }
                    is AiServiceJobState.SubtitlesCompleted -> {
                        applyCompletedAiSubtitles(svcState)
                        svc.acknowledgeTerminalState()
                    }
                    is AiServiceJobState.MultiSubtitlesCompleted -> {
                        applyCompletedMultiSubtitles(svcState)
                        svc.acknowledgeTerminalState()
                    }
                }
            }
        }
    }

    override fun onCleared() {
        verifyJob?.cancel()
        cancelLazyPreviewProxyGeneration()
        aiServiceObserverJob?.cancel()
        if (aiServiceBound) {
            runCatching { getApplication<Application>().unbindService(aiServiceConnection) }
            aiServiceBound = false
        }
        super.onCleared()
    }

    fun openApiKeyDialog() {
        _uiState.update {
            it.copy(
                showApiKeyDialog = true,
                aiKeyVerificationState = AiKeyVerificationState.Idle
            )
        }
    }

    fun dismissApiKeyDialog() {
        verifyJob?.cancel()
        verifyJob = null
        val currentState = _uiState.value
        val hasValidKey = currentState.aiKeyVerificationState is AiKeyVerificationState.Verified ||
            currentState.aiProviderSettings.hasActiveKey
        val shouldOpenMagic = openAiSheetAfterKeySaved && hasValidKey
        val shouldOpenSubs = openAiSubtitlesAfterKeySaved && hasValidKey
        openAiSheetAfterKeySaved = false
        openAiSubtitlesAfterKeySaved = false
        _uiState.update {
            it.copy(
                showApiKeyDialog = false,
                aiKeyVerificationState = AiKeyVerificationState.Idle,
                showAiMagicSheet = if (shouldOpenMagic && !shouldOpenSubs) true else it.showAiMagicSheet,
                showAiSubtitlesSheet = if (shouldOpenSubs) true else it.showAiSubtitlesSheet
            )
        }
    }

    fun resetAiKeyVerification() {
        verifyJob?.cancel()
        verifyJob = null
        if (_uiState.value.aiKeyVerificationState != AiKeyVerificationState.Idle) {
            _uiState.update { it.copy(aiKeyVerificationState = AiKeyVerificationState.Idle) }
        }
    }

    fun cancelAiKeyVerification() {
        verifyJob?.cancel()
        verifyJob = null
        _uiState.update { it.copy(aiKeyVerificationState = AiKeyVerificationState.Idle) }
    }

    fun verifyAndSaveAiProviderConfig(
        provider: AiProvider,
        rawKey: String?,
        modelId: String,
        customBaseUrl: String?
    ) {
        verifyJob?.cancel()
        verifyJob = viewModelScope.launch {
            try {
                val app = getApplication<Application>()
                val cleanedRaw = rawKey?.trim().orEmpty()
                val resolvedKey = cleanedRaw.ifEmpty {
                    ApiKeyManager.getApiKey(app, provider).orEmpty()
                }
                if (resolvedKey.isBlank()) {
                    _uiState.update {
                        it.copy(
                            aiKeyVerificationState = AiKeyVerificationState.Failed(
                                "Please paste your ${provider.displayName} API key."
                            )
                        )
                    }
                    return@launch
                }

                if (provider == AiProvider.CUSTOM && customBaseUrl.isNullOrBlank()) {
                    _uiState.update {
                        it.copy(
                            aiKeyVerificationState = AiKeyVerificationState.Failed(
                                "Enter the Base URL for your custom OpenAI-compatible endpoint."
                            )
                        )
                    }
                    return@launch
                }
                if (provider == AiProvider.CLOUDFLARE &&
                    AiProvider.extractCloudflareAccountId(customBaseUrl) == null
                ) {
                    _uiState.update {
                        it.copy(
                            aiKeyVerificationState = AiKeyVerificationState.Failed(
                                "Enter your Cloudflare Account ID to connect Workers AI."
                            )
                        )
                    }
                    return@launch
                }

                _uiState.update { it.copy(aiKeyVerificationState = AiKeyVerificationState.Testing) }

                val effectiveModel = modelId.trim().ifEmpty { provider.defaultModelId }
                val result = AiDirectorService.verifyProviderKey(
                    provider = provider,
                    apiKey = resolvedKey,
                    modelId = effectiveModel,
                    customBaseUrl = customBaseUrl
                )

                result.onSuccess { message ->
                    ApiKeyManager.saveProviderConfig(
                        context = app,
                        provider = provider,
                        rawKey = cleanedRaw.ifEmpty { null },
                        modelId = effectiveModel,
                        customBaseUrl = customBaseUrl
                    )
                    val discovered = AiDirectorService.fetchAvailableModels(
                        provider = provider,
                        apiKey = resolvedKey,
                        customBaseUrl = customBaseUrl
                    ).getOrDefault(emptyList())
                    _uiState.update {
                        it.copy(
                            aiKeyVerificationState = AiKeyVerificationState.Verified(
                                provider = provider,
                                message = message
                            ),
                            discoveredModelsMap = if (discovered.isNotEmpty()) {
                                it.discoveredModelsMap + (provider to discovered)
                            } else {
                                it.discoveredModelsMap
                            },
                            aiMagicState = if (it.aiMagicState is AiMagicEditState.Failed) {
                                AiMagicEditState.Idle
                            } else {
                                it.aiMagicState
                            }
                        )
                    }
                    emit(EditorEvent.ShowMessage("${provider.displayName} verified & saved securely on-device."))
                }.onFailure { err ->
                    _uiState.update {
                        it.copy(
                            aiKeyVerificationState = AiKeyVerificationState.Failed(
                                err.message ?: "Verification failed for ${provider.displayName}."
                            )
                        )
                    }
                }
            } catch (ce: CancellationException) {
                _uiState.update {
                    if (it.aiKeyVerificationState is AiKeyVerificationState.Testing) {
                        it.copy(aiKeyVerificationState = AiKeyVerificationState.Idle)
                    } else it
                }
                throw ce
            }
        }
    }

    fun switchActiveAiProvider(
        provider: AiProvider,
        modelId: String,
        customBaseUrl: String?
    ) {
        viewModelScope.launch {
            val app = getApplication<Application>()
            val existingKey = ApiKeyManager.getApiKey(app, provider).orEmpty()
            if (existingKey.isBlank()) {
                _uiState.update {
                    it.copy(
                        aiKeyVerificationState = AiKeyVerificationState.Failed(
                            "Paste an API key for ${provider.displayName} first."
                        )
                    )
                }
                return@launch
            }
            val effectiveModel = modelId.trim().ifEmpty { provider.defaultModelId }
            ApiKeyManager.saveProviderConfig(
                context = app,
                provider = provider,
                rawKey = null,
                modelId = effectiveModel,
                customBaseUrl = customBaseUrl
            )
            _uiState.update {
                it.copy(
                    aiKeyVerificationState = AiKeyVerificationState.Verified(
                        provider = provider,
                        message = "Active provider & model updated."
                    )
                )
            }
            emit(EditorEvent.ShowMessage("Switched active AI to ${provider.displayName}."))
            refreshDiscoveredModels(provider, rawKeyOverride = existingKey, customBaseUrlOverride = customBaseUrl)
        }
    }

    fun refreshDiscoveredModels(
        provider: AiProvider,
        rawKeyOverride: String? = null,
        customBaseUrlOverride: String? = null
    ) {
        viewModelScope.launch {
            val app = getApplication<Application>()
            val resolvedKey = rawKeyOverride?.trim()?.takeIf { it.isNotEmpty() }
                ?: ApiKeyManager.getApiKey(app, provider).orEmpty()
            if (resolvedKey.isBlank()) return@launch
            val effectiveUrl = customBaseUrlOverride ?: _uiState.value.aiProviderSettings.entryFor(provider).customBaseUrl
            val fetched = AiDirectorService.fetchAvailableModels(
                provider = provider,
                apiKey = resolvedKey,
                customBaseUrl = effectiveUrl
            ).getOrDefault(emptyList())
            if (fetched.isNotEmpty()) {
                _uiState.update {
                    it.copy(discoveredModelsMap = it.discoveredModelsMap + (provider to fetched))
                }
            }
        }
    }

    fun resetAiProviderUsage(provider: AiProvider) {
        viewModelScope.launch {
            AiUsageTracker.resetProviderUsage(getApplication(), provider)
            emit(EditorEvent.ShowMessage("Cleared today's tracked usage for ${provider.displayName}."))
        }
    }

    fun clearAiProviderKey(provider: AiProvider) {
        viewModelScope.launch {
            val app = getApplication<Application>()
            runCatching { ApiKeyManager.clearApiKey(app, provider) }
                .onSuccess {
                    _uiState.update { it.copy(aiKeyVerificationState = AiKeyVerificationState.Idle) }
                    emit(EditorEvent.ShowMessage("Saved ${provider.displayName} API key cleared."))
                }
        }
    }

    fun refreshCachedAiSrtInfo(targetClipOverride: EditorClip? = null) {
        val state = _uiState.value
        val targetClip = targetClipOverride
            ?: state.activeClip?.takeIf { !it.isImage }
            ?: state.project?.clips?.firstOrNull { !it.isImage }
        if (targetClip == null) {
            _uiState.update { it.copy(cachedAiSrtInfo = null) }
            return
        }
        viewModelScope.launch {
            val app = getApplication<Application>()
            val info = withContext(Dispatchers.IO) {
                AiTranscriptCache.loadCachedSrt(
                    context = app,
                    videoPath = targetClip.effectivePlaybackPath,
                    durationMs = targetClip.sourceDurationMs
                )?.info
            }
            _uiState.update { it.copy(cachedAiSrtInfo = info) }
        }
    }

    fun setAiForceRetranscribe(force: Boolean) {
        _uiState.update { it.copy(aiForceRetranscribe = force) }
    }

    fun openAiMagicSheet() {
        if (_uiState.value.project == null) {
            emit(EditorEvent.ShowMessage("Open or create a project before using AI Magic Edit."))
            return
        }
        refreshCachedAiSrtInfo()
        viewModelScope.launch {
            val app = getApplication<Application>()
            val settings = ApiKeyManager.getSettings(app)
            val hasKey = ApiKeyManager.hasApiKey(app, settings.selectedProvider)
            if (!hasKey) {
                openAiSheetAfterKeySaved = true
                _uiState.update {
                    it.copy(
                        aiProviderSettings = settings,
                        showApiKeyDialog = true
                    )
                }
                emit(EditorEvent.ShowMessage("Enter your ${settings.selectedProvider.displayName} API key to enable AI Magic Edit."))
            } else {
                _uiState.update {
                    it.copy(
                        aiProviderSettings = settings,
                        showAiMagicSheet = true,
                        aiForceRetranscribe = if (it.aiMagicState is AiMagicEditState.Running) it.aiForceRetranscribe else false,
                        aiMagicState = if (it.aiMagicState is AiMagicEditState.Running) {
                            it.aiMagicState
                        } else {
                            AiMagicEditState.Idle
                        }
                    )
                }
            }
        }
    }

    fun dismissAiMagicSheet() {
        if (_uiState.value.aiMagicState is AiMagicEditState.Running) return
        _uiState.update {
            it.copy(
                showAiMagicSheet = false,
                aiForceRetranscribe = false,
                aiMagicState = AiMagicEditState.Idle
            )
        }
    }

    fun setAiBackgroundMusic(uri: Uri) {
        val app = getApplication<Application>()
        val name = runCatching { FileHelper.queryDisplayName(app, uri) }.getOrNull() ?: "Music track"
        _uiState.update {
            it.copy(
                aiMusicUriString = uri.toString(),
                aiMusicDisplayName = name
            )
        }
    }

    fun clearAiBackgroundMusic() {
        _uiState.update {
            it.copy(
                aiMusicUriString = null,
                aiMusicDisplayName = null
            )
        }
    }

    fun cancelAiMagicEdit() {
        pendingServiceRequest = null
        aiService?.cancelCurrentJob()
        _uiState.update { it.copy(aiMagicState = AiMagicEditState.Idle) }
    }

    fun runAiMagicEdit(userPrompt: String, forceRetranscribe: Boolean = _uiState.value.aiForceRetranscribe) {
        val state = _uiState.value
        if (state.aiMagicState is AiMagicEditState.Running) return
        val project = state.project ?: return
        val targetClip = state.activeClip?.takeIf { !it.isImage }
            ?: project.clips.firstOrNull { !it.isImage }
            ?: project.clips.firstOrNull()

        viewModelScope.launch {
            val app = getApplication<Application>()
            val settings = ApiKeyManager.getSettings(app)
            val provider = settings.selectedProvider
            val apiKey = ApiKeyManager.getApiKey(app, provider)
            if (apiKey.isNullOrBlank()) {
                openAiSheetAfterKeySaved = true
                _uiState.update {
                    it.copy(
                        showAiMagicSheet = false,
                        showApiKeyDialog = true,
                        aiMagicState = AiMagicEditState.Idle
                    )
                }
                emit(EditorEvent.ShowMessage("Please enter your ${provider.displayName} API key first."))
                return@launch
            }

            cancelLazyPreviewProxyGeneration()
            _uiState.update {
                it.copy(
                    isPlaying = false,
                    aiMagicState = AiMagicEditState.Running(0.03f, "Starting AI background service…")
                )
            }

            var musicCachePath: String? = null
            var musicDurMs = 0L
            val musicUriStr = _uiState.value.aiMusicUriString
            val musicName = _uiState.value.aiMusicDisplayName
            if (!musicUriStr.isNullOrBlank()) {
                runCatching {
                    val copied = copyAudioToCache(app, Uri.parse(musicUriStr), musicName ?: "music.m4a")
                    musicCachePath = copied.absolutePath
                    musicDurMs = readAudioDurationMs(copied.absolutePath).coerceAtLeast(400L)
                }
            }

            val existingSubs = if (!forceRetranscribe) {
                project.textOverlays
                    .filter { it.isSubtitle && it.text.isNotBlank() && it.endMs > it.startMs }
                    .sortedBy { it.startMs }
                    .map { ov ->
                        AiCaptionPlan(
                            startSec = ov.startMs / 1000.0,
                            endSec = ov.endMs / 1000.0,
                            text = ov.text.trim(),
                            speaker = ov.speakerId.coerceIn(1, 6)
                        )
                    }
            } else {
                emptyList()
            }

            val timelineSnapshot = AiTimelineInspector.buildCompactJsonSnapshot(
                project = project,
                safeZonePreset = state.safeZonePreset,
                userPrompt = userPrompt
            )
            val isEditedTimeline = project.clips.size > 1 ||
                project.textOverlays.isNotEmpty() ||
                project.audioTracks.size > 1 ||
                project.clips.any {
                    it.isColorModified ||
                        !it.isTransformDefault ||
                        it.isSpeedModified ||
                        it.isFadesModified ||
                        it.transitionInType != EditorTransitionType.NONE ||
                        it.isTrimModified
                }

            val copilotTurns = state.aiCopilotHistory.takeLast(6).map { "${it.prompt} -> ${it.summary}" }
            val fallbackAudio = project.audioTracks.firstOrNull { !it.muted }
            val req = AiServiceRequest(
                provider = provider,
                apiKey = apiKey,
                modelId = settings.modelIdFor(provider),
                customBaseUrl = settings.baseUrlFor(provider),
                userPrompt = userPrompt,
                targetClipId = targetClip?.id.orEmpty(),
                videoPath = targetClip?.effectivePlaybackPath ?: fallbackAudio?.effectivePlaybackPath.orEmpty(),
                durationMs = targetClip?.sourceDurationMs ?: fallbackAudio?.trimmedDurationMs ?: project.totalDurationMs.coerceAtLeast(3_000L),
                width = targetClip?.width ?: 1080,
                height = targetClip?.height ?: 1920,
                hasAudio = targetClip?.hasAudio ?: (fallbackAudio != null),
                musicCachePath = musicCachePath,
                musicUriString = musicUriStr,
                musicDisplayName = musicName,
                musicDurationMs = musicDurMs,
                forceRetranscribe = forceRetranscribe,
                existingProjectSubtitles = existingSubs,
                safeZonePresetLabel = state.safeZonePreset.label,
                timelineSnapshotSummary = timelineSnapshot,
                isTimelineEdited = isEditedTimeline || targetClip == null,
                projectClipsSnapshot = project.clips,
                preferOfflineWhisper = settings.autoUseOfflineWhisper,
                selectedWhisperModel = settings.selectedWhisperModel,
                customEditingRules = settings.customEditingRules,
                copilotHistory = copilotTurns,
                baseProject = project,
                safeZonePreset = state.safeZonePreset,
                timelineDurationMs = project.totalDurationMs.coerceAtLeast(3_000L),
                baseProjectRevision = project.revision
            )
            lastAiMagicPrompt = userPrompt

            val svc = aiService
            if (svc != null && aiServiceBound) {
                bindAiServiceIfNeeded(startForeground = true)
                svc.startAiJob(req)
            } else {
                pendingServiceRequest = req
                bindAiServiceIfNeeded(startForeground = true)
            }
        }
    }

    private var lastAiMagicPrompt: String = ""

    private fun applyCompletedAiPlan(result: AiServiceJobState.Completed) {
        val currentProject = _uiState.value.project ?: return
        val usePatchMode = AiToolExecutor.shouldUsePatchMode(
            plan = result.plan,
            baseProject = currentProject,
            analysisEditedFlag = result.analysis.isTimelineEdited
        )
        val hasRevisionConflict = currentProject.revision != result.baseProjectRevision
        val previewEnabled = _uiState.value.aiProviderSettings.previewPlanBeforeApply || hasRevisionConflict
        if (previewEnabled) {
            val effectiveOps = if (usePatchMode) {
                AiToolExecutor.resolveEffectiveOperationsForMultiClip(result.plan, currentProject)
            } else {
                emptyList()
            }
            val validation = if (usePatchMode) {
                AiPlanValidator.validate(currentProject, effectiveOps, _uiState.value.safeZonePreset)
            } else null
            val lines = if (validation != null) {
                validation.actionLines
            } else {
                listOf(
                    "Build ${result.plan.clips.size} cuts (${result.plan.aspectRatio})",
                    "Add ${result.plan.captions.size} subtitles",
                    "Apply ${result.plan.colorPreset} color grade"
                )
            }
            val validOps = validation?.validOps.orEmpty()
            val conflictMsg = if (hasRevisionConflict) {
                "Timeline changed (rev ${result.baseProjectRevision} → ${currentProject.revision}) while AI was running. " +
                    if (validation != null) {
                        val skipped = validation.issues.count { it.wasSkipped }
                        "Re-validated ${validOps.size} valid" + (if (skipped > 0) ", $skipped skipped." else ".")
                    } else {
                        "Review before applying or re-run AI."
                    }
            } else null
            _uiState.update {
                it.copy(
                    aiMagicState = AiMagicEditState.Idle,
                    aiPendingPlanPreview = AiPendingPlanPreview(
                        prompt = lastAiMagicPrompt.ifBlank { "AI Magic Edit" },
                        plan = result.plan,
                        analysis = result.analysis,
                        targetClipId = result.targetClipId,
                        usePatchMode = usePatchMode,
                        actionLines = lines,
                        validationIssues = validation?.issues.orEmpty(),
                        musicCachePath = result.musicCachePath,
                        musicUriString = result.musicUriString,
                        musicDisplayName = result.musicDisplayName,
                        musicDurationMs = result.musicDurationMs,
                        baseProjectRevision = currentProject.revision,
                        operations = validOps,
                        approvedOpIndices = validOps.indices.toSet(),
                        hasRevisionConflict = hasRevisionConflict,
                        conflictMessage = conflictMsg,
                        cachedSrtCues = result.cachedSrtCues
                    )
                )
            }
            if (conflictMsg != null) emit(EditorEvent.ShowMessage(conflictMsg))
            return
        }
        commitAiPlanToTimeline(
            result = result,
            promptLabel = lastAiMagicPrompt.ifBlank { "AI Magic Edit" },
            approvedOpsOverride = null,
            expectedRevision = result.baseProjectRevision
        )
    }

    private fun commitAiPlanToTimeline(
        result: AiServiceJobState.Completed,
        promptLabel: String,
        approvedOpsOverride: List<AiEditOperation>? = null,
        expectedRevision: Long? = null
    ) {
        val currentProject = _uiState.value.project ?: return
        val requestedTargetSec = AiPostEditVerifier.parseRequestedDurationSec(promptLabel) ?: result.plan.targetDurationSec
        val lowerPrompt = promptLabel.lowercase(java.util.Locale.US)
        val userAskedNoCaptions = Regex("""\b(remove|delete|clear|hide|no|without|strip|turn off|disable)\s+(?:all\s+|the\s+)?(?:captions?|subtitles?|subs?)\b""").containsMatchIn(lowerPrompt)
        val cachedSrtFallback = if (userAskedNoCaptions) emptyList() else result.cachedSrtCues
        val effectiveCaptionsFallback = if (userAskedNoCaptions) {
            result.plan.captions
        } else {
            result.plan.captions.ifEmpty { cachedSrtFallback }
        }

        if (expectedRevision != null && currentProject.revision != expectedRevision) {
            val usePatch = AiToolExecutor.shouldUsePatchMode(
                plan = result.plan,
                baseProject = currentProject,
                analysisEditedFlag = result.analysis.isTimelineEdited,
                userPrompt = promptLabel
            )
            val revalidated = AiToolExecutor.revalidatePendingPreview(
                currentProject = currentProject,
                pending = AiPendingPlanPreview(
                    prompt = promptLabel,
                    plan = result.plan,
                    analysis = result.analysis,
                    targetClipId = result.targetClipId,
                    usePatchMode = usePatch,
                    actionLines = emptyList(),
                    musicCachePath = result.musicCachePath,
                    musicUriString = result.musicUriString,
                    musicDisplayName = result.musicDisplayName,
                    musicDurationMs = result.musicDurationMs,
                    baseProjectRevision = expectedRevision,
                    operations = approvedOpsOverride.orEmpty(),
                    cachedSrtCues = cachedSrtFallback
                ),
                safeZonePreset = _uiState.value.safeZonePreset
            )
            _uiState.update { it.copy(aiPendingPlanPreview = revalidated, aiMagicState = AiMagicEditState.Idle) }
            emit(EditorEvent.ShowMessage(revalidated.conflictMessage ?: "Timeline changed; AI plan requires review."))
            return
        }
        val sourceClip = currentProject.clips.firstOrNull { it.id == result.targetClipId }
            ?: currentProject.clips.firstOrNull { !it.isImage }

        val initialPatchMode = AiToolExecutor.shouldUsePatchMode(
            plan = result.plan,
            baseProject = currentProject,
            analysisEditedFlag = result.analysis.isTimelineEdited,
            userPrompt = promptLabel
        )
        val hasCuttingOp = (approvedOpsOverride ?: result.plan.operations).any {
            it.op.lowercase(java.util.Locale.US) in setOf("trim_clip", "split_clip", "delete_clip", "set_clip_speed")
        }
        val forceRebuildForDuration = sourceClip != null &&
            currentProject.clips.size == 1 &&
            !result.analysis.isTimelineEdited &&
            requestedTargetSec != null &&
            currentProject.totalDurationMs > (requestedTargetSec * 1150.0).toLong() &&
            (!hasCuttingOp || result.plan.clips.isNotEmpty())
        val usePatchMode = (initialPatchMode && !forceRebuildForDuration) || sourceClip == null

        if (!usePatchMode && sourceClip == null) {
            emit(EditorEvent.ShowMessage("No video clip available for cut rebuild; import a clip or use patch edits."))
            return
        }

        flushContinuousEditIfNeeded()
        val prevHistorySnapshot = _uiState.value.aiCopilotHistory
        val safeZone = _uiState.value.safeZonePreset
        val freezeDir = File(getApplication<Application>().cacheDir, "editor_clips")

        viewModelScope.launch {
            val (patchExec, updatedProject) = withContext(Dispatchers.Default) {
                val exec = if (usePatchMode) {
                    val effectiveOps = approvedOpsOverride
                        ?: AiToolExecutor.resolveEffectiveOperationsForMultiClip(result.plan, currentProject)
                    AiToolExecutor.applyOperationsToProject(
                        baseProject = currentProject,
                        operations = effectiveOps,
                        captionsFallback = effectiveCaptionsFallback,
                        safeZonePreset = safeZone,
                        musicCachePath = result.musicCachePath,
                        musicUriString = result.musicUriString,
                        musicDisplayName = result.musicDisplayName,
                        musicDurationMs = result.musicDurationMs,
                        clipDigests = result.analysis.clipDigests,
                        faceSamples = result.analysis.faceSamples,
                        freezeFrameDir = freezeDir,
                        targetClipId = result.targetClipId.takeIf { it.isNotBlank() },
                        targetClipSourceUri = sourceClip?.sourceUriString
                    )
                } else {
                    null
                }
                val rebuilt = exec?.project ?: AiTimelineBuilder.applyPlanToProject(
                    baseProject = currentProject,
                    sourceClip = sourceClip!!,
                    plan = result.plan,
                    beatTimestampsSec = result.analysis.beatTimestampsSec,
                    speechWindows = result.analysis.fineSpeechWindows.ifEmpty { result.analysis.speechRanges },
                    musicCachePath = result.musicCachePath,
                    musicUriString = result.musicUriString,
                    musicDisplayName = result.musicDisplayName,
                    musicDurationMs = result.musicDurationMs,
                    targetDurationOverrideSec = requestedTargetSec,
                    silenceRanges = result.analysis.silenceRanges,
                    cachedCaptionsFallback = cachedSrtFallback
                )
                exec to rebuilt
            }

            if (patchExec?.transaction?.rolledBack == true) {
                val reason = patchExec.transaction.rollbackReason ?: "Timeline invariant check failed"
                val failTurn = AiCopilotTurn(
                    id = UUID.randomUUID().toString(),
                    prompt = promptLabel.take(120),
                    summary = "Rolled back AI session: $reason",
                    appliedCount = 0,
                    skippedCount = patchExec.skippedCount,
                    isError = true
                )
                _uiState.update {
                    it.copy(
                        aiMagicState = AiMagicEditState.Idle,
                        aiCopilotHistory = (it.aiCopilotHistory + failTurn).takeLast(20)
                    )
                }
                emit(EditorEvent.ShowMessage("AI edit rolled back safely: $reason"))
                return@launch
            }

            val qcReport = withContext(Dispatchers.Default) {
                AiPostEditVerifier.verifyAndAutoFix(
                    beforeProject = currentProject,
                    afterProject = updatedProject,
                    safeZonePreset = safeZone,
                    clipDigests = result.analysis.clipDigests,
                    targetDurationSec = requestedTargetSec,
                    autoFix = true
                )
            }

            val stampedProject = qcReport.repairedProject.copy(
                updatedAtMs = System.currentTimeMillis(),
                revision = currentProject.revision + 1L
            )
            pushUndoSnapshot(currentProject, prevHistorySnapshot, label = "Undo AI Session")

            val firstCutId = if (usePatchMode) {
                _uiState.value.activeClipId?.takeIf { id -> stampedProject.clips.any { it.id == id } }
                    ?: stampedProject.clips.firstOrNull()?.id
            } else {
                stampedProject.clips.firstOrNull()?.id
            }
            val nextPlayheadMs = if (usePatchMode) {
                _uiState.value.playheadMs.coerceIn(0L, stampedProject.totalDurationMs.coerceAtLeast(0L))
            } else {
                0L
            }

            val baseMessage = if (patchExec != null) {
                val detail = patchExec.summaryNotes.take(3).joinToString(" · ")
                val skipTag = if (patchExec.skippedCount > 0) " (${patchExec.skippedCount} skipped)" else ""
                if (detail.isNotBlank()) {
                    "Applied ${patchExec.appliedCount} edits$skipTag: $detail."
                } else {
                    "Applied ${patchExec.appliedCount} AI tool edits$skipTag."
                }
            } else {
                val cutCount = stampedProject.clips.size
                val subCount = stampedProject.textOverlays.size
                val gradeName = stampedProject.clips.firstOrNull()?.colorGrade?.presetName ?: "Custom"
                val cacheNote = if (result.analysis.usedCachedSrt) " · Reused saved SRT" else " · Saved SRT"
                "Applied $cutCount cuts, $subCount captions & $gradeName color (${result.plan.aspectRatio})$cacheNote."
            }
            val autoFixNote = if (qcReport.autoFixedCount > 0) {
                " Auto-fixed ${qcReport.autoFixedCount}: ${qcReport.autoFixedNotes.take(2).joinToString(", ")}."
            } else ""
            val message = if (qcReport.hasCritical) {
                val critSummary = qcReport.criticalIssues.take(2).joinToString("; ") { it.message }
                "QC warning (${qcReport.criticalIssues.size} critical): $critSummary.$autoFixNote"
            } else {
                baseMessage + autoFixNote
            }

            val turn = AiCopilotTurn(
                id = UUID.randomUUID().toString(),
                prompt = promptLabel.take(120),
                summary = message,
                appliedCount = patchExec?.appliedCount ?: stampedProject.clips.size,
                skippedCount = patchExec?.skippedCount ?: 0,
                isError = qcReport.hasCritical
            )

            _uiState.update {
                it.copy(
                    project = stampedProject,
                    activeClipId = firstCutId,
                    activeAudioClipId = null,
                    activeTextId = null,
                    selectedTimelineKeys = firstCutId?.let { id ->
                        setOf(timelineItemKey(EditorTrackType.VIDEO, id))
                    } ?: emptySet(),
                    playheadMs = nextPlayheadMs,
                    isPlaying = false,
                    hasUnsavedChanges = true,
                    canUndo = undoStack.isNotEmpty(),
                    canRedo = redoStack.isNotEmpty(),
                    showAiMagicSheet = false,
                    aiForceRetranscribe = false,
                    aiMagicState = AiMagicEditState.Idle,
                    aiCopilotHistory = (it.aiCopilotHistory + turn).takeLast(20)
                )
            }
            if (sourceClip != null) refreshCachedAiSrtInfo(sourceClip)

            updatedProject.clips.forEach { clip -> loadClipVisuals(clip) }
            updatedProject.audioTracks.forEach { aud ->
                loadAudioWaveform(aud.id, aud.effectivePlaybackPath, aud.durationMs)
            }

            // Materialize reversed MP4s on disk if AI tool marked any clip isReversed without an existing file
            val pendingReverseClips = updatedProject.clips.filter { c ->
                !c.isImage && c.isReversed && (c.reversedCachePath.isNullOrBlank() || !File(c.reversedCachePath).exists())
            }
            if (pendingReverseClips.isNotEmpty()) {
                val origClipsById = currentProject.clips.associateBy { it.id }
                val origAudiosById = currentProject.audioTracks.associateBy { it.id }
                launch {
                    pendingReverseClips.forEach { revClip ->
                        val outPath = revClip.reversedCachePath?.takeIf { it.isNotBlank() } ?: return@forEach
                        val origClip = origClipsById[revClip.id]
                        val srcPath = origClip?.cachePath ?: revClip.cachePath
                        val srcTrimStart = origClip?.trimStartMs ?: revClip.trimStartMs
                        val srcTrimDur = (origClip?.trimmedSourceMs ?: revClip.trimmedSourceMs).coerceAtLeast(250L)
                        val srcHasAudio = origClip?.hasAudio ?: revClip.hasAudio
                        val outFile = File(outPath).apply { parentFile?.mkdirs() }
                        val ok = withContext(Dispatchers.IO) {
                            runCatching {
                                MediaProcessor.ensureEngineInitialized()
                                reverseSegmentToFile(
                                    srcPath = srcPath,
                                    startMs = srcTrimStart,
                                    durationMs = srcTrimDur,
                                    hasAudio = srcHasAudio,
                                    outFile = outFile
                                )
                                true
                            }.getOrDefault(false)
                        }
                        val latestProj = _uiState.value.project ?: return@forEach
                        if (ok && outFile.exists() && outFile.length() > 0L) {
                            val linkId = revClip.linkGroupId
                            val patched = latestProj.copy(
                                clips = latestProj.clips.map { c ->
                                    if (c.id == revClip.id) {
                                        c.copy(
                                            isReversed = true,
                                            reversedCachePath = outFile.absolutePath,
                                            sourceDurationMs = srcTrimDur,
                                            trimStartMs = 0L,
                                            trimEndMs = srcTrimDur
                                        )
                                    } else c
                                },
                                audioTracks = if (linkId != null) {
                                    latestProj.audioTracks.map { a ->
                                        if (a.linkGroupId == linkId && !latestProj.isTrackLocked(a.trackId)) {
                                            val audDur = (origAudiosById[a.id]?.trimmedSourceMs ?: a.trimmedSourceMs).coerceAtLeast(250L)
                                            a.copy(
                                                isReversed = true,
                                                reversedCachePath = outFile.absolutePath,
                                                durationMs = audDur,
                                                trimStartMs = 0L,
                                                trimEndMs = audDur
                                            )
                                        } else a
                                    }
                                } else latestProj.audioTracks
                            ).ensureTracksAndClamp()
                            _uiState.update { it.copy(project = patched, hasUnsavedChanges = true) }
                            patched.clips.firstOrNull { it.id == revClip.id }?.let { updatedClip ->
                                _filmstrips.update { it - revClip.id }
                                loadClipVisuals(updatedClip)
                            }
                            if (linkId != null) {
                                patched.audioTracks.firstOrNull { it.linkGroupId == linkId }?.let { updatedAud ->
                                    loadAudioWaveform(updatedAud.id, updatedAud.effectivePlaybackPath, updatedAud.durationMs)
                                }
                            }
                        } else {
                            runCatching { outFile.delete() }
                            val linkId = revClip.linkGroupId
                            val durSec = (revClip.effectiveDurationMs / 1000.0).coerceAtLeast(0.25)
                            val reverted = latestProj.copy(
                                clips = latestProj.clips.map { c ->
                                    if (c.id == revClip.id) {
                                        val restoredKfs = origClip?.keyframes ?: c.keyframes.mapValues { (_, list) ->
                                            list.map { kf -> kf.copy(timeOffsetSec = (durSec - kf.timeOffsetSec).coerceIn(0.0, durSec)) }
                                                .sortedBy { it.timeOffsetSec }
                                        }
                                        c.copy(
                                            isReversed = false,
                                            reversedCachePath = origClip?.reversedCachePath,
                                            sourceDurationMs = origClip?.sourceDurationMs ?: c.sourceDurationMs,
                                            trimStartMs = origClip?.trimStartMs ?: c.trimStartMs,
                                            trimEndMs = origClip?.trimEndMs ?: c.trimEndMs,
                                            keyframes = restoredKfs
                                        )
                                    } else c
                                },
                                audioTracks = if (linkId != null) {
                                    latestProj.audioTracks.map { a ->
                                        if (a.linkGroupId == linkId && !latestProj.isTrackLocked(a.trackId)) {
                                            val origAud = origAudiosById[a.id]
                                            val audDurSec = (a.trimmedDurationMs / 1000.0).coerceAtLeast(0.25)
                                            val restoredAudKfs = origAud?.keyframes ?: a.keyframes.mapValues { (_, list) ->
                                                list.map { kf -> kf.copy(timeOffsetSec = (audDurSec - kf.timeOffsetSec).coerceIn(0.0, audDurSec)) }
                                                    .sortedBy { it.timeOffsetSec }
                                            }
                                            a.copy(
                                                isReversed = false,
                                                reversedCachePath = origAud?.reversedCachePath,
                                                durationMs = origAud?.durationMs ?: a.durationMs,
                                                trimStartMs = origAud?.trimStartMs ?: a.trimStartMs,
                                                trimEndMs = origAud?.trimEndMs ?: a.trimEndMs,
                                                keyframes = restoredAudKfs
                                            )
                                        } else a
                                    }
                                } else latestProj.audioTracks
                            ).ensureTracksAndClamp()
                            _uiState.update { it.copy(project = reverted) }
                            emit(EditorEvent.ShowMessage("Couldn't reverse '${revClip.displayName}'. Kept clip forward."))
                        }
                    }
                }
            }
            emit(EditorEvent.ShowMessage(message))
        }
    }

    fun openAiSubtitlesSheet() {
        val currentProject = _uiState.value.project
        if (currentProject == null || (currentProject.clips.none { !it.isImage } && currentProject.audioTracks.isEmpty())) {
            emit(EditorEvent.ShowMessage("Import a video or audio track before generating subtitles."))
            return
        }
        refreshCachedAiSrtInfo()
        val app = getApplication<Application>()
        viewModelScope.launch {
            val settings = ApiKeyManager.getSettings(app)
            OfflineWhisperManager.refreshState(app, settings.selectedWhisperModel)
            _uiState.update {
                it.copy(
                    aiProviderSettings = settings,
                    installedWhisperModels = OfflineWhisperManager.installedModels(app),
                    showAiSubtitlesSheet = true,
                    showAiMagicSheet = false,
                    aiForceRetranscribe = if (it.aiSubtitlesState is AiSubtitlesState.Running) it.aiForceRetranscribe else false,
                    aiSubtitlesState = if (it.aiSubtitlesState is AiSubtitlesState.Running) it.aiSubtitlesState else AiSubtitlesState.Idle
                )
            }
        }
    }

    fun dismissAiSubtitlesSheet() {
        if (_uiState.value.aiSubtitlesState is AiSubtitlesState.Running) return
        _uiState.update {
            it.copy(
                showAiSubtitlesSheet = false,
                aiForceRetranscribe = false,
                aiSubtitlesState = AiSubtitlesState.Idle
            )
        }
    }

    fun setAiSubtitlesMultiSpeaker(enabled: Boolean) {
        _uiState.update { it.copy(aiSubtitlesMultiSpeaker = enabled) }
    }

    fun cancelAiSubtitles() {
        pendingServiceRequest = null
        aiService?.cancelCurrentJob()
        _uiState.update { it.copy(aiSubtitlesState = AiSubtitlesState.Idle) }
    }

    fun runAiSubtitles() {
        val state = _uiState.value
        if (state.aiSubtitlesState is AiSubtitlesState.Running || state.aiMagicState is AiMagicEditState.Running) return
        val project = state.project ?: return
        val targetClip = state.activeClip?.takeIf { !it.isImage }
            ?: project.clips.firstOrNull { !it.isImage }
        val fallbackAudio = if (targetClip == null) {
            state.activeAudioClip ?: project.audioTracks.firstOrNull { !it.muted } ?: project.audioTracks.firstOrNull()
        } else null
        if (targetClip == null && fallbackAudio == null) {
            _uiState.update {
                it.copy(aiSubtitlesState = AiSubtitlesState.Failed("Import a video or audio track first."))
            }
            return
        }
        viewModelScope.launch {
            val app = getApplication<Application>()
            val settings = ApiKeyManager.getSettings(app)
            val provider = settings.selectedProvider
            val apiKey = ApiKeyManager.getApiKey(app, provider).orEmpty()
            val resolvedWhisperModel = OfflineWhisperManager.resolveBestInstalledModel(app, settings.selectedWhisperModel)
            val whisperReady = resolvedWhisperModel != null
            val useOfflineWhisper = whisperReady && (settings.autoUseOfflineWhisper || !provider.supportsAudioUpload || apiKey.isBlank())

            if (!useOfflineWhisper && (!provider.supportsAudioUpload || apiKey.isBlank())) {
                _uiState.update {
                    it.copy(
                        aiSubtitlesState = AiSubtitlesState.Failed(
                            "Download an offline Whisper model below, or connect an audio-capable AI key."
                        )
                    )
                }
                return@launch
            }
            KrypticDiagnostics.log(
                category = "ai_subtitles",
                action = "job_start",
                details = "engine=${if (useOfflineWhisper) (resolvedWhisperModel?.id ?: "whisper") else provider.id}, scope=${state.aiSubtitleScope.name}, force=${state.aiForceRetranscribe}"
            )
            cancelLazyPreviewProxyGeneration()
            _uiState.update {
                it.copy(
                    isPlaying = false,
                    aiSubtitlesState = AiSubtitlesState.Running(
                        0.04f,
                        if (useOfflineWhisper) "Starting offline ${resolvedWhisperModel?.displayName ?: "Whisper"}…" else "Preparing audio for subtitles…"
                    )
                )
            }
            val resolvedTargetId = targetClip?.id ?: fallbackAudio!!.id
            val resolvedPath = targetClip?.effectivePlaybackPath ?: fallbackAudio!!.effectivePlaybackPath
            val resolvedDurMs = targetClip?.sourceDurationMs ?: fallbackAudio!!.durationMs
            val videoClips = if (targetClip == null) {
                emptyList()
            } else if (state.aiSubtitleScope == AiSubtitleScope.ALL_SPEAKING_CLIPS) {
                project.clips.filter { !it.isImage }.sortedBy { it.timelineStartMs }
            } else {
                listOf(targetClip)
            }
            val targets = if (videoClips.isNotEmpty()) {
                videoClips.map { c ->
                    AiSubtitleClipTarget(
                        clipId = c.id,
                        displayName = c.displayName,
                        videoPath = c.effectivePlaybackPath,
                        durationMs = c.sourceDurationMs,
                        width = c.width,
                        height = c.height,
                        hasAudio = c.hasAudio,
                        isMuted = c.muted
                    )
                }
            } else {
                listOf(
                    AiSubtitleClipTarget(
                        clipId = fallbackAudio!!.id,
                        displayName = fallbackAudio.displayName,
                        videoPath = fallbackAudio.effectivePlaybackPath,
                        durationMs = fallbackAudio.durationMs,
                        width = 1080,
                        height = 1920,
                        hasAudio = true,
                        isMuted = fallbackAudio.muted
                    )
                )
            }
            val req = AiServiceRequest(
                provider = provider,
                apiKey = apiKey,
                modelId = settings.modelIdFor(provider),
                customBaseUrl = settings.baseUrlFor(provider),
                userPrompt = "",
                targetClipId = resolvedTargetId,
                videoPath = resolvedPath,
                durationMs = resolvedDurMs,
                width = targetClip?.width ?: 1080,
                height = targetClip?.height ?: 1920,
                hasAudio = targetClip?.hasAudio ?: true,
                musicCachePath = null,
                musicUriString = null,
                musicDisplayName = null,
                musicDurationMs = 0L,
                forceRetranscribe = state.aiForceRetranscribe,
                mode = AiServiceMode.SUBTITLES_ONLY,
                detectMultiSpeaker = state.aiSubtitlesMultiSpeaker,
                safeZonePresetLabel = state.safeZonePreset.label,
                subtitleTargets = targets,
                preferOfflineWhisper = useOfflineWhisper,
                selectedWhisperModel = settings.selectedWhisperModel
            )
            val svc = aiService
            if (svc != null && aiServiceBound) {
                bindAiServiceIfNeeded(startForeground = true)
                svc.startAiJob(req)
            } else {
                pendingServiceRequest = req
                bindAiServiceIfNeeded(startForeground = true)
            }
        }
    }

    private fun applyCompletedAiSubtitles(result: AiServiceJobState.SubtitlesCompleted) {
        val currentProject = _uiState.value.project ?: return
        val sourceClip = currentProject.clips.firstOrNull { it.id == result.targetClipId }
            ?: currentProject.clips.firstOrNull { !it.isImage }
        val sourceAudio = if (sourceClip == null) {
            currentProject.audioTracks.firstOrNull { it.id == result.targetClipId }
                ?: currentProject.audioTracks.firstOrNull()
        } else null
        if (sourceClip == null && sourceAudio == null) return

        flushContinuousEditIfNeeded()
        pushUndoSnapshot(currentProject)

        val subtitleTrackId = EditorTextOverlay.DEFAULT_SUBTITLE_TRACK_ID
        val matchingSourceClips = if (sourceClip != null) {
            currentProject.clips.filter { c ->
                !c.isImage && (c.id == sourceClip.id || (
                    !c.isReversed && !c.muted && (
                        c.effectivePlaybackPath == sourceClip.effectivePlaybackPath ||
                            c.cachePath == sourceClip.cachePath ||
                            (sourceClip.sourceUriString.isNotBlank() && c.sourceUriString == sourceClip.sourceUriString)
                        )
                    ))
            }.ifEmpty { listOf(sourceClip) }
        } else emptyList()
        val overlays = if (matchingSourceClips.isNotEmpty()) {
            AiTimelineBuilder.remapSourceCaptionsToTimeline(
                captions = result.captions,
                timelineClips = matchingSourceClips,
                subtitleTrackId = subtitleTrackId,
                speechWindows = result.speechWindows
            )
        } else {
            val aud = sourceAudio!!
            result.captions.mapNotNull { cue ->
                val srcStartMs = (cue.startSec * 1000.0).toLong().coerceIn(aud.trimStartMs, aud.trimEndMs)
                val srcEndMs = (cue.endSec * 1000.0).toLong().coerceIn(srcStartMs, aud.trimEndMs)
                if (srcEndMs - srcStartMs < 100L) return@mapNotNull null
                val tlStart = aud.startOffsetMs + ((srcStartMs - aud.trimStartMs) / aud.speed).toLong()
                val tlEnd = (aud.startOffsetMs + ((srcEndMs - aud.trimStartMs) / aud.speed).toLong()).coerceAtLeast(tlStart + 150L)
                EditorTextOverlay(
                    trackId = subtitleTrackId,
                    text = cue.text,
                    startMs = tlStart,
                    endMs = tlEnd,
                    isSubtitle = true,
                    speakerId = cue.speaker.coerceIn(1, 6),
                    colorHex = SrtParser.speakerColorFor(cue.speaker),
                    highlightedWordIndices = SubtitleHighlightUtil.indicesForHighlightWords(cue.text, cue.highlightWords)
                )
            }
        }
        val nonTargetOverlays = if (matchingSourceClips.isNotEmpty()) {
            currentProject.textOverlays.filterNot { ov ->
                ov.isSubtitle && ov.trackId == subtitleTrackId && matchingSourceClips.any { mc ->
                    ov.startMs < mc.timelineEndMs && ov.endMs > mc.timelineStartMs
                }
            }
        } else {
            val aud = sourceAudio!!
            currentProject.textOverlays.filterNot { ov ->
                ov.isSubtitle && ov.trackId == subtitleTrackId &&
                    ov.startMs < aud.timelineEndMs && ov.endMs > aud.startOffsetMs
            }
        }
        val updatedProject = currentProject.copy(
            textOverlays = (nonTargetOverlays + overlays).sortedBy { it.startMs },
            updatedAtMs = System.currentTimeMillis()
        ).ensureTracksAndClamp()

        _uiState.update {
            it.copy(
                project = updatedProject,
                activeTextId = overlays.firstOrNull()?.id,
                isPlaying = false,
                hasUnsavedChanges = true,
                canUndo = undoStack.isNotEmpty(),
                canRedo = redoStack.isNotEmpty(),
                showAiSubtitlesSheet = false,
                showSubtitleStudio = false,
                aiForceRetranscribe = false,
                aiSubtitlesState = AiSubtitlesState.Idle
            )
        }
        if (sourceClip != null) refreshCachedAiSrtInfo(sourceClip)
        val spkLabel = if (result.speakerCount > 1) " · ${result.speakerCount} speakers" else ""
        val cacheLabel = if (result.usedCachedSrt) " (saved SRT)" else ""
        emit(EditorEvent.ShowMessage("Added ${overlays.size} subtitles$spkLabel$cacheLabel."))
    }

    private fun applyCompletedMultiSubtitles(result: AiServiceJobState.MultiSubtitlesCompleted) {
        val currentProject = _uiState.value.project ?: return
        flushContinuousEditIfNeeded()
        pushUndoSnapshot(currentProject)

        val subtitleTrackId = EditorTextOverlay.DEFAULT_SUBTITLE_TRACK_ID
        val newOverlays = mutableListOf<EditorTextOverlay>()
        val coveredRanges = mutableListOf<LongRange>()

        for (clipRes in result.clipResults) {
            val clip = currentProject.clips.firstOrNull { it.id == clipRes.clipId }
            if (clip != null) {
                coveredRanges += clip.timelineStartMs..clip.timelineEndMs
                val mapped = AiTimelineBuilder.remapSourceCaptionsToTimeline(
                    captions = clipRes.captions,
                    timelineClips = listOf(clip),
                    subtitleTrackId = subtitleTrackId,
                    speechWindows = clipRes.speechWindows
                )
                newOverlays += mapped
                continue
            }
            val aud = currentProject.audioTracks.firstOrNull { it.id == clipRes.clipId } ?: continue
            coveredRanges += aud.startOffsetMs..aud.timelineEndMs
            val safeSpeed = aud.speed.coerceAtLeast(0.1f)
            val mappedAudio = clipRes.captions.mapNotNull { cue ->
                val srcStartMs = (cue.startSec * 1000.0).toLong().coerceIn(aud.trimStartMs, aud.trimEndMs)
                val srcEndMs = (cue.endSec * 1000.0).toLong().coerceIn(srcStartMs, aud.trimEndMs)
                if (srcEndMs - srcStartMs < 100L) return@mapNotNull null
                val tlStart = aud.startOffsetMs + ((srcStartMs - aud.trimStartMs) / safeSpeed).toLong()
                val tlEnd = (aud.startOffsetMs + ((srcEndMs - aud.trimStartMs) / safeSpeed).toLong())
                    .coerceAtLeast(tlStart + 150L)
                EditorTextOverlay(
                    trackId = subtitleTrackId,
                    text = cue.text,
                    startMs = tlStart,
                    endMs = tlEnd,
                    isSubtitle = true,
                    speakerId = cue.speaker.coerceIn(1, 6),
                    colorHex = SrtParser.speakerColorFor(cue.speaker),
                    highlightedWordIndices = SubtitleHighlightUtil.indicesForHighlightWords(cue.text, cue.highlightWords)
                )
            }
            newOverlays += mappedAudio
        }

        val preserved = currentProject.textOverlays.filterNot { ov ->
            ov.isSubtitle && ov.trackId == subtitleTrackId && coveredRanges.any { range ->
                ov.startMs < range.last && ov.endMs > range.first
            }
        }
        val updatedProject = currentProject.copy(
            textOverlays = (preserved + newOverlays).sortedBy { it.startMs },
            updatedAtMs = System.currentTimeMillis()
        ).ensureTracksAndClamp()

        _uiState.update {
            it.copy(
                project = updatedProject,
                activeTextId = newOverlays.firstOrNull()?.id,
                isPlaying = false,
                hasUnsavedChanges = true,
                canUndo = undoStack.isNotEmpty(),
                canRedo = redoStack.isNotEmpty(),
                showAiSubtitlesSheet = false,
                showSubtitleStudio = false,
                aiForceRetranscribe = false,
                aiSubtitlesState = AiSubtitlesState.Idle
            )
        }
        refreshCachedAiSrtInfo()
        val spkLabel = if (result.maxSpeakerCount > 1) " · ${result.maxSpeakerCount} speakers" else ""
        val skipLabel = if (result.skippedNonDialogueCount > 0) " · Skipped ${result.skippedNonDialogueCount} non-dialogue" else ""
        val engineLabel = if (result.usedOfflineWhisper) " (Offline Whisper)" else ""
        emit(
            EditorEvent.ShowMessage(
                "Subtitled ${result.clipResults.size} clips (${newOverlays.size} cues)$spkLabel$skipLabel$engineLabel."
            )
        )
    }

    fun openSubtitleStudio() {
        _uiState.update {
            it.copy(
                isPlaying = false,
                showSubtitleStudio = true,
                isToolSheetExpanded = false
            )
        }
    }

    fun dismissSubtitleStudio() {
        _uiState.update { it.copy(showSubtitleStudio = false, isPlaying = false) }
    }

    fun applySubtitleStudioChanges(editedSubtitles: List<EditorTextOverlay>) {
        val currentProject = _uiState.value.project ?: return
        flushContinuousEditIfNeeded()
        pushUndoSnapshot(currentProject)

        val nonSubTexts = currentProject.textOverlays.filterNot { it.isSubtitle }
        val cleanedSubs = editedSubtitles
            .filter { it.text.isNotBlank() && it.endMs > it.startMs }
            .sortedBy { it.startMs }
            .map { it.copy(isSubtitle = true) }

        val updatedProject = currentProject.copy(
            textOverlays = (nonSubTexts + cleanedSubs).sortedBy { it.startMs },
            updatedAtMs = System.currentTimeMillis()
        ).ensureTracksAndClamp()

        _uiState.update {
            it.copy(
                project = updatedProject,
                showSubtitleStudio = false,
                isPlaying = false,
                hasUnsavedChanges = true,
                canUndo = undoStack.isNotEmpty(),
                canRedo = redoStack.isNotEmpty()
            )
        }

        // Persist updated SRT text back to on-device cache when project is single-clip untrimmed
        val sourceClip = updatedProject.clips.firstOrNull { !it.isImage }
        if (sourceClip != null && updatedProject.clips.count { !it.isImage } == 1 && sourceClip.trimStartMs == 0L) {
            viewModelScope.launch(Dispatchers.IO) {
                val app = getApplication<Application>()
                val sig = AiTranscriptCache.computeMediaSignature(sourceClip.effectivePlaybackPath, sourceClip.sourceDurationMs)
                val cues = cleanedSubs.map { ov ->
                    SrtCue(startMs = ov.startMs, endMs = ov.endMs, text = ov.text.trim(), speakerId = ov.speakerId.coerceIn(1, 6))
                }
                if (cues.isNotEmpty()) AiTranscriptCache.saveCachedSrtCues(app, sig, cues)
            }
        }
        emit(EditorEvent.ShowMessage("Saved ${cleanedSubs.size} subtitle cues."))
    }

    companion object {
        /**
         * Places an item of [itemDurationMs] near [requestedStartMs] on a track without overlapping
         * existing [intervals] and without shifting unrelated items.
         */
        fun resolveNonOverlappingStart(
            intervals: List<Pair<Long, Long>>,
            requestedStartMs: Long,
            itemDurationMs: Long
        ): Long {
            val safeReq = requestedStartMs.coerceAtLeast(0L)
            val dur = itemDurationMs.coerceAtLeast(250L)
            if (intervals.isEmpty()) return safeReq

            val sorted = intervals.sortedBy { it.first }
            fun overlapsAny(candidateStart: Long): Boolean {
                val candidateEnd = candidateStart + dur
                return sorted.any { (s, e) -> candidateStart < e && candidateEnd > s }
            }

            if (!overlapsAny(safeReq)) return safeReq

            // Collect valid non-overlapping candidate start anchors adjacent to neighbors or in gaps
            val candidates = mutableListOf<Long>()
            // 0L if it fits before first interval
            if (sorted.first().first >= dur) candidates += 0L
            for (i in sorted.indices) {
                val (s, e) = sorted[i]
                // Place right before interval i (ending at s)
                val beforeStart = s - dur
                if (beforeStart >= 0L && !overlapsAny(beforeStart)) {
                    candidates += beforeStart
                }
                // Place right after interval i (starting at e)
                if (!overlapsAny(e)) {
                    candidates += e
                }
            }
            return candidates.minByOrNull { abs(it - safeReq) }
                ?: sorted.maxOf { it.second }
        }

        fun expandMultiSelectionIds(
            project: EditorProject,
            keys: Set<String>
        ): Triple<Set<String>, Set<String>, Set<String>> {
            val selectedClipIds = project.clips
                .filter { timelineItemKey(EditorTrackType.VIDEO, it.id) in keys && !project.isTrackLocked(it.trackId) }
                .map { it.id }
                .toMutableSet()
            val selectedAudioIds = project.audioTracks
                .filter { timelineItemKey(EditorTrackType.AUDIO, it.id) in keys && !project.isTrackLocked(it.trackId) }
                .map { it.id }
                .toMutableSet()
            val selectedTextIds = project.textOverlays
                .filter { timelineItemKey(EditorTrackType.TEXT, it.id) in keys && !project.isTrackLocked(it.trackId) }
                .map { it.id }
                .toSet()

            val linkedGroupIds = buildSet {
                project.clips.filter { it.id in selectedClipIds }.mapNotNull { it.linkGroupId }.forEach { add(it) }
                project.audioTracks.filter { it.id in selectedAudioIds }.mapNotNull { it.linkGroupId }.forEach { add(it) }
            }
            if (linkedGroupIds.isNotEmpty()) {
                project.clips.filter { it.linkGroupId in linkedGroupIds && !project.isTrackLocked(it.trackId) }
                    .forEach { selectedClipIds += it.id }
                project.audioTracks.filter { it.linkGroupId in linkedGroupIds && !project.isTrackLocked(it.trackId) }
                    .forEach { selectedAudioIds += it.id }
            }
            return Triple(selectedClipIds, selectedAudioIds, selectedTextIds)
        }

        fun computeClampedMultiDelta(
            project: EditorProject,
            selectedClipIds: Set<String>,
            selectedAudioIds: Set<String>,
            selectedTextIds: Set<String>,
            deltaMs: Long
        ): Long {
            val movingClipStarts = project.clips.filter { it.id in selectedClipIds }.map { it.timelineStartMs }
            val movingAudioStarts = project.audioTracks.filter { it.id in selectedAudioIds }.map { it.startOffsetMs }
            val movingTextStarts = project.textOverlays.filter { it.id in selectedTextIds }.map { it.startMs }
            val minStart = (movingClipStarts + movingAudioStarts + movingTextStarts).minOrNull() ?: return 0L

            var safeDelta = deltaMs.coerceAtLeast(-minStart)

            fun clampDeltaForTrackIntervals(moving: List<Pair<Long, Long>>, static: List<Pair<Long, Long>>) {
                if (moving.isEmpty() || static.isEmpty()) return
                for ((ms, me) in moving) {
                    if (safeDelta < 0L) {
                        val nearestPrevEnd = static.filter { (_, oe) -> oe <= ms }.maxOfOrNull { it.second }
                        if (nearestPrevEnd != null) {
                            val minAllowed = nearestPrevEnd - ms
                            if (safeDelta < minAllowed) safeDelta = minAllowed
                        }
                    } else if (safeDelta > 0L) {
                        val nearestNextStart = static.filter { (os, _) -> os >= me }.minOfOrNull { it.first }
                        if (nearestNextStart != null) {
                            val maxAllowed = nearestNextStart - me
                            if (safeDelta > maxAllowed) safeDelta = maxAllowed
                        }
                    }
                }
            }

            project.videoTracks.forEach { tr ->
                val moving = project.clips.filter { it.trackId == tr.id && it.id in selectedClipIds }.map { it.timelineStartMs to it.timelineEndMs }
                val static = project.clips.filter { it.trackId == tr.id && it.id !in selectedClipIds }.map { it.timelineStartMs to it.timelineEndMs }
                clampDeltaForTrackIntervals(moving, static)
            }
            project.audioTimelineTracks.forEach { tr ->
                val moving = project.audioTracks.filter { it.trackId == tr.id && it.id in selectedAudioIds }.map { it.startOffsetMs to it.timelineEndMs }
                val static = project.audioTracks.filter { it.trackId == tr.id && it.id !in selectedAudioIds }.map { it.startOffsetMs to it.timelineEndMs }
                clampDeltaForTrackIntervals(moving, static)
            }
            project.textTracks.forEach { tr ->
                val moving = project.textOverlays.filter { it.trackId == tr.id && it.id in selectedTextIds }.map { it.startMs to it.endMs }
                val static = project.textOverlays.filter { it.trackId == tr.id && it.id !in selectedTextIds }.map { it.startMs to it.endMs }
                clampDeltaForTrackIntervals(moving, static)
            }
            return safeDelta
        }
    }
}

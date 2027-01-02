package com.example.ui.screens

import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.MovieCreation
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Title
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import android.util.Log
import com.example.R
import com.example.data.PreviewProxyManager
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Upload
import com.example.model.AiProvider
import com.example.model.AiSubtitleScope
import com.example.model.AnimatableProperty
import com.example.model.AspectRatioPreset
import com.example.model.OfflineWhisperModel
import com.example.model.EasingType
import com.example.model.EditorAudioTrack
import com.example.model.EditorClip
import com.example.model.EditorColorGrade
import com.example.model.EditorDraftSummary
import com.example.model.EditorExportSettings
import com.example.model.EditorProject
import com.example.model.EditorSheetType
import com.example.model.EditorTextOverlay
import com.example.model.EditorToolTab
import com.example.model.EditorTrackType
import com.example.model.EditorTransitionType
import com.example.model.EditorUiState
import com.example.model.ExportResolution
import com.example.model.FourKDownscaleOption
import com.example.model.FourKTranscodeState
import com.example.model.NewProjectConfig
import com.example.model.Pending4kImportPrompt
import com.example.ui.components.AmbientObsidianBackdrop
import com.example.ui.components.KrypticAiMagicBottomSheet
import com.example.ui.components.KrypticAiSubtitlesBottomSheet
import com.example.ui.components.KrypticEditorExpandedToolSheet
import com.example.ui.components.KrypticEditorExportBottomSheet
import com.example.ui.components.KrypticEditorTextInputDialogs
import com.example.ui.components.KrypticEditorTimeline
import com.example.ui.components.KrypticEditorToolBottomRail
import com.example.ui.components.KrypticEditorTopBar
import com.example.ui.components.KrypticEditorViewport
import com.example.ui.components.KrypticAiApiKeyDialog
import com.example.ui.components.KrypticSubtitleStudio
import com.example.ui.components.KrypticOpenSourceLicensesDialog
import com.example.ui.components.KrypticTabHeader
import com.example.ui.components.KrypticTimelineResizeHandle
import com.example.ui.components.computeFadeMultiplier
import com.example.ui.components.preloadTransitionTailFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.example.ui.components.formatShortTime
import com.example.ui.components.formatTimecode
import com.example.ui.components.timelineNaturalHeightDp
import com.example.ui.theme.KrypticMonoStyle
import kotlinx.coroutines.delay
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

@Composable
fun EditorScreen(
    uiState: EditorUiState,
    filmstrips: Map<String, List<Bitmap>>,
    waveforms: Map<String, List<Float>>,
    draftThumbnails: Map<String, Bitmap>,
    onPickClips: () -> Unit,
    onPickAudioTrack: () -> Unit,
    onPickSrt: () -> Unit,
    onSetPendingNewProjectConfig: (NewProjectConfig?) -> Unit,
    onOpenDraft: (String) -> Unit,
    onDeleteDraft: (String) -> Unit,
    onSaveDraft: () -> Unit,
    onSaveAndCloseProject: () -> Unit,
    onDiscardAndCloseProject: () -> Unit,
    onRenameProject: (String) -> Unit,
    onCommitContinuousEdit: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onSelectClip: (String) -> Unit,
    onSelectAudioClip: (String?) -> Unit,
    onSelectText: (String?) -> Unit,
    onClearSubSelection: () -> Unit,
    onClearAllSelection: () -> Unit,
    @Suppress("UNUSED_PARAMETER") onSetActiveTool: (EditorToolTab) -> Unit,
    onOpenSheet: (EditorSheetType) -> Unit,
    onNotifyTrackLocked: () -> Unit,
    onSetToolSheetExpanded: (Boolean) -> Unit,
    onToggleSnap: () -> Unit,
    onSetPlayheadMs: (Long) -> Unit,
    @Suppress("UNUSED_PARAMETER") onStepPlayhead: (Long) -> Unit,
    onTogglePlaying: () -> Unit,
    onSetPlaying: (Boolean) -> Unit,
    onTogglePreviewMuted: () -> Unit,
    onSetZoom: (Float) -> Unit,
    onTrimClipByDelta: (String, Boolean, Long) -> Unit,
    onResetClipTrim: (String) -> Unit,
    onTrimActive: (Long, Long) -> Unit,
    onMoveVideoClip: (String, String, Long) -> Unit,
    onSwapVideoClips: (String, String) -> Unit = { _, _ -> },
    onSetImageDuration: (Long, Boolean) -> Unit,
    onSplit: () -> Unit,
    onDuplicate: () -> Unit,
    onDuplicateClipById: (String) -> Unit,
    onDeleteClip: () -> Unit,
    onDeleteClipById: (String) -> Unit,
    @Suppress("UNUSED_PARAMETER") onMoveClip: (Int) -> Unit,
    onNudgeTimelineItem: (Long) -> Unit,
    onSetSpeed: (Float, Boolean) -> Unit,
    onToggleReverse: () -> Unit,
    onSetFades: (Long, Long) -> Unit,
    onUnlinkClip: (String) -> Unit,
    onUnlinkAudio: (String) -> Unit,
    onApplyPreset: (EditorColorGrade) -> Unit,
    onUpdateGrade: ((EditorColorGrade) -> EditorColorGrade) -> Unit,
    onApplyGradeToAllClips: () -> Unit,
    onSetAspectRatio: (AspectRatioPreset) -> Unit,
    onUpdateActiveClipTransform: (Boolean, (EditorClip) -> EditorClip) -> Unit,
    onResetActiveClipTransform: () -> Unit,
    onResetActiveTextTransform: () -> Unit,
    onRotate90: () -> Unit,
    onFlipH: () -> Unit,
    onFlipV: () -> Unit,
    onSetOpacity: (Float) -> Unit,
    onAddText: (String) -> Unit,
    onApplyStyleToAllSubtitles: (String) -> Unit,
    onDuplicateText: (String) -> Unit,
    onUpdateText: (String, Boolean, (EditorTextOverlay) -> EditorTextOverlay) -> Unit,
    onTrimTextByDelta: (String, Boolean, Long) -> Unit,
    onMoveTextOverlay: (String, String, Long, Long?) -> Unit,
    onDeleteText: (String) -> Unit,
    onSetClipVolume: (Float) -> Unit,
    onToggleClipMute: () -> Unit,
    onToggleClipMuteById: (String) -> Unit,
    onTrimAudioClip: (String, Long, Long) -> Unit,
    onTrimAudioClipByDelta: (String, Boolean, Long) -> Unit,
    onResetAudioClipTrim: (String) -> Unit,
    onMoveAudioClip: (String, String, Long) -> Unit,
    onSwapAudioClips: (String, String) -> Unit = { _, _ -> },
    onDuplicateAudioClip: (String) -> Unit,
    onUpdateAudioTrack: (String, Boolean, (EditorAudioTrack) -> EditorAudioTrack) -> Unit,
    onToggleAudioTrackMute: (String) -> Unit,
    onDeleteAudioTrack: (String) -> Unit,
    onAddTrack: (EditorTrackType) -> Unit,
    onRemoveTrack: (String) -> Unit,
    onToggleTrackVisibility: (String) -> Unit,
    onToggleTrackMute: (String) -> Unit,
    onToggleTrackLock: (String) -> Unit,
    onOpenExportSheet: () -> Unit,
    onDismissExportSheet: () -> Unit,
    onUpdateExportSettings: ((EditorExportSettings) -> EditorExportSettings) -> Unit,
    onStartExport: () -> Unit,
    onCancelExport: () -> Unit,
    onOpenUri: (Uri) -> Unit,
    onShareUri: (Uri) -> Unit,
    onSetAudioSpeed: (Float, Boolean) -> Unit = { _, _ -> },
    onSetClipFadesById: (String, Long, Long) -> Unit = { _, _, _ -> },
    onSetAudioFadesById: (String, Long, Long) -> Unit = { _, _, _ -> },
    onCloseGap: (String, Long, Long, Boolean) -> Unit = { _, _, _, _ -> },
    onCloseAllGaps: (String) -> Unit = {},
    onClearLeadingSpace: (String, Boolean) -> Unit = { _, _ -> },
    onSetClipTransition: (String, EditorTransitionType, Long, Boolean) -> Unit = { _, _, _, _ -> },
    onToggleMultiSelectMode: () -> Unit = {},
    onMoveSelectedTimelineItems: (Set<String>, Long, Boolean) -> Unit = { _, _, _ -> },
    onResetClipSpeed: () -> Unit = {},
    onResetClipColor: () -> Unit = {},
    onResetClipAudio: () -> Unit = {},
    onResetClipFades: () -> Unit = {},
    onResetAudioSpeed: () -> Unit = {},
    onResetAudioVolume: () -> Unit = {},
    onResetAudioFades: () -> Unit = {},
    onResetTextStyle: () -> Unit = {},
    onTapTimelineItem: (EditorTrackType, String, Boolean) -> Unit = { _, _, _ -> },
    onEnsureItemSelectedForMenu: (EditorTrackType, String) -> Unit = { _, _ -> },
    onDeleteSelected: () -> Unit = {},
    onOpenAiMagicSheet: () -> Unit = {},
    onDismissAiMagicSheet: () -> Unit = {},
    onOpenAiSubtitlesSheet: () -> Unit = {},
    onDismissAiSubtitlesSheet: () -> Unit = {},
    onSetAiSubtitlesMultiSpeaker: (Boolean) -> Unit = {},
    onStartAiSubtitles: () -> Unit = {},
    onCancelAiSubtitles: () -> Unit = {},
    onOpenSubtitleStudio: () -> Unit = {},
    onDismissSubtitleStudio: () -> Unit = {},
    onApplySubtitleStudioChanges: (List<EditorTextOverlay>) -> Unit = {},
    onOpenApiKeyDialog: () -> Unit = {},
    onDismissApiKeyDialog: () -> Unit = {},
    onVerifyAndSaveAiProviderConfig: (AiProvider, String?, String, String?) -> Unit = { _, _, _, _ -> },
    onSwitchActiveAiProvider: (AiProvider, String, String?) -> Unit = { _, _, _ -> },
    onResetAiProviderUsage: (AiProvider) -> Unit = {},
    onRefreshDiscoveredModels: (AiProvider, String?, String?) -> Unit = { _, _, _ -> },
    onCancelAiKeyVerification: () -> Unit = {},
    onClearAiProviderKey: (AiProvider) -> Unit = {},
    onResetAiKeyVerification: () -> Unit = {},
    onPickAiBackgroundMusic: () -> Unit = {},
    onClearAiBackgroundMusic: () -> Unit = {},
    onSetAiForceRetranscribe: (Boolean) -> Unit = {},
    onStartAiMagicEdit: (String) -> Unit = {},
    onCancelAiMagicEdit: () -> Unit = {},
    onStartOfflineWhisperDownload: () -> Unit = {},
    onCancelOfflineWhisperDownload: () -> Unit = {},
    onDeleteOfflineWhisperModel: () -> Unit = {},
    onSetAutoUseOfflineWhisper: (Boolean) -> Unit = {},
    onSetAiSubtitleScope: (AiSubtitleScope) -> Unit = {},
    onClearCopilotHistory: () -> Unit = {},
    onSetPreviewPlanBeforeApply: (Boolean) -> Unit = {},
    onSetCustomEditingRules: (String) -> Unit = {},
    onConfirmPendingAiPlan: () -> Unit = {},
    onDismissPendingAiPlan: () -> Unit = {},
    onTogglePendingAiOp: (Int) -> Unit = {},
    onResolvePending4kImport: (FourKDownscaleOption, Boolean) -> Unit = { _, _ -> },
    onCancel4kTranscode: () -> Unit = {},
    onToggleFillAspectFrame: () -> Unit = {},
    onToggleKeyframe: (AnimatableProperty) -> Unit = {},
    onMoveKeyframe: (AnimatableProperty, Double, Double, Boolean) -> Unit = { _, _, _, _ -> },
    onClearKeyframes: (AnimatableProperty?) -> Unit = {},
    onSetKeyframeEasing: (AnimatableProperty, EasingType) -> Unit = { _, _ -> },
    onJumpAdjacentKeyframe: (Boolean, AnimatableProperty?) -> Unit = { _, _ -> },
    onSeekToClipRelativeSec: (Long, Double) -> Unit = { _, _ -> },
    onCyclePreviewQuality: () -> Unit = {},
    onCycleSafeZonePreset: () -> Unit = {},
    onSetScrubbing: (Boolean) -> Unit = {},
    onSelectOfflineWhisperModel: (OfflineWhisperModel) -> Unit = {},
    diagnosticsEventCount: Int = 0,
    onDownloadDiagnosticsReport: () -> Unit = {},
    onShareDiagnosticsReport: () -> Unit = {},
    onClearDiagnosticsLogs: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    Kryptic4kImportOverlay(
        pendingPrompt = uiState.pending4kImportPrompt,
        transcodeState = uiState.fourKTranscodeState,
        onResolve = onResolvePending4kImport,
        onCancelTranscode = onCancel4kTranscode
    )

    val project = uiState.project
    if (project == null) {
        EditorStudioHome(
            savedDrafts = uiState.savedDrafts,
            draftThumbnails = draftThumbnails,
            isLoading = uiState.isLoadingMedia,
            hasActiveAiKey = uiState.aiProviderSettings.hasActiveKey,
            diagnosticsEventCount = diagnosticsEventCount,
            onDownloadDiagnosticsReport = onDownloadDiagnosticsReport,
            onShareDiagnosticsReport = onShareDiagnosticsReport,
            onClearDiagnosticsLogs = onClearDiagnosticsLogs,
            onOpenApiKeySettings = onOpenApiKeyDialog,
            onNewProject = { cfg ->
                onSetPendingNewProjectConfig(cfg)
                onPickClips()
            },
            onOpenDraft = onOpenDraft,
            onDeleteDraft = onDeleteDraft,
            modifier = modifier
        )
        if (uiState.showApiKeyDialog) {
            KrypticAiApiKeyDialog(
                settings = uiState.aiProviderSettings,
                verificationState = uiState.aiKeyVerificationState,
                usageMap = uiState.aiUsageMap,
                discoveredModelsMap = uiState.discoveredModelsMap,
                onVerifyAndSaveConfig = onVerifyAndSaveAiProviderConfig,
                onSwitchProvider = onSwitchActiveAiProvider,
                onRefreshModels = onRefreshDiscoveredModels,
                onCancelVerification = onCancelAiKeyVerification,
                onResetUsage = onResetAiProviderUsage,
                onClearKey = onClearAiProviderKey,
                onResetVerification = onResetAiKeyVerification,
                offlineWhisperState = uiState.offlineWhisperState,
                installedWhisperModels = uiState.installedWhisperModels,
                onSelectWhisperModel = onSelectOfflineWhisperModel,
                onDownloadWhisper = onStartOfflineWhisperDownload,
                onCancelWhisperDownload = onCancelOfflineWhisperDownload,
                onDeleteWhisper = onDeleteOfflineWhisperModel,
                onToggleAutoUseWhisper = onSetAutoUseOfflineWhisper,
                onDismiss = onDismissApiKeyDialog
            )
        }
        return
    }

    var showExitConfirmDialog by remember { mutableStateOf(false) }
    var showDiscardConfirmDialog by remember { mutableStateOf(false) }
    var showCancelAiDialog by remember { mutableStateOf(false) }
    var showAddTextDialog by remember { mutableStateOf(false) }
    var editingTextTarget by remember { mutableStateOf<EditorTextOverlay?>(null) }
    var customTimelineHeightDp by remember(project.id) { mutableStateOf<Dp?>(null) }
    var expandedSheetSubTab by remember(
        project.id,
        uiState.activeSheet,
        uiState.activeClip?.id,
        uiState.activeAudioClip?.id,
        uiState.activeTextId
    ) { mutableIntStateOf(0) }

    val handleExitRequest = {
        if (uiState.hasUnsavedChanges) {
            onSetPlaying(false)
            showExitConfirmDialog = true
        } else {
            onDiscardAndCloseProject()
        }
    }

    BackHandler {
        if (uiState.isAiBusy) {
            showCancelAiDialog = true
            return@BackHandler
        }
        if (uiState.isToolSheetExpanded) {
            onSetToolSheetExpanded(false)
        } else {
            handleExitRequest()
        }
    }

    val context = LocalContext.current
    // Pool ExoPlayer decoders only for video tracks that currently hold at least one non-image video clip
    val trackPlayers = remember { mutableStateMapOf<String, ExoPlayer>() }
    val trackSelectors = remember { mutableMapOf<String, DefaultTrackSelector>() }
    val awaitingFirstFramePerTrack = remember { mutableStateMapOf<String, Boolean>() }
    val loadedClipKeyPerTrack = remember { mutableMapOf<String, String>() }
    val lastAppliedSpeedPerTrack = remember { mutableMapOf<String, Float>() }
    val lastSeekAtPerTrack = remember { mutableMapOf<String, Long>() }
    val lastSeekTargetPerTrack = remember { mutableMapOf<String, Long>() }
    val pendingSeekTargetPerTrack = remember { mutableMapOf<String, Long>() }
    val pendingSeekAtPerTrack = remember { mutableMapOf<String, Long>() }
    val extraAudioPlayers = remember { mutableStateMapOf<String, ExoPlayer>() }
    val loadedAudioPathPerId = remember { mutableMapOf<String, String>() }
    val lastAppliedSpeedPerAudio = remember { mutableMapOf<String, Float>() }
    val lastSeekAtPerAudio = remember { mutableMapOf<String, Long>() }
    val lastSeekTargetPerAudio = remember { mutableMapOf<String, Long>() }

    DisposableEffect(Unit) {
        onDispose {
            trackPlayers.values.forEach { runCatching { it.release() } }
            trackPlayers.clear()
            trackSelectors.clear()
            awaitingFirstFramePerTrack.clear()
            loadedClipKeyPerTrack.clear()
            lastAppliedSpeedPerTrack.clear()
            lastSeekAtPerTrack.clear()
            lastSeekTargetPerTrack.clear()
            pendingSeekTargetPerTrack.clear()
            pendingSeekAtPerTrack.clear()
            extraAudioPlayers.values.forEach { runCatching { it.release() } }
            extraAudioPlayers.clear()
            loadedAudioPathPerId.clear()
            lastAppliedSpeedPerAudio.clear()
            lastSeekAtPerAudio.clear()
            lastSeekTargetPerAudio.clear()
        }
    }

    // Cap concurrent hardware video decoders (max 3) strictly to tracks near the playhead
    // so multi-layer timelines never exhaust device MediaCodec limits or crash with OOM.
    val maxConcurrentVideoDecoders = 3
    val windowBucketMs = (uiState.playheadMs / 1000L) * 1000L
    val activeVideoTrackIdsKey = remember(project.videoTracks, project.clips, windowBucketMs) {
        val windowStart = (windowBucketMs - 1_000L).coerceAtLeast(0L)
        val windowEnd = windowBucketMs + 3_000L
        project.videoTracks
            .filter { tr ->
                tr.visible && project.clips.any {
                    it.trackId == tr.id &&
                        !it.isImage &&
                        it.timelineEndMs >= windowStart &&
                        it.timelineStartMs <= windowEnd
                }
            }
            .sortedByDescending { tr ->
                val coversNow = project.clips.any {
                    it.trackId == tr.id && !it.isImage && windowBucketMs in it.timelineStartMs..it.timelineEndMs
                }
                if (coversNow) 1 else 0
            }
            .take(maxConcurrentVideoDecoders)
            .map { it.id }
            .sorted()
            .joinToString(",")
    }
    // Pre-warm outgoing tail frames for upcoming transitions near the playhead so transitions start with ZERO black flash
    LaunchedEffect(project.clips, windowBucketMs) {
        val warmStart = (windowBucketMs - 1_500L).coerceAtLeast(0L)
        val warmEnd = windowBucketMs + 6_000L
        val outgoingTargets = project.clips.mapNotNull { clip ->
            if (clip.transitionInType == EditorTransitionType.NONE) return@mapNotNull null
            if (clip.timelineStartMs !in warmStart..warmEnd) return@mapNotNull null
            project.clips
                .filter { it.trackId == clip.trackId && it.id != clip.id && it.timelineEndMs <= clip.timelineStartMs + 120L }
                .maxByOrNull { it.timelineEndMs }
                ?.takeIf { clip.timelineStartMs - it.timelineEndMs <= 120L }
        }
        if (outgoingTargets.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                outgoingTargets.forEach { preloadTransitionTailFrame(it) }
            }
        }
    }
    LaunchedEffect(uiState.previewQuality) {
        val maxDim = uiState.previewQuality.targetShortSidePx
        trackSelectors.values.forEach { selector ->
            val builder = selector.buildUponParameters()
            if (maxDim != null) {
                builder.setMaxVideoSize(maxDim, maxDim)
            } else {
                builder.clearVideoSizeConstraints()
            }
            selector.setParameters(builder.build())
        }
    }

    LaunchedEffect(activeVideoTrackIdsKey) {
        val currentIds = activeVideoTrackIdsKey
            .split(',')
            .filter { it.isNotBlank() }
            .toSet()
        val staleIds = trackPlayers.keys - currentIds
        staleIds.forEach { trackId ->
            runCatching { trackPlayers.remove(trackId)?.release() }
            trackSelectors.remove(trackId)
            awaitingFirstFramePerTrack.remove(trackId)
            loadedClipKeyPerTrack.remove(trackId)
            lastAppliedSpeedPerTrack.remove(trackId)
            lastSeekAtPerTrack.remove(trackId)
            lastSeekTargetPerTrack.remove(trackId)
        }
        currentIds.forEach { trackId ->
            if (!trackPlayers.containsKey(trackId)) {
                runCatching {
                    val maxDim = uiState.previewQuality.targetShortSidePx
                    val trackSelector = DefaultTrackSelector(context).apply {
                        val builder = buildUponParameters()
                        if (maxDim != null) {
                            builder.setMaxVideoSize(maxDim, maxDim)
                        } else {
                            builder.clearVideoSizeConstraints()
                        }
                        setParameters(builder.build())
                    }
                    val loadControl = DefaultLoadControl.Builder()
                        .setBufferDurationsMs(
                            /* minBufferMs = */ 1_500,
                            /* maxBufferMs = */ 12_000,
                            /* bufferForPlaybackMs = */ 250,
                            /* bufferForPlaybackAfterRebufferMs = */ 500
                        )
                        // Retain decoded buffer behind playhead for instant backward scrubbing
                        .setBackBuffer(10_000, true)
                        .build()
                    val ep = ExoPlayer.Builder(context)
                        .setTrackSelector(trackSelector)
                        .setLoadControl(loadControl)
                        .build()
                        .apply {
                            repeatMode = Player.REPEAT_MODE_OFF
                            setSeekParameters(SeekParameters.EXACT)
                            addListener(object : Player.Listener {
                                override fun onRenderedFirstFrame() {
                                    awaitingFirstFramePerTrack[trackId] = false
                                }

                                override fun onPlayerError(error: PlaybackException) {
                                    Log.w("EditorScreen", "Video track $trackId playback error: ${error.errorCodeName}")
                                    awaitingFirstFramePerTrack[trackId] = false
                                    playWhenReady = false
                                }
                            })
                        }
                    trackSelector to ep
                }.onSuccess { (selector, ep) ->
                    trackSelectors[trackId] = selector
                    trackPlayers[trackId] = ep
                }.onFailure { err ->
                    Log.w("EditorScreen", "Unable to allocate video decoder for $trackId: ${err.message}")
                }
            }
        }
    }

    val audioTrackSignature = remember(project.audioTracks, windowBucketMs) {
        val windowStart = (windowBucketMs - 1_500L).coerceAtLeast(0L)
        val windowEnd = windowBucketMs + 4_000L
        project.audioTracks
            .filter { it.timelineEndMs >= windowStart && it.startOffsetMs <= windowEnd }
            .take(6)
            .joinToString(";") { "${it.id}:${it.effectivePlaybackPath}" }
    }
    LaunchedEffect(audioTrackSignature) {
        val windowStart = (windowBucketMs - 1_500L).coerceAtLeast(0L)
        val windowEnd = windowBucketMs + 4_000L
        val activeAudios = project.audioTracks
            .filter { it.timelineEndMs >= windowStart && it.startOffsetMs <= windowEnd }
            .take(6)
        val currentIds = activeAudios.map { it.id }.toSet()
        val stale = extraAudioPlayers.keys - currentIds
        stale.forEach { id ->
            runCatching { extraAudioPlayers.remove(id)?.release() }
            loadedAudioPathPerId.remove(id)
            lastAppliedSpeedPerAudio.remove(id)
            lastSeekAtPerAudio.remove(id)
            lastSeekTargetPerAudio.remove(id)
        }
        activeAudios.forEach { track ->
            val playbackPath = track.effectivePlaybackPath
            if (File(playbackPath).exists()) {
                val existing = extraAudioPlayers[track.id]
                if (existing == null) {
                    runCatching {
                        ExoPlayer.Builder(context).build().apply {
                            addListener(object : Player.Listener {
                                override fun onPlayerError(error: PlaybackException) {
                                    Log.w("EditorScreen", "Audio track ${track.id} error: ${error.errorCodeName}")
                                    playWhenReady = false
                                }
                            })
                            setMediaItem(MediaItem.fromUri(Uri.fromFile(File(playbackPath))))
                            prepare()
                        }
                    }.onSuccess { ap ->
                        extraAudioPlayers[track.id] = ap
                        loadedAudioPathPerId[track.id] = playbackPath
                    }.onFailure { err ->
                        Log.w("EditorScreen", "Unable to allocate audio decoder for ${track.id}: ${err.message}")
                    }
                } else if (loadedAudioPathPerId[track.id] != playbackPath) {
                    runCatching {
                        existing.setMediaItem(MediaItem.fromUri(Uri.fromFile(File(playbackPath))))
                        existing.prepare()
                    }
                    loadedAudioPathPerId[track.id] = playbackPath
                    lastAppliedSpeedPerAudio.remove(track.id)
                    lastSeekAtPerAudio.remove(track.id)
                    lastSeekTargetPerAudio.remove(track.id)
                }
            }
        }
    }

    val latestProject by rememberUpdatedState(project)
    val latestPlaying by rememberUpdatedState(uiState.isPlaying)
    val latestPlayhead by rememberUpdatedState(uiState.playheadMs)
    val latestPreviewMuted by rememberUpdatedState(uiState.isPreviewMuted)
    val latestPreviewQuality by rememberUpdatedState(uiState.previewQuality)
    val latestPreviewProxyPaths by rememberUpdatedState(uiState.previewProxyPaths)
    val latestIsScrubbing by rememberUpdatedState(uiState.isScrubbing)

    fun resolvedClipPlaybackPath(clip: EditorClip): String {
        val rev = clip.reversedCachePath
        val raw = if (clip.isReversed && !rev.isNullOrBlank() && File(rev).exists()) rev else clip.cachePath
        val targetShortSide = latestPreviewQuality.targetShortSidePx ?: return raw
        val proxy = latestPreviewProxyPaths[PreviewProxyManager.cacheKey(raw, targetShortSide)]
        return if (!proxy.isNullOrBlank() && File(proxy).exists()) proxy else raw
    }

    fun syncTrackPlayersAt(
        proj: EditorProject,
        atMs: Long,
        playing: Boolean,
        muted: Boolean,
        masterTrackId: String? = null,
        forceSeek: Boolean = false
    ) {
        val nowElapsed = SystemClock.elapsedRealtime()
        val activeClips = if (atMs >= proj.totalDurationMs && proj.totalDurationMs > 0L) {
            proj.activeVisualClipsAt((atMs - 1L).coerceAtLeast(0L))
        } else {
            proj.activeVisualClipsAt(atMs)
        }
        val activeByTrack = activeClips.associateBy { it.trackId }

        proj.videoTracks.forEach { track ->
            val ep = trackPlayers[track.id] ?: return@forEach
            val clip = activeByTrack[track.id]
            val playbackPath = clip?.let { resolvedClipPlaybackPath(it) }
            if (clip == null || clip.isImage || playbackPath.isNullOrBlank() || !File(playbackPath).exists()) {
                if (ep.playWhenReady) ep.playWhenReady = false
                lastSeekAtPerTrack.remove(track.id)
                awaitingFirstFramePerTrack.remove(track.id)
                return@forEach
            }

            // Key loaded media by playbackPath ONLY so split clips from the same source video glide
            // straight across the cut seam without tearing down/re-preparing the hardware decoder.
            val newlyLoaded = loadedClipKeyPerTrack[track.id] != playbackPath
            if (newlyLoaded) {
                loadedClipKeyPerTrack[track.id] = playbackPath
                lastAppliedSpeedPerTrack.remove(track.id)
                lastSeekAtPerTrack.remove(track.id)
                lastSeekTargetPerTrack.remove(track.id)
                awaitingFirstFramePerTrack.remove(track.id)
                ep.setMediaItem(MediaItem.fromUri(Uri.fromFile(File(playbackPath))))
                ep.prepare()
            }

            val spd = clip.speed.coerceIn(0.25f, 4f)
            if (lastAppliedSpeedPerTrack[track.id] != spd) {
                ep.setPlaybackSpeed(spd)
                lastAppliedSpeedPerTrack[track.id] = spd
            }

            val localTimelineMs = (atMs - clip.timelineStartMs).coerceIn(0L, clip.effectiveDurationMs)
            val targetSrcMs = (clip.trimStartMs + (localTimelineMs * spd).toLong())
                .coerceIn(clip.trimStartMs, clip.trimEndMs)

            val desiredSeekParams = if (latestIsScrubbing && !playing) {
                SeekParameters.CLOSEST_SYNC
            } else {
                SeekParameters.EXACT
            }
            if (ep.seekParameters != desiredSeekParams) {
                ep.setSeekParameters(desiredSeekParams)
            }

            val lastSeekAt = lastSeekAtPerTrack[track.id] ?: 0L
            val lastTarget = lastSeekTargetPerTrack[track.id] ?: Long.MIN_VALUE
            val awaitingFrame = awaitingFirstFramePerTrack[track.id] == true
            val isMaster = playing && track.id == masterTrackId
            val shouldSeek = if (newlyLoaded || forceSeek) {
                abs(ep.currentPosition - targetSrcMs) > 20L || newlyLoaded
            } else if (playing) {
                if (isMaster) {
                    // Always honor exact start position on Play transition (fixes scrub-to-0 jump to stale 4-5s frame)
                    (lastSeekAt == 0L && abs(ep.currentPosition - targetSrcMs) > 60L)
                } else {
                    (nowElapsed - lastSeekAt > 350L) &&
                        ep.playbackState == Player.STATE_READY &&
                        abs(ep.currentPosition - targetSrcMs) > 120L
                }
            } else if (latestIsScrubbing) {
                (abs(targetSrcMs - lastTarget) > 35L && (!awaitingFrame || nowElapsed - lastSeekAt > 140L)) ||
                    (atMs <= 30L && abs(ep.currentPosition - targetSrcMs) > 40L && nowElapsed - lastSeekAt > 90L)
            } else {
                (abs(targetSrcMs - lastTarget) > 25L && nowElapsed - lastSeekAt > 70L) ||
                    (nowElapsed - lastSeekAt > 160L && abs(ep.currentPosition - targetSrcMs) > 40L) ||
                    (atMs <= 30L && abs(ep.currentPosition - targetSrcMs) > 40L)
            }
            if (shouldSeek) {
                if (!playing) {
                    awaitingFirstFramePerTrack[track.id] = true
                }
                ep.seekTo(targetSrcMs)
                lastSeekAtPerTrack[track.id] = nowElapsed
                lastSeekTargetPerTrack[track.id] = targetSrcMs
                pendingSeekTargetPerTrack[track.id] = targetSrcMs
                pendingSeekAtPerTrack[track.id] = nowElapsed
            } else if (playing && lastSeekAt == 0L) {
                lastSeekAtPerTrack[track.id] = nowElapsed
                lastSeekTargetPerTrack[track.id] = targetSrcMs
            }

            val fadeMult = computeFadeMultiplier(clip, localTimelineMs)
            val clipVolAtPlayhead = clip.effectiveVolumeAt(localTimelineMs / 1000.0)
            val desiredVol = if (muted || track.muted || clip.muted || !clip.hasAudio || clip.hasDetachedAudio) {
                0f
            } else {
                (clipVolAtPlayhead.coerceIn(0f, 1.5f).coerceAtMost(1f) * fadeMult)
            }
            if (abs(ep.volume - desiredVol) > 0.01f) {
                ep.volume = desiredVol
            }
            if (ep.playWhenReady != playing) {
                ep.playWhenReady = playing
            }
        }

        val hasActiveForegroundClipAudio = activeClips.any { clip ->
            val localSec = ((atMs - clip.timelineStartMs).coerceIn(0L, clip.effectiveDurationMs)) / 1000.0
            !proj.isTrackMuted(clip.trackId) &&
                !clip.muted &&
                !clip.hasDetachedAudio &&
                !clip.isImage &&
                clip.hasAudio &&
                clip.effectiveVolumeAt(localSec) > 0.05f
        }
        val hasActiveNonDuckAudioTrack = proj.audioTracks.any { aud ->
            val localSec = ((atMs - aud.startOffsetMs).coerceIn(0L, aud.trimmedDurationMs)) / 1000.0
            !aud.duckUnderSpeech &&
                !proj.isTrackMuted(aud.trackId) &&
                !aud.muted &&
                aud.effectiveVolumeAt(localSec) > 0.05f &&
                atMs >= aud.startOffsetMs &&
                atMs < aud.timelineEndMs
        }
        val foregroundAudioActive = hasActiveForegroundClipAudio || hasActiveNonDuckAudioTrack

        proj.audioTracks.forEach { audio ->
            val ap = extraAudioPlayers[audio.id] ?: return@forEach
            val spd = audio.speed.coerceIn(0.25f, 4f)
            if (lastAppliedSpeedPerAudio[audio.id] != spd) {
                ap.setPlaybackSpeed(spd)
                lastAppliedSpeedPerAudio[audio.id] = spd
            }
            val inRange = playing && atMs >= audio.startOffsetMs && atMs < audio.timelineEndMs
            val localPos = (atMs - audio.startOffsetMs).coerceIn(0L, audio.trimmedDurationMs)
            val audioVolAtPlayhead = audio.effectiveVolumeAt(localPos / 1000.0)
            if (inRange && !proj.isTrackMuted(audio.trackId) && !audio.muted && !muted && audioVolAtPlayhead > 0.001f) {
                val targetSrc = (audio.trimStartMs + (localPos * spd).toLong()).coerceIn(audio.trimStartMs, audio.trimEndMs)
                val lastSeekAt = lastSeekAtPerAudio[audio.id] ?: 0L
                val driftSeek = (nowElapsed - lastSeekAt > 350L) &&
                    ap.playbackState == Player.STATE_READY &&
                    abs(ap.currentPosition - targetSrc) > 120L
                if (lastSeekAt == 0L || driftSeek) {
                    ap.seekTo(targetSrc)
                    lastSeekAtPerAudio[audio.id] = nowElapsed
                    lastSeekTargetPerAudio[audio.id] = targetSrc
                }
                val fadeMult = computeAudioFadeMultiplier(audio, localPos)
                val duckMult = if (audio.duckUnderSpeech && foregroundAudioActive) 0.32f else 1f
                val desiredVol = (audioVolAtPlayhead.coerceIn(0f, 1f) * fadeMult * duckMult)
                if (abs(ap.volume - desiredVol) > 0.01f) ap.volume = desiredVol
                if (!ap.playWhenReady) ap.playWhenReady = true
            } else {
                if (ap.playWhenReady) ap.playWhenReady = false
                if (!playing && atMs in audio.startOffsetMs..audio.timelineEndMs) {
                    val localPos = (atMs - audio.startOffsetMs).coerceIn(0L, audio.trimmedDurationMs)
                    val targetSrc = (audio.trimStartMs + (localPos * spd).toLong()).coerceIn(audio.trimStartMs, audio.trimEndMs)
                    val lastSeekAt = lastSeekAtPerAudio[audio.id] ?: 0L
                    val lastTarget = lastSeekTargetPerAudio[audio.id] ?: Long.MIN_VALUE
                    if ((abs(targetSrc - lastTarget) > 35L && nowElapsed - lastSeekAt > 90L) ||
                        (nowElapsed - lastSeekAt > 200L && abs(ap.currentPosition - targetSrc) > 120L)
                    ) {
                        ap.seekTo(targetSrc)
                        lastSeekAtPerAudio[audio.id] = nowElapsed
                        lastSeekTargetPerAudio[audio.id] = targetSrc
                    }
                } else {
                    lastSeekAtPerAudio.remove(audio.id)
                }
            }
        }
    }

    var lastSyncedProject by remember { mutableStateOf<EditorProject?>(null) }

    LaunchedEffect(
        uiState.playheadMs,
        uiState.isPlaying,
        project,
        uiState.isPreviewMuted,
        activeVideoTrackIdsKey,
        uiState.previewQuality,
        uiState.previewProxyPaths
    ) {
        if (!uiState.isPlaying) {
            val projectMutated = lastSyncedProject !== project
            lastSyncedProject = project
            // Coalesce rapid slider/drag recompositions so ExoPlayer isn't thrashed every frame
            delay(45L)
            syncTrackPlayersAt(
                project,
                uiState.playheadMs,
                playing = false,
                muted = uiState.isPreviewMuted,
                forceSeek = projectMutated
            )
        }
    }

    var wasScrubbing by remember { mutableStateOf(false) }
    LaunchedEffect(uiState.isScrubbing) {
        if (wasScrubbing && !uiState.isScrubbing && !uiState.isPlaying) {
            syncTrackPlayersAt(
                latestProject,
                latestPlayhead,
                playing = false,
                muted = latestPreviewMuted
            )
        }
        wasScrubbing = uiState.isScrubbing
    }

    LaunchedEffect(uiState.isPlaying) {
        if (!uiState.isPlaying) {
            trackPlayers.values.forEach { it.playWhenReady = false }
            extraAudioPlayers.values.forEach { it.playWhenReady = false }
            lastSeekAtPerTrack.clear()
            lastSeekAtPerAudio.clear()
            return@LaunchedEffect
        }

        var cursorMs = latestPlayhead
        var lastTickNs = System.nanoTime()

        fun pickMasterClipAndPlayer(proj: EditorProject, atMs: Long): Pair<EditorClip, ExoPlayer>? {
            val active = proj.activeVisualClipsAt(atMs)
                .filter { !it.isImage && proj.isTrackVisible(it.trackId) }
            for (clip in active) {
                val ep = trackPlayers[clip.trackId] ?: continue
                if (loadedClipKeyPerTrack[clip.trackId] == resolvedClipPlaybackPath(clip)) {
                    return clip to ep
                }
            }
            return null
        }

        val initialMaster = pickMasterClipAndPlayer(latestProject, cursorMs)
        syncTrackPlayersAt(
            latestProject,
            cursorMs,
            playing = true,
            muted = latestPreviewMuted,
            masterTrackId = initialMaster?.first?.trackId
        )

        while (latestPlaying) {
            delay(20L)
            val nowNs = System.nanoTime()
            val dtMs = ((nowNs - lastTickNs) / 1_000_000L).coerceIn(1L, 80L)
            lastTickNs = nowNs

            val proj = latestProject
            val total = proj.totalDurationMs
            if (total <= 0L) {
                onSetPlaying(false)
                break
            }

            val master = pickMasterClipAndPlayer(proj, cursorMs)
            val nextCursorMs = if (master != null) {
                val (mClip, mPlayer) = master
                when (mPlayer.playbackState) {
                    Player.STATE_BUFFERING -> {
                        // Hold the playhead steady while the decoder buffers so we never run ahead and trigger seek loops.
                        cursorMs
                    }
                    Player.STATE_READY -> {
                        val spd = mClip.speed.coerceIn(0.25f, 4f)
                        val pendingTarget = pendingSeekTargetPerTrack[mClip.trackId]
                        val pendingAt = pendingSeekAtPerTrack[mClip.trackId] ?: 0L
                        val nowElapsedMs = SystemClock.elapsedRealtime()
                        val holdForSeek = if (pendingTarget != null) {
                            if (abs(mPlayer.currentPosition - pendingTarget) <= 220L || nowElapsedMs - pendingAt > 650L) {
                                pendingSeekTargetPerTrack.remove(mClip.trackId)
                                pendingSeekAtPerTrack.remove(mClip.trackId)
                                false
                            } else {
                                // Hold playhead steady while async seek catches up (prevents jumping back to stale 4-5s frame)
                                true
                            }
                        } else {
                            false
                        }
                        if (holdForSeek) {
                            cursorMs
                        } else {
                            val derived = mClip.timelineStartMs + ((mPlayer.currentPosition - mClip.trimStartMs) / spd).toLong()
                            val maxTrustedAdvance = maxOf(250L, dtMs * 5L)
                            if (derived in (cursorMs - 40L)..(cursorMs + maxTrustedAdvance)) {
                                maxOf(cursorMs, derived.coerceAtMost(total))
                            } else {
                                // Never snap forward across a stale pre-seek frame reading
                                cursorMs
                            }
                        }
                    }
                    else -> (cursorMs + dtMs).coerceAtMost(total)
                }
            } else {
                (cursorMs + dtMs).coerceAtMost(total)
            }

            cursorMs = nextCursorMs
            onSetPlayheadMs(cursorMs)

            if (cursorMs >= total) {
                onSetPlaying(false)
                trackPlayers.values.forEach { it.playWhenReady = false }
                extraAudioPlayers.values.forEach { it.playWhenReady = false }
                break
            }

            val curMasterTrackId = pickMasterClipAndPlayer(proj, cursorMs)?.first?.trackId
            syncTrackPlayersAt(
                proj,
                cursorMs,
                playing = true,
                muted = latestPreviewMuted,
                masterTrackId = curMasterTrackId
            )
        }
    }

    // KrypticEditorTopBar: Project Rename, Project Settings, Export
    val topBarContent: @Composable () -> Unit = {
        KrypticEditorTopBar(
            project = project,
            hasUnsavedChanges = uiState.hasUnsavedChanges,
            exportSettings = uiState.exportSettings,
            onBack = handleExitRequest,
            onRenameProject = onRenameProject,
            onSetAspectRatio = onSetAspectRatio,
            onUpdateExportSettings = onUpdateExportSettings,
            onSaveDraft = onSaveDraft,
            onPickClips = onPickClips,
            onPickAudioTrack = onPickAudioTrack,
            onPickSrt = onPickSrt,
            onRequestDiscard = {
                if (uiState.hasUnsavedChanges) {
                    showDiscardConfirmDialog = true
                } else {
                    onDiscardAndCloseProject()
                }
            },
            onOpenExportSheet = onOpenExportSheet,
            onOpenAiMagicSheet = onOpenAiMagicSheet,
            onOpenAiSubtitlesSheet = onOpenAiSubtitlesSheet,
            onOpenApiKeySettings = onOpenApiKeyDialog,
            diagnosticsEventCount = diagnosticsEventCount,
            onDownloadDiagnosticsReport = onDownloadDiagnosticsReport,
            onShareDiagnosticsReport = onShareDiagnosticsReport,
            onClearDiagnosticsLogs = onClearDiagnosticsLogs
        )
    }

    // KrypticEditorViewport: Interactive layer drag/pinch/rotate + text overlays
    val previewStage: @Composable (Modifier) -> Unit = { stageMod ->
        KrypticEditorViewport(
            project = project,
            playheadMs = uiState.playheadMs,
            activeClip = uiState.activeClip,
            activeTextId = uiState.activeTextId,
            isLoadingMedia = uiState.isLoadingMedia,
            snapEnabled = uiState.snapEnabled,
            trackPlayers = trackPlayers,
            onClearAllSelection = onClearAllSelection,
            onSelectClip = onSelectClip,
            onUpdateClipTransform = onUpdateActiveClipTransform,
            onSelectText = onSelectText,
            onUpdateText = onUpdateText,
            onCommitContinuousEdit = onCommitContinuousEdit,
            previewQuality = uiState.previewQuality,
            safeZonePreset = uiState.safeZonePreset,
            isScrubbing = uiState.isScrubbing,
            isViewportSuspended = uiState.showSubtitleStudio,
            filmstrips = filmstrips,
            onCyclePreviewQuality = onCyclePreviewQuality,
            onCycleSafeZonePreset = onCycleSafeZonePreset,
            modifier = stageMod
        )
    }

    val controlBar: @Composable () -> Unit = {
        MergedControlBar(
            playheadMs = uiState.playheadMs,
            totalDurationMs = project.totalDurationMs,
            isPlaying = uiState.isPlaying,
            isPreviewMuted = uiState.isPreviewMuted,
            snapEnabled = uiState.snapEnabled,
            canUndo = uiState.canUndo,
            canRedo = uiState.canRedo,
            onUndo = onUndo,
            onRedo = onRedo,
            onTogglePlaying = onTogglePlaying,
            onToggleSnap = onToggleSnap,
            onTogglePreviewMuted = onTogglePreviewMuted
        )
    }

    // KrypticEditorTimeline: Dynamic Resizable Timeline
    val timelinePane: @Composable (Dp?, Dp) -> Unit = { dynamicH, maxH ->
        KrypticEditorTimeline(
            project = project,
            activeClipId = uiState.activeClip?.id,
            activeAudioClipId = uiState.activeAudioClip?.id,
            activeTextId = uiState.activeTextId,
            playheadMs = uiState.playheadMs,
            zoomPxPerSec = uiState.timelineZoomPxPerSec,
            snapEnabled = uiState.snapEnabled,
            isPlaying = uiState.isPlaying,
            filmstrips = filmstrips,
            waveforms = waveforms,
            reversingClipIds = uiState.reversingClipIds,
            maxTracksHeight = maxH,
            timelineHeightDp = dynamicH,
            onSeek = onSetPlayheadMs,
            onSelectClip = onSelectClip,
            onSelectAudioClip = { onSelectAudioClip(it) },
            onSelectText = { onSelectText(it) },
            onClearAllSelection = onClearAllSelection,
            onUnlinkClip = onUnlinkClip,
            onUnlinkAudio = onUnlinkAudio,
            onTrimClipByDelta = onTrimClipByDelta,
            onResetClipTrim = onResetClipTrim,
            onSplitAtPlayhead = onSplit,
            onDuplicateClip = onDuplicateClipById,
            onToggleClipMute = onToggleClipMuteById,
            onDeleteClip = onDeleteClipById,
            onMoveVideoClip = onMoveVideoClip,
            onSwapVideoClips = onSwapVideoClips,
            onTrimAudioClipByDelta = onTrimAudioClipByDelta,
            onResetAudioClipTrim = onResetAudioClipTrim,
            onDuplicateAudioClip = onDuplicateAudioClip,
            onToggleAudioTrackMute = onToggleAudioTrackMute,
            onDeleteAudioTrack = onDeleteAudioTrack,
            onMoveAudioClip = onMoveAudioClip,
            onSwapAudioClips = onSwapAudioClips,
            onTrimTextByDelta = onTrimTextByDelta,
            onUpdateText = onUpdateText,
            onDuplicateText = onDuplicateText,
            onDeleteText = onDeleteText,
            onMoveTextOverlay = onMoveTextOverlay,
            onCommitContinuousEdit = onCommitContinuousEdit,
            onAddTrack = onAddTrack,
            onRemoveTrack = onRemoveTrack,
            onToggleTrackVisibility = onToggleTrackVisibility,
            onToggleTrackMute = onToggleTrackMute,
            onToggleTrackLock = onToggleTrackLock,
            onZoomChange = onSetZoom,
            isFadesSheetOpen = uiState.isToolSheetExpanded && uiState.activeSheet == EditorSheetType.FADES,
            onSetClipFades = onSetClipFadesById,
            onSetAudioFades = onSetAudioFadesById,
            onCloseGap = onCloseGap,
            onCloseAllGaps = onCloseAllGaps,
            onClearLeadingSpace = onClearLeadingSpace,
            onSetClipTransition = onSetClipTransition,
            isMultiSelectMode = uiState.isMultiSelectMode,
            onToggleMultiSelectMode = onToggleMultiSelectMode,
            onMoveSelectedTimelineItems = onMoveSelectedTimelineItems,
            selectedTimelineKeys = uiState.selectedTimelineKeys,
            onTapTimelineItem = onTapTimelineItem,
            onEnsureItemSelectedForMenu = onEnsureItemSelectedForMenu,
            onDeleteSelected = onDeleteSelected,
            onSeekToClipRelativeSec = onSeekToClipRelativeSec,
            onToggleKeyframe = onToggleKeyframe,
            onMoveKeyframe = onMoveKeyframe,
            onClearKeyframes = onClearKeyframes,
            onSetKeyframeEasing = onSetKeyframeEasing,
            onJumpAdjacentKeyframe = onJumpAdjacentKeyframe,
            onSetScrubbing = onSetScrubbing
        )
    }

    // KrypticEditorExpandedToolSheet: Dark studio Cover-mode slider sheet
    val expandedSheetPane: @Composable (Modifier) -> Unit = { sheetMod ->
        val activeExpandedSheet = uiState.activeSheet
        if (activeExpandedSheet != null) {
            KrypticEditorExpandedToolSheet(
                sheet = activeExpandedSheet,
                subTabIndex = expandedSheetSubTab,
                onSelectSubTab = { expandedSheetSubTab = it },
                project = project,
                activeClip = uiState.activeClip,
                activeAudioClip = uiState.activeAudioClip,
                activeText = uiState.activeText,
                reversingClipIds = uiState.reversingClipIds,
                onDone = { onSetToolSheetExpanded(false) },
                onCommitContinuousEdit = onCommitContinuousEdit,
                onEditTextRequest = { editingTextTarget = it },
                onTrimActive = onTrimActive,
                onResetClipTrim = onResetClipTrim,
                onSetImageDuration = onSetImageDuration,
                onSetSpeed = { spd, rec ->
                    if (uiState.activeAudioClip != null && uiState.activeClip == null) {
                        onSetAudioSpeed(spd, rec)
                    } else {
                        onSetSpeed(spd, rec)
                    }
                },
                onToggleReverse = onToggleReverse,
                onSetFades = onSetFades,
                onApplyPreset = onApplyPreset,
                onUpdateGrade = onUpdateGrade,
                onApplyGradeToAllClips = onApplyGradeToAllClips,
                onSetAspectRatio = onSetAspectRatio,
                onUpdateActiveClipTransform = onUpdateActiveClipTransform,
                onResetActiveClipTransform = onResetActiveClipTransform,
                onResetActiveTextTransform = onResetActiveTextTransform,
                onResetSpeed = {
                    if (uiState.activeAudioClip != null && uiState.activeClip == null) onResetAudioSpeed() else onResetClipSpeed()
                },
                onResetColor = onResetClipColor,
                onResetAudio = {
                    if (uiState.activeAudioClip != null && uiState.activeClip == null) onResetAudioVolume() else onResetClipAudio()
                },
                onResetFades = {
                    if (uiState.activeAudioClip != null && uiState.activeClip == null) onResetAudioFades() else onResetClipFades()
                },
                onResetTextStyle = onResetTextStyle,
                onRotate90 = onRotate90,
                onFlipH = onFlipH,
                onFlipV = onFlipV,
                onSetOpacity = onSetOpacity,
                onApplyStyleToAllSubtitles = onApplyStyleToAllSubtitles,
                onUpdateText = onUpdateText,
                onSetClipVolume = onSetClipVolume,
                onToggleClipMute = onToggleClipMute,
                onTrimAudioClip = onTrimAudioClip,
                onUpdateAudioTrack = onUpdateAudioTrack,
                onToggleAudioTrackMute = onToggleAudioTrackMute,
                playheadMs = uiState.playheadMs,
                onToggleFillAspectFrame = onToggleFillAspectFrame,
                onToggleKeyframe = onToggleKeyframe,
                onSetKeyframeEasing = onSetKeyframeEasing,
                onJumpAdjacentKeyframe = onJumpAdjacentKeyframe,
                onOpenKeyframes = { onSetToolSheetExpanded(false) },
                modifier = sheetMod
            )
        }
    }

    val bottomRail: @Composable () -> Unit = {
        KrypticEditorToolBottomRail(
            project = project,
            activeClip = uiState.activeClip,
            activeAudioClip = uiState.activeAudioClip,
            activeText = uiState.activeText,
            activeSheet = uiState.activeSheet,
            isToolSheetExpanded = uiState.isToolSheetExpanded,
            reversingClipIds = uiState.reversingClipIds,
            onDeselect = onClearAllSelection,
            onOpenSheet = onOpenSheet,
            onLockedTap = onNotifyTrackLocked,
            onPickClips = onPickClips,
            onPickAudioTrack = onPickAudioTrack,
            onAddText = { showAddTextDialog = true },
            onPickSrt = onPickSrt,
            onOpenAiMagicSheet = onOpenAiMagicSheet,
            onOpenAiSubtitlesSheet = onOpenAiSubtitlesSheet,
            onOpenSubtitleStudio = onOpenSubtitleStudio,
            onSplit = onSplit,
            onDuplicateClip = onDuplicate,
            onDeleteClip = onDeleteClip,
            onToggleReverse = onToggleReverse,
            onUnlinkClip = onUnlinkClip,
            onToggleAudioMute = onToggleAudioTrackMute,
            onUnlinkAudio = onUnlinkAudio,
            onDuplicateAudio = onDuplicateAudioClip,
            onDeleteAudio = onDeleteAudioTrack,
            onEditText = { editingTextTarget = it },
            onDuplicateText = onDuplicateText,
            onDeleteText = onDeleteText,
            isMultiSelectMode = uiState.isMultiSelectMode,
            onToggleMultiSelectMode = onToggleMultiSelectMode,
            selectedTimelineKeys = uiState.selectedTimelineKeys,
            onDeleteSelected = onDeleteSelected
        )
    }

    Box(modifier = modifier.fillMaxSize()) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        val isLandscape = maxWidth >= 560.dp && maxHeight < maxWidth
        if (isLandscape) {
            Column(modifier = Modifier.fillMaxSize()) {
                topBarContent()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) {
                    Column(
                        modifier = Modifier
                            .weight(0.45f)
                            .fillMaxHeight()
                    ) {
                        previewStage(
                            Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        )
                        if (!uiState.isToolSheetExpanded) {
                            controlBar()
                        }
                    }
                    if (uiState.isToolSheetExpanded && uiState.activeSheet != null) {
                        expandedSheetPane(
                            Modifier
                                .weight(0.55f)
                                .fillMaxHeight()
                        )
                    } else {
                        BoxWithConstraints(
                            modifier = Modifier
                                .weight(0.55f)
                                .fillMaxHeight()
                        ) {
                            timelinePane(null, maxHeight)
                        }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f))
                bottomRail()
            }
        } else {
            val topBarReserve = 56.dp
            val handleReserve = 22.dp
            val controlBarReserve = 48.dp
            val dividerReserve = 1.dp
            val bottomRailReserve = 58.dp

            val naturalTimelineH = timelineNaturalHeightDp(project.tracks)
            val minViewportH = (maxHeight * 0.28f).coerceIn(160.dp, 260.dp)
            val minTimelineH = 108.dp
            val maxTimelineH = (
                maxHeight - topBarReserve - minViewportH - handleReserve - controlBarReserve - dividerReserve - bottomRailReserve
                ).coerceAtLeast(minTimelineH)
            val defaultTimelineH = (maxHeight * 0.30f).coerceIn(naturalTimelineH.coerceAtMost(maxTimelineH), maxTimelineH)
            val effectiveTimelineH = (customTimelineHeightDp ?: defaultTimelineH).coerceIn(minTimelineH, maxTimelineH)

            val maxExpandedSheetH = (
                maxHeight - topBarReserve - minViewportH - dividerReserve - bottomRailReserve
                ).coerceAtLeast(220.dp)
            val isFontPickerSheetOpen = uiState.activeSheet == EditorSheetType.TEXT_STYLE && expandedSheetSubTab == 0
            val sheetFraction = if (isFontPickerSheetOpen) 0.50f else 0.42f
            val expandedSheetH = (maxHeight * sheetFraction).coerceIn(if (isFontPickerSheetOpen) 340.dp else 240.dp, maxExpandedSheetH)

            Column(modifier = Modifier.fillMaxSize()) {
                topBarContent()
                previewStage(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .heightIn(min = minViewportH)
                )
                if (uiState.isToolSheetExpanded && uiState.activeSheet != null) {
                    expandedSheetPane(
                        Modifier
                            .fillMaxWidth()
                            .height(expandedSheetH)
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f))
                } else {
                    KrypticTimelineResizeHandle(
                        onResizeDeltaDp = { deltaDp ->
                            val base = customTimelineHeightDp ?: defaultTimelineH
                            customTimelineHeightDp = (base + deltaDp.dp).coerceIn(minTimelineH, maxTimelineH)
                        },
                        onResetHeight = { customTimelineHeightDp = null }
                    )
                    controlBar()
                    timelinePane(effectiveTimelineH, maxTimelineH)
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f))
                }
                bottomRail()
            }
        }
    }
    if (uiState.isAiBusy) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.45f))
                .pointerInput(Unit) { detectTapGestures { } }
                .testTag("ai_busy_lock_overlay"),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = RoundedCornerShape(999.dp),
                tonalElevation = 6.dp
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp
                    )
                    Text(
                        text = "AI is working…",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
    }

    KrypticEditorTextInputDialogs(
        showAddTextDialog = showAddTextDialog,
        editingTextTarget = editingTextTarget,
        onDismissAddText = { showAddTextDialog = false },
        onDismissEditText = { editingTextTarget = null },
        onAddText = onAddText,
        onSaveEditedText = { id, newText ->
            onUpdateText(id, true) { it.copy(text = newText) }
        }
    )

    if (uiState.showExportSheet) {
        KrypticEditorExportBottomSheet(
            project = project,
            settings = uiState.exportSettings,
            exportState = uiState.exportState,
            onUpdateSettings = onUpdateExportSettings,
            onStartExport = onStartExport,
            onCancelExport = onCancelExport,
            onDismiss = onDismissExportSheet,
            onOpenUri = onOpenUri,
            onShareUri = onShareUri
        )
    }

    if (uiState.showAiMagicSheet) {
        val targetClip = uiState.activeClip?.takeIf { !it.isImage }
            ?: project.clips.firstOrNull { !it.isImage }
        KrypticAiMagicBottomSheet(
            targetClipName = targetClip?.displayName,
            providerSettings = uiState.aiProviderSettings,
            aiMusicName = uiState.aiMusicDisplayName,
            stripMetadata = uiState.exportSettings.stripMetadata,
            editState = uiState.aiMagicState,
            cachedSrtInfo = uiState.cachedAiSrtInfo,
            forceRetranscribe = uiState.aiForceRetranscribe,
            usageMap = uiState.aiUsageMap,
            onToggleForceRetranscribe = onSetAiForceRetranscribe,
            onToggleStripMetadata = { enabled ->
                onUpdateExportSettings { it.copy(stripMetadata = enabled) }
            },
            onPickMusic = onPickAiBackgroundMusic,
            onClearMusic = onClearAiBackgroundMusic,
            onOpenApiKeySettings = onOpenApiKeyDialog,
            onStartMagicEdit = onStartAiMagicEdit,
            onCancelMagicEdit = onCancelAiMagicEdit,
            onDismiss = onDismissAiMagicSheet,
            copilotHistory = uiState.aiCopilotHistory,
            pendingPlanPreview = uiState.aiPendingPlanPreview,
            canUndo = uiState.canUndo,
            onUndoLastEdit = onUndo,
            onClearCopilotHistory = onClearCopilotHistory,
            onTogglePreviewBeforeApply = onSetPreviewPlanBeforeApply,
            onSaveCustomRules = onSetCustomEditingRules,
            onConfirmPendingPlan = onConfirmPendingAiPlan,
            onDismissPendingPlan = onDismissPendingAiPlan,
            onTogglePendingOp = onTogglePendingAiOp
        )
    }

    if (uiState.showAiSubtitlesSheet) {
        val targetClip = uiState.activeClip?.takeIf { !it.isImage }
            ?: project.clips.firstOrNull { !it.isImage }
        KrypticAiSubtitlesBottomSheet(
            targetClipName = targetClip?.displayName,
            providerSettings = uiState.aiProviderSettings,
            subtitlesState = uiState.aiSubtitlesState,
            detectMultiSpeaker = uiState.aiSubtitlesMultiSpeaker,
            cachedSrtInfo = uiState.cachedAiSrtInfo,
            forceRetranscribe = uiState.aiForceRetranscribe,
            usageMap = uiState.aiUsageMap,
            onToggleMultiSpeaker = onSetAiSubtitlesMultiSpeaker,
            onToggleForceRetranscribe = onSetAiForceRetranscribe,
            onOpenApiKeySettings = onOpenApiKeyDialog,
            onGenerateSubtitles = onStartAiSubtitles,
            onCancel = onCancelAiSubtitles,
            onDismiss = onDismissAiSubtitlesSheet,
            subtitleScope = uiState.aiSubtitleScope,
            onSelectSubtitleScope = onSetAiSubtitleScope,
            offlineWhisperState = uiState.offlineWhisperState,
            installedWhisperModels = uiState.installedWhisperModels,
            onSelectWhisperModel = onSelectOfflineWhisperModel,
            onDownloadWhisper = onStartOfflineWhisperDownload,
            onCancelWhisperDownload = onCancelOfflineWhisperDownload,
            onDeleteWhisper = onDeleteOfflineWhisperModel,
            onToggleAutoUseWhisper = onSetAutoUseOfflineWhisper
        )
    }

    if (uiState.showApiKeyDialog) {
        KrypticAiApiKeyDialog(
            settings = uiState.aiProviderSettings,
            verificationState = uiState.aiKeyVerificationState,
            usageMap = uiState.aiUsageMap,
            discoveredModelsMap = uiState.discoveredModelsMap,
            onVerifyAndSaveConfig = onVerifyAndSaveAiProviderConfig,
            onSwitchProvider = onSwitchActiveAiProvider,
            onRefreshModels = onRefreshDiscoveredModels,
            onCancelVerification = onCancelAiKeyVerification,
            onResetUsage = onResetAiProviderUsage,
            onClearKey = onClearAiProviderKey,
            onResetVerification = onResetAiKeyVerification,
            offlineWhisperState = uiState.offlineWhisperState,
            installedWhisperModels = uiState.installedWhisperModels,
            onSelectWhisperModel = onSelectOfflineWhisperModel,
            onDownloadWhisper = onStartOfflineWhisperDownload,
            onCancelWhisperDownload = onCancelOfflineWhisperDownload,
            onDeleteWhisper = onDeleteOfflineWhisperModel,
            onToggleAutoUseWhisper = onSetAutoUseOfflineWhisper,
            onDismiss = onDismissApiKeyDialog
        )
    }

    if (uiState.showSubtitleStudio) {
        KrypticSubtitleStudio(
            project = project,
            trackPlayers = trackPlayers,
            playheadMs = uiState.playheadMs,
            isPlaying = uiState.isPlaying,
            onTogglePlay = onTogglePlaying,
            onSeek = onSetPlayheadMs,
            onApplyChanges = onApplySubtitleStudioChanges,
            onOpenStyleForCue = { cueId ->
                onDismissSubtitleStudio()
                onSelectText(cueId)
                onOpenSheet(EditorSheetType.TEXT_STYLE)
            },
            onDismiss = onDismissSubtitleStudio
        )
    }

    if (showExitConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showExitConfirmDialog = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            title = { Text("Unsaved changes") },
            text = { Text("Save your current edits to drafts before leaving?") },
            confirmButton = {
                Button(onClick = {
                    showExitConfirmDialog = false
                    onSaveAndCloseProject()
                }) {
                    Text("Save draft")
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        showExitConfirmDialog = false
                        onDiscardAndCloseProject()
                    }) {
                        Text("Discard", color = MaterialTheme.colorScheme.error)
                    }
                    TextButton(onClick = { showExitConfirmDialog = false }) {
                        Text("Cancel")
                    }
                }
            }
        )
    }

    if (showDiscardConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showDiscardConfirmDialog = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            title = { Text("Discard unsaved edits?") },
            text = { Text("Your unsaved timeline changes will be lost. Saved drafts and original videos remain intact.") },
            confirmButton = {
                Button(
                    onClick = {
                        showDiscardConfirmDialog = false
                        onDiscardAndCloseProject()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text("Discard")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardConfirmDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showCancelAiDialog) {
        AlertDialog(
            onDismissRequest = { showCancelAiDialog = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            title = { Text("Cancel AI task?") },
            text = { Text("An AI operation is currently running. Stop it now and return to the editor?") },
            confirmButton = {
                Button(
                    onClick = {
                        showCancelAiDialog = false
                        onCancelAiMagicEdit()
                        onCancelAiSubtitles()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text("Cancel Task")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCancelAiDialog = false }) {
                    Text("Keep Running")
                }
            }
        )
    }
}

@Composable
private fun MergedControlBar(
    playheadMs: Long,
    totalDurationMs: Long,
    isPlaying: Boolean,
    isPreviewMuted: Boolean,
    snapEnabled: Boolean,
    canUndo: Boolean,
    canRedo: Boolean,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onTogglePlaying: () -> Unit,
    onToggleSnap: () -> Unit,
    onTogglePreviewMuted: () -> Unit
) {
    // 3 balanced slots keeping the Play/Pause button mathematically centered
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Left slot: Undo / Redo + current timecode edge
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Start
        ) {
            IconButton(onClick = onUndo, enabled = canUndo, modifier = Modifier.testTag("editor_undo")) {
                Icon(
                    Icons.AutoMirrored.Rounded.Undo,
                    contentDescription = "Undo",
                    modifier = Modifier.size(20.dp),
                    tint = if (canUndo) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f)
                )
            }
            IconButton(onClick = onRedo, enabled = canRedo, modifier = Modifier.testTag("editor_redo")) {
                Icon(
                    Icons.AutoMirrored.Rounded.Redo,
                    contentDescription = "Redo",
                    modifier = Modifier.size(20.dp),
                    tint = if (canRedo) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f)
                )
            }
        }

        // Center slot: Play/Pause dead center with compact timecodes hugging symmetrically
        Box(
            contentAlignment = Alignment.Center
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = formatTimecode(playheadMs),
                    style = KrypticMonoStyle.copy(fontSize = 10.5.sp),
                    color = MaterialTheme.colorScheme.onSurface
                )
                IconButton(onClick = onTogglePlaying, modifier = Modifier.testTag("editor_play_pause")) {
                    Surface(
                        color = MaterialTheme.colorScheme.primary,
                        shape = CircleShape,
                        modifier = Modifier.size(34.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = if (isPlaying) "Pause" else "Play",
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
                Text(
                    text = formatShortTime(totalDurationMs),
                    style = KrypticMonoStyle.copy(fontSize = 10.5.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Right slot: Snap/Free pill + Mute toggle
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End
        ) {
            Box(
                modifier = Modifier
                    .height(48.dp)
                    .clickable(onClick = onToggleSnap)
                    .padding(horizontal = 4.dp)
                    .testTag("editor_snap_toggle"),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    color = if (snapEnabled) MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                    else MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier.border(
                        width = 1.dp,
                        color = if (snapEnabled) MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
                        else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                        shape = RoundedCornerShape(999.dp)
                    )
                ) {
                    Text(
                        text = if (snapEnabled) "Snap" else "Free",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
                        color = if (snapEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            IconButton(onClick = onTogglePreviewMuted, modifier = Modifier.testTag("editor_preview_mute")) {
                Icon(
                    imageVector = if (isPreviewMuted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                    contentDescription = "Toggle preview mute",
                    modifier = Modifier.size(19.dp),
                    tint = if (isPreviewMuted) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun EditorStudioHome(
    savedDrafts: List<EditorDraftSummary>,
    draftThumbnails: Map<String, Bitmap>,
    isLoading: Boolean,
    hasActiveAiKey: Boolean,
    diagnosticsEventCount: Int,
    onDownloadDiagnosticsReport: () -> Unit,
    onShareDiagnosticsReport: () -> Unit,
    onClearDiagnosticsLogs: () -> Unit,
    onOpenApiKeySettings: () -> Unit,
    onNewProject: (NewProjectConfig) -> Unit,
    onOpenDraft: (String) -> Unit,
    onDeleteDraft: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var pendingDeleteDraft by remember { mutableStateOf<EditorDraftSummary?>(null) }
    var showNewProjectDialog by remember { mutableStateOf(false) }
    var showLicensesDialog by remember { mutableStateOf(false) }
    var showDiagnosticsDialog by remember { mutableStateOf(false) }

    Box(modifier = modifier.fillMaxSize()) {
    AmbientObsidianBackdrop(
        modifier = Modifier.fillMaxSize(),
        glowCenterYFraction = 0.04f,
        glowRadiusFraction = 0.5f,
        glowAlpha = 0.06f
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            KrypticTabHeader(
                title = stringResource(id = R.string.app_name),
                modifier = Modifier.widthIn(max = 720.dp),
                actions = {
                    IconButton(
                        onClick = { showDiagnosticsDialog = true },
                        modifier = Modifier.testTag("editor_home_diagnostics_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.BugReport,
                            contentDescription = "Diagnostics Log",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(
                        onClick = onOpenApiKeySettings,
                        modifier = Modifier.testTag("editor_home_ai_key_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Key,
                            contentDescription = "AI API Key Settings",
                            tint = if (hasActiveAiKey) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(
                        onClick = { showLicensesDialog = true },
                        modifier = Modifier.testTag("editor_home_licenses_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Info,
                            contentDescription = "Open Source Licenses",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            )

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .widthIn(max = 720.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(20.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(22.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer,
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier.size(52.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Rounded.MovieCreation,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(28.dp)
                                    )
                                }
                            }

                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "Kryptic Video Studio",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "Import clips, trim & grade on a multi-track timeline, and export metadata-free MP4s",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center
                                )
                            }

                            Button(
                                onClick = { onNewProject(NewProjectConfig()) },
                                enabled = !isLoading,
                                shape = CircleShape,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(50.dp)
                                    .testTag("editor_import_video_button")
                            ) {
                                if (isLoading) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        color = MaterialTheme.colorScheme.onPrimary,
                                        strokeWidth = 2.dp
                                    )
                                } else {
                                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(20.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Import Video", fontWeight = FontWeight.Bold)
                                }
                            }

                            androidx.compose.material3.OutlinedButton(
                                onClick = { showNewProjectDialog = true },
                                enabled = !isLoading,
                                shape = CircleShape,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("editor_new_project_button")
                            ) {
                                Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Project Setup (Aspect & Resolution)")
                            }
                        }
                    }
                }

                if (savedDrafts.isNotEmpty()) {
                    item {
                        Text(
                            text = "Recent drafts",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 6.dp, start = 4.dp)
                        )
                    }
                    items(savedDrafts, key = { it.id }) { draft ->
                        val dateLabel = remember(draft.updatedAtMs) {
                            SimpleDateFormat("MMM d · HH:mm", Locale.US).format(Date(draft.updatedAtMs))
                        }
                        val thumb = draftThumbnails[draft.id]
                        Surface(
                            onClick = { onOpenDraft(draft.id) },
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("editor_draft_${draft.id}")
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(56.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (thumb != null) {
                                        Image(
                                            bitmap = thumb.asImageBitmap(),
                                            contentDescription = draft.title,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                        Box(
                                            modifier = Modifier
                                                .size(24.dp)
                                                .clip(CircleShape)
                                                .background(Color.White.copy(alpha = 0.9f)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.PlayArrow,
                                                contentDescription = null,
                                                tint = Color(0xFF141416),
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    } else {
                                        Icon(
                                            imageVector = Icons.Rounded.MovieCreation,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(24.dp)
                                        )
                                    }
                                }

                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        text = draft.title,
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${draft.clipCount} clip${if (draft.clipCount == 1) "" else "s"} · ${formatShortTime(draft.totalDurationMs)} · ${draft.aspectRatioLabel} · $dateLabel",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                IconButton(onClick = { pendingDeleteDraft = draft }) {
                                    Icon(
                                        imageVector = Icons.Rounded.DeleteOutline,
                                        contentDescription = "Delete draft",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showNewProjectDialog) {
        var titleDraft by remember { mutableStateOf("") }
        var aspectPreset by remember { mutableStateOf(AspectRatioPreset.ORIGINAL) }
        var exportResolution by remember { mutableStateOf(ExportResolution.SOURCE) }
        AlertDialog(
            onDismissRequest = { showNewProjectDialog = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            title = { Text("Project Setup") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = titleDraft,
                        onValueChange = { titleDraft = it.take(40) },
                        label = { Text("Project title (optional)") },
                        placeholder = { Text("Untitled Edit") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = "Canvas aspect ratio",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AspectRatioPreset.entries.forEach { preset ->
                            FilterChip(
                                selected = aspectPreset == preset,
                                onClick = { aspectPreset = preset },
                                label = { Text(preset.label) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                    selectedLabelColor = MaterialTheme.colorScheme.primary
                                )
                            )
                        }
                    }
                    Text(
                        text = "Default export size",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ExportResolution.entries.forEach { res ->
                            FilterChip(
                                selected = exportResolution == res,
                                onClick = { exportResolution = res },
                                label = { Text(res.label) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                    selectedLabelColor = MaterialTheme.colorScheme.primary
                                )
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showNewProjectDialog = false
                        onNewProject(
                            NewProjectConfig(
                                title = titleDraft.trim(),
                                aspectRatio = aspectPreset,
                                resolution = exportResolution
                            )
                        )
                    },
                    modifier = Modifier.testTag("editor_new_project_confirm")
                ) {
                    Text("Choose Clips")
                }
            },
            dismissButton = {
                TextButton(onClick = { showNewProjectDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    val draftToDelete = pendingDeleteDraft
    if (draftToDelete != null) {
        AlertDialog(
            onDismissRequest = { pendingDeleteDraft = null },
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            title = { Text("Delete draft?") },
            text = { Text("Remove \"${draftToDelete.title}\" and its temporary cached clips? Your original files are untouched.") },
            confirmButton = {
                Button(
                    onClick = {
                        pendingDeleteDraft = null
                        onDeleteDraft(draftToDelete.id)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteDraft = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showLicensesDialog) {
        KrypticOpenSourceLicensesDialog(
            onDismiss = { showLicensesDialog = false }
        )
    }

    if (showDiagnosticsDialog) {
        AlertDialog(
            onDismissRequest = { showDiagnosticsDialog = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            title = { Text("Diagnostics Log") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "$diagnosticsEventCount session events recorded locally. API keys and tokens are automatically redacted before export.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                showDiagnosticsDialog = false
                                onDownloadDiagnosticsReport()
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("home_diagnostics_save_button")
                        ) {
                            Icon(Icons.Rounded.Upload, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Save")
                        }
                        OutlinedButton(
                            onClick = {
                                showDiagnosticsDialog = false
                                onShareDiagnosticsReport()
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("home_diagnostics_share_button")
                        ) {
                            Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Share")
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { showDiagnosticsDialog = false },
                    modifier = Modifier.testTag("home_diagnostics_close_button")
                ) { Text("Close") }
            },
            dismissButton = {
                TextButton(
                    onClick = onClearDiagnosticsLogs,
                    modifier = Modifier.testTag("home_diagnostics_clear_button")
                ) { Text("Clear", color = MaterialTheme.colorScheme.error) }
            }
        )
    }

    if (isLoading) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.55f))
                .pointerInput(Unit) {}
                .testTag("home_preparing_workspace_overlay"),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = RoundedCornerShape(18.dp),
                tonalElevation = 6.dp
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 22.dp, vertical = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(24.dp),
                        strokeWidth = 2.5.dp,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Preparing workspace…",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Loading media metadata & timeline",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
    }
}

private fun computeAudioFadeMultiplier(audio: EditorAudioTrack, localPosMs: Long): Float {
    val eff = audio.trimmedDurationMs.coerceAtLeast(1L)
    val inFactor = if (audio.fadeInMs > 50L) {
        (localPosMs.toFloat() / audio.fadeInMs.toFloat()).coerceIn(0f, 1f)
    } else 1f
    val outFactor = if (audio.fadeOutMs > 50L) {
        ((eff - localPosMs).toFloat() / audio.fadeOutMs.toFloat()).coerceIn(0f, 1f)
    } else 1f
    return minOf(inFactor, outFactor)
}

@Composable
internal fun Kryptic4kImportOverlay(
    pendingPrompt: Pending4kImportPrompt?,
    transcodeState: FourKTranscodeState,
    onResolve: (FourKDownscaleOption, Boolean) -> Unit,
    onCancelTranscode: () -> Unit
) {
    if (pendingPrompt != null) {
        var selectedOption by remember(pendingPrompt.displayName) {
            mutableStateOf(FourKDownscaleOption.DOWNSCALE_1080P)
        }
        var applyToAll by remember(pendingPrompt.displayName) { mutableStateOf(false) }
        val sizeMb = remember(pendingPrompt.fileSizeBytes) {
            val mb = pendingPrompt.fileSizeBytes / (1024.0 * 1024.0)
            if (mb >= 1024.0) String.format(Locale.US, "%.2f GB", mb / 1024.0)
            else String.format(Locale.US, "%.0f MB", mb)
        }
        AlertDialog(
            onDismissRequest = {},
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            icon = {
                Icon(
                    imageVector = Icons.Rounded.MovieCreation,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
            },
            title = { Text("Optimize 4K Video?") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "${pendingPrompt.displayName} (${pendingPrompt.width}×${pendingPrompt.height} · ${formatTimecode(pendingPrompt.durationMs)} · $sizeMb)",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Optimized copies are saved inside the app's working cache for smoother editing and faster AI analysis. Your original gallery file is untouched.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    listOf(
                        FourKDownscaleOption.DOWNSCALE_1080P,
                        FourKDownscaleOption.DOWNSCALE_720P,
                        FourKDownscaleOption.KEEP_ORIGINAL
                    ).forEach { opt ->
                        val isSelected = selectedOption == opt
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                            border = androidx.compose.foundation.BorderStroke(
                                width = if (isSelected) 1.5.dp else 1.dp,
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                                }
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { selectedOption = opt }
                                .testTag("fourk_option_${opt.name.lowercase()}")
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = opt.label,
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                    ),
                                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = opt.subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    if (pendingPrompt.remaining4kCount > 0) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { applyToAll = !applyToAll }
                                .padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = applyToAll,
                                onCheckedChange = { applyToAll = it },
                                modifier = Modifier.testTag("fourk_apply_all_checkbox")
                            )
                            Text(
                                text = "Apply choice to remaining ${pendingPrompt.remaining4kCount} 4K clip${if (pendingPrompt.remaining4kCount == 1) "" else "s"}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = { onResolve(selectedOption, applyToAll) },
                    modifier = Modifier.testTag("fourk_confirm_button")
                ) {
                    Text(if (selectedOption == FourKDownscaleOption.KEEP_ORIGINAL) "Import Original" else "Optimize & Import")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { onResolve(FourKDownscaleOption.KEEP_ORIGINAL, false) },
                    modifier = Modifier.testTag("fourk_skip_button")
                ) {
                    Text("Keep Original")
                }
            }
        )
    }

    if (transcodeState is FourKTranscodeState.Running) {
        AlertDialog(
            onDismissRequest = {},
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            title = { Text("Optimizing 4K Clip") },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "${transcodeState.displayName} → ${transcodeState.targetLabel}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    LinearProgressIndicator(
                        progress = { transcodeState.progress.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                    )
                    Text(
                        text = "${(transcodeState.progress * 100).toInt()}% · Hardware H.264",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            },
            confirmButton = {
                OutlinedButton(
                    onClick = onCancelTranscode,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("fourk_transcode_cancel_button")
                ) {
                    Text("Cancel (Keep Original)")
                }
            }
        )
    }
}


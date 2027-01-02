package com.example

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.EditorEvent
import com.example.ui.EditorViewModel
import com.example.ui.screens.EditorScreen
import com.example.ui.theme.KrypticDysmantleTheme
import com.example.util.FileHelper
import com.example.util.KrypticDiagnostics
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val editorViewModel: EditorViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        KrypticDiagnostics.init(applicationContext)

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.Transparent.toArgb()),
            navigationBarStyle = SystemBarStyle.dark(Color.Transparent.toArgb())
        )

        setContent {
            KrypticDysmantleTheme(darkTheme = true) {
                KrypticEditorApp(editorViewModel = editorViewModel)
            }
        }
    }
}

@Composable
private fun KrypticEditorApp(
    editorViewModel: EditorViewModel
) {
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val editorState by editorViewModel.uiState.collectAsStateWithLifecycle()
    val editorFilmstrips by editorViewModel.filmstrips.collectAsStateWithLifecycle()
    val editorWaveforms by editorViewModel.waveforms.collectAsStateWithLifecycle()
    val editorDraftThumbnails by editorViewModel.draftThumbnails.collectAsStateWithLifecycle()
    val editorEvent by editorViewModel.event.collectAsStateWithLifecycle()
    val diagnosticsEventCount by KrypticDiagnostics.eventCountFlow.collectAsStateWithLifecycle()
    val latestHasUnsaved by rememberUpdatedState(editorState.hasUnsavedChanges)
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner, editorViewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if ((event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) && latestHasUnsaved) {
                editorViewModel.saveDraft(showToast = false)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Zero-permission Android Photo Picker for videos & photos
    val editorPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 12)
    ) { uris ->
        if (uris.isNotEmpty()) {
            editorViewModel.openOrAddClips(uris)
        }
    }

    // Zero-permission system document picker for audio tracks
    val editorAudioPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            editorViewModel.addAudioTrack(uri)
        }
    }

    // Zero-permission system document picker for SRT/VTT subtitle files
    val editorSrtPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            editorViewModel.importSrt(uri)
        }
    }

    // Zero-permission system document picker for optional AI Magic Edit background music
    val editorAiMusicPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            editorViewModel.setAiBackgroundMusic(uri)
        }
    }

    // Zero-permission Save-As launcher for Diagnostics session report
    val diagnosticsSaveLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val res = KrypticDiagnostics.writeReportToUri(context, uri)
                val msg = if (res.isSuccess) {
                    "Diagnostics report saved."
                } else {
                    "Could not save report: ${res.exceptionOrNull()?.message ?: "unknown error"}"
                }
                snackbarHostState.showSnackbar(msg)
            }
        }
    }

    // Optional notification permission (Android 13+) for live foreground service progress.
    // Wait until permission dialog resolves so Android shows the ongoing & completion notifications reliably.
    var pendingNotificationAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        pendingNotificationAction?.invoke()
        pendingNotificationAction = null
    }

    LaunchedEffect(editorEvent) {
        val event = editorEvent ?: return@LaunchedEffect
        when (event) {
            is EditorEvent.ShowMessage -> {
                snackbarHostState.showSnackbar(event.message)
            }
        }
        editorViewModel.consumeEvent()
    }

    val isEditorActiveWorkspace = editorState.project != null

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = if (isEditorActiveWorkspace) Modifier.padding(bottom = 64.dp) else Modifier
            )
        },
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
        ) {
            EditorScreenHost(
                editorViewModel = editorViewModel,
                editorState = editorState,
                editorFilmstrips = editorFilmstrips,
                editorWaveforms = editorWaveforms,
                editorDraftThumbnails = editorDraftThumbnails,
                onPickClips = {
                    editorPickerLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                    )
                },
                onPickAudioTrack = {
                    editorAudioPickerLauncher.launch(arrayOf("audio/*"))
                },
                onPickSrt = {
                    editorSrtPickerLauncher.launch(
                        arrayOf("application/x-subrip", "text/vtt", "text/plain", "*/*")
                    )
                },
                onPickAiBackgroundMusic = {
                    editorAiMusicPickerLauncher.launch(arrayOf("audio/*"))
                },
                onStartWithNotifications = { action ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED
                    ) {
                        pendingNotificationAction = action
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        action()
                    }
                },
                onOpenUri = { uri ->
                    runCatching {
                        context.startActivity(FileHelper.buildViewIntent(uri))
                    }.onFailure {
                        scope.launch {
                            snackbarHostState.showSnackbar("No video player app available to open this file.")
                        }
                    }
                },
                onShareUri = { uri ->
                    runCatching {
                        context.startActivity(FileHelper.buildShareIntent(context, uri, "Share edited video"))
                    }.onFailure {
                        scope.launch {
                            snackbarHostState.showSnackbar("Unable to share this video.")
                        }
                    }
                },
                diagnosticsEventCount = diagnosticsEventCount,
                onDownloadDiagnosticsReport = {
                    diagnosticsSaveLauncher.launch(KrypticDiagnostics.suggestedReportFilename())
                },
                onShareDiagnosticsReport = {
                    scope.launch {
                        runCatching {
                            val shareIntent = KrypticDiagnostics.buildShareReportIntent(context).getOrThrow()
                            context.startActivity(android.content.Intent.createChooser(shareIntent, "Share diagnostics report"))
                        }.onFailure { err ->
                            snackbarHostState.showSnackbar("Unable to share report: ${err.message ?: "error"}")
                        }
                    }
                },
                onClearDiagnosticsLogs = {
                    scope.launch {
                        KrypticDiagnostics.clearLogs(context)
                        snackbarHostState.showSnackbar("Diagnostics logs cleared.")
                    }
                }
            )
        }
    }
}

@NonRestartableComposable
@Composable
private fun EditorScreenHost(
    editorViewModel: EditorViewModel,
    editorState: com.example.model.EditorUiState,
    editorFilmstrips: Map<String, List<android.graphics.Bitmap>>,
    editorWaveforms: Map<String, List<Float>>,
    editorDraftThumbnails: Map<String, android.graphics.Bitmap>,
    onPickClips: () -> Unit,
    onPickAudioTrack: () -> Unit,
    onPickSrt: () -> Unit,
    onPickAiBackgroundMusic: () -> Unit,
    onStartWithNotifications: (() -> Unit) -> Unit,
    onOpenUri: (android.net.Uri) -> Unit,
    onShareUri: (android.net.Uri) -> Unit,
    diagnosticsEventCount: Int,
    onDownloadDiagnosticsReport: () -> Unit,
    onShareDiagnosticsReport: () -> Unit,
    onClearDiagnosticsLogs: () -> Unit
) {
    val tb = remember(editorViewModel) { buildTimelineBindings(editorViewModel) }
    val cb = remember(editorViewModel) { buildClipToolBindings(editorViewModel) }
    val ab = remember(editorViewModel) { buildAiExportBindings(editorViewModel) }
    val onStartAiSubtitles = remember(editorViewModel, onStartWithNotifications) {
        { onStartWithNotifications { editorViewModel.runAiSubtitles() } }
    }
    val onStartAiMagicEdit = remember(editorViewModel, onStartWithNotifications) {
        { prompt: String -> onStartWithNotifications { editorViewModel.runAiMagicEdit(prompt) } }
    }

    EditorScreen(
        uiState = editorState,
        filmstrips = editorFilmstrips,
        waveforms = editorWaveforms,
        draftThumbnails = editorDraftThumbnails,
        onPickClips = onPickClips,
        onPickAudioTrack = onPickAudioTrack,
        onPickSrt = onPickSrt,
        onSetPendingNewProjectConfig = tb.onSetPendingNewProjectConfig,
        onOpenDraft = tb.onOpenDraft,
        onDeleteDraft = tb.onDeleteDraft,
        onSaveDraft = tb.onSaveDraft,
        onSaveAndCloseProject = tb.onSaveAndCloseProject,
        onDiscardAndCloseProject = tb.onDiscardAndCloseProject,
        onRenameProject = tb.onRenameProject,
        onCommitContinuousEdit = tb.onCommitContinuousEdit,
        onUndo = tb.onUndo,
        onRedo = tb.onRedo,
        onSelectClip = tb.onSelectClip,
        onSelectAudioClip = tb.onSelectAudioClip,
        onSelectText = tb.onSelectText,
        onClearSubSelection = tb.onClearSubSelection,
        onClearAllSelection = tb.onClearAllSelection,
        onSetActiveTool = tb.onSetActiveTool,
        onOpenSheet = tb.onOpenSheet,
        onNotifyTrackLocked = tb.onNotifyTrackLocked,
        onSetToolSheetExpanded = tb.onSetToolSheetExpanded,
        onToggleSnap = tb.onToggleSnap,
        onSetPlayheadMs = tb.onSetPlayheadMs,
        onStepPlayhead = tb.onStepPlayhead,
        onTogglePlaying = tb.onTogglePlaying,
        onSetPlaying = tb.onSetPlaying,
        onTogglePreviewMuted = tb.onTogglePreviewMuted,
        onSetZoom = tb.onSetZoom,
        onTrimClipByDelta = cb.onTrimClipByDelta,
        onResetClipTrim = cb.onResetClipTrim,
        onTrimActive = cb.onTrimActive,
        onMoveVideoClip = cb.onMoveVideoClip,
        onSwapVideoClips = cb.onSwapVideoClips,
        onSetImageDuration = cb.onSetImageDuration,
        onSplit = cb.onSplit,
        onDuplicate = cb.onDuplicate,
        onDuplicateClipById = cb.onDuplicateClipById,
        onDeleteClip = cb.onDeleteClip,
        onDeleteClipById = cb.onDeleteClipById,
        onMoveClip = cb.onMoveClip,
        onNudgeTimelineItem = cb.onNudgeTimelineItem,
        onSetSpeed = cb.onSetSpeed,
        onToggleReverse = cb.onToggleReverse,
        onSetFades = cb.onSetFades,
        onUnlinkClip = cb.onUnlinkClip,
        onUnlinkAudio = cb.onUnlinkAudio,
        onApplyPreset = cb.onApplyPreset,
        onUpdateGrade = cb.onUpdateGrade,
        onApplyGradeToAllClips = cb.onApplyGradeToAllClips,
        onSetAspectRatio = cb.onSetAspectRatio,
        onUpdateActiveClipTransform = cb.onUpdateActiveClipTransform,
        onResetActiveClipTransform = cb.onResetActiveClipTransform,
        onResetActiveTextTransform = cb.onResetActiveTextTransform,
        onRotate90 = cb.onRotate90,
        onFlipH = cb.onFlipH,
        onFlipV = cb.onFlipV,
        onSetOpacity = cb.onSetOpacity,
        onAddText = cb.onAddText,
        onApplyStyleToAllSubtitles = cb.onApplyStyleToAllSubtitles,
        onDuplicateText = cb.onDuplicateText,
        onUpdateText = cb.onUpdateText,
        onTrimTextByDelta = cb.onTrimTextByDelta,
        onMoveTextOverlay = cb.onMoveTextOverlay,
        onDeleteText = cb.onDeleteText,
        onSetClipVolume = cb.onSetClipVolume,
        onToggleClipMute = cb.onToggleClipMute,
        onToggleClipMuteById = cb.onToggleClipMuteById,
        onTrimAudioClip = cb.onTrimAudioClip,
        onTrimAudioClipByDelta = cb.onTrimAudioClipByDelta,
        onResetAudioClipTrim = cb.onResetAudioClipTrim,
        onMoveAudioClip = cb.onMoveAudioClip,
        onSwapAudioClips = cb.onSwapAudioClips,
        onDuplicateAudioClip = cb.onDuplicateAudioClip,
        onUpdateAudioTrack = cb.onUpdateAudioTrack,
        onToggleAudioTrackMute = cb.onToggleAudioTrackMute,
        onDeleteAudioTrack = cb.onDeleteAudioTrack,
        onAddTrack = tb.onAddTrack,
        onRemoveTrack = tb.onRemoveTrack,
        onToggleTrackVisibility = tb.onToggleTrackVisibility,
        onToggleTrackMute = tb.onToggleTrackMute,
        onToggleTrackLock = tb.onToggleTrackLock,
        onOpenExportSheet = ab.onOpenExportSheet,
        onDismissExportSheet = ab.onDismissExportSheet,
        onUpdateExportSettings = ab.onUpdateExportSettings,
        onStartExport = ab.onStartExport,
        onCancelExport = ab.onCancelExport,
        onOpenUri = onOpenUri,
        onShareUri = onShareUri,
        onSetAudioSpeed = cb.onSetAudioSpeed,
        onSetClipFadesById = cb.onSetClipFadesById,
        onSetAudioFadesById = cb.onSetAudioFadesById,
        onCloseGap = tb.onCloseGap,
        onCloseAllGaps = tb.onCloseAllGaps,
        onClearLeadingSpace = tb.onClearLeadingSpace,
        onSetClipTransition = cb.onSetClipTransition,
        onToggleMultiSelectMode = tb.onToggleMultiSelectMode,
        onMoveSelectedTimelineItems = tb.onMoveSelectedTimelineItems,
        onResetClipSpeed = cb.onResetClipSpeed,
        onResetClipColor = cb.onResetClipColor,
        onResetClipAudio = cb.onResetClipAudio,
        onResetClipFades = cb.onResetClipFades,
        onResetAudioSpeed = cb.onResetAudioSpeed,
        onResetAudioVolume = cb.onResetAudioVolume,
        onResetAudioFades = cb.onResetAudioFades,
        onResetTextStyle = cb.onResetTextStyle,
        onTapTimelineItem = tb.onTapTimelineItem,
        onEnsureItemSelectedForMenu = tb.onEnsureItemSelectedForMenu,
        onDeleteSelected = tb.onDeleteSelected,
        onOpenAiMagicSheet = ab.onOpenAiMagicSheet,
        onDismissAiMagicSheet = ab.onDismissAiMagicSheet,
        onOpenAiSubtitlesSheet = ab.onOpenAiSubtitlesSheet,
        onDismissAiSubtitlesSheet = ab.onDismissAiSubtitlesSheet,
        onSetAiSubtitlesMultiSpeaker = ab.onSetAiSubtitlesMultiSpeaker,
        onStartAiSubtitles = onStartAiSubtitles,
        onCancelAiSubtitles = ab.onCancelAiSubtitles,
        onOpenSubtitleStudio = ab.onOpenSubtitleStudio,
        onDismissSubtitleStudio = ab.onDismissSubtitleStudio,
        onApplySubtitleStudioChanges = ab.onApplySubtitleStudioChanges,
        onOpenApiKeyDialog = ab.onOpenApiKeyDialog,
        onDismissApiKeyDialog = ab.onDismissApiKeyDialog,
        onVerifyAndSaveAiProviderConfig = ab.onVerifyAndSaveAiProviderConfig,
        onSwitchActiveAiProvider = ab.onSwitchActiveAiProvider,
        onResetAiProviderUsage = ab.onResetAiProviderUsage,
        onRefreshDiscoveredModels = ab.onRefreshDiscoveredModels,
        onCancelAiKeyVerification = ab.onCancelAiKeyVerification,
        onClearAiProviderKey = ab.onClearAiProviderKey,
        onResetAiKeyVerification = ab.onResetAiKeyVerification,
        onPickAiBackgroundMusic = onPickAiBackgroundMusic,
        onClearAiBackgroundMusic = ab.onClearAiBackgroundMusic,
        onSetAiForceRetranscribe = ab.onSetAiForceRetranscribe,
        onStartAiMagicEdit = onStartAiMagicEdit,
        onCancelAiMagicEdit = ab.onCancelAiMagicEdit,
        onStartOfflineWhisperDownload = ab.onStartOfflineWhisperDownload,
        onCancelOfflineWhisperDownload = ab.onCancelOfflineWhisperDownload,
        onDeleteOfflineWhisperModel = ab.onDeleteOfflineWhisperModel,
        onSetAutoUseOfflineWhisper = ab.onSetAutoUseOfflineWhisper,
        onSetAiSubtitleScope = ab.onSetAiSubtitleScope,
        onClearCopilotHistory = ab.onClearCopilotHistory,
        onSetPreviewPlanBeforeApply = ab.onSetPreviewPlanBeforeApply,
        onSetCustomEditingRules = ab.onSetCustomEditingRules,
        onConfirmPendingAiPlan = ab.onConfirmPendingAiPlan,
        onDismissPendingAiPlan = ab.onDismissPendingAiPlan,
        onTogglePendingAiOp = ab.onTogglePendingAiOp,
        onResolvePending4kImport = ab.onResolvePending4kImport,
        onCancel4kTranscode = ab.onCancel4kTranscode,
        onToggleFillAspectFrame = cb.onToggleFillAspectFrame,
        onToggleKeyframe = tb.onToggleKeyframe,
        onMoveKeyframe = tb.onMoveKeyframe,
        onClearKeyframes = tb.onClearKeyframes,
        onSetKeyframeEasing = tb.onSetKeyframeEasing,
        onJumpAdjacentKeyframe = tb.onJumpAdjacentKeyframe,
        onSeekToClipRelativeSec = tb.onSeekToClipRelativeSec,
        onCyclePreviewQuality = ab.onCyclePreviewQuality,
        onCycleSafeZonePreset = ab.onCycleSafeZonePreset,
        onSetScrubbing = tb.onSetScrubbing,
        onSelectOfflineWhisperModel = ab.onSelectOfflineWhisperModel,
        diagnosticsEventCount = diagnosticsEventCount,
        onDownloadDiagnosticsReport = onDownloadDiagnosticsReport,
        onShareDiagnosticsReport = onShareDiagnosticsReport,
        onClearDiagnosticsLogs = onClearDiagnosticsLogs
    )
}

private class TimelineBindings(
    val onSetPendingNewProjectConfig: (com.example.model.NewProjectConfig?) -> Unit,
    val onOpenDraft: (String) -> Unit,
    val onDeleteDraft: (String) -> Unit,
    val onSaveDraft: () -> Unit,
    val onSaveAndCloseProject: () -> Unit,
    val onDiscardAndCloseProject: () -> Unit,
    val onRenameProject: (String) -> Unit,
    val onCommitContinuousEdit: () -> Unit,
    val onUndo: () -> Unit,
    val onRedo: () -> Unit,
    val onSelectClip: (String) -> Unit,
    val onSelectAudioClip: (String?) -> Unit,
    val onSelectText: (String?) -> Unit,
    val onClearSubSelection: () -> Unit,
    val onClearAllSelection: () -> Unit,
    val onSetActiveTool: (com.example.model.EditorToolTab) -> Unit,
    val onOpenSheet: (com.example.model.EditorSheetType) -> Unit,
    val onNotifyTrackLocked: () -> Unit,
    val onSetToolSheetExpanded: (Boolean) -> Unit,
    val onToggleSnap: () -> Unit,
    val onSetPlayheadMs: (Long) -> Unit,
    val onStepPlayhead: (Long) -> Unit,
    val onTogglePlaying: () -> Unit,
    val onSetPlaying: (Boolean) -> Unit,
    val onTogglePreviewMuted: () -> Unit,
    val onSetZoom: (Float) -> Unit,
    val onAddTrack: (com.example.model.EditorTrackType) -> Unit,
    val onRemoveTrack: (String) -> Unit,
    val onToggleTrackVisibility: (String) -> Unit,
    val onToggleTrackMute: (String) -> Unit,
    val onToggleTrackLock: (String) -> Unit,
    val onCloseGap: (String, Long, Long, Boolean) -> Unit,
    val onCloseAllGaps: (String) -> Unit,
    val onClearLeadingSpace: (String, Boolean) -> Unit,
    val onToggleMultiSelectMode: () -> Unit,
    val onMoveSelectedTimelineItems: (Set<String>, Long, Boolean) -> Unit,
    val onTapTimelineItem: (com.example.model.EditorTrackType, String, Boolean) -> Unit,
    val onEnsureItemSelectedForMenu: (com.example.model.EditorTrackType, String) -> Unit,
    val onDeleteSelected: () -> Unit,
    val onToggleKeyframe: (com.example.model.AnimatableProperty) -> Unit,
    val onMoveKeyframe: (com.example.model.AnimatableProperty, Double, Double, Boolean) -> Unit,
    val onClearKeyframes: (com.example.model.AnimatableProperty?) -> Unit,
    val onSetKeyframeEasing: (com.example.model.AnimatableProperty, com.example.model.EasingType) -> Unit,
    val onJumpAdjacentKeyframe: (Boolean, com.example.model.AnimatableProperty?) -> Unit,
    val onSeekToClipRelativeSec: (Long, Double) -> Unit,
    val onSetScrubbing: (Boolean) -> Unit
)

private fun buildTimelineBindings(vm: EditorViewModel) = TimelineBindings(
    onSetPendingNewProjectConfig = vm::setPendingNewProjectConfig,
    onOpenDraft = vm::openDraft,
    onDeleteDraft = vm::deleteDraft,
    onSaveDraft = { vm.saveDraft(showToast = true) },
    onSaveAndCloseProject = vm::saveAndCloseProject,
    onDiscardAndCloseProject = vm::discardAndCloseProject,
    onRenameProject = vm::renameProject,
    onCommitContinuousEdit = vm::commitContinuousEdit,
    onUndo = vm::undo,
    onRedo = vm::redo,
    onSelectClip = vm::selectClip,
    onSelectAudioClip = vm::selectAudioClip,
    onSelectText = vm::selectTextOverlay,
    onClearSubSelection = vm::clearSubSelection,
    onClearAllSelection = vm::clearSelection,
    onSetActiveTool = vm::setActiveTool,
    onOpenSheet = vm::openSheet,
    onNotifyTrackLocked = vm::notifyTrackLocked,
    onSetToolSheetExpanded = vm::setToolSheetExpanded,
    onToggleSnap = vm::toggleSnapEnabled,
    onSetPlayheadMs = vm::setPlayheadMs,
    onStepPlayhead = vm::stepPlayhead,
    onTogglePlaying = vm::togglePlaying,
    onSetPlaying = vm::setPlaying,
    onTogglePreviewMuted = vm::togglePreviewMuted,
    onSetZoom = vm::setTimelineZoom,
    onAddTrack = vm::addTrack,
    onRemoveTrack = vm::removeTrack,
    onToggleTrackVisibility = vm::toggleTrackVisibility,
    onToggleTrackMute = vm::toggleTrackMute,
    onToggleTrackLock = vm::toggleTrackLock,
    onCloseGap = vm::closeGap,
    onCloseAllGaps = vm::closeAllGaps,
    onClearLeadingSpace = vm::clearLeadingSpace,
    onToggleMultiSelectMode = vm::toggleMultiSelectMode,
    onMoveSelectedTimelineItems = { keys, deltaMs, recordUndo ->
        vm.moveSelectedTimelineItems(keys, deltaMs, recordUndo)
    },
    onTapTimelineItem = { t, id, allowMulti -> vm.tapTimelineItem(t, id, allowMulti) },
    onEnsureItemSelectedForMenu = vm::ensureItemSelectedForMenu,
    onDeleteSelected = vm::deleteSelectedTimelineItems,
    onToggleKeyframe = vm::toggleKeyframeAtPlayhead,
    onMoveKeyframe = vm::moveKeyframe,
    onClearKeyframes = vm::clearKeyframes,
    onSetKeyframeEasing = vm::setKeyframeEasingAtPlayhead,
    onJumpAdjacentKeyframe = vm::jumpToAdjacentKeyframe,
    onSeekToClipRelativeSec = vm::seekToClipRelativeSec,
    onSetScrubbing = vm::setScrubbing
)

private class ClipToolBindings(
    val onTrimClipByDelta: (String, Boolean, Long) -> Unit,
    val onResetClipTrim: (String) -> Unit,
    val onTrimActive: (Long, Long) -> Unit,
    val onMoveVideoClip: (String, String, Long) -> Unit,
    val onSwapVideoClips: (String, String) -> Unit,
    val onSetImageDuration: (Long, Boolean) -> Unit,
    val onSplit: () -> Unit,
    val onDuplicate: () -> Unit,
    val onDuplicateClipById: (String) -> Unit,
    val onDeleteClip: () -> Unit,
    val onDeleteClipById: (String) -> Unit,
    val onMoveClip: (Int) -> Unit,
    val onNudgeTimelineItem: (Long) -> Unit,
    val onSetSpeed: (Float, Boolean) -> Unit,
    val onToggleReverse: () -> Unit,
    val onSetFades: (Long, Long) -> Unit,
    val onUnlinkClip: (String) -> Unit,
    val onUnlinkAudio: (String) -> Unit,
    val onApplyPreset: (com.example.model.EditorColorGrade) -> Unit,
    val onUpdateGrade: ((com.example.model.EditorColorGrade) -> com.example.model.EditorColorGrade) -> Unit,
    val onApplyGradeToAllClips: () -> Unit,
    val onSetAspectRatio: (com.example.model.AspectRatioPreset) -> Unit,
    val onUpdateActiveClipTransform: (Boolean, (com.example.model.EditorClip) -> com.example.model.EditorClip) -> Unit,
    val onResetActiveClipTransform: () -> Unit,
    val onResetActiveTextTransform: () -> Unit,
    val onRotate90: () -> Unit,
    val onFlipH: () -> Unit,
    val onFlipV: () -> Unit,
    val onSetOpacity: (Float) -> Unit,
    val onAddText: (String) -> Unit,
    val onApplyStyleToAllSubtitles: (String) -> Unit,
    val onDuplicateText: (String) -> Unit,
    val onUpdateText: (String, Boolean, (com.example.model.EditorTextOverlay) -> com.example.model.EditorTextOverlay) -> Unit,
    val onTrimTextByDelta: (String, Boolean, Long) -> Unit,
    val onMoveTextOverlay: (String, String, Long, Long?) -> Unit,
    val onDeleteText: (String) -> Unit,
    val onSetClipVolume: (Float) -> Unit,
    val onToggleClipMute: () -> Unit,
    val onToggleClipMuteById: (String) -> Unit,
    val onTrimAudioClip: (String, Long, Long) -> Unit,
    val onTrimAudioClipByDelta: (String, Boolean, Long) -> Unit,
    val onResetAudioClipTrim: (String) -> Unit,
    val onMoveAudioClip: (String, String, Long) -> Unit,
    val onSwapAudioClips: (String, String) -> Unit,
    val onDuplicateAudioClip: (String) -> Unit,
    val onUpdateAudioTrack: (String, Boolean, (com.example.model.EditorAudioTrack) -> com.example.model.EditorAudioTrack) -> Unit,
    val onToggleAudioTrackMute: (String) -> Unit,
    val onDeleteAudioTrack: (String) -> Unit,
    val onSetAudioSpeed: (Float, Boolean) -> Unit,
    val onSetClipFadesById: (String, Long, Long) -> Unit,
    val onSetAudioFadesById: (String, Long, Long) -> Unit,
    val onSetClipTransition: (String, com.example.model.EditorTransitionType, Long, Boolean) -> Unit,
    val onResetClipSpeed: () -> Unit,
    val onResetClipColor: () -> Unit,
    val onResetClipAudio: () -> Unit,
    val onResetClipFades: () -> Unit,
    val onResetAudioSpeed: () -> Unit,
    val onResetAudioVolume: () -> Unit,
    val onResetAudioFades: () -> Unit,
    val onResetTextStyle: () -> Unit,
    val onToggleFillAspectFrame: () -> Unit
)

private fun buildClipToolBindings(vm: EditorViewModel) = ClipToolBindings(
    onTrimClipByDelta = vm::trimClipByDelta,
    onResetClipTrim = vm::resetClipTrim,
    onTrimActive = { start, end -> vm.trimActiveClip(start, end, false) },
    onMoveVideoClip = { id, trId, startMs -> vm.moveClip(id, trId, startMs, false) },
    onSwapVideoClips = vm::swapClips,
    onSetImageDuration = vm::setImageDuration,
    onSplit = vm::splitAtPlayhead,
    onDuplicate = vm::duplicateActiveClip,
    onDuplicateClipById = vm::duplicateClipById,
    onDeleteClip = vm::deleteActiveClip,
    onDeleteClipById = vm::deleteClipById,
    onMoveClip = vm::moveActiveClip,
    onNudgeTimelineItem = vm::nudgeActiveTimelineItem,
    onSetSpeed = vm::setClipSpeed,
    onToggleReverse = vm::toggleReverseActiveClip,
    onSetFades = { fIn, fOut -> vm.setClipFades(fIn, fOut, false) },
    onUnlinkClip = vm::unlinkClip,
    onUnlinkAudio = vm::unlinkAudioClip,
    onApplyPreset = vm::applyColorPreset,
    onUpdateGrade = { fn -> vm.updateActiveColorGrade(fn, false) },
    onApplyGradeToAllClips = vm::applyColorGradeToAllClips,
    onSetAspectRatio = vm::setAspectRatio,
    onUpdateActiveClipTransform = vm::updateActiveClipTransform,
    onResetActiveClipTransform = vm::resetActiveClipTransform,
    onResetActiveTextTransform = vm::resetActiveTextTransform,
    onRotate90 = vm::rotateActiveClip90,
    onFlipH = vm::toggleActiveFlipH,
    onFlipV = vm::toggleActiveFlipV,
    onSetOpacity = { op -> vm.setActiveOpacity(op, false) },
    onAddText = { txt -> vm.addTextOverlay(txt) },
    onApplyStyleToAllSubtitles = vm::applyStyleToAllSubtitles,
    onDuplicateText = vm::duplicateTextOverlay,
    onUpdateText = vm::updateTextOverlay,
    onTrimTextByDelta = vm::trimTextByDelta,
    onMoveTextOverlay = { id, trId, startMs, dur -> vm.moveTextOverlay(id, trId, startMs, dur, false) },
    onDeleteText = vm::deleteTextOverlay,
    onSetClipVolume = { vol -> vm.setClipVolume(vol, false) },
    onToggleClipMute = vm::toggleClipMuted,
    onToggleClipMuteById = vm::toggleClipMutedById,
    onTrimAudioClip = { id, s, e -> vm.trimAudioClip(id, s, e, false) },
    onTrimAudioClipByDelta = vm::trimAudioClipByDelta,
    onResetAudioClipTrim = vm::resetAudioClipTrim,
    onMoveAudioClip = { id, trId, startMs -> vm.moveAudioClip(id, trId, startMs, false) },
    onSwapAudioClips = vm::swapAudioClips,
    onDuplicateAudioClip = vm::duplicateAudioClip,
    onUpdateAudioTrack = vm::updateAudioTrack,
    onToggleAudioTrackMute = vm::toggleAudioTrackMuted,
    onDeleteAudioTrack = vm::deleteAudioTrack,
    onSetAudioSpeed = vm::setAudioSpeed,
    onSetClipFadesById = { id, fIn, fOut -> vm.setClipFadesById(id, fIn, fOut, false) },
    onSetAudioFadesById = { id, fIn, fOut -> vm.setAudioFadesById(id, fIn, fOut, false) },
    onSetClipTransition = vm::setClipTransition,
    onResetClipSpeed = vm::resetActiveClipSpeed,
    onResetClipColor = vm::resetActiveClipColor,
    onResetClipAudio = vm::resetActiveClipAudio,
    onResetClipFades = vm::resetActiveClipFades,
    onResetAudioSpeed = vm::resetActiveAudioSpeed,
    onResetAudioVolume = vm::resetActiveAudioVolume,
    onResetAudioFades = vm::resetActiveAudioFades,
    onResetTextStyle = vm::resetActiveTextStyle,
    onToggleFillAspectFrame = vm::toggleActiveFillAspectFrame
)

private class AiExportBindings(
    val onOpenExportSheet: () -> Unit,
    val onDismissExportSheet: () -> Unit,
    val onUpdateExportSettings: ((com.example.model.EditorExportSettings) -> com.example.model.EditorExportSettings) -> Unit,
    val onStartExport: () -> Unit,
    val onCancelExport: () -> Unit,
    val onOpenAiMagicSheet: () -> Unit,
    val onDismissAiMagicSheet: () -> Unit,
    val onOpenAiSubtitlesSheet: () -> Unit,
    val onDismissAiSubtitlesSheet: () -> Unit,
    val onSetAiSubtitlesMultiSpeaker: (Boolean) -> Unit,
    val onCancelAiSubtitles: () -> Unit,
    val onOpenSubtitleStudio: () -> Unit,
    val onDismissSubtitleStudio: () -> Unit,
    val onApplySubtitleStudioChanges: (List<com.example.model.EditorTextOverlay>) -> Unit,
    val onOpenApiKeyDialog: () -> Unit,
    val onDismissApiKeyDialog: () -> Unit,
    val onVerifyAndSaveAiProviderConfig: (com.example.model.AiProvider, String?, String, String?) -> Unit,
    val onSwitchActiveAiProvider: (com.example.model.AiProvider, String, String?) -> Unit,
    val onResetAiProviderUsage: (com.example.model.AiProvider) -> Unit,
    val onRefreshDiscoveredModels: (com.example.model.AiProvider, String?, String?) -> Unit,
    val onCancelAiKeyVerification: () -> Unit,
    val onClearAiProviderKey: (com.example.model.AiProvider) -> Unit,
    val onResetAiKeyVerification: () -> Unit,
    val onClearAiBackgroundMusic: () -> Unit,
    val onSetAiForceRetranscribe: (Boolean) -> Unit,
    val onCancelAiMagicEdit: () -> Unit,
    val onStartOfflineWhisperDownload: () -> Unit,
    val onCancelOfflineWhisperDownload: () -> Unit,
    val onDeleteOfflineWhisperModel: () -> Unit,
    val onSetAutoUseOfflineWhisper: (Boolean) -> Unit,
    val onSetAiSubtitleScope: (com.example.model.AiSubtitleScope) -> Unit,
    val onClearCopilotHistory: () -> Unit,
    val onSetPreviewPlanBeforeApply: (Boolean) -> Unit,
    val onSetCustomEditingRules: (String) -> Unit,
    val onConfirmPendingAiPlan: () -> Unit,
    val onDismissPendingAiPlan: () -> Unit,
    val onTogglePendingAiOp: (Int) -> Unit,
    val onResolvePending4kImport: (com.example.model.FourKDownscaleOption, Boolean) -> Unit,
    val onCancel4kTranscode: () -> Unit,
    val onCyclePreviewQuality: () -> Unit,
    val onCycleSafeZonePreset: () -> Unit,
    val onSelectOfflineWhisperModel: (com.example.model.OfflineWhisperModel) -> Unit
)

private fun buildAiExportBindings(vm: EditorViewModel) = AiExportBindings(
    onOpenExportSheet = vm::openExportSheet,
    onDismissExportSheet = vm::dismissExportSheet,
    onUpdateExportSettings = vm::updateExportSettings,
    onStartExport = vm::startExport,
    onCancelExport = vm::cancelExport,
    onOpenAiMagicSheet = vm::openAiMagicSheet,
    onDismissAiMagicSheet = vm::dismissAiMagicSheet,
    onOpenAiSubtitlesSheet = vm::openAiSubtitlesSheet,
    onDismissAiSubtitlesSheet = vm::dismissAiSubtitlesSheet,
    onSetAiSubtitlesMultiSpeaker = vm::setAiSubtitlesMultiSpeaker,
    onCancelAiSubtitles = vm::cancelAiSubtitles,
    onOpenSubtitleStudio = vm::openSubtitleStudio,
    onDismissSubtitleStudio = vm::dismissSubtitleStudio,
    onApplySubtitleStudioChanges = vm::applySubtitleStudioChanges,
    onOpenApiKeyDialog = vm::openApiKeyDialog,
    onDismissApiKeyDialog = vm::dismissApiKeyDialog,
    onVerifyAndSaveAiProviderConfig = vm::verifyAndSaveAiProviderConfig,
    onSwitchActiveAiProvider = vm::switchActiveAiProvider,
    onResetAiProviderUsage = vm::resetAiProviderUsage,
    onRefreshDiscoveredModels = vm::refreshDiscoveredModels,
    onCancelAiKeyVerification = vm::cancelAiKeyVerification,
    onClearAiProviderKey = vm::clearAiProviderKey,
    onResetAiKeyVerification = vm::resetAiKeyVerification,
    onClearAiBackgroundMusic = vm::clearAiBackgroundMusic,
    onSetAiForceRetranscribe = vm::setAiForceRetranscribe,
    onCancelAiMagicEdit = vm::cancelAiMagicEdit,
    onStartOfflineWhisperDownload = vm::startOfflineWhisperDownload,
    onCancelOfflineWhisperDownload = vm::cancelOfflineWhisperDownload,
    onDeleteOfflineWhisperModel = vm::deleteOfflineWhisperModel,
    onSetAutoUseOfflineWhisper = vm::setAutoUseOfflineWhisper,
    onSetAiSubtitleScope = vm::setAiSubtitleScope,
    onClearCopilotHistory = vm::clearCopilotHistory,
    onSetPreviewPlanBeforeApply = vm::setPreviewPlanBeforeApply,
    onSetCustomEditingRules = vm::setCustomEditingRules,
    onConfirmPendingAiPlan = vm::confirmPendingAiPlan,
    onDismissPendingAiPlan = vm::dismissPendingAiPlan,
    onTogglePendingAiOp = vm::togglePendingAiOp,
    onResolvePending4kImport = vm::resolvePending4kImport,
    onCancel4kTranscode = vm::cancel4kTranscode,
    onCyclePreviewQuality = vm::cyclePreviewQuality,
    onCycleSafeZonePreset = vm::cycleSafeZonePreset,
    onSelectOfflineWhisperModel = vm::selectOfflineWhisperModel
)

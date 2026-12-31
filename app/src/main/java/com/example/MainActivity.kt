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
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val editorViewModel: EditorViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)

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
            EditorScreen(
                uiState = editorState,
                filmstrips = editorFilmstrips,
                waveforms = editorWaveforms,
                draftThumbnails = editorDraftThumbnails,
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
                onSetPendingNewProjectConfig = editorViewModel::setPendingNewProjectConfig,
                onOpenDraft = editorViewModel::openDraft,
                onDeleteDraft = editorViewModel::deleteDraft,
                onSaveDraft = { editorViewModel.saveDraft(showToast = true) },
                onSaveAndCloseProject = editorViewModel::saveAndCloseProject,
                onDiscardAndCloseProject = editorViewModel::discardAndCloseProject,
                onRenameProject = editorViewModel::renameProject,
                onCommitContinuousEdit = editorViewModel::commitContinuousEdit,
                onUndo = editorViewModel::undo,
                onRedo = editorViewModel::redo,
                onSelectClip = editorViewModel::selectClip,
                onSelectAudioClip = editorViewModel::selectAudioClip,
                onSelectText = editorViewModel::selectTextOverlay,
                onClearSubSelection = editorViewModel::clearSubSelection,
                onClearAllSelection = editorViewModel::clearSelection,
                onSetActiveTool = editorViewModel::setActiveTool,
                onOpenSheet = editorViewModel::openSheet,
                onNotifyTrackLocked = editorViewModel::notifyTrackLocked,
                onSetToolSheetExpanded = editorViewModel::setToolSheetExpanded,
                onToggleSnap = editorViewModel::toggleSnapEnabled,
                onSetPlayheadMs = editorViewModel::setPlayheadMs,
                onStepPlayhead = editorViewModel::stepPlayhead,
                onTogglePlaying = editorViewModel::togglePlaying,
                onSetPlaying = editorViewModel::setPlaying,
                onTogglePreviewMuted = editorViewModel::togglePreviewMuted,
                onSetZoom = editorViewModel::setTimelineZoom,
                onTrimClipByDelta = editorViewModel::trimClipByDelta,
                onResetClipTrim = editorViewModel::resetClipTrim,
                onTrimActive = { start, end -> editorViewModel.trimActiveClip(start, end, false) },
                onMoveVideoClip = { id, trId, startMs -> editorViewModel.moveClip(id, trId, startMs, false) },
                onSwapVideoClips = editorViewModel::swapClips,
                onSetImageDuration = editorViewModel::setImageDuration,
                onSplit = editorViewModel::splitAtPlayhead,
                onDuplicate = editorViewModel::duplicateActiveClip,
                onDuplicateClipById = editorViewModel::duplicateClipById,
                onDeleteClip = editorViewModel::deleteActiveClip,
                onDeleteClipById = editorViewModel::deleteClipById,
                onMoveClip = editorViewModel::moveActiveClip,
                onNudgeTimelineItem = editorViewModel::nudgeActiveTimelineItem,
                onSetSpeed = editorViewModel::setClipSpeed,
                onToggleReverse = editorViewModel::toggleReverseActiveClip,
                onSetFades = { fIn, fOut -> editorViewModel.setClipFades(fIn, fOut, false) },
                onUnlinkClip = editorViewModel::unlinkClip,
                onUnlinkAudio = editorViewModel::unlinkAudioClip,
                onApplyPreset = editorViewModel::applyColorPreset,
                onUpdateGrade = { fn -> editorViewModel.updateActiveColorGrade(fn, false) },
                onApplyGradeToAllClips = editorViewModel::applyColorGradeToAllClips,
                onSetAspectRatio = editorViewModel::setAspectRatio,
                onUpdateActiveClipTransform = editorViewModel::updateActiveClipTransform,
                onResetActiveClipTransform = editorViewModel::resetActiveClipTransform,
                onResetActiveTextTransform = editorViewModel::resetActiveTextTransform,
                onRotate90 = editorViewModel::rotateActiveClip90,
                onFlipH = editorViewModel::toggleActiveFlipH,
                onFlipV = editorViewModel::toggleActiveFlipV,
                onSetOpacity = { op -> editorViewModel.setActiveOpacity(op, false) },
                onAddText = { txt -> editorViewModel.addTextOverlay(txt) },
                onApplyStyleToAllSubtitles = editorViewModel::applyStyleToAllSubtitles,
                onDuplicateText = editorViewModel::duplicateTextOverlay,
                onUpdateText = editorViewModel::updateTextOverlay,
                onTrimTextByDelta = editorViewModel::trimTextByDelta,
                onMoveTextOverlay = { id, trId, startMs, dur ->
                    editorViewModel.moveTextOverlay(id, trId, startMs, dur, false)
                },
                onDeleteText = editorViewModel::deleteTextOverlay,
                onSetClipVolume = { vol -> editorViewModel.setClipVolume(vol, false) },
                onToggleClipMute = editorViewModel::toggleClipMuted,
                onToggleClipMuteById = editorViewModel::toggleClipMutedById,
                onTrimAudioClip = { id, s, e -> editorViewModel.trimAudioClip(id, s, e, false) },
                onTrimAudioClipByDelta = editorViewModel::trimAudioClipByDelta,
                onResetAudioClipTrim = editorViewModel::resetAudioClipTrim,
                onMoveAudioClip = { id, trId, startMs -> editorViewModel.moveAudioClip(id, trId, startMs, false) },
                onSwapAudioClips = editorViewModel::swapAudioClips,
                onDuplicateAudioClip = editorViewModel::duplicateAudioClip,
                onUpdateAudioTrack = editorViewModel::updateAudioTrack,
                onToggleAudioTrackMute = editorViewModel::toggleAudioTrackMuted,
                onDeleteAudioTrack = editorViewModel::deleteAudioTrack,
                onAddTrack = editorViewModel::addTrack,
                onRemoveTrack = editorViewModel::removeTrack,
                onToggleTrackVisibility = editorViewModel::toggleTrackVisibility,
                onToggleTrackMute = editorViewModel::toggleTrackMute,
                onToggleTrackLock = editorViewModel::toggleTrackLock,
                onOpenExportSheet = editorViewModel::openExportSheet,
                onDismissExportSheet = editorViewModel::dismissExportSheet,
                onUpdateExportSettings = editorViewModel::updateExportSettings,
                onStartExport = editorViewModel::startExport,
                onCancelExport = editorViewModel::cancelExport,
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
                onSetAudioSpeed = editorViewModel::setAudioSpeed,
                onSetClipFadesById = { id, fIn, fOut -> editorViewModel.setClipFadesById(id, fIn, fOut, false) },
                onSetAudioFadesById = { id, fIn, fOut -> editorViewModel.setAudioFadesById(id, fIn, fOut, false) },
                onCloseGap = editorViewModel::closeGap,
                onCloseAllGaps = editorViewModel::closeAllGaps,
                onSetClipTransition = editorViewModel::setClipTransition,
                onResetClipSpeed = editorViewModel::resetActiveClipSpeed,
                onResetClipColor = editorViewModel::resetActiveClipColor,
                onResetClipAudio = editorViewModel::resetActiveClipAudio,
                onResetClipFades = editorViewModel::resetActiveClipFades,
                onResetAudioSpeed = editorViewModel::resetActiveAudioSpeed,
                onResetAudioVolume = editorViewModel::resetActiveAudioVolume,
                onResetAudioFades = editorViewModel::resetActiveAudioFades,
                onResetTextStyle = editorViewModel::resetActiveTextStyle,
                onTapTimelineItem = editorViewModel::tapTimelineItem,
                onEnsureItemSelectedForMenu = editorViewModel::ensureItemSelectedForMenu,
                onDeleteSelected = editorViewModel::deleteSelectedTimelineItems,
                onOpenAiMagicSheet = editorViewModel::openAiMagicSheet,
                onDismissAiMagicSheet = editorViewModel::dismissAiMagicSheet,
                onOpenAiSubtitlesSheet = editorViewModel::openAiSubtitlesSheet,
                onDismissAiSubtitlesSheet = editorViewModel::dismissAiSubtitlesSheet,
                onSetAiSubtitlesMultiSpeaker = editorViewModel::setAiSubtitlesMultiSpeaker,
                onStartAiSubtitles = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED
                    ) {
                        pendingNotificationAction = { editorViewModel.runAiSubtitles() }
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        editorViewModel.runAiSubtitles()
                    }
                },
                onCancelAiSubtitles = editorViewModel::cancelAiSubtitles,
                onOpenSubtitleStudio = editorViewModel::openSubtitleStudio,
                onDismissSubtitleStudio = editorViewModel::dismissSubtitleStudio,
                onApplySubtitleStudioChanges = editorViewModel::applySubtitleStudioChanges,
                onOpenApiKeyDialog = editorViewModel::openApiKeyDialog,
                onDismissApiKeyDialog = editorViewModel::dismissApiKeyDialog,
                onVerifyAndSaveAiProviderConfig = editorViewModel::verifyAndSaveAiProviderConfig,
                onSwitchActiveAiProvider = editorViewModel::switchActiveAiProvider,
                onResetAiProviderUsage = editorViewModel::resetAiProviderUsage,
                onRefreshDiscoveredModels = editorViewModel::refreshDiscoveredModels,
                onCancelAiKeyVerification = editorViewModel::cancelAiKeyVerification,
                onClearAiProviderKey = editorViewModel::clearAiProviderKey,
                onResetAiKeyVerification = editorViewModel::resetAiKeyVerification,
                onPickAiBackgroundMusic = {
                    editorAiMusicPickerLauncher.launch(arrayOf("audio/*"))
                },
                onClearAiBackgroundMusic = editorViewModel::clearAiBackgroundMusic,
                onSetAiForceRetranscribe = editorViewModel::setAiForceRetranscribe,
                onStartAiMagicEdit = { prompt ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED
                    ) {
                        pendingNotificationAction = { editorViewModel.runAiMagicEdit(prompt) }
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        editorViewModel.runAiMagicEdit(prompt)
                    }
                },
                onCancelAiMagicEdit = editorViewModel::cancelAiMagicEdit,
                onStartOfflineWhisperDownload = editorViewModel::startOfflineWhisperDownload,
                onCancelOfflineWhisperDownload = editorViewModel::cancelOfflineWhisperDownload,
                onDeleteOfflineWhisperModel = editorViewModel::deleteOfflineWhisperModel,
                onSetAutoUseOfflineWhisper = editorViewModel::setAutoUseOfflineWhisper,
                onSetAiSubtitleScope = editorViewModel::setAiSubtitleScope,
                onClearCopilotHistory = editorViewModel::clearCopilotHistory,
                onSetPreviewPlanBeforeApply = editorViewModel::setPreviewPlanBeforeApply,
                onSetCustomEditingRules = editorViewModel::setCustomEditingRules,
                onConfirmPendingAiPlan = editorViewModel::confirmPendingAiPlan,
                onDismissPendingAiPlan = editorViewModel::dismissPendingAiPlan,
                onResolvePending4kImport = editorViewModel::resolvePending4kImport,
                onCancel4kTranscode = editorViewModel::cancel4kTranscode,
                onToggleFillAspectFrame = editorViewModel::toggleActiveFillAspectFrame,
                onToggleKeyframe = editorViewModel::toggleKeyframeAtPlayhead,
                onMoveKeyframe = editorViewModel::moveKeyframe,
                onClearKeyframes = editorViewModel::clearKeyframes,
                onSetKeyframeEasing = editorViewModel::setKeyframeEasingAtPlayhead,
                onJumpAdjacentKeyframe = editorViewModel::jumpToAdjacentKeyframe,
                onSeekToClipRelativeSec = editorViewModel::seekToClipRelativeSec,
                onCyclePreviewQuality = editorViewModel::cyclePreviewQuality,
                onCycleSafeZonePreset = editorViewModel::cycleSafeZonePreset,
                onSetScrubbing = editorViewModel::setScrubbing
            )
        }
    }
}

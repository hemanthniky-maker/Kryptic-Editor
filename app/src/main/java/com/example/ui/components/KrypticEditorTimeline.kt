package com.example.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloseFullscreen
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Done
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Title
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.minimumInteractiveComponentSize
import com.example.model.AnimatableProperty
import com.example.model.EasingType
import com.example.model.EditorAudioTrack
import com.example.model.EditorClip
import com.example.model.EditorProject
import com.example.model.EditorTextOverlay
import com.example.model.EditorTrack
import com.example.model.EditorTrackType
import com.example.model.EditorTransitionType
import com.example.model.KeyframeInterpolator
import com.example.model.timelineItemKey
import com.example.ui.EditorViewModel
import com.example.ui.theme.KrypticMonoStyle
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

private data class TimelineDragPreview(
    val itemId: String,
    val trackType: EditorTrackType,
    val targetTrackId: String,
    val startMs: Long,
    val durationMs: Long,
    val snappedAtMs: Long?,
    val swapTargetId: String? = null
)

private data class MultiDragPreview(
    val originKey: String,
    val deltaMs: Long,
    val snappedAtMs: Long?,
    val clipIds: Set<String>,
    val audioIds: Set<String>,
    val textIds: Set<String>
)

private data class TrackVerticalBounds(
    val topPx: Float,
    val bottomPx: Float
)

@Composable
fun KrypticTimelineResizeHandle(
    onResizeDeltaDp: (Float) -> Unit,
    onResetHeight: () -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    var isResizingHandle by remember { mutableStateOf(false) }
    val latestOnResizeDelta by rememberUpdatedState(onResizeDeltaDp)
    val latestOnResetHeight by rememberUpdatedState(onResetHeight)
    val primary = MaterialTheme.colorScheme.primary
    val outlineVariant = MaterialTheme.colorScheme.outlineVariant

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(22.dp)
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .pointerInput(Unit) {
                    detectVerticalDragGestures(
                        onDragStart = {
                            isResizingHandle = true
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        },
                        onVerticalDrag = { change, dragAmount ->
                            change.consume()
                            latestOnResizeDelta(-dragAmount / density.density)
                        },
                        onDragEnd = { isResizingHandle = false },
                        onDragCancel = { isResizingHandle = false }
                    )
                }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onDoubleTap = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            latestOnResetHeight()
                        }
                    )
                }
                .testTag("timeline_resize_handle"),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .width(if (isResizingHandle) 54.dp else 40.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(
                        if (isResizingHandle) primary
                        else outlineVariant.copy(alpha = 0.85f)
                    )
            )
        }
        HorizontalDivider(color = outlineVariant.copy(alpha = 0.25f))
    }
}

/** Natural content-fit height of the timeline for a given set of tracks (zero empty void). */
fun timelineNaturalHeightDp(tracks: List<EditorTrack>): Dp {
    val rulerDp = 30.dp
    val lanesDp = tracks.fold(0.dp) { acc, tr ->
        acc + when (tr.type) {
            EditorTrackType.VIDEO -> 56.dp
            EditorTrackType.AUDIO -> 48.dp
            EditorTrackType.TEXT -> 48.dp
        }
    }
    val gapsDp = (4 * tracks.size).dp
    val verticalPadDp = 8.dp
    return rulerDp + lanesDp + gapsDp + verticalPadDp
}

// All track rows >= 48.dp so left track headers satisfy minimum touch target height while matching lanes 1:1
private fun trackRowHeightDp(type: EditorTrackType): Dp = when (type) {
    EditorTrackType.VIDEO -> 56.dp
    EditorTrackType.AUDIO -> 48.dp
    EditorTrackType.TEXT -> 48.dp
}

@Composable
fun KrypticEditorTimeline(
    project: EditorProject,
    activeClipId: String?,
    activeAudioClipId: String?,
    activeTextId: String?,
    playheadMs: Long,
    zoomPxPerSec: Float,
    snapEnabled: Boolean,
    isPlaying: Boolean,
    filmstrips: Map<String, List<Bitmap>>,
    waveforms: Map<String, List<Float>>,
    reversingClipIds: Set<String> = emptySet(),
    maxTracksHeight: Dp = 260.dp,
    timelineHeightDp: Dp? = null,
    onSeek: (Long) -> Unit,
    onSelectClip: (String) -> Unit,
    onSelectAudioClip: (String) -> Unit,
    onSelectText: (String) -> Unit,
    onClearAllSelection: () -> Unit,
    onUnlinkClip: (String) -> Unit,
    onUnlinkAudio: (String) -> Unit,
    onTrimClipByDelta: (clipId: String, isLeft: Boolean, deltaSourceMs: Long) -> Unit,
    onResetClipTrim: (clipId: String) -> Unit,
    onSplitAtPlayhead: () -> Unit,
    onDuplicateClip: (clipId: String) -> Unit,
    onToggleClipMute: (clipId: String) -> Unit,
    onDeleteClip: (clipId: String) -> Unit,
    onMoveVideoClip: (clipId: String, targetTrackId: String, newStartMs: Long) -> Unit,
    onSwapVideoClips: (sourceClipId: String, targetClipId: String) -> Unit = { _, _ -> },
    onTrimAudioClipByDelta: (audioId: String, isLeft: Boolean, deltaMs: Long) -> Unit,
    onResetAudioClipTrim: (audioId: String) -> Unit,
    onDuplicateAudioClip: (audioId: String) -> Unit,
    onToggleAudioTrackMute: (audioId: String) -> Unit,
    onDeleteAudioTrack: (audioId: String) -> Unit,
    onMoveAudioClip: (audioId: String, targetTrackId: String, newStartMs: Long) -> Unit,
    onSwapAudioClips: (sourceAudioId: String, targetAudioId: String) -> Unit = { _, _ -> },
    onTrimTextByDelta: (textId: String, isLeft: Boolean, deltaMs: Long) -> Unit,
    onUpdateText: (textId: String, recordUndo: Boolean, transform: (EditorTextOverlay) -> EditorTextOverlay) -> Unit,
    onDuplicateText: (textId: String) -> Unit,
    onDeleteText: (textId: String) -> Unit,
    onMoveTextOverlay: (textId: String, targetTrackId: String, newStartMs: Long, newDurationMs: Long?) -> Unit,
    onCommitContinuousEdit: () -> Unit,
    onAddTrack: (EditorTrackType) -> Unit,
    onRemoveTrack: (String) -> Unit,
    onToggleTrackVisibility: (String) -> Unit,
    onToggleTrackMute: (String) -> Unit,
    onToggleTrackLock: (String) -> Unit,
    onZoomChange: (Float) -> Unit,
    isFadesSheetOpen: Boolean = false,
    onSetClipFades: (clipId: String, fadeInMs: Long, fadeOutMs: Long) -> Unit = { _, _, _ -> },
    onSetAudioFades: (audioId: String, fadeInMs: Long, fadeOutMs: Long) -> Unit = { _, _, _ -> },
    onCloseGap: (trackId: String, gapStartMs: Long, gapEndMs: Long, rippleAllTracks: Boolean) -> Unit = { _, _, _, _ -> },
    onCloseAllGaps: (trackId: String) -> Unit = {},
    onClearLeadingSpace: (trackId: String, rippleAllTracks: Boolean) -> Unit = { _, _ -> },
    onSetClipTransition: (clipId: String, type: EditorTransitionType, durationMs: Long, applyToAll: Boolean) -> Unit = { _, _, _, _ -> },
    isMultiSelectMode: Boolean = false,
    onToggleMultiSelectMode: () -> Unit = {},
    onMoveSelectedTimelineItems: (keys: Set<String>, deltaMs: Long, recordUndo: Boolean) -> Unit = { _, _, _ -> },
    selectedTimelineKeys: Set<String> = emptySet(),
    onTapTimelineItem: (EditorTrackType, String, Boolean) -> Unit = { _, _, _ -> },
    onEnsureItemSelectedForMenu: (EditorTrackType, String) -> Unit = { _, _ -> },
    onDeleteSelected: () -> Unit = {},
    onSeekToClipRelativeSec: (timelineStartMs: Long, localSec: Double) -> Unit = { _, _ -> },
    onToggleKeyframe: (AnimatableProperty) -> Unit = {},
    onMoveKeyframe: (AnimatableProperty, Double, Double, Boolean) -> Unit = { _, _, _, _ -> },
    onClearKeyframes: (AnimatableProperty?) -> Unit = {},
    onSetKeyframeEasing: (AnimatableProperty, EasingType) -> Unit = { _, _ -> },
    onJumpAdjacentKeyframe: (Boolean, AnimatableProperty?) -> Unit = { _, _ -> },
    onSetScrubbing: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val latestOnSetScrubbing by rememberUpdatedState(onSetScrubbing)
    val isMultiSelect = isMultiSelectMode || selectedTimelineKeys.size >= 2
    val latestSelectedKeys by rememberUpdatedState(selectedTimelineKeys)
    val latestIsMultiSelect by rememberUpdatedState(isMultiSelect)
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val horizontalScrollState = rememberScrollState()
    val verticalScrollState = rememberScrollState()
    var viewportWidthPx by remember { mutableIntStateOf(0) }
    var isPinching by remember { mutableStateOf(false) }
    var pinchSessionActive by remember { mutableStateOf(false) }

    val orderedTracks = remember(project.tracks) {
        project.timelineDisplayTracks()
    }

    val totalMs = project.totalDurationMs.coerceAtLeast(1000L)
    val canvasDurationMs = max(totalMs + 4_000L, 8_000L)
    val sidePadDp = 14.dp
    val leftRailWidthDp = 64.dp
    val laneWidthDp = if (viewportWidthPx > 0) {
        (viewportWidthPx / density.density - sidePadDp.value * 2f).coerceAtLeast(160f)
    } else {
        320f
    }
    val minZoomDpPerSec = (laneWidthDp / (canvasDurationMs / 1000f)).coerceIn(0.25f, 60f)
    val maxZoomDpPerSec = (laneWidthDp / 0.5f).coerceIn(240f, 2200f)
    val dpPerSec = zoomPxPerSec.coerceIn(minZoomDpPerSec, maxZoomDpPerSec)
    val canvasWidthDp = ((canvasDurationMs / 1000f) * dpPerSec).coerceAtLeast(laneWidthDp).dp

    val keyframeTarget: KeyframeTargetState? = if (!isMultiSelect) {
        val selClip = activeClipId?.let { id -> project.clips.firstOrNull { it.id == id } }
        val selAudio = activeAudioClipId?.let { id -> project.audioTracks.firstOrNull { it.id == id } }
        val selText = activeTextId?.let { id -> project.textOverlays.firstOrNull { it.id == id } }
        when {
            selClip != null -> {
                val props = buildList {
                    add(AnimatableProperty.SCALE)
                    add(AnimatableProperty.POSITION_X)
                    add(AnimatableProperty.POSITION_Y)
                    add(AnimatableProperty.ROTATION)
                    add(AnimatableProperty.OPACITY)
                    if (selClip.hasAudio) add(AnimatableProperty.AUDIO_VOLUME)
                    add(AnimatableProperty.COLOR_BRIGHTNESS)
                    add(AnimatableProperty.COLOR_CONTRAST)
                    add(AnimatableProperty.COLOR_SATURATION)
                }
                KeyframeTargetState(
                    itemId = selClip.id,
                    label = selClip.displayName,
                    timelineStartMs = selClip.timelineStartMs,
                    durationMs = selClip.effectiveDurationMs,
                    localSec = ((playheadMs - selClip.timelineStartMs).coerceIn(0L, selClip.effectiveDurationMs)) / 1000.0,
                    keyframes = selClip.keyframes,
                    supportedProperties = props,
                    isLocked = project.isTrackLocked(selClip.trackId)
                )
            }
            selAudio != null -> KeyframeTargetState(
                itemId = selAudio.id,
                label = selAudio.displayName,
                timelineStartMs = selAudio.startOffsetMs,
                durationMs = selAudio.trimmedDurationMs,
                localSec = ((playheadMs - selAudio.startOffsetMs).coerceIn(0L, selAudio.trimmedDurationMs)) / 1000.0,
                keyframes = selAudio.keyframes,
                supportedProperties = listOf(AnimatableProperty.AUDIO_VOLUME),
                isLocked = project.isTrackLocked(selAudio.trackId)
            )
            selText != null -> KeyframeTargetState(
                itemId = selText.id,
                label = selText.text.take(18),
                timelineStartMs = selText.startMs,
                durationMs = selText.durationMs,
                localSec = ((playheadMs - selText.startMs).coerceIn(0L, selText.durationMs)) / 1000.0,
                keyframes = selText.keyframes,
                supportedProperties = listOf(
                    AnimatableProperty.SCALE,
                    AnimatableProperty.POSITION_X,
                    AnimatableProperty.POSITION_Y,
                    AnimatableProperty.ROTATION,
                    AnimatableProperty.OPACITY
                ),
                isLocked = project.isTrackLocked(selText.trackId)
            )
            else -> null
        }
    } else null

    var kfStripExpanded by remember(keyframeTarget?.itemId) {
        mutableStateOf((keyframeTarget?.totalCount ?: 0) > 0)
    }
    var prevKfCount by remember(keyframeTarget?.itemId) {
        mutableIntStateOf(keyframeTarget?.totalCount ?: 0)
    }
    LaunchedEffect(keyframeTarget?.totalCount) {
        val curCount = keyframeTarget?.totalCount ?: 0
        if (prevKfCount == 0 && curCount > 0) {
            kfStripExpanded = true
        }
        prevKfCount = curCount
    }
    var selectedKfProperty by remember(keyframeTarget?.itemId) {
        mutableStateOf(
            keyframeTarget?.keyframes?.entries?.firstOrNull { it.value.isNotEmpty() }?.key
                ?: keyframeTarget?.supportedProperties?.firstOrNull()
                ?: AnimatableProperty.SCALE
        )
    }
    val effectiveKfProperty = if (keyframeTarget != null && selectedKfProperty in keyframeTarget.supportedProperties) {
        selectedKfProperty
    } else {
        keyframeTarget?.supportedProperties?.firstOrNull() ?: AnimatableProperty.SCALE
    }
    var showAllKfChannels by remember(keyframeTarget?.itemId) { mutableStateOf(false) }
    val displayedKfChannels: List<AnimatableProperty> = remember(keyframeTarget, effectiveKfProperty, showAllKfChannels) {
        if (keyframeTarget == null) emptyList()
        else if (showAllKfChannels) keyframeTarget.supportedProperties
        else {
            val activeProps = keyframeTarget.supportedProperties.filter { prop ->
                prop == effectiveKfProperty || (keyframeTarget.keyframes[prop]?.isNotEmpty() == true)
            }
            activeProps.ifEmpty { listOf(effectiveKfProperty) }
        }
    }
    val showKfToolbar = keyframeTarget != null && (kfStripExpanded || keyframeTarget.totalCount > 0)
    val showUnifiedKfLane = showKfToolbar && kfStripExpanded
    val kfStackVisibleHeightDp = if (showUnifiedKfLane) {
        val raw = (KeyframeLaneHeightDp + 3.dp) * displayedKfChannels.size.coerceAtLeast(1)
        raw.coerceAtMost(108.dp)
    } else 0.dp
    val multiBannerHeightDp = if (isMultiSelect) 30.dp else 0.dp
    val naturalHeightDp = timelineNaturalHeightDp(orderedTracks) + kfStackVisibleHeightDp +
        multiBannerHeightDp +
        if (showKfToolbar) KeyframeToolbarHeightDp else 0.dp
    val extraHeightDp = if (timelineHeightDp != null) {
        (timelineHeightDp - naturalHeightDp).coerceAtLeast(0.dp)
    } else 0.dp
    val emptyRowCount = if (extraHeightDp > 4.dp) {
        ceil(extraHeightDp.value / 52f).toInt().coerceAtMost(24)
    } else 0

    val canvasWidthPx = with(density) { canvasWidthDp.toPx() }
    val pxPerMs = canvasWidthPx / canvasDurationMs.toFloat()
    val snapThresholdMs = with(density) { 10.dp.toPx() / pxPerMs.coerceAtLeast(0.001f) }.toLong()

    val latestProject by rememberUpdatedState(project)
    val latestOnSeek by rememberUpdatedState(onSeek)
    val latestOnClearAllSelection by rememberUpdatedState(onClearAllSelection)
    val latestPlayheadMs by rememberUpdatedState(playheadMs)
    val latestTotalMs by rememberUpdatedState(totalMs)
    val latestCanvasWidthPx by rememberUpdatedState(canvasWidthPx)
    val latestCanvasDurMs by rememberUpdatedState(canvasDurationMs)
    val latestZoom by rememberUpdatedState(dpPerSec)
    val latestMinZoom by rememberUpdatedState(minZoomDpPerSec)
    val latestMaxZoom by rememberUpdatedState(maxZoomDpPerSec)
    val latestOnZoomChange by rememberUpdatedState(onZoomChange)
    val latestSnapEnabled by rememberUpdatedState(snapEnabled)
    val latestPxPerMs by rememberUpdatedState(pxPerMs)
    val latestSnapThresholdMs by rememberUpdatedState(snapThresholdMs)

    var dragPreview by remember { mutableStateOf<TimelineDragPreview?>(null) }
    var multiDragPreview by remember { mutableStateOf<MultiDragPreview?>(null) }
    var lastHapticSnapMs by remember { mutableStateOf<Long?>(null) }
    var lastHapticSwapId by remember { mutableStateOf<String?>(null) }
    val trackBoundsMap = remember { mutableStateMapOf<String, TrackVerticalBounds>() }

    var menuTrack by remember { mutableStateOf<EditorTrack?>(null) }
    var showAddTrackMenu by remember { mutableStateOf(false) }
    var timelineEditTextTarget by remember { mutableStateOf<EditorTextOverlay?>(null) }
    var selectedGap by remember { mutableStateOf<TimelineGapKey?>(null) }
    // Non-modal contextual action bar target (so tapping other clips multi-selects them immediately)
    var contextMenuTargetKey by remember { mutableStateOf<String?>(null) }

    var pendingPinchScrollPx by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(dpPerSec, pendingPinchScrollPx) {
        val target = pendingPinchScrollPx ?: return@LaunchedEffect
        horizontalScrollState.scrollTo(target.roundToInt().coerceIn(0, horizontalScrollState.maxValue))
        pendingPinchScrollPx = null
    }
    val visibleStartMs = if (pxPerMs > 0.0001f) {
        (horizontalScrollState.value / pxPerMs).toLong().coerceAtLeast(0L)
    } else 0L
    val visibleEndMs = if (pxPerMs > 0.0001f && viewportWidthPx > 0) {
        ((horizontalScrollState.value + viewportWidthPx) / pxPerMs).toLong().coerceAtLeast(visibleStartMs)
    } else canvasDurationMs

    LaunchedEffect(selectedTimelineKeys.size) {
        if (selectedTimelineKeys.size >= 2 || selectedTimelineKeys.isEmpty()) {
            contextMenuTargetKey = null
        }
    }

    LaunchedEffect(playheadMs, isPlaying, viewportWidthPx, isPinching) {
        if (isPlaying && !isPinching && viewportWidthPx > 0) {
            val playheadX = (playheadMs * pxPerMs).roundToInt()
            val margin = (viewportWidthPx * 0.18f).roundToInt()
            if (playheadX < horizontalScrollState.value || playheadX > horizontalScrollState.value + viewportWidthPx - margin) {
                horizontalScrollState.scrollTo((playheadX - margin).coerceAtLeast(0))
            }
        }
    }

    val primary = MaterialTheme.colorScheme.primary
    val tertiary = MaterialTheme.colorScheme.tertiary
    val secondary = MaterialTheme.colorScheme.secondary
    val surfaceLow = MaterialTheme.colorScheme.surfaceContainerLow
    val surfaceContainer = MaterialTheme.colorScheme.surfaceContainer
    val surfaceHigh = MaterialTheme.colorScheme.surfaceContainerHigh
    val outlineVariant = MaterialTheme.colorScheme.outlineVariant
    val onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant

    fun findTargetTrackAtOffsetY(type: EditorTrackType, originTrackId: String, dragOffsetY: Float): String {
        val originBounds = trackBoundsMap[originTrackId] ?: return originTrackId
        val centerY = (originBounds.topPx + originBounds.bottomPx) / 2f + dragOffsetY
        val candidates = orderedTracks.filter { it.type == type }
        val hit = candidates.firstOrNull { tr ->
            val b = trackBoundsMap[tr.id]
            b != null && centerY in b.topPx..b.bottomPx
        }
        return hit?.id ?: originTrackId
    }

    fun computeSnappedStart(
        itemId: String,
        rawStartMs: Long,
        durationMs: Long,
        excludeLinkGroupId: String? = null
    ): Pair<Long, Long?> {
        val safeRaw = rawStartMs.coerceAtLeast(0L)
        if (!latestSnapEnabled) return safeRaw to null
        val anchors = latestProject.snapTargets(
            excludeId = itemId,
            playheadMs = latestPlayheadMs,
            excludeIds = selectedTimelineKeys.mapNotNull { k -> k.substringAfter(':', "").ifBlank { null } }.toSet(),
            excludeLinkGroupId = excludeLinkGroupId
        )
        val thresh = latestSnapThresholdMs.coerceIn(70L, 480L)

        var bestDelta = Long.MAX_VALUE
        var snappedStart = safeRaw
        var anchorHit: Long? = null

        val rawEnd = safeRaw + durationMs
        anchors.forEach { anchor ->
            val startDiff = abs(safeRaw - anchor)
            if (startDiff <= thresh && startDiff < abs(bestDelta)) {
                bestDelta = anchor - safeRaw
                snappedStart = anchor
                anchorHit = anchor
            }
            val endDiff = abs(rawEnd - anchor)
            if (endDiff <= thresh && endDiff < abs(bestDelta)) {
                bestDelta = anchor - rawEnd
                snappedStart = (anchor - durationMs).coerceAtLeast(0L)
                anchorHit = anchor
            }
        }
        return snappedStart.coerceAtLeast(0L) to anchorHit
    }

    fun computeSnappedTimestamp(
        itemId: String,
        rawMs: Long,
        excludeLinkGroupId: String? = null
    ): Long {
        val safe = rawMs.coerceAtLeast(0L)
        if (!latestSnapEnabled) return safe
        val anchors = latestProject.snapTargets(
            excludeId = itemId,
            playheadMs = latestPlayheadMs,
            excludeLinkGroupId = excludeLinkGroupId
        )
        val thresh = latestSnapThresholdMs.coerceIn(70L, 480L)
        val best = anchors.minByOrNull { abs(it - safe) } ?: return safe
        return if (abs(best - safe) <= thresh) best else safe
    }

    fun resolveSnapAnchorAfterClamp(
        validStart: Long,
        durationMs: Long,
        snappedStart: Long,
        hitAnchor: Long?,
        intervals: List<Pair<Long, Long>>
    ): Long? {
        if (!latestSnapEnabled) return null
        if (validStart == snappedStart && hitAnchor != null) return hitAnchor
        val validEnd = validStart + durationMs
        intervals.forEach { (s, e) ->
            if (abs(validStart - e) <= 5L) return e
            if (abs(validEnd - s) <= 5L) return s
        }
        return null
    }

    fun updateMultiDrag(
        originKey: String,
        anchorItemId: String,
        anchorStartMs: Long,
        anchorDurMs: Long,
        anchorLinkGroupId: String?,
        dragX: Float
    ) {
        dragPreview = null
        lastHapticSwapId = null
        val keys = latestSelectedKeys
        val (sClips, sAudios, sTexts) = EditorViewModel.expandMultiSelectionIds(latestProject, keys)
        val rawDelta = (dragX / latestPxPerMs).toLong()
        val (snappedStart, hitAnchor) = computeSnappedStart(
            itemId = anchorItemId,
            rawStartMs = (anchorStartMs + rawDelta).coerceAtLeast(0L),
            durationMs = anchorDurMs,
            excludeLinkGroupId = anchorLinkGroupId
        )
        val candidateDelta = if (hitAnchor != null) snappedStart - anchorStartMs else rawDelta
        val clampedDelta = EditorViewModel.computeClampedMultiDelta(
            project = latestProject,
            selectedClipIds = sClips,
            selectedAudioIds = sAudios,
            selectedTextIds = sTexts,
            deltaMs = candidateDelta
        )
        val finalAnchor = if (hitAnchor != null && clampedDelta == candidateDelta) hitAnchor else null
        if (finalAnchor != null && finalAnchor != lastHapticSnapMs) {
            lastHapticSnapMs = finalAnchor
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        } else if (finalAnchor == null) {
            lastHapticSnapMs = null
        }
        multiDragPreview = MultiDragPreview(
            originKey = originKey,
            deltaMs = clampedDelta,
            snappedAtMs = finalAnchor,
            clipIds = sClips,
            audioIds = sAudios,
            textIds = sTexts
        )
    }

    val containerHeightMod = if (timelineHeightDp != null) {
        Modifier.height(timelineHeightDp)
    } else {
        Modifier.heightIn(max = maxTracksHeight)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(containerHeightMod)
            .background(surfaceLow)
    ) {
        if (isMultiSelect) {
            Surface(
                color = primary.copy(alpha = 0.14f),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(30.dp)
                    .testTag("timeline_multi_select_banner")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Checklist,
                        contentDescription = null,
                        tint = primary,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = if (selectedTimelineKeys.size >= 2) {
                            "${selectedTimelineKeys.size} selected · Drag any to move together"
                        } else {
                            "Multi-select · Tap items to add or remove"
                        },
                        style = KrypticMonoStyle.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
                        color = primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Surface(
                        color = primary,
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable { onToggleMultiSelectMode() }
                            .testTag("timeline_multi_select_done")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Done,
                                contentDescription = "Exit multi-select",
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(12.dp)
                            )
                            Text(
                                text = "Done",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        }
                    }
                }
            }
        }
        if (showKfToolbar && keyframeTarget != null) {
            TimelineKeyframeHeaderSection(
                keyframeTarget = keyframeTarget,
                effectiveKfProperty = effectiveKfProperty,
                displayedKfChannels = displayedKfChannels,
                kfStripExpanded = kfStripExpanded,
                showUnifiedKfLane = showUnifiedKfLane,
                showAllKfChannels = showAllKfChannels,
                leftRailWidthDp = leftRailWidthDp,
                sidePadDp = sidePadDp,
                canvasWidthDp = canvasWidthDp,
                dpPerSec = dpPerSec,
                pxPerMs = pxPerMs,
                playheadMs = playheadMs,
                horizontalScrollState = horizontalScrollState,
                scrollEnabled = !isPinching && !pinchSessionActive,
                surfaceLow = surfaceLow,
                outlineVariant = outlineVariant,
                primary = primary,
                onToggleExpanded = { kfStripExpanded = !kfStripExpanded },
                onSelectProperty = { prop ->
                    selectedKfProperty = prop
                    if (!kfStripExpanded) kfStripExpanded = true
                },
                onToggleKeyframe = { prop ->
                    selectedKfProperty = prop
                    onToggleKeyframe(prop)
                    if (!kfStripExpanded) kfStripExpanded = true
                },
                onToggleInlineKeyframe = { prop ->
                    selectedKfProperty = prop
                    onToggleKeyframe(prop)
                },
                onSetKeyframeEasing = onSetKeyframeEasing,
                onJumpAdjacentKeyframe = onJumpAdjacentKeyframe,
                onClearKeyframes = onClearKeyframes,
                onToggleShowAllProperties = { showAllKfChannels = !showAllKfChannels },
                onSeekToClipRelativeSec = onSeekToClipRelativeSec,
                onMoveKeyframe = onMoveKeyframe
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (timelineHeightDp != null) Modifier.weight(1f) else Modifier)
                .pointerInput(Unit) {
                    detectTapGestures {
                        if (!pinchSessionActive) latestOnClearAllSelection()
                    }
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        try {
                            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            var currentZoom = latestZoom
                            do {
                                val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                                val pressedCount = event.changes.count { it.pressed }
                                if (pressedCount >= 2) {
                                    if (!isPinching) {
                                        isPinching = true
                                        currentZoom = latestZoom
                                    }
                                    pinchSessionActive = true
                                    val zoomFactor = event.calculateZoom()
                                    if (zoomFactor.isFinite() && abs(zoomFactor - 1f) > 0.004f) {
                                        val centroid = event.calculateCentroid(useCurrent = false)
                                        val railOffsetPx = with(density) { (leftRailWidthDp + sidePadDp).toPx() }
                                        val laneX = if (centroid != Offset.Unspecified) {
                                            (centroid.x - railOffsetPx).coerceAtLeast(0f)
                                        } else {
                                            viewportWidthPx / 2f
                                        }
                                        val oldPxPerMs = with(density) { currentZoom.dp.toPx() / 1000f }.coerceAtLeast(0.001f)
                                        val anchorMs = (horizontalScrollState.value + laneX) / oldPxPerMs
                                        val nextZoom = (currentZoom * zoomFactor).coerceIn(latestMinZoom, latestMaxZoom)
                                        currentZoom = nextZoom
                                        latestOnZoomChange(nextZoom)
                                        val newPxPerMs = with(density) { nextZoom.dp.toPx() / 1000f }
                                        val targetScroll = (anchorMs * newPxPerMs - laneX).coerceAtLeast(0f)
                                        pendingPinchScrollPx = targetScroll
                                    }
                                    event.changes.forEach { change -> change.consume() }
                                } else {
                                    if (isPinching) isPinching = false
                                    if (pinchSessionActive) {
                                        event.changes.forEach { change -> change.consume() }
                                    }
                                }
                            } while (event.changes.any { it.pressed })
                        } finally {
                            isPinching = false
                            pinchSessionActive = false
                        }
                    }
                }
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Sticky Header Row (hoisted outside verticalScroll so hit targets stay aligned with visuals)
                TimelineStickyRulerRow(
                    leftRailWidthDp = leftRailWidthDp,
                    sidePadDp = sidePadDp,
                    canvasWidthDp = canvasWidthDp,
                    dpPerSec = dpPerSec,
                    pxPerMs = pxPerMs,
                    playheadMs = playheadMs,
                    canvasDurationMs = canvasDurationMs,
                    visibleStartMs = visibleStartMs,
                    visibleEndMs = visibleEndMs,
                    showAddTrackMenu = showAddTrackMenu,
                    onSetShowAddTrackMenu = { showAddTrackMenu = it },
                    onAddTrack = onAddTrack,
                    horizontalScrollState = horizontalScrollState,
                    scrollEnabled = !isPinching && !pinchSessionActive,
                    latestCanvasWidthPxProvider = { latestCanvasWidthPx },
                    latestCanvasDurMsProvider = { latestCanvasDurMs },
                    latestTotalMsProvider = { latestTotalMs },
                    latestPlayheadMsProvider = { latestPlayheadMs },
                    latestPxPerMsProvider = { latestPxPerMs },
                    onSeek = { latestOnSeek(it) },
                    onSetScrubbing = { latestOnSetScrubbing(it) },
                    surfaceLow = surfaceLow,
                    outlineVariant = outlineVariant,
                    onSurfaceVariant = onSurfaceVariant,
                    primary = primary,
                    tertiary = tertiary,
                    secondary = secondary
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .verticalScroll(verticalScrollState, enabled = !isPinching && !pinchSessionActive)
                ) {
                // Fixed Left Track Header Rail (visually separated from timeline clips)
                TimelineTrackHeaderRail(
                    orderedTracks = orderedTracks,
                    project = project,
                    leftRailWidthDp = leftRailWidthDp,
                    emptyRowCount = emptyRowCount,
                    menuTrack = menuTrack,
                    onSetMenuTrack = { menuTrack = it },
                    onToggleTrackVisibility = onToggleTrackVisibility,
                    onToggleTrackMute = onToggleTrackMute,
                    onToggleTrackLock = onToggleTrackLock,
                    onClearLeadingSpace = onClearLeadingSpace,
                    onCloseAllGaps = onCloseAllGaps,
                    onAddTrack = onAddTrack,
                    onRemoveTrack = onRemoveTrack,
                    primary = primary,
                    secondary = secondary,
                    tertiary = tertiary,
                    surfaceContainer = surfaceContainer,
                    outlineVariant = outlineVariant,
                    onSurfaceVariant = onSurfaceVariant
                )

            // Scrollable Multi-Track Canvas (clips occupy remaining width cleanly)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .onSizeChanged { viewportWidthPx = it.width }
                    .horizontalScroll(horizontalScrollState, enabled = !isPinching && !pinchSessionActive)
                    .padding(start = sidePadDp, end = sidePadDp, top = 4.dp, bottom = 4.dp)
            ) {
                Column(
                    modifier = Modifier.width(canvasWidthDp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {

                    // Horizontal Track Lanes
                    orderedTracks.forEach { track ->
                        val laneBg = when (track.type) {
                            EditorTrackType.VIDEO -> surfaceContainer.copy(alpha = 0.55f)
                            EditorTrackType.AUDIO -> surfaceContainer.copy(alpha = 0.42f)
                            EditorTrackType.TEXT -> surfaceContainer.copy(alpha = 0.35f)
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(trackRowHeightDp(track.type))
                                .clip(RoundedCornerShape(8.dp))
                                .background(laneBg)
                                .border(0.5.dp, outlineVariant.copy(alpha = 0.22f), RoundedCornerShape(8.dp))
                                .then(
                                    if (!track.visible) Modifier.alpha(0.45f) else Modifier
                                )
                                .pointerInput(track.id) {
                                    detectTapGestures {
                                        if (!pinchSessionActive) {
                                            selectedGap = null
                                            latestOnClearAllSelection()
                                        }
                                    }
                                }
                                .onGloballyPositioned { coords ->
                                    val b = coords.boundsInParent()
                                    trackBoundsMap[track.id] = TrackVerticalBounds(b.top, b.bottom)
                                }
                        ) {
                            when (track.type) {
                                EditorTrackType.VIDEO -> {
                                    val laneClips = project.clips
                                        .filter { it.trackId == track.id }
                                        .sortedBy { it.timelineStartMs }
                                    val leadVideoMs = laneClips.firstOrNull()?.timelineStartMs ?: 0L
                                    if (leadVideoMs > 10L) {
                                        val leadKey = TimelineGapKey(track.id, 0L, leadVideoMs)
                                        TimelineGapOverlay(
                                            gapKey = leadKey,
                                            startDp = 0.dp,
                                            widthDp = ((leadVideoMs / 1000f) * dpPerSec).dp,
                                            isSelected = selectedGap == leadKey,
                                            isLocked = track.locked,
                                            onSelectGap = {
                                                latestOnClearAllSelection()
                                                selectedGap = leadKey
                                            },
                                            onDismissGap = { if (selectedGap == leadKey) selectedGap = null },
                                            onCloseGap = { rippleAll -> onClearLeadingSpace(track.id, rippleAll) },
                                            isLeadingSpace = true
                                        )
                                    }
                                    laneClips.forEachIndexed { idx, clip ->
                                        val itemKey = timelineItemKey(EditorTrackType.VIDEO, clip.id)
                                        val isBeingDragged = dragPreview?.itemId == clip.id ||
                                            (multiDragPreview?.clipIds?.contains(clip.id) == true)
                                        val nextClip = laneClips.getOrNull(idx + 1)
                                        val startDpVal = (clip.timelineStartMs / 1000f) * dpPerSec
                                        val rawWidthDpVal = (clip.effectiveDurationMs / 1000f) * dpPerSec
                                        val maxWidthBeforeNext = nextClip?.let {
                                            (((it.timelineStartMs - clip.timelineStartMs) / 1000f) * dpPerSec).coerceAtLeast(1f)
                                        } ?: rawWidthDpVal
                                        val startDp = startDpVal.dp
                                        val widthDp = rawWidthDpVal.coerceAtMost(maxWidthBeforeNext).coerceAtLeast(2f).dp
                                        val isSelected = itemKey in selectedTimelineKeys || clip.id == activeClipId

                                        TimelineVideoClipItem(
                                            clip = clip,
                                            playheadMs = playheadMs,
                                            startDp = startDp,
                                            widthDp = widthDp,
                                            pxPerMsProvider = { latestPxPerMs },
                                            isPinchingProvider = { pinchSessionActive },
                                            isSelected = isSelected,
                                            isMultiSelect = isMultiSelect,
                                            selectedCount = selectedTimelineKeys.size,
                                            isFadesSheetOpen = isFadesSheetOpen,
                                            isTrackLocked = track.locked,
                                            isTrackMuted = track.muted,
                                            isDraggingSource = isBeingDragged,
                                            isSwapTarget = dragPreview?.swapTargetId == clip.id,
                                            isReversing = clip.id in reversingClipIds,
                                            menuExpanded = contextMenuTargetKey == itemKey && !isMultiSelect,
                                            onDismissMenu = { if (contextMenuTargetKey == itemKey) contextMenuTargetKey = null },
                                            onSeekToRelativeSec = { sec -> onSeekToClipRelativeSec(clip.timelineStartMs, sec) },
                                            frames = filmstrips[clip.id].orEmpty(),
                                            peaks = waveforms[clip.id].orEmpty(),
                                            primary = primary,
                                            secondary = secondary,
                                            tertiary = tertiary,
                                            surfaceHigh = surfaceHigh,
                                            onSelect = {
                                                selectedGap = null
                                                val allowMulti = latestIsMultiSelect || contextMenuTargetKey != null
                                                onTapTimelineItem(EditorTrackType.VIDEO, clip.id, allowMulti)
                                            },
                                            onEnsureSelectedForMenu = {
                                                selectedGap = null
                                                onEnsureItemSelectedForMenu(EditorTrackType.VIDEO, clip.id)
                                                contextMenuTargetKey = itemKey
                                            },
                                            onEnterMultiSelect = {
                                                if (!isMultiSelectMode) onToggleMultiSelectMode()
                                            },
                                            onUnlink = { onUnlinkClip(clip.id) },
                                            onSetFades = { fIn, fOut -> onSetClipFades(clip.id, fIn, fOut) },
                                            onCommitFades = onCommitContinuousEdit,
                                            onLeftTrim = { deltaSourceMs ->
                                                onTrimClipByDelta(clip.id, true, deltaSourceMs)
                                            },
                                            onRightTrim = { deltaSourceMs ->
                                                onTrimClipByDelta(clip.id, false, deltaSourceMs)
                                            },
                                            onTrimEndSnap = { isLeft ->
                                                val cur = latestProject.clips.firstOrNull { it.id == clip.id }
                                                if (cur != null && latestSnapEnabled) {
                                                    if (isLeft) {
                                                        val snappedStart = computeSnappedTimestamp(cur.id, cur.timelineStartMs, cur.linkGroupId)
                                                        val diffEff = snappedStart - cur.timelineStartMs
                                                        if (diffEff != 0L) {
                                                            val diffSrc = if (cur.isImage) diffEff else (diffEff * cur.speed).toLong()
                                                            onTrimClipByDelta(cur.id, true, diffSrc)
                                                        }
                                                    } else {
                                                        val snappedEnd = computeSnappedTimestamp(cur.id, cur.timelineEndMs, cur.linkGroupId)
                                                        val diffEff = snappedEnd - cur.timelineEndMs
                                                        if (diffEff != 0L) {
                                                            val diffSrc = if (cur.isImage) diffEff else (diffEff * cur.speed).toLong()
                                                            onTrimClipByDelta(cur.id, false, diffSrc)
                                                        }
                                                    }
                                                }
                                                onCommitContinuousEdit()
                                            },
                                            onDragUpdate = { dragDelta ->
                                                val curClip = latestProject.clips.firstOrNull { it.id == clip.id } ?: clip
                                                if (latestSelectedKeys.size >= 2 && itemKey in latestSelectedKeys) {
                                                    updateMultiDrag(
                                                        originKey = itemKey,
                                                        anchorItemId = curClip.id,
                                                        anchorStartMs = curClip.timelineStartMs,
                                                        anchorDurMs = curClip.effectiveDurationMs,
                                                        anchorLinkGroupId = curClip.linkGroupId,
                                                        dragX = dragDelta.x
                                                    )
                                                } else {
                                                    multiDragPreview = null
                                                    val rawStart = (curClip.timelineStartMs + (dragDelta.x / latestPxPerMs).toLong()).coerceAtLeast(0L)
                                                    val targetId = findTargetTrackAtOffsetY(EditorTrackType.VIDEO, curClip.trackId, dragDelta.y)
                                                    val draggedMoved = abs(rawStart - curClip.timelineStartMs) > 120L || targetId != curClip.trackId
                                                    val rawCenterMs = rawStart + curClip.effectiveDurationMs / 2L
                                                    val swapTarget = if (draggedMoved && !latestProject.isTrackLocked(targetId)) {
                                                        latestProject.clips.firstOrNull { other ->
                                                            other.trackId == targetId &&
                                                                other.id != curClip.id &&
                                                                rawCenterMs in other.timelineStartMs..other.timelineEndMs
                                                        }
                                                    } else null
                                                    if (swapTarget != null) {
                                                        if (swapTarget.id != lastHapticSwapId) {
                                                            lastHapticSwapId = swapTarget.id
                                                            lastHapticSnapMs = null
                                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                        }
                                                        dragPreview = TimelineDragPreview(
                                                            itemId = curClip.id,
                                                            trackType = EditorTrackType.VIDEO,
                                                            targetTrackId = targetId,
                                                            startMs = swapTarget.timelineStartMs,
                                                            durationMs = swapTarget.effectiveDurationMs,
                                                            snappedAtMs = null,
                                                            swapTargetId = swapTarget.id
                                                        )
                                                    } else {
                                                        lastHapticSwapId = null
                                                        val (snappedStart, hitAnchor) = computeSnappedStart(
                                                            itemId = curClip.id,
                                                            rawStartMs = rawStart,
                                                            durationMs = curClip.effectiveDurationMs,
                                                            excludeLinkGroupId = curClip.linkGroupId
                                                        )
                                                        val intervals = latestProject.clips
                                                            .filter { it.trackId == targetId && it.id != curClip.id }
                                                            .map { it.timelineStartMs to it.timelineEndMs }
                                                        val validStart = EditorViewModel.resolveNonOverlappingStart(
                                                            intervals = intervals,
                                                            requestedStartMs = snappedStart,
                                                            itemDurationMs = curClip.effectiveDurationMs
                                                        )
                                                        val finalAnchor = resolveSnapAnchorAfterClamp(
                                                            validStart = validStart,
                                                            durationMs = curClip.effectiveDurationMs,
                                                            snappedStart = snappedStart,
                                                            hitAnchor = hitAnchor,
                                                            intervals = intervals
                                                        )
                                                        if (finalAnchor != null && finalAnchor != lastHapticSnapMs) {
                                                            lastHapticSnapMs = finalAnchor
                                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                        } else if (finalAnchor == null) {
                                                            lastHapticSnapMs = null
                                                        }
                                                        dragPreview = TimelineDragPreview(
                                                            itemId = curClip.id,
                                                            trackType = EditorTrackType.VIDEO,
                                                            targetTrackId = targetId,
                                                            startMs = validStart,
                                                            durationMs = curClip.effectiveDurationMs,
                                                            snappedAtMs = finalAnchor,
                                                            swapTargetId = null
                                                        )
                                                    }
                                                }
                                            },
                                            onDragDrop = {
                                                val pendingMulti = multiDragPreview
                                                val pending = dragPreview
                                                multiDragPreview = null
                                                dragPreview = null
                                                lastHapticSnapMs = null
                                                lastHapticSwapId = null
                                                if (pendingMulti != null && pendingMulti.originKey == itemKey) {
                                                    onMoveSelectedTimelineItems(latestSelectedKeys, pendingMulti.deltaMs, true)
                                                } else if (pending != null && pending.itemId == clip.id) {
                                                    val swapId = pending.swapTargetId
                                                    if (swapId != null) {
                                                        onSwapVideoClips(clip.id, swapId)
                                                    } else {
                                                        onMoveVideoClip(clip.id, pending.targetTrackId, pending.startMs)
                                                        onCommitContinuousEdit()
                                                    }
                                                }
                                            },
                                            onDragCancel = {
                                                dragPreview = null
                                                multiDragPreview = null
                                                lastHapticSnapMs = null
                                                lastHapticSwapId = null
                                            },
                                            onSplitAtPlayhead = onSplitAtPlayhead,
                                            onDuplicate = { onDuplicateClip(clip.id) },
                                            onToggleMute = { onToggleClipMute(clip.id) },
                                            onResetTrim = { onResetClipTrim(clip.id) },
                                            onDelete = { onDeleteClip(clip.id) }
                                        )
                                    }

                                    // Empty gaps strictly between consecutive video clips
                                    for (i in 1 until laneClips.size) {
                                        val prev = laneClips[i - 1]
                                        val next = laneClips[i]
                                        val gapMs = next.timelineStartMs - prev.timelineEndMs
                                        if (gapMs > 10L) {
                                            val gapKey = TimelineGapKey(track.id, prev.timelineEndMs, next.timelineStartMs)
                                            TimelineGapOverlay(
                                                gapKey = gapKey,
                                                startDp = ((prev.timelineEndMs / 1000f) * dpPerSec).dp,
                                                widthDp = ((gapMs / 1000f) * dpPerSec).dp,
                                                isSelected = selectedGap == gapKey,
                                                isLocked = track.locked,
                                                onSelectGap = {
                                                    latestOnClearAllSelection()
                                                    selectedGap = gapKey
                                                },
                                                onDismissGap = { if (selectedGap == gapKey) selectedGap = null },
                                                onCloseGap = { rippleAll ->
                                                    onCloseGap(track.id, prev.timelineEndMs, next.timelineStartMs, rippleAll)
                                                },
                                                onCloseAllGaps = { onCloseAllGaps(track.id) }
                                            )
                                        } else if (abs(gapMs) <= 10L && dpPerSec >= 18f) {
                                            val prevWidthDp = (prev.effectiveDurationMs / 1000f) * dpPerSec
                                            val nextWidthDp = (next.effectiveDurationMs / 1000f) * dpPerSec
                                            if (prevWidthDp >= 26f && nextWidthDp >= 26f) {
                                                TimelineTransitionSeamConnector(
                                                    clipId = next.id,
                                                    seamCenterDp = ((next.timelineStartMs / 1000f) * dpPerSec).dp,
                                                    currentType = next.transitionInType,
                                                    currentDurationMs = next.transitionInDurationMs,
                                                    isLocked = track.locked,
                                                    primary = primary,
                                                    onApplyTransition = { type, durMs, applyAll ->
                                                        onSetClipTransition(next.id, type, durMs, applyAll)
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }

                                EditorTrackType.AUDIO -> {
                                    val laneAudio = project.audioTracks
                                        .filter { it.trackId == track.id }
                                        .sortedBy { it.startOffsetMs }
                                    val leadAudioMs = laneAudio.firstOrNull()?.startOffsetMs ?: 0L
                                    if (leadAudioMs > 10L) {
                                        val leadKey = TimelineGapKey(track.id, 0L, leadAudioMs)
                                        TimelineGapOverlay(
                                            gapKey = leadKey,
                                            startDp = 0.dp,
                                            widthDp = ((leadAudioMs / 1000f) * dpPerSec).dp,
                                            isSelected = selectedGap == leadKey,
                                            isLocked = track.locked,
                                            onSelectGap = {
                                                latestOnClearAllSelection()
                                                selectedGap = leadKey
                                            },
                                            onDismissGap = { if (selectedGap == leadKey) selectedGap = null },
                                            onCloseGap = { rippleAll -> onClearLeadingSpace(track.id, rippleAll) },
                                            isLeadingSpace = true
                                        )
                                    }
                                    laneAudio.forEachIndexed { idx, audioClip ->
                                        val itemKey = timelineItemKey(EditorTrackType.AUDIO, audioClip.id)
                                        val isBeingDragged = dragPreview?.itemId == audioClip.id ||
                                            (multiDragPreview?.audioIds?.contains(audioClip.id) == true)
                                        val nextAudio = laneAudio.getOrNull(idx + 1)
                                        val startDpVal = (audioClip.startOffsetMs / 1000f) * dpPerSec
                                        val rawWidthDpVal = (audioClip.trimmedDurationMs / 1000f) * dpPerSec
                                        val maxWidthBeforeNext = nextAudio?.let {
                                            (((it.startOffsetMs - audioClip.startOffsetMs) / 1000f) * dpPerSec).coerceAtLeast(1f)
                                        } ?: rawWidthDpVal
                                        val startDp = startDpVal.dp
                                        val widthDp = rawWidthDpVal.coerceAtMost(maxWidthBeforeNext).coerceAtLeast(2f).dp
                                        val isSelected = itemKey in selectedTimelineKeys || audioClip.id == activeAudioClipId

                                        TimelineAudioClipItem(
                                            audioClip = audioClip,
                                            playheadMs = playheadMs,
                                            startDp = startDp,
                                            widthDp = widthDp,
                                            pxPerMsProvider = { latestPxPerMs },
                                            isPinchingProvider = { pinchSessionActive },
                                            isSelected = isSelected,
                                            isMultiSelect = isMultiSelect,
                                            selectedCount = selectedTimelineKeys.size,
                                            isFadesSheetOpen = isFadesSheetOpen,
                                            isTrackLocked = track.locked,
                                            isTrackMuted = track.muted,
                                            isDraggingSource = isBeingDragged,
                                            isSwapTarget = dragPreview?.swapTargetId == audioClip.id,
                                            menuExpanded = contextMenuTargetKey == itemKey && !isMultiSelect,
                                            onDismissMenu = { if (contextMenuTargetKey == itemKey) contextMenuTargetKey = null },
                                            onSeekToRelativeSec = { sec -> onSeekToClipRelativeSec(audioClip.startOffsetMs, sec) },
                                            peaks = waveforms[audioClip.id].orEmpty(),
                                            primary = primary,
                                            secondary = secondary,
                                            tertiary = tertiary,
                                            surfaceHigh = surfaceHigh,
                                            onSelect = {
                                                selectedGap = null
                                                val allowMulti = latestIsMultiSelect || contextMenuTargetKey != null
                                                onTapTimelineItem(EditorTrackType.AUDIO, audioClip.id, allowMulti)
                                            },
                                            onEnsureSelectedForMenu = {
                                                selectedGap = null
                                                onEnsureItemSelectedForMenu(EditorTrackType.AUDIO, audioClip.id)
                                                contextMenuTargetKey = itemKey
                                            },
                                            onEnterMultiSelect = {
                                                if (!isMultiSelectMode) onToggleMultiSelectMode()
                                            },
                                            onUnlink = { onUnlinkAudio(audioClip.id) },
                                            onSetFades = { fIn, fOut -> onSetAudioFades(audioClip.id, fIn, fOut) },
                                            onCommitFades = onCommitContinuousEdit,
                                            onLeftTrim = { deltaMs ->
                                                onTrimAudioClipByDelta(audioClip.id, true, deltaMs)
                                            },
                                            onRightTrim = { deltaMs ->
                                                onTrimAudioClipByDelta(audioClip.id, false, deltaMs)
                                            },
                                            onTrimCommit = { isLeft ->
                                                val cur = latestProject.audioTracks.firstOrNull { it.id == audioClip.id }
                                                if (cur != null && latestSnapEnabled) {
                                                    if (isLeft) {
                                                        val snappedStart = computeSnappedTimestamp(cur.id, cur.startOffsetMs, cur.linkGroupId)
                                                        val diff = snappedStart - cur.startOffsetMs
                                                        if (diff != 0L) onTrimAudioClipByDelta(cur.id, true, diff)
                                                    } else {
                                                        val snappedEnd = computeSnappedTimestamp(cur.id, cur.timelineEndMs, cur.linkGroupId)
                                                        val diff = snappedEnd - cur.timelineEndMs
                                                        if (diff != 0L) onTrimAudioClipByDelta(cur.id, false, diff)
                                                    }
                                                }
                                                onCommitContinuousEdit()
                                            },
                                            onDragUpdate = { dragDelta ->
                                                val cur = latestProject.audioTracks.firstOrNull { it.id == audioClip.id } ?: audioClip
                                                if (latestSelectedKeys.size >= 2 && itemKey in latestSelectedKeys) {
                                                    updateMultiDrag(
                                                        originKey = itemKey,
                                                        anchorItemId = cur.id,
                                                        anchorStartMs = cur.startOffsetMs,
                                                        anchorDurMs = cur.trimmedDurationMs,
                                                        anchorLinkGroupId = cur.linkGroupId,
                                                        dragX = dragDelta.x
                                                    )
                                                } else {
                                                    multiDragPreview = null
                                                    val rawStart = (cur.startOffsetMs + (dragDelta.x / latestPxPerMs).toLong()).coerceAtLeast(0L)
                                                    val targetId = findTargetTrackAtOffsetY(EditorTrackType.AUDIO, cur.trackId, dragDelta.y)
                                                    val draggedMoved = abs(rawStart - cur.startOffsetMs) > 120L || targetId != cur.trackId
                                                    val rawCenterMs = rawStart + cur.trimmedDurationMs / 2L
                                                    val swapTarget = if (draggedMoved && !latestProject.isTrackLocked(targetId)) {
                                                        latestProject.audioTracks.firstOrNull { other ->
                                                            other.trackId == targetId &&
                                                                other.id != cur.id &&
                                                                rawCenterMs in other.startOffsetMs..other.timelineEndMs
                                                        }
                                                    } else null
                                                    if (swapTarget != null) {
                                                        if (swapTarget.id != lastHapticSwapId) {
                                                            lastHapticSwapId = swapTarget.id
                                                            lastHapticSnapMs = null
                                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                        }
                                                        dragPreview = TimelineDragPreview(
                                                            itemId = cur.id,
                                                            trackType = EditorTrackType.AUDIO,
                                                            targetTrackId = targetId,
                                                            startMs = swapTarget.startOffsetMs,
                                                            durationMs = swapTarget.trimmedDurationMs,
                                                            snappedAtMs = null,
                                                            swapTargetId = swapTarget.id
                                                        )
                                                    } else {
                                                        lastHapticSwapId = null
                                                        val (snappedStart, hitAnchor) = computeSnappedStart(
                                                            itemId = cur.id,
                                                            rawStartMs = rawStart,
                                                            durationMs = cur.trimmedDurationMs,
                                                            excludeLinkGroupId = cur.linkGroupId
                                                        )
                                                        val intervals = latestProject.audioTracks
                                                            .filter { it.trackId == targetId && it.id != cur.id }
                                                            .map { it.startOffsetMs to it.timelineEndMs }
                                                        val validStart = EditorViewModel.resolveNonOverlappingStart(
                                                            intervals = intervals,
                                                            requestedStartMs = snappedStart,
                                                            itemDurationMs = cur.trimmedDurationMs
                                                        )
                                                        val finalAnchor = resolveSnapAnchorAfterClamp(
                                                            validStart = validStart,
                                                            durationMs = cur.trimmedDurationMs,
                                                            snappedStart = snappedStart,
                                                            hitAnchor = hitAnchor,
                                                            intervals = intervals
                                                        )
                                                        if (finalAnchor != null && finalAnchor != lastHapticSnapMs) {
                                                            lastHapticSnapMs = finalAnchor
                                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                        } else if (finalAnchor == null) {
                                                            lastHapticSnapMs = null
                                                        }
                                                        dragPreview = TimelineDragPreview(
                                                            itemId = cur.id,
                                                            trackType = EditorTrackType.AUDIO,
                                                            targetTrackId = targetId,
                                                            startMs = validStart,
                                                            durationMs = cur.trimmedDurationMs,
                                                            snappedAtMs = finalAnchor,
                                                            swapTargetId = null
                                                        )
                                                    }
                                                }
                                            },
                                            onDragDrop = {
                                                val pendingMulti = multiDragPreview
                                                val pending = dragPreview
                                                multiDragPreview = null
                                                dragPreview = null
                                                lastHapticSnapMs = null
                                                lastHapticSwapId = null
                                                if (pendingMulti != null && pendingMulti.originKey == itemKey) {
                                                    onMoveSelectedTimelineItems(latestSelectedKeys, pendingMulti.deltaMs, true)
                                                } else if (pending != null && pending.itemId == audioClip.id) {
                                                    val swapId = pending.swapTargetId
                                                    if (swapId != null) {
                                                        onSwapAudioClips(audioClip.id, swapId)
                                                    } else {
                                                        onMoveAudioClip(audioClip.id, pending.targetTrackId, pending.startMs)
                                                        onCommitContinuousEdit()
                                                    }
                                                }
                                            },
                                            onDragCancel = {
                                                dragPreview = null
                                                multiDragPreview = null
                                                lastHapticSnapMs = null
                                                lastHapticSwapId = null
                                            },
                                            onDuplicate = { onDuplicateAudioClip(audioClip.id) },
                                            onToggleMute = { onToggleAudioTrackMute(audioClip.id) },
                                            onResetTrim = { onResetAudioClipTrim(audioClip.id) },
                                            onDelete = { onDeleteAudioTrack(audioClip.id) }
                                        )
                                    }

                                    // Empty gaps strictly between consecutive audio clips
                                    for (i in 1 until laneAudio.size) {
                                        val prev = laneAudio[i - 1]
                                        val next = laneAudio[i]
                                        val gapMs = next.startOffsetMs - prev.timelineEndMs
                                        if (gapMs > 10L) {
                                            val gapKey = TimelineGapKey(track.id, prev.timelineEndMs, next.startOffsetMs)
                                            TimelineGapOverlay(
                                                gapKey = gapKey,
                                                startDp = ((prev.timelineEndMs / 1000f) * dpPerSec).dp,
                                                widthDp = ((gapMs / 1000f) * dpPerSec).dp,
                                                isSelected = selectedGap == gapKey,
                                                isLocked = track.locked,
                                                onSelectGap = {
                                                    latestOnClearAllSelection()
                                                    selectedGap = gapKey
                                                },
                                                onDismissGap = { if (selectedGap == gapKey) selectedGap = null },
                                                onCloseGap = { rippleAll ->
                                                    onCloseGap(track.id, prev.timelineEndMs, next.startOffsetMs, rippleAll)
                                                },
                                                onCloseAllGaps = { onCloseAllGaps(track.id) }
                                            )
                                        }
                                    }
                                }

                                EditorTrackType.TEXT -> {
                                    val laneTexts = project.textOverlays
                                        .filter { it.trackId == track.id }
                                        .sortedBy { it.startMs }
                                    val leadTextMs = laneTexts.firstOrNull()?.startMs ?: 0L
                                    if (leadTextMs > 10L) {
                                        val leadKey = TimelineGapKey(track.id, 0L, leadTextMs)
                                        TimelineGapOverlay(
                                            gapKey = leadKey,
                                            startDp = 0.dp,
                                            widthDp = ((leadTextMs / 1000f) * dpPerSec).dp,
                                            isSelected = selectedGap == leadKey,
                                            isLocked = track.locked,
                                            onSelectGap = {
                                                latestOnClearAllSelection()
                                                selectedGap = leadKey
                                            },
                                            onDismissGap = { if (selectedGap == leadKey) selectedGap = null },
                                            onCloseGap = { rippleAll -> onClearLeadingSpace(track.id, rippleAll) },
                                            isLeadingSpace = true
                                        )
                                    }
                                    laneTexts.forEachIndexed { idx, ov ->
                                        val itemKey = timelineItemKey(EditorTrackType.TEXT, ov.id)
                                        val isBeingDragged = dragPreview?.itemId == ov.id ||
                                            (multiDragPreview?.textIds?.contains(ov.id) == true)
                                        val isSelected = itemKey in selectedTimelineKeys || ov.id == activeTextId
                                        if (!isSelected && !isBeingDragged &&
                                            (ov.endMs < visibleStartMs - 1_000L || ov.startMs > visibleEndMs + 1_000L)
                                        ) {
                                            return@forEachIndexed
                                        }
                                        val nextOv = laneTexts.getOrNull(idx + 1)
                                        val startDpVal = (ov.startMs / 1000f) * dpPerSec
                                        val rawWidthDpVal = (ov.durationMs / 1000f) * dpPerSec
                                        val maxWidthBeforeNext = nextOv?.let {
                                            (((it.startMs - ov.startMs) / 1000f) * dpPerSec).coerceAtLeast(1f)
                                        } ?: rawWidthDpVal
                                        val startDp = startDpVal.dp
                                        val widthDp = rawWidthDpVal.coerceAtMost(maxWidthBeforeNext).coerceAtLeast(2f).dp

                                        TimelineTextClipItem(
                                            overlay = ov,
                                            startDp = startDp,
                                            widthDp = widthDp,
                                            pxPerMsProvider = { latestPxPerMs },
                                            isPinchingProvider = { pinchSessionActive },
                                            isSelected = isSelected,
                                            isMultiSelect = isMultiSelect,
                                            selectedCount = selectedTimelineKeys.size,
                                            isTrackLocked = track.locked,
                                            isDraggingSource = isBeingDragged,
                                            menuExpanded = contextMenuTargetKey == itemKey && !isMultiSelect,
                                            onDismissMenu = { if (contextMenuTargetKey == itemKey) contextMenuTargetKey = null },
                                            primary = primary,
                                            secondary = secondary,
                                            surfaceHigh = surfaceHigh,
                                            onSelect = {
                                                selectedGap = null
                                                val allowMulti = latestIsMultiSelect || contextMenuTargetKey != null
                                                onTapTimelineItem(EditorTrackType.TEXT, ov.id, allowMulti)
                                            },
                                            onEnsureSelectedForMenu = {
                                                selectedGap = null
                                                onEnsureItemSelectedForMenu(EditorTrackType.TEXT, ov.id)
                                                contextMenuTargetKey = itemKey
                                            },
                                            onEnterMultiSelect = {
                                                if (!isMultiSelectMode) onToggleMultiSelectMode()
                                            },
                                            onLeftTrim = { deltaMs ->
                                                onTrimTextByDelta(ov.id, true, deltaMs)
                                            },
                                            onRightTrim = { deltaMs ->
                                                onTrimTextByDelta(ov.id, false, deltaMs)
                                            },
                                            onTrimCommit = { isLeft ->
                                                val cur = latestProject.textOverlays.firstOrNull { it.id == ov.id }
                                                if (cur != null && latestSnapEnabled) {
                                                    if (isLeft) {
                                                        val snappedStart = computeSnappedTimestamp(cur.id, cur.startMs)
                                                        val diff = snappedStart - cur.startMs
                                                        if (diff != 0L) onTrimTextByDelta(cur.id, true, diff)
                                                    } else {
                                                        val snappedEnd = computeSnappedTimestamp(cur.id, cur.endMs)
                                                        val diff = snappedEnd - cur.endMs
                                                        if (diff != 0L) onTrimTextByDelta(cur.id, false, diff)
                                                    }
                                                }
                                                onCommitContinuousEdit()
                                            },
                                            onDragUpdate = { dragDelta ->
                                                val cur = latestProject.textOverlays.firstOrNull { it.id == ov.id } ?: ov
                                                if (latestSelectedKeys.size >= 2 && itemKey in latestSelectedKeys) {
                                                    updateMultiDrag(
                                                        originKey = itemKey,
                                                        anchorItemId = cur.id,
                                                        anchorStartMs = cur.startMs,
                                                        anchorDurMs = cur.durationMs,
                                                        anchorLinkGroupId = null,
                                                        dragX = dragDelta.x
                                                    )
                                                } else {
                                                    multiDragPreview = null
                                                    val rawStart = (cur.startMs + (dragDelta.x / latestPxPerMs).toLong()).coerceAtLeast(0L)
                                                    val targetId = findTargetTrackAtOffsetY(EditorTrackType.TEXT, cur.trackId, dragDelta.y)
                                                    val (snappedStart, hitAnchor) = computeSnappedStart(
                                                        itemId = cur.id,
                                                        rawStartMs = rawStart,
                                                        durationMs = cur.durationMs
                                                    )
                                                    val intervals = latestProject.textOverlays
                                                        .filter { it.trackId == targetId && it.id != cur.id }
                                                        .map { it.startMs to it.endMs }
                                                    val validStart = EditorViewModel.resolveNonOverlappingStart(
                                                        intervals = intervals,
                                                        requestedStartMs = snappedStart,
                                                        itemDurationMs = cur.durationMs
                                                    )
                                                    val finalAnchor = resolveSnapAnchorAfterClamp(
                                                        validStart = validStart,
                                                        durationMs = cur.durationMs,
                                                        snappedStart = snappedStart,
                                                        hitAnchor = hitAnchor,
                                                        intervals = intervals
                                                    )
                                                    if (finalAnchor != null && finalAnchor != lastHapticSnapMs) {
                                                        lastHapticSnapMs = finalAnchor
                                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    } else if (finalAnchor == null) {
                                                        lastHapticSnapMs = null
                                                    }
                                                    dragPreview = TimelineDragPreview(
                                                        itemId = cur.id,
                                                        trackType = EditorTrackType.TEXT,
                                                        targetTrackId = targetId,
                                                        startMs = validStart,
                                                        durationMs = cur.durationMs,
                                                        snappedAtMs = finalAnchor
                                                    )
                                                }
                                            },
                                            onDragDrop = {
                                                val pendingMulti = multiDragPreview
                                                val pending = dragPreview
                                                multiDragPreview = null
                                                dragPreview = null
                                                lastHapticSnapMs = null
                                                if (pendingMulti != null && pendingMulti.originKey == itemKey) {
                                                    onMoveSelectedTimelineItems(latestSelectedKeys, pendingMulti.deltaMs, true)
                                                } else if (pending != null && pending.itemId == ov.id) {
                                                    onMoveTextOverlay(ov.id, pending.targetTrackId, pending.startMs, null)
                                                    onCommitContinuousEdit()
                                                }
                                            },
                                            onDragCancel = {
                                                dragPreview = null
                                                multiDragPreview = null
                                                lastHapticSnapMs = null
                                            },
                                            onEditText = { timelineEditTextTarget = ov },
                                            onDuplicate = { onDuplicateText(ov.id) },
                                            onTogglePill = {
                                                onUpdateText(ov.id, true) { cur ->
                                                    cur.copy(hasBackgroundPill = !cur.hasBackgroundPill)
                                                }
                                            },
                                            onDelete = { onDeleteText(ov.id) }
                                        )
                                    }

                                    // Empty gaps strictly between consecutive text clips
                                    for (i in 1 until laneTexts.size) {
                                        val prev = laneTexts[i - 1]
                                        val next = laneTexts[i]
                                        val gapMs = next.startMs - prev.endMs
                                        if (gapMs > 10L) {
                                            val gapKey = TimelineGapKey(track.id, prev.endMs, next.startMs)
                                            TimelineGapOverlay(
                                                gapKey = gapKey,
                                                startDp = ((prev.endMs / 1000f) * dpPerSec).dp,
                                                widthDp = ((gapMs / 1000f) * dpPerSec).dp,
                                                isSelected = selectedGap == gapKey,
                                                isLocked = track.locked,
                                                onSelectGap = {
                                                    latestOnClearAllSelection()
                                                    selectedGap = gapKey
                                                },
                                                onDismissGap = { if (selectedGap == gapKey) selectedGap = null },
                                                onCloseGap = { rippleAll ->
                                                    onCloseGap(track.id, prev.endMs, next.startMs, rippleAll)
                                                },
                                                onCloseAllGaps = { onCloseAllGaps(track.id) }
                                            )
                                        }
                                    }
                                }
                            }

                            // Synchronized multi-select drag ghosts across every affected track
                            val mPreview = multiDragPreview
                            if (mPreview != null) {
                                val ghostList: List<Triple<Long, Long, Color>> = when (track.type) {
                                    EditorTrackType.VIDEO -> project.clips
                                        .filter { it.trackId == track.id && it.id in mPreview.clipIds }
                                        .map { Triple((it.timelineStartMs + mPreview.deltaMs).coerceAtLeast(0L), it.effectiveDurationMs, primary) }
                                    EditorTrackType.AUDIO -> project.audioTracks
                                        .filter { it.trackId == track.id && it.id in mPreview.audioIds }
                                        .map { Triple((it.startOffsetMs + mPreview.deltaMs).coerceAtLeast(0L), it.trimmedDurationMs, tertiary) }
                                    EditorTrackType.TEXT -> project.textOverlays
                                        .filter { it.trackId == track.id && it.id in mPreview.textIds }
                                        .map { Triple((it.startMs + mPreview.deltaMs).coerceAtLeast(0L), it.durationMs, secondary) }
                                }
                                ghostList.forEach { (gStartMs, gDurMs, ghostColor) ->
                                    val ghostStartDp = ((gStartMs / 1000f) * dpPerSec).dp
                                    val ghostWidthDp = ((gDurMs / 1000f) * dpPerSec).coerceAtLeast(16f).dp
                                    Box(
                                        modifier = Modifier
                                            .offset(x = ghostStartDp)
                                            .width(ghostWidthDp)
                                            .fillMaxHeight()
                                            .drawBehind {
                                                drawRoundRect(
                                                    color = ghostColor.copy(alpha = 0.22f),
                                                    cornerRadius = CornerRadius(16f, 16f)
                                                )
                                                drawRoundRect(
                                                    color = ghostColor,
                                                    cornerRadius = CornerRadius(16f, 16f),
                                                    style = Stroke(
                                                        width = 4f,
                                                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f), 0f)
                                                    )
                                                )
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (ghostWidthDp >= 52.dp) {
                                            Surface(
                                                color = Color.Black.copy(alpha = 0.84f),
                                                shape = RoundedCornerShape(5.dp)
                                            ) {
                                                Text(
                                                    text = formatTimecode(gStartMs),
                                                    style = KrypticMonoStyle.copy(fontSize = 8.5.sp, fontWeight = FontWeight.Bold),
                                                    color = ghostColor,
                                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            // Ghost target placement box matching exact final drop timestamp or Swap indicator
                            val preview = dragPreview
                            if (preview != null && preview.targetTrackId == track.id) {
                                val isSwapMode = preview.swapTargetId != null
                                val ghostStartDp = ((preview.startMs / 1000f) * dpPerSec).dp
                                val ghostWidthDp = ((preview.durationMs / 1000f) * dpPerSec).coerceAtLeast(24f).dp
                                val ghostColor = if (isSwapMode) {
                                    secondary
                                } else {
                                    when (preview.trackType) {
                                        EditorTrackType.VIDEO -> primary
                                        EditorTrackType.AUDIO -> tertiary
                                        EditorTrackType.TEXT -> secondary
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .offset(x = ghostStartDp)
                                        .width(ghostWidthDp)
                                        .fillMaxHeight()
                                        .drawBehind {
                                            drawRoundRect(
                                                color = ghostColor.copy(alpha = if (isSwapMode) 0.28f else 0.22f),
                                                cornerRadius = CornerRadius(18f, 18f)
                                            )
                                            drawRoundRect(
                                                color = ghostColor,
                                                cornerRadius = CornerRadius(18f, 18f),
                                                style = Stroke(
                                                    width = if (isSwapMode) 5f else 4f,
                                                    pathEffect = if (isSwapMode) null else PathEffect.dashPathEffect(floatArrayOf(14f, 10f), 0f)
                                                )
                                            )
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Surface(
                                        color = Color.Black.copy(alpha = 0.88f),
                                        shape = RoundedCornerShape(6.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                                        ) {
                                            if (isSwapMode) {
                                                Icon(
                                                    imageVector = Icons.Rounded.SwapHoriz,
                                                    contentDescription = "Swap clip",
                                                    tint = ghostColor,
                                                    modifier = Modifier.size(12.dp)
                                                )
                                                Text(
                                                    text = "Swap",
                                                    style = KrypticMonoStyle.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold),
                                                    color = ghostColor
                                                )
                                            } else {
                                                Text(
                                                    text = formatTimecode(preview.startMs),
                                                    style = KrypticMonoStyle.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold),
                                                    color = ghostColor
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Blank filler lanes matching extra expanded timeline height (no icons or labels)
                    repeat(emptyRowCount) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(surfaceContainer.copy(alpha = 0.18f))
                                .border(0.5.dp, outlineVariant.copy(alpha = 0.12f), RoundedCornerShape(8.dp))
                                .pointerInput(Unit) {
                                    detectTapGestures {
                                        if (!pinchSessionActive) latestOnClearAllSelection()
                                    }
                                }
                        )
                    }
                }

                // Vertical snap anchor highlight line
                val snappedMs = dragPreview?.snappedAtMs ?: multiDragPreview?.snappedAtMs
                if (snappedMs != null) {
                    val snapX = (snappedMs * pxPerMs).roundToInt()
                    Box(
                        modifier = Modifier
                            .zIndex(24f)
                            .offset { IntOffset(snapX, 24) }
                            .width(2.dp)
                            .fillMaxHeight()
                            .background(tertiary.copy(alpha = 0.9f))
                    )
                }

                // Amber vertical playhead line always drawn on front over clips, gaps, and keyframes
                val playheadX = (playheadMs * pxPerMs).roundToInt()
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .zIndex(25f)
                ) {
                    Box(
                        modifier = Modifier
                            .offset { IntOffset(playheadX - with(density) { 1.dp.roundToPx() }, 0) }
                            .width(2.dp)
                            .fillMaxHeight()
                            .background(primary)
                    )
                }
            }
            }
        }

        }
    }

    val editOv = timelineEditTextTarget
    if (editOv != null) {
        var draft by remember(editOv.id) { mutableStateOf(editOv.text) }
        AlertDialog(
            onDismissRequest = { timelineEditTextTarget = null },
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            title = { Text("Edit Text") },
            text = {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it.take(120) },
                    label = { Text("Title or caption") },
                    singleLine = false,
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = draft.isNotBlank(),
                    onClick = {
                        val cleaned = draft.trim()
                        if (cleaned.isNotBlank()) {
                            onUpdateText(editOv.id, true) { it.copy(text = cleaned) }
                        }
                        timelineEditTextTarget = null
                    }
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { timelineEditTextTarget = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun TimelineKeyframeHeaderSection(
    keyframeTarget: KeyframeTargetState,
    effectiveKfProperty: AnimatableProperty,
    displayedKfChannels: List<AnimatableProperty>,
    kfStripExpanded: Boolean,
    showUnifiedKfLane: Boolean,
    showAllKfChannels: Boolean,
    leftRailWidthDp: Dp,
    sidePadDp: Dp,
    canvasWidthDp: Dp,
    dpPerSec: Float,
    pxPerMs: Float,
    playheadMs: Long,
    horizontalScrollState: androidx.compose.foundation.ScrollState,
    scrollEnabled: Boolean,
    surfaceLow: Color,
    outlineVariant: Color,
    primary: Color,
    onToggleExpanded: () -> Unit,
    onSelectProperty: (AnimatableProperty) -> Unit,
    onToggleKeyframe: (AnimatableProperty) -> Unit,
    onToggleInlineKeyframe: (AnimatableProperty) -> Unit,
    onSetKeyframeEasing: (AnimatableProperty, EasingType) -> Unit,
    onJumpAdjacentKeyframe: (Boolean, AnimatableProperty?) -> Unit,
    onClearKeyframes: (AnimatableProperty?) -> Unit,
    onToggleShowAllProperties: () -> Unit,
    onSeekToClipRelativeSec: (Long, Double) -> Unit,
    onMoveKeyframe: (AnimatableProperty, Double, Double, Boolean) -> Unit
) {
    val density = LocalDensity.current
    KrypticKeyframeToolbar(
        target = keyframeTarget,
        selectedProperty = effectiveKfProperty,
        isExpanded = kfStripExpanded,
        onToggleExpanded = onToggleExpanded,
        onSelectProperty = onSelectProperty,
        onToggleKeyframe = onToggleKeyframe,
        onSetKeyframeEasing = onSetKeyframeEasing,
        onJumpAdjacentKeyframe = onJumpAdjacentKeyframe,
        onClearKeyframes = onClearKeyframes,
        showAllProperties = showAllKfChannels,
        onToggleShowAllProperties = onToggleShowAllProperties
    )
    if (showUnifiedKfLane) {
        val kfVerticalScroll = rememberScrollState()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 108.dp)
                .verticalScroll(kfVerticalScroll)
                .background(MaterialTheme.colorScheme.surfaceContainerLowest),
            verticalAlignment = Alignment.Top
        ) {
            Column(
                modifier = Modifier
                    .width(leftRailWidthDp)
                    .drawBehind {
                        drawLine(
                            color = outlineVariant.copy(alpha = 0.45f),
                            start = Offset(size.width - 0.5f, 0f),
                            end = Offset(size.width - 0.5f, size.height),
                            strokeWidth = 1.dp.toPx()
                        )
                    }
                    .padding(vertical = 2.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                displayedKfChannels.forEachIndexed { chIdx, prop ->
                    val propKfs = keyframeTarget.keyframes[prop].orEmpty()
                    val hasAtPlayhead = propKfs.any {
                        abs(it.timeOffsetSec - keyframeTarget.localSec) <= KeyframeInterpolator.MATCH_TOLERANCE_SEC
                    }
                    val isPrimary = chIdx == 0
                    KeyframeStripHeaderCell(
                        propertyLabel = if (displayedKfChannels.size == 1) "KF·${prop.shortLaneLabel()}" else prop.shortLaneLabel(),
                        count = if (displayedKfChannels.size == 1) keyframeTarget.totalCount else propKfs.size,
                        hasKeyframeAtPlayhead = hasAtPlayhead,
                        isLocked = keyframeTarget.isLocked,
                        onSelect = {
                            if (displayedKfChannels.size == 1) onToggleExpanded()
                            else onSelectProperty(prop)
                        },
                        onDeleteAll = { onClearKeyframes(null) },
                        isPrimaryHeader = isPrimary,
                        isSelectedChannel = prop == effectiveKfProperty,
                        onToggleKeyframeAtPlayhead = if (displayedKfChannels.size > 1) {
                            { onToggleInlineKeyframe(prop) }
                        } else null,
                        channelTestTag = "timeline_kf_header_${prop.id}"
                    )
                }
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(horizontalScrollState, enabled = scrollEnabled)
                    .background(surfaceLow)
                    .padding(start = sidePadDp, end = sidePadDp, top = 2.dp, bottom = 2.dp)
            ) {
                Box(modifier = Modifier.width(canvasWidthDp)) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        displayedKfChannels.forEachIndexed { chIdx, prop ->
                            val isPrimary = chIdx == 0
                            KeyframeStripLane(
                                target = keyframeTarget,
                                selectedProperty = prop,
                                dpPerSec = dpPerSec,
                                onSeekToRelativeSec = { sec ->
                                    onSelectProperty(prop)
                                    onSeekToClipRelativeSec(keyframeTarget.timelineStartMs, sec)
                                },
                                onMoveKeyframe = onMoveKeyframe,
                                singleProperty = if (displayedKfChannels.size > 1) prop else null,
                                isPrimaryLane = isPrimary
                            )
                        }
                    }
                    val kfPlayheadX = (playheadMs * pxPerMs).roundToInt()
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .zIndex(25f)
                    ) {
                        Box(
                            modifier = Modifier
                                .offset { IntOffset(kfPlayheadX - with(density) { 1.dp.roundToPx() }, 0) }
                                .width(2.dp)
                                .fillMaxHeight()
                                .background(primary)
                        )
                    }
                }
            }
        }
        HorizontalDivider(color = outlineVariant.copy(alpha = 0.2f))
    }
}

@Composable
private fun TimelineStickyRulerRow(
    leftRailWidthDp: Dp,
    sidePadDp: Dp,
    canvasWidthDp: Dp,
    dpPerSec: Float,
    pxPerMs: Float,
    playheadMs: Long,
    canvasDurationMs: Long,
    visibleStartMs: Long,
    visibleEndMs: Long,
    showAddTrackMenu: Boolean,
    onSetShowAddTrackMenu: (Boolean) -> Unit,
    onAddTrack: (EditorTrackType) -> Unit,
    horizontalScrollState: androidx.compose.foundation.ScrollState,
    scrollEnabled: Boolean,
    latestCanvasWidthPxProvider: () -> Float,
    latestCanvasDurMsProvider: () -> Long,
    latestTotalMsProvider: () -> Long,
    latestPlayheadMsProvider: () -> Long,
    latestPxPerMsProvider: () -> Float,
    onSeek: (Long) -> Unit,
    onSetScrubbing: (Boolean) -> Unit,
    surfaceLow: Color,
    outlineVariant: Color,
    onSurfaceVariant: Color,
    primary: Color,
    tertiary: Color,
    secondary: Color
) {
    val density = LocalDensity.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(surfaceLow),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .width(leftRailWidthDp)
                .height(30.dp)
                .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                .drawBehind {
                    drawLine(
                        color = outlineVariant.copy(alpha = 0.45f),
                        start = Offset(size.width - 0.5f, 0f),
                        end = Offset(size.width - 0.5f, size.height),
                        strokeWidth = 1.dp.toPx()
                    )
                    drawLine(
                        color = outlineVariant.copy(alpha = 0.45f),
                        start = Offset(0f, size.height - 0.5f),
                        end = Offset(size.width, size.height - 0.5f),
                        strokeWidth = 1.dp.toPx()
                    )
                }
                .clickable { onSetShowAddTrackMenu(true) }
                .testTag("timeline_add_track_button"),
            contentAlignment = Alignment.Center
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = "Add track",
                    tint = primary,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = "Track",
                    style = KrypticMonoStyle.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold),
                    color = primary
                )
            }
            DropdownMenu(
                expanded = showAddTrackMenu,
                onDismissRequest = { onSetShowAddTrackMenu(false) }
            ) {
                DropdownMenuItem(
                    leadingIcon = { Icon(Icons.Rounded.Videocam, contentDescription = null, tint = primary) },
                    text = { Text("Add Video track") },
                    onClick = {
                        onSetShowAddTrackMenu(false)
                        onAddTrack(EditorTrackType.VIDEO)
                    }
                )
                DropdownMenuItem(
                    leadingIcon = { Icon(Icons.Rounded.GraphicEq, contentDescription = null, tint = tertiary) },
                    text = { Text("Add Audio track") },
                    onClick = {
                        onSetShowAddTrackMenu(false)
                        onAddTrack(EditorTrackType.AUDIO)
                    }
                )
                DropdownMenuItem(
                    leadingIcon = { Icon(Icons.Rounded.Title, contentDescription = null, tint = secondary) },
                    text = { Text("Add Text track") },
                    onClick = {
                        onSetShowAddTrackMenu(false)
                        onAddTrack(EditorTrackType.TEXT)
                    }
                )
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(horizontalScrollState, enabled = scrollEnabled)
                .padding(start = sidePadDp, end = sidePadDp)
        ) {
            val (stepMs, subdivisions) = when {
                dpPerSec >= 360f -> 200L to 4
                dpPerSec >= 180f -> 500L to 5
                dpPerSec >= 110f -> 1_000L to 5
                dpPerSec >= 60f -> 2_000L to 4
                dpPerSec >= 30f -> 4_000L to 4
                dpPerSec >= 15f -> 8_000L to 4
                dpPerSec >= 7f -> 15_000L to 3
                else -> 30_000L to 3
            }
            val minorStepMs = (stepMs / subdivisions).coerceAtLeast(1L)
            val showTenths = stepMs < 1_000L
            var rulerNeedleStartMs by remember { mutableFloatStateOf(0f) }
            Box(
                modifier = Modifier
                    .width(canvasWidthDp)
                    .height(30.dp)
                    .background(surfaceLow)
                    .drawBehind {
                        drawLine(
                            color = outlineVariant.copy(alpha = 0.45f),
                            start = Offset(0f, size.height - 0.5f),
                            end = Offset(size.width, size.height - 0.5f),
                            strokeWidth = 1.dp.toPx()
                        )
                    }
                    .pointerInput(Unit) {
                        detectTapGestures { offset ->
                            val targetMs = ((offset.x / latestCanvasWidthPxProvider()) * latestCanvasDurMsProvider())
                                .toLong()
                                .coerceIn(0L, latestTotalMsProvider())
                            onSeek(targetMs)
                        }
                    }
                    .pointerInput(Unit) {
                        detectHorizontalDragGestures(
                            onDragStart = {
                                onSetScrubbing(true)
                                rulerNeedleStartMs = latestPlayheadMsProvider().toFloat()
                            },
                            onDragEnd = { onSetScrubbing(false) },
                            onDragCancel = { onSetScrubbing(false) },
                            onHorizontalDrag = { change, _ ->
                                change.consume()
                                val targetMs = ((change.position.x / latestCanvasWidthPxProvider()) * latestCanvasDurMsProvider())
                                    .toLong()
                                    .coerceIn(0L, latestTotalMsProvider())
                                onSeek(targetMs)
                            }
                        )
                    }
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val totalSteps = (canvasDurationMs / minorStepMs).toInt()
                    for (i in 0..totalSteps) {
                        val tMs = i * minorStepMs
                        if (tMs < visibleStartMs - stepMs || tMs > visibleEndMs + stepMs) continue
                        val x = (tMs.toFloat() / canvasDurationMs.toFloat()) * size.width
                        val isMajor = (i % subdivisions == 0)
                        val isHalf = !isMajor && subdivisions % 2 == 0 && (i % (subdivisions / 2) == 0)
                        val startFrac = when {
                            isMajor -> 0.64f
                            isHalf -> 0.76f
                            else -> 0.85f
                        }
                        val strokeW = when {
                            isMajor -> 1.6f
                            isHalf -> 1.2f
                            else -> 1.0f
                        }
                        val alpha = when {
                            isMajor -> 0.85f
                            isHalf -> 0.55f
                            else -> 0.34f
                        }
                        drawLine(
                            color = outlineVariant.copy(alpha = alpha),
                            start = Offset(x, size.height * startFrac),
                            end = Offset(x, size.height),
                            strokeWidth = strokeW
                        )
                    }
                }
                val firstVisibleLabel = ((visibleStartMs - stepMs).coerceAtLeast(0L) / stepMs) * stepMs
                val lastVisibleLabel = (visibleEndMs + stepMs).coerceAtMost(canvasDurationMs)
                var labelMs = firstVisibleLabel
                while (labelMs <= lastVisibleLabel) {
                    val xDp = ((labelMs / 1000f) * dpPerSec).dp
                    Text(
                        text = formatRulerTime(labelMs, showTenths),
                        style = KrypticMonoStyle.copy(fontSize = 9.sp),
                        color = onSurfaceVariant.copy(alpha = 0.78f),
                        modifier = Modifier.offset(x = xDp + 3.dp, y = 9.dp)
                    )
                    labelMs += stepMs
                }
                val thumbX = (playheadMs * pxPerMs).roundToInt()
                Box(
                    modifier = Modifier
                        .zIndex(25f)
                        .offset { IntOffset(thumbX - with(density) { 24.dp.roundToPx() }, 0) }
                        .width(48.dp)
                        .height(30.dp)
                        .pointerInput(Unit) {
                            detectHorizontalDragGestures(
                                onDragStart = {
                                    onSetScrubbing(true)
                                    rulerNeedleStartMs = latestPlayheadMsProvider().toFloat()
                                },
                                onDragEnd = { onSetScrubbing(false) },
                                onDragCancel = { onSetScrubbing(false) },
                                onHorizontalDrag = { change, dragAmount ->
                                    change.consume()
                                    val curPxPerMs = latestPxPerMsProvider().coerceAtLeast(0.001f)
                                    rulerNeedleStartMs = (rulerNeedleStartMs + dragAmount / curPxPerMs)
                                        .coerceIn(0f, latestTotalMsProvider().toFloat())
                                    onSeek(rulerNeedleStartMs.toLong())
                                }
                            )
                        },
                    contentAlignment = Alignment.TopCenter
                ) {
                    Box(
                        modifier = Modifier
                            .padding(top = 1.dp)
                            .width(14.dp)
                            .height(8.dp)
                            .clip(RoundedCornerShape(bottomStart = 4.dp, bottomEnd = 4.dp, topStart = 2.dp, topEnd = 2.dp))
                            .background(primary)
                    )
                }
            }
        }
    }
}

@Composable
private fun TimelineTrackHeaderRail(
    orderedTracks: List<EditorTrack>,
    project: EditorProject,
    leftRailWidthDp: Dp,
    emptyRowCount: Int,
    menuTrack: EditorTrack?,
    onSetMenuTrack: (EditorTrack?) -> Unit,
    onToggleTrackVisibility: (String) -> Unit,
    onToggleTrackMute: (String) -> Unit,
    onToggleTrackLock: (String) -> Unit,
    onClearLeadingSpace: (String, Boolean) -> Unit,
    onCloseAllGaps: (String) -> Unit,
    onAddTrack: (EditorTrackType) -> Unit,
    onRemoveTrack: (String) -> Unit,
    primary: Color,
    secondary: Color,
    tertiary: Color,
    surfaceContainer: Color,
    outlineVariant: Color,
    onSurfaceVariant: Color
) {
    Column(
        modifier = Modifier
            .width(leftRailWidthDp)
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .drawBehind {
                drawLine(
                    color = outlineVariant.copy(alpha = 0.45f),
                    start = Offset(size.width - 0.5f, 0f),
                    end = Offset(size.width - 0.5f, size.height),
                    strokeWidth = 1.dp.toPx()
                )
            }
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        orderedTracks.forEach { track ->
            val accent = when (track.type) {
                EditorTrackType.VIDEO -> primary
                EditorTrackType.AUDIO -> tertiary
                EditorTrackType.TEXT -> secondary
            }
            val typeLabel = when {
                track.type == EditorTrackType.TEXT &&
                    (track.name.equals("SUB", true) || track.id == EditorTextOverlay.DEFAULT_SUBTITLE_TRACK_ID) -> "SRT"
                track.type == EditorTrackType.VIDEO -> "VID"
                track.type == EditorTrackType.AUDIO -> "AUD"
                else -> "TXT"
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(trackRowHeightDp(track.type))
                    .padding(start = 4.dp, end = 5.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(
                        if (track.locked) surfaceContainer.copy(alpha = 0.55f)
                        else surfaceContainer
                    )
                    .clickable { onSetMenuTrack(track) }
                    .testTag("track_header_${track.id}")
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .width(3.dp)
                        .fillMaxHeight(0.7f)
                        .clip(RoundedCornerShape(topEnd = 2.dp, bottomEnd = 2.dp))
                        .background(if (!track.visible) onSurfaceVariant.copy(alpha = 0.3f) else accent)
                )

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = 5.dp, end = 3.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = track.name,
                            style = KrypticMonoStyle.copy(fontSize = 11.sp, fontWeight = FontWeight.Bold),
                            color = if (!track.visible) onSurfaceVariant.copy(alpha = 0.45f) else accent
                        )
                        Text(
                            text = typeLabel,
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 7.5.sp),
                            color = onSurfaceVariant.copy(alpha = 0.55f)
                        )
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (track.type != EditorTrackType.AUDIO) {
                            Icon(
                                imageVector = if (track.visible) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                                contentDescription = if (track.visible) "Visible" else "Hidden",
                                tint = if (track.visible) onSurfaceVariant.copy(alpha = 0.7f) else MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(12.dp)
                            )
                        }
                        if (track.type != EditorTrackType.TEXT) {
                            Icon(
                                imageVector = if (track.muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                                contentDescription = if (track.muted) "Muted" else "Audio on",
                                tint = if (track.muted) MaterialTheme.colorScheme.error else onSurfaceVariant.copy(alpha = 0.7f),
                                modifier = Modifier.size(12.dp)
                            )
                        }
                        if (track.locked) {
                            Icon(
                                imageVector = Icons.Rounded.Lock,
                                contentDescription = "Locked",
                                tint = primary,
                                modifier = Modifier.size(11.dp)
                            )
                        }
                    }
                }

                if (menuTrack?.id == track.id) {
                    val sameTypeCount = orderedTracks.count { it.type == track.type }
                    val canDelete = sameTypeCount > 1 || when (track.type) {
                        EditorTrackType.VIDEO -> project.clips.none { it.trackId == track.id }
                        EditorTrackType.AUDIO -> project.audioTracks.none { it.trackId == track.id }
                        EditorTrackType.TEXT -> project.textOverlays.none { it.trackId == track.id }
                    }
                    val trackLeadMs = when (track.type) {
                        EditorTrackType.VIDEO -> project.clips.filter { it.trackId == track.id }.minOfOrNull { it.timelineStartMs } ?: 0L
                        EditorTrackType.AUDIO -> project.audioTracks.filter { it.trackId == track.id }.minOfOrNull { it.startOffsetMs } ?: 0L
                        EditorTrackType.TEXT -> project.textOverlays.filter { it.trackId == track.id }.minOfOrNull { it.startMs } ?: 0L
                    }
                    val trackHasInternalGaps = when (track.type) {
                        EditorTrackType.VIDEO -> {
                            val lane = project.clips.filter { it.trackId == track.id }.sortedBy { it.timelineStartMs }
                            lane.zipWithNext().any { (a, b) -> b.timelineStartMs - a.timelineEndMs > 10L }
                        }
                        EditorTrackType.AUDIO -> {
                            val lane = project.audioTracks.filter { it.trackId == track.id }.sortedBy { it.startOffsetMs }
                            lane.zipWithNext().any { (a, b) -> b.startOffsetMs - a.timelineEndMs > 10L }
                        }
                        EditorTrackType.TEXT -> {
                            val lane = project.textOverlays.filter { it.trackId == track.id }.sortedBy { it.startMs }
                            lane.zipWithNext().any { (a, b) -> b.startMs - a.endMs > 10L }
                        }
                    }
                    DropdownMenu(
                        expanded = true,
                        onDismissRequest = { onSetMenuTrack(null) }
                    ) {
                        if (track.type != EditorTrackType.AUDIO) {
                            DropdownMenuItem(
                                leadingIcon = {
                                    Icon(
                                        if (track.visible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                        contentDescription = null
                                    )
                                },
                                text = { Text(if (track.visible) "Hide ${track.name}" else "Show ${track.name}") },
                                onClick = {
                                    onSetMenuTrack(null)
                                    onToggleTrackVisibility(track.id)
                                }
                            )
                        }
                        if (track.type != EditorTrackType.TEXT) {
                            DropdownMenuItem(
                                leadingIcon = {
                                    Icon(
                                        if (track.muted) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff,
                                        contentDescription = null
                                    )
                                },
                                text = { Text(if (track.muted) "Unmute ${track.name}" else "Mute ${track.name}") },
                                onClick = {
                                    onSetMenuTrack(null)
                                    onToggleTrackMute(track.id)
                                }
                            )
                        }
                        DropdownMenuItem(
                            leadingIcon = {
                                Icon(
                                    if (track.locked) Icons.Rounded.LockOpen else Icons.Rounded.Lock,
                                    contentDescription = null
                                )
                            },
                            text = { Text(if (track.locked) "Unlock ${track.name}" else "Lock ${track.name}") },
                            onClick = {
                                onSetMenuTrack(null)
                                onToggleTrackLock(track.id)
                            }
                        )
                        if (trackLeadMs > 10L || trackHasInternalGaps) {
                            HorizontalDivider()
                            if (trackLeadMs > 10L) {
                                val leadSec = String.format(Locale.US, "%.1fs", trackLeadMs / 1000f)
                                DropdownMenuItem(
                                    leadingIcon = { Icon(Icons.Rounded.CloseFullscreen, contentDescription = null) },
                                    text = { Text("Clear leading space ($leadSec)") },
                                    enabled = !track.locked,
                                    onClick = {
                                        onSetMenuTrack(null)
                                        onClearLeadingSpace(track.id, false)
                                    },
                                    modifier = Modifier.testTag("track_menu_clear_leading_${track.id}")
                                )
                            }
                            if (trackHasInternalGaps) {
                                DropdownMenuItem(
                                    leadingIcon = { Icon(Icons.Rounded.Compress, contentDescription = null) },
                                    text = { Text("Close all gaps") },
                                    enabled = !track.locked,
                                    onClick = {
                                        onSetMenuTrack(null)
                                        onCloseAllGaps(track.id)
                                    },
                                    modifier = Modifier.testTag("track_menu_close_gaps_${track.id}")
                                )
                            }
                        }
                        HorizontalDivider()
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Rounded.Add, contentDescription = null) },
                            text = { Text("Add ${track.type.label} track") },
                            onClick = {
                                onSetMenuTrack(null)
                                onAddTrack(track.type)
                            }
                        )
                        if (canDelete) {
                            DropdownMenuItem(
                                leadingIcon = {
                                    Icon(
                                        Icons.Rounded.DeleteOutline,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                },
                                text = { Text("Delete ${track.name}", color = MaterialTheme.colorScheme.error) },
                                onClick = {
                                    onSetMenuTrack(null)
                                    onRemoveTrack(track.id)
                                }
                            )
                        }
                    }
                }
            }
        }

        repeat(emptyRowCount) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .padding(start = 4.dp, end = 5.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(surfaceContainer.copy(alpha = 0.25f))
            )
        }
    }
}

/**
 * Unified clip body gesture modifier cleanly separating:
 * - Tap -> select item
 * - Drag middle (when selected & unlocked) -> move item freely across timeline & tracks
 * - Long-press & release -> haptic + quick actions menu
 * - Long-press & slide (unlocked) -> haptic + select + move immediately
 */
private fun Modifier.timelineClipBodyGestures(
    itemKey: String,
    isPinchingProvider: () -> Boolean,
    isSelectedProvider: () -> Boolean,
    isTrackLockedProvider: () -> Boolean,
    onSelect: () -> Unit,
    onEnsureSelectedForMenu: () -> Unit,
    onOpenMenu: () -> Unit,
    onDragStart: () -> Unit,
    onDragMove: (totalDrag: Offset) -> Unit,
    onDragDrop: () -> Unit,
    onDragCancel: () -> Unit
): Modifier = this
    .semantics {
        onClick {
            onSelect()
            true
        }
    }
    .pointerInput(itemKey) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (down.isConsumed || isPinchingProvider()) return@awaitEachGesture

            val touchSlop = viewConfiguration.touchSlop
            val longPressMs = viewConfiguration.longPressTimeoutMillis

            var totalDrag = Offset.Zero
            var isDragging = false
            var movedPastSlop = false
            var cancelledByPinch = false
            var liftedEarly = false
            var upConsumedByOther = false
            var lastUpChange: androidx.compose.ui.input.pointer.PointerInputChange? = null

            // Wait up to longPressTimeout for either quick tap, immediate drag, or long press
            val heldToLongPress = withTimeoutOrNull(longPressMs) {
                while (true) {
                    val event = awaitPointerEvent()
                    if (isPinchingProvider() || event.changes.count { it.pressed } >= 2) {
                        cancelledByPinch = true
                        return@withTimeoutOrNull false
                    }
                    val change = event.changes.firstOrNull { it.id == down.id } ?: event.changes.firstOrNull()
                    if (change == null || !change.pressed) {
                        liftedEarly = true
                        upConsumedByOther = change?.isConsumed == true
                        lastUpChange = change
                        return@withTimeoutOrNull false
                    }
                    val delta = change.positionChange()
                    totalDrag += delta
                    if (totalDrag.getDistance() > touchSlop) {
                        movedPastSlop = true
                        // Strict select-first drag: swiping an unselected clip always scrolls the timeline
                        if (isSelectedProvider() && !isTrackLockedProvider() && !change.isConsumed) {
                            change.consume()
                            isDragging = true
                            onDragStart()
                            onDragMove(totalDrag)
                        }
                        return@withTimeoutOrNull false
                    }
                }
            }

            if (cancelledByPinch || isPinchingProvider()) {
                if (isDragging) onDragCancel()
                return@awaitEachGesture
            }

            if (liftedEarly && !movedPastSlop && !upConsumedByOther) {
                lastUpChange?.consume()
                onSelect()
                return@awaitEachGesture
            }

            if (heldToLongPress == null) {
                // Preserve existing multi-selection on long-press, then open context menu
                onEnsureSelectedForMenu()
                onOpenMenu()
                while (true) {
                    val event = awaitPointerEvent()
                    event.changes.forEach { it.consume() }
                    if (event.changes.none { it.pressed }) {
                        return@awaitEachGesture
                    }
                }
            } else if (isDragging) {
                // Continue active middle-drag until pointer lifts
                while (true) {
                    val event = awaitPointerEvent()
                    if (isPinchingProvider() || event.changes.count { it.pressed } >= 2) {
                        onDragCancel()
                        return@awaitEachGesture
                    }
                    val change = event.changes.firstOrNull { it.id == down.id } ?: event.changes.firstOrNull()
                    if (change == null || !change.pressed) {
                        change?.consume()
                        onDragDrop()
                        return@awaitEachGesture
                    }
                    val step = change.positionChange()
                    if (step != Offset.Zero) {
                        change.consume()
                        totalDrag += step
                        onDragMove(totalDrag)
                    }
                }
            }
        }
    }

@Composable
private fun TimelineVideoClipItem(
    clip: EditorClip,
    playheadMs: Long,
    startDp: Dp,
    widthDp: Dp,
    pxPerMsProvider: () -> Float,
    isPinchingProvider: () -> Boolean,
    isSelected: Boolean,
    isMultiSelect: Boolean,
    selectedCount: Int,
    isFadesSheetOpen: Boolean,
    isTrackLocked: Boolean,
    isTrackMuted: Boolean,
    isDraggingSource: Boolean,
    isSwapTarget: Boolean = false,
    isReversing: Boolean,
    menuExpanded: Boolean,
    onDismissMenu: () -> Unit,
    onSeekToRelativeSec: (Double) -> Unit,
    frames: List<Bitmap>,
    peaks: List<Float>,
    primary: Color,
    secondary: Color,
    tertiary: Color,
    surfaceHigh: Color,
    onSelect: () -> Unit,
    onEnsureSelectedForMenu: () -> Unit,
    onEnterMultiSelect: () -> Unit = {},
    onUnlink: () -> Unit,
    onSetFades: (Long, Long) -> Unit,
    onCommitFades: () -> Unit,
    onLeftTrim: (deltaSourceMs: Long) -> Unit,
    onRightTrim: (deltaSourceMs: Long) -> Unit,
    onTrimEndSnap: (isLeft: Boolean) -> Unit,
    onDragUpdate: (totalDrag: Offset) -> Unit,
    onDragDrop: () -> Unit,
    onDragCancel: () -> Unit,
    onSplitAtPlayhead: () -> Unit,
    onDuplicate: () -> Unit,
    onToggleMute: () -> Unit,
    onResetTrim: () -> Unit,
    onDelete: () -> Unit
) {
    val haptics = LocalHapticFeedback.current
    val latestClip by rememberUpdatedState(clip)
    val latestSelected by rememberUpdatedState(isSelected)
    val latestLocked by rememberUpdatedState(isTrackLocked)
    val latestOnSelect by rememberUpdatedState(onSelect)
    val latestOnEnsureMenu by rememberUpdatedState(onEnsureSelectedForMenu)
    val latestOnLeftTrim by rememberUpdatedState(onLeftTrim)
    val latestOnRightTrim by rememberUpdatedState(onRightTrim)
    val latestOnTrimEndSnap by rememberUpdatedState(onTrimEndSnap)
    val latestOnDragUpdate by rememberUpdatedState(onDragUpdate)
    val latestOnDragDrop by rememberUpdatedState(onDragDrop)
    val latestOnDragCancel by rememberUpdatedState(onDragCancel)

    var leftDragAccum by remember(clip.id) { mutableFloatStateOf(0f) }
    var rightDragAccum by remember(clip.id) { mutableFloatStateOf(0f) }

    val showSingleHandles = isSelected && !isMultiSelect && !isTrackLocked
    val handleHitWidth = if (widthDp >= 96.dp) 28.dp else if (widthDp >= 52.dp) 20.dp else 10.dp
    val handleVisualWidth = if (widthDp >= 64.dp) 18.dp else if (widthDp >= 40.dp) 12.dp else 7.dp
    val cornerRadiusDp = when {
        widthDp >= 36.dp -> 10.dp
        widthDp >= 16.dp -> 5.dp
        else -> 2.dp
    }
    val borderStrokeDp = when {
        isSwapTarget -> 2.5.dp
        !isSelected -> if (widthDp >= 16.dp) 1.dp else 0.5.dp
        widthDp >= 36.dp -> 2.5.dp
        widthDp >= 16.dp -> 1.5.dp
        else -> 1.dp
    }
    val borderColor = when {
        isSwapTarget -> secondary
        isSelected -> primary
        else -> Color.White.copy(alpha = 0.1f)
    }
    val showFadeHandles = showSingleHandles && (widthDp >= 100.dp || (isFadesSheetOpen && widthDp >= 44.dp))
    val yieldTrimToFades = showSingleHandles && isFadesSheetOpen && widthDp >= 44.dp

    Box(
        modifier = Modifier
            .offset(x = startDp)
            .width(widthDp)
            .fillMaxHeight()
            .alpha(if (isDraggingSource) 0.4f else 1f)
            .clip(RoundedCornerShape(cornerRadiusDp))
            .background(surfaceHigh)
            .border(borderStrokeDp, borderColor, RoundedCornerShape(cornerRadiusDp))
            .testTag("timeline_clip_${clip.id}")
    ) {
        if (frames.isNotEmpty()) {
            val dur = clip.sourceDurationMs.coerceAtLeast(1L).toFloat()
            val startFrac = if (clip.isImage) 0f else (clip.trimStartMs / dur).coerceIn(0f, 0.99f)
            val endFrac = if (clip.isImage) 1f else (clip.trimEndMs / dur).coerceIn(startFrac + 0.01f, 1f)
            val sliceCount = (widthDp.value / 38f).roundToInt().coerceIn(2, 24)
            Row(modifier = Modifier.fillMaxSize()) {
                for (i in 0 until sliceCount) {
                    val u = startFrac + (endFrac - startFrac) * ((i + 0.5f) / sliceCount.toFloat())
                    val idx = (u * frames.size).toInt().coerceIn(0, frames.lastIndex)
                    Image(
                        bitmap = frames[idx].asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    )
                }
            }
        }

        if (clip.hasAudio && !clip.hasDetachedAudio && !clip.isImage && !clip.muted && !isTrackMuted && peaks.isNotEmpty()) {
            val durMs = clip.sourceDurationMs.coerceAtLeast(1L).toFloat()
            val startFrac = (clip.trimStartMs.toFloat() / durMs).coerceIn(0f, 0.999f)
            val endFrac = (clip.trimEndMs.toFloat() / durMs).coerceIn(startFrac + 0.001f, 1f)
            Canvas(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(14.dp)
                    .background(Color.Black.copy(alpha = 0.45f))
            ) {
                val w = size.width
                val h = size.height
                if (w > 1f && peaks.isNotEmpty()) {
                    val lastIdx = peaks.lastIndex
                    val stepPx = 1.dp.toPx().coerceAtLeast(1f)
                    val sampleCount = (w / stepPx).toInt().coerceAtLeast(2)
                    val spanFrac = endFrac - startFrac
                    val fillPath = Path()
                    val edgePath = Path()
                    fillPath.moveTo(0f, h)
                    for (i in 0..sampleCount) {
                        val rel = i.toFloat() / sampleCount.toFloat()
                        val halfStep = 0.5f / sampleCount.toFloat()
                        val u0 = (startFrac + spanFrac * (rel - halfStep)).coerceIn(startFrac, endFrac)
                        val u1 = (startFrac + spanFrac * (rel + halfStep)).coerceIn(u0, endFrac)
                        val idx0 = (u0 * peaks.size).toInt().coerceIn(0, lastIdx)
                        val idx1 = (u1 * peaks.size).toInt().coerceIn(idx0, lastIdx)
                        var localMax = 0f
                        for (j in idx0..idx1) {
                            val v = peaks[j]
                            if (v > localMax) localMax = v
                        }
                        val x = rel * w
                        val y = (h - localMax.coerceIn(0f, 1f) * h * 0.92f).coerceIn(0f, h)
                        fillPath.lineTo(x, y)
                        if (i == 0) edgePath.moveTo(x, y) else edgePath.lineTo(x, y)
                    }
                    fillPath.lineTo(w, h)
                    fillPath.close()
                    drawPath(
                        path = fillPath,
                        color = tertiary.copy(alpha = 0.55f),
                        style = Fill
                    )
                    drawPath(
                        path = edgePath,
                        color = tertiary.copy(alpha = 0.95f),
                        style = Stroke(width = 1.2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                }
            }
        }

        // Top badges kept strictly clear of Fade-Out handle & trim bars, combined with KF count
        val clipKfCount = clip.keyframes.values.sumOf { it.size }
        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(
                    top = 3.dp,
                    end = when {
                        showFadeHandles -> 36.dp
                        isSelected -> handleVisualWidth + 3.dp
                        else -> 4.dp
                    }
                ),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (isReversing) {
                Surface(color = Color.Black.copy(alpha = 0.8f), shape = RoundedCornerShape(4.dp)) {
                    Text(
                        text = "REV…",
                        style = KrypticMonoStyle.copy(fontSize = 8.sp, fontWeight = FontWeight.Bold),
                        color = primary,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                    )
                }
            } else if (clip.isReversed && widthDp >= 44.dp) {
                Surface(color = Color.Black.copy(alpha = 0.75f), shape = RoundedCornerShape(4.dp)) {
                    Text(
                        text = "REV",
                        style = KrypticMonoStyle.copy(fontSize = 8.sp, fontWeight = FontWeight.Bold),
                        color = primary,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                    )
                }
            }
            if (clip.linkGroupId != null && widthDp >= 44.dp) {
                Surface(color = Color.Black.copy(alpha = 0.72f), shape = RoundedCornerShape(4.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Link,
                        contentDescription = "Linked audio",
                        tint = tertiary,
                        modifier = Modifier.padding(2.dp).size(10.dp)
                    )
                }
            }
            if (abs(clip.speed - 1f) > 0.01f && !clip.isImage && widthDp >= 48.dp) {
                Surface(color = Color.Black.copy(alpha = 0.75f), shape = RoundedCornerShape(4.dp)) {
                    Text(
                        text = String.format(Locale.US, "%.2gx", clip.speed),
                        style = KrypticMonoStyle.copy(fontSize = 8.sp),
                        color = primary,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                    )
                }
            }
            if (clipKfCount > 0 && widthDp >= 40.dp) {
                Surface(
                    color = Color.Black.copy(alpha = 0.72f),
                    shape = RoundedCornerShape(4.dp),
                    modifier = Modifier.testTag("timeline_clip_kf_badge_${clip.id}")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.5.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(5.dp)
                                .rotate(45f)
                                .background(KeyframeAmberActive, RoundedCornerShape(1.dp))
                        )
                        Text(
                            text = "$clipKfCount",
                            style = KrypticMonoStyle.copy(fontSize = 8.5.sp, fontWeight = FontWeight.Bold),
                            color = KeyframeAmberActive
                        )
                    }
                }
            }
        }

        if (!clip.isImage && clip.hasAudio && (clip.hasDetachedAudio || clip.muted || isTrackMuted) && widthDp >= 44.dp) {
            Surface(
                color = Color.Black.copy(alpha = 0.72f),
                shape = RoundedCornerShape(4.dp),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(
                        bottom = 3.dp,
                        start = if (isSelected) handleVisualWidth + 3.dp else 4.dp
                    )
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.VolumeOff,
                    contentDescription = if (clip.hasDetachedAudio) "Audio detached" else "Clip muted",
                    tint = Color.White.copy(alpha = 0.8f),
                    modifier = Modifier.padding(2.dp).size(10.dp)
                )
            }
        }

        if (clip.isImage && widthDp >= 44.dp) {
            Surface(
                color = Color.Black.copy(alpha = 0.7f),
                shape = RoundedCornerShape(5.dp),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(horizontal = if (isSelected) handleVisualWidth + 2.dp else 4.dp, vertical = 3.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Image,
                    contentDescription = "Photo clip",
                    tint = Color.White,
                    modifier = Modifier.padding(2.dp).size(11.dp)
                )
            }
        }

        // Middle body gesture zone strictly inside trim handles
        val centerPad = if (showSingleHandles && widthDp >= 38.dp) handleHitWidth else 0.dp
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = centerPad)
                .timelineClipBodyGestures(
                    itemKey = clip.id,
                    isPinchingProvider = isPinchingProvider,
                    isSelectedProvider = { latestSelected },
                    isTrackLockedProvider = { latestLocked },
                    onSelect = { latestOnSelect() },
                    onEnsureSelectedForMenu = { latestOnEnsureMenu() },
                    onOpenMenu = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    },
                    onDragStart = {},
                    onDragMove = { delta -> latestOnDragUpdate(delta) },
                    onDragDrop = { latestOnDragDrop() },
                    onDragCancel = { latestOnDragCancel() }
                )
        )

        // Fade ramp curves + top-corner fade handles (top 30% zone, non-conflicting with trim bars)
        TimelineFadeOverlayAndHandles(
            itemId = clip.id,
            widthDp = widthDp,
            durationMs = clip.effectiveDurationMs,
            fadeInMs = clip.fadeInMs,
            fadeOutMs = clip.fadeOutMs,
            accentColor = primary,
            showHandles = showFadeHandles,
            enlargeHandles = isFadesSheetOpen,
            pxPerMsProvider = pxPerMsProvider,
            onFadesChange = onSetFades,
            onFadesCommit = onCommitFades
        )

        // Fade/KF badges rendered inside the TopEnd row above so nothing overlaps the Fade-Out handle.

        // Enlarged Edge Trim Handles (only when single-selected, unlocked, wide enough, and not yielded to Fades mode)
        if (showSingleHandles && widthDp >= 36.dp && !yieldTrimToFades) {
            TrimHandleEdge(
                isLeft = true,
                hitWidth = handleHitWidth,
                visualWidth = handleVisualWidth,
                accentColor = primary,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxHeight(if (showFadeHandles) 0.56f else 1f)
                    .pointerInput(clip.id) {
                        detectHorizontalDragGestures(
                            onDragStart = { leftDragAccum = 0f },
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                leftDragAccum += dragAmount
                                val c = latestClip
                                val mult = if (c.isImage) 1f else c.speed
                                val curPxPerMs = pxPerMsProvider().coerceAtLeast(0.001f)
                                val deltaSourceMs = ((leftDragAccum / curPxPerMs) * mult).toLong()
                                if (abs(deltaSourceMs) >= 20L) {
                                    leftDragAccum -= (deltaSourceMs.toFloat() / mult.coerceAtLeast(0.01f)) * curPxPerMs
                                    latestOnLeftTrim(deltaSourceMs)
                                }
                            },
                            onDragEnd = {
                                val c = latestClip
                                val mult = if (c.isImage) 1f else c.speed
                                val curPxPerMs = pxPerMsProvider().coerceAtLeast(0.001f)
                                val rem = ((leftDragAccum / curPxPerMs) * mult).toLong()
                                leftDragAccum = 0f
                                if (abs(rem) >= 5L) latestOnLeftTrim(rem)
                                latestOnTrimEndSnap(true)
                            },
                            onDragCancel = {
                                leftDragAccum = 0f
                                latestOnTrimEndSnap(true)
                            }
                        )
                    }
            )

            TrimHandleEdge(
                isLeft = false,
                hitWidth = handleHitWidth,
                visualWidth = handleVisualWidth,
                accentColor = primary,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .fillMaxHeight(if (showFadeHandles) 0.56f else 1f)
                    .pointerInput(clip.id) {
                        detectHorizontalDragGestures(
                            onDragStart = { rightDragAccum = 0f },
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                rightDragAccum += dragAmount
                                val c = latestClip
                                val mult = if (c.isImage) 1f else c.speed
                                val curPxPerMs = pxPerMsProvider().coerceAtLeast(0.001f)
                                val deltaSourceMs = ((rightDragAccum / curPxPerMs) * mult).toLong()
                                if (abs(deltaSourceMs) >= 20L) {
                                    rightDragAccum -= (deltaSourceMs.toFloat() / mult.coerceAtLeast(0.01f)) * curPxPerMs
                                    latestOnRightTrim(deltaSourceMs)
                                }
                            },
                            onDragEnd = {
                                val c = latestClip
                                val mult = if (c.isImage) 1f else c.speed
                                val curPxPerMs = pxPerMsProvider().coerceAtLeast(0.001f)
                                val rem = ((rightDragAccum / curPxPerMs) * mult).toLong()
                                rightDragAccum = 0f
                                if (abs(rem) >= 5L) latestOnRightTrim(rem)
                                latestOnTrimEndSnap(false)
                            },
                            onDragCancel = {
                                rightDragAccum = 0f
                                latestOnTrimEndSnap(false)
                            }
                        )
                    }
            )
        }

        TimelineVerticalContextPopup(
            expanded = menuExpanded,
            onDismiss = onDismissMenu
        ) {
            TimelineContextMenuRow("Select multiple", Icons.Rounded.Checklist) {
                onDismissMenu()
                onEnterMultiSelect()
            }
            TimelineContextMenuRow("Split at playhead", Icons.Rounded.ContentCut, enabled = !isTrackLocked) {
                onDismissMenu()
                onSplitAtPlayhead()
            }
            TimelineContextMenuRow("Duplicate", Icons.Rounded.ContentCopy, enabled = !isTrackLocked) {
                onDismissMenu()
                onDuplicate()
            }
            if (clip.linkGroupId != null) {
                TimelineContextMenuRow("Unlink audio", Icons.Rounded.LinkOff, tint = tertiary, enabled = !isTrackLocked) {
                    onDismissMenu()
                    onUnlink()
                }
            }
            if (!clip.isImage && clip.hasAudio) {
                TimelineContextMenuRow(
                    label = if (clip.muted) "Unmute audio" else "Mute audio",
                    icon = if (clip.muted) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff,
                    enabled = !isTrackLocked
                ) {
                    onDismissMenu()
                    onToggleMute()
                }
            }
            val canReset = if (clip.isImage) clip.effectiveDurationMs != 4_000L
            else clip.trimStartMs > 0L || clip.trimEndMs < clip.sourceDurationMs
            if (canReset) {
                TimelineContextMenuRow(
                    label = if (clip.isImage) "Reset 4s" else "Reset trim",
                    icon = Icons.Rounded.Refresh,
                    enabled = !isTrackLocked
                ) {
                    onDismissMenu()
                    onResetTrim()
                }
            }
            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f),
                modifier = Modifier.padding(vertical = 4.dp)
            )
            TimelineContextMenuRow(
                label = "Delete",
                icon = Icons.Rounded.DeleteOutline,
                tint = MaterialTheme.colorScheme.error,
                enabled = !isTrackLocked
            ) {
                onDismissMenu()
                onDelete()
            }
        }
    }
}

@Composable
private fun TimelineAudioClipItem(
    audioClip: EditorAudioTrack,
    playheadMs: Long,
    startDp: Dp,
    widthDp: Dp,
    pxPerMsProvider: () -> Float,
    isPinchingProvider: () -> Boolean,
    isSelected: Boolean,
    isMultiSelect: Boolean,
    selectedCount: Int,
    isFadesSheetOpen: Boolean,
    isTrackLocked: Boolean,
    isTrackMuted: Boolean,
    isDraggingSource: Boolean,
    isSwapTarget: Boolean = false,
    menuExpanded: Boolean,
    onDismissMenu: () -> Unit,
    onSeekToRelativeSec: (Double) -> Unit,
    peaks: List<Float>,
    primary: Color,
    secondary: Color,
    tertiary: Color,
    surfaceHigh: Color,
    onSelect: () -> Unit,
    onEnsureSelectedForMenu: () -> Unit,
    onEnterMultiSelect: () -> Unit = {},
    onUnlink: () -> Unit,
    onSetFades: (Long, Long) -> Unit,
    onCommitFades: () -> Unit,
    onLeftTrim: (deltaMs: Long) -> Unit,
    onRightTrim: (deltaMs: Long) -> Unit,
    onTrimCommit: (isLeft: Boolean) -> Unit,
    onDragUpdate: (totalDrag: Offset) -> Unit,
    onDragDrop: () -> Unit,
    onDragCancel: () -> Unit,
    onDuplicate: () -> Unit,
    onToggleMute: () -> Unit,
    onResetTrim: () -> Unit,
    onDelete: () -> Unit
) {
    val haptics = LocalHapticFeedback.current
    val latestAudio by rememberUpdatedState(audioClip)
    val latestSelected by rememberUpdatedState(isSelected)
    val latestLocked by rememberUpdatedState(isTrackLocked)
    val latestOnSelect by rememberUpdatedState(onSelect)
    val latestOnEnsureMenu by rememberUpdatedState(onEnsureSelectedForMenu)
    val latestOnLeftTrim by rememberUpdatedState(onLeftTrim)
    val latestOnRightTrim by rememberUpdatedState(onRightTrim)
    val latestOnTrimCommit by rememberUpdatedState(onTrimCommit)
    val latestOnDragUpdate by rememberUpdatedState(onDragUpdate)
    val latestOnDragDrop by rememberUpdatedState(onDragDrop)
    val latestOnDragCancel by rememberUpdatedState(onDragCancel)

    var leftDragAccum by remember(audioClip.id) { mutableFloatStateOf(0f) }
    var rightDragAccum by remember(audioClip.id) { mutableFloatStateOf(0f) }

    val showSingleHandles = isSelected && !isMultiSelect && !isTrackLocked
    val handleHitWidth = if (widthDp >= 88.dp) 26.dp else if (widthDp >= 48.dp) 18.dp else 10.dp
    val handleVisualWidth = if (widthDp >= 60.dp) 16.dp else 10.dp
    val cornerRadiusDp = when {
        widthDp >= 36.dp -> 8.dp
        widthDp >= 16.dp -> 4.dp
        else -> 2.dp
    }
    val borderStrokeDp = when {
        isSwapTarget -> 2.5.dp
        !isSelected -> if (widthDp >= 16.dp) 1.dp else 0.5.dp
        widthDp >= 36.dp -> 2.5.dp
        widthDp >= 16.dp -> 1.5.dp
        else -> 1.dp
    }
    val borderColor = when {
        isSwapTarget -> secondary
        isSelected -> tertiary
        else -> tertiary.copy(alpha = 0.45f)
    }
    val effectivelyMuted = audioClip.muted || isTrackMuted
    val showFadeHandles = showSingleHandles && (widthDp >= 100.dp || (isFadesSheetOpen && widthDp >= 44.dp))
    val yieldTrimToFades = showSingleHandles && isFadesSheetOpen && widthDp >= 44.dp

    Box(
        modifier = Modifier
            .offset(x = startDp)
            .width(widthDp)
            .fillMaxHeight()
            .alpha(if (isDraggingSource) 0.4f else 1f)
            .clip(RoundedCornerShape(cornerRadiusDp))
            .background(
                if (effectivelyMuted) surfaceHigh.copy(alpha = 0.55f)
                else tertiary.copy(alpha = 0.16f)
            )
            .border(borderStrokeDp, borderColor, RoundedCornerShape(cornerRadiusDp))
            .testTag("timeline_audio_${audioClip.id}")
    ) {
        if (!effectivelyMuted && peaks.isNotEmpty()) {
            val durMs = audioClip.durationMs.coerceAtLeast(1L).toFloat()
            val startFrac = (audioClip.trimStartMs.toFloat() / durMs).coerceIn(0f, 0.999f)
            val endFrac = (audioClip.trimEndMs.toFloat() / durMs).coerceIn(startFrac + 0.001f, 1f)

            // No horizontal padding so waveform timestamps stay pixel-locked under playhead when selected/unselected
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(vertical = 3.dp)
            ) {
                val w = size.width
                val h = size.height
                val midY = h / 2f
                drawLine(
                    color = tertiary.copy(alpha = 0.25f),
                    start = Offset(0f, midY),
                    end = Offset(w, midY),
                    strokeWidth = 1f
                )
                if (w > 1f && peaks.isNotEmpty()) {
                    val lastIdx = peaks.lastIndex
                    val stepPx = 1.dp.toPx().coerceAtLeast(1f)
                    val sampleCount = (w / stepPx).toInt().coerceAtLeast(2)
                    val spanFrac = endFrac - startFrac
                    val effDur = audioClip.trimmedDurationMs.coerceAtLeast(1L).toFloat()
                    val fadeInFrac = (audioClip.fadeInMs / effDur).coerceIn(0f, 0.5f)
                    val fadeOutFrac = (audioClip.fadeOutMs / effDur).coerceIn(0f, 0.5f)
                    val halfStep = 0.5f / sampleCount.toFloat()

                    val xs = FloatArray(sampleCount + 1)
                    val amps = FloatArray(sampleCount + 1)
                    for (i in 0..sampleCount) {
                        val rel = i.toFloat() / sampleCount.toFloat()
                        val u0 = (startFrac + spanFrac * (rel - halfStep)).coerceIn(startFrac, endFrac)
                        val u1 = (startFrac + spanFrac * (rel + halfStep)).coerceIn(u0, endFrac)
                        val idx0 = (u0 * peaks.size).toInt().coerceIn(0, lastIdx)
                        val idx1 = (u1 * peaks.size).toInt().coerceIn(idx0, lastIdx)
                        var localMax = 0f
                        for (j in idx0..idx1) {
                            val v = peaks[j]
                            if (v > localMax) localMax = v
                        }
                        val fadeEnv = when {
                            fadeInFrac > 0.005f && rel < fadeInFrac -> (rel / fadeInFrac).coerceIn(0f, 1f)
                            fadeOutFrac > 0.005f && rel > (1f - fadeOutFrac) -> ((1f - rel) / fadeOutFrac).coerceIn(0f, 1f)
                            else -> 1f
                        }
                        xs[i] = rel * w
                        amps[i] = localMax.coerceIn(0f, 1f) * fadeEnv * h * 0.47f
                    }

                    val fillPath = Path()
                    val upperPath = Path()
                    val lowerPath = Path()
                    for (i in 0..sampleCount) {
                        val x = xs[i]
                        val yTop = midY - amps[i]
                        val yBot = midY + amps[i]
                        if (i == 0) {
                            fillPath.moveTo(x, yTop)
                            upperPath.moveTo(x, yTop)
                            lowerPath.moveTo(x, yBot)
                        } else {
                            fillPath.lineTo(x, yTop)
                            upperPath.lineTo(x, yTop)
                            lowerPath.lineTo(x, yBot)
                        }
                    }
                    for (i in sampleCount downTo 0) {
                        fillPath.lineTo(xs[i], midY + amps[i])
                    }
                    fillPath.close()

                    drawPath(
                        path = fillPath,
                        color = tertiary.copy(alpha = 0.42f),
                        style = Fill
                    )
                    drawPath(
                        path = upperPath,
                        color = tertiary.copy(alpha = 0.95f),
                        style = Stroke(width = 1.25f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                    drawPath(
                        path = lowerPath,
                        color = tertiary.copy(alpha = 0.95f),
                        style = Stroke(width = 1.25f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                }
            }
        }

        // Full body hit surface inside trim handles (prevents padded Row dead-zones)
        val centerPad = if (showSingleHandles && widthDp >= 34.dp) handleHitWidth else 0.dp
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = centerPad)
                .timelineClipBodyGestures(
                    itemKey = audioClip.id,
                    isPinchingProvider = isPinchingProvider,
                    isSelectedProvider = { latestSelected },
                    isTrackLockedProvider = { latestLocked },
                    onSelect = { latestOnSelect() },
                    onEnsureSelectedForMenu = { latestOnEnsureMenu() },
                    onOpenMenu = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    },
                    onDragStart = {},
                    onDragMove = { delta -> latestOnDragUpdate(delta) },
                    onDragDrop = { latestOnDragDrop() },
                    onDragCancel = { latestOnDragCancel() }
                )
        )

        // Top-aligned compact pill keeps the center mirrored waveform graph unobstructed
        Surface(
            color = Color.Black.copy(alpha = 0.48f),
            shape = RoundedCornerShape(4.dp),
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(
                    start = maxOf(4.dp, if (showSingleHandles) handleVisualWidth + 2.dp else 4.dp),
                    end = maxOf(4.dp, if (showSingleHandles) handleVisualWidth + 2.dp else 4.dp),
                    top = 2.dp
                )
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = if (effectivelyMuted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.Rounded.GraphicEq,
                    contentDescription = null,
                    tint = if (effectivelyMuted) MaterialTheme.colorScheme.error else tertiary,
                    modifier = Modifier.size(10.dp)
                )
                if (audioClip.linkGroupId != null) {
                    Spacer(modifier = Modifier.width(2.dp))
                    Icon(
                        imageVector = Icons.Rounded.Link,
                        contentDescription = "Linked audio",
                        tint = tertiary,
                        modifier = Modifier.size(9.dp)
                    )
                }
                Spacer(modifier = Modifier.width(3.dp))
                Text(
                    text = audioClip.displayName,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.5.sp, fontWeight = FontWeight.Medium),
                    color = Color.White.copy(alpha = 0.92f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // Fade ramp curves + top-corner fade handles on audio clips
        TimelineFadeOverlayAndHandles(
            itemId = audioClip.id,
            widthDp = widthDp,
            durationMs = audioClip.trimmedDurationMs,
            fadeInMs = audioClip.fadeInMs,
            fadeOutMs = audioClip.fadeOutMs,
            accentColor = tertiary,
            showHandles = showFadeHandles,
            enlargeHandles = isFadesSheetOpen,
            pxPerMsProvider = pxPerMsProvider,
            onFadesChange = onSetFades,
            onFadesCommit = onCommitFades
        )

        val audioKfCount = audioClip.keyframes.values.sumOf { it.size }
        if (audioKfCount > 0 && widthDp >= 40.dp) {
            Surface(
                color = Color.Black.copy(alpha = 0.72f),
                shape = RoundedCornerShape(4.dp),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 3.dp, end = if (showSingleHandles) handleVisualWidth + 3.dp else 4.dp)
                    .testTag("timeline_audio_kf_badge_${audioClip.id}")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.5.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(5.dp)
                            .rotate(45f)
                            .background(KeyframeAmberActive, RoundedCornerShape(1.dp))
                    )
                    Text(
                        text = "$audioKfCount",
                        style = KrypticMonoStyle.copy(fontSize = 8.5.sp, fontWeight = FontWeight.Bold),
                        color = KeyframeAmberActive
                    )
                }
            }
        }

        if (showSingleHandles && widthDp >= 36.dp && !yieldTrimToFades) {
            TrimHandleEdge(
                isLeft = true,
                hitWidth = handleHitWidth,
                visualWidth = handleVisualWidth,
                accentColor = tertiary,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxHeight(if (showFadeHandles) 0.56f else 1f)
                    .pointerInput(audioClip.id) {
                        detectHorizontalDragGestures(
                            onDragStart = { leftDragAccum = 0f },
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                leftDragAccum += dragAmount
                                val mult = latestAudio.speed.coerceIn(0.25f, 4f)
                                val curPxPerMs = pxPerMsProvider().coerceAtLeast(0.001f)
                                val deltaMs = ((leftDragAccum / curPxPerMs) * mult).toLong()
                                if (abs(deltaMs) >= 20L) {
                                    leftDragAccum = 0f
                                    latestOnLeftTrim(deltaMs)
                                }
                            },
                            onDragEnd = {
                                val mult = latestAudio.speed.coerceIn(0.25f, 4f)
                                val curPxPerMs = pxPerMsProvider().coerceAtLeast(0.001f)
                                val rem = ((leftDragAccum / curPxPerMs) * mult).toLong()
                                leftDragAccum = 0f
                                if (abs(rem) >= 5L) latestOnLeftTrim(rem)
                                latestOnTrimCommit(true)
                            },
                            onDragCancel = {
                                leftDragAccum = 0f
                                latestOnTrimCommit(true)
                            }
                        )
                    }
            )
            TrimHandleEdge(
                isLeft = false,
                hitWidth = handleHitWidth,
                visualWidth = handleVisualWidth,
                accentColor = tertiary,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .fillMaxHeight(if (showFadeHandles) 0.56f else 1f)
                    .pointerInput(audioClip.id) {
                        detectHorizontalDragGestures(
                            onDragStart = { rightDragAccum = 0f },
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                rightDragAccum += dragAmount
                                val mult = latestAudio.speed.coerceIn(0.25f, 4f)
                                val curPxPerMs = pxPerMsProvider().coerceAtLeast(0.001f)
                                val deltaMs = ((rightDragAccum / curPxPerMs) * mult).toLong()
                                if (abs(deltaMs) >= 20L) {
                                    rightDragAccum = 0f
                                    latestOnRightTrim(deltaMs)
                                }
                            },
                            onDragEnd = {
                                val mult = latestAudio.speed.coerceIn(0.25f, 4f)
                                val curPxPerMs = pxPerMsProvider().coerceAtLeast(0.001f)
                                val rem = ((rightDragAccum / curPxPerMs) * mult).toLong()
                                rightDragAccum = 0f
                                if (abs(rem) >= 5L) latestOnRightTrim(rem)
                                latestOnTrimCommit(false)
                            },
                            onDragCancel = {
                                rightDragAccum = 0f
                                latestOnTrimCommit(false)
                            }
                        )
                    }
            )
        }

        TimelineVerticalContextPopup(
            expanded = menuExpanded,
            onDismiss = onDismissMenu
        ) {
            TimelineContextMenuRow("Select multiple", Icons.Rounded.Checklist) {
                onDismissMenu()
                onEnterMultiSelect()
            }
            TimelineContextMenuRow("Duplicate", Icons.Rounded.ContentCopy, enabled = !isTrackLocked) {
                onDismissMenu()
                onDuplicate()
            }
            if (audioClip.linkGroupId != null) {
                TimelineContextMenuRow("Unlink video", Icons.Rounded.LinkOff, tint = tertiary, enabled = !isTrackLocked) {
                    onDismissMenu()
                    onUnlink()
                }
            }
            TimelineContextMenuRow(
                label = if (audioClip.muted) "Unmute" else "Mute",
                icon = if (audioClip.muted) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff,
                enabled = !isTrackLocked
            ) {
                onDismissMenu()
                onToggleMute()
            }
            if (audioClip.trimStartMs > 0L || audioClip.trimEndMs < audioClip.durationMs) {
                TimelineContextMenuRow("Reset trim", Icons.Rounded.Refresh, enabled = !isTrackLocked) {
                    onDismissMenu()
                    onResetTrim()
                }
            }
            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f),
                modifier = Modifier.padding(vertical = 4.dp)
            )
            TimelineContextMenuRow(
                label = "Delete",
                icon = Icons.Rounded.DeleteOutline,
                tint = MaterialTheme.colorScheme.error,
                enabled = !isTrackLocked
            ) {
                onDismissMenu()
                onDelete()
            }
        }
    }
}

@Composable
private fun TimelineTextClipItem(
    overlay: EditorTextOverlay,
    startDp: Dp,
    widthDp: Dp,
    pxPerMsProvider: () -> Float,
    isPinchingProvider: () -> Boolean,
    isSelected: Boolean,
    isMultiSelect: Boolean,
    selectedCount: Int,
    isTrackLocked: Boolean,
    isDraggingSource: Boolean,
    menuExpanded: Boolean,
    onDismissMenu: () -> Unit,
    primary: Color,
    secondary: Color,
    surfaceHigh: Color,
    onSelect: () -> Unit,
    onEnsureSelectedForMenu: () -> Unit,
    onEnterMultiSelect: () -> Unit = {},
    onLeftTrim: (deltaMs: Long) -> Unit,
    onRightTrim: (deltaMs: Long) -> Unit,
    onTrimCommit: (isLeft: Boolean) -> Unit,
    onDragUpdate: (totalDrag: Offset) -> Unit,
    onDragDrop: () -> Unit,
    onDragCancel: () -> Unit,
    onEditText: () -> Unit,
    onDuplicate: () -> Unit,
    onTogglePill: () -> Unit,
    onDelete: () -> Unit
) {
    val haptics = LocalHapticFeedback.current
    val latestSelected by rememberUpdatedState(isSelected)
    val latestLocked by rememberUpdatedState(isTrackLocked)
    val latestOnSelect by rememberUpdatedState(onSelect)
    val latestOnEnsureMenu by rememberUpdatedState(onEnsureSelectedForMenu)
    val latestOnLeftTrim by rememberUpdatedState(onLeftTrim)
    val latestOnRightTrim by rememberUpdatedState(onRightTrim)
    val latestOnTrimCommit by rememberUpdatedState(onTrimCommit)
    val latestOnDragUpdate by rememberUpdatedState(onDragUpdate)
    val latestOnDragDrop by rememberUpdatedState(onDragDrop)
    val latestOnDragCancel by rememberUpdatedState(onDragCancel)

    var leftDragAccum by remember(overlay.id) { mutableFloatStateOf(0f) }
    var rightDragAccum by remember(overlay.id) { mutableFloatStateOf(0f) }

    val showSingleHandles = isSelected && !isMultiSelect && !isTrackLocked
    val handleHitWidth = if (widthDp >= 78.dp) 22.dp else 14.dp
    val handleVisualWidth = if (widthDp >= 54.dp) 14.dp else 9.dp

    val textCornerDp = when {
        widthDp >= 36.dp -> 7.dp
        widthDp >= 16.dp -> 4.dp
        else -> 2.dp
    }
    val textBorderDp = when {
        !isSelected -> if (widthDp >= 16.dp) 1.dp else 0.5.dp
        widthDp >= 36.dp -> 2.dp
        else -> 1.dp
    }
    val borderColor = if (isSelected) primary else secondary.copy(alpha = 0.4f)

    Box(
        modifier = Modifier
            .offset(x = startDp)
            .width(widthDp)
            .fillMaxHeight()
            .alpha(if (isDraggingSource) 0.4f else 1f)
            .clip(RoundedCornerShape(textCornerDp))
            .background(
                if (isSelected) secondary.copy(alpha = 0.24f) else surfaceHigh
            )
            .border(textBorderDp, borderColor, RoundedCornerShape(textCornerDp))
            .testTag("timeline_text_${overlay.id}")
    ) {
        val centerPad = if (showSingleHandles && widthDp >= 40.dp) handleHitWidth else 0.dp
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = centerPad)
                .timelineClipBodyGestures(
                    itemKey = overlay.id,
                    isPinchingProvider = isPinchingProvider,
                    isSelectedProvider = { latestSelected },
                    isTrackLockedProvider = { latestLocked },
                    onSelect = { latestOnSelect() },
                    onEnsureSelectedForMenu = { latestOnEnsureMenu() },
                    onOpenMenu = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    },
                    onDragStart = {},
                    onDragMove = { delta -> latestOnDragUpdate(delta) },
                    onDragDrop = { latestOnDragDrop() },
                    onDragCancel = { latestOnDragCancel() }
                )
        )
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = maxOf(6.dp, centerPad)),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.Title,
                contentDescription = null,
                tint = if (isSelected) primary else secondary,
                modifier = Modifier.size(12.dp)
            )
            Spacer(modifier = Modifier.width(3.dp))
            Text(
                text = overlay.text,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            val textKfCount = overlay.keyframes.values.sumOf { it.size }
            if (textKfCount > 0 && widthDp >= 48.dp) {
                Row(
                    modifier = Modifier
                        .padding(start = 3.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(Color.Black.copy(alpha = 0.65f))
                        .padding(horizontal = 3.dp, vertical = 1.dp)
                        .testTag("timeline_text_kf_badge_${overlay.id}"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(4.5.dp)
                            .rotate(45f)
                            .background(KeyframeAmberActive, RoundedCornerShape(1.dp))
                    )
                    Text(
                        text = "$textKfCount",
                        style = KrypticMonoStyle.copy(fontSize = 8.sp, fontWeight = FontWeight.Bold),
                        color = KeyframeAmberActive
                    )
                }
            }
        }

        if (showSingleHandles && widthDp >= 38.dp) {
            TrimHandleEdge(
                isLeft = true,
                hitWidth = handleHitWidth,
                visualWidth = handleVisualWidth,
                accentColor = primary,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .pointerInput(overlay.id) {
                        detectHorizontalDragGestures(
                            onDragStart = { leftDragAccum = 0f },
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                leftDragAccum += dragAmount
                                val curPxPerMs = pxPerMsProvider().coerceAtLeast(0.001f)
                                val deltaMs = (leftDragAccum / curPxPerMs).toLong()
                                if (abs(deltaMs) >= 20L) {
                                    leftDragAccum = 0f
                                    latestOnLeftTrim(deltaMs)
                                }
                            },
                            onDragEnd = {
                                val curPxPerMs = pxPerMsProvider().coerceAtLeast(0.001f)
                                val rem = (leftDragAccum / curPxPerMs).toLong()
                                leftDragAccum = 0f
                                if (abs(rem) >= 5L) latestOnLeftTrim(rem)
                                latestOnTrimCommit(true)
                            },
                            onDragCancel = {
                                leftDragAccum = 0f
                                latestOnTrimCommit(true)
                            }
                        )
                    }
            )
            TrimHandleEdge(
                isLeft = false,
                hitWidth = handleHitWidth,
                visualWidth = handleVisualWidth,
                accentColor = primary,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .pointerInput(overlay.id) {
                        detectHorizontalDragGestures(
                            onDragStart = { rightDragAccum = 0f },
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                rightDragAccum += dragAmount
                                val curPxPerMs = pxPerMsProvider().coerceAtLeast(0.001f)
                                val deltaMs = (rightDragAccum / curPxPerMs).toLong()
                                if (abs(deltaMs) >= 20L) {
                                    rightDragAccum = 0f
                                    latestOnRightTrim(deltaMs)
                                }
                            },
                            onDragEnd = {
                                val curPxPerMs = pxPerMsProvider().coerceAtLeast(0.001f)
                                val rem = (rightDragAccum / curPxPerMs).toLong()
                                rightDragAccum = 0f
                                if (abs(rem) >= 5L) latestOnRightTrim(rem)
                                latestOnTrimCommit(false)
                            },
                            onDragCancel = {
                                rightDragAccum = 0f
                                latestOnTrimCommit(false)
                            }
                        )
                    }
            )
        }

        TimelineVerticalContextPopup(
            expanded = menuExpanded,
            onDismiss = onDismissMenu
        ) {
            TimelineContextMenuRow("Select multiple", Icons.Rounded.Checklist) {
                onDismissMenu()
                onEnterMultiSelect()
            }
            TimelineContextMenuRow("Edit text", Icons.Rounded.Edit, enabled = !isTrackLocked) {
                onDismissMenu()
                onEditText()
            }
            TimelineContextMenuRow("Duplicate", Icons.Rounded.ContentCopy, enabled = !isTrackLocked) {
                onDismissMenu()
                onDuplicate()
            }
            TimelineContextMenuRow(
                label = if (overlay.hasBackgroundPill) "Hide pill" else "Show pill",
                icon = Icons.Rounded.Title,
                enabled = !isTrackLocked
            ) {
                onDismissMenu()
                onTogglePill()
            }
            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f),
                modifier = Modifier.padding(vertical = 4.dp)
            )
            TimelineContextMenuRow(
                label = "Delete",
                icon = Icons.Rounded.DeleteOutline,
                tint = MaterialTheme.colorScheme.error,
                enabled = !isTrackLocked
            ) {
                onDismissMenu()
                onDelete()
            }
        }
    }
}

@Composable
private fun TrimHandleEdge(
    isLeft: Boolean,
    hitWidth: Dp,
    visualWidth: Dp,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .width(hitWidth)
            .fillMaxHeight(),
        contentAlignment = if (isLeft) Alignment.CenterStart else Alignment.CenterEnd
    ) {
        Box(
            modifier = Modifier
                .width(visualWidth)
                .fillMaxHeight()
                .background(accentColor),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .width(2.5.dp)
                    .height(18.dp)
                    .clip(RoundedCornerShape(1.5.dp))
                    .background(Color(0xFF1F1400))
            )
        }
    }
}

fun formatShortTime(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return String.format(Locale.US, "%d:%02d", min, sec)
}

private fun formatRulerTime(ms: Long, showTenths: Boolean): String {
    val clamped = ms.coerceAtLeast(0L)
    val totalSec = clamped / 1000L
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return if (showTenths) {
        val tenths = (clamped % 1000L) / 100L
        String.format(Locale.US, "%d:%02d.%d", min, sec, tenths)
    } else {
        String.format(Locale.US, "%d:%02d", min, sec)
    }
}

fun formatTimecode(ms: Long): String {
    val clamped = ms.coerceAtLeast(0L)
    val totalSec = clamped / 1000L
    val min = totalSec / 60L
    val sec = totalSec % 60L
    val tenths = (clamped % 1000L) / 100L
    return String.format(Locale.US, "%02d:%02d.%d", min, sec, tenths)
}

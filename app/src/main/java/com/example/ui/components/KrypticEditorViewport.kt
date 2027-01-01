package com.example.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RenderEffect
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.example.R
import com.example.model.EditorClip
import com.example.model.EditorColorGrade
import com.example.model.EditorFonts
import com.example.model.EditorProject
import com.example.model.EditorTextOverlay
import com.example.model.EditorTransitionType
import com.example.model.PreviewQuality
import com.example.model.SafeZonePreset
import com.example.model.TextAnimationStyle
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material3.Icon
import com.example.ui.theme.KrypticMonoStyle
import com.example.util.SubtitleHighlightUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private sealed interface StageHitTarget {
    data class TextTarget(val overlay: EditorTextOverlay) : StageHitTarget
    data class ClipTarget(val clip: EditorClip) : StageHitTarget
}

@Composable
fun KrypticEditorViewport(
    project: EditorProject,
    playheadMs: Long,
    activeClip: EditorClip?,
    activeTextId: String?,
    isLoadingMedia: Boolean,
    snapEnabled: Boolean,
    trackPlayers: Map<String, ExoPlayer>,
    onClearAllSelection: () -> Unit,
    onSelectClip: (String) -> Unit,
    onUpdateClipTransform: (recordUndo: Boolean, transform: (EditorClip) -> EditorClip) -> Unit,
    onSelectText: (String?) -> Unit,
    onUpdateText: (String, Boolean, (EditorTextOverlay) -> EditorTextOverlay) -> Unit,
    onCommitContinuousEdit: () -> Unit,
    previewQuality: PreviewQuality = PreviewQuality.FULL,
    safeZonePreset: SafeZonePreset = SafeZonePreset.OFF,
    isScrubbing: Boolean = false,
    isViewportSuspended: Boolean = false,
    filmstrips: Map<String, List<Bitmap>> = emptyMap(),
    onCyclePreviewQuality: () -> Unit = {},
    onCycleSafeZonePreset: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val activeVisuals = remember(project, playheadMs) {
        if (playheadMs >= project.totalDurationMs && project.totalDurationMs > 0L) {
            project.activeVisualClipsAt((playheadMs - 1L).coerceAtLeast(0L))
        } else {
            project.activeVisualClipsAt(playheadMs)
        }
    }
    val ratioSourceClip = activeVisuals.lastOrNull() ?: activeClip ?: project.clips.firstOrNull()
    val previewRatio = project.aspectRatio.ratio ?: run {
        val c = ratioSourceClip
        if (c != null && c.height > 0) {
            val rot = c.rotationDeg % 180 != 0
            val w = if (rot) c.height else c.width
            val h = if (rot) c.width else c.height
            (w.toFloat() / h.coerceAtLeast(1).toFloat()).coerceIn(0.45f, 2.2f)
        } else 9f / 16f
    }

    BoxWithConstraints(
        modifier = modifier
            .background(MaterialTheme.colorScheme.surface)
            .pointerInput(Unit) {
                detectTapGestures { onClearAllSelection() }
            }
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag("editor_viewport_root"),
        contentAlignment = Alignment.Center
    ) {
        val availW = maxWidth
        val availH = maxHeight
        val fitW = minOf(availW, availH * previewRatio).coerceAtLeast(48.dp)
        val fitH = (fitW / previewRatio).coerceAtMost(availH).coerceAtLeast(48.dp)

        var stageSize by remember { mutableStateOf(IntSize.Zero) }
        val textOverlaySizes = remember { mutableStateMapOf<String, IntSize>() }
        var isTransformingLayer by remember { mutableStateOf(false) }
        var isTransformingText by remember { mutableStateOf(false) }
        var showSnapCenterXGuide by remember { mutableStateOf(false) }
        var showSnapCenterYGuide by remember { mutableStateOf(false) }
        var showAngleSnapGuide by remember { mutableStateOf(false) }

        val density = LocalDensity.current
        val primaryColor = MaterialTheme.colorScheme.primary
        val activeByTrackId = remember(activeVisuals) { activeVisuals.associateBy { it.trackId } }
        val textTrackOrder = remember(project.textTracks) {
            project.textTracks.associate { it.id to it.orderIndex }
        }
        val visibleTexts = remember(project.textOverlays, project.tracks, playheadMs, project.totalDurationMs, textTrackOrder) {
            val atTimelineEnd = project.totalDurationMs > 0L && playheadMs >= project.totalDurationMs
            project.textOverlays
                .filter {
                    val inRange = if (atTimelineEnd) {
                        playheadMs in it.startMs..it.endMs
                    } else {
                        playheadMs >= it.startMs && playheadMs < it.endMs
                    }
                    project.isTrackVisible(it.trackId) && inRange && it.text.isNotBlank()
                }
                .sortedBy { textTrackOrder[it.trackId] ?: 0 }
        }
        LaunchedEffect(project.textOverlays) {
            val validIds = project.textOverlays.map { it.id }.toSet()
            textOverlaySizes.keys.toList().forEach { id ->
                if (id !in validIds) textOverlaySizes.remove(id)
            }
        }
        val activeClipVisibleNow = remember(activeVisuals, activeClip?.id) {
            activeClip != null && activeVisuals.any { it.id == activeClip.id }
        }
        val activeTextVisibleNow = remember(visibleTexts, activeTextId) {
            activeTextId != null && visibleTexts.any { it.id == activeTextId }
        }

        val latestProject by rememberUpdatedState(project)
        val latestPlayheadMs by rememberUpdatedState(playheadMs)
        val latestActiveVisuals by rememberUpdatedState(activeVisuals)
        val latestVisibleTexts by rememberUpdatedState(visibleTexts)
        val latestActiveClip by rememberUpdatedState(activeClip)
        val latestActiveTextId by rememberUpdatedState(activeTextId)
        val latestActiveClipVisible by rememberUpdatedState(activeClipVisibleNow)
        val latestActiveTextVisible by rememberUpdatedState(activeTextVisibleNow)
        val latestSnapEnabled by rememberUpdatedState(snapEnabled)
        val latestStageSize by rememberUpdatedState(stageSize)
        val latestOnSelectClip by rememberUpdatedState(onSelectClip)
        val latestOnSelectText by rememberUpdatedState(onSelectText)
        val latestOnUpdateTransform by rememberUpdatedState(onUpdateClipTransform)
        val latestOnUpdateText by rememberUpdatedState(onUpdateText)
        val latestOnClearAll by rememberUpdatedState(onClearAllSelection)
        val latestOnCommit by rememberUpdatedState(onCommitContinuousEdit)

        val dashStrokeWidthPx = with(density) { 1.25.dp.toPx() }
        val dashOnPx = with(density) { 5.dp.toPx() }
        val dashOffPx = with(density) { 3.5.dp.toPx() }
        val stageShape = remember { RoundedCornerShape(8.dp) }
        val minHitPadPx = with(density) { 14.dp.toPx() }

        Box(
            modifier = Modifier
                .size(fitW, fitH)
                .clip(stageShape)
                .background(Color.Black)
                .onSizeChanged { stageSize = it }
                .testTag("editor_viewport_stage")
        ) {
            // Render visible VIDEO tracks bottom-to-top so overlay tracks composite cleanly
            var topDipOverlayColor: Color? = null
            var topDipOverlayAlpha = 0f

            project.videoTracks.forEach { track ->
                key(track.id) {
                    val clip = activeByTrackId[track.id]
                    val ep = trackPlayers[track.id]
                    val isSelectedClip = clip != null && clip.id == activeClip?.id

                    val localEffMs = if (clip != null) {
                        (playheadMs - clip.timelineStartMs).coerceIn(0L, clip.effectiveDurationMs)
                    } else 0L
                    val localSec = localEffMs / 1000.0
                    val grade = clip?.effectiveColorGradeAt(localSec) ?: EditorColorGrade()
                    val rotZ = (clip?.rotationDeg ?: 0).toFloat()
                    val freeRotZ = clip?.effectiveFreeRotationAt(localSec) ?: 0f
                    val isQuarterTurn = (clip?.rotationDeg ?: 0) % 180 != 0
                    val sX = if (clip?.flipH == true) -1f else 1f
                    val sY = if (clip?.flipV == true) -1f else 1f
                    val userScale = clip?.effectiveScaleAt(localSec)?.coerceIn(0.20f, 4.0f) ?: 1f
                    val coverBounds = clip?.computeCoverAndPanBounds(
                        stageW = stageSize.width.toFloat(),
                        stageH = stageSize.height.toFloat(),
                        userScale = userScale
                    )
                    val coverFactor = coverBounds?.coverFactor ?: 1f
                    val rawOx = clip?.effectivePositionXAt(localSec) ?: 0f
                    val rawOy = clip?.effectivePositionYAt(localSec) ?: 0f
                    val clampedOx = if (clip?.fillAspectFrame == true && coverBounds != null) {
                        rawOx.coerceIn(-coverBounds.maxOffsetX, coverBounds.maxOffsetX)
                    } else rawOx
                    val clampedOy = if (clip?.fillAspectFrame == true && coverBounds != null) {
                        rawOy.coerceIn(-coverBounds.maxOffsetY, coverBounds.maxOffsetY)
                    } else rawOy
                    val tx = clampedOx * stageSize.width.toFloat()
                    val ty = clampedOy * stageSize.height.toFloat()

                    val fadeMult = clip?.let { computeFadeMultiplier(it, localEffMs) } ?: 1f

                    // Live transition-in interpolation for clip start
                    val transType = clip?.transitionInType ?: EditorTransitionType.NONE
                    val transDurMs = (clip?.transitionInDurationMs ?: 500L).coerceIn(200L, 1_500L)
                    val transProgress = if (clip != null && transType != EditorTransitionType.NONE && localEffMs < transDurMs) {
                        (localEffMs.toFloat() / transDurMs.toFloat()).coerceIn(0f, 1f)
                    } else 1f

                    val transAlpha = when (transType) {
                        EditorTransitionType.CROSSFADE -> transProgress
                        EditorTransitionType.ZOOM -> 0.2f + 0.8f * transProgress
                        else -> 1f
                    }
                    val transSlideX = when (transType) {
                        EditorTransitionType.SLIDE_LEFT -> stageSize.width.toFloat() * (1f - transProgress)
                        EditorTransitionType.SLIDE_RIGHT -> -stageSize.width.toFloat() * (1f - transProgress)
                        else -> 0f
                    }
                    val transScale = if (transType == EditorTransitionType.ZOOM) {
                        1f + 0.35f * (1f - transProgress)
                    } else 1f

                    if (clip != null && track.visible && transProgress < 1f) {
                        when (transType) {
                            EditorTransitionType.DIP_BLACK -> {
                                topDipOverlayColor = Color.Black
                                topDipOverlayAlpha = maxOf(topDipOverlayAlpha, 1f - transProgress)
                            }
                            EditorTransitionType.DIP_WHITE -> {
                                topDipOverlayColor = Color.White
                                topDipOverlayAlpha = maxOf(topDipOverlayAlpha, 1f - transProgress)
                            }
                            else -> Unit
                        }
                    }

                    val alphaVal = if (clip != null && track.visible) {
                        (clip.effectiveOpacityAt(localSec).coerceIn(0.0f, 1f) * fadeMult * transAlpha).coerceIn(0f, 1f)
                    } else 0f

                    // Remember outgoing adjacent clip WITHOUT transProgress so project.clips is not re-filtered every frame.
                    val outgoingClip = remember(project.clips, clip?.id, track.id, transType) {
                        if (clip != null && track.visible && transType != EditorTransitionType.NONE) {
                            project.clips
                                .filter { it.trackId == track.id && it.id != clip.id && it.timelineEndMs <= clip.timelineStartMs + 120L }
                                .maxByOrNull { it.timelineEndMs }
                                ?.takeIf { clip.timelineStartMs - it.timelineEndMs <= 120L }
                        } else null
                    }
                    if (outgoingClip != null && transProgress < 0.999f) {
                        val cachedOut = remember(outgoingClip.id, outgoingClip.effectivePlaybackPath, outgoingClip.trimEndMs) {
                            getCachedTransitionTailFrame(outgoingClip)
                        }
                        val outBmp by produceState<Bitmap?>(
                            initialValue = cachedOut,
                            outgoingClip.id,
                            outgoingClip.effectivePlaybackPath,
                            outgoingClip.trimEndMs
                        ) {
                            if (value == null) {
                                value = withContext(Dispatchers.IO) {
                                    preloadTransitionTailFrame(outgoingClip, maxSide = previewQuality.maxTailSidePx)
                                }
                            }
                        }
                        outBmp?.let { bmp ->
                            val outSlideX = when (transType) {
                                EditorTransitionType.SLIDE_LEFT -> -stageSize.width.toFloat() * transProgress
                                EditorTransitionType.SLIDE_RIGHT -> stageSize.width.toFloat() * transProgress
                                else -> 0f
                            }
                            val outAlpha = when (transType) {
                                EditorTransitionType.DIP_BLACK, EditorTransitionType.DIP_WHITE -> 0f
                                else -> outgoingClip.opacity.coerceIn(0.15f, 1f)
                            }
                            val outRotZ = outgoingClip.rotationDeg.toFloat()
                            val outIsQuarter = outgoingClip.rotationDeg % 180 != 0
                            val outRotScale = remember(stageSize, outgoingClip.width, outgoingClip.height, outIsQuarter) {
                                if (!outIsQuarter || stageSize.width <= 0 || stageSize.height <= 0) 1f else {
                                    val sw = stageSize.width.toFloat()
                                    val sh = stageSize.height.toFloat()
                                    val srcRatio = outgoingClip.width.coerceAtLeast(1).toFloat() / outgoingClip.height.coerceAtLeast(1).toFloat()
                                    val rotRatio = outgoingClip.height.coerceAtLeast(1).toFloat() / outgoingClip.width.coerceAtLeast(1).toFloat()
                                    val rawFitW = if (sw / sh > srcRatio) sh * srcRatio else sw
                                    val targetW = if (sw / sh > rotRatio) sh * rotRatio else sw
                                    val targetH = targetW / rotRatio.coerceAtLeast(0.01f)
                                    if (rawFitW > 0f) (targetH / rawFitW).coerceIn(0.25f, 4f) else 1f
                                }
                            }
                            val outFreeRot = outgoingClip.freeRotationDeg
                            val outScale = outgoingClip.scale.coerceIn(0.20f, 4.0f)
                            val outCoverBounds = outgoingClip.computeCoverAndPanBounds(
                                stageW = stageSize.width.toFloat(),
                                stageH = stageSize.height.toFloat(),
                                userScale = outScale
                            )
                            val outCoverFactor = outCoverBounds.coverFactor
                            val outRawOx = outgoingClip.offsetXFraction
                            val outRawOy = outgoingClip.offsetYFraction
                            val outClampedOx = if (outgoingClip.fillAspectFrame) {
                                outRawOx.coerceIn(-outCoverBounds.maxOffsetX, outCoverBounds.maxOffsetX)
                            } else outRawOx
                            val outClampedOy = if (outgoingClip.fillAspectFrame) {
                                outRawOy.coerceIn(-outCoverBounds.maxOffsetY, outCoverBounds.maxOffsetY)
                            } else outRawOy
                            val outTx = outClampedOx * stageSize.width.toFloat()
                            val outTy = outClampedOy * stageSize.height.toFloat()
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer {
                                        translationX = outTx + outSlideX
                                        translationY = outTy
                                        scaleX = outScale * outCoverFactor * (if (outgoingClip.flipH) -1f else 1f)
                                        scaleY = outScale * outCoverFactor * (if (outgoingClip.flipV) -1f else 1f)
                                        rotationZ = outFreeRot
                                        alpha = outAlpha
                                    }
                            ) {
                                Image(
                                    bitmap = bmp.asImageBitmap(),
                                    contentDescription = null,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .graphicsLayer {
                                            rotationZ = outRotZ
                                            scaleX = outRotScale
                                            scaleY = outRotScale
                                        }
                                )
                            }
                        }
                    }

                    val rotScale = remember(stageSize, clip?.width, clip?.height, isQuarterTurn) {
                        if (!isQuarterTurn || clip == null || stageSize.width <= 0 || stageSize.height <= 0) {
                            1f
                        } else {
                            val sw = stageSize.width.toFloat()
                            val sh = stageSize.height.toFloat()
                            val srcRatio = clip.width.coerceAtLeast(1).toFloat() / clip.height.coerceAtLeast(1).toFloat()
                            val rotRatio = clip.height.coerceAtLeast(1).toFloat() / clip.width.coerceAtLeast(1).toFloat()
                            val rawFitW = if (sw / sh > srcRatio) sh * srcRatio else sw
                            val targetW = if (sw / sh > rotRatio) sh * rotRatio else sw
                            val targetH = targetW / rotRatio.coerceAtLeast(0.01f)
                            if (rawFitW > 0f) (targetH / rawFitW).coerceIn(0.25f, 4f) else 1f
                        }
                    }

                    val layerTransformMod = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            translationX = tx + transSlideX
                            translationY = ty
                            scaleX = userScale * coverFactor * transScale * sX
                            scaleY = userScale * coverFactor * transScale * sY
                            rotationZ = freeRotZ
                            if (transType == EditorTransitionType.WIPE_LEFT && transProgress < 0.999f) {
                                this.clip = true
                                this.shape = WipeRevealShape(transProgress)
                            } else {
                                this.clip = false
                            }
                        }

                    if (ep != null) {
                        var lastGradeCache by remember { mutableStateOf<EditorColorGrade?>(null) }
                        var cachedLayerPaint by remember { mutableStateOf<Paint?>(null) }
                        // Keep PlayerView VISIBLE even when alphaVal == 0f at the start of a crossfade/fade-in
                        // so Android never detaches/stalls the TextureView hardware surface right on the cut seam.
                        val showVideoView = clip != null && !clip.isImage && track.visible
                        val videoAlpha = if (showVideoView) alphaVal else 0f
                        val scrubThumbBmp = if (isScrubbing && showVideoView && clip != null) {
                            val frames = filmstrips[clip.id].orEmpty()
                            if (frames.isNotEmpty()) {
                                val frac = (localEffMs.toFloat() / clip.effectiveDurationMs.coerceAtLeast(1L).toFloat())
                                    .coerceIn(0f, 1f)
                                val idx = (frac * (frames.size - 1)).roundToInt().coerceIn(0, frames.lastIndex)
                                frames[idx].takeIf { !it.isRecycled }
                            } else null
                        } else null

                        Box(
                            modifier = layerTransformMod.graphicsLayer {
                                alpha = videoAlpha
                            }
                        ) {
                            if (scrubThumbBmp != null) {
                                Image(
                                    bitmap = scrubThumbBmp.asImageBitmap(),
                                    contentDescription = null,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .graphicsLayer {
                                            rotationZ = rotZ
                                            scaleX = rotScale
                                            scaleY = rotScale
                                        }
                                )
                            }
                            AndroidView(
                                factory = { ctx ->
                                    (LayoutInflater.from(ctx).inflate(R.layout.editor_player_view, null, false) as PlayerView).apply {
                                        this.player = if (isViewportSuspended) null else ep
                                    }
                                },
                                update = { pv ->
                                    if (isViewportSuspended) {
                                        if (pv.player != null) pv.player = null
                                    } else {
                                        if (pv.player !== ep) {
                                            pv.player = ep
                                            if (!ep.isPlaying) {
                                                ep.seekTo(ep.currentPosition)
                                            }
                                        }
                                    }
                                    val desiredVis = if (showVideoView) View.VISIBLE else View.INVISIBLE
                                    if (pv.visibility != desiredVis) {
                                        pv.visibility = desiredVis
                                    }
                                    if (showVideoView && lastGradeCache != grade) {
                                        lastGradeCache = grade
                                        val cm = if (grade.isNeutral) null else buildAndroidColorMatrix(grade)
                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                            pv.setRenderEffect(
                                                cm?.let { RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(it)) }
                                            )
                                        } else {
                                            val targetView = findTextureView(pv) ?: pv
                                            val nextPaint = cm?.let { Paint().apply { colorFilter = ColorMatrixColorFilter(it) } }
                                            cachedLayerPaint = nextPaint
                                            targetView.setLayerType(
                                                if (nextPaint != null) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_NONE,
                                                nextPaint
                                            )
                                        }
                                    } else if (showVideoView && Build.VERSION.SDK_INT < Build.VERSION_CODES.S && cachedLayerPaint != null) {
                                        val targetView = findTextureView(pv) ?: pv
                                        if (targetView.layerType != View.LAYER_TYPE_HARDWARE) {
                                            targetView.setLayerType(View.LAYER_TYPE_HARDWARE, cachedLayerPaint)
                                        }
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer {
                                        rotationZ = rotZ
                                        scaleX = rotScale
                                        scaleY = rotScale
                                    }
                            )
                        }
                    }

                    if (clip != null && clip.isImage && track.visible && alphaVal > 0.005f) {
                        val decodeSide = if (activeVisuals.size >= 3) {
                            minOf(previewQuality.maxImageSidePx, 960)
                        } else {
                            previewQuality.maxImageSidePx
                        }
                        val imageBitmap by produceState<Bitmap?>(initialValue = null, clip.effectivePlaybackPath, decodeSide) {
                            value = withContext(Dispatchers.IO) {
                                decodeScaledBitmap(clip.effectivePlaybackPath, maxSide = decodeSide)
                            }
                        }
                        val bmp = imageBitmap
                        if (bmp != null) {
                            val composeColorFilter = remember(grade) {
                                if (grade.isNeutral) null
                                else ColorFilter.colorMatrix(
                                    androidx.compose.ui.graphics.ColorMatrix(buildAndroidColorMatrix(grade).array)
                                )
                            }
                            Box(
                                modifier = layerTransformMod.graphicsLayer {
                                    alpha = alphaVal
                                }
                            ) {
                                Image(
                                    bitmap = bmp.asImageBitmap(),
                                    contentDescription = clip.displayName,
                                    contentScale = ContentScale.Fit,
                                    colorFilter = composeColorFilter,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .graphicsLayer {
                                            rotationZ = rotZ
                                            scaleX = rotScale
                                            scaleY = rotScale
                                        }
                                )
                            }
                        }
                    }

                    // Show selection outline hugging the actual fitted/covered media rect
                    if (isSelectedClip && track.visible) {
                        val effectiveSrcW = if (isQuarterTurn) clip!!.height else clip!!.width
                        val effectiveSrcH = if (isQuarterTurn) clip.width else clip.height
                        val boxScale = (userScale * coverFactor).coerceAtLeast(0.20f)
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    translationX = tx
                                    translationY = ty
                                    scaleX = boxScale
                                    scaleY = boxScale
                                    rotationZ = freeRotZ
                                }
                                .drawWithContent {
                                    drawContent()
                                    val sw = size.width
                                    val sh = size.height
                                    if (sw > 1f && sh > 1f) {
                                        val rect = computeFittedMediaRect(sw, sh, effectiveSrcW, effectiveSrcH)
                                        val invScale = 1f / boxScale.coerceAtLeast(0.25f)
                                        drawRoundRect(
                                            color = primaryColor.copy(alpha = if (isTransformingLayer) 1f else 0.85f),
                                            topLeft = Offset(rect.left, rect.top),
                                            size = Size(rect.width, rect.height),
                                            cornerRadius = CornerRadius(10f * invScale, 10f * invScale),
                                            style = Stroke(
                                                width = dashStrokeWidthPx * invScale,
                                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(dashOnPx * invScale, dashOffPx * invScale), 0f)
                                            )
                                        )
                                    }
                                }
                        )
                    }
                }
            }

            // Apply top active clip's vignette over visual layers
            val topClip = activeVisuals.lastOrNull()
            if (topClip != null && topClip.colorGrade.vignette > 0.02f) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawRect(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                Color.Transparent,
                                Color.Black.copy(alpha = (topClip.colorGrade.vignette * 0.72f).coerceIn(0f, 0.85f))
                            ),
                            radius = size.maxDimension * 0.72f
                        )
                    )
                }
            }

            // Dip to Black / White transition overlay
            if (topDipOverlayColor != null && topDipOverlayAlpha > 0.005f) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(topDipOverlayColor!!.copy(alpha = topDipOverlayAlpha.coerceIn(0f, 1f)))
                )
            }

            // Alignment guides while transforming active clip or text layer
            if (isTransformingText || isTransformingLayer) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val cx = size.width / 2f
                    val cy = size.height / 2f
                    if (showSnapCenterXGuide) {
                        drawLine(
                            color = primaryColor.copy(alpha = 0.9f),
                            start = Offset(cx, 0f),
                            end = Offset(cx, size.height),
                            strokeWidth = 2.5f
                        )
                    }
                    if (showSnapCenterYGuide) {
                        drawLine(
                            color = primaryColor.copy(alpha = 0.9f),
                            start = Offset(0f, cy),
                            end = Offset(size.width, cy),
                            strokeWidth = 2.5f
                        )
                    }
                    if (showAngleSnapGuide) {
                        drawCircle(
                            color = primaryColor.copy(alpha = 0.65f),
                            radius = 12f,
                            center = Offset(cx, cy),
                            style = Stroke(width = 2f)
                        )
                    }
                }
            }

            // Purely visual text overlays (no pointerInput inside transformed Surface!)
            if (stageSize.width > 0 && stageSize.height > 0) {
                val stageW = stageSize.width.toFloat()
                val stageH = stageSize.height.toFloat()
                val previewScale = minOf(stageW, stageH) / 360f
                val defaultMaxTextWidthDp = with(density) { (stageW * 0.84f).toDp() }
                val subtitleMaxTextWidthDp = with(density) { (stageW * 0.68f).toDp() }
                val safeInsetFractions = when (safeZonePreset) {
                    SafeZonePreset.REELS -> floatArrayOf(0.11f, 0.24f, 0.16f, 0.05f)
                    SafeZonePreset.TIKTOK -> floatArrayOf(0.10f, 0.26f, 0.17f, 0.05f)
                    SafeZonePreset.SHORTS -> floatArrayOf(0.10f, 0.22f, 0.16f, 0.05f)
                    SafeZonePreset.UNIVERSAL -> floatArrayOf(0.12f, 0.26f, 0.18f, 0.05f)
                    SafeZonePreset.OFF -> null
                }

                visibleTexts.forEach { ov ->
                    key(ov.id) {
                        val isSelected = ov.id == activeTextId
                        val fontFamily = remember(ov.fontKey) { EditorFonts.composeFontFamily(ov.fontKey) }

                        val textPx = (ov.fontSizeSp * previewScale * 0.92f).coerceIn(11f, stageH * 0.14f)
                        val textSp = with(density) { textPx.toSp() }
                        val padHDp = with(density) { (textPx * ov.pillPaddingHFactor.coerceIn(0.1f, 1.6f)).toDp() }
                        val padVDp = with(density) { (textPx * ov.pillPaddingVFactor.coerceIn(0.05f, 1.0f)).toDp() }
                        val pillRadiusDp = with(density) { (textPx * ov.pillCornerRadiusFactor.coerceIn(0f, 1f)).toDp() }
                        val pillRadiusPx = with(density) { pillRadiusDp.toPx() }
                        val pillBgColor = if (ov.hasBackgroundPill) {
                            Color(ov.pillColorHex).copy(alpha = ov.pillOpacity.coerceIn(0f, 1f))
                        } else Color.Transparent

                        val textLocalSec = ((playheadMs - ov.startMs).coerceIn(0L, ov.durationMs)) / 1000.0
                        val rawEvalX = ov.effectivePositionXAt(textLocalSec)
                        val rawEvalY = ov.effectivePositionYAt(textLocalSec)
                        val evalX = if (ov.isSubtitle && safeInsetFractions != null) {
                            val minX = safeInsetFractions[3] + 0.14f
                            val maxX = 1f - safeInsetFractions[2] - 0.18f
                            rawEvalX.coerceIn(minX.coerceAtMost(maxX), maxX.coerceAtLeast(minX))
                        } else rawEvalX
                        val evalY = if (ov.isSubtitle && safeInsetFractions != null) {
                            val minY = safeInsetFractions[0] + 0.05f
                            val maxY = 1f - safeInsetFractions[1] - 0.06f
                            rawEvalY.coerceIn(minY.coerceAtMost(maxY), maxY.coerceAtLeast(minY))
                        } else rawEvalY

                        val animScale = when (ov.animationStyle) {
                            TextAnimationStyle.POP -> {
                                val t = (textLocalSec / 0.18).coerceIn(0.0, 1.0).toFloat()
                                if (t < 0.7f) 0.78f + (t / 0.7f) * 0.28f else 1.06f - ((t - 0.7f) / 0.3f) * 0.06f
                            }
                            TextAnimationStyle.ZOOM_OUT -> {
                                val t = (textLocalSec / 0.22).coerceIn(0.0, 1.0).toFloat()
                                val easeOut = 1f - (1f - t) * (1f - t)
                                1.28f - 0.28f * easeOut
                            }
                            else -> 1f
                        }
                        val animSlideYPx = when (ov.animationStyle) {
                            TextAnimationStyle.SLIDE_UP -> {
                                val t = (textLocalSec / 0.20).coerceIn(0.0, 1.0).toFloat()
                                val easeOut = 1f - (1f - t) * (1f - t)
                                with(density) { 18.dp.toPx() } * (1f - easeOut)
                            }
                            TextAnimationStyle.SLIDE_DOWN -> {
                                val t = (textLocalSec / 0.20).coerceIn(0.0, 1.0).toFloat()
                                val easeOut = 1f - (1f - t) * (1f - t)
                                -with(density) { 18.dp.toPx() } * (1f - easeOut)
                            }
                            else -> 0f
                        }
                        val animAlpha = when (ov.animationStyle) {
                            TextAnimationStyle.FADE,
                            TextAnimationStyle.SLIDE_UP,
                            TextAnimationStyle.SLIDE_DOWN -> (textLocalSec / 0.20).coerceIn(0.0, 1.0).toFloat()
                            TextAnimationStyle.POP -> (textLocalSec / 0.10).coerceIn(0.0, 1.0).toFloat()
                            TextAnimationStyle.ZOOM_OUT -> (textLocalSec / 0.14).coerceIn(0.0, 1.0).toFloat()
                            TextAnimationStyle.NONE -> 1f
                        }

                        val evalScale = ov.effectiveScaleAt(textLocalSec) * animScale
                        val evalRot = ov.effectiveRotationAt(textLocalSec)
                        val evalOpacity = (ov.effectiveOpacityAt(textLocalSec) * animAlpha).coerceIn(0f, 1f)

                        val centerXPx = stageW * evalX
                        val centerYPx = stageH * evalY
                        val annotatedText = remember(ov.text, ov.highlightedWordIndices, ov.highlightColorHex) {
                            if (ov.highlightedWordIndices.isEmpty()) null else {
                                val hlColor = Color(ov.highlightColorHex)
                                val spans = SubtitleHighlightUtil.extractWordSpans(ov.text)
                                buildAnnotatedString {
                                    append(ov.text)
                                    spans.forEach { ws ->
                                        if (ws.index in ov.highlightedWordIndices) {
                                            addStyle(SpanStyle(color = hlColor), ws.start, ws.end)
                                        }
                                    }
                                }
                            }
                        }

                        Surface(
                            color = pillBgColor,
                            shape = RoundedCornerShape(pillRadiusDp),
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                // Single-pass layout centering avoids the 1-frame IntSize.Zero jump on fast cuts
                                .layout { measurable, constraints ->
                                    val placeable = measurable.measure(constraints)
                                    val leftX = (centerXPx - placeable.width / 2f).roundToInt()
                                    val topY = (centerYPx - placeable.height / 2f).roundToInt()
                                    layout(placeable.width, placeable.height) {
                                        placeable.place(leftX, topY)
                                    }
                                }
                                .widthIn(max = if (ov.isSubtitle) subtitleMaxTextWidthDp else defaultMaxTextWidthDp)
                                .onSizeChanged { textOverlaySizes[ov.id] = it }
                                .graphicsLayer {
                                    translationY = animSlideYPx
                                    scaleX = evalScale
                                    scaleY = evalScale
                                    rotationZ = evalRot
                                    alpha = evalOpacity
                                }
                                .then(
                                    if (isSelected) {
                                        val invScale = 1f / evalScale.coerceIn(0.4f, 3.0f)
                                        Modifier.drawWithContent {
                                            drawContent()
                                            drawRoundRect(
                                                color = primaryColor,
                                                cornerRadius = CornerRadius(pillRadiusPx, pillRadiusPx),
                                                style = Stroke(
                                                    width = dashStrokeWidthPx * invScale,
                                                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(dashOnPx * invScale, dashOffPx * invScale), 0f)
                                                )
                                            )
                                        }
                                    } else Modifier
                                )
                        ) {
                            if (annotatedText != null) {
                                Text(
                                    text = annotatedText,
                                    fontFamily = fontFamily,
                                    color = Color(ov.colorHex),
                                    fontSize = textSp,
                                    fontWeight = FontWeight.Bold,
                                    textAlign = TextAlign.Center,
                                    lineHeight = textSp * 1.15f,
                                    modifier = Modifier.padding(horizontal = padHDp, vertical = padVDp)
                                )
                            } else {
                                Text(
                                    text = ov.text,
                                    fontFamily = fontFamily,
                                    color = Color(ov.colorHex),
                                    fontSize = textSp,
                                    fontWeight = FontWeight.Bold,
                                    textAlign = TextAlign.Center,
                                    lineHeight = textSp * 1.15f,
                                    modifier = Modifier.padding(horizontal = padHDp, vertical = padVDp)
                                )
                            }
                        }
                    }
                }
            }

            // Single unified UNTRANSFORMED stage-space gesture overlay for selecting, dragging, scaling & rotating
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        val touchSlop = viewConfiguration.touchSlop
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val sw = latestStageSize.width.toFloat().coerceAtLeast(1f)
                            val sh = latestStageSize.height.toFloat().coerceAtLeast(1f)

                            // Hit-test visible text overlays top-to-bottom first, then video/photo clips top-to-bottom
                            val initialHit = hitTestStage(
                                point = down.position,
                                stageW = sw,
                                stageH = sh,
                                playheadMs = latestPlayheadMs,
                                visibleTexts = latestVisibleTexts,
                                textSizes = textOverlaySizes,
                                activeVisuals = latestActiveVisuals,
                                project = latestProject,
                                minPadPx = minHitPadPx
                            )

                            var target: StageHitTarget? = initialHit
                            var activeManipTarget: StageHitTarget? = initialHit

                            // Track working transform values in pure stage space
                            var workScale = 1f
                            var workX = 0f
                            var workY = 0f
                            var workRot = 0f

                            fun loadWorkingState(t: StageHitTarget) {
                                when (t) {
                                    is StageHitTarget.TextTarget -> {
                                        val latest = latestProject.textOverlays.firstOrNull { it.id == t.overlay.id } ?: t.overlay
                                        val textLocalSec = ((latestPlayheadMs - latest.startMs)
                                            .coerceIn(0L, latest.durationMs)) / 1000.0
                                        workScale = latest.effectiveScaleAt(textLocalSec)
                                        workX = latest.effectivePositionXAt(textLocalSec)
                                        workY = latest.effectivePositionYAt(textLocalSec)
                                        workRot = latest.effectiveRotationAt(textLocalSec)
                                    }
                                    is StageHitTarget.ClipTarget -> {
                                        val latest = latestProject.clips.firstOrNull { it.id == t.clip.id } ?: t.clip
                                        val clipLocalSec = ((latestPlayheadMs - latest.timelineStartMs)
                                            .coerceIn(0L, latest.effectiveDurationMs)) / 1000.0
                                        workScale = latest.effectiveScaleAt(clipLocalSec)
                                        workX = latest.effectivePositionXAt(clipLocalSec)
                                        workY = latest.effectivePositionYAt(clipLocalSec)
                                        workRot = latest.effectiveFreeRotationAt(clipLocalSec)
                                    }
                                }
                            }

                            initialHit?.let { loadWorkingState(it) }

                            var pastSlop = false
                            var didTransform = false
                            var zoomAccum = 1f
                            var rotAccum = 0f
                            var panAccum = Offset.Zero

                            do {
                                val event = awaitPointerEvent()
                                if (event.changes.any { it.isConsumed }) break

                                val pressedCount = event.changes.count { it.pressed }
                                // If 2 fingers touch anywhere on stage, allow manipulating the currently selected element
                                if (pressedCount >= 2 && !didTransform) {
                                    val fallback = when {
                                        latestActiveTextId != null && latestActiveTextVisible ->
                                            latestVisibleTexts.firstOrNull { it.id == latestActiveTextId }?.let { StageHitTarget.TextTarget(it) }
                                        latestActiveClip != null && latestActiveClipVisible ->
                                            latestActiveClip?.let { StageHitTarget.ClipTarget(it) }
                                        else -> null
                                    }
                                    if (activeManipTarget == null && fallback != null) {
                                        activeManipTarget = fallback
                                        target = fallback
                                        loadWorkingState(fallback)
                                    }
                                }

                                val zoomChange = event.calculateZoom()
                                val rotChange = event.calculateRotation()
                                val panChange = event.calculatePan()

                                if (!pastSlop) {
                                    zoomAccum *= zoomChange
                                    rotAccum += rotChange
                                    panAccum += panChange
                                    val centroidSize = event.calculateCentroidSize(useCurrent = false)
                                    val zoomMotion = abs(1f - zoomAccum) * centroidSize
                                    val rotMotion = abs(rotAccum) * Math.PI.toFloat() * centroidSize / 180f
                                    val panMotion = panAccum.getDistance()
                                    if (zoomMotion > touchSlop || rotMotion > touchSlop || panMotion > touchSlop) {
                                        pastSlop = true
                                        val hit = activeManipTarget
                                        if (hit != null) {
                                            when (hit) {
                                                is StageHitTarget.TextTarget -> {
                                                    if (latestActiveTextId != hit.overlay.id) {
                                                        latestOnSelectText(hit.overlay.id)
                                                    }
                                                    if (!latestProject.isTrackLocked(hit.overlay.trackId)) {
                                                        isTransformingText = true
                                                    }
                                                }
                                                is StageHitTarget.ClipTarget -> {
                                                    if (latestActiveClip?.id != hit.clip.id) {
                                                        latestOnSelectClip(hit.clip.id)
                                                    }
                                                    if (!latestProject.isTrackLocked(hit.clip.trackId)) {
                                                        isTransformingLayer = true
                                                    }
                                                }
                                            }
                                            loadWorkingState(hit)
                                        }
                                    }
                                }

                                val currentTarget = activeManipTarget
                                if (pastSlop && currentTarget != null) {
                                    val unlocked = when (currentTarget) {
                                        is StageHitTarget.TextTarget -> !latestProject.isTrackLocked(currentTarget.overlay.trackId)
                                        is StageHitTarget.ClipTarget -> !latestProject.isTrackLocked(currentTarget.clip.trackId)
                                    }
                                    if (unlocked && (abs(zoomChange - 1f) > 0.001f || abs(rotChange) > 0.05f || panChange != Offset.Zero)) {
                                        didTransform = true
                                        when (currentTarget) {
                                            is StageHitTarget.TextTarget -> {
                                                workScale = (workScale * zoomChange).coerceIn(0.4f, 3.0f)
                                                workX = (workX + panChange.x / sw).coerceIn(0.08f, 0.92f)
                                                workY = (workY + panChange.y / sh).coerceIn(0.08f, 0.92f)
                                                workRot = normalizeSignedDeg(workRot + rotChange)

                                                val snapX = latestSnapEnabled && abs(workX - 0.50f) < 0.025f
                                                val snapY = latestSnapEnabled && abs(workY - 0.50f) < 0.025f
                                                val outX = if (snapX) 0.50f else workX
                                                val outY = if (snapY) 0.50f else workY

                                                var outRot = workRot
                                                var snappedRot = false
                                                if (latestSnapEnabled) {
                                                    for (cardinal in listOf(0f, 90f, -90f, 180f, -180f)) {
                                                        if (abs(workRot - cardinal) < 2.8f) {
                                                            outRot = cardinal
                                                            snappedRot = true
                                                            break
                                                        }
                                                    }
                                                }
                                                showSnapCenterXGuide = snapX
                                                showSnapCenterYGuide = snapY
                                                showAngleSnapGuide = snappedRot

                                                latestOnUpdateText(currentTarget.overlay.id, false) {
                                                    it.copy(
                                                        normalizedX = outX,
                                                        normalizedY = outY,
                                                        scale = workScale,
                                                        rotationDeg = outRot
                                                    )
                                                }
                                            }
                                            is StageHitTarget.ClipTarget -> {
                                                val liveClip = latestProject.clips.firstOrNull { it.id == currentTarget.clip.id }
                                                    ?: currentTarget.clip
                                                workScale = (workScale * zoomChange).coerceIn(0.20f, 4.0f)
                                                workX = (workX + panChange.x / sw).coerceIn(-1f, 1f)
                                                workY = (workY + panChange.y / sh).coerceIn(-1f, 1f)
                                                if (liveClip.fillAspectFrame) {
                                                    val b = liveClip.computeCoverAndPanBounds(sw, sh, workScale)
                                                    workX = workX.coerceIn(-b.maxOffsetX, b.maxOffsetX)
                                                    workY = workY.coerceIn(-b.maxOffsetY, b.maxOffsetY)
                                                }
                                                workRot = normalizeSignedDeg(workRot + rotChange)

                                                val snapX = latestSnapEnabled && abs(workX) < 0.028f
                                                val snapY = latestSnapEnabled && abs(workY) < 0.028f
                                                val outOx = if (snapX) 0f else workX
                                                val outOy = if (snapY) 0f else workY

                                                var outRot = workRot
                                                var snappedRot = false
                                                if (latestSnapEnabled) {
                                                    for (cardinal in listOf(0f, 90f, -90f, 180f, -180f)) {
                                                        if (abs(workRot - cardinal) < 2.8f) {
                                                            outRot = cardinal
                                                            snappedRot = true
                                                            break
                                                        }
                                                    }
                                                }
                                                showSnapCenterXGuide = snapX
                                                showSnapCenterYGuide = snapY
                                                showAngleSnapGuide = snappedRot

                                                latestOnUpdateTransform(false) { c ->
                                                    if (c.id == currentTarget.clip.id) {
                                                        c.copy(
                                                            offsetXFraction = outOx,
                                                            offsetYFraction = outOy,
                                                            scale = workScale,
                                                            freeRotationDeg = outRot
                                                        )
                                                    } else c
                                                }
                                            }
                                        }
                                    }
                                    event.changes.forEach { ch ->
                                        if (ch.positionChanged()) ch.consume()
                                    }
                                }
                            } while (event.changes.any { it.pressed })

                            isTransformingText = false
                            isTransformingLayer = false
                            showSnapCenterXGuide = false
                            showSnapCenterYGuide = false
                            showAngleSnapGuide = false

                            if (didTransform) {
                                latestOnCommit()
                            } else if (!pastSlop) {
                                when (val hit = target) {
                                    is StageHitTarget.TextTarget -> latestOnSelectText(hit.overlay.id)
                                    is StageHitTarget.ClipTarget -> latestOnSelectClip(hit.clip.id)
                                    null -> latestOnClearAll()
                                }
                            }
                        }
                    }
                    .testTag("editor_viewport_gesture_overlay")
            )

            // Live transform HUD pill during drag/pinch/rotate for active clip or active text
            val hudText = project.textOverlays.firstOrNull { it.id == activeTextId }
            val hudLabel = when {
                isTransformingText && hudText != null ->
                    String.format(Locale.US, "%.2fx · %+.0f°", hudText.scale, hudText.rotationDeg)
                isTransformingLayer && activeClip != null ->
                    String.format(Locale.US, "%.2fx · %+.0f°", activeClip.scale, activeClip.freeRotationDeg)
                else -> null
            }
            if (hudLabel != null) {
                Surface(
                    color = Color.Black.copy(alpha = 0.72f),
                    shape = CircleShape,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 8.dp)
                ) {
                    Text(
                        text = hudLabel,
                        style = KrypticMonoStyle.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            if (safeZonePreset != SafeZonePreset.OFF) {
                SafeZoneOverlay(
                    preset = safeZonePreset,
                    modifier = Modifier.fillMaxSize()
                )
            }

            if (isLoadingMedia) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.45f)),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                }
            }
            // Compact non-intrusive Preview Quality & Safe Zone pills anchored cleanly inside the fitted video frame
            Row(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 6.dp, bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(CircleShape)
                        .background(
                            if (safeZonePreset != SafeZonePreset.OFF) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
                            } else {
                                Color.Black.copy(alpha = 0.56f)
                            }
                        )
                        .border(
                            width = 1.dp,
                            color = if (safeZonePreset != SafeZonePreset.OFF) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.75f)
                            } else {
                                Color.White.copy(alpha = 0.22f)
                            },
                            shape = CircleShape
                        )
                        .clickable(onClick = onCycleSafeZonePreset)
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                        .testTag("viewport_safe_zone_toggle"),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CropFree,
                            contentDescription = "Cycle social media safe zones",
                            tint = if (safeZonePreset != SafeZonePreset.OFF) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.88f),
                            modifier = Modifier.size(12.dp)
                        )
                        Text(
                            text = safeZonePreset.shortLabel,
                            style = KrypticMonoStyle.copy(fontSize = 9.sp, fontWeight = FontWeight.SemiBold),
                            color = if (safeZonePreset != SafeZonePreset.OFF) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.88f)
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.56f))
                        .border(
                            width = 1.dp,
                            color = if (previewQuality != PreviewQuality.FULL) {
                                MaterialTheme.colorScheme.tertiary.copy(alpha = 0.75f)
                            } else {
                                Color.White.copy(alpha = 0.22f)
                            },
                            shape = CircleShape
                        )
                        .clickable(onClick = onCyclePreviewQuality)
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                        .testTag("viewport_preview_quality_toggle"),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.HighQuality,
                            contentDescription = "Cycle preview quality",
                            tint = if (previewQuality != PreviewQuality.FULL) MaterialTheme.colorScheme.tertiary else Color.White.copy(alpha = 0.88f),
                            modifier = Modifier.size(12.dp)
                        )
                        Text(
                            text = previewQuality.shortLabel,
                            style = KrypticMonoStyle.copy(fontSize = 9.sp, fontWeight = FontWeight.SemiBold),
                            color = if (previewQuality != PreviewQuality.FULL) MaterialTheme.colorScheme.tertiary else Color.White.copy(alpha = 0.88f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SafeZoneOverlay(
    preset: SafeZonePreset,
    modifier: Modifier = Modifier
) {
    // Fractional UI danger margins based on real Reels, TikTok, and Shorts layouts
    val (topFrac, bottomFrac, rightFrac, leftFrac) = remember(preset) {
        when (preset) {
            SafeZonePreset.REELS -> floatArrayOf(0.11f, 0.24f, 0.16f, 0.05f)
            SafeZonePreset.TIKTOK -> floatArrayOf(0.10f, 0.26f, 0.17f, 0.05f)
            SafeZonePreset.SHORTS -> floatArrayOf(0.10f, 0.22f, 0.16f, 0.05f)
            SafeZonePreset.UNIVERSAL -> floatArrayOf(0.12f, 0.26f, 0.18f, 0.05f)
            SafeZonePreset.OFF -> floatArrayOf(0f, 0f, 0f, 0f)
        }
    }
    Box(modifier = modifier.testTag("viewport_safe_zone_overlay")) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val safeLeft = w * leftFrac
            val safeTop = h * topFrac
            val safeRight = w * (1f - rightFrac)
            val safeBottom = h * (1f - bottomFrac)
            val dangerColor = Color(0x55FF3B30)
            // Top / bottom / side UI danger bands
            drawRect(dangerColor, topLeft = Offset.Zero, size = androidx.compose.ui.geometry.Size(w, safeTop))
            drawRect(dangerColor, topLeft = Offset(0f, safeBottom), size = androidx.compose.ui.geometry.Size(w, h - safeBottom))
            drawRect(dangerColor, topLeft = Offset(safeRight, safeTop), size = androidx.compose.ui.geometry.Size(w - safeRight, safeBottom - safeTop))
            drawRect(dangerColor, topLeft = Offset(0f, safeTop), size = androidx.compose.ui.geometry.Size(safeLeft, safeBottom - safeTop))
            // Dashed inner safe frame
            drawRect(
                color = Color(0xCCFFD54F),
                topLeft = Offset(safeLeft, safeTop),
                size = androidx.compose.ui.geometry.Size(safeRight - safeLeft, safeBottom - safeTop),
                style = Stroke(
                    width = 1.5.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
                )
            )
        }
        Surface(
            color = Color.Black.copy(alpha = 0.65f),
            shape = CircleShape,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(8.dp)
        ) {
            Text(
                text = "${preset.label} safe zone",
                style = KrypticMonoStyle.copy(fontSize = 9.sp, fontWeight = FontWeight.SemiBold),
                color = Color(0xFFFFD54F),
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
            )
        }
    }
}

private data class SimpleRect(val left: Float, val top: Float, val width: Float, val height: Float)

private fun computeFittedMediaRect(
    stageW: Float,
    stageH: Float,
    effectiveSrcW: Int,
    effectiveSrcH: Int
): SimpleRect {
    val contentRatio = (effectiveSrcW.coerceAtLeast(1).toFloat() /
        effectiveSrcH.coerceAtLeast(1).toFloat()).coerceIn(0.1f, 10f)
    val stageRatio = stageW / stageH.coerceAtLeast(1f)
    val drawW: Float
    val drawH: Float
    if (contentRatio > stageRatio) {
        drawW = stageW
        drawH = stageW / contentRatio
    } else {
        drawH = stageH
        drawW = stageH * contentRatio
    }
    val left = (stageW - drawW) * 0.5f
    val top = (stageH - drawH) * 0.5f
    return SimpleRect(left, top, drawW, drawH)
}

private fun hitTestStage(
    point: Offset,
    stageW: Float,
    stageH: Float,
    playheadMs: Long,
    visibleTexts: List<EditorTextOverlay>,
    textSizes: Map<String, IntSize>,
    activeVisuals: List<EditorClip>,
    project: EditorProject,
    minPadPx: Float
): StageHitTarget? {
    // 1. Check text overlays top-to-bottom (inverse transform around overlay center)
    for (ov in visibleTexts.asReversed()) {
        val sz = textSizes[ov.id] ?: continue
        if (sz.width <= 0 || sz.height <= 0) continue
        val textLocalSec = ((playheadMs - ov.startMs).coerceIn(0L, ov.durationMs)) / 1000.0
        val cx = stageW * ov.effectivePositionXAt(textLocalSec).coerceIn(0.08f, 0.92f)
        val cy = stageH * ov.effectivePositionYAt(textLocalSec).coerceIn(0.08f, 0.92f)
        val dx = point.x - cx
        val dy = point.y - cy
        val rad = Math.toRadians((-ov.effectiveRotationAt(textLocalSec)).toDouble())
        val cosA = cos(rad).toFloat()
        val sinA = sin(rad).toFloat()
        val scale = ov.effectiveScaleAt(textLocalSec).coerceIn(0.4f, 3.0f)
        val localX = (dx * cosA - dy * sinA) / scale
        val localY = (dx * sinA + dy * cosA) / scale
        val halfW = sz.width * 0.5f + minPadPx
        val halfH = sz.height * 0.5f + minPadPx
        if (abs(localX) <= halfW && abs(localY) <= halfH) {
            return StageHitTarget.TextTarget(ov)
        }
    }

    // 2. Check visible video/photo clips top-to-bottom (inverse transform against fitted/covered media rect)
    for (clip in activeVisuals.asReversed()) {
        if (!project.isTrackVisible(clip.trackId)) continue
        val localSec = ((playheadMs - clip.timelineStartMs).coerceIn(0L, clip.effectiveDurationMs)) / 1000.0
        val evalScale = clip.effectiveScaleAt(localSec).coerceIn(0.20f, 4.0f)
        val bounds = clip.computeCoverAndPanBounds(stageW, stageH, evalScale)
        val ox = clip.effectivePositionXAt(localSec).let {
            if (clip.fillAspectFrame) it.coerceIn(-bounds.maxOffsetX, bounds.maxOffsetX) else it
        }
        val oy = clip.effectivePositionYAt(localSec).let {
            if (clip.fillAspectFrame) it.coerceIn(-bounds.maxOffsetY, bounds.maxOffsetY) else it
        }
        val cx = stageW * 0.5f + ox * stageW
        val cy = stageH * 0.5f + oy * stageH
        val dx = point.x - cx
        val dy = point.y - cy
        val rot = clip.effectiveFreeRotationAt(localSec)
        val rad = Math.toRadians((-rot).toDouble())
        val cosA = cos(rad).toFloat()
        val sinA = sin(rad).toFloat()
        val effBoxScale = (evalScale * bounds.coverFactor).coerceAtLeast(0.20f)
        val localX = (dx * cosA - dy * sinA) / effBoxScale
        val localY = (dx * sinA + dy * cosA) / effBoxScale

        val isQuarter = clip.rotationDeg % 180 != 0
        val effW = if (isQuarter) clip.height else clip.width
        val effH = if (isQuarter) clip.width else clip.height
        val rect = computeFittedMediaRect(stageW, stageH, effW, effH)
        if (abs(localX) <= rect.width * 0.5f && abs(localY) <= rect.height * 0.5f) {
            return StageHitTarget.ClipTarget(clip)
        }
    }
    return null
}

private fun normalizeSignedDeg(deg: Float): Float {
    var d = deg % 360f
    if (d > 180f) d -= 360f
    if (d < -180f) d += 360f
    return d
}

private class WipeRevealShape(private val fraction: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val clamped = fraction.coerceIn(0f, 1f)
        return Outline.Rectangle(Rect(0f, 0f, size.width * clamped, size.height))
    }
}

private val previewBitmapCache = object : LruCache<String, Bitmap>(24 * 1024) {
    override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
}

private fun decodeScaledBitmap(path: String, maxSide: Int): Bitmap? {
    val cacheKey = "$path@$maxSide"
    previewBitmapCache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { return it }
    val file = File(path)
    if (!file.exists()) return null
    return runCatching {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, opts)
        var sample = 1
        while (opts.outWidth / sample > maxSide || opts.outHeight / sample > maxSide) {
            sample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeFile(path, decodeOpts)?.also { bmp ->
            previewBitmapCache.put(cacheKey, bmp)
        }
    }.getOrNull()
}

private val transitionTailCache = object : LruCache<String, Bitmap>(16 * 1024) {
    override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
}

private fun transitionTailCacheKey(clip: EditorClip): String {
    val path = clip.effectivePlaybackPath
    return if (clip.isImage) "$path@720" else "${clip.id}@$path@${clip.trimEndMs}"
}

internal fun getCachedTransitionTailFrame(clip: EditorClip): Bitmap? {
    val path = clip.effectivePlaybackPath
    if (path.isBlank()) return null
    val key = transitionTailCacheKey(clip)
    return if (clip.isImage) {
        previewBitmapCache.get(key)?.takeIf { !it.isRecycled }
    } else {
        transitionTailCache.get(key)?.takeIf { !it.isRecycled }
    }
}

internal fun preloadTransitionTailFrame(clip: EditorClip, maxSide: Int = 720): Bitmap? {
    val path = clip.effectivePlaybackPath
    if (path.isBlank()) return null
    if (clip.isImage) {
        return decodeScaledBitmap(path, maxSide = maxSide)
    }
    val cacheKey = transitionTailCacheKey(clip)
    transitionTailCache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { return it }
    val file = File(path)
    if (!file.exists()) return null

    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(file.absolutePath)
        val targetUs = (clip.trimEndMs - 50L).coerceAtLeast(0L) * 1000L
        val raw = retriever.getFrameAtTime(targetUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            ?: retriever.getFrameAtTime(targetUs, MediaMetadataRetriever.OPTION_PREVIOUS_SYNC)
            ?: retriever.frameAtTime
            ?: return null
        val maxDim = maxOf(raw.width, raw.height)
        val result = if (maxDim > maxSide) {
            val scale = maxSide.toFloat() / maxDim.toFloat()
            val tw = (raw.width * scale).toInt().coerceAtLeast(1)
            val th = (raw.height * scale).toInt().coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(raw, tw, th, true)
            if (scaled !== raw) raw.recycle()
            scaled
        } else {
            raw
        }
        transitionTailCache.put(cacheKey, result)
        result
    } catch (_: Exception) {
        null
    } finally {
        runCatching { retriever.release() }
    }
}

internal fun computeFadeMultiplier(clip: EditorClip, localEffectiveMs: Long): Float {
    val eff = clip.effectiveDurationMs.coerceAtLeast(1L)
    val inFactor = if (clip.fadeInMs > 50L) {
        (localEffectiveMs.toFloat() / clip.fadeInMs.toFloat()).coerceIn(0f, 1f)
    } else 1f
    val outFactor = if (clip.fadeOutMs > 50L) {
        ((eff - localEffectiveMs).toFloat() / clip.fadeOutMs.toFloat()).coerceIn(0f, 1f)
    } else 1f
    return minOf(inFactor, outFactor)
}

private fun findTextureView(view: View): View? {
    if (view is android.view.TextureView) return view
    if (view is ViewGroup) {
        for (i in 0 until view.childCount) {
            val found = findTextureView(view.getChildAt(i))
            if (found != null) return found
        }
    }
    return null
}

private fun buildAndroidColorMatrix(grade: EditorColorGrade): ColorMatrix {
    val result = ColorMatrix()

    val bands = grade.normalizedBands()
    val nonNeutralCount = bands.count { !it.isNeutral }.coerceAtLeast(1)
    val avgBandSat = bands.sumOf { it.saturation.toDouble() }.toFloat() / nonNeutralCount
    val avgBandLum = bands.sumOf { it.luminance.toDouble() }.toFloat() / nonNeutralCount
    val avgBandHue = bands.sumOf { it.hue.toDouble() }.toFloat() / nonNeutralCount

    val effSat = (grade.saturation + avgBandSat * 0.45f).coerceIn(0f, 2f)
    val sat = ColorMatrix().apply { setSaturation(effSat) }
    result.postConcat(sat)

    val c = (grade.contrast.coerceIn(0.5f, 1.8f) + (grade.highlights - grade.shadows) * 0.12f).coerceIn(0.5f, 1.9f)
    val lumBias = grade.highlights * 0.12f + grade.shadows * 0.16f + avgBandLum * 0.18f
    val b = ((grade.brightness.coerceIn(-0.5f, 0.5f) + lumBias) * 255f)
    val t = (-0.5f * c + 0.5f) * 255f + b
    val w = grade.warmth.coerceIn(-1f, 1f) * 26f
    val tint = grade.tint.coerceIn(-1f, 1f) * 22f

    val bcw = ColorMatrix(
        floatArrayOf(
            c, 0f, 0f, 0f, t + w + tint * 0.5f,
            0f, c, 0f, 0f, t - tint,
            0f, 0f, c, 0f, t - w + tint * 0.5f,
            0f, 0f, 0f, 1f, 0f
        )
    )
    result.postConcat(bcw)

    if (abs(avgBandHue) > 0.01f) {
        val deg = (avgBandHue * 25f).coerceIn(-25f, 25f)
        val rad = Math.toRadians(deg.toDouble())
        val cosA = cos(rad).toFloat()
        val sinA = sin(rad).toFloat()
        val hueMat = ColorMatrix(
            floatArrayOf(
                0.213f + cosA * 0.787f - sinA * 0.213f, 0.715f - cosA * 0.715f - sinA * 0.715f, 0.072f - cosA * 0.072f + sinA * 0.928f, 0f, 0f,
                0.213f - cosA * 0.213f + sinA * 0.143f, 0.715f + cosA * 0.285f + sinA * 0.140f, 0.072f - cosA * 0.072f - sinA * 0.283f, 0f, 0f,
                0.213f - cosA * 0.213f - sinA * 0.787f, 0.715f - cosA * 0.715f + sinA * 0.715f, 0.072f + cosA * 0.928f + sinA * 0.072f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f
            )
        )
        result.postConcat(hueMat)
    }

    return result
}

package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.AnimatableProperty
import com.example.model.EasingType
import com.example.model.Keyframe
import com.example.model.KeyframeInterpolator
import com.example.ui.theme.KrypticMonoStyle
import java.util.Locale
import kotlin.math.abs

val KeyframeAmberActive = Color(0xFFFFD54F)
val KeyframeLaneHeightDp: Dp = 32.dp
val KeyframeToolbarHeightDp: Dp = 36.dp

data class KeyframeTargetState(
    val itemId: String,
    val label: String,
    val timelineStartMs: Long,
    val durationMs: Long,
    val localSec: Double,
    val keyframes: Map<AnimatableProperty, List<Keyframe>>,
    val supportedProperties: List<AnimatableProperty>,
    val isLocked: Boolean
) {
    val totalCount: Int
        get() = keyframes.values.sumOf { it.size }
}

fun AnimatableProperty.shortLaneLabel(): String = when (this) {
    AnimatableProperty.SCALE -> "Scale"
    AnimatableProperty.POSITION_X -> "Pos X"
    AnimatableProperty.POSITION_Y -> "Pos Y"
    AnimatableProperty.ROTATION -> "Rot"
    AnimatableProperty.OPACITY -> "Opac"
    AnimatableProperty.COLOR_BRIGHTNESS -> "Bri"
    AnimatableProperty.COLOR_CONTRAST -> "Con"
    AnimatableProperty.COLOR_SATURATION -> "Sat"
    AnimatableProperty.AUDIO_VOLUME -> "Vol"
}

/**
 * Compact Option 2 single-line keyframe control strip (~36dp visual height):
 * [◇▾  Property ▾  |  Ease  |  ◀  ◇  ▶  |  🗑]
 */
@Composable
fun KrypticKeyframeToolbar(
    target: KeyframeTargetState,
    selectedProperty: AnimatableProperty,
    isExpanded: Boolean,
    onToggleExpanded: () -> Unit,
    onSelectProperty: (AnimatableProperty) -> Unit,
    onToggleKeyframe: (AnimatableProperty) -> Unit,
    onSetKeyframeEasing: (AnimatableProperty, EasingType) -> Unit,
    onJumpAdjacentKeyframe: (Boolean, AnimatableProperty?) -> Unit,
    onClearKeyframes: (AnimatableProperty?) -> Unit = {},
    showAllProperties: Boolean = false,
    onToggleShowAllProperties: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val primary = MaterialTheme.colorScheme.primary
    val onSurface = MaterialTheme.colorScheme.onSurface
    val onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant
    val outlineVariant = MaterialTheme.colorScheme.outlineVariant

    val propKfs = target.keyframes[selectedProperty].orEmpty()
    val activeKf = remember(propKfs, target.localSec) {
        KeyframeInterpolator.findNear(propKfs, target.localSec)
    }
    val allTimes = remember(target.keyframes) {
        KeyframeInterpolator.allUniqueTimestampsSec(target.keyframes)
    }
    val hasPrev = allTimes.any { it < target.localSec - KeyframeInterpolator.MATCH_TOLERANCE_SEC }
    val hasNext = allTimes.any { it > target.localSec + KeyframeInterpolator.MATCH_TOLERANCE_SEC }

    var showPropMenu by remember { mutableStateOf(false) }
    var showClearMenu by remember { mutableStateOf(false) }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier
            .fillMaxWidth()
            .border(width = 0.5.dp, color = outlineVariant.copy(alpha = 0.3f))
            .testTag("timeline_keyframe_toolbar")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(KeyframeToolbarHeightDp)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            // Collapse / expand unified keyframe lane
            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .height(28.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (isExpanded) primary.copy(alpha = 0.16f) else Color.Transparent)
                    .clickable(onClick = onToggleExpanded)
                    .padding(horizontal = 6.dp)
                    .testTag("timeline_kf_strip_toggle")
                    .semantics {
                        contentDescription = if (isExpanded) "Collapse keyframes strip" else "Expand keyframes strip"
                    },
                contentAlignment = Alignment.Center
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .rotate(45f)
                            .background(
                                color = if (target.totalCount > 0) KeyframeAmberActive else onSurfaceVariant.copy(alpha = 0.6f),
                                shape = RoundedCornerShape(1.5.dp)
                            )
                    )
                    Text(
                        text = if (target.totalCount > 0) "KF·${target.totalCount}" else "KF",
                        style = KrypticMonoStyle.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold),
                        color = if (isExpanded || target.totalCount > 0) KeyframeAmberActive else onSurfaceVariant
                    )
                    Icon(
                        imageVector = if (isExpanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                        contentDescription = null,
                        tint = if (isExpanded) primary else onSurfaceVariant,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }

            // Compact property picker dropdown (replaces wide scrolling chip list)
            Box {
                val selectedCount = target.keyframes[selectedProperty]?.size ?: 0
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .height(26.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .border(
                            width = 0.8.dp,
                            color = if (selectedCount > 0) KeyframeAmberActive.copy(alpha = 0.6f) else outlineVariant.copy(alpha = 0.4f),
                            shape = RoundedCornerShape(8.dp)
                        )
                        .clickable { showPropMenu = true }
                        .testTag("timeline_kf_prop_dropdown")
                ) {
                    Row(
                        modifier = Modifier.padding(start = 8.dp, end = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        if (selectedCount > 0) {
                            Box(
                                modifier = Modifier
                                    .size(5.dp)
                                    .clip(CircleShape)
                                    .background(KeyframeAmberActive)
                            )
                        }
                        Text(
                            text = selectedProperty.shortLaneLabel() + if (selectedCount > 0) " ($selectedCount)" else "",
                            style = KrypticMonoStyle.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
                            color = if (selectedCount > 0) KeyframeAmberActive else onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Icon(
                            imageVector = Icons.Rounded.ArrowDropDown,
                            contentDescription = "Choose keyframe property",
                            tint = onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
                DropdownMenu(
                    expanded = showPropMenu,
                    onDismissRequest = { showPropMenu = false }
                ) {
                    target.supportedProperties.forEach { prop ->
                        val count = target.keyframes[prop]?.size ?: 0
                        DropdownMenuItem(
                            text = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(if (count > 0) KeyframeAmberActive else Color.Transparent)
                                    )
                                    Text(
                                        text = if (count > 0) "${prop.label} ($count)" else prop.label,
                                        fontWeight = if (prop == selectedProperty) FontWeight.Bold else FontWeight.Normal,
                                        color = if (prop == selectedProperty) primary else onSurface
                                    )
                                }
                            },
                            onClick = {
                                showPropMenu = false
                                onSelectProperty(prop)
                            },
                            modifier = Modifier.testTag("timeline_kf_prop_${prop.id}")
                        )
                    }
                }
            }

            if (onToggleShowAllProperties != null && target.supportedProperties.size > 1) {
                Surface(
                    color = if (showAllProperties) primary.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(7.dp),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .height(24.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .border(
                            width = 0.8.dp,
                            color = if (showAllProperties) primary.copy(alpha = 0.65f) else outlineVariant.copy(alpha = 0.38f),
                            shape = RoundedCornerShape(7.dp)
                        )
                        .clickable { onToggleShowAllProperties() }
                        .testTag("timeline_kf_show_all_channels")
                        .semantics {
                            contentDescription = if (showAllProperties) "Show active keyframe channels" else "Show all clip keyframe channels"
                        }
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (showAllProperties) "All" else "Ch",
                            style = KrypticMonoStyle.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold),
                            color = if (showAllProperties) primary else onSurfaceVariant
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            // Easing cycle chip when playhead rests on a keyframe
            if (activeKf != null && !target.isLocked) {
                val entries = EasingType.entries
                val nextEasing = entries[(entries.indexOf(activeKf.easing) + 1) % entries.size]
                Surface(
                    color = KeyframeAmberActive.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(7.dp),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .height(24.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .border(1.dp, KeyframeAmberActive.copy(alpha = 0.6f), RoundedCornerShape(7.dp))
                        .clickable { onSetKeyframeEasing(selectedProperty, nextEasing) }
                        .testTag("timeline_kf_strip_easing")
                        .semantics { contentDescription = "Cycle keyframe easing, currently ${activeKf.easing.label}" }
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = when (activeKf.easing) {
                                EasingType.LINEAR -> "LIN"
                                EasingType.EASE_IN -> "IN"
                                EasingType.EASE_OUT -> "OUT"
                                EasingType.EASE_IN_OUT -> "IO"
                            },
                            style = KrypticMonoStyle.copy(fontSize = 9.5.sp, fontWeight = FontWeight.Bold),
                            color = KeyframeAmberActive
                        )
                    }
                }
            }

            // Prev / Add-Remove Diamond / Next controls
            IconButton(
                onClick = { onJumpAdjacentKeyframe(false, null) },
                enabled = hasPrev,
                modifier = Modifier.testTag("timeline_kf_strip_prev")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                    contentDescription = "Previous keyframe",
                    tint = if (hasPrev) onSurface else onSurfaceVariant.copy(alpha = 0.3f),
                    modifier = Modifier.size(18.dp)
                )
            }

            IconButton(
                onClick = { onToggleKeyframe(selectedProperty) },
                enabled = !target.isLocked,
                modifier = Modifier
                    .testTag("timeline_kf_strip_add_toggle")
                    .semantics {
                        contentDescription = if (activeKf != null) {
                            "Remove ${selectedProperty.label} keyframe at playhead"
                        } else {
                            "Add ${selectedProperty.label} keyframe at playhead"
                        }
                    }
            ) {
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .rotate(45f)
                        .background(
                            color = if (activeKf != null) KeyframeAmberActive else Color.Transparent,
                            shape = RoundedCornerShape(2.dp)
                        )
                        .border(
                            width = 1.6.dp,
                            color = when {
                                target.isLocked -> onSurfaceVariant.copy(alpha = 0.3f)
                                activeKf != null -> KeyframeAmberActive
                                else -> primary
                            },
                            shape = RoundedCornerShape(2.dp)
                        )
                )
            }

            IconButton(
                onClick = { onJumpAdjacentKeyframe(true, null) },
                enabled = hasNext,
                modifier = Modifier.testTag("timeline_kf_strip_next")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = "Next keyframe",
                    tint = if (hasNext) onSurface else onSurfaceVariant.copy(alpha = 0.3f),
                    modifier = Modifier.size(18.dp)
                )
            }

            // Delete / clear keyframe layer button
            if (target.totalCount > 0 && !target.isLocked) {
                Box {
                    IconButton(
                        onClick = { showClearMenu = true },
                        modifier = Modifier.testTag("timeline_kf_clear_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "Clear keyframes",
                            tint = MaterialTheme.colorScheme.error.copy(alpha = 0.9f),
                            modifier = Modifier.size(17.dp)
                        )
                    }
                    DropdownMenu(
                        expanded = showClearMenu,
                        onDismissRequest = { showClearMenu = false }
                    ) {
                        if (propKfs.isNotEmpty()) {
                            DropdownMenuItem(
                                text = { Text("Clear ${selectedProperty.label} (${propKfs.size})") },
                                onClick = {
                                    showClearMenu = false
                                    onClearKeyframes(selectedProperty)
                                },
                                modifier = Modifier.testTag("timeline_kf_clear_property")
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Delete all keyframes (${target.totalCount})", color = MaterialTheme.colorScheme.error) },
                            onClick = {
                                showClearMenu = false
                                onClearKeyframes(null)
                            },
                            modifier = Modifier.testTag("timeline_kf_clear_all")
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun KeyframeStripHeaderCell(
    propertyLabel: String,
    count: Int,
    hasKeyframeAtPlayhead: Boolean,
    isLocked: Boolean,
    onSelect: () -> Unit,
    onDeleteAll: () -> Unit,
    isPrimaryHeader: Boolean = true,
    isSelectedChannel: Boolean = true,
    onToggleKeyframeAtPlayhead: (() -> Unit)? = null,
    channelTestTag: String = "timeline_kf_header_unified",
    modifier: Modifier = Modifier
) {
    val primary = MaterialTheme.colorScheme.primary
    val surfaceContainer = MaterialTheme.colorScheme.surfaceContainer

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(KeyframeLaneHeightDp)
            .padding(start = 4.dp, end = 5.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(
                when {
                    isSelectedChannel && count > 0 -> primary.copy(alpha = 0.16f)
                    isSelectedChannel -> primary.copy(alpha = 0.10f)
                    count > 0 -> surfaceContainer
                    else -> surfaceContainer.copy(alpha = 0.62f)
                }
            )
            .clickable(onClick = onSelect)
            .testTag(if (isPrimaryHeader) "timeline_kf_header_unified" else channelTestTag)
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .width(3.dp)
                .fillMaxHeight(0.65f)
                .clip(RoundedCornerShape(topEnd = 2.dp, bottomEnd = 2.dp))
                .background(if (hasKeyframeAtPlayhead || count > 0) KeyframeAmberActive else primary.copy(alpha = if (isSelectedChannel) 0.7f else 0.35f))
        )
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 6.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = propertyLabel,
                style = KrypticMonoStyle.copy(fontSize = 8.5.sp, fontWeight = if (isSelectedChannel) FontWeight.Bold else FontWeight.Medium),
                color = if (count > 0) KeyframeAmberActive else if (isSelectedChannel) primary else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Clip,
                modifier = Modifier.weight(1f)
            )
            if (onToggleKeyframeAtPlayhead != null && !isLocked) {
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clickable(onClick = onToggleKeyframeAtPlayhead),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .rotate(45f)
                            .background(
                                color = if (hasKeyframeAtPlayhead) KeyframeAmberActive else Color.Transparent,
                                shape = RoundedCornerShape(1.5.dp)
                            )
                            .border(
                                width = 1.2.dp,
                                color = if (hasKeyframeAtPlayhead) KeyframeAmberActive else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                shape = RoundedCornerShape(1.5.dp)
                            )
                    )
                }
            } else if (count > 0 && !isLocked) {
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clickable(onClick = onDeleteAll)
                        .testTag("timeline_kf_header_delete"),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .clip(CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "Delete all keyframes on clip",
                            tint = MaterialTheme.colorScheme.error.copy(alpha = 0.85f),
                            modifier = Modifier.size(13.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Premiere-style collapsible keyframe channel lane (~32dp): renders either a dedicated
 * single-property row ([singleProperty] != null) or a combined unified row with drag-to-move retiming.
 */
@Composable
fun KeyframeStripLane(
    target: KeyframeTargetState,
    selectedProperty: AnimatableProperty,
    dpPerSec: Float,
    onSeekToRelativeSec: (Double) -> Unit,
    onMoveKeyframe: (property: AnimatableProperty, oldOffsetSec: Double, newOffsetSec: Double, recordUndo: Boolean) -> Unit,
    singleProperty: AnimatableProperty? = null,
    isPrimaryLane: Boolean = true,
    modifier: Modifier = Modifier
) {
    val primary = MaterialTheme.colorScheme.primary
    val surfaceContainer = MaterialTheme.colorScheme.surfaceContainer
    val outlineVariant = MaterialTheme.colorScheme.outlineVariant
    val density = LocalDensity.current
    val pxPerSec = with(density) { dpPerSec.dp.toPx() }.coerceAtLeast(1f)

    val clipStartDp = ((target.timelineStartMs / 1000f) * dpPerSec).dp
    val clipWidthDp = ((target.durationMs / 1000f) * dpPerSec).coerceAtLeast(12f).dp
    val clipDurSec = (target.durationMs / 1000.0).coerceAtLeast(0.25)

    val laneProp = singleProperty ?: selectedProperty
    val allEntries = remember(target.keyframes, selectedProperty, singleProperty) {
        if (singleProperty != null) {
            target.keyframes[singleProperty].orEmpty()
                .map { kf -> singleProperty to kf }
                .sortedBy { it.second.timeOffsetSec }
        } else {
            target.keyframes.entries
                .flatMap { (prop, list) -> list.map { kf -> prop to kf } }
                .sortedBy { it.second.timeOffsetSec }
        }
    }
    val selectedLineKfs = remember(target.keyframes, laneProp) {
        target.keyframes[laneProp].orEmpty().sortedBy { it.timeOffsetSec }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(KeyframeLaneHeightDp)
            .clip(RoundedCornerShape(7.dp))
            .background(surfaceContainer.copy(alpha = 0.34f))
            .border(0.5.dp, outlineVariant.copy(alpha = 0.25f), RoundedCornerShape(7.dp))
            .testTag(if (isPrimaryLane) "timeline_kf_lane_unified" else "timeline_kf_lane_${laneProp.id}")
    ) {
        Box(
            modifier = Modifier
                .offset(x = clipStartDp)
                .width(clipWidthDp)
                .fillMaxHeight()
                .background(
                    if (allEntries.isNotEmpty()) KeyframeAmberActive.copy(alpha = 0.08f)
                    else primary.copy(alpha = 0.05f)
                )
        ) {
            if (selectedLineKfs.size >= 2) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val midY = size.height / 2f
                    for (i in 0 until selectedLineKfs.lastIndex) {
                        val aFrac = (selectedLineKfs[i].timeOffsetSec / clipDurSec).toFloat().coerceIn(0f, 1f)
                        val bFrac = (selectedLineKfs[i + 1].timeOffsetSec / clipDurSec).toFloat().coerceIn(0f, 1f)
                        drawLine(
                            color = KeyframeAmberActive.copy(alpha = 0.6f),
                            start = Offset(aFrac * size.width, midY),
                            end = Offset(bFrac * size.width, midY),
                            strokeWidth = 2.dp.toPx(),
                            cap = StrokeCap.Round
                        )
                    }
                }
            } else if (allEntries.isEmpty() && clipWidthDp >= 96.dp) {
                Text(
                    text = "Tap ◇ to keyframe · drag to retime",
                    style = KrypticMonoStyle.copy(fontSize = 9.5.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(horizontal = 8.dp)
                )
            }
        }

        // Draggable diamond markers aligned pixel-for-pixel to timeline timestamps
        allEntries.forEachIndexed { idx, (prop, kf) ->
            val isSelectedProp = prop == selectedProperty
            var dragDeltaPx by remember(prop, kf.timeOffsetSec) { mutableFloatStateOf(0f) }
            val effectiveSec = (kf.timeOffsetSec + (dragDeltaPx / pxPerSec)).coerceIn(0.0, clipDurSec)
            val kfTimelineMs = target.timelineStartMs + (effectiveSec * 1000.0)
            val centerXDp = ((kfTimelineMs / 1000.0) * dpPerSec).toFloat().dp
            val isCurrent = abs(target.localSec - effectiveSec) <= KeyframeInterpolator.MATCH_TOLERANCE_SEC

            val hitW = 32.dp
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .offset(x = centerXDp - hitW / 2f)
                    .minimumInteractiveComponentSize()
                    .size(width = hitW, height = KeyframeLaneHeightDp)
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { onSeekToRelativeSec(kf.timeOffsetSec) }
                    .pointerInput(prop, kf.timeOffsetSec, target.isLocked, pxPerSec) {
                        if (target.isLocked) return@pointerInput
                        var startOffset = kf.timeOffsetSec
                        detectHorizontalDragGestures(
                            onDragStart = {
                                startOffset = kf.timeOffsetSec
                                dragDeltaPx = 0f
                            },
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                dragDeltaPx += dragAmount
                            },
                            onDragEnd = {
                                val finalSec = (startOffset + (dragDeltaPx / pxPerSec)).coerceIn(0.0, clipDurSec)
                                dragDeltaPx = 0f
                                if (abs(finalSec - startOffset) >= 0.01) {
                                    onMoveKeyframe(prop, startOffset, finalSec, true)
                                }
                            },
                            onDragCancel = {
                                dragDeltaPx = 0f
                            }
                        )
                    }
                    .testTag("timeline_kf_strip_diamond_${prop.id}_$idx")
                    .semantics {
                        contentDescription = "Drag or tap ${prop.label} keyframe at ${String.format(Locale.US, "%.2fs", kf.timeOffsetSec)}"
                    },
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(if (isCurrent) 12.dp else if (isSelectedProp) 10.dp else 7.dp)
                        .rotate(45f)
                        .background(
                            color = when {
                                isCurrent -> KeyframeAmberActive
                                isSelectedProp -> primary
                                else -> primary.copy(alpha = 0.55f)
                            },
                            shape = RoundedCornerShape(1.5.dp)
                        )
                        .border(
                            width = if (isCurrent) 1.5.dp else 1.dp,
                            color = if (isSelectedProp || isCurrent) Color.White else Color.White.copy(alpha = 0.65f),
                            shape = RoundedCornerShape(1.5.dp)
                        )
                )
            }
        }
    }
}

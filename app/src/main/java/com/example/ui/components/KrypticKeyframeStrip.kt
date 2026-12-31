package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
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
val KeyframeLaneHeightDp: Dp = 48.dp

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
    AnimatableProperty.SCALE -> "SCALE"
    AnimatableProperty.POSITION_X -> "POS X"
    AnimatableProperty.POSITION_Y -> "POS Y"
    AnimatableProperty.ROTATION -> "ROT"
    AnimatableProperty.OPACITY -> "OPAC"
    AnimatableProperty.COLOR_BRIGHTNESS -> "BRI"
    AnimatableProperty.COLOR_CONTRAST -> "CON"
    AnimatableProperty.COLOR_SATURATION -> "SAT"
    AnimatableProperty.AUDIO_VOLUME -> "VOL"
}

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
                .height(48.dp)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            // Collapse / expand KF lane toggle
            Surface(
                color = if (isExpanded) primary.copy(alpha = 0.16f) else Color.Transparent,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .height(48.dp)
                    .padding(vertical = 6.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = onToggleExpanded)
                    .testTag("timeline_kf_strip_toggle")
                    .semantics {
                        contentDescription = if (isExpanded) "Collapse keyframes strip" else "Expand keyframes strip"
                    }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .rotate(45f)
                            .background(
                                color = if (target.totalCount > 0) KeyframeAmberActive else onSurfaceVariant.copy(alpha = 0.6f),
                                shape = RoundedCornerShape(1.5.dp)
                            )
                    )
                    Text(
                        text = if (target.totalCount > 0) "KF·${target.totalCount}" else "KF",
                        style = KrypticMonoStyle.copy(fontSize = 11.sp, fontWeight = FontWeight.Bold),
                        color = if (isExpanded || target.totalCount > 0) KeyframeAmberActive else onSurfaceVariant
                    )
                    Icon(
                        imageVector = if (isExpanded) Icons.Rounded.KeyboardArrowDown else Icons.Rounded.KeyboardArrowUp,
                        contentDescription = null,
                        tint = if (isExpanded) primary else onSurfaceVariant,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }

            // Scrollable property selector chips (only props supported by selected item)
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                target.supportedProperties.forEach { prop ->
                    val count = target.keyframes[prop]?.size ?: 0
                    val isSelected = prop == selectedProperty
                    Surface(
                        color = when {
                            isSelected -> primary.copy(alpha = 0.22f)
                            count > 0 -> KeyframeAmberActive.copy(alpha = 0.12f)
                            else -> MaterialTheme.colorScheme.surfaceContainer
                        },
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .height(30.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .border(
                                width = if (isSelected) 1.dp else 0.5.dp,
                                color = when {
                                    isSelected -> primary
                                    count > 0 -> KeyframeAmberActive.copy(alpha = 0.55f)
                                    else -> outlineVariant.copy(alpha = 0.35f)
                                },
                                shape = RoundedCornerShape(8.dp)
                            )
                            .clickable { onSelectProperty(prop) }
                            .testTag("timeline_kf_prop_${prop.id}")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text(
                                text = prop.shortLaneLabel(),
                                style = KrypticMonoStyle.copy(
                                    fontSize = 10.sp,
                                    fontWeight = if (isSelected || count > 0) FontWeight.Bold else FontWeight.Medium
                                ),
                                color = when {
                                    isSelected -> primary
                                    count > 0 -> KeyframeAmberActive
                                    else -> onSurface
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Clip
                            )
                            if (count > 0) {
                                Text(
                                    text = "$count",
                                    style = KrypticMonoStyle.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold),
                                    color = KeyframeAmberActive
                                )
                            }
                        }
                    }
                }
            }

            // Easing cycle chip when playhead rests directly on a keyframe
            if (activeKf != null && !target.isLocked) {
                val entries = EasingType.entries
                val nextEasing = entries[(entries.indexOf(activeKf.easing) + 1) % entries.size]
                Surface(
                    color = KeyframeAmberActive.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .height(28.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .border(1.dp, KeyframeAmberActive.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                        .clickable { onSetKeyframeEasing(selectedProperty, nextEasing) }
                        .testTag("timeline_kf_strip_easing")
                        .semantics { contentDescription = "Cycle keyframe easing, currently ${activeKf.easing.label}" }
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 7.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = when (activeKf.easing) {
                                EasingType.LINEAR -> "LIN"
                                EasingType.EASE_IN -> "IN"
                                EasingType.EASE_OUT -> "OUT"
                                EasingType.EASE_IN_OUT -> "IO"
                            },
                            style = KrypticMonoStyle.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold),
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
                        .size(13.dp)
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
        }
    }
}

@Composable
fun KeyframeStripHeaderCell(
    property: AnimatableProperty,
    count: Int,
    isActiveProperty: Boolean,
    hasKeyframeAtPlayhead: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier
) {
    val primary = MaterialTheme.colorScheme.primary
    val surfaceContainer = MaterialTheme.colorScheme.surfaceContainer
    val onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(KeyframeLaneHeightDp)
            .padding(start = 4.dp, end = 5.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(
                if (isActiveProperty) primary.copy(alpha = 0.14f)
                else surfaceContainer.copy(alpha = 0.72f)
            )
            .clickable(onClick = onSelect)
            .testTag("timeline_kf_header_${property.id}")
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .width(3.dp)
                .fillMaxHeight(0.65f)
                .clip(RoundedCornerShape(topEnd = 2.dp, bottomEnd = 2.dp))
                .background(if (hasKeyframeAtPlayhead || count > 0) KeyframeAmberActive else primary.copy(alpha = 0.55f))
        )
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 7.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = property.shortLaneLabel(),
                style = KrypticMonoStyle.copy(fontSize = 9.5.sp, fontWeight = FontWeight.Bold),
                color = if (isActiveProperty) primary else if (count > 0) KeyframeAmberActive else onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Clip
            )
            Spacer(modifier = Modifier.weight(1f))
            if (count > 0) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .rotate(45f)
                        .background(
                            color = if (hasKeyframeAtPlayhead) KeyframeAmberActive else KeyframeAmberActive.copy(alpha = 0.55f),
                            shape = RoundedCornerShape(1.dp)
                        )
                )
            }
        }
    }
}

@Composable
fun KeyframeStripLane(
    property: AnimatableProperty,
    keyframes: List<Keyframe>,
    target: KeyframeTargetState,
    dpPerSec: Float,
    isActiveProperty: Boolean,
    onSelectProperty: () -> Unit,
    onSeekToRelativeSec: (Double) -> Unit,
    modifier: Modifier = Modifier
) {
    val primary = MaterialTheme.colorScheme.primary
    val surfaceContainer = MaterialTheme.colorScheme.surfaceContainer
    val outlineVariant = MaterialTheme.colorScheme.outlineVariant

    val clipStartDp = ((target.timelineStartMs / 1000f) * dpPerSec).dp
    val clipWidthDp = ((target.durationMs / 1000f) * dpPerSec).coerceAtLeast(12f).dp
    val clipDurSec = (target.durationMs / 1000.0).coerceAtLeast(0.25)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(KeyframeLaneHeightDp)
            .clip(RoundedCornerShape(8.dp))
            .background(
                if (isActiveProperty) primary.copy(alpha = 0.06f)
                else surfaceContainer.copy(alpha = 0.30f)
            )
            .border(
                width = 0.5.dp,
                color = if (isActiveProperty) primary.copy(alpha = 0.38f) else outlineVariant.copy(alpha = 0.22f),
                shape = RoundedCornerShape(8.dp)
            )
            .clickable(onClick = onSelectProperty)
            .testTag("timeline_kf_lane_${property.id}")
    ) {
        // Active clip time window highlight inside the keyframe lane
        Box(
            modifier = Modifier
                .offset(x = clipStartDp)
                .width(clipWidthDp)
                .fillMaxHeight()
                .background(
                    if (keyframes.isNotEmpty()) KeyframeAmberActive.copy(alpha = 0.07f)
                    else primary.copy(alpha = 0.06f)
                )
        ) {
            if (keyframes.size >= 2) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val midY = size.height / 2f
                    val sorted = keyframes.sortedBy { it.timeOffsetSec }
                    for (i in 0 until sorted.lastIndex) {
                        val aFrac = (sorted[i].timeOffsetSec / clipDurSec).toFloat().coerceIn(0f, 1f)
                        val bFrac = (sorted[i + 1].timeOffsetSec / clipDurSec).toFloat().coerceIn(0f, 1f)
                        drawLine(
                            color = KeyframeAmberActive.copy(alpha = 0.65f),
                            start = Offset(aFrac * size.width, midY),
                            end = Offset(bFrac * size.width, midY),
                            strokeWidth = 2.dp.toPx(),
                            cap = StrokeCap.Round
                        )
                    }
                }
            } else if (keyframes.isEmpty() && clipWidthDp >= 96.dp) {
                Text(
                    text = "Tap ◆ to keyframe ${property.label}",
                    style = KrypticMonoStyle.copy(fontSize = 10.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(horizontal = 8.dp)
                )
            }
        }

        // Clickable 48.dp-accessible gold/amber diamond markers aligned pixel-for-pixel to timeline time
        keyframes.sortedBy { it.timeOffsetSec }.forEachIndexed { idx, kf ->
            val kfTimelineMs = target.timelineStartMs + (kf.timeOffsetSec.coerceIn(0.0, clipDurSec) * 1000.0)
            val centerXDp = ((kfTimelineMs / 1000.0) * dpPerSec).toFloat().dp
            val isCurrent = abs(target.localSec - kf.timeOffsetSec) <= KeyframeInterpolator.MATCH_TOLERANCE_SEC

            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .offset(x = centerXDp - 24.dp)
                    .size(48.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable {
                        onSelectProperty()
                        onSeekToRelativeSec(kf.timeOffsetSec)
                    }
                    .testTag("timeline_kf_strip_diamond_${property.id}_$idx")
                    .semantics {
                        contentDescription = "Jump to ${property.label} keyframe at ${String.format(Locale.US, "%.2fs", kf.timeOffsetSec)}"
                    },
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(if (isCurrent) 13.dp else 10.dp)
                        .rotate(45f)
                        .background(
                            color = if (isCurrent) KeyframeAmberActive else primary,
                            shape = RoundedCornerShape(2.dp)
                        )
                        .border(
                            width = if (isCurrent) 1.6.dp else 1.dp,
                            color = Color.White,
                            shape = RoundedCornerShape(2.dp)
                        )
                )
            }
        }
    }
}

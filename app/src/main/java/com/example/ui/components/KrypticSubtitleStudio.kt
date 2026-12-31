package com.example.ui.components

import android.view.LayoutInflater
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.CloseFullscreen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.example.R
import com.example.data.SrtParser
import com.example.model.EditorFonts
import com.example.model.EditorProject
import com.example.model.EditorTextOverlay
import com.example.ui.theme.KrypticMonoStyle
import com.example.util.SubtitleHighlightUtil
import java.util.Locale

private enum class SubtitleStudioTab {
    EDIT,
    HIGHLIGHT
}

private val StudioHighlightGold = Color(0xFFFFD54F)
private val StudioHighlightTint = Color(0xFF4A3D17)
private val StudioBackground = Color(0xFF0E1117)
private val StudioSheetSurface = Color(0xFF161B24)
private val StudioActiveRow = Color(0xFF283140)
private val StudioChipBg = Color(0xFF262D3A)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KrypticSubtitleStudio(
    project: EditorProject,
    trackPlayers: Map<String, ExoPlayer>,
    playheadMs: Long,
    isPlaying: Boolean,
    onTogglePlay: () -> Unit,
    onSeek: (Long) -> Unit,
    onApplyChanges: (List<EditorTextOverlay>) -> Unit,
    onOpenStyleForCue: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val initialSubs = remember(project.id) {
        project.textOverlays
            .filter { it.isSubtitle }
            .sortedBy { it.startMs }
    }
    var draftSubs by remember(project.id) { mutableStateOf(initialSubs) }
    val localUndo = remember { mutableStateListOf<List<EditorTextOverlay>>() }
    val localRedo = remember { mutableStateListOf<List<EditorTextOverlay>>() }
    val hasUnsavedEdits = remember(draftSubs, initialSubs) { draftSubs != initialSubs }

    var activeTab by remember { mutableStateOf(SubtitleStudioTab.EDIT) }
    var isPreviewExpanded by remember { mutableStateOf(false) }
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showDiscardDialog by remember { mutableStateOf(false) }
    var pendingStyleCueId by remember { mutableStateOf<String?>(null) }
    var lastTextUndoCueId by remember { mutableStateOf<String?>(null) }

    val requestClose: () -> Unit = {
        if (hasUnsavedEdits) {
            showDiscardDialog = true
        } else {
            onDismiss()
        }
    }

    BackHandler(onBack = requestClose)

    val primaryVideoTrackId = project.videoTracks.firstOrNull()?.id
    val previewPlayer = primaryVideoTrackId?.let { trackPlayers[it] }

    // Exact active cue for preview overlay so captions clear during silent gaps
    val activeCue = remember(draftSubs, playheadMs) {
        draftSubs.firstOrNull { playheadMs >= it.startMs && playheadMs < it.endMs }
    }
    // Focused cue for list highlighting, scrolling, and styling even when playhead sits in a pause
    val focusedCue = remember(draftSubs, playheadMs, activeCue) {
        activeCue
            ?: draftSubs.lastOrNull { playheadMs >= it.startMs }
            ?: draftSubs.firstOrNull()
    }
    val focusedCueIndex = remember(draftSubs, focusedCue?.id) {
        draftSubs.indexOfFirst { it.id == focusedCue?.id }.coerceAtLeast(0)
    }

    val listState = rememberLazyListState()
    LaunchedEffect(focusedCueIndex, isPlaying) {
        if (isPlaying && draftSubs.isNotEmpty() && focusedCueIndex in draftSubs.indices) {
            listState.animateScrollToItem((focusedCueIndex - 1).coerceAtLeast(0))
        }
    }

    fun mutateDraft(transform: (List<EditorTextOverlay>) -> List<EditorTextOverlay>) {
        lastTextUndoCueId = null
        localUndo.add(draftSubs)
        if (localUndo.size > 40) localUndo.removeAt(0)
        localRedo.clear()
        draftSubs = transform(draftSubs)
    }

    fun undoDraft() {
        if (localUndo.isNotEmpty()) {
            localRedo.add(draftSubs)
            draftSubs = localUndo.removeAt(localUndo.lastIndex)
        }
    }

    fun redoDraft() {
        if (localRedo.isNotEmpty()) {
            localUndo.add(draftSubs)
            draftSubs = localRedo.removeAt(localRedo.lastIndex)
        }
    }

    val aspectRatio = remember(project.aspectRatio) {
        project.aspectRatio.ratio ?: (16f / 9f)
    }

    val speakerCount = remember(draftSubs) {
        draftSubs.map { it.speakerId.coerceIn(1, 6) }.distinct().size.coerceAtLeast(1)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(StudioBackground)
            .statusBarsPadding()
            .navigationBarsPadding()
            .testTag("subtitle_studio_screen")
    ) {
        // Top X / Title / Check bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(
                onClick = requestClose,
                modifier = Modifier.testTag("subtitle_studio_close")
            ) {
                Icon(Icons.Rounded.Close, contentDescription = "Close without saving", tint = Color.White)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "Subtitles",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = Color.White
                )
                if (draftSubs.isNotEmpty()) {
                    val spkLabel = if (speakerCount > 1) " · $speakerCount speakers" else ""
                    Text(
                        text = "${draftSubs.size} cues$spkLabel",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.62f)
                    )
                }
            }
            IconButton(
                onClick = { onApplyChanges(draftSubs.filter { it.text.isNotBlank() }) },
                modifier = Modifier.testTag("subtitle_studio_save")
            ) {
                Icon(Icons.Rounded.Check, contentDescription = "Save subtitle changes", tint = Color.White)
            }
        }

        // Live preview video with yellow-boxed active subtitle overlay
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .weight(if (isPreviewExpanded) 0.72f else 0.40f)
                .padding(horizontal = 16.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center
        ) {
            val previewMod = if (maxWidth / maxHeight.coerceAtLeast(1.dp) > aspectRatio) {
                Modifier
                    .fillMaxHeight()
                    .aspectRatio(aspectRatio)
            } else {
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(aspectRatio)
            }
            Box(
                modifier = previewMod
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.Black),
                contentAlignment = Alignment.Center
            ) {
                if (previewPlayer != null) {
                    var studioPlayerView by remember { mutableStateOf<PlayerView?>(null) }
                    DisposableEffect(previewPlayer) {
                        onDispose {
                            studioPlayerView?.player = null
                        }
                    }
                    AndroidView(
                        factory = { ctx ->
                            (LayoutInflater.from(ctx).inflate(R.layout.editor_player_view, null, false) as PlayerView).apply {
                                useController = false
                                player = previewPlayer
                                studioPlayerView = this
                            }
                        },
                        update = { view ->
                            studioPlayerView = view
                            if (view.player != previewPlayer) view.player = previewPlayer
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }

                // Live yellow-boxed subtitle with gold word highlighting
                activeCue?.takeIf { it.text.isNotBlank() }?.let { cue ->
                    val fontFamily = remember(cue.fontKey) { EditorFonts.composeFontFamily(cue.fontKey) }
                    val annotated = remember(cue.text, cue.highlightedWordIndices, cue.highlightColorHex) {
                        val hlColor = Color(cue.highlightColorHex)
                        val spans = SubtitleHighlightUtil.extractWordSpans(cue.text)
                        buildAnnotatedString {
                            append(cue.text)
                            spans.forEach { ws ->
                                if (ws.index in cue.highlightedWordIndices) {
                                    addStyle(SpanStyle(color = hlColor), ws.start, ws.end)
                                }
                            }
                        }
                    }
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 12.dp, vertical = 22.dp)
                            .border(1.5.dp, StudioHighlightGold, RoundedCornerShape(4.dp))
                            .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(4.dp))
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = annotated,
                            fontFamily = fontFamily,
                            color = Color(cue.colorHex),
                            fontSize = if (isPreviewExpanded) 18.sp else 13.sp,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                            lineHeight = if (isPreviewExpanded) 21.sp else 16.sp
                        )
                    }
                }
            }
        }

        // Play / Expand / Undo / Redo control strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(
                onClick = onTogglePlay,
                modifier = Modifier.testTag("subtitle_studio_play_toggle")
            ) {
                Icon(
                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (isPlaying) "Pause preview" else "Play preview",
                    tint = Color.White,
                    modifier = Modifier.size(26.dp)
                )
            }
            IconButton(
                onClick = { isPreviewExpanded = !isPreviewExpanded },
                modifier = Modifier.testTag("subtitle_studio_expand_preview")
            ) {
                Icon(
                    imageVector = if (isPreviewExpanded) Icons.Rounded.CloseFullscreen else Icons.Rounded.OpenInFull,
                    contentDescription = if (isPreviewExpanded) "Collapse preview" else "Expand preview",
                    tint = Color.White.copy(alpha = 0.85f),
                    modifier = Modifier.size(20.dp)
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = { undoDraft() },
                    enabled = localUndo.isNotEmpty(),
                    modifier = Modifier.testTag("subtitle_studio_undo")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Undo,
                        contentDescription = "Undo",
                        tint = if (localUndo.isNotEmpty()) Color.White else Color.White.copy(alpha = 0.3f)
                    )
                }
                IconButton(
                    onClick = { redoDraft() },
                    enabled = localRedo.isNotEmpty(),
                    modifier = Modifier.testTag("subtitle_studio_redo")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Redo,
                        contentDescription = "Redo",
                        tint = if (localRedo.isNotEmpty()) Color.White else Color.White.copy(alpha = 0.3f)
                    )
                }
            }
        }

        // Scrollable Transcript / Highlight drawer
        Surface(
            color = StudioSheetSurface,
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
            modifier = Modifier
                .fillMaxWidth()
                .weight(if (isPreviewExpanded) 0.28f else 0.60f)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp, bottom = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .width(36.dp)
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.25f))
                    )
                }

                if (draftSubs.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "No subtitles yet. Use Subtitles → Generate using AI or Import SRT to populate this studio.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.6f),
                            textAlign = TextAlign.Center
                        )
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    ) {
                        itemsIndexed(
                            items = draftSubs,
                            key = { _, item -> item.id }
                        ) { index, cue ->
                            val isActive = cue.id == focusedCue?.id
                            if (activeTab == SubtitleStudioTab.EDIT) {
                                TranscriptEditRow(
                                    cue = cue,
                                    isActive = isActive,
                                    onSeek = { onSeek(cue.startMs) },
                                    onTextChange = { newText ->
                                        if (lastTextUndoCueId != cue.id) {
                                            localUndo.add(draftSubs)
                                            if (localUndo.size > 40) localUndo.removeAt(0)
                                            localRedo.clear()
                                            lastTextUndoCueId = cue.id
                                        }
                                        draftSubs = draftSubs.toMutableList().apply {
                                            this[index] = cue.copy(text = newText)
                                        }
                                    },
                                    onCycleSpeaker = {
                                        mutateDraft { list ->
                                            val nextSpeaker = if (cue.speakerId >= 4) 1 else cue.speakerId + 1
                                            val hasOtherSpeakers = list.any { it.id != cue.id && it.speakerId != nextSpeaker }
                                            val newColor = if (nextSpeaker > 1 || hasOtherSpeakers) {
                                                SrtParser.speakerColorFor(nextSpeaker)
                                            } else {
                                                0xFFFFFFFFL
                                            }
                                            list.map { item ->
                                                if (item.id == cue.id) {
                                                    item.copy(speakerId = nextSpeaker, colorHex = newColor)
                                                } else item
                                            }
                                        }
                                    },
                                    onDelete = {
                                        mutateDraft { list -> list.filterNot { it.id == cue.id } }
                                    }
                                )
                            } else {
                                WordHighlightRow(
                                    cue = cue,
                                    isActive = isActive,
                                    onSeek = { onSeek(cue.startMs) },
                                    onToggleWord = { wordIdx ->
                                        mutateDraft { list ->
                                            list.map { item ->
                                                if (item.id == cue.id) {
                                                    item.copy(
                                                        highlightedWordIndices = SubtitleHighlightUtil.toggleWordIndex(
                                                            item.highlightedWordIndices,
                                                            wordIdx
                                                        )
                                                    )
                                                } else item
                                            }
                                        }
                                    }
                                )
                            }
                        }
                    }
                }

                // Bottom Edit | Highlight segmented pill toolbar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(64.dp)
                        .background(Color(0xFF10141B))
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    IconButton(
                        onClick = {
                            val id = focusedCue?.id ?: return@IconButton
                            if (hasUnsavedEdits) {
                                pendingStyleCueId = id
                            } else {
                                onOpenStyleForCue(id)
                            }
                        },
                        enabled = focusedCue != null,
                        modifier = Modifier.testTag("subtitle_studio_style_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoFixHigh,
                            contentDescription = "Style active subtitle",
                            tint = if (focusedCue != null) Color.White else Color.White.copy(alpha = 0.3f)
                        )
                    }

                    // Center segmented toggle: Edit | Highlight
                    Surface(
                        color = Color(0xFF1F2633),
                        shape = CircleShape,
                        modifier = Modifier.height(48.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            listOf(
                                SubtitleStudioTab.EDIT to "Edit",
                                SubtitleStudioTab.HIGHLIGHT to "Highlight"
                            ).forEach { (tab, label) ->
                                val selected = activeTab == tab
                                Box(
                                    modifier = Modifier
                                        .width(108.dp)
                                        .fillMaxHeight()
                                        .clip(CircleShape)
                                        .background(if (selected) Color.White else Color.Transparent)
                                        .clickable { activeTab = tab }
                                        .testTag("subtitle_studio_tab_${label.lowercase(Locale.US)}"),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelLarge.copy(
                                            fontWeight = FontWeight.Bold
                                        ),
                                        color = if (selected) Color.Black else Color.White.copy(alpha = 0.85f)
                                    )
                                }
                            }
                        }
                    }

                    Box {
                        IconButton(
                            onClick = { showOverflowMenu = true },
                            modifier = Modifier.testTag("subtitle_studio_more_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MoreHoriz,
                                contentDescription = "More subtitle actions",
                                tint = Color.White
                            )
                        }
                        DropdownMenu(
                            expanded = showOverflowMenu,
                            onDismissRequest = { showOverflowMenu = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("Clear all highlights") },
                                onClick = {
                                    showOverflowMenu = false
                                    mutateDraft { list ->
                                        list.map { it.copy(highlightedWordIndices = emptySet()) }
                                    }
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Reset all to Speaker 1") },
                                onClick = {
                                    showOverflowMenu = false
                                    mutateDraft { list ->
                                        list.map { it.copy(speakerId = 1, colorHex = 0xFFFFFFFFL) }
                                    }
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Jump to start") },
                                onClick = {
                                    showOverflowMenu = false
                                    onSeek(0L)
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showDiscardDialog) {
        AlertDialog(
            onDismissRequest = { showDiscardDialog = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            title = { Text("Discard subtitle edits?") },
            text = { Text("You have unsaved subtitle changes. Closing now will discard them.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDiscardDialog = false
                        onDismiss()
                    }
                ) {
                    Text("Discard", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardDialog = false }) {
                    Text("Keep Editing")
                }
            }
        )
    }

    pendingStyleCueId?.let { cueId ->
        AlertDialog(
            onDismissRequest = { pendingStyleCueId = null },
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            title = { Text("Save before styling?") },
            text = { Text("Save your subtitle edits before opening the style panel for this cue?") },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingStyleCueId = null
                        onApplyChanges(draftSubs.filter { it.text.isNotBlank() })
                        onOpenStyleForCue(cueId)
                    }
                ) {
                    Text("Save & Style")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingStyleCueId = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun TranscriptEditRow(
    cue: EditorTextOverlay,
    isActive: Boolean,
    onSeek: () -> Unit,
    onTextChange: (String) -> Unit,
    onCycleSpeaker: () -> Unit,
    onDelete: () -> Unit
) {
    val spkColor = Color(SrtParser.speakerColorFor(cue.speakerId))
    Surface(
        color = if (isActive) StudioActiveRow else Color.Transparent,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSeek)
            .testTag("subtitle_edit_row_${cue.id}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.width(54.dp)
            ) {
                Text(
                    text = formatCueTimestamp(cue.startMs),
                    style = KrypticMonoStyle.copy(fontSize = 11.sp),
                    color = if (isActive) StudioHighlightGold else Color.White.copy(alpha = 0.5f)
                )
                Surface(
                    color = spkColor.copy(alpha = 0.16f),
                    shape = CircleShape,
                    border = BorderStroke(1.dp, spkColor.copy(alpha = 0.65f)),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .heightIn(min = 32.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onCycleSpeaker)
                        .testTag("subtitle_speaker_badge_${cue.id}")
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "S${cue.speakerId}",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = spkColor
                        )
                    }
                }
            }

            BasicTextField(
                value = cue.text,
                onValueChange = onTextChange,
                textStyle = TextStyle(
                    color = Color.White,
                    fontSize = 15.sp,
                    lineHeight = 21.sp,
                    fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal
                ),
                cursorBrush = SolidColor(StudioHighlightGold),
                modifier = Modifier
                    .weight(1f)
                    .padding(top = 1.dp)
                    .testTag("subtitle_edit_field_${cue.id}")
            )

            if (isActive) {
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.testTag("subtitle_delete_cue_${cue.id}")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "Delete subtitle cue",
                        tint = Color.White.copy(alpha = 0.6f),
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WordHighlightRow(
    cue: EditorTextOverlay,
    isActive: Boolean,
    onSeek: () -> Unit,
    onToggleWord: (Int) -> Unit
) {
    val wordSpans = remember(cue.text) { SubtitleHighlightUtil.extractWordSpans(cue.text) }
    Surface(
        color = if (isActive) StudioActiveRow else Color.Transparent,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSeek)
            .testTag("subtitle_highlight_row_${cue.id}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = formatCueTimestamp(cue.startMs),
                style = KrypticMonoStyle.copy(fontSize = 11.sp),
                color = if (isActive) StudioHighlightGold else Color.White.copy(alpha = 0.5f),
                modifier = Modifier
                    .width(50.dp)
                    .padding(top = 12.dp)
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
                modifier = Modifier.weight(1f)
            ) {
                wordSpans.forEach { ws ->
                    val highlighted = ws.index in cue.highlightedWordIndices
                    Surface(
                        color = if (highlighted) StudioHighlightTint else StudioChipBg,
                        shape = CircleShape,
                        border = if (highlighted) BorderStroke(1.dp, StudioHighlightGold.copy(alpha = 0.75f)) else null,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .heightIn(min = 40.dp)
                            .clip(CircleShape)
                            .clickable { onToggleWord(ws.index) }
                            .testTag("subtitle_word_chip_${cue.id}_${ws.index}")
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = ws.word,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = if (highlighted) FontWeight.Bold else FontWeight.Medium
                                ),
                                color = if (highlighted) StudioHighlightGold else Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun formatCueTimestamp(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L) / 1000L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return String.format(Locale.US, "%02d:%02d", mins, secs)
}

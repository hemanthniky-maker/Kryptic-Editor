package com.example

import android.app.Application
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.data.AiDirectorService
import com.example.data.AiPlanValidator
import com.example.data.AiToolExecutor
import com.example.data.EditorExporter
import com.example.data.EditorStorage
import com.example.model.AiMediaAnalysis
import com.example.model.AiMediaClipDigest
import com.example.model.AnimatableProperty
import com.example.model.AspectRatioPreset
import com.example.model.EasingType
import com.example.model.EditorAudioTrack
import com.example.model.EditorClip
import com.example.model.EditorExportSettings
import com.example.model.EditorProject
import com.example.model.EditorSheetType
import com.example.model.EditorTextOverlay
import com.example.model.EditorTrack
import com.example.model.EditorTrackType
import com.example.model.ExportResolution
import com.example.model.Keyframe
import com.example.model.TextAnimationStyle
import com.example.ui.EditorViewModel
import com.example.ui.components.KrypticEditorExpandedToolSheet
import com.example.ui.components.KrypticEditorTimeline
import com.example.ui.theme.KrypticDysmantleTheme
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AuditFixesRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
    }

    private fun drainMain() {
        repeat(6) {
            Thread.sleep(20)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun openProject(project: EditorProject): EditorViewModel {
        runBlocking { EditorStorage.saveDraft(app, project) }
        val vm = EditorViewModel(app)
        vm.openDraft(project.id)
        drainMain()
        assertNotNull(vm.uiState.value.project)
        return vm
    }

    private fun sampleProject(withClips: Boolean = true): EditorProject {
        val f1 = File(app.cacheDir, "audit_c1.mp4").apply { writeText("stub1") }
        val f2 = File(app.cacheDir, "audit_a1.mp3").apply { writeText("stub_a1") }
        val tracks = listOf(
            EditorTrack(id = "v1", type = EditorTrackType.VIDEO, name = "V1", orderIndex = 0),
            EditorTrack(id = "a1", type = EditorTrackType.AUDIO, name = "A1", orderIndex = 0),
            EditorTrack(id = "t1", type = EditorTrackType.TEXT, name = "T1", orderIndex = 0),
            EditorTrack(id = EditorTextOverlay.DEFAULT_SUBTITLE_TRACK_ID, type = EditorTrackType.TEXT, name = "SUB", orderIndex = 1)
        )
        val clips = if (withClips) {
            listOf(
                EditorClip(
                    id = "c1",
                    trackId = "v1",
                    timelineStartMs = 3_000L,
                    sourceUriString = "file://${f1.absolutePath}",
                    cachePath = f1.absolutePath,
                    displayName = "clip1.mp4",
                    sourceDurationMs = 5_000L,
                    trimStartMs = 0L,
                    trimEndMs = 5_000L,
                    hasAudio = true
                )
            )
        } else {
            emptyList()
        }
        val audioTracks = listOf(
            EditorAudioTrack(
                id = "aud1",
                trackId = "a1",
                sourceUriString = "file://${f2.absolutePath}",
                cachePath = f2.absolutePath,
                displayName = "bgm.mp3",
                startOffsetMs = 4_000L,
                durationMs = 8_000L,
                trimStartMs = 0L,
                trimEndMs = 8_000L
            )
        )
        val textOverlays = listOf(
            EditorTextOverlay(
                id = "txt1",
                trackId = "t1",
                text = "Title Card",
                startMs = 5_000L,
                endMs = 8_000L,
                isSubtitle = false
            ),
            EditorTextOverlay(
                id = "sub1",
                trackId = EditorTextOverlay.DEFAULT_SUBTITLE_TRACK_ID,
                text = "Hello world",
                startMs = 1_000L,
                endMs = 2_500L,
                isSubtitle = true,
                speakerId = 1
            ),
            EditorTextOverlay(
                id = "sub2",
                trackId = EditorTextOverlay.DEFAULT_SUBTITLE_TRACK_ID,
                text = "Second cue",
                startMs = 2_600L,
                endMs = 4_000L,
                isSubtitle = true,
                speakerId = 2
            )
        )
        return EditorProject(
            id = "audit_proj_${System.nanoTime()}",
            title = "Audit Test",
            aspectRatio = AspectRatioPreset.R_9_16,
            tracks = tracks,
            clips = clips,
            audioTracks = audioTracks,
            textOverlays = textOverlays
        ).ensureTracksAndClamp()
    }

    @Test
    fun `zero-clip projects allow deleting last clip, compute export dimensions, and run clearLeadingSpace`() {
        val vm = openProject(sampleProject(withClips = true))
        assertEquals(1, vm.uiState.value.project!!.clips.size)

        // Delete the only video clip -> should succeed leaving 0 clips!
        vm.deleteClipById("c1")
        val afterDelete = vm.uiState.value.project!!
        assertEquals(0, afterDelete.clips.size)
        assertTrue(afterDelete.textOverlays.isNotEmpty())
        assertTrue(afterDelete.audioTracks.isNotEmpty())

        // Exporter must still estimate valid 9:16 dimensions with 0 video clips
        val dims = EditorExporter.estimateOutputDimensions(
            afterDelete,
            EditorExportSettings(resolution = ExportResolution.FHD_1080)
        )
        assertEquals(1080 to 1920, dims)

        // Clear leading space on audio track (4_000ms -> 0ms) without moving texts
        vm.clearLeadingSpace("a1", rippleAllTracks = false)
        assertEquals(0L, vm.uiState.value.project!!.audioTracks.single().startOffsetMs)
        assertEquals(5_000L, vm.uiState.value.project!!.textOverlays.first { it.id == "txt1" }.startMs)

        // Undo restores audio position
        vm.undo()
        assertEquals(4_000L, vm.uiState.value.project!!.audioTracks.single().startOffsetMs)

        // Ripple clear leading space on t1 (earliest item on t1 is 5_000ms -> pulls audio by same delta clamped)
        vm.clearLeadingSpace("t1", rippleAllTracks = true)
        assertEquals(0L, vm.uiState.value.project!!.textOverlays.first { it.id == "txt1" }.startMs)
        assertEquals(0L, vm.uiState.value.project!!.audioTracks.single().startOffsetMs)
    }

    @Test
    fun `multi-select mode selects across tracks and moves all selected items synchronously`() {
        val vm = openProject(sampleProject(withClips = true))
        vm.toggleMultiSelectMode()
        assertTrue(vm.uiState.value.isMultiSelectMode)

        vm.tapTimelineItem(EditorTrackType.VIDEO, "c1", allowMultiSelect = true)
        vm.tapTimelineItem(EditorTrackType.AUDIO, "aud1", allowMultiSelect = true)
        vm.tapTimelineItem(EditorTrackType.TEXT, "txt1", allowMultiSelect = true)

        val keys = vm.uiState.value.selectedTimelineKeys
        assertEquals(3, keys.size)

        // Drag all 3 forward by +1000ms
        vm.moveSelectedTimelineItems(keys, deltaMs = 1_000L, recordUndo = true)
        val moved = vm.uiState.value.project!!
        assertEquals(4_000L, moved.clips.single().timelineStartMs)
        assertEquals(5_000L, moved.audioTracks.single().startOffsetMs)
        assertEquals(6_000L, moved.textOverlays.first { it.id == "txt1" }.startMs)
        assertEquals(9_000L, moved.textOverlays.first { it.id == "txt1" }.endMs)

        // Undo reverts all 3 atomically
        vm.undo()
        val reverted = vm.uiState.value.project!!
        assertEquals(3_000L, reverted.clips.single().timelineStartMs)
        assertEquals(4_000L, reverted.audioTracks.single().startOffsetMs)
        assertEquals(5_000L, reverted.textOverlays.first { it.id == "txt1" }.startMs)
    }

    @Test
    fun `undo and redo work seamlessly on zero-clip timelines`() {
        val vm = openProject(sampleProject(withClips = false))
        assertEquals(0, vm.uiState.value.project!!.clips.size)

        vm.updateTextOverlay("sub1", recordUndo = true) { it.copy(text = "Updated by user") }
        assertTrue(vm.uiState.value.canUndo)
        vm.undo()
        assertEquals("Hello world", vm.uiState.value.project!!.textOverlays.first { it.id == "sub1" }.text)
        vm.redo()
        assertEquals("Updated by user", vm.uiState.value.project!!.textOverlays.first { it.id == "sub1" }.text)
    }

    @Test
    fun `ai snapshot includes indexed subtitle cues, copilot history prompt, and 28-op enum schema`() {
        val proj = sampleProject(withClips = true)
        val snapshot = AiToolExecutor.buildTimelineSnapshotSummary(
            project = proj,
            clipDigests = listOf(
                AiMediaClipDigest(
                    clipId = "c1",
                    displayName = "clip1.mp4",
                    timelineStartSec = 3.0,
                    timelineEndSec = 8.0,
                    durationSec = 5.0,
                    hasAudio = true,
                    rmsDbfs = -16.5,
                    firstSpeechSec = 0.4,
                    isDialogueClip = true,
                    faceCount = 1,
                    primaryFaceX = 0.48f,
                    primaryFaceY = 0.35f,
                    shotSummary = "medium close-up",
                    transcriptSnippet = "Hello world"
                )
            )
        )
        assertTrue(snapshot.contains("SUBTITLE CUES (use edit_subtitle cueIndex):"))
        assertTrue(snapshot.contains("[0] id=sub1"))
        assertTrue(snapshot.contains("[1] id=sub2"))
        assertTrue(snapshot.contains("S2"))

        val analysis = AiMediaAnalysis(
            durationSec = 5.0,
            width = 1080,
            height = 1920,
            hasAudio = true,
            silenceRanges = emptyList(),
            speechRanges = emptyList(),
            beatTimestampsSec = emptyList(),
            faceSamples = emptyList(),
            copilotHistory = listOf("Make subtitles bold pop -> Applied Pop animation"),
            timelineSnapshotSummary = snapshot,
            isTimelineEdited = true
        )
        val prompt = AiDirectorService.buildUserPrompt(
            userPrompt = "Fix subtitle cue 2 typo",
            analysis = analysis,
            hasBackgroundMusic = false,
            includeSpeechTranscript = false
        )
        assertTrue(prompt.contains("PREVIOUS AI EDIT TURNS"))
        assertTrue(prompt.contains("Make subtitles bold pop"))
        assertTrue(prompt.contains("SUBTITLE CUES"))

        val schema = AiDirectorService.buildResponseSchema()
        val props = schema["properties"]!!.jsonObject
        val opEnum = props["operations"]!!.jsonObject["items"]!!.jsonObject["properties"]!!
            .jsonObject["op"]!!.jsonObject["enum"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(AiPlanValidator.supportedOps.size, opEnum.size)
        assertTrue(opEnum.containsAll(listOf("edit_subtitle", "reverse_clip", "add_keyframe", "delete_clip")))

        val animEnum = props["captionAnimation"]!!.jsonObject["enum"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertTrue(animEnum.contains("slide_down"))
        assertTrue(animEnum.contains("zoom_out"))
    }

    @Test
    fun `text animation UI and FFmpeg export parity emit scale, slide, and alpha expressions`() {
        val popOv = EditorTextOverlay(
            id = "pop_sub",
            text = "Pop caption",
            startMs = 1_000L,
            endMs = 4_000L,
            animationStyle = TextAnimationStyle.POP,
            scale = 1.2f
        )
        val popSpec = EditorExporter.buildTextOverlayFilterSpec(popOv, 10_000L)
        assertTrue(popSpec.preFilterSteps.any { it.startsWith("scale=") && it.contains("eval=frame") })
        assertTrue(popSpec.preFilterSteps.any { it.startsWith("geq=") })
        assertTrue(popSpec.overlayXExpr.contains("(W-w)/2"))

        val slideDownOv = EditorTextOverlay(
            id = "sd_sub",
            text = "Slide down caption",
            startMs = 500L,
            endMs = 3_000L,
            animationStyle = TextAnimationStyle.SLIDE_DOWN
        )
        val sdSpec = EditorExporter.buildTextOverlayFilterSpec(slideDownOv, 10_000L)
        assertTrue(sdSpec.overlayYExpr.contains("-H*0.045*pow(max(0,1-(t-0.500)/0.20),2)"))

        val zoomOutOv = EditorTextOverlay(
            id = "zo_sub",
            text = "Zoom settle",
            startMs = 0L,
            endMs = 3_000L,
            animationStyle = TextAnimationStyle.ZOOM_OUT
        )
        val zoSpec = EditorExporter.buildTextOverlayFilterSpec(zoomOutOv, 10_000L)
        assertTrue(zoSpec.preFilterSteps.any { it.contains("1.28-0.28*") })

        // Test Compose Animate tab in Expanded Sheet + Apply All animation parity in ViewModel
        val vm = openProject(sampleProject(withClips = true))
        vm.selectTextOverlay("sub1")
        var currentSub = vm.uiState.value.project!!.textOverlays.first { it.id == "sub1" }

        composeRule.setContent {
            KrypticDysmantleTheme(darkTheme = true) {
                KrypticEditorExpandedToolSheet(
                    sheet = EditorSheetType.TEXT_STYLE,
                    subTabIndex = 3, // Animate tab
                    onSelectSubTab = {},
                    project = vm.uiState.value.project!!,
                    activeClip = null,
                    activeAudioClip = null,
                    activeText = currentSub,
                    reversingClipIds = emptySet(),
                    onDone = {},
                    onCommitContinuousEdit = {},
                    onEditTextRequest = {},
                    onTrimActive = { _, _ -> },
                    onResetClipTrim = {},
                    onSetImageDuration = { _, _ -> },
                    onSetSpeed = { _, _ -> },
                    onToggleReverse = {},
                    onSetFades = { _, _ -> },
                    onApplyPreset = {},
                    onUpdateGrade = { grade -> grade },
                    onApplyGradeToAllClips = {},
                    onUpdateActiveClipTransform = { _, _ -> },
                    onResetActiveClipTransform = {},
                    onResetActiveTextTransform = {},
                    onResetTextStyle = { vm.resetActiveTextStyle() },
                    onRotate90 = {},
                    onFlipH = {},
                    onFlipV = {},
                    onSetOpacity = {},
                    onApplyStyleToAllSubtitles = { srcId -> vm.applyStyleToAllSubtitles(srcId) },
                    onUpdateText = { id, rec, tr ->
                        vm.updateTextOverlay(id, rec, tr)
                        currentSub = vm.uiState.value.project!!.textOverlays.first { it.id == id }
                    },
                    onSetClipVolume = {},
                    onToggleClipMute = {},
                    onTrimAudioClip = { _, _, _ -> },
                    onUpdateAudioTrack = { _, _, _ -> },
                    onToggleAudioTrackMute = {}
                )
            }
        }

        composeRule.onNodeWithTag("text_anim_slide_down").performScrollTo().performClick()
        assertEquals(
            TextAnimationStyle.SLIDE_DOWN,
            vm.uiState.value.project!!.textOverlays.first { it.id == "sub1" }.animationStyle
        )

        composeRule.onNodeWithTag("text_motion_fade_io").performScrollTo().performClick()
        assertEquals(
            4,
            vm.uiState.value.project!!.textOverlays.first { it.id == "sub1" }.keyframes[AnimatableProperty.OPACITY]?.size
        )

        // Apply style to all subtitles must propagate both animationStyle and keyframe opacity fade!
        vm.applyStyleToAllSubtitles("sub1")
        val sub2 = vm.uiState.value.project!!.textOverlays.first { it.id == "sub2" }
        assertEquals(TextAnimationStyle.SLIDE_DOWN, sub2.animationStyle)
        assertFalse(sub2.keyframes[AnimatableProperty.OPACITY].isNullOrEmpty())
    }

    @Test
    fun `timeline renders Premiere stacked keyframe headers, leading gap pill, and front playhead`() {
        val proj = sampleProject(withClips = true).let { base ->
            base.copy(
                clips = base.clips.map { c ->
                    c.copy(
                        keyframes = mapOf(
                            AnimatableProperty.SCALE to listOf(
                                Keyframe(timeOffsetSec = 0.2, value = 1.0f, easing = EasingType.LINEAR)
                            ),
                            AnimatableProperty.ROTATION to listOf(
                                Keyframe(timeOffsetSec = 1.0, value = 15f, easing = EasingType.EASE_IN_OUT)
                            )
                        )
                    )
                }
            )
        }
        var clearedTrack: String? = null

        composeRule.setContent {
            KrypticDysmantleTheme(darkTheme = true) {
                KrypticEditorTimeline(
                    project = proj,
                    activeClipId = "c1",
                    activeAudioClipId = null,
                    activeTextId = null,
                    playheadMs = 1_500L,
                    zoomPxPerSec = 90f,
                    snapEnabled = true,
                    isPlaying = false,
                    filmstrips = emptyMap(),
                    waveforms = emptyMap(),
                    timelineHeightDp = 420.dp,
                    onSeek = {},
                    onSelectClip = {},
                    onSelectAudioClip = {},
                    onSelectText = {},
                    onClearAllSelection = {},
                    onUnlinkClip = {},
                    onUnlinkAudio = {},
                    onTrimClipByDelta = { _, _, _ -> },
                    onResetClipTrim = {},
                    onSplitAtPlayhead = {},
                    onDuplicateClip = {},
                    onToggleClipMute = {},
                    onDeleteClip = {},
                    onMoveVideoClip = { _, _, _ -> },
                    onTrimAudioClipByDelta = { _, _, _ -> },
                    onResetAudioClipTrim = {},
                    onDuplicateAudioClip = {},
                    onToggleAudioTrackMute = {},
                    onDeleteAudioTrack = {},
                    onMoveAudioClip = { _, _, _ -> },
                    onTrimTextByDelta = { _, _, _ -> },
                    onUpdateText = { _, _, _ -> },
                    onDuplicateText = {},
                    onDeleteText = {},
                    onMoveTextOverlay = { _, _, _, _ -> },
                    onCommitContinuousEdit = {},
                    onAddTrack = {},
                    onRemoveTrack = {},
                    onToggleTrackVisibility = {},
                    onToggleTrackMute = {},
                    onToggleTrackLock = {},
                    onZoomChange = {},
                    onClearLeadingSpace = { trackId, _ -> clearedTrack = trackId }
                )
            }
        }

        // Stacked Premiere headers show primary channel (unified tag) + Rot channel for active clip c1
        composeRule.onNodeWithTag("timeline_kf_header_unified").assertIsDisplayed()
        composeRule.onNodeWithTag("timeline_kf_header_rotation").assertIsDisplayed()
        // Show all channels toggle reveals Position X/Y/Opacity channels too
        composeRule.onNodeWithTag("timeline_kf_show_all_channels").performClick()
        composeRule.onNodeWithTag("timeline_kf_header_position_x").assertExists()
        // Leading space overlay on V1 track is rendered
        composeRule.onNodeWithTag("timeline_leading_gap_v1").assertIsDisplayed()
        // Track header settings menu offers "Clear leading space" for V1 and triggers callback cleanly
        composeRule.onNodeWithTag("track_header_v1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("track_menu_clear_leading_v1").performClick()
        assertEquals("v1", clearedTrack)
    }
}

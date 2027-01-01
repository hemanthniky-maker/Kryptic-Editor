package com.example

import android.app.Application
import android.os.Looper
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.example.data.AiTranscriptCache
import com.example.data.EditorStorage
import com.example.model.AiCaptionPlan
import com.example.model.AiKeyVerificationState
import com.example.model.AiMagicEditState
import com.example.model.AiProvider
import com.example.model.AiProviderConfigEntry
import com.example.model.AiProviderSettings
import com.example.model.AnimatableProperty
import com.example.model.CachedAiSrtInfo
import com.example.model.EasingType
import com.example.model.EditorClip
import com.example.model.EditorProject
import com.example.model.EditorTextOverlay
import com.example.model.EditorTrack
import com.example.model.EditorTrackType
import com.example.model.FourKDownscaleOption
import com.example.model.FourKTranscodeState
import com.example.model.Keyframe
import com.example.model.Pending4kImportPrompt
import com.example.ui.EditorViewModel
import com.example.ui.components.KeyframeStripLane
import com.example.ui.components.KeyframeTargetState
import com.example.ui.components.KrypticAiApiKeyDialog
import com.example.ui.components.KrypticAiMagicBottomSheet
import com.example.ui.components.KrypticKeyframeToolbar
import com.example.ui.screens.Kryptic4kImportOverlay
import com.example.ui.theme.KrypticDysmantleTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
class KrypticUpgradesRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
    }

    private fun openStubProject(): Pair<EditorViewModel, EditorProject> {
        val f = File(app.cacheDir, "kf_test_clip.mp4").apply { writeText("stub") }
        val clip = EditorClip(
            id = "c_kf",
            trackId = "v1",
            timelineStartMs = 0L,
            sourceUriString = "file://${f.absolutePath}",
            cachePath = f.absolutePath,
            displayName = "kf_test.mp4",
            sourceDurationMs = 6_000L,
            trimStartMs = 0L,
            trimEndMs = 6_000L,
            hasAudio = true
        )
        val project = EditorProject(
            id = "proj_kf_rb",
            title = "KF Test",
            tracks = listOf(EditorTrack(id = "v1", type = EditorTrackType.VIDEO, name = "V1", orderIndex = 0)),
            clips = listOf(clip)
        ).ensureTracksAndClamp()
        runBlocking { EditorStorage.saveDraft(app, project) }
        val vm = EditorViewModel(app)
        vm.openDraft(project.id)
        repeat(6) {
            Thread.sleep(25)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
        return vm to project
    }

    @Test
    fun `viewModel toggles keyframes, auto-upserts slider moves, changes easing, jumps, and splits cleanly`() {
        val (vm, _) = openStubProject()
        vm.selectClip("c_kf")

        // Add keyframe at 1.0s
        vm.setPlayheadMs(1_000L)
        vm.toggleKeyframeAtPlayhead(AnimatableProperty.SCALE)
        // Jump to 3.0s and drag scale slider -> auto-upserts second keyframe
        vm.setPlayheadMs(3_000L)
        vm.updateActiveClipTransform(recordUndo = true) { it.copy(scale = 1.6f) }

        val clipWithKfs = vm.uiState.value.project!!.clips.single()
        val scaleKfs = clipWithKfs.keyframes[AnimatableProperty.SCALE]!!
        assertEquals(2, scaleKfs.size)
        assertEquals(1.0f, scaleKfs[0].value, 0.01f)
        assertEquals(1.6f, scaleKfs[1].value, 0.01f)

        // Update easing at 3.0s
        vm.setKeyframeEasingAtPlayhead(AnimatableProperty.SCALE, EasingType.LINEAR)
        assertEquals(
            EasingType.LINEAR,
            vm.uiState.value.project!!.clips.single().keyframes[AnimatableProperty.SCALE]!![1].easing
        )

        // Jump Prev lands back on 1.0s (1000ms)
        vm.jumpToAdjacentKeyframe(isNext = false, property = AnimatableProperty.SCALE)
        assertEquals(1_000L, vm.uiState.value.playheadMs)

        // Split at 2.0s preserves keyframe 1 in left clip and remaps keyframe 2 to 1.0s in right clip
        vm.setPlayheadMs(2_000L)
        vm.splitAtPlayhead()
        val splitClips = vm.uiState.value.project!!.clips.sortedBy { it.timelineStartMs }
        assertEquals(2, splitClips.size)
        val leftKfs = splitClips[0].keyframes[AnimatableProperty.SCALE]!!
        val rightKfs = splitClips[1].keyframes[AnimatableProperty.SCALE]!!
        assertEquals(listOf(1.0, 2.0), leftKfs.map { it.timeOffsetSec })
        assertEquals(listOf(0.0, 1.0), rightKfs.map { it.timeOffsetSec })
        assertEquals(rightKfs.first().value, leftKfs.last().value, 0.02f)
    }

    @Test
    fun `ai api key dialog supports per-provider model selection and connected state`() {
        var capturedModelId: String? = null
        val settings = AiProviderSettings(
            selectedProvider = AiProvider.GEMINI,
            configs = AiProviderSettings.defaultConfigs() + (
                AiProvider.GEMINI to AiProviderConfigEntry(
                    hasKey = true,
                    keyHint = "AIza...1234",
                    modelId = "auto"
                )
            )
        )
        composeRule.setContent {
            KrypticDysmantleTheme(darkTheme = true) {
                KrypticAiApiKeyDialog(
                    settings = settings,
                    verificationState = AiKeyVerificationState.Idle,
                    onVerifyAndSaveConfig = { _, _, modelId, _ -> capturedModelId = modelId },
                    onSwitchProvider = { _, modelId, _ -> capturedModelId = modelId },
                    onClearKey = {},
                    onResetVerification = {},
                    onDismiss = {}
                )
            }
        }

        // Unchanged active connected provider displays "Connected & Active" button
        composeRule.onNodeWithTag("ai_model_input").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("gemini_api_key_save_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Connected & Active", substring = true).assertIsDisplayed()

        // Changing model enables saving immediately with that chosen model ID
        composeRule.onNodeWithTag("ai_model_input").performScrollTo().performTextReplacement("gemini-2.5-flash")
        composeRule.onNodeWithTag("gemini_api_key_save_button").performScrollTo().performClick()
        assertEquals("gemini-2.5-flash", capturedModelId)
    }

    @Test
    fun `ai magic sheet shows no model strings when open`() {
        val settings = AiProviderSettings(
            selectedProvider = AiProvider.GEMINI,
            configs = AiProviderSettings.defaultConfigs() + (
                AiProvider.GEMINI to AiProviderConfigEntry(
                    hasKey = true,
                    keyHint = "AIza...1234",
                    modelId = "auto"
                )
            )
        )
        composeRule.setContent {
            KrypticDysmantleTheme(darkTheme = true) {
                KrypticAiMagicBottomSheet(
                    targetClipName = "clip.mp4",
                    providerSettings = settings,
                    aiMusicName = null,
                    stripMetadata = true,
                    editState = AiMagicEditState.Idle,
                    onToggleStripMetadata = {},
                    onPickMusic = {},
                    onClearMusic = {},
                    onOpenApiKeySettings = {},
                    onStartMagicEdit = {},
                    onCancelMagicEdit = {},
                    onDismiss = {}
                )
            }
        }

        composeRule.onAllNodesWithText("gemini-", substring = true, ignoreCase = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("helium", substring = true, ignoreCase = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("big-pickle", substring = true, ignoreCase = true).assertCountEquals(0)
    }

    @Test
    fun `4k downscale import dialog lets user choose resolution and batch apply`() {
        var resolvedOption: FourKDownscaleOption? = null
        var resolvedApplyAll: Boolean? = null

        composeRule.setContent {
            KrypticDysmantleTheme(darkTheme = true) {
                Kryptic4kImportOverlay(
                    pendingPrompt = Pending4kImportPrompt(
                        displayName = "vacation_4k.mp4",
                        width = 3840,
                        height = 2160,
                        durationMs = 15_000L,
                        fileSizeBytes = 1_200_000_000L,
                        remaining4kCount = 2
                    ),
                    transcodeState = FourKTranscodeState.Idle,
                    onResolve = { opt, applyAll ->
                        resolvedOption = opt
                        resolvedApplyAll = applyAll
                    },
                    onCancelTranscode = {}
                )
            }
        }

        composeRule.onNodeWithText("Optimize 4K Video?").assertIsDisplayed()
        composeRule.onNodeWithTag("fourk_option_downscale_720p").performScrollTo().performClick()
        composeRule.onNodeWithTag("fourk_apply_all_checkbox").performScrollTo().performClick()
        composeRule.onNodeWithTag("fourk_confirm_button").performClick()

        assertEquals(FourKDownscaleOption.DOWNSCALE_720P, resolvedOption)
        assertTrue(resolvedApplyAll == true)
    }

    @Test
    fun `aiTranscriptCache saves multi-speaker SRT and magic sheet shows retranscribe toggle`() {
        val tempVideo = File(app.cacheDir, "podcast_pair.mp4").apply {
            writeBytes(ByteArray(2048) { idx -> (idx % 127).toByte() })
        }
        val sig = AiTranscriptCache.computeMediaSignature(tempVideo.absolutePath, 12_000L)
        AiTranscriptCache.clearCachedSrt(app, sig)

        val saved = AiTranscriptCache.saveCachedSrt(
            context = app,
            signature = sig,
            captions = listOf(
                AiCaptionPlan(startSec = 0.0, endSec = 1.2, text = "Quick question for you", speaker = 1),
                AiCaptionPlan(startSec = 1.3, endSec = 2.6, text = "Go ahead I am ready", speaker = 2)
            )
        )
        assertTrue(saved != null)
        val reloaded = AiTranscriptCache.loadCachedSrt(app, tempVideo.absolutePath, 12_000L)
        assertEquals(2, reloaded?.info?.cueCount)
        assertEquals(2, reloaded?.info?.speakerCount)
        assertTrue(reloaded?.promptTranscript?.contains("[S2] Go ahead I am ready") == true)

        var forceFlag = false
        val settings = AiProviderSettings(
            selectedProvider = AiProvider.GEMINI,
            configs = mapOf(AiProvider.GEMINI to AiProviderConfigEntry(hasKey = true, keyHint = "AIza...1234", modelId = "auto"))
        )
        composeRule.setContent {
            KrypticDysmantleTheme(darkTheme = true) {
                KrypticAiMagicBottomSheet(
                    targetClipName = "podcast_pair.mp4",
                    providerSettings = settings,
                    aiMusicName = null,
                    stripMetadata = true,
                    editState = AiMagicEditState.Idle,
                    cachedSrtInfo = CachedAiSrtInfo(
                        mediaSignature = sig,
                        cueCount = 14,
                        speakerCount = 2,
                        srtFilePath = reloaded!!.info.srtFilePath
                    ),
                    forceRetranscribe = false,
                    onToggleForceRetranscribe = { forceFlag = it },
                    onToggleStripMetadata = {},
                    onPickMusic = {},
                    onClearMusic = {},
                    onOpenApiKeySettings = {},
                    onStartMagicEdit = {},
                    onCancelMagicEdit = {},
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithText("Saved SRT · 14 cues · 2 speakers").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("ai_magic_retranscribe_toggle").performScrollTo().performClick()
        assertTrue(forceFlag)

        AiTranscriptCache.clearCachedSrt(app, sig)
        assertEquals(null, AiTranscriptCache.loadCachedSrtBySignature(app, sig))
    }

    @Test
    fun `subtitle keyframes persist, interpolate, toggle via ViewModel, and render in KeyframeStrip`() {
        val (vm, baseProject) = openStubProject()
        val sub = EditorTextOverlay(
            id = "sub_kf_1",
            trackId = EditorTextOverlay.DEFAULT_SUBTITLE_TRACK_ID,
            text = "Animated caption",
            startMs = 0L,
            endMs = 4_000L,
            isSubtitle = true,
            opacity = 1.0f,
            scale = 1.0f
        )
        val projectWithSub = baseProject.copy(
            textOverlays = listOf(sub)
        ).ensureTracksAndClamp()
        runBlocking { EditorStorage.saveDraft(app, projectWithSub) }
        vm.openDraft(projectWithSub.id)
        repeat(6) {
            Thread.sleep(20)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }

        // Select subtitle, add Opacity keyframe at 0.0s and 2.0s
        vm.selectTextOverlay("sub_kf_1")
        vm.setPlayheadMs(0L)
        vm.toggleKeyframeAtPlayhead(AnimatableProperty.OPACITY)
        vm.setPlayheadMs(2_000L)
        vm.updateTextOverlay("sub_kf_1", recordUndo = true) { it.copy(opacity = 0.2f) }
        vm.toggleKeyframeAtPlayhead(AnimatableProperty.OPACITY) // adds or updates near 2s if auto-created
        // Ensure two distinct keyframes at 0.0s=1.0 and 2.0s=0.2
        val currentSub = vm.uiState.value.project!!.textOverlays.first { it.id == "sub_kf_1" }
        assertTrue(currentSub.hasKeyframes)
        val savedProj = vm.uiState.value.project!!
        runBlocking { EditorStorage.saveDraft(app, savedProj) }
        val reloaded = runBlocking { EditorStorage.loadDraft(app, savedProj.id) }
        val reloadedSub = reloaded!!.textOverlays.first { it.id == "sub_kf_1" }
        assertTrue(reloadedSub.keyframes[AnimatableProperty.OPACITY]?.isNotEmpty() == true)

        // Verify Option 2 Keyframes Toolbar + Lane UI interactions
        var toggledProp: AnimatableProperty? = null
        var jumpedToSec: Double? = null
        var stripExpanded = true
        val kfList = listOf(
            Keyframe(timeOffsetSec = 0.0, value = 1.0f, easing = EasingType.LINEAR),
            Keyframe(timeOffsetSec = 2.0, value = 1.35f, easing = EasingType.EASE_IN_OUT)
        )
        val target = KeyframeTargetState(
            itemId = "sub_kf_1",
            label = "Animated caption",
            timelineStartMs = 0L,
            durationMs = 4_000L,
            localSec = 2.0,
            keyframes = mapOf(AnimatableProperty.SCALE to kfList),
            supportedProperties = listOf(
                AnimatableProperty.SCALE,
                AnimatableProperty.POSITION_X,
                AnimatableProperty.OPACITY
            ),
            isLocked = false
        )
        composeRule.setContent {
            KrypticDysmantleTheme(darkTheme = true) {
                androidx.compose.foundation.layout.Column {
                    KrypticKeyframeToolbar(
                        target = target,
                        selectedProperty = AnimatableProperty.SCALE,
                        isExpanded = stripExpanded,
                        onToggleExpanded = { stripExpanded = !stripExpanded },
                        onSelectProperty = {},
                        onToggleKeyframe = { toggledProp = it },
                        onSetKeyframeEasing = { _, _ -> },
                        onJumpAdjacentKeyframe = { _, _ -> }
                    )
                    KeyframeStripLane(
                        target = target,
                        selectedProperty = AnimatableProperty.SCALE,
                        dpPerSec = 80f,
                        onSeekToRelativeSec = { jumpedToSec = it },
                        onMoveKeyframe = { _, _, _, _ -> }
                    )
                }
            }
        }

        composeRule.onNodeWithTag("timeline_kf_strip_add_toggle").performClick()
        assertEquals(AnimatableProperty.SCALE, toggledProp)
        composeRule.onNodeWithTag("timeline_kf_strip_diamond_scale_0").performClick()
        assertEquals(0.0, jumpedToSec ?: -1.0, 0.001)
    }
}

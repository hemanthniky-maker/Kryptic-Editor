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
import androidx.test.core.app.ApplicationProvider
import com.example.data.EditorStorage
import com.example.model.AiKeyVerificationState
import com.example.model.AiMagicEditState
import com.example.model.AiProvider
import com.example.model.AiProviderConfigEntry
import com.example.model.AiProviderSettings
import com.example.model.AnimatableProperty
import com.example.model.EasingType
import com.example.model.EditorClip
import com.example.model.EditorProject
import com.example.model.EditorTrack
import com.example.model.EditorTrackType
import com.example.model.FourKDownscaleOption
import com.example.model.FourKTranscodeState
import com.example.model.Pending4kImportPrompt
import com.example.ui.EditorViewModel
import com.example.ui.components.KrypticAiApiKeyDialog
import com.example.ui.components.KrypticAiMagicBottomSheet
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
        assertEquals(listOf(1.0), splitClips[0].keyframes[AnimatableProperty.SCALE]!!.map { it.timeOffsetSec })
        assertEquals(listOf(1.0), splitClips[1].keyframes[AnimatableProperty.SCALE]!!.map { it.timeOffsetSec })
    }

    @Test
    fun `ai api key dialog hides all model ids and model fields`() {
        var capturedModelId: String? = "UNSET"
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
                    onClearKey = {},
                    onResetVerification = {},
                    onDismiss = {}
                )
            }
        }

        // Model ID input and model names must NOT exist anywhere in UI
        composeRule.onAllNodesWithTag("ai_model_id_input").assertCountEquals(0)
        composeRule.onAllNodesWithText("gemini-", substring = true, ignoreCase = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("helium", substring = true, ignoreCase = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("big-pickle", substring = true, ignoreCase = true).assertCountEquals(0)

        composeRule.onNodeWithTag("gemini_api_key_save_button").performClick()
        assertEquals("", capturedModelId)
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
}

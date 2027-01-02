package com.example

import com.example.data.AiDirectorService
import com.example.data.AiToolExecutor
import com.example.model.AiEditOperation
import com.example.model.AiEditPlan
import com.example.model.EditorClip
import com.example.model.EditorProject
import com.example.model.SafeZonePreset
import com.example.util.KrypticDiagnostics
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KrypticDiagnosticsPipelineTest {

    @After
    fun tearDown() {
        KrypticDiagnostics.eventListener = null
    }

    @Test
    fun redactSecretsScrubsAllSupportedTokenFormats() {
        val sampleSecrets = listOf(
            "oc_1234567890abcdef123456",
            "sk-1234567890abcdef123456",
            "gsk_1234567890abcdef123456",
            "hf_1234567890abcdef123456",
            "vck_1234567890abcdef123456",
            "cfut_1234567890abcdef123456",
            "nvapi-1234567890abcdef123456",
            "rqsty-1234567890abcdef123456",
            "AIzaSyAbCdEfGhIjKlMnOpQrStUvWxYz1234",
            "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9"
        )
        val raw = buildString {
            sampleSecrets.dropLast(1).forEachIndexed { idx, tok -> append("t$idx=$tok ") }
            append("Authorization: Bearer ${sampleSecrets.last()} ")
            append("api_key=MYSECRETKEYVALUE123456 ")
            append("x-goog-api-key: GOOGLEKEYVALUE123456")
        }

        val redacted = KrypticDiagnostics.redactSecrets(raw)

        sampleSecrets.forEach { secret ->
            assertFalse("Secret leaked in redacted diagnostics: $secret", redacted.contains(secret))
        }
        assertFalse(redacted.contains("MYSECRETKEYVALUE123456"))
        assertFalse(redacted.contains("GOOGLEKEYVALUE123456"))
        assertTrue(redacted.contains("[REDACTED]"))
    }

    @Test
    fun simulatedMagicEditRunEmitsLifecycleHttpValidationAndExecutorEventsWithoutSecrets() = runTest {
        val captured = mutableListOf<Triple<String, String, String>>()
        KrypticDiagnostics.eventListener = { cat, act, details, _ ->
            captured += Triple(cat, act, details)
        }

        val leakedToken = "sk-proj1234567890abcdef123456"
        val secretTranscript = "PRIVATE_TRANSCRIPT_SHOULD_NOT_APPEAR"

        // 1. Simulated lifecycle span
        KrypticDiagnostics.measureSpan(
            category = "ai_magic_edit",
            action = "run_job",
            details = "provider=openai, reqModel=auto, selModel=gpt-4o, key=$leakedToken, clips=2"
        ) {
            // 2. Simulated HTTP attempt & truncated JSON repair + repair winner decision
            KrypticDiagnostics.log(
                category = "ai_director",
                action = "llm_http",
                details = "provider=openai, model=gpt-4o, http=200, finish=stop, in=120, out=45, total=165, err=Bearer $leakedToken",
                durationMs = 420L
            )
            AiDirectorService.repairTruncatedJson("""{"mode":"patch","operations":[{"op":"normalize_audio"}""")

            val clip1 = EditorClip(
                id = "c1",
                sourceUriString = "content://test/c1",
                cachePath = "/tmp/c1.mp4",
                displayName = "Clip 1",
                sourceDurationMs = 6_000L,
                trimStartMs = 0L,
                trimEndMs = 6_000L,
                timelineStartMs = 0L,
                width = 1080,
                height = 1920,
                hasAudio = true
            )
            val clip2 = clip1.copy(
                id = "c2",
                sourceUriString = "content://test/c2",
                cachePath = "/tmp/c2.mp4",
                displayName = "Clip 2",
                timelineStartMs = 6_000L
            )
            val project = EditorProject(
                title = "Diag Test",
                clips = listOf(clip1, clip2)
            ).ensureTracksAndClamp()

            val badPlan = AiEditPlan(mode = "rebuild", operations = emptyList())
            val goodPlan = AiEditPlan(
                mode = "patch",
                operations = listOf(
                    AiEditOperation(op = "normalize_audio", clipId = "all"),
                    AiEditOperation(op = "place_broll", clipId = "c2", targetTrack = "V2", timelineStartSec = 1.0),
                    AiEditOperation(op = "reverse_clip", clipId = "c1", reverse = true),
                    AiEditOperation(op = "detach_audio", clipId = "c1"),
                    AiEditOperation(op = "apply_face_pan", clipId = "c1"),
                    AiEditOperation(op = "add_text", text = secretTranscript, normalizedX = 0.5, normalizedY = 0.5)
                )
            )

            AiToolExecutor.shouldUsePatchMode(badPlan, project, analysisEditedFlag = false)
            AiDirectorService.selectBetterValidatedPlan(badPlan, goodPlan, project, SafeZonePreset.OFF)

            // 3. Real validator + executor pass (includes an invalid op to test skip reason logging)
            AiToolExecutor.applyOperationsToProject(
                baseProject = project,
                operations = goodPlan.operations + AiEditOperation(
                    op = "apply_motion_preset",
                    clipId = "c1",
                    motionPreset = "totally_unknown_preset"
                ),
                safeZonePreset = SafeZonePreset.OFF
            )
        }

        val keys = captured.map { "${it.first}:${it.second}" }.toSet()
        assertTrue("Expected ai_magic_edit:run_job in $keys", "ai_magic_edit:run_job" in keys)
        assertTrue("Expected ai_director:llm_http in $keys", "ai_director:llm_http" in keys)
        assertTrue("Expected ai_director:repair_truncated_json in $keys", "ai_director:repair_truncated_json" in keys)
        assertTrue("Expected ai_director:repair_winner in $keys", "ai_director:repair_winner" in keys)
        assertTrue("Expected ai_validator:validate_summary in $keys", "ai_validator:validate_summary" in keys)
        assertTrue("Expected ai_executor:resolve_mode in $keys", "ai_executor:resolve_mode" in keys)
        assertTrue("Expected ai_executor:apply_summary in $keys", "ai_executor:apply_summary" in keys)
        assertTrue("Expected op_normalize_audio in $keys", "ai_executor:op_normalize_audio" in keys)
        assertTrue("Expected op_place_broll in $keys", "ai_executor:op_place_broll" in keys)
        assertTrue("Expected op_reverse_clip in $keys", "ai_executor:op_reverse_clip" in keys)
        assertTrue("Expected op_detach_audio in $keys", "ai_executor:op_detach_audio" in keys)
        assertTrue("Expected op_apply_face_pan in $keys", "ai_executor:op_apply_face_pan" in keys)

        val validatorDetails = captured.last { it.first == "ai_validator" && it.second == "validate_summary" }.third
        assertTrue("Expected unknown_motion_preset reason in $validatorDetails", validatorDetails.contains("unknown_motion_preset"))

        captured.forEach { (cat, act, details) ->
            assertFalse("Unredacted API key leaked in $cat:$act -> $details", details.contains(leakedToken))
            assertFalse("Raw transcript text leaked in $cat:$act -> $details", details.contains(secretTranscript))
        }
    }
}

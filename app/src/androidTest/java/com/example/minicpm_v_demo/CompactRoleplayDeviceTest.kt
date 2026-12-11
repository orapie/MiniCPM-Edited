package com.example.minicpm_v_demo

import android.content.Intent
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.minicpm_v_demo.harness.HarnessChatRequest
import com.example.minicpm_v_demo.harness.LlamaBackendAdapter
import com.example.minicpm_v_demo.harness.attribution.AttributionFeatureFlags
import com.example.minicpm_v_demo.harness.attribution.AttributionModelStore
import com.example.minicpm_v_demo.harness.attribution.CompactAgentResult
import com.example.minicpm_v_demo.harness.attribution.CompactEvidence
import com.example.minicpm_v_demo.harness.attribution.CompactRoleplayCodec
import com.example.minicpm_v_demo.harness.attribution.CompactRoleplayInput
import com.example.minicpm_v_demo.harness.attribution.CompactRoleplayRequest
import com.example.minicpm_v_demo.harness.attribution.LocalAttributionRewriteService
import com.example.minicpm_v_demo.harness.data.AssetBootstrapper
import com.example.minicpm_v_demo.harness.character.RoleplayVisibleText
import android.util.Log
import com.example.minicpm_v_demo.harness.data.database.DatabaseRuntime
import com.example.minicpm_v_demo.harness.rag.AndroidRagOrchestrator
import com.example.minicpm_v_demo.harness.rag.CompactRoleplayDelivery
import com.example.minicpm_v_demo.harness.rag.RagMode
import com.example.minicpm_v_demo.harness.toHarnessSpec
import com.google.android.material.materialswitch.MaterialSwitch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class CompactRoleplayDeviceTest {
    @Test fun legacySwitchDefaultsOffAndPersistsAcrossSettingsRecreation() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val preferences = context.getSharedPreferences("rag_attribution_flags", 0)
        val key = "legacy_roleplay_route"
        val original = preferences.all[key]
        val flags = AttributionFeatureFlags(context)
        fun open() = instrumentation.startActivitySync(
            Intent(context, ModelManagerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        try {
            assertTrue(preferences.edit().remove(key).commit())
            val first = open()
            try {
                instrumentation.runOnMainSync {
                    val switch = first.findViewById<MaterialSwitch>(R.id.switch_legacy_roleplay)
                    assertFalse(switch.isChecked)
                    switch.performClick()
                    assertTrue(flags.useLegacyRoleplayRoute)
                }
            } finally {
                instrumentation.runOnMainSync { first.finish() }
                instrumentation.waitForIdleSync()
            }
            val reopened = open()
            try {
                instrumentation.runOnMainSync {
                    val switch = reopened.findViewById<MaterialSwitch>(R.id.switch_legacy_roleplay)
                    assertTrue(switch.isChecked)
                    switch.performClick()
                    assertFalse(flags.useLegacyRoleplayRoute)
                }
            } finally {
                instrumentation.runOnMainSync { reopened.finish() }
            }
        } finally {
            val editor = preferences.edit()
            when (original) {
                is Boolean -> editor.putBoolean(key, original)
                is String -> editor.putString(key, original)
                else -> editor.remove(key)
            }
            assertTrue(editor.commit())
        }
    }

    @Test fun realAgentAAndBKeepIdentityAndReuseSystemPrefix() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val model = LlamaEngine.getSelectedModel(context)
        val bWeights = LlamaEngine.modelFile(context, model)
        val aFiles = AttributionModelStore(context).getSelectedModelFiles()
        assumeTrue("Select and download local A and B GGUF weights before running native route tests",
            aFiles.llmFile.isFile && bWeights.isFile)
        assertTrue("Database startup timed out", AssetBootstrapper.awaitStartup(120_000))
        val backend = LlamaBackendAdapter(context)
        val state = withTimeout(60_000) {
            backend.state.first { it is LlamaState.Initialized || it is LlamaState.ModelReady || it is LlamaState.Error }
        }
        check(state !is LlamaState.Error)
        if (state is LlamaState.Initialized) backend.loadModel(bWeights.absolutePath)
        val service = LocalAttributionRewriteService(context, { backend.state.value is LlamaState.ModelReady }, 60_000)
        val runId = "compact-device-${UUID.randomUUID()}"
        val orchestrator = AndroidRagOrchestrator.fromBundle(
            DatabaseRuntime.requireBundle(), File(context.filesDir, "program/prompts/roleplay_system.prompt"),
            finalPromptRewriteService = service,
        )
        try {
            suspend fun generate(label: String, question: String, system: String? = null, compact: Boolean = false) =
                withTimeout(120_000) {
                    val started = System.nanoTime()
                    val text = backend.sendChatPrompt(HarnessChatRequest(question, system, traceId = "$runId-$label",
                        compactRoleplay = compact), predictLength = 72).toList().joinToString("")
                    Log.i("COMPACT_ROLEPLAY_TEST", "label=$label b_ms=${(System.nanoTime() - started) / 1_000_000}")
                    RoleplayVisibleText.extract(text).visibleText
                }
            val nameQuestion = "请先说出你的名字，再用一句话和我打招呼。"
            val cases = listOf(
                Triple(nameQuestion, "luo_ji", "evt-001"),
                Triple("请先自报姓名，再说一句你想和我聊的话。", "luo_ji", "evt-001"),
                Triple(nameQuestion, "zhang_beihai", "evt-125"),
            )
            var firstRoleSystem: String? = null
            for ((index, case) in cases.withIndex()) {
                val (question, characterId, cutoff) = case
                val started = System.nanoTime()
                val turnTrace = "$runId-compact-$index"
                val compiled = orchestrator.compileCompact(
                    userInput = question, characterId = characterId, storyCutoff = cutoff,
                    conversationSession = null, knowledgeGraphEnabled = true, followUpTarget = null,
                    modelFamily = model.toHarnessSpec().family, modelFiles = aFiles, binding = turnTrace,
                    traceId = turnTrace,
                )
                assertEquals(CompactRoleplayDelivery.Generate, compiled.compactDelivery)
                assertEquals(compiled.attributionTrace?.reason, "success", compiled.attributionTrace?.status)
                assertEquals(1, compiled.attributionTrace?.agentCallCount)
                val actual = compiled.rendered.splitPrompt
                val expected = if (characterId == "luo_ji") "罗辑" else "章北海"
                assertTrue(actual.systemPrompt.contains("你就是$expected"))
                when (index) {
                    0 -> firstRoleSystem = actual.systemPrompt
                    1 -> assertEquals(firstRoleSystem, actual.systemPrompt)
                    2 -> assertTrue(firstRoleSystem != actual.systemPrompt)
                }
                val answer = generate("compact-$index", actual.userPrompt, actual.systemPrompt, compact = true)
                val elapsed = (System.nanoTime() - started) / 1_000_000
                Log.i("COMPACT_ROLEPLAY_TEST", "label=compact-$index total_ms=$elapsed answer=$answer")
                assertTrue("Expected $expected in role answer: $answer", expected in answer)
                val wrongRole = if (expected == "罗辑") "章北海" else "罗辑"
                assertFalse("Wrong role in answer: $answer", wrongRole in answer)
            }
            generate("ordinary", "你好。")

            val pipe = instrumentation.uiAutomation.executeShellCommand("logcat -d -s TURN_TIMING:I")
            val lines = ParcelFileDescriptor.AutoCloseInputStream(pipe).bufferedReader().use { it.readLines() }
            fun stage(label: String, phase: String): String = lines.single {
                "trace_id=$runId-$label stage=model_b_$phase " in it
            }
            assertTrue(stage("compact-0", "system_prepare").contains("cache_kind=miss"))
            assertTrue(stage("compact-1", "system_prepare").contains("cache_kind=full"))
            assertTrue(stage("compact-1", "system_prefill").contains("prefilled_tokens=0"))
            assertTrue(stage("compact-2", "system_prepare").contains("cache_hit=false"))
            assertTrue(stage("ordinary", "context_reset").contains("leaving_compact_roleplay=true"))

            val evidenceInput = CompactRoleplayInput(
                binding = runId, question = "北辰号为什么停航，停航时间是什么时候？", character = "罗辑", voice = "克制",
                evidence = listOf(CompactEvidence("ship", "港口的仓库刷成了白色。\n北辰号因为左舷进水，被迫停航。\n北辰号在凌晨三点停航。", "external")),
                history = emptyList(), entities = emptyMap(),
            )
            val evidenceResult = service.select(CompactRoleplayRequest(
                evidenceInput, File(context.filesDir, "program/prompts/compact_roleplay_system.prompt").readText(),
                aFiles, "$runId-sentence-groups",
            ))
            check(evidenceResult is CompactAgentResult.Output) { "Sentence-group selection failed: $evidenceResult" }
            val selection = CompactRoleplayCodec.decode(evidenceInput, evidenceResult.text)
            val evidenceUserPrompt = CompactRoleplayCodec.render(evidenceInput, selection, false)
            Log.i("COMPACT_ROLEPLAY_TEST", "label=sentence-groups a_output=${evidenceResult.text}")
            assertTrue(evidenceUserPrompt, "左舷进水" in evidenceUserPrompt && "凌晨三点" in evidenceUserPrompt)
            assertFalse(evidenceUserPrompt, "仓库" in evidenceUserPrompt)
            val evidenceAnswer = generate("sentence-groups", evidenceUserPrompt, firstRoleSystem, compact = true)
            Log.i("COMPACT_ROLEPLAY_TEST", "label=sentence-groups answer=$evidenceAnswer")
            assertTrue(evidenceAnswer, "进水" in evidenceAnswer && ("三点" in evidenceAnswer || "3点" in evidenceAnswer))

            if (InstrumentationRegistry.getArguments().getString("compareLegacy") == "true") {
                backend.clearContext()
                val legacyAgentEnabled = AttributionFeatureFlags(context).localAgentAEnabled
                for ((index, case) in cases.take(2).withIndex()) {
                    val (question, characterId, cutoff) = case
                    val started = System.nanoTime()
                    val label = "legacy-$index"
                    val compiled = orchestrator.compile(
                        userInput = question, mode = RagMode.CHARACTER_RAG, characterId = characterId,
                        storyCutoff = cutoff, modelFamily = model.toHarnessSpec().family, traceId = "$runId-$label",
                    )
                    check(compiled.authoritativeReply == null) { "Comparison must exercise model B" }
                    val actual = compiled.rendered.splitPrompt
                    val answer = generate(label, actual.userPrompt, actual.systemPrompt)
                    val elapsed = (System.nanoTime() - started) / 1_000_000
                    Log.i("COMPACT_ROLEPLAY_TEST", "label=$label total_ms=$elapsed agent_a_enabled=$legacyAgentEnabled answer=$answer")
                }
            }
        } finally {
            orchestrator.close()
            if (state is LlamaState.Initialized) backend.unloadModel() else backend.clearContext()
        }
    }
}

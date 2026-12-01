package com.example.minicpm_v_demo

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.minicpm_v_demo.harness.HarnessChatRequest
import com.example.minicpm_v_demo.harness.LlamaBackendAdapter
import com.example.minicpm_v_demo.harness.character.RoleplayGenerationCoordinator
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class BSystemPrefixCacheDeviceTest {
    @Test
    fun comparesFullPrefillWithPrefixReuse() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val model = ModelInfo.AVAILABLE_MODELS.single { it.id == "minicpm5-2b" }
        val modelFile = LlamaEngine.modelFile(context, model)
        assumeTrue("MiniCPM5-2B GGUF is required for the prefix benchmark", modelFile.isFile)

        val originalModel = LlamaEngine.getSelectedModel(context)
        val backend = LlamaBackendAdapter(context)
        val state = withTimeout(60_000) {
            backend.state.first { it is LlamaState.Initialized || it is LlamaState.ModelReady || it is LlamaState.Error }
        }
        check(state !is LlamaState.Error) { state.toString() }
        if (state is LlamaState.ModelReady) backend.unloadModel()
        LlamaEngine.setSelectedModel(context, model.id)

        val roleSystem = context.assets.open("prompts/roleplay_system.prompt")
            .bufferedReader().use { it.readText() }
            .replace("{{global_summary}}", "罗辑，一位研究宇宙社会学的人。")
            .replace("{{character_name}}", "罗辑")
            .replace("{{self_answer_instruction}}", "答自己的身份时直接说“我是罗辑”。")
            .replace("{{core_personality}}", "克制，习惯先观察，再用平实的话说清自己的判断。")
            .replace("{{speech_examples}}", "")
            .replace("{{public_profile_facts}}", "")
            .trim()
        val ragSystem = "$roleSystem\n\n本轮事实：这本笔记是我用来记录夜空观测的。"
        val repairedSystem = "$ragSystem\n\n" + RoleplayGenerationCoordinator.repairInstruction(
            listOf("self_third_person_narration"),
        )
        val question = "这本笔记对你有什么用？请用一句话回答。"
        val runId = "b-prefix-${UUID.randomUUID()}"

        // Seed with a complete previous response, then time only the next B request.
        suspend fun generate(trace: String, system: String, user: String = question, limit: Int = 8): String =
            backend.sendChatPrompt(HarnessChatRequest(user, system, traceId = "$runId-$trace"), limit)
                .toList().joinToString("")

        try {
            backend.loadModel(modelFile.absolutePath)
            generate("warmup", roleSystem, "请用一句话说说你此刻的心情。")

            val variants = listOf("rag" to (roleSystem to ragSystem), "repair" to (ragSystem to repairedSystem))
            for ((variant, prompts) in variants) {
                val (previous, current) = prompts
                repeat(2) { pair ->
                    // Swap the order of the two paths to reduce warm-up bias.
                    for (reuse in listOf(pair != 0, pair == 0)) {
                        backend.clearContext()
                        if (reuse) generate("$variant-$pair-seed", previous)
                        generate("$variant-$pair-${if (reuse) "reuse" else "cold"}", current)
                    }
                }
            }

            generate("exact", repairedSystem)
            backend.clearContext()
            generate("reset", repairedSystem)
            generate("shorter", roleSystem)

            // Reloading the same GGUF must invalidate the previous model context as well.
            backend.unloadModel()
            backend.loadModel(modelFile.absolutePath)
            generate("reload", roleSystem)

            val log = instrumentation.uiAutomation.executeShellCommand("logcat -d -s TURN_TIMING:I")
            val lines = ParcelFileDescriptor.AutoCloseInputStream(log).bufferedReader().readLines()
            fun prefill(trace: String): Map<String, String> = lines.single {
                "trace_id=$runId-$trace stage=model_b_system_prefill " in it
            }.substringAfter("trace_id=").split(' ').associate { it.substringBefore('=') to it.substringAfter('=') }

            for ((variant, _) in variants) {
                repeat(2) { pair ->
                    val cold = prefill("$variant-$pair-cold")
                    val reuse = prefill("$variant-$pair-reuse")
                    assertEquals("$cold", "miss", cold["cache_kind"])
                    assertEquals("$reuse", "partial", reuse["cache_kind"])
                    val reusedTokens = reuse.getValue("reused_tokens").toInt()
                    assertTrue("$reuse", reusedTokens > 0)
                    assertEquals(
                        cold.getValue("prefilled_tokens").toInt(),
                        reusedTokens + reuse.getValue("prefilled_tokens").toInt(),
                    )
                }
            }
            assertEquals("full", prefill("exact")["cache_kind"])
            assertEquals("0", prefill("exact")["prefilled_tokens"])
            assertEquals("miss", prefill("reset")["cache_kind"])
            assertEquals("partial", prefill("shorter")["cache_kind"])
            assertEquals("miss", prefill("reload")["cache_kind"])
        } finally {
            backend.unloadModel()
            LlamaEngine.setSelectedModel(context, originalModel.id)
        }
    }
}

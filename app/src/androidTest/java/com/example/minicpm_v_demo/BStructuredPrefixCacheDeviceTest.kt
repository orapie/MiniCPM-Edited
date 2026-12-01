package com.example.minicpm_v_demo

import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.minicpm_v_demo.harness.HarnessBackend
import com.example.minicpm_v_demo.harness.HarnessChatRequest
import com.example.minicpm_v_demo.harness.LlamaBackendAdapter
import com.example.minicpm_v_demo.harness.character.RoleplayOutputDecision
import com.example.minicpm_v_demo.harness.character.RoleplayOutputGuard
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
class BStructuredPrefixCacheDeviceTest {
    @Test
    fun comparesUserPrefixReuseWithSystemOnlyReuse() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val model = ModelInfo.AVAILABLE_MODELS.single { it.id == "minicpm5-2b" }
        val weights = LlamaEngine.modelFile(context, model)
        assumeTrue("MiniCPM5-2B GGUF is required for the prefix comparison", weights.isFile)

        val originalModel = LlamaEngine.getSelectedModel(context)
        val backend = LlamaBackendAdapter(context)
        val state = withTimeout(60_000) {
            backend.state.first { it is LlamaState.Initialized || it is LlamaState.ModelReady || it is LlamaState.Error }
        }
        check(state !is LlamaState.Error) { state.toString() }
        if (state is LlamaState.ModelReady) backend.unloadModel()
        LlamaEngine.setSelectedModel(context, model.id)

        // Use the same native engine and Harness preflight, with the system-only preparation path.
        val stageOne = object : HarnessBackend by backend {
            override fun sendChatPrompt(request: HarnessChatRequest, predictLength: Int) =
                super<HarnessBackend>.sendChatPrompt(request, predictLength)

            override fun sendStructuredPrompt(request: HarnessChatRequest, predictLength: Int, preflightStartedAt: Long) =
                super<HarnessBackend>.sendStructuredPrompt(request, predictLength, preflightStartedAt)
        }

        val system = context.assets.open("prompts/roleplay_system.prompt")
            .bufferedReader().use { it.readText() }
            .replace("{{global_summary}}", "罗辑，一位研究宇宙社会学的人。")
            .replace("{{character_name}}", "罗辑")
            .replace("{{self_answer_instruction}}", "自述时从“我”说起。")
            .replace("{{core_personality}}", "克制，用平实的话说清自己的判断。")
            .replace("{{speech_examples}}", "")
            .replace("{{public_profile_facts}}", "")
            .trim()
        val entries = (1..12).joinToString("\n") { day ->
            "第${day}晚，罗辑记录了观测时间、云量和星空变化，并在页边标明观测条件。"
        }
        val contextBlock = "本轮可用事实：\n这本笔记是罗辑亲手用来记录夜空观测的。\n$entries"
        val question = "这本笔记对你有什么用？请用一句话回答。"
        fun withQuestion(text: String) = "$contextBlock\n\n当前问题：$text"
        val target = withQuestion(question)
        val seed = withQuestion("你记下了哪些观测条件？")
        val runId = "b-structured-${UUID.randomUUID()}"

        suspend fun generate(
            label: String,
            prompt: String,
            runtime: HarnessBackend = backend,
            systemPrompt: String = system,
            limit: Int = 8,
        ): String = runtime.sendChatPrompt(
            HarnessChatRequest(prompt, systemPrompt, traceId = "$runId-$label"),
            predictLength = limit,
        ).toList().joinToString("")

        try {
            backend.loadModel(weights.absolutePath)
            repeat(2) { pair ->
                for (reuse in listOf(pair != 0, pair == 0)) {
                    val label = "$pair-${if (reuse) "reuse" else "baseline"}"
                    generate("seed-$label", seed)
                    generate(label, target, if (reuse) backend else stageOne)
                }
            }
            val roleReply = generate("exact", target, limit = 24)
            val roleDecision = RoleplayOutputGuard.evaluate(roleReply, "罗辑", question)
            assertTrue("$roleDecision", roleDecision is RoleplayOutputDecision.Accept && "我" in roleDecision.visibleText)
            Log.i("B_STRUCTURED_TEST", "case=exact guard=accept answer=${roleReply.replace('\n', ' ')}")

            generate("shorter", withQuestion("你怎么记？"))
            generate("early-change", "另一个话题。请说说你如何整理随身手稿。")
            generate("changed-system", question, systemPrompt = "$system\n\n请尽量使用一句话回答。")
            backend.clearContext()
            generate("reset", question)
            backend.sendChatPrompt(HarnessChatRequest("谢谢。", traceId = "$runId-off"), 8).toList()
            generate("after-off", question)

            val log = instrumentation.uiAutomation.executeShellCommand("logcat -d -s TURN_TIMING:I")
            val lines = ParcelFileDescriptor.AutoCloseInputStream(log).bufferedReader().readLines()
            fun stage(label: String, phase: String): Map<String, String> = lines.single {
                "trace_id=$runId-$label stage=model_b_$phase " in it
            }.substringAfter("trace_id=").split(' ').associate { it.substringBefore('=') to it.substringAfter('=') }

            fun user(label: String) = stage(label, "user_prefill")
            fun reused(label: String) = user(label).getValue("reused_tokens").toInt()
            fun prefilled(label: String) = user(label).getValue("prefilled_tokens").toInt()

            repeat(2) { pair ->
                val baseline = "$pair-baseline"
                val reuse = "$pair-reuse"
                assertEquals(0, reused(baseline))
                assertTrue("${user(reuse)}", reused(reuse) > prefilled(reuse))
                assertEquals(prefilled(baseline), reused(reuse) + prefilled(reuse))
                assertEquals("full", stage(baseline, "system_prepare")["cache_kind"])
                assertEquals("full", stage(reuse, "system_prepare")["cache_kind"])
            }
            assertEquals(prefilled("0-baseline") - 1, reused("exact"))
            assertEquals(1, prefilled("exact"))
            assertTrue("${user("shorter")}", reused("shorter") > reused("early-change"))
            assertEquals("partial", stage("changed-system", "system_prepare")["cache_kind"])
            for (label in listOf("changed-system", "reset", "off", "after-off")) {
                assertEquals("$label ${user(label)}", 0, reused(label))
            }
        } finally {
            backend.unloadModel()
            LlamaEngine.setSelectedModel(context, originalModel.id)
        }
    }
}

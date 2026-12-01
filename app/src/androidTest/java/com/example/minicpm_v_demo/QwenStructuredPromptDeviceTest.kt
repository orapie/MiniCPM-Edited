package com.example.minicpm_v_demo

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.minicpm_v_demo.harness.HarnessChatRequest
import com.example.minicpm_v_demo.harness.LlamaBackendAdapter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QwenStructuredPromptDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val model = ModelInfo.AVAILABLE_MODELS.single { it.id == "qwen3.5-2b" }
    private val weights = LlamaEngine.modelFile(context, model)

    @Test
    fun rendersSystemAndUserTogetherForChatGeneration() = runBlocking {
        assumeTrue("Qwen3.5-2B GGUF is required", weights.isFile)
        val originalModel = LlamaEngine.getSelectedModel(context)
        val backend = LlamaBackendAdapter(context)
        val ready = withTimeout(60_000) {
            backend.state.first { it is LlamaState.Initialized || it is LlamaState.ModelReady || it is LlamaState.Error }
        }
        check(ready !is LlamaState.Error) { ready.toString() }
        if (ready is LlamaState.ModelReady) backend.unloadModel()

        suspend fun reply(system: String): String = backend.sendChatPrompt(
            HarnessChatRequest(userPrompt = "What is my code word?", systemPrompt = system),
            predictLength = 16,
        ).toList().joinToString("")

        try {
            LlamaEngine.setSelectedModel(context, model.id)
            backend.loadModel(weights.absolutePath)
            val first = reply("The user's code word is ORCHID. Reply with the code word only.")
            assertTrue(first, first.contains("ORCHID", ignoreCase = true))

            val oversized = runCatching { reply(" word".repeat(5_000)) }
            assertTrue(oversized.exceptionOrNull()?.message.orEmpty(),
                oversized.exceptionOrNull()?.message?.contains("Failed to process user prompt") == true)

            val second = reply("The user's code word is COBALT. Reply with the code word only.")
            assertTrue(second, second.contains("COBALT", ignoreCase = true))
        } finally {
            if (backend.state.value is LlamaState.ModelReady) backend.unloadModel()
            LlamaEngine.setSelectedModel(context, originalModel.id)
        }
    }

    @Test
    fun rendersSystemAndUserTogetherForAttribution() = runBlocking {
        assumeTrue("Qwen3.5-2B GGUF is required", weights.isFile)
        val engine = AttributionLlamaEngine.getInstance(context)
        try {
            engine.loadTextModel(model, weights)
            val output = engine.generate(
                model = model,
                modelFile = weights,
                systemPrompt = "Reply with only the requested capital letter.",
                userPrompt = "Return A.",
                maxOutputTokens = 8,
                grammar = "root ::= \"A\"",
                deadlineNanos = System.nanoTime() + 60_000_000_000L,
            )
            assertEquals("A", output)
        } finally {
            engine.unloadModel()
        }
    }
}

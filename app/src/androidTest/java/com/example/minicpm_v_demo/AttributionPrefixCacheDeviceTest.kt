package com.example.minicpm_v_demo

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class AttributionPrefixCacheDeviceTest {
    @Test
    fun reusesExactSystemPrefixAndAppliesNewGrammar() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val model = ModelInfo.AVAILABLE_MODELS.single { it.id == "minicpm5-2b" }
        val modelFile = LlamaEngine.modelFile(context, model)
        assumeTrue("MiniCPM5-2B GGUF is required for this device test", modelFile.isFile)

        val engine = AttributionLlamaEngine.getInstance(context)
        val traceId = "a-prefix-${UUID.randomUUID()}"
        val system = "Return the letter requested by the user."
        val revisedSystem = "$system Use one capital letter."

        suspend fun generate(systemPrompt: String, letter: String): String = engine.generate(
            model = model,
            modelFile = modelFile,
            systemPrompt = systemPrompt,
            userPrompt = "Return $letter.",
            maxOutputTokens = 8,
            grammar = "root ::= \"$letter\"",
            deadlineNanos = System.nanoTime() + 60_000_000_000L,
            traceId = "$traceId-$letter",
        )

        try {
            engine.loadTextModel(model, modelFile)
            assertEquals("A", generate(system, "A"))
            assertEquals("B", generate(system, "B"))
            assertEquals("C", generate(revisedSystem, "C"))

            val rejected = runCatching { generate(" word".repeat(5_000), "Rejected") }
            assertEquals("attribution_system_prefill_failed", rejected.exceptionOrNull()?.message)
            assertEquals("D", generate(revisedSystem, "D"))

            engine.loadTextModel(model, modelFile)
            assertEquals("E", generate(revisedSystem, "E"))

            val log = instrumentation.uiAutomation.executeShellCommand("logcat -d -s TURN_TIMING:I")
            val stages = ParcelFileDescriptor.AutoCloseInputStream(log).bufferedReader().use { it.readText() }
            for (letter in listOf("A", "B", "C", "D", "E")) {
                val hit = letter == "B"
                val entry = stages.lineSequence().single {
                    "trace_id=$traceId-$letter stage=model_a_system_prefill " in it
                }
                assertTrue(entry, "cache_hit=$hit" in entry)
                if (hit) assertTrue(entry, "elapsed_ms=0 " in entry)
            }
        } finally {
            engine.unloadModel()
        }
    }
}

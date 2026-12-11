package com.example.minicpm_v_demo

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.example.minicpm_v_demo.harness.HarnessChatRequest
import com.example.minicpm_v_demo.harness.LlamaBackendAdapter
import com.example.minicpm_v_demo.harness.attribution.AttributionFeatureFlags
import com.example.minicpm_v_demo.harness.attribution.AttributionModelStore
import com.example.minicpm_v_demo.harness.attribution.CompactAgentResult
import com.example.minicpm_v_demo.harness.attribution.CompactRoleplayInput
import com.example.minicpm_v_demo.harness.attribution.CompactRoleplayRequest
import com.example.minicpm_v_demo.harness.attribution.LocalAttributionRewriteService
import com.example.minicpm_v_demo.harness.character.CharacterCard
import com.example.minicpm_v_demo.harness.character.CharacterPromptDebug
import com.example.minicpm_v_demo.harness.character.RoleplayAnswerabilityDecision
import com.example.minicpm_v_demo.harness.character.RoleplayAnswerabilityGate
import com.example.minicpm_v_demo.harness.character.RoleplayGenerationAction
import com.example.minicpm_v_demo.harness.character.RoleplayGenerationCoordinator
import com.example.minicpm_v_demo.harness.data.AssetBootstrapper
import com.example.minicpm_v_demo.harness.data.database.DatabaseRuntime
import com.example.minicpm_v_demo.harness.rag.AndroidRagOrchestrator
import com.example.minicpm_v_demo.harness.rag.CompactRoleplayDelivery
import com.example.minicpm_v_demo.harness.rag.CompiledAndroidPrompt
import com.example.minicpm_v_demo.harness.rag.RagMode
import com.example.minicpm_v_demo.harness.rag.RagPromptStage
import com.example.minicpm_v_demo.harness.rag.VectorRetrievalFeatureFlags
import com.example.minicpm_v_demo.harness.toHarnessSpec
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Compares the two buffered generation routes without touching activity state or chat history. */
@RunWith(AndroidJUnit4::class)
@LargeTest
class RoleplayRouteComparisonDeviceTest {
    @Test fun compareRoutesAgainstMatchingRetrieval() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val model = LlamaEngine.getSelectedModel(context)
        val modelB = LlamaEngine.modelFile(context, model)
        val modelA = AttributionModelStore(context).getSelectedModelFiles()
        assumeTrue("Both local model weights are required", modelA.llmFile.isFile && modelB.isFile)
        assumeTrue("Benchmark expects the default legacy route with A disabled", !AttributionFeatureFlags(context).localAgentAEnabled)
        check(AssetBootstrapper.awaitStartup(120_000)) { "Database startup timed out" }
        val backend = LlamaBackendAdapter(context)
        val state = withTimeout(60_000) {
            backend.state.first { it is LlamaState.Initialized || it is LlamaState.ModelReady || it is LlamaState.Error }
        }
        check(state !is LlamaState.Error)
        if (state is LlamaState.Initialized) backend.loadModel(modelB.absolutePath)
        val service = LocalAttributionRewriteService(context, { backend.state.value is LlamaState.ModelReady })
        val prompts = File(context.filesDir, "program/prompts")
        val bundle = DatabaseRuntime.requireBundle()
        val runId = "route-eval-${UUID.randomUUID().toString().take(8)}"
        val output = File(context.cacheDir, "roleplay-route-comparison.jsonl")
        val characterId = "luo_ji"
        val cutoff = "evt-125"
        try {
            AndroidRagOrchestrator.fromBundle(
                bundle, File(prompts, "roleplay_system.prompt"), VectorRetrievalFeatureFlags.from(context), service,
            ).use { orchestrator ->
                // Load A before either measured block. B remains loaded throughout both routes.
                val warmup = service.select(CompactRoleplayRequest(
                    CompactRoleplayInput(runId, "你好。", "罗辑", "克制", emptyList(), emptyList(), emptyMap()),
                    File(prompts, "compact_roleplay_system.prompt").readText().trim(), modelA, "$runId-warmup",
                ))
                check(warmup is CompactAgentResult.Output) { "A warm-up failed: $warmup" }
                val character = orchestrator.availableCharacters().single { it.npcId == characterId }
                val retrievalByCase = mutableMapOf<String, Pair<List<String>, List<String>>>()
                output.bufferedWriter().use { writer ->
                    writer.write(JSONObject().put("run", runId).put("dataset", bundle.manifest.datasetFingerprint)
                        .put("a", modelA.entry.model.id).put("b", model.id).put("role", characterId)
                        .put("cutoff", cutoff).put("legacyA", false).toString())
                    writer.newLine()
                    writer.flush()
                    cases.chunked(5).forEachIndexed { block, questions ->
                        val routes = if (block % 2 == 0) listOf(false, true) else listOf(true, false)
                        for (compact in routes) {
                            backend.clearContext()
                            val route = if (compact) "compact" else "legacy"
                            for ((index, case) in questions.withIndex()) {
                                val traceId = "$runId-$route-${case.first}"
                                Log.i(TAG, "start $traceId")
                                val start = System.nanoTime()
                                val compiled = if (compact) {
                                    orchestrator.compileCompact(case.second, characterId, cutoff, null, true, null,
                                        model.toHarnessSpec().family, modelA, traceId, traceId)
                                } else {
                                    orchestrator.compile(case.second, RagMode.CHARACTER_RAG, characterId, cutoff,
                                        modelFamily = model.toHarnessSpec().family,
                                        agentBPromptFormat = AttributionFeatureFlags(context).agentBPromptFormat,
                                        traceId = traceId)
                                }
                                check(compiled.compactDelivery != CompactRoleplayDelivery.MissingAgentModel)
                                val compileMs = elapsedMs(start)
                                val fixed = fixedReply(compiled, case.second)
                                val response = reply(backend, character, case.second, compiled, compact, traceId, fixed)
                                val totalMs = elapsedMs(start)
                                val external = compiled.turnTrace.external
                                val retrieval = external.vectorCandidateIds to external.vectorCandidateScoreDetails
                                retrievalByCase.putIfAbsent(case.first, retrieval)?.let {
                                    assertEquals("Same query must get the same ranked RAG results", it, retrieval)
                                }
                                val row = JSONObject().put("case", case.first).put("question", case.second).put("route", route)
                                    .put("trace", traceId).put("blockStart", index == 0).put("fixed", fixed != null)
                                    .put("compileMs", compileMs).put("totalMs", totalMs).put("bMs", response.bMs)
                                    .put("answer", response.text).put("rawAnswers", JSONArray(response.rawAnswers))
                                    .put("guard", response.guard).put("attempts", response.rawAnswers.size)
                                    .put("status", compiled.attributionTrace?.status).put("reason", compiled.attributionTrace?.reason)
                                    .put("candidateIds", JSONArray(retrieval.first))
                                    .put("decisions", JSONArray(external.decisionReasonCodes))
                                    .put("legacyRawUser", snapshot(compiled, RagPromptStage.RAW_PROMPT_COMPILED))
                                    .put("compactAInput", snapshot(compiled, RagPromptStage.AGENT_A_REQUEST))
                                    .put("bUser", compiled.rendered.splitPrompt.userPrompt)
                                    .put("bEvidence", JSONArray(compiled.referenceTexts))
                                writer.write(row.toString())
                                writer.newLine()
                                writer.flush()
                                Log.i(TAG, "end $traceId total_ms=$totalMs fixed=${fixed != null} guard=${response.guard}")
                            }
                        }
                    }
                }
            }
        } finally {
            if (state is LlamaState.Initialized) backend.unloadModel() else backend.clearContext()
        }
    }

    private suspend fun reply(
        backend: LlamaBackendAdapter, character: CharacterCard, question: String, compiled: CompiledAndroidPrompt,
        compact: Boolean, trace: String, fixed: String?,
    ): MeasuredReply {
        val split = compiled.rendered.splitPrompt
        var request = if (fixed == null)
            HarnessChatRequest(split.userPrompt, split.systemPrompt.ifEmpty { null }, traceId = trace, compactRoleplay = compact)
        else null
        val coordinator = RoleplayGenerationCoordinator()
        val rawAnswers = mutableListOf<String>()
        var bMs = 0L
        for (attempt in 0..RoleplayGenerationCoordinator.MAX_REPAIR_ATTEMPTS) {
            val raw = fixed ?: withTimeout(120_000) {
                val start = System.nanoTime()
                val generated = backend.sendChatPrompt(checkNotNull(request), predictLength = 256).toList().joinToString("")
                bMs += elapsedMs(start)
                rawAnswers += generated
                generated
            }
            when (val action = coordinator.resolve(attempt, raw, character.identity.name, question, character.identity.aliases,
                fixedResponse = fixed != null, publicProfileReply = compiled.publicProfileReply, referenceTexts = compiled.referenceTexts)) {
                is RoleplayGenerationAction.Deliver -> return MeasuredReply(action.visibleText, "deliver", bMs, rawAnswers)
                is RoleplayGenerationAction.Fallback -> return MeasuredReply(action.visibleText, action.ruleIds.joinToString(","), bMs, rawAnswers)
                is RoleplayGenerationAction.Retry -> {
                    val current = checkNotNull(request)
                    val repair = RoleplayGenerationCoordinator.repairInstruction(action.ruleIds)
                    request = if (compact) current.copy(userPrompt = "${current.userPrompt}\n本轮修复要求｜${repair.replace('\n', ' ')}", traceId = "$trace-retry")
                    else current.copy(systemPrompt = "${current.systemPrompt?.trim()}\n\n$repair", traceId = "$trace-retry")
                }
            }
        }
        error("The output guard must deliver or return a fallback on the last attempt")
    }

    private fun fixedReply(compiled: CompiledAndroidPrompt, question: String): String? = when (
        val gate = if (compiled.compactDelivery == null)
            RoleplayAnswerabilityGate.evaluate(compiled.characterDebug as? CharacterPromptDebug, question)
        else RoleplayAnswerabilityDecision.Allow
    ) {
        is RoleplayAnswerabilityDecision.BlockFutureFact -> gate.visibleResponse
        is RoleplayAnswerabilityDecision.BlockUnknownFact -> gate.visibleResponse
        RoleplayAnswerabilityDecision.Allow -> (compiled.compactDelivery as? CompactRoleplayDelivery.Fixed)?.text
            ?: compiled.authoritativeReply
    }

    private fun snapshot(compiled: CompiledAndroidPrompt, stage: RagPromptStage) =
        compiled.stageLogs.firstOrNull { it.stage == stage }?.snapshot?.userPrompt

    private fun elapsedMs(start: Long) = (System.nanoTime() - start) / 1_000_000

    private data class MeasuredReply(val text: String, val guard: String, val bMs: Long, val rawAnswers: List<String>)

    private companion object {
        const val TAG = "ROLEPLAY_ROUTE_EVAL"
        val cases = listOf(
            "alarm" to "从警报响起到来袭的次声波氢弹爆炸，隔了几秒？",
            "ding" to "丁仪进入冬眠后，打算什么时候醒来、最想亲眼看到什么？",
            "bronze" to "青铜时代号攻击的是哪艘飞船，用了什么武器？",
            "blue" to "黑暗战役结束后，蓝色空间号靠近了哪艘已经没有生命迹象的飞船？",
            "axioms" to "叶文洁提出的宇宙社会学两条公理是什么？",
            "droplet" to "水滴表面为什么能保持绝对光滑？",
            "wallfacer" to "联合国是如何决定让罗辑成为面壁者的？",
            "gravity" to "万有引力号的结局是什么？",
            "battle" to "黑暗战役里几艘飞船为什么互相攻击？",
            "selection" to "自然选择号发出过什么警告？它最后传回了什么？",
        )
    }
}

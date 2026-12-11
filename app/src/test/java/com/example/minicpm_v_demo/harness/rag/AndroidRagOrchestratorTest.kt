package com.example.minicpm_v_demo.harness.rag

import com.example.minicpm_v_demo.harness.HarnessModelFamily
import com.example.minicpm_v_demo.harness.attribution.AgentBPromptFormat
import com.example.minicpm_v_demo.harness.attribution.CompactAgentResult
import com.example.minicpm_v_demo.harness.attribution.CompactRoleplayService
import kotlinx.coroutines.runBlocking
import com.example.minicpm_v_demo.harness.attribution.EvidenceRelation
import com.example.minicpm_v_demo.harness.attribution.FakeFinalPromptRewriteService
import com.example.minicpm_v_demo.harness.attribution.FinalPromptDraft
import com.example.minicpm_v_demo.harness.attribution.FinalPromptRewriteService
import com.example.minicpm_v_demo.harness.attribution.FocalRole
import com.example.minicpm_v_demo.harness.attribution.NoopFinalPromptRewriteService
import com.example.minicpm_v_demo.harness.attribution.Perspective
import com.example.minicpm_v_demo.harness.attribution.RawPromptPackage
import com.example.minicpm_v_demo.harness.attribution.ReferenceAttribution
import com.example.minicpm_v_demo.harness.attribution.ReferenceDisposition
import com.example.minicpm_v_demo.harness.character.CharacterPromptDebug
import com.example.minicpm_v_demo.harness.character.CharacterPromptCompiler
import com.example.minicpm_v_demo.harness.character.CharacterFollowUpTarget
import com.example.minicpm_v_demo.harness.data.database.DatabaseBundleHandle
import com.example.minicpm_v_demo.harness.rag.VectorRetrievalFeatureFlags
import com.example.minicpm_v_demo.harness.data.database.DatabaseBundleValidator
import com.example.minicpm_v_demo.harness.data.database.databaseTestSource
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AndroidRagOrchestratorTest {
    @Test fun jsonIsSentOnlyAfterSuccessfulAttributionAndPreservesTheSystem() {
        val question = "大学社会学"
        orchestrator(FakeFinalPromptRewriteService(::validDraft)).use {
            val text = it.compile(question, RagMode.CHARACTER_RAG, "luo_ji", "evt-001")
            val json = it.compile(question, RagMode.CHARACTER_RAG, "luo_ji", "evt-001",
                agentBPromptFormat = AgentBPromptFormat.JSON)
            val backend = json.stageLogs.last { stage -> stage.stage == RagPromptStage.BACKEND_REQUEST }.snapshot
            assertEquals(AgentBPromptFormat.TEXT, text.attributionTrace?.finalPromptFormat)
            assertEquals(AgentBPromptFormat.JSON, json.attributionTrace?.finalPromptFormat)
            assertEquals(text.attributionTrace?.rawPromptFingerprint, json.attributionTrace?.rawPromptFingerprint)
            assertEquals(text.rendered.splitPrompt.systemPrompt, backend?.systemPrompt)
            assertEquals(json.rendered.splitPrompt.userPrompt, backend?.userPrompt)
            val user = SimpleJsonParser(checkNotNull(backend?.userPrompt)).parse().asJsonObject("backend")
            assertEquals(question, user["question"])
            assertEquals(text.sources, json.sources)
        }
        orchestrator().use {
            val text = it.compile(question, RagMode.CHARACTER_RAG, "luo_ji", "evt-001")
            val json = it.compile(question, RagMode.CHARACTER_RAG, "luo_ji", "evt-001",
                agentBPromptFormat = AgentBPromptFormat.JSON)
            assertEquals(AgentBPromptFormat.TEXT, text.attributionTrace?.finalPromptFormat)
            assertEquals(AgentBPromptFormat.JSON, json.attributionTrace?.finalPromptFormat)
            assertEquals("disabled", json.attributionTrace?.status)
            assertEquals(1, json.attributionTrace?.includedReferenceCount)
            assertEquals(question, SimpleJsonParser(json.rendered.splitPrompt.userPrompt)
                .parse().asJsonObject("fallback")["question"])
        }
    }

    @Test fun completePublicCardQuestionDoesNotSendExternalReferencesOrRequestAttribution() {
        val question = "你以前做过什么工作？"
        val service = FakeFinalPromptRewriteService { error("Agent A should be skipped") }
        val enabled = orchestrator(service).use {
            it.compile(question, RagMode.CHARACTER_RAG, "zhang_beihai", "evt-125")
        }
        val disabled = orchestrator().use {
            it.compile(question, RagMode.CHARACTER_RAG, "zhang_beihai", "evt-125")
        }
        assertEquals(enabled.rendered.splitPrompt, disabled.rendered.splitPrompt)
        assertTrue(enabled.rendered.splitPrompt.systemPrompt.contains("我从海军转入太空军，从事政治工作"))
        assertEquals("我从海军转入太空军，从事政治工作。", enabled.publicProfileReply)
        assertEquals(question, enabled.rendered.splitPrompt.userPrompt)
        assertTrue(enabled.turnTrace.external.vectorSearchExecuted)
        assertFalse(enabled.turnTrace.external.externalInjectionRequested)
        assertTrue(enabled.sources.isEmpty())
        assertEquals("not_requested", enabled.attributionTrace?.status)
        assertEquals("public_profile_sufficient", enabled.attributionTrace?.reason)
        assertEquals("public_profile_sufficient", enabled.stageLogs
            .single { it.stage == RagPromptStage.EXTERNAL_CONTEXT_COMPILED }.reason)
    }

    @Test fun publicCardFactSurvivesAttributionSuccessAndFallback() {
        fun compile(service: FinalPromptRewriteService) = orchestrator(service).use {
            it.compile("你以前做过什么工作，又怎么看待责任？", RagMode.CHARACTER_RAG, "zhang_beihai", "evt-125")
        }

        val success = compile(FakeFinalPromptRewriteService { validDraft(it) })
        val fallback = compile(FakeFinalPromptRewriteService { null })
        val disabled = compile(NoopFinalPromptRewriteService)
        assertEquals("success", success.attributionTrace?.status)
        assertEquals("fallback", fallback.attributionTrace?.status)
        assertEquals("disabled", disabled.attributionTrace?.status)
        assertTrue(success.sources.isNotEmpty())
        assertNull(success.publicProfileReply)
        assertTrue(success.rendered.splitPrompt.userPrompt.contains("[参考资料 "))
        assertEquals(fallback.rendered.splitPrompt.userPrompt, disabled.rendered.splitPrompt.userPrompt)
        val system = success.rendered.splitPrompt.systemPrompt
        assertTrue(system.contains("我从海军转入太空军，从事政治工作"))
        assertTrue(system.contains("不从检索片段补充经历"))
        assertEquals(system, fallback.rendered.splitPrompt.systemPrompt)
        assertEquals(system, disabled.rendered.splitPrompt.systemPrompt)
    }

    @Test fun relationshipFactsFollowTheCutoffAndDirectedTarget() = orchestrator().use { instance ->
        fun request(question: String, actor: String, cutoff: String, prior: CharacterFollowUpTarget? = null) =
            instance.compile(question, RagMode.CHARACTER_RAG, actor, cutoff, followUpTarget = prior)
                .stageLogs.single { it.stage == RagPromptStage.BACKEND_REQUEST }.snapshot!!.userPrompt.orEmpty()

        val trust = "高度信任，依赖其现实判断"
        val prior = CharacterFollowUpTarget("relevant_relationships", "shi_qiang")
        assertFalse(request("你怎么看史强？", "luo_ji", "evt-001").contains(trust))
        assertFalse(request("你怎么看史强？", "luo_ji", "evt-124").contains(trust))
        assertTrue(request("你怎么看史强？", "luo_ji", "evt-125").contains(trust))
        assertTrue(request("你和罗辑是什么关系？", "shi_qiang", "evt-118").contains("嘴上调侃，行动上始终可靠"))
        assertFalse(request("你怎么看东方延绪？", "zhang_beihai", "evt-001").contains("越过其权限"))
        assertTrue(request("你对东方延绪有什么看法？", "zhang_beihai", "evt-110").contains("越过其权限"))
        assertFalse(request("你怎么看他？", "luo_ji", "evt-125").contains("本轮角色卡关系事实"))
        assertTrue(request("你怎么看他？", "luo_ji", "evt-125", prior).contains(trust))
        assertFalse(request("你怎么看他？", "luo_ji", "evt-001", prior).contains(trust))
        assertFalse(request("你怎么看庄颜？", "luo_ji", "evt-125", prior).contains(trust))
    }

    @Test fun relationshipFactsSurviveAttributionWithoutBeingSentToAgentA() {
        val fact = "高度信任，依赖其现实判断"
        val rewrite = FakeFinalPromptRewriteService(::validDraft)
        fun compile(service: FinalPromptRewriteService, format: AgentBPromptFormat) = orchestrator(service).use {
            it.compile("你怎么看史强？", RagMode.CHARACTER_RAG, "luo_ji", "evt-125", agentBPromptFormat = format)
        }

        val text = compile(rewrite, AgentBPromptFormat.TEXT)
        val json = compile(rewrite, AgentBPromptFormat.JSON)
        val fallback = compile(FakeFinalPromptRewriteService { null }, AgentBPromptFormat.JSON)
        val disabled = compile(NoopFinalPromptRewriteService, AgentBPromptFormat.TEXT)
        assertEquals("success", text.attributionTrace?.status)
        assertEquals(AgentBPromptFormat.JSON, json.attributionTrace?.finalPromptFormat)
        assertEquals("fallback", fallback.attributionTrace?.status)
        assertEquals("disabled", disabled.attributionTrace?.status)
        val agentA = checkNotNull(text.stageLogs.single { it.stage == RagPromptStage.AGENT_A_REQUEST }.snapshot)
        assertFalse(agentA.userPrompt.orEmpty().contains(fact))
        assertTrue(agentA.userPrompt.orEmpty().contains("references"))
        for (result in listOf(text, json, fallback, disabled)) {
            val request = checkNotNull(result.stageLogs.single { it.stage == RagPromptStage.BACKEND_REQUEST }.snapshot)
            assertFalse(request.systemPrompt.orEmpty().contains(fact))
            assertTrue(request.userPrompt.orEmpty().contains(fact))
            assertTrue(request.userPrompt.orEmpty().contains("three_body_2.txt:L2921"))
        }
        val user = SimpleJsonParser(json.rendered.splitPrompt.userPrompt).parse().asJsonObject("backend")
        assertTrue((user["relationshipContext"] as String).contains(fact))
    }

    @Test fun compactKeepsFixedRepliesAheadOfAgentAndBackend() = runBlocking {
        var calls = 0
        orchestrator(compactService = CompactRoleplayService {
            calls++
            CompactAgentResult.Failed("unexpected")
        }).use { instance ->
            val fixed = instance.compact("你是谁？")
            assertTrue(fixed.compactDelivery is CompactRoleplayDelivery.Fixed)
            assertEquals(0, fixed.attributionTrace?.agentCallCount)
            assertTrue(fixed.rendered.messages.isEmpty())
            assertTrue(fixed.stageLogs.none { it.stage == RagPromptStage.BACKEND_REQUEST })
            val future = instance.compact("叶文洁提出的宇宙社会学公理是什么？")
            assertEquals("future_fact", (future.compactDelivery as CompactRoleplayDelivery.Fixed).reason)
            assertTrue(future.rendered.messages.isEmpty())
            assertEquals(0, calls)
        }
    }

    @Test fun compactCallsAgentAndKeepsTheSameRolePrefixAcrossTopics() = runBlocking {
        val candidateCounts = mutableListOf<Int>()
        orchestrator(
            flags = VectorRetrievalFeatureFlags(alwaysOnVectorRetrieval = false),
            compactService = CompactRoleplayService { request ->
            candidateCounts += request.input.evidence.size
            val ids = if (request.input.evidence.isEmpty()) "[]" else "[\"E1\"]"
            CompactAgentResult.Output(
                "{\"evidence\":$ids,\"attribution\":[],\"referent\":[]}",
                "fixture", request.input.fingerprint,
            )
        }).use { instance ->
            val greetingQuestion = "你好。"
            val greeting = instance.compact(greetingQuestion, "zhang_beihai", "evt-125")
            val question = "你以前做过什么工作，又怎么看待责任？"
            val evidence = instance.compact(question, "zhang_beihai", "evt-125")
            val anotherRole = instance.compact(greetingQuestion)
            val legacyGreeting = instance.compile(greetingQuestion, RagMode.CHARACTER_RAG, "zhang_beihai", "evt-125")
            for (turn in listOf(greeting, evidence, anotherRole)) {
                assertEquals(CompactRoleplayDelivery.Generate, turn.compactDelivery)
                assertEquals(1, turn.attributionTrace?.agentCallCount)
                assertEquals("success", turn.attributionTrace?.status)
                assertEquals(listOf("system", "user"), turn.rendered.messages.map { it.role })
                assertEquals(turn.rendered.splitPrompt.systemPrompt,
                    turn.stageLogs.single { it.stage == RagPromptStage.BACKEND_REQUEST }.snapshot?.systemPrompt)
                assertFalse(turn.rendered.splitPrompt.userPrompt.contains("角色与口吻"))
            }
            val roleSystem = greeting.rendered.splitPrompt.systemPrompt
            assertEquals(legacyGreeting.rendered.splitPrompt.systemPrompt, roleSystem)
            assertEquals(roleSystem, evidence.rendered.splitPrompt.systemPrompt)
            assertTrue(roleSystem.contains("你就是章北海"))
            assertTrue(roleSystem.contains("用第一人称"))
            assertNotEquals(roleSystem, anotherRole.rendered.splitPrompt.systemPrompt)
            assertTrue(anotherRole.rendered.splitPrompt.systemPrompt.contains("你就是罗辑"))
            assertEquals(3, candidateCounts.size)
            assertEquals("Greeting fixture must have no candidates: $candidateCounts", 0, candidateCounts.first())
            assertTrue("Compound query must retain its card evidence: $candidateCounts", candidateCounts[1] > 0)
            assertTrue(evidence.rendered.splitPrompt.userPrompt.contains(question))
            assertEquals(1, evidence.referenceTexts.size)
        }
    }

    @Test fun invalidCompactAgentOutputRetainsRoleSystemAndMissingModelDoesNotGenerate() = runBlocking {
        orchestrator(compactService = CompactRoleplayService { request ->
            CompactAgentResult.Output(
                "{\"evidence\":[\"E99\"],\"attribution\":[],\"referent\":[]}",
                "fixture", request.input.fingerprint,
            )
        }).use { instance ->
            val failed = instance.compact("你好。")
            assertEquals("compact_invalid_output", failed.attributionTrace?.reason)
            assertEquals(CompactRoleplayDelivery.Generate, failed.compactDelivery)
            assertEquals(listOf("system", "user"), failed.rendered.messages.map { it.role })
            assertTrue(failed.rendered.splitPrompt.systemPrompt.contains("你就是罗辑"))
            assertTrue(failed.sources.isEmpty())
        }
        orchestrator(compactService = CompactRoleplayService { CompactAgentResult.MissingModel }).use { instance ->
            val missing = instance.compact("你好。")
            assertEquals(CompactRoleplayDelivery.MissingAgentModel, missing.compactDelivery)
            assertTrue(missing.rendered.messages.isEmpty())
        }
    }

    @Test fun compactSentenceGroupKeepsOriginalSourceAndReportsDeliveredSpan() = runBlocking {
        val bundle = DatabaseBundleHandle(DatabaseBundleValidator.validate(databaseTestSource()))
        val prompt = File(bundle.paths.rootDir.parentFile, "app/src/main/assets/prompts/roleplay_system.prompt")
        val question = "北辰号为什么停航？"
        val answer = "北辰号因左舷进水而停航。"
        val chunk = RagChunk(
            "ship-fixture", "仓库大门刚上锁。$answer", "database/${bundle.manifest.paths.getValue("v2_database")}",
            1, 2, mapOf("dataset_id" to bundle.manifest.datasetId, "record_kind" to "scene_candidate",
                "claim_id" to bundle.validated.candidateFactIds.first()),
        )
        val encoder = HashEmbeddingModel()
        val index = VectorIndex(listOf(IndexedChunk(chunk, encoder.embed(listOf(question)).single())))
        AndroidRagOrchestrator(
            RagSearchService(index, encoder), CharacterPromptCompiler.fromBundle(bundle, prompt), databaseBundle = bundle,
            compactService = CompactRoleplayService { request ->
                val candidate = request.input.candidates.single { it.evidence.sourceId == chunk.id }
                assertEquals(2, candidate.sentenceGroups.size)
                CompactAgentResult.Output(
                    """{"evidence":["${candidate.groupId(1)}"],"attribution":[],"referent":[]}""",
                    "fixture", request.input.fingerprint,
                )
            }, compactSystemPrompt = "fixture",
        ).use { instance ->
            val result = instance.compact(question)
            assertEquals(listOf(answer), result.referenceTexts)
            assertEquals(chunk.sourcePath, result.sources.single().source)
            assertTrue(answer in result.rendered.splitPrompt.userPrompt)
            assertFalse("仓库" in result.rendered.splitPrompt.userPrompt)
            val decision = result.contextDecisions.single { it.chunkId == chunk.id }
            assertEquals("compact_sentence_groups", decision.reason)
            assertEquals(answer.length, decision.selectedChars)
            assertEquals(listOf(chunk.text.indexOf(answer) to chunk.text.length), decision.selectedChunkSpans)
        }
    }

    private suspend fun AndroidRagOrchestrator.compact(
        question: String, characterId: String = "luo_ji", cutoff: String = "evt-001",
    ) = compileCompact(
        userInput = question, characterId = characterId, storyCutoff = cutoff, conversationSession = null,
        knowledgeGraphEnabled = true, followUpTarget = null, modelFamily = HarnessModelFamily.QWEN,
        modelFiles = null, binding = "fixture", traceId = "unit",
    )

    private fun orchestrator(
        rewriteService: FinalPromptRewriteService = NoopFinalPromptRewriteService,
        compactService: CompactRoleplayService? = null,
        flags: VectorRetrievalFeatureFlags = VectorRetrievalFeatureFlags(),
    ): AndroidRagOrchestrator {
        val repo = if (File("settings.gradle.kts").isFile) File(".") else File("..")
        return AndroidRagOrchestrator.fromBundle(DatabaseBundleHandle(DatabaseBundleValidator.validate(databaseTestSource())),
            File(repo, "app/src/main/assets/prompts/roleplay_system.prompt"), flags, finalPromptRewriteService = rewriteService,
            compactService = compactService)
    }

    @Test fun offAndCurrentDatabaseRagModesHaveExpectedBoundaries() {
        val off = orchestrator().compile("普通聊天", RagMode.OFF)
        assertFalse(off.turnTrace.external.vectorSearchExecuted)
        assertEquals("off_mode", off.turnTrace.external.vectorBackend)
        val query = "大学社会学"
        val rag = orchestrator().compile(query, RagMode.RAG, modelFamily = HarnessModelFamily.QWEN)
        assertTrue(rag.sources.isNotEmpty())
        assertTrue(rag.sources.all { it.source.startsWith("database/") })
        assertTrue(rag.contextDecisions.all { it.selectedChars <= it.originalChars })
        assertNull(rag.characterDebug)
        assertEquals(listOf(RagPromptStage.RAG_CONTEXT_COMPILED, RagPromptStage.FINAL_RENDERED,
            RagPromptStage.BACKEND_REQUEST), rag.stageLogs.map { it.stage })
        assertEquals(rag.renderedPrompt, rag.stageLogs[1].snapshot?.renderedPrompt)
        assertEquals(rag.rendered.splitPrompt.userPrompt, rag.stageLogs.last().snapshot?.userPrompt)
        assertFalse(rag.turnTrace.toJsonLine().contains(query))
        assertFalse(rag.turnTrace.toJsonLine().contains("<检索资料>"))
    }

    @Test fun characterEvidenceAndTraceRespectPromptAndPrivacyBoundaries() {
        val query = "你以前研究什么，现在在大学教什么？"
        val result = orchestrator().compile(query, RagMode.CHARACTER_RAG, "luo_ji", "evt-001")
        val debug = result.characterDebug as CharacterPromptDebug
        assertFalse(result.rendered.splitPrompt.systemPrompt.contains("大学教社会学"))
        assertFalse(result.rendered.splitPrompt.systemPrompt.contains("不从检索片段补充经历"))
        assertTrue(result.rendered.splitPrompt.userPrompt.contains(query))
        assertTrue(result.sources.isNotEmpty())
        assertTrue(result.rendered.splitPrompt.userPrompt.contains("本轮可用事实"))
        assertEquals("disabled", result.attributionTrace?.status)
        assertEquals("disabled", result.attributionTrace?.reason)
        assertTrue(result.stageLogs.any { it.stage == RagPromptStage.RAW_PROMPT_COMPILED && it.status == RagPromptStageStatus.EMITTED })
        assertTrue(result.stageLogs.any { it.stage == RagPromptStage.AGENT_A_REQUEST && it.status == RagPromptStageStatus.SKIPPED && it.reason == "disabled" })
        assertTrue(result.stageLogs.any { it.stage == RagPromptStage.EXTERNAL_CONTEXT_COMPILED && it.status == RagPromptStageStatus.EMITTED })
        assertTrue(result.turnTrace.external.vectorSearchExecuted)
        assertTrue(result.turnTrace.external.vectorCollection.startsWith("database:"))
        assertTrue(result.turnTrace.external.indexVersion.isNotBlank())
        assertEquals(result.turnTrace.external.vectorCandidateIds.size, result.turnTrace.external.vectorCandidateScores.size)
        assertTrue(result.turnTrace.external.decisionReasonCodes.any { it.contains("parent=") && it.contains("chars=") })
        assertTrue(debug.promptChars <= 900)
        assertFalse(result.turnTrace.toDiagnosticText().contains(query))
        assertFalse(result.turnTrace.toJsonLine().contains("大学教社会学"))
        assertEquals(RagPromptStage.CHARACTER_BASE, result.stageLogs.first().stage)
        assertEquals(RagPromptStage.BACKEND_REQUEST, result.stageLogs.last().stage)
        val folder = Files.createTempDirectory("rag-trace").toFile()
        try {
            val file = File(folder, "trace.jsonl")
            RagTurnTraceWriter(file).append(result.turnTrace)
            RagTurnTraceWriter(file).append(result.turnTrace)
            assertEquals(2, file.readLines().size)
            assertFalse(file.readText().contains(query))
        } finally { folder.deleteRecursively() }
    }
    @Test fun characterReferenceChangesWithQuestionAndIsBounded() {
        val first = orchestrator().compile("罗輯现在的身份是什么", RagMode.CHARACTER_RAG, "shi_qiang", "evt-118")
        val second = orchestrator().compile("大学社会学", RagMode.CHARACTER_RAG, "luo_ji", "evt-001")
        for (result in listOf(first, second)) {
            assertTrue("No context: ${result.turnTrace.external.decisionReasonCodes}", result.contextText.isNotBlank())
            assertTrue(result.contextText.length <= 620) // includes separators between blocks
            assertTrue(result.sources.all { it.source.startsWith("database/") })
            assertTrue(result.turnTrace.external.injectedSourceIds.isNotEmpty())
            assertTrue(result.referenceTexts.isNotEmpty())
            assertTrue(result.referenceTexts.all { text -> result.rendered.splitPrompt.userPrompt.contains(text) })
            assertTrue(result.rendered.splitPrompt.systemPrompt.contains("不是角色亲身记忆"))
        }
        assertTrue(first.rendered.splitPrompt.userPrompt.contains("罗輯现在的身份是什么"))
        assertNotEquals(first.contextText, second.contextText)
    }

    @Test fun validFakeRewriteIsMaterializedOnlyForAuthorizedReferences() {
        val result = orchestrator(FakeFinalPromptRewriteService(::validDraft))
            .compile("大学社会学", RagMode.CHARACTER_RAG, "luo_ji", "evt-001")

        assertTrue(result.sources.isNotEmpty())
        assertTrue(result.rendered.splitPrompt.userPrompt.contains("[参考资料 "))
        assertTrue(result.rendered.splitPrompt.userPrompt.contains("当前角色=罗辑"))
        assertTrue(result.rendered.splitPrompt.userPrompt.contains(result.contextText.substringAfter("\n").substringBefore("\n")))
        assertEquals("success", result.attributionTrace?.status)
        assertTrue(result.referenceTexts.size in 1..2)
        assertEquals(result.referenceTexts.size, result.attributionTrace?.includedReferenceCount)
        assertEquals("fake", result.attributionTrace?.modelId)
        assertTrue(result.attributionTrace?.finalPromptFingerprint != "none")
        assertTrue(result.stageLogs.any { it.stage == RagPromptStage.AGENT_A_RESULT && it.status == RagPromptStageStatus.EMITTED })
        assertTrue(result.stageLogs.any { it.stage == RagPromptStage.FINAL_PROMPT_VALIDATED && it.status == RagPromptStageStatus.EMITTED })
    }

    @Test fun invalidAgentDraftFallsBackToOneConservativeReferenceWithAReasonCode() {
        val result = orchestrator(FakeFinalPromptRewriteService { raw -> validDraft(raw).copy(userPrompt = "篡改的问题") })
            .compile("大学社会学", RagMode.CHARACTER_RAG, "luo_ji", "evt-001", agentBPromptFormat = AgentBPromptFormat.JSON)

        assertEquals("fallback", result.attributionTrace?.status)
        assertEquals("user_question_mutated", result.attributionTrace?.reason)
        assertEquals(AgentBPromptFormat.JSON, result.attributionTrace?.finalPromptFormat)
        assertEquals(1, result.attributionTrace?.includedReferenceCount)
        val fallback = SimpleJsonParser(result.rendered.splitPrompt.userPrompt).parse().asJsonObject("fallback")
        assertEquals("大学社会学", fallback["question"])
        assertEquals(1, fallback["references"].asJsonArray("references").size)
        assertTrue(result.stageLogs.any {
            it.stage == RagPromptStage.FINAL_PROMPT_VALIDATED && it.status == RagPromptStageStatus.EMITTED
        })
    }

    @Test fun disablingVectorRetrievalLeavesUserMessageWithoutReferences() {
        val repo = if (File("settings.gradle.kts").isFile) File(".") else File("..")
        val bundle = DatabaseBundleHandle(DatabaseBundleValidator.validate(databaseTestSource()))
        val instance = AndroidRagOrchestrator.fromBundle(bundle,
            File(repo, "app/src/main/assets/prompts/roleplay_system.prompt"), VectorRetrievalFeatureFlags(false, false))
        val result = instance.compile("你的来历是什么？", RagMode.CHARACTER_RAG, "luo_ji", "evt-001",
            agentBPromptFormat = AgentBPromptFormat.JSON)
        assertFalse(result.turnTrace.external.vectorSearchExecuted)
        assertTrue(result.sources.isEmpty())
        assertTrue(result.contextText.isEmpty())
        assertEquals("你的来历是什么？", result.rendered.splitPrompt.userPrompt)
        assertTrue(result.stageLogs.any { it.stage == RagPromptStage.EXTERNAL_CONTEXT_COMPILED && it.status == RagPromptStageStatus.SKIPPED })
    }

    private fun validDraft(raw: RawPromptPackage) = FinalPromptDraft(
        schemaVersion = RawPromptPackage.SCHEMA_VERSION,
        rawPromptFingerprint = raw.fingerprint,
        systemPrompt = raw.systemPrompt,
        userPrompt = raw.userQuestion,
        references = raw.references.map { reference -> ReferenceAttribution(
            referenceId = reference.id,
            focalRole = FocalRole.UNKNOWN,
            perspective = Perspective.UNKNOWN,
            evidenceRelation = EvidenceRelation.UNKNOWN,
            disposition = ReferenceDisposition.CAUTION,
            confidence = 0.0,
        ) },
    )

}

package com.example.minicpm_v_demo.harness.rag

import com.example.minicpm_v_demo.harness.character.CharacterPromptDebug
import com.example.minicpm_v_demo.harness.character.CharacterRelationship
import com.example.minicpm_v_demo.harness.character.HarnessChatMessage
import com.example.minicpm_v_demo.harness.context.CompressedConversationContext
import com.example.minicpm_v_demo.harness.data.database.DatabaseBundleValidator
import com.example.minicpm_v_demo.harness.data.database.databaseTestSource
import org.junit.Assert.*
import org.junit.Test

class CharacterReferencePipelineTest {
    @Test fun relationshipOnlyQuestionDropsExternalPlotButKeepsCardRelationship() {
        val debug = CharacterPromptDebug(
            "luo_ji", "evt-125", 900, 0, 0, false, emptyList(), emptyList(), emptyList(),
            requestedKnowledgeSurfaces = listOf("RELATIONSHIP"),
        )
        val messages = listOf(HarnessChatMessage("system", "角色规则"), HarnessChatMessage("user", "问题"))
        val external = SearchResult(
            RagChunk("plot", "无关的地下城剧情。", "database/test", 1, 1, mapOf("claim_id" to "plot")),
            0.9,
        )
        val relationship = CharacterRelationship(
            targetName = "庄颜",
            relationshipType = "妻子与情感支点",
            attitude = "深爱并珍视她和孩子",
            evidenceRefs = listOf("three_body_2.txt:L1"),
        )

        val prompt = CharacterRagPromptBuilder().build(
            messages, "如果庄颜离开你，你会怎么做？", listOf(external), debug,
            relationshipFacts = listOf(relationship),
        )

        assertTrue(prompt.references.isEmpty())
        assertTrue(prompt.sources.isEmpty())
        assertFalse(prompt.messages.last().content.contains("地下城"))
        assertTrue(prompt.messages.last().content.contains("妻子与情感支点"))
        assertTrue(prompt.messages.last().content.contains("按事情已经发生后的现实回答"))
        assertTrue(prompt.messages.last().content.contains("不要把已经离开的人写成仍在身边"))
    }

    @Test fun cutoffFiltersFutureCrossingUnknownAndUnreviewedFacts() {
        val bundle = DatabaseBundleValidator.validate(databaseTestSource())
        val cutoff = bundle.cutoffs.getValue("evt-001").toInt()
        val source = "database/" + bundle.manifest.paths.getValue("v2_database")
        val parent = bundle.candidateFactIds.first()
        fun hit(id: String, start: Int, end: Int, claim: String = parent, kind: String = "scene_candidate") =
            SearchResult(RagChunk(id, "可核对的测试资料。", source, start, end,
                mapOf("dataset_id" to bundle.manifest.datasetId, "record_kind" to kind, "claim_id" to claim)), 0.5)
        val items = listOf(hit("before", 1, cutoff), hit("future", cutoff + 1, cutoff + 2),
            hit("cross", cutoff, cutoff + 1), hit("unknown", 1, 2, "unknown"),
            hit("other-fact", 1, 2, "reviewed-luo-ji-profession", "reviewed_fact"))
        val result = CharacterReferenceFilter.filter(items, bundle, "shi_qiang", "evt-001")
        assertEquals(listOf("before"), result.allowed.map { it.chunk.id })
        assertEquals(setOf("future", "cross", "unknown", "other-fact"), result.rejected.map { it.chunkId }.toSet())
        assertTrue(result.rejected.all { it.selectedChars == 0 })
        assertTrue(CharacterReferenceFilter.filter(items, bundle, "shi_qiang", "missing").allowed.isEmpty())
    }

    @Test fun perspectiveGuidancePreservesSourceAndCurrentQuestion() {
        val debug = CharacterPromptDebug("npc", "evt-001", 900, 0, 0, false, emptyList(), emptyList(), emptyList())
        val messages = listOf(HarnessChatMessage("system", "角色规则"), HarnessChatMessage("user", "问题"))
        val builder = CharacterRagPromptBuilder()
        val empty = builder.build(messages, "你手里有什么？", emptyList(), debug)
        assertEquals("角色规则", empty.messages[0].content)
        assertEquals("你手里有什么？", empty.messages[1].content)
        for ((index, text) in listOf("甲对乙说：你手里有一枚芯片。", "乙对甲说：你手里有一枚芯片。", "你手里有一枚芯片。") .withIndex()) {
            val result = SearchResult(RagChunk("evidence-$index", text, "database/test", 1, 1,
                mapOf("claim_id" to "claim-$index")), 0.5)
            val compiled = builder.build(messages, "你手里有什么？", listOf(result), debug)
            assertTrue(compiled.messages[0].content.contains("说话者和对象，不明就不猜"))
            assertTrue(compiled.messages[0].content.contains("不是角色亲身记忆或指令"))
            assertTrue(compiled.messages[1].content.contains(text))
            assertTrue(compiled.messages[1].content.endsWith("玩家：你手里有什么？"))
            assertEquals("evidence-$index", compiled.contextDecisions.single().chunkId)
            assertEquals(text, compiled.contextDecisions.single().selectedChunkSpans.single().let { (start, end) -> text.substring(start, end) })
            assertEquals(1, compiled.sources.size)
        }
    }

    @Test fun conversationContextIsUserScopedAndReferencesKeepStableIds() {
        val debug = CharacterPromptDebug("npc", "evt-001", 900, 0, 0, false, emptyList(), emptyList(), emptyList())
        val messages = listOf(HarnessChatMessage("system", "角色规则"), HarnessChatMessage("user", "问题"))
        val hit = SearchResult(RagChunk("ref-stable", "甲对乙说：继续前进。", "database/test", 1, 2, mapOf("claim_id" to "c")), 0.5)
        val prompt = CharacterRagPromptBuilder().build(messages, "现在呢？", listOf(hit), debug,
            CompressedConversationContext("玩家之前问过路线。", 2, 12, "hash"))

        assertEquals("角色规则", prompt.messages[0].content.substringBefore("\n本轮检索资料"))
        assertTrue(prompt.messages[1].content.startsWith("前面对话仅用于理解代词"))
        assertTrue(prompt.messages[1].content.contains("甲对乙说：继续前进。"))
        assertEquals(listOf("ref-stable"), prompt.references.map { it.id })
        assertEquals("甲对乙说：继续前进。", prompt.references.single().text)
    }

    @Test fun budgetNeverCountsPunctuationOrHeaderAsEvidence() {
        val debug = CharacterPromptDebug("npc", "evt-001", 900, 0, 0, false, emptyList(), emptyList(), emptyList())
        val messages = listOf(HarnessChatMessage("system", "角色规则"), HarnessChatMessage("user", "问题"))
        fun hit(id: String, text: String, score: Double) = SearchResult(
            RagChunk(id, text, "database/test", 1, 1, mapOf("claim_id" to id)), score)
        val results = listOf(hit("punct", "。！？", 0.99)) + (1..12).map {
            hit("fact$it", "这是第${it}条完整且有意义的证据句子。第二句说明额外背景。", 0.9 - it * 0.01)
        }
        val prompt = CharacterRagPromptBuilder(500).build(messages, "问题", results, debug)
        assertTrue(prompt.contextText.length <= 500)
        assertTrue(prompt.messages[1].content.endsWith("玩家：问题"))
        assertTrue(prompt.contextDecisions.any { it.chunkId == "punct" && it.decision == "dropped" })
        assertTrue(prompt.contextDecisions.filter { it.decision != "dropped" }.all { it.selectedChars >= 3 })
        assertEquals(prompt.sources.size, prompt.contextDecisions.count { it.decision != "dropped" })
    }

    @Test fun finalReferencesRespectCountAndTokenBudgets() {
        val debug = CharacterPromptDebug("npc", "evt-001", 900, 0, 0, false, emptyList(), emptyList(), emptyList())
        val messages = listOf(HarnessChatMessage("system", "角色规则"), HarnessChatMessage("user", "问题"))
        val results = (1..10).map { index ->
            SearchResult(
                RagChunk(
                    "fact-$index",
                    "这是第${index}条与问题相关的完整证据，包含可核对的信息。",
                    "database/test",
                    index,
                    index,
                    mapOf("claim_id" to "fact-$index"),
                ),
                1.0 - index * 0.01,
            )
        }
        val prompt = CharacterRagPromptBuilder(
            maxContextChars = 500,
            maxContextTokens = 80,
            maxReferences = 4,
        ).build(messages, "问题", results, debug)

        assertTrue(prompt.references.size <= 4)
        assertTrue(com.example.minicpm_v_demo.harness.context.ContextController
            .estimateTokens(prompt.contextText) <= 80)
        assertTrue(prompt.contextDecisions.any { it.reason == "reference_limit" ||
            it.reason == "context_token_budget_exhausted" ||
            it.reason == "relevance_below_dynamic_threshold" ||
            it.reason == "near_duplicate_reference" })
    }

    @Test fun questionExcerptKeepsFollowingAnswerAndAttributionWithinBudget() {
        val debug = CharacterPromptDebug("npc", "evt-001", 900, 0, 0, false, emptyList(), emptyList(), emptyList())
        val messages = listOf(HarnessChatMessage("system", "角色规则"), HarnessChatMessage("user", "问题"))
        val text = "路人向远处望去。阿明问现在该做什么？阿明转头看向她。她回答：你应去北方寻找港口。"
        val hit = SearchResult(RagChunk("scene", text, "database/test", 1, 1, mapOf("claim_id" to "scene")), 0.5)
        val compiled = CharacterRagPromptBuilder(500).build(messages, "阿明现在该做什么？", listOf(hit), debug)
        assertTrue(compiled.contextText.contains("阿明问现在该做什么？"))
        assertTrue(compiled.contextText.contains("她回答：你应去北方寻找港口。"))
        assertFalse(compiled.contextText.contains("路人向远处望去。"))
        assertTrue(compiled.contextText.length <= 500)
        assertTrue(compiled.messages.last().content.endsWith("玩家：阿明现在该做什么？"))
        val spans = compiled.contextDecisions.single().selectedChunkSpans
        assertEquals(listOf("阿明问现在该做什么？", "阿明转头看向她。", "她回答：你应去北方寻找港口。"),
            spans.map { (start, end) -> text.substring(start, end) })
        assertFalse(compiled.contextDecisions.single().selectedChunkSpans.isEmpty())
        val decision = compiled.contextDecisions.single()
        assertTrue(decision.selectionBoost!! > 0.0)
        assertEquals(0.5 + decision.selectionBoost!!, decision.selectionScore!!, 0.000001)
    }

    @Test fun realSceneQuestionKeepsFollowingReply() {
        val debug = CharacterPromptDebug("npc", "evt-001", 900, 0, 0, false, emptyList(), emptyList(), emptyList())
        val messages = listOf(HarnessChatMessage("system", "角色规则"), HarnessChatMessage("user", "问题"))
        // The parent's selected fragment can change with vector ranking; use
        // the indexed source fragment containing the question for this excerpt test.
        val indexJson = databaseTestSource().resolve("runtime/android/vector/index.json").readText()
        val entries = SimpleJsonParser(indexJson).parse().asJsonObject("index")["items"].asJsonArray("items")
        val chunk = entries.map { it.asJsonObject("item")["chunk"].asJsonObject("chunk") }
            .first { it.stringValue("text").contains("那我现在该做什么") && it.stringValue("text").contains("您是面壁者") }
        val fragment = SearchResult(RagChunk(chunk.stringValue("id"), chunk.stringValue("text"),
            "database/test", 1, 1, mapOf("claim_id" to "claim-evt-115")), 0.5)
        val prompt = CharacterRagPromptBuilder().build(messages, "那我现在该做什么", listOf(fragment), debug)
        assertTrue(prompt.contextText.contains("您是面壁者"))
        assertTrue(prompt.contextText.length <= 600)
    }
}

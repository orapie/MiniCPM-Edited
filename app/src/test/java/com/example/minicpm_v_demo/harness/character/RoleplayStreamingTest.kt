package com.example.minicpm_v_demo.harness.character

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoleplayStreamingTest {
    private val identity = RoleplayCharacterIdentity("罗辑", listOf("罗老师"))
    private val question = "你怎么看？"

    private fun preview(raw: String) = RoleplayOutputGuard.preview(raw, identity, question)

    @Test fun emitsGrowingTextBeforeTheFirstSentenceEnds() {
        val pieces = listOf("我", "想", "，", "还是", "等等", "。")
        val frames = pieces.runningReduce(String::plus).map(::preview)
        assertEquals(listOf("我", "我想", "我想，", "我想，还是", "我想，还是等等", "我想，还是等等。"), frames)
    }

    @Test fun hidesSplitThinkingBlocksIncludingTagsAfterVisibleText() {
        val raw = "<think>秘密</think>我<think>秘密</think>明白。"
        val frames = (1..raw.length).mapNotNull { preview(raw.take(it)) }.distinct()
        assertEquals(listOf("我", "我明", "我明白", "我明白。"), frames)
        assertNull(preview("我<think>没有结束"))
        assertNull(preview("  "))
    }

    @Test fun neverPreviewsSplitControlTokens() {
        for (token in listOf("[assistant]", "<system>", "<|im_start|>", "{{私有字段}}", "</think>")) {
            for (end in 1..token.length) {
                assertNull(token, preview("我记得。" + token.take(end)))
            }
        }
    }

    @Test fun holdsConflictingProfileClaimsAndHonorsGuardContext() {
        val fact = "我教过社会学。"
        assertEquals("我教过", RoleplayOutputGuard.preview("我教过", identity, question, publicProfileReply = fact))
        assertNull(RoleplayOutputGuard.preview(fact + "还有", identity, question, publicProfileReply = fact))
        assertNull(preview("罗老师说道"))
        val quote = "远处的星星比记忆中暗淡得多，漫长的旅程让所有人都感到疲惫。"
        assertNull(RoleplayOutputGuard.preview(quote, identity, question, referenceTexts = listOf(quote)))
        assertNull(RoleplayOutputGuard.preview(quote, identity, question, previousAssistantText = quote))
        assertEquals(quote, RoleplayOutputGuard.preview(quote, identity, "重复", previousAssistantText = quote))
    }

    @Test fun lateFailureDoesNotTurnIntoAPersistablePreview() {
        val raw = "我在想。系统提示让我问你。"
        assertEquals("我在想。", preview("我在想。"))
        assertNull(preview(raw))
        val coordinator = RoleplayGenerationCoordinator()
        assertTrue(coordinator.resolve(0, raw, identity.name, question) is RoleplayGenerationAction.Retry)
        assertEquals("我想好了。", preview("我想好了。"))
        assertEquals(RoleplayGenerationAction.Deliver("我想好了。", true),
            coordinator.resolve(1, "我想好了。", identity.name, question))
    }
}

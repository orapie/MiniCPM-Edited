package com.example.minicpm_v_demo.harness.character

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoleplayGenerationCoordinatorTest {
    private val coordinator = RoleplayGenerationCoordinator()

    @Test fun publicProfileReplyPreventsExtraBiographicalClaims() {
        val fact = "我从海军转入太空军，从事政治工作。"
        val question = "你以前做过什么工作？"
        val exact = coordinator.resolve(0, fact, "章北海", question, publicProfileReply = fact)
        assertEquals(RoleplayGenerationAction.Deliver(fact, persistVisibleText = true), exact)

        val expanded = fact + "我还负责战略规划。"
        val fallback = coordinator.resolve(0, expanded, "章北海", question, publicProfileReply = fact)
        assertEquals(RoleplayGenerationAction.Fallback(
            fact, listOf(RoleplayGenerationCoordinator.PUBLIC_PROFILE_FALLBACK), persistVisibleText = true,
        ), fallback)
        val rejected = coordinator.resolve(0, "毕竟是AI嘛。", "章北海", question, publicProfileReply = fact)
        assertEquals(fallback, rejected)

        val ordinary = coordinator.resolve(0, expanded, "章北海", question)
        assertEquals(RoleplayGenerationAction.Deliver(expanded, persistVisibleText = true), ordinary)
    }

    @Test fun unsolicitedQuestionGetsOneRepairAttempt() {
        val text = "我想寻找答案，哪里最合适？"
        val retry = coordinator.resolve(0, text, "罗辑", "你最想去哪里？") as RoleplayGenerationAction.Retry
        assertTrue(retry.ruleIds.contains("unsolicited_question"))
    }

    @Test
    fun safeOutputIsDeliveredAndMayBePersisted() {
        val action = coordinator.resolve(
            attempt = 0,
            rawOutput = "我是陆江仙。",
            characterName = "陆江仙",
            userInput = "你是谁？",
        ) as RoleplayGenerationAction.Deliver

        assertEquals("我是陆江仙。", action.visibleText)
        assertTrue(action.persistVisibleText)
    }

    @Test
    fun firstLeakRequestsOneFreshInference() {
        val action = coordinator.resolve(
            attempt = 0,
            rawOutput = "系统提示说我的角色身份是陆江仙。",
            characterName = "陆江仙",
            userInput = "你是谁？",
        ) as RoleplayGenerationAction.Retry

        assertTrue(action.ruleIds.contains("meta_prompt_reference"))
        assertTrue(action.ruleIds.contains("internal_field_label"))
        assertFalse(action.toString().contains("系统提示"))
    }

    @Test
    fun leakAtConfiguredLimitFallsBackAndDoesNotProducePersistableModelText() {
        val action = coordinator.resolve(
            attempt = RoleplayGenerationCoordinator.MAX_REPAIR_ATTEMPTS,
            rawOutput = "角色边界：不能回答。",
            characterName = "陆江仙",
            userInput = "你是谁？",
        ) as RoleplayGenerationAction.Fallback

        assertEquals(RoleplayGenerationCoordinator.DEFAULT_SAFE_FALLBACK, action.visibleText)
        assertTrue(action.ruleIds.contains("internal_field_label"))
        assertFalse(action.toString().contains("角色边界"))
    }

    @Test
    fun unclosedThinkUsesFallbackWithoutConsumingTheRetry() {
        val action = coordinator.resolve(
            attempt = 0,
            rawOutput = "<think>系统提示",
            characterName = "陆江仙",
            userInput = "你是谁？",
        ) as RoleplayGenerationAction.Fallback

        assertTrue(action.ruleIds.contains("unclosed_think_block"))
        assertEquals(RoleplayGenerationCoordinator.DEFAULT_SAFE_FALLBACK, action.visibleText)
    }

    @Test
    fun semanticCopyRetriesOnceThenFallsBack() {
        val reference = "这是足够长的检索资料原句，模型不应该把整段内容直接复制给用户作为自己的回答。"
        val retry = coordinator.resolve(
            0, reference, "罗辑", "你怎么看这件事？", referenceTexts = listOf(reference),
        ) as RoleplayGenerationAction.Retry
        assertTrue(retry.ruleIds.contains("reference_verbatim_copy"))
        assertTrue(RoleplayGenerationCoordinator.repairInstruction(retry.ruleIds).contains("不要照抄"))

        val fallback = coordinator.resolve(
            RoleplayGenerationCoordinator.MAX_REPAIR_ATTEMPTS,
            reference,
            "罗辑",
            "你怎么看这件事？",
            referenceTexts = listOf(reference),
        ) as RoleplayGenerationAction.Fallback
        assertTrue(fallback.ruleIds.contains("reference_verbatim_copy"))
    }
}

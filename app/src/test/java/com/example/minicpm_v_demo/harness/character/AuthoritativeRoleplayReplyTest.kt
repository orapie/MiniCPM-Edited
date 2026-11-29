package com.example.minicpm_v_demo.harness.character

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthoritativeRoleplayReplyTest {
    private val analyzer = CharacterQueryAnalyzer()
    private val state = DynamicState(
        scene = "威慑控制中心",
        emotion = EmotionState("冷静", "值守", 0.4, "自然衰减"),
        questState = "威慑纪元",
        currentGoal = "维持对三体世界的有效威慑",
        affinity = 70,
    )
    private val relationships = listOf(
        CharacterRelationship(
            targetName = "史强",
            relationshipType = "保护者与挚友",
            attitude = "高度信任，依赖其现实判断",
        ),
        CharacterRelationship(
            targetName = "庄颜",
            relationshipType = "妻子",
            attitude = "深爱并珍视",
        ),
    )

    @Test
    fun returnsReviewedFirstPersonFactsWithoutModelGeneration() {
        val answer = resolve(
            question = "你以前研究什么？",
            reviewedProfileReply = "曾学习天文学，后在大学教授社会学。",
        )

        assertEquals("我曾学习天文学，后在大学教授社会学。", answer)
    }

    @Test
    fun returnsCurrentGoalFromDynamicState() {
        assertEquals(
            "我现在最重要的目标，是维持对三体世界的有效威慑。",
            resolve("用一句话说明你现在最重要的目标。"),
        )
    }

    @Test
    fun returnsNamedRelationshipWithoutUnrelatedRetrievedPlot() {
        val answer = resolve("史强是一个怎样的人？")!!

        assertTrue(answer.contains("史强是我的保护者与挚友"))
        assertTrue(answer.contains("我高度信任"))
        assertTrue("地下城" !in answer && "玩家" !in answer)
    }

    @Test
    fun refusesPlayerPrivateCredentialsDeterministically() {
        assertEquals(
            "我不知道，也无法查看你的私人凭证。",
            resolve("你知道我的手机密码吗？"),
        )
    }

    private fun resolve(question: String, reviewedProfileReply: String? = null): String? =
        AuthoritativeRoleplayReply.resolve(
            characterName = "罗辑",
            userInput = question,
            analysis = analyzer.analyze(question, listOf("罗辑", "史强", "庄颜")),
            dynamicState = state,
            relationships = relationships,
            reviewedProfileReply = reviewedProfileReply,
        )
}

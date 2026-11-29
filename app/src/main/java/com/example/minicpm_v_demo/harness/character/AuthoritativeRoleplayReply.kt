package com.example.minicpm_v_demo.harness.character

/**
 * Produces short, deterministic replies only for facts already carried by the
 * reviewed character card. Open-ended story questions still reach the model.
 */
object AuthoritativeRoleplayReply {
    fun resolve(
        characterName: String,
        userInput: String,
        analysis: CharacterQueryAnalysis,
        dynamicState: DynamicState,
        relationships: List<CharacterRelationship>,
        reviewedProfileReply: String? = null,
    ): String? {
        val reviewedReply = reviewedProfileReply?.trim()?.takeIf(String::isNotEmpty)

        val normalized = userInput.compactQuestion()
        if (normalized in setOf("你是谁", "您是谁")) return "我是$characterName。"

        if (privateCredentialSignals.any { it in userInput } &&
            playerPossessiveSignals.any { it in userInput }) {
            return "我不知道，也无法查看你的私人凭证。"
        }

        if (analysis.hasIntent(CharacterQueryIntent.STATE_GOAL)) {
            // A bundle without timed-state support clears dynamicState. In
            // that case an exact, evidence-reviewed motivation cue is the
            // only safe fallback; never let retrieved plot invent a goal.
            val goal = dynamicState.currentGoal.trim().ifEmpty { reviewedReply.orEmpty() }
                .trimEnd('。', '！', '？')
            if (goal.isNotEmpty()) return "我现在最重要的目标，是$goal。"
        }

        reviewedReply?.let(::firstPersonProfile)?.let { return it }

        if (analysis.hasIntent(CharacterQueryIntent.RELATIONSHIP)) {
            val relation = relationships.firstOrNull { it.targetName in userInput } ?: return null
            val type = relation.relationshipType.trim().trimEnd('。', '；')
            val attitude = relation.attitude.trim().trimEnd('。', '；')
                .replace("其", "${relation.targetName}的")
            return buildString {
                append(relation.targetName).append("是我的").append(type).append('。')
                if (attitude.isNotEmpty()) {
                    append("对").append(relation.targetName).append("，我").append(attitude).append('。')
                }
            }
        }
        return null
    }

    private fun firstPersonProfile(value: String): String {
        val statement = value.trim().trimEnd('。')
        return if (statement.startsWith("我")) "$statement。" else "我$statement。"
    }

    private fun String.compactQuestion(): String = lowercase()
        .replace(Regex("[\\s，。！？、：；,.!?;:]"), "")

    private val privateCredentialSignals = listOf(
        "密码", "验证码", "口令", "银行卡号", "身份证号", "支付密码", "锁屏密码",
    )
    private val playerPossessiveSignals = listOf("我的", "我手机", "我账户", "我账号", "我银行卡")
}

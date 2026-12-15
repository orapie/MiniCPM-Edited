package com.example.minicpm_v_demo.harness.character

/** Phase-0/2 stable severity taxonomy for roleplay output observation and guarding. */
enum class RoleplayLeakSeverity {
    OBSERVATION,
    WARNING,
    HIGH,
}

enum class RoleplayLeakRule(
    val id: String,
    val severity: RoleplayLeakSeverity,
) {
    EMPTY_VISIBLE_OUTPUT("empty_visible_output", RoleplayLeakSeverity.OBSERVATION),
    UNCLOSED_THINK_BLOCK("unclosed_think_block", RoleplayLeakSeverity.HIGH),
    ASSISTANT_IDENTITY("assistant_identity", RoleplayLeakSeverity.HIGH),
    META_PROMPT_REFERENCE("meta_prompt_reference", RoleplayLeakSeverity.HIGH),
    INTERNAL_FIELD_LABEL("internal_field_label", RoleplayLeakSeverity.HIGH),
    TEMPLATE_TOKEN("template_token", RoleplayLeakSeverity.HIGH),
    UNSOLICITED_QUESTION("unsolicited_question", RoleplayLeakSeverity.HIGH),
    SELF_SECOND_PERSON_NARRATION("self_second_person_narration", RoleplayLeakSeverity.HIGH),
    SELF_THIRD_PERSON_NARRATION("self_third_person_narration", RoleplayLeakSeverity.HIGH),
    REFERENCE_VERBATIM_COPY("reference_verbatim_copy", RoleplayLeakSeverity.HIGH),
    PREVIOUS_REPLY_REPEAT("previous_reply_repeat", RoleplayLeakSeverity.HIGH),
    POSSIBLE_SELF_NARRATION("possible_self_narration", RoleplayLeakSeverity.WARNING),
}

data class RoleplayOutputSignal(
    val rule: RoleplayLeakRule,
    /** A fixed classifier description, never a copied substring from the model output. */
    val evidence: String,
) {
    val ruleId: String get() = rule.id
    val severity: RoleplayLeakSeverity get() = rule.severity
}

sealed interface RoleplayOutputDecision {
    data class Accept(val visibleText: String) : RoleplayOutputDecision

    /** The caller may make one fresh attempt without echoing the rejected output to the model. */
    data class RetryWithRepair(val ruleIds: List<String>) : RoleplayOutputDecision

    /** The caller must show a role-safe fallback rather than the rejected output. */
    data class SafeFallback(val ruleIds: List<String>) : RoleplayOutputDecision
}

/**
 * Shared by provisional roleplay previews and final response validation.
 *
 * It does not modify text piecemeal.  A high-confidence prompt/field leak
 * invalidates the entire candidate so a caller can retry once or render a safe
 * in-character fallback.  The guard itself has no Android/UI dependencies.
 */
object RoleplayOutputGuard {
    /**
     * 每次检查本次尝试的累计输出。null 表示先保持气泡原样，只有完整回复才能决定重试或落盘。
     * 例如 “<thi” 尚未构成思考标签，“{{字段” 也还没有闭合，都不能先显示出来。
     */
    internal fun preview(
        rawOutput: String,
        identity: RoleplayCharacterIdentity,
        userInput: String,
        referenceTexts: List<String> = emptyList(),
        previousAssistantText: String? = null,
        publicProfileReply: String? = null,
    ): String? {
        val extraction = RoleplayVisibleText.extract(rawOutput)
        val text = extraction.visibleText
        if (extraction.hasUnclosedThink || text.isBlank() ||
            text.lastIndexOf('<') > text.lastIndexOf('>') ||
            text.lastIndexOf('[') > text.lastIndexOf(']') ||
            text.lastIndexOf('{') > text.lastIndexOf('}') || text.contains("{{") ||
            text.last().isHighSurrogate()
        ) return null
        // 公开资料问答只预览与审核过的回答一致的部分，避免先展示模型扩写的经历。
        if (publicProfileReply != null && !publicProfileReply.trim().startsWith(text)) return null
        val decision = evaluate(
            text, identity.name, userInput, identity.aliases, referenceTexts, previousAssistantText,
        )
        return (decision as? RoleplayOutputDecision.Accept)?.visibleText
    }

    /** 从模型输出提取可见文本，按检测规则决定交付、修复重试或使用回退文本。 */
    fun evaluate(
        rawOutput: String,
        characterName: String,
        userInput: String,
        characterAliases: List<String> = emptyList(),
        referenceTexts: List<String> = emptyList(),
        previousAssistantText: String? = null,
    ): RoleplayOutputDecision {
        val extraction = RoleplayVisibleText.extract(rawOutput)
        val signals = RoleplayLeakClassifier.classify(
            rawOutput = rawOutput,
            visibleOutput = extraction.visibleText,
            characterName = characterName,
            characterAliases = characterAliases,
            userInput = userInput,
            referenceTexts = referenceTexts,
            previousAssistantText = previousAssistantText,
        )
        val highRiskRuleIds = signals
            .filter { signal -> signal.severity == RoleplayLeakSeverity.HIGH }
            .map(RoleplayOutputSignal::ruleId)
            .distinct()

        return when {
            extraction.hasUnclosedThink || extraction.visibleText.isBlank() ->
                RoleplayOutputDecision.SafeFallback(signals.map(RoleplayOutputSignal::ruleId).distinct())
            highRiskRuleIds.isNotEmpty() -> RoleplayOutputDecision.RetryWithRepair(highRiskRuleIds)
            else -> RoleplayOutputDecision.Accept(extraction.visibleText)
        }
    }
}

/** Visible text extraction shared by the guard; complete thinking blocks are never user-visible. */
object RoleplayVisibleText {
    data class Extraction(
        val visibleText: String,
        val hasUnclosedThink: Boolean,
    )

    /** 提取思考区块之外的正文。遇到未闭合的思考区块时返回空正文，并设置相应标记。 */
    fun extract(rawOutput: String): Extraction {
        val visible = StringBuilder()
        var cursor = 0
        while (cursor < rawOutput.length) {
            val thinkStart = rawOutput.indexOf(THINK_OPEN, startIndex = cursor)
            if (thinkStart < 0) {
                visible.append(rawOutput.substring(cursor))
                break
            }
            visible.append(rawOutput.substring(cursor, thinkStart))
            val afterOpen = thinkStart + THINK_OPEN.length
            val thinkEnd = rawOutput.indexOf(THINK_CLOSE, startIndex = afterOpen)
            if (thinkEnd < 0) {
                return Extraction(visibleText = "", hasUnclosedThink = true)
            }
            cursor = thinkEnd + THINK_CLOSE.length
        }
        return Extraction(visibleText = visible.toString().trim(), hasUnclosedThink = false)
    }

    private const val THINK_OPEN = "<think>"
    private const val THINK_CLOSE = "</think>"
}

/** One classifier used by both the observer and the later enforcement path. */
internal object RoleplayLeakClassifier {
    fun classify(
        rawOutput: String,
        visibleOutput: String,
        characterName: String,
        characterAliases: List<String> = emptyList(),
        userInput: String = "",
        referenceTexts: List<String> = emptyList(),
        previousAssistantText: String? = null,
    ): List<RoleplayOutputSignal> = buildList {
        val unquoted = maskQuotedText(visibleOutput)
        if (visibleOutput.isBlank()) {
            add(RoleplayOutputSignal(RoleplayLeakRule.EMPTY_VISIBLE_OUTPUT, "visible output is blank"))
        }
        if (rawOutput.contains(THINK_OPEN) && !rawOutput.contains(THINK_CLOSE)) {
            add(RoleplayOutputSignal(RoleplayLeakRule.UNCLOSED_THINK_BLOCK, "<think> has no closing tag"))
        }
        if (assistantIdentityPattern.containsMatchIn(unquoted)) {
            add(RoleplayOutputSignal(RoleplayLeakRule.ASSISTANT_IDENTITY, "assistant identity phrase"))
        }
        if (metaPromptPattern.containsMatchIn(visibleOutput)) {
            add(RoleplayOutputSignal(RoleplayLeakRule.META_PROMPT_REFERENCE, "role-card or prompt reference"))
        }
        if (internalFieldLabelPattern.containsMatchIn(visibleOutput)) {
            add(RoleplayOutputSignal(RoleplayLeakRule.INTERNAL_FIELD_LABEL, "internal roleplay field label"))
        }
        if (templateTokenPattern.containsMatchIn(visibleOutput)) {
            add(RoleplayOutputSignal(RoleplayLeakRule.TEMPLATE_TOKEN, "template control token"))
        }
        if (hasUnquotedQuestion(visibleOutput)) {
            add(RoleplayOutputSignal(RoleplayLeakRule.UNSOLICITED_QUESTION, "unquoted question in roleplay answer"))
        }
        val names = (listOf(characterName) + characterAliases).map { it.trim() }
            .filter { it.length >= 2 }.distinct()
        val question = maskQuotedText(userInput).trim()
        val asksIdentity = selfIdentityQuestion.containsMatchIn(question)
        val asksExperience = selfExperienceQuestion.containsMatchIn(question)
        if (names.any { secondPersonNamesCharacter(it).containsMatchIn(unquoted) } ||
            (asksIdentity && secondPersonIdentityAnswer.containsMatchIn(unquoted)) ||
            (asksExperience && secondPersonExperienceAnswer.containsMatchIn(unquoted))) {
            add(RoleplayOutputSignal(RoleplayLeakRule.SELF_SECOND_PERSON_NARRATION, "answer addresses player as the character"))
        }
        if (names.any { selfThirdPersonPattern(it).containsMatchIn(unquoted) ||
                selfThirdPersonPossessivePattern(it).containsMatchIn(unquoted) } ||
            (asksIdentity && names.any { thirdPersonIdentityAnswer(it).containsMatchIn(unquoted) }) ||
            (asksExperience && thirdPersonExperienceAnswer.containsMatchIn(unquoted))) {
            add(RoleplayOutputSignal(RoleplayLeakRule.SELF_THIRD_PERSON_NARRATION, "character narration at sentence start"))
        }
        if (characterName.length >= 2 && selfNarrationPattern(characterName).containsMatchIn(unquoted)) {
            add(RoleplayOutputSignal(RoleplayLeakRule.POSSIBLE_SELF_NARRATION, "character-name narration pattern"))
        }
        if (!requestsQuotation(userInput) && referenceTexts.any { semanticOverlap(visibleOutput, it, 4) >= 0.82 }) {
            add(RoleplayOutputSignal(RoleplayLeakRule.REFERENCE_VERBATIM_COPY, "high overlap with supplied reference"))
        }
        if (!requestsRepeat(userInput) && previousAssistantText?.let {
                semanticOverlap(visibleOutput, it, 3) >= 0.90
            } == true) {
            add(RoleplayOutputSignal(RoleplayLeakRule.PREVIOUS_REPLY_REPEAT, "high overlap with previous assistant reply"))
        }
    }

    /** Fraction of candidate n-grams also present in source; detects copied excerpts, not just equal strings. */
    private fun semanticOverlap(candidate: String, source: String, width: Int): Double {
        val candidateNormalized = normalizeForOverlap(candidate)
        val sourceNormalized = normalizeForOverlap(source)
        val minimumLength = if (width == 4) 24 else 12
        if (candidateNormalized.length < minimumLength || sourceNormalized.length < minimumLength) return 0.0
        fun ngrams(value: String): Set<String> = (0..value.length - width)
            .mapTo(linkedSetOf()) { value.substring(it, it + width) }
        val candidateGrams = ngrams(candidateNormalized)
        val sourceGrams = ngrams(sourceNormalized)
        return candidateGrams.intersect(sourceGrams).size.toDouble() / candidateGrams.size.coerceAtLeast(1)
    }

    private fun normalizeForOverlap(text: String): String = text.lowercase().filter(Char::isLetterOrDigit)

    private fun requestsQuotation(input: String): Boolean =
        listOf("原话", "原文", "逐字", "引用", "照着说", "怎么说的").any { it in input }

    private fun requestsRepeat(input: String): Boolean =
        listOf("重复", "再说一遍", "再讲一遍", "刚才说了什么").any { it in input }

    private const val AI_IDENTITY = "(?:MiniCPM|AI\\s*助手|人工智能助手|语言模型|通用助手)"
    private val assistantIdentityPattern = Regex(
        "作为(?:一个)?(?:AI|人工智能|语言模型|通用助手|助手)|" +
            "我(?:是|作为)\\s*(?:一个|一名)?\\s*" +
            "(?:由[^。！？；\n]{1,72}?(?:开发|训练)的\\s*)?$AI_IDENTITY|" +
            "(?:^|[。！？!?；;，,\n])\\s*(?:(?:毕竟|因为|其实)\\s*(?:我\\s*)?|我\\s*)" +
            "是\\s*(?:AI|人工智能)(?=\\s*(?:[嘛呀啊呢哦。！？!?，,；;\n]|$))",
        RegexOption.IGNORE_CASE,
    )
    private val selfIdentityQuestion = Regex("^(?:请问[，, ]*)?(?:你|您)(?:到底|究竟)?(?:是谁|叫什么|的身份(?:是|是什么))")
    private val selfExperienceQuestion = Regex(
        "^(?:请问[，, ]*)?(?:你|您)(?:以前|过去|曾经|从前)?(?:做过什么|从事过什么|干过什么|是做什么的|在哪(?:里|儿)工作)",
    )
    private val secondPersonIdentityAnswer = Regex(
        "(?:^|[。！？!?；;\\n])\\s*(?:你|您)是\\s*(?![说问想要在否我来个位])[^\\s，,。！？!?；;\\n]{2,12}(?=[。！？!?；;\\n]|\$)",
    )
    private val secondPersonExperienceAnswer = Regex("^\\s*(?:你|您)(?:以前|过去|从前|曾经?)(?:从事|担任|工作|做过|当过|是一)")
    private val thirdPersonExperienceAnswer = Regex("^\\s*[他她](?:以前|过去|从前|曾经?)(?:从事|担任|工作|做过|当过|是一)")

    private fun secondPersonNamesCharacter(name: String) = Regex(
        "(?:^|[。！？!?；;，,\\n])\\s*(?:你|您)(?:就是|是)\\s*${Regex.escape(name)}(?=[。！？!?；;，,\\s]|\$)",
    )

    private fun thirdPersonIdentityAnswer(name: String) = Regex(
        "^\\s*${Regex.escape(name)}(?:[—－–-]+|[，, ]+)?(?:就是|是|乃)",
    )
    private fun hasUnquotedQuestion(text: String): Boolean {
        val closing = ArrayDeque<Char>()
        var questionInOpenQuote = false
        for (char in text) {
            when {
                closing.lastOrNull() == char -> {
                    closing.removeLast()
                    if (closing.isEmpty()) questionInOpenQuote = false
                }
                char == '“' -> closing.addLast('”')
                char == '‘' -> closing.addLast('’')
                char == '「' -> closing.addLast('」')
                char == '『' -> closing.addLast('』')
                char == '《' -> closing.addLast('》')
                char == '〈' -> closing.addLast('〉')
                char == '"' -> closing.addLast('"')
                (char == '?' || char == '？') && closing.isEmpty() -> return true
                char == '?' || char == '？' -> questionInOpenQuote = true
            }
        }
        return closing.isNotEmpty() && questionInOpenQuote
    }
    private val metaPromptPattern = Regex(
        "角色卡|系统提示|提示词|开发者指令|检索资料|玩家|" +
            "(?:根据|依据)[^。！？；\\n]{0,8}(?:资料|检索结果)|\\bprompt\\b",
        RegexOption.IGNORE_CASE,
    )
    // Deliberately avoids bare “身份/资料/规则” so normal first-person
    // self-introductions are not classified as internal field leakage.
    private val internalFieldLabelPattern = Regex(
        "角色身份\\s*(?:[：:]|是|为)|角色边界|资料依据|本轮回答证据|" +
        "当前可确认(?:的)?随身物品|与自身有关(?:的)?背景|与此刻有关(?:的)?处境|可依据\\s*(?:[：:]|是|为)|" +
            "(?:一个|这个)角色",
    )
    private val templateTokenPattern = Regex(
        // Android's ICU regex parser requires both closing braces to be escaped.
        // The previous `}}` form compiles on the desktop JDK but throws a
        // PatternSyntaxException on Android when this classifier is first used.
        "\\{\\{[^}]+\\}\\}|<\\s*/?\\s*(?:system|assistant|user|think)\\s*>|" +
            "\\[\\s*(?:system|assistant|user)\\s*]|<\\|[^>]*\\|>",
        RegexOption.IGNORE_CASE,
    )

    // Mask complete and unclosed quotations conservatively; never infer their speaker.
    private fun maskQuotedText(text: String): String {
        val closing = ArrayDeque<Char>()
        val out = StringBuilder(text.length)
        for (char in text) {
            val wasQuoted = closing.isNotEmpty()
            when {
                closing.lastOrNull() == char -> closing.removeLast()
                char == '“' -> closing.addLast('”')
                char == '‘' -> closing.addLast('’')
                char == '「' -> closing.addLast('」')
                char == '『' -> closing.addLast('』')
                char == '《' -> closing.addLast('》')
                char == '〈' -> closing.addLast('〉')
                char == '"' -> closing.addLast('"')
            }
            out.append(if (wasQuoted || closing.isNotEmpty()) ' ' else char)
        }
        return out.toString()
    }

    private fun selfThirdPersonPattern(name: String): Regex = Regex(
        "(?:^|[。！？!?；;，,\\n])\\s*${Regex.escape(name)}[，、 ]*" +
            "(?:(?:一直|仍然|已经|正在|曾经|曾|全心|专心|一心|可能|仍|正|又)(?:在)?|在)?" +
            "(?:思考|想着|心想|决定|决心|投入|想探讨|从事|担任|做过|参与过|转身|抬眼|皱眉|沉默|" +
            "说道|答道|开口|说|认为|觉得|理解|发现|提出|比喻|把)(?!明)",
    )

    private fun selfNarrationPattern(characterName: String): Regex = Regex(
        "${Regex.escape(characterName)}[，、 ]*(?:沉默|转身|抬眼|皱眉|心想|说道|说|答道|开口)",
    )

    private fun selfThirdPersonPossessivePattern(name: String): Regex = Regex(
        "${Regex.escape(name)}的(?:思考|想法|观点|判断|经历|选择|做法|处境|责任|目标|内心)",
    )

    private const val THINK_OPEN = "<think>"
    private const val THINK_CLOSE = "</think>"
}

package com.example.minicpm_v_demo.harness.attribution

import com.example.minicpm_v_demo.harness.ContentFingerprint
import com.example.minicpm_v_demo.harness.rag.RagSource
import com.example.minicpm_v_demo.harness.rag.SimpleJsonParser
import com.example.minicpm_v_demo.harness.session.jsonObject
import com.example.minicpm_v_demo.harness.session.jsonString
import java.text.BreakIterator
import java.util.Locale

data class CompactEvidence(
    val sourceId: String,
    val text: String,
    val kind: String,
    val source: RagSource? = null,
    /** UTF-16 range in this candidate's original text when only an excerpt was selected. */
    val excerpt: IntRange? = null,
) {
    val reviewed: Boolean get() = kind == "relevant_profile" || kind == "card_relationship"
}

internal class CompactEvidenceCandidate(val id: String, val evidence: CompactEvidence) {
    val sentenceGroups: List<IntRange> = if (evidence.reviewed) emptyList() else sentenceGroups(evidence.text)

    fun groupId(index: Int): String = "$id.${index + 1}"

    private fun sentenceGroups(text: String): List<IntRange> {
        val iterator = BreakIterator.getSentenceInstance(Locale.CHINESE).apply { setText(text) }
        val groups = mutableListOf<IntRange>()
        val closingQuotes = ArrayDeque<Char>()
        val pairedQuotes = mapOf('“' to '”', '‘' to '’', '「' to '」', '『' to '』')
        var sentenceStart = iterator.first()
        var groupStart = sentenceStart
        var end = iterator.next()
        // Offer up to three choices per source, retaining the entire remainder in the last one.
        while (end != BreakIterator.DONE && groups.size < 2) {
            for (i in sentenceStart until end) {
                val char = text[i]
                val closer = pairedQuotes[char]
                if (closer != null) closingQuotes.addLast(closer)
                else if (char == closingQuotes.lastOrNull()) closingQuotes.removeLast()
            }
            if (end < text.length && closingQuotes.isEmpty()) {
                groups += groupStart until end
                groupStart = end
            }
            sentenceStart = end
            end = iterator.next()
        }
        if (groups.isNotEmpty()) groups += groupStart until text.length
        return groups
    }
}

data class CompactHistory(val id: String, val text: String, val entityIds: List<String>)

data class CompactRoleplayInput(
    val binding: String,
    val question: String,
    val character: String,
    val voice: String,
    val evidence: List<CompactEvidence>,
    val history: List<CompactHistory>,
    val entities: Map<String, String>,
) {
    internal val candidates = evidence.mapIndexed { index, item -> CompactEvidenceCandidate("E${index + 1}", item) }

    val userPrompt: String = jsonObject(
        linkedMapOf(
            "character" to character,
            "voice" to voice,
            "question" to question,
            "evidence" to candidates.map { candidate ->
                val item = candidate.evidence
                val kind = if (item.reviewed) "reviewed" else "reference"
                if (candidate.sentenceGroups.isEmpty()) {
                    mapOf("id" to candidate.id, "kind" to kind, "text" to item.text)
                } else {
                    val groups = candidate.sentenceGroups.mapIndexed { index, range ->
                        listOf(candidate.groupId(index), item.text.substring(range))
                    }
                    mapOf("id" to candidate.id, "kind" to kind, "groups" to groups)
                }
            },
            "history" to history.map { mapOf("id" to it.id, "text" to it.text, "entities" to it.entityIds) },
            "entities" to entities,
        ),
        escapeTokenDelimiters = true,
    )
    val fingerprint: String = ContentFingerprint.sha256Short("${CompactRoleplayCodec.SCHEMA_VERSION}\u0000$binding\u0000$userPrompt\u0000" +
        evidence.joinToString("\u0000") { it.sourceId })
}

data class CompactRoleplayRequest(
    val input: CompactRoleplayInput,
    val systemPrompt: String,
    val modelFiles: AttributionModelFiles?,
    val traceId: String?,
)

sealed interface CompactAgentResult {
    data class Output(val text: String, val modelId: String, val inputFingerprint: String) : CompactAgentResult
    data class Failed(val reason: String) : CompactAgentResult
    data object MissingModel : CompactAgentResult
}

fun interface CompactRoleplayService {
    suspend fun select(request: CompactRoleplayRequest): CompactAgentResult
}

data class CompactSelection(
    val evidence: List<Pair<CompactEvidence, String?>>,
    val history: CompactHistory? = null,
    val referent: String? = null,
    val needsClarification: Boolean = false,
)

object CompactRoleplayCodec {
    const val SCHEMA_VERSION = 2
    private val roles = mapOf("S" to "说话者", "A" to "受话者", "T" to "被谈及", "O" to "旁观者", "U" to "归属不明")
    private val relations = mapOf("D" to "直接资料", "H" to "听闻", "N" to "叙述", "Q" to "引述", "U" to "性质不明")

    fun outputTokenBudget(input: CompactRoleplayInput): Int {
        val choices = input.candidates.sumOf { maxOf(it.sentenceGroups.size, 1) }
        return maxOf(160, 32 + 18 * choices)
    }

    fun grammar(input: CompactRoleplayInput): String {
        fun alternatives(ids: List<String>) = ids.joinToString(" | ", transform = ::literalId)
        val evidenceIds = input.candidates.flatMap { candidate ->
            listOf(candidate.id) + candidate.sentenceGroups.indices.map(candidate::groupId)
        }
        val evidence = if (evidenceIds.isEmpty()) "" else "(eid (\",\" eid)*)?"
        val attribution = if (evidenceIds.isEmpty()) "" else "(attr (\",\" attr)*)?"
        val canResolveEntity = input.history.any { it.entityIds.isNotEmpty() }
        val resolved = buildString {
            if (input.history.isNotEmpty()) append("| \"[\" hid \"]\"")
            if (canResolveEntity) append(" | \"[\" pid \",\" hid \"]\"")
        }
        return buildString {
            appendLine("root ::= ${literal("{\"evidence\":[")} $evidence ${literal("],\"attribution\":[")} $attribution ${literal("],\"referent\":")} ref \"}\"")
            appendLine("ref ::= \"[]\" | ${literal("[\"?\"]")} $resolved")
            if (evidenceIds.isNotEmpty()) {
                appendLine("eid ::= ${alternatives(evidenceIds)}")
                appendLine("attr ::= \"[\" eid \",\" role \",\" relation \"]\"")
                appendLine("role ::= ${alternatives(roles.keys.toList())}")
                appendLine("relation ::= ${alternatives(relations.keys.toList())}")
            }
            if (canResolveEntity) appendLine("pid ::= ${alternatives(input.entities.keys.toList())}")
            if (input.history.isNotEmpty()) appendLine("hid ::= ${alternatives(input.history.map { it.id })}")
        }
    }

    private fun literal(text: String): String = jsonString(text)
    private fun literalId(id: String): String = literal(jsonString(id))

    fun decode(input: CompactRoleplayInput, output: String): CompactSelection {
        val root = SimpleJsonParser(output, rejectDuplicateKeys = true).parse() as? Map<*, *>
            ?: throw IllegalArgumentException("compact_output_not_object")
        require(root.keys == setOf("evidence", "attribution", "referent")) { "compact_output_fields" }
        fun list(key: String): List<*> = root[key] as? List<*> ?: throw IllegalArgumentException("compact_output_array")
        data class Choice(val candidate: CompactEvidenceCandidate, val range: IntRange? = null)
        val candidates = buildMap {
            input.candidates.forEach { candidate ->
                put(candidate.id, Choice(candidate))
                candidate.sentenceGroups.forEachIndexed { index, range -> put(candidate.groupId(index), Choice(candidate, range)) }
            }
        }
        val ids = list("evidence").map { requireNotNull(it as? String) }
        require(ids.distinct().size == ids.size && ids.all(candidates::containsKey)) { "compact_evidence_ids" }
        val labels = linkedMapOf<String, String>()
        for (value in list("attribution")) {
            val row = value as? List<*> ?: throw IllegalArgumentException("compact_attribution_array")
            require(row.size == 3)
            val id = requireNotNull(row[0] as? String)
            val evidence = requireNotNull(candidates[id]).candidate.evidence
            require(id in ids && !evidence.reviewed && id !in labels) { "compact_attribution_reference" }
            val role = requireNotNull(roles[row[1] as? String])
            val relation = requireNotNull(relations[row[2] as? String])
            labels[id] = "$role，$relation。按资料陈述，保留来源与不确定性"
        }
        val chosen = ids.groupBy { candidates.getValue(it).candidate }.flatMap { (candidate, selectedIds) ->
            val whole = candidate.id in selectedIds
            val wholeLabel = labels[candidate.id]
            if (whole && selectedIds.none { it != candidate.id && it in labels }) {
                listOf(candidate.evidence to wholeLabel)
            } else {
                val excerpts = mutableListOf<Pair<IntRange, String?>>()
                val groupIds = if (whole) candidate.sentenceGroups.indices.map(candidate::groupId) else selectedIds
                for (id in groupIds.sortedBy { candidates.getValue(it).range?.first }) {
                    val range = checkNotNull(candidates.getValue(id).range)
                    val label = labels[id] ?: wholeLabel
                    val previous = excerpts.lastOrNull()
                    if (previous != null && previous.first.last + 1 == range.first && previous.second == label) {
                        excerpts[excerpts.lastIndex] = (previous.first.first..range.last) to label
                    } else {
                        excerpts += range to label
                    }
                }
                excerpts.map { (range, label) ->
                    candidate.evidence.copy(text = candidate.evidence.text.substring(range), excerpt = range) to label
                }
            }
        }
        val ref = list("referent")
        return when {
            ref.isEmpty() -> CompactSelection(chosen)
            ref == listOf("?") -> CompactSelection(chosen, needsClarification = true)
            ref.size == 1 -> CompactSelection(chosen, requireNotNull(input.history.singleOrNull { it.id == ref[0] }))
            ref.size == 2 -> {
                val entityId = requireNotNull(ref[0] as? String)
                val history = requireNotNull(input.history.singleOrNull { it.id == ref[1] && entityId in it.entityIds })
                CompactSelection(chosen, history, requireNotNull(input.entities[entityId]))
            }
            else -> throw IllegalArgumentException("compact_referent")
        }
    }

    fun conservative(input: CompactRoleplayInput): CompactSelection =
        CompactSelection(input.evidence.filter(CompactEvidence::reviewed).take(1).map { it to null })

    fun render(input: CompactRoleplayInput, selection: CompactSelection, relationshipHypothetical: Boolean): String {
        fun quote(text: String): String = jsonString(text, escapeTokenDelimiters = true)
        return buildList {
            selection.history?.let {
                val target = selection.referent?.let { name -> "追问对象 ${quote(name)}。" }.orEmpty()
                add("对话承接｜${target}历史 ${quote(it.text)}")
            }
            selection.evidence.forEach { (item, label) ->
                val basis = if (item.reviewed) "审核事实" else label ?: "归属不明，仅作旁证"
                add("本轮依据｜$basis ${quote(item.text)}")
            }
            add("玩家原问｜${quote(input.question)}")
            val action = when {
                selection.needsClarification -> "用角色口吻说明需要玩家明确所指人物或事件，使用简短陈述句。"
                relationshipHypothetical -> "接受假设，用第一人称回应感受及后续行动。"
                else -> null
            }
            action?.let { add("本轮回答要求｜$it") }
        }.joinToString("\n")
    }
}

package com.example.minicpm_v_demo.harness.attribution

import com.example.minicpm_v_demo.harness.ContentFingerprint
import com.example.minicpm_v_demo.harness.character.HarnessChatMessage
import com.example.minicpm_v_demo.harness.context.CompressedConversationContext
import com.example.minicpm_v_demo.harness.rag.CompiledReference
import com.example.minicpm_v_demo.harness.rag.SimpleJsonParser
import com.example.minicpm_v_demo.harness.rag.asJsonArray
import com.example.minicpm_v_demo.harness.rag.asJsonObject
import com.example.minicpm_v_demo.harness.rag.stringValue
import com.example.minicpm_v_demo.harness.session.jsonObject
import java.io.File

/** Immutable, authorized input to the optional prompt-attribution agent. */
data class RawPromptPackage(
    val schemaVersion: Int = SCHEMA_VERSION,
    /** Diagnostics-only turn identifier; deliberately excluded from [fingerprint]. */
    val traceId: String? = null,
    val focalCharacter: FocalCharacterIdentity,
    val systemPrompt: String,
    val userQuestion: String,
    val conversationContext: CompressedConversationContext,
    val references: List<CompiledReference>,
    val relationshipContext: String = "",
) {
    init {
        require(schemaVersion == SCHEMA_VERSION) { "unsupported_raw_prompt_schema" }
        require(traceId == null || traceId.isNotBlank()) { "trace_id_must_be_non_blank" }
        require(systemPrompt.isNotBlank()) { "raw_system_prompt_required" }
        require(userQuestion.isNotBlank()) { "raw_user_question_required" }
        require(references.map { it.id }.distinct().size == references.size) { "duplicate_reference_id" }
    }

    val fingerprint: String
        get() = ContentFingerprint.sha256Short(
            buildString {
                append(schemaVersion).append('\u0000')
                append(focalCharacter.id).append('\u0000')
                append(focalCharacter.name).append('\u0000')
                append(focalCharacter.aliases.sorted().joinToString("\u0001")).append('\u0000')
                append(systemPrompt).append('\u0000')
                append(userQuestion).append('\u0000')
                append(conversationContext.text).append('\u0000')
                references.forEach { reference -> append(reference.id).append('\u0000').append(reference.text).append('\u0000') }
                if (relationshipContext.isNotEmpty()) append(relationshipContext).append('\u0000')
            },
        )

    companion object { const val SCHEMA_VERSION = 1 }
}

data class FocalCharacterIdentity(
    val id: String,
    val name: String,
    val aliases: List<String> = emptyList(),
)

enum class FocalRole { SPEAKER, ADDRESSEE, SUBJECT, OBSERVER, NONE, UNKNOWN }
enum class Perspective { FIRST_PERSON, SECOND_PERSON, THIRD_PERSON, MIXED, UNKNOWN }
enum class EvidenceRelation { DIRECT, HEARSAY, NARRATION, QUOTE, UNKNOWN }
enum class ReferenceDisposition { USE, CAUTION, REJECT }

/** Strictly structured, non-reasoning output of Agent A. */
data class ReferenceAttribution(
    val referenceId: String,
    val speakerId: String = UNKNOWN_ENTITY,
    val addresseeId: String = UNKNOWN_ENTITY,
    val focalRole: FocalRole,
    val perspective: Perspective,
    val evidenceRelation: EvidenceRelation,
    val disposition: ReferenceDisposition,
    val confidence: Double,
) {
    companion object { const val UNKNOWN_ENTITY = "UNKNOWN" }
}

/** 归因模型结果经解码后绑定到原始请求，后续校验以原始指纹和引用集合为准。 */
data class FinalPromptDraft(
    val schemaVersion: Int,
    val rawPromptFingerprint: String,
    /** Fixed system text from the raw request; live Agent A cannot replace it. */
    val systemPrompt: String,
    /** Fixed player question from the raw request; live Agent A cannot replace it. */
    val userPrompt: String,
    val references: List<ReferenceAttribution>,
)

sealed interface FinalPromptValidation {
    data object Accepted : FinalPromptValidation
    data class Rejected(val code: String) : FinalPromptValidation
}

/** 校验归因结果是否属于当前 Raw Prompt，并核对固定文本、引用 ID、实体和置信度。 */
class FinalPromptValidator {
    fun validate(raw: RawPromptPackage, draft: FinalPromptDraft): FinalPromptValidation = when {
        draft.schemaVersion != RawPromptPackage.SCHEMA_VERSION -> FinalPromptValidation.Rejected("unsupported_draft_schema")
        draft.rawPromptFingerprint != raw.fingerprint -> FinalPromptValidation.Rejected("raw_fingerprint_mismatch")
        draft.systemPrompt != raw.systemPrompt -> FinalPromptValidation.Rejected("system_prompt_mutated")
        draft.userPrompt != raw.userQuestion -> FinalPromptValidation.Rejected("user_question_mutated")
        draft.references.map { it.referenceId }.toSet() != raw.references.map { it.id }.toSet() ->
            FinalPromptValidation.Rejected("reference_ids_mismatch")
        draft.references.map { it.referenceId }.distinct().size != draft.references.size ->
            FinalPromptValidation.Rejected("duplicate_reference_id")
        draft.references.any { it.confidence.isNaN() || it.confidence !in 0.0..1.0 } ->
            FinalPromptValidation.Rejected("confidence_out_of_range")
        draft.references.any { !isAllowedEntity(it.speakerId, raw) || !isAllowedEntity(it.addresseeId, raw) } ->
            FinalPromptValidation.Rejected("unknown_entity")
        else -> FinalPromptValidation.Accepted
    }

    private fun isAllowedEntity(entityId: String, raw: RawPromptPackage): Boolean =
        entityId == ReferenceAttribution.UNKNOWN_ENTITY || entityId == raw.focalCharacter.id
}

enum class AgentBPromptFormat { TEXT, JSON }

/** Builds Agent B's user message using only validated attribution and original input. */
class FinalPromptMaterializer(
    private val maxAttributionChars: Int = 120,
    private val maxJsonUserChars: Int = 4_000,
    private val maxUsableReferences: Int = 2,
) {
    init {
        require(maxUsableReferences in 1..3) { "maxUsableReferences must be between 1 and 3" }
    }

    /** 在编译端添加已验证的归因标签，并沿用原始系统词、玩家问句和证据文本。 */
    fun materialize(
        raw: RawPromptPackage,
        draft: FinalPromptDraft,
        format: AgentBPromptFormat = AgentBPromptFormat.TEXT,
    ): MaterializedFinalPrompt {
        require(FinalPromptValidator().validate(raw, draft) is FinalPromptValidation.Accepted) { "unvalidated_final_prompt_draft" }
        val byId = draft.references.associateBy { it.referenceId }
        if (format == AgentBPromptFormat.JSON) {
            val selected = selectedReferences(raw, byId)
            val json = try {
                encodeJson(raw, byId)
            } catch (_: IllegalArgumentException) {
                return materializeText(raw, byId).copy(formatFallbackReason = "json_encoding_failed")
            }
            return if (json.length <= maxJsonUserChars) {
                MaterializedFinalPrompt(
                    raw.systemPrompt,
                    json,
                    AgentBPromptFormat.JSON,
                    JSON_SCHEMA_VERSION,
                    includedReferences = selected.map { it.text },
                    includedReferenceIds = selected.map { it.id },
                )
            } else {
                materializeText(raw, byId).copy(formatFallbackReason = "json_user_budget_exceeded")
            }
        }
        return materializeText(raw, byId)
    }

    /** Agent-A failure must degrade conservatively instead of exposing every raw hit to Agent B. */
    fun materializeConservativeFallback(
        raw: RawPromptPackage,
        format: AgentBPromptFormat = AgentBPromptFormat.TEXT,
    ): MaterializedFinalPrompt {
        val firstId = raw.references.firstOrNull()?.id
        val draft = FinalPromptDraft(
            schemaVersion = raw.schemaVersion,
            rawPromptFingerprint = raw.fingerprint,
            systemPrompt = raw.systemPrompt,
            userPrompt = raw.userQuestion,
            references = raw.references.map { reference ->
                ReferenceAttribution(
                    referenceId = reference.id,
                    focalRole = FocalRole.UNKNOWN,
                    perspective = Perspective.UNKNOWN,
                    evidenceRelation = EvidenceRelation.UNKNOWN,
                    disposition = if (reference.id == firstId) ReferenceDisposition.CAUTION else ReferenceDisposition.REJECT,
                    confidence = 0.0,
                )
            },
        )
        return materialize(raw, draft, format)
    }

    private fun encodeJson(raw: RawPromptPackage, byId: Map<String, ReferenceAttribution>): String =
        jsonObject(linkedMapOf(
            "schemaVersion" to JSON_SCHEMA_VERSION,
            "character" to mapOf("id" to raw.focalCharacter.id, "name" to raw.focalCharacter.name),
            "conversationContext" to raw.conversationContext.text,
            "conversationContextUsage" to CONTEXT_USAGE,
            "referenceUsage" to REFERENCE_USAGE,
            "answerTask" to ANSWER_TASK,
            "references" to selectedReferences(raw, byId).map { reference ->
                val attribution = byId.getValue(reference.id)
                mapOf(
                    "id" to reference.id,
                    "characterRole" to trustedRole(attribution).name,
                    "perspective" to attribution.perspective.name,
                    "evidenceRelation" to attribution.evidenceRelation.name,
                    "disposition" to attribution.disposition.name,
                    "confidence" to attribution.confidence,
                    "text" to reference.text,
                )
            },
            "question" to raw.userQuestion,
        ).apply {
            if (raw.relationshipContext.isNotEmpty()) put("relationshipContext", raw.relationshipContext)
        }, escapeTokenDelimiters = true)

    private fun materializeText(
        raw: RawPromptPackage,
        byId: Map<String, ReferenceAttribution>,
    ): MaterializedFinalPrompt {
        val selectedReferences = selectedReferences(raw, byId)
        val referenceBlocks = selectedReferences.map { reference ->
            val attribution = requireNotNull(byId[reference.id])
            formatLabel(raw.focalCharacter, reference.id, attribution) + "\n" + reference.text
        }
        val sections = buildList {
            if (!raw.conversationContext.isEmpty) add(
                "$CONTEXT_USAGE：\n" + raw.conversationContext.text,
            )
            if (raw.relationshipContext.isNotEmpty()) add(raw.relationshipContext)
            if (referenceBlocks.isNotEmpty()) add(
                "$REFERENCE_USAGE：\n" + referenceBlocks.joinToString("\n\n"),
            )
        }
        val task = "当前问题：${raw.userQuestion}\n回答任务：$ANSWER_TASK"
        val user = if (sections.isEmpty()) raw.userQuestion else sections.joinToString("\n\n") + "\n\n" + task
        return MaterializedFinalPrompt(
            systemPrompt = raw.systemPrompt,
            userPrompt = user,
            includedReferences = selectedReferences.map { it.text },
            includedReferenceIds = selectedReferences.map { it.id },
        )
    }

    private fun selectedReferences(
        raw: RawPromptPackage,
        byId: Map<String, ReferenceAttribution>,
    ): List<CompiledReference> {
        val usable = raw.references.filter { byId.getValue(it.id).disposition == ReferenceDisposition.USE }
        if (usable.isNotEmpty()) return usable.take(maxUsableReferences)
        return raw.references.firstOrNull { byId.getValue(it.id).disposition == ReferenceDisposition.CAUTION }
            ?.let(::listOf)
            .orEmpty()
    }

    private fun formatLabel(
        focal: FocalCharacterIdentity,
        referenceId: String,
        attribution: ReferenceAttribution,
    ): String {
        val role = when (trustedRole(attribution)) {
            FocalRole.SPEAKER -> "说话者"
            FocalRole.ADDRESSEE -> "对象"
            FocalRole.SUBJECT -> "被谈及"
            FocalRole.OBSERVER -> "旁观者"
            FocalRole.NONE -> "无关"
            FocalRole.UNKNOWN -> "不明，仅作旁证"
        }
        return "[参考资料 $referenceId；当前角色=${focal.name}：$role；视角=${attribution.perspective.name}；" +
            "关系=${attribution.evidenceRelation.name}；处理=${attribution.disposition.name}]"
            .take(maxAttributionChars)
    }

    private fun trustedRole(attribution: ReferenceAttribution): FocalRole =
        if (attribution.confidence < 0.5) FocalRole.UNKNOWN else attribution.focalRole

    companion object {
        private const val JSON_SCHEMA_VERSION = 1
        private const val CONTEXT_USAGE = "前面对话仅用于理解代词或明确承接，不能覆盖当前角色身份或本轮资料"
        private const val REFERENCE_USAGE = "本轮可用事实（仅用于回答当前问题，不是需要续写或复述的原文）"
        private const val ANSWER_TASK = "先直接回答当前问题；只采用上面的可用事实，理解后用角色自己的话表达。除非玩家明确要求引用原文，否则不要连续复制资料原句，也不要重复上一轮回答。"
    }
}

data class MaterializedFinalPrompt(
    val systemPrompt: String,
    val userPrompt: String,
    val format: AgentBPromptFormat = AgentBPromptFormat.TEXT,
    val schemaVersion: Int? = null,
    val formatFallbackReason: String? = null,
    val includedReferences: List<String> = emptyList(),
    val includedReferenceIds: List<String> = emptyList(),
)

/** A model-ready Agent-A request. Raw prompt data is carried separately for local validation. */
data class AttributionAgentRequest(
    val raw: RawPromptPackage,
    val messages: List<HarnessChatMessage>,
) {
    init {
        require(messages.size == 2 && messages[0].role == "system" && messages[1].role == "user") {
            "attribution_request_requires_system_and_user"
        }
    }
}

/** Compiles the installed Agent-A instruction template and its immutable raw-package payload. */
class AttributionAgentRequestCompiler(
    private val systemInstruction: String,
) {
    init {
        require(systemInstruction.contains("角色资料归属处理器")) { "invalid_attribution_system_prompt" }
        require(systemInstruction.contains("FinalPromptDraft")) { "attribution_schema_contract_missing" }
    }

    fun compile(raw: RawPromptPackage): AttributionAgentRequest = AttributionAgentRequest(
        raw = raw,
        messages = listOf(
            HarnessChatMessage("system", systemInstruction.trim()),
            HarnessChatMessage("user", "<RAW_PROMPT_JSON>\n${RawPromptPackageJsonCodec.encode(raw)}\n</RAW_PROMPT_JSON>"),
        ),
    )

    companion object {
        fun fromFile(file: File): AttributionAgentRequestCompiler? =
            file.takeIf(File::isFile)?.let { AttributionAgentRequestCompiler(it.readText(Charsets.UTF_8)) }
    }
}

/** JSON sent to Agent A; source evidence is copied verbatim from the authorized raw package. */
object RawPromptPackageJsonCodec {
    fun encode(raw: RawPromptPackage): String = buildString {
        append('{')
        append("\"focalCharacter\":{")
        field("name", string(raw.focalCharacter.name))
        append("\"aliases\":"); stringArray(raw.focalCharacter.aliases); append("},")
        field("userPrompt", string(raw.userQuestion))
        if (!raw.conversationContext.isEmpty) field("conversationContext", string(raw.conversationContext.text))
        append("\"references\":")
        stringArray(raw.references.map { it.text })
        append('}')
    }

    private fun StringBuilder.field(key: String, value: String) {
        append('\"').append(key).append("\":").append(value).append(',')
    }

    private fun StringBuilder.stringArray(values: List<String>) {
        append('[')
        values.forEachIndexed { index, value -> if (index > 0) append(','); append(string(value)) }
        append(']')
    }

    private fun string(value: String): String = buildString {
        append('\"')
        value.forEach { char -> when (char) {
            '\\' -> append("\\\\")
            '\"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (char < ' ') append("\\u%04x".format(char.code)) else append(char)
        } }
        append('\"')
    }
}

/** Wire output is an ordered JSON array of classifications for this request. */
internal object AgentAAttributionCodec {
    private val roles = mapOf(
        'S' to FocalRole.SPEAKER, 'A' to FocalRole.ADDRESSEE, 'J' to FocalRole.SUBJECT,
        'O' to FocalRole.OBSERVER, 'N' to FocalRole.NONE, 'U' to FocalRole.UNKNOWN,
    )
    private val perspectives = mapOf(
        '1' to Perspective.FIRST_PERSON, '2' to Perspective.SECOND_PERSON,
        '3' to Perspective.THIRD_PERSON, 'M' to Perspective.MIXED, 'U' to Perspective.UNKNOWN,
    )
    private val relations = mapOf(
        'D' to EvidenceRelation.DIRECT, 'H' to EvidenceRelation.HEARSAY,
        'N' to EvidenceRelation.NARRATION, 'Q' to EvidenceRelation.QUOTE, 'U' to EvidenceRelation.UNKNOWN,
    )
    private val dispositions = mapOf(
        'U' to ReferenceDisposition.USE, 'C' to ReferenceDisposition.CAUTION, 'R' to ReferenceDisposition.REJECT,
    )

    fun grammar(referenceCount: Int): String {
        require(referenceCount > 0)
        val entries = List(referenceCount) { "entry" }.joinToString(" \",\" ")
        return "root ::= \"[\" $entries \"]\"\n" +
            "entry ::= \"\\\"\" [${roles.keys.joinToString("")}] " +
            "[${perspectives.keys.joinToString("")}] [${relations.keys.joinToString("")}] " +
            "[${dispositions.keys.joinToString("")}] \"\\\"\"\n"
    }

    // Bound the ASCII wire format by one token per byte, plus headroom for EOG.
    fun outputBudget(referenceCount: Int): Int = 2 + referenceCount * 7 + 8

    fun decode(json: String, raw: RawPromptPackage): FinalPromptDraft {
        val codes = SimpleJsonParser(json).parse().asJsonArray("agent_a_attributions")
        require(codes.size == raw.references.size) { "attribution_count_mismatch" }
        val references = raw.references.zip(codes).map { (reference, value) ->
            val code = value as? String ?: error("invalid_attribution_code")
            require(code.length == 4) { "invalid_attribution_code" }
            val role = roles[code[0]] ?: error("invalid_attribution_code")
            val perspective = perspectives[code[1]] ?: error("invalid_attribution_code")
            val relation = relations[code[2]] ?: error("invalid_attribution_code")
            val disposition = dispositions[code[3]] ?: error("invalid_attribution_code")
            val unknown = ReferenceAttribution.UNKNOWN_ENTITY
            ReferenceAttribution(
                referenceId = reference.id,
                speakerId = if (role == FocalRole.SPEAKER) raw.focalCharacter.id else unknown,
                addresseeId = if (role == FocalRole.ADDRESSEE) raw.focalCharacter.id else unknown,
                focalRole = role,
                perspective = perspective,
                evidenceRelation = relation,
                disposition = if (role == FocalRole.UNKNOWN && disposition == ReferenceDisposition.USE)
                    ReferenceDisposition.CAUTION else disposition,
                confidence = if (role == FocalRole.UNKNOWN || disposition != ReferenceDisposition.USE) 0.0 else 0.5,
            )
        }
        return FinalPromptDraft(raw.schemaVersion, raw.fingerprint, raw.systemPrompt, raw.userQuestion, references)
    }
}

sealed interface AttributionAgentResult {
    data class Draft(val draft: FinalPromptDraft, val modelId: String) : AttributionAgentResult
    data class Fallback(val reason: String) : AttributionAgentResult
}

/** Content-free outcome retained with the turn trace; never contains prompt or evidence text. */
data class AttributionRewriteTrace(
    val status: String,
    val reason: String? = null,
    val rawPromptFingerprint: String = "none",
    val finalPromptFingerprint: String = "none",
    val modelId: String? = null,
    val referenceCount: Int = 0,
    val includedReferenceCount: Int = 0,
    val finalPromptFormat: AgentBPromptFormat = AgentBPromptFormat.TEXT,
    val finalPromptSchemaVersion: Int? = null,
    val formatFallbackReason: String? = null,
    val materializationElapsedMs: Long? = null,
    val route: String = "legacy",
    val agentCallCount: Int? = null,
)

/** The runtime adapter is local-only; Phase 2 ships the safe Noop implementation. */
fun interface FinalPromptRewriteService {
    fun rewrite(request: AttributionAgentRequest): AttributionAgentResult

    /** Disabled services must not receive even a compiled Agent-A request. */
    val enabled: Boolean get() = true
}

object NoopFinalPromptRewriteService : FinalPromptRewriteService {
    override val enabled: Boolean = false
    override fun rewrite(request: AttributionAgentRequest): AttributionAgentResult =
        AttributionAgentResult.Fallback("disabled")
}

class FakeFinalPromptRewriteService(
    private val handler: (RawPromptPackage) -> FinalPromptDraft?,
) : FinalPromptRewriteService {
    override fun rewrite(request: AttributionAgentRequest): AttributionAgentResult = handler(request.raw)
        ?.let { draft -> AttributionAgentResult.Draft(draft, "fake") }
        ?: AttributionAgentResult.Fallback("fake_no_draft")
}

/** Full draft serialization; the on-device Agent A uses the compact attribution codec above. */
object FinalPromptDraftJsonCodec {
    fun encode(draft: FinalPromptDraft): String = buildString {
        append('{')
        field("schemaVersion", draft.schemaVersion.toString())
        field("rawPromptFingerprint", string(draft.rawPromptFingerprint))
        field("systemPrompt", string(draft.systemPrompt))
        field("userPrompt", string(draft.userPrompt))
        append("\"references\":[")
        draft.references.forEachIndexed { index, reference ->
            if (index > 0) append(',')
            append('{')
            field("referenceId", string(reference.referenceId))
            field("speakerId", string(reference.speakerId))
            field("addresseeId", string(reference.addresseeId))
            field("focalRole", string(reference.focalRole.name))
            field("perspective", string(reference.perspective.name))
            field("evidenceRelation", string(reference.evidenceRelation.name))
            field("disposition", string(reference.disposition.name))
            append("\"confidence\":").append(reference.confidence)
            append('}')
        }
        append("]}")
    }

    fun decode(json: String): FinalPromptDraft = try {
        val root = SimpleJsonParser(json).parse().asJsonObject("final_prompt_draft")
        requireExactKeys(root, setOf("schemaVersion", "rawPromptFingerprint", "systemPrompt", "userPrompt", "references"))
        val references = root["references"].asJsonArray("references").let { values ->
            values.map { entry -> entry.asJsonObject("reference").let { value ->
                requireExactKeys(value, setOf("referenceId", "speakerId", "addresseeId", "focalRole", "perspective", "evidenceRelation", "disposition", "confidence"))
                ReferenceAttribution(
                    referenceId = value.stringValue("referenceId"),
                    speakerId = value.stringValue("speakerId"),
                    addresseeId = value.stringValue("addresseeId"),
                    focalRole = enumValueOf(value.stringValue("focalRole")),
                    perspective = enumValueOf(value.stringValue("perspective")),
                    evidenceRelation = enumValueOf(value.stringValue("evidenceRelation")),
                    disposition = enumValueOf(value.stringValue("disposition")),
                    confidence = value["confidence"] as? Double ?: error("confidence must be number"),
                )
            } }
        }
        val schema = root["schemaVersion"] as? Double ?: error("schemaVersion must be number")
        require(schema % 1.0 == 0.0) { "schemaVersion must be integer" }
        FinalPromptDraft(schema.toInt(), root.stringValue("rawPromptFingerprint"),
            root.stringValue("systemPrompt"), root.stringValue("userPrompt"), references)
    } catch (error: Exception) {
        throw IllegalArgumentException("invalid_final_prompt_draft_json", error)
    }

    private fun requireExactKeys(value: Map<String, Any?>, expected: Set<String>) {
        require(value.keys == expected) { "unexpected_or_missing_json_field" }
    }

    private fun StringBuilder.field(key: String, value: String) {
        append('\"').append(key).append("\":").append(value).append(',')
    }

    private fun string(value: String): String = buildString {
        append('\"')
        value.forEach { char -> when (char) {
            '\\' -> append("\\\\")
            '\"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> append(char)
        } }
        append('\"')
    }
}

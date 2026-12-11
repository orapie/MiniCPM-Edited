package com.example.minicpm_v_demo.harness.rag

import com.example.minicpm_v_demo.harness.ContentFingerprint
import com.example.minicpm_v_demo.harness.HarnessModelFamily
import com.example.minicpm_v_demo.harness.attribution.AttributionRewriteTrace
import com.example.minicpm_v_demo.harness.character.CharacterPromptDebug
import com.example.minicpm_v_demo.harness.data.database.DatabaseBundleManifest
import com.example.minicpm_v_demo.harness.chat.RenderedChatPrompt
import java.io.File
import java.io.FileWriter

/**
 * Content-free audit record for one prompt compilation.
 *
 * This is deliberately metadata rather than a transcript: it contains hashes,
 * stable internal IDs, counts and reason codes, but never the user query or a
 * character/database statement.  It lets device logs distinguish no lookup,
 * no selected evidence, budget eviction and a model-side answer failure.
 */
data class RagTurnTrace(
    val mode: RagMode,
    val queryFingerprint: String,
    val modelFamily: String,
    val rendererProfile: String,
    val renderedFingerprint: String,
    val systemFingerprint: String,
    val userFingerprint: String,
    val renderedChars: Int,
    val systemChars: Int,
    val userChars: Int,
    val contextChars: Int,
    val external: ExternalRagTrace,
    val character: CharacterRagTrace? = null,
    val databaseStatusCodes: List<String> = emptyList(),
    val datasetId: String = "unavailable",
    val datasetFingerprint: String = "unavailable",
    val indexFingerprint: String = "unavailable",
    val authorizedFactIds: List<String> = emptyList(),
    val rejectedFactReasons: List<String> = emptyList(),
    val attribution: AttributionRewriteTrace? = null,
) {
    /** 将回合的检索、证据选择与归因结果压缩为一行诊断日志。 */
    fun toLogLine(): String = buildString {
        append("RAG_TRACE")
        append(" mode=").append(mode.name)
        append(" querySha=").append(queryFingerprint)
        append(" model=").append(modelFamily)
        append(" template=").append(rendererProfile)
        append(" promptSha=").append(renderedFingerprint)
        append(" systemSha=").append(systemFingerprint)
        append(" userSha=").append(userFingerprint)
        append(" chars=").append(renderedChars).append('/').append(systemChars).append('/').append(userChars)
        append(" external=").append(external.compact())
        character?.let { append(" character=").append(it.compact()) }
        append(" databaseStatus=").append(databaseStatusCodes.joinToString("+"))
        append(" dataset=").append(datasetId).append(" fingerprint=").append(datasetFingerprint)
        append(" indexFingerprint=").append(indexFingerprint)
        append(" candidates=").append(external.vectorCandidateIds.joinToString("+"))
        append(" candidateScores=").append(external.vectorCandidateScoreDetails.joinToString("+"))
        append(" contextDecisions=").append(external.decisionReasonCodes.joinToString("+"))
        append(" authorized=").append(authorizedFactIds.joinToString("+"))
        append(" injected=").append(character?.selectedItemIds.orEmpty().joinToString("+"))
        append(" rejected=").append(rejectedFactReasons.joinToString("+"))
        attribution?.let { trace ->
            append(" route=").append(trace.route)
            trace.agentCallCount?.let { append(" agentCalls=").append(it) }
            append(" attribution=").append(trace.status)
            append(':').append(trace.reason ?: "none")
            append(':').append(trace.modelId ?: "none")
        }
    }

    /** Suitable for the existing developer prompt dialog; it contains no prompt text. */
    fun toDiagnosticText(): String = buildString {
        append("RAG Phase 0 trace (不含用户问题和资料正文)\n")
        append("mode: ").append(mode.name).append('\n')
        append("querySha: ").append(queryFingerprint).append('\n')
        append("model/template: ").append(modelFamily).append(" / ").append(rendererProfile).append('\n')
        append("promptSha: ").append(renderedFingerprint).append('\n')
        append("systemSha: ").append(systemFingerprint).append(" (chars=").append(systemChars).append(")\n")
        append("userSha: ").append(userFingerprint).append(" (chars=").append(userChars).append(")\n")
        append("renderedChars: ").append(renderedChars).append(", contextChars: ").append(contextChars).append('\n')
        append("external: ").append(external.compact()).append('\n')
        append("candidateScores (id:semantic:parent:lexical:final:semanticRank:lexicalRank:rrf): ")
            .append(external.vectorCandidateScoreDetails.joinToString("+" )).append('\n')
        append("databaseStatus: ").append(databaseStatusCodes.joinToString("+")).append('\n')
        append("dataset: ").append(datasetId).append(" / ").append(datasetFingerprint).append('\n')
        append("indexFingerprint: ").append(indexFingerprint).append('\n')
        append("authorized: ").append(authorizedFactIds.joinToString()).append('\n')
        append("rejected: ").append(rejectedFactReasons.joinToString()).append('\n')
        attribution?.let { trace ->
            append("roleplay route: ").append(trace.route).append('\n')
            trace.agentCallCount?.let { append("Agent A calls: ").append(it).append('\n') }
            append("attribution: ").append(trace.status)
                .append(" / ").append(trace.reason ?: "none")
                .append(" / refs=").append(trace.referenceCount)
                .append(" / includedRefs=").append(trace.includedReferenceCount)
                .append(" / rawSha=").append(trace.rawPromptFingerprint)
                .append(" / finalSha=").append(trace.finalPromptFingerprint)
                .append(" / model=").append(trace.modelId ?: "none").append('\n')
        }
        character?.let { trace ->
            append("character: ").append(trace.compact()).append('\n')
            append("selected: ").append(trace.selectedItemIds.ifEmpty { listOf("none") }.joinToString()).append('\n')
            append("dropped: ").append(trace.droppedItemReasons.ifEmpty { listOf("none") }.joinToString()).append('\n')
            append("profile/state/possession: ")
                .append(trace.profileRoute).append('/').append(trace.stateRoute).append('/').append(trace.possessionRoute)
                .append('\n')
            append("intents/surfaces: ")
                .append(trace.queryIntents.ifEmpty { listOf("none") }.joinToString("+"))
                .append(" / ")
                .append(trace.requestedKnowledgeSurfaces.ifEmpty { listOf("none") }.joinToString("+"))
                .append('\n')
            append("routeCodes: ")
                .append(trace.queryExplanationCodes.ifEmpty { listOf("none") }.joinToString("+"))
                .append('\n')
            append("evidenceSha: ").append(trace.dynamicEvidenceFingerprint)
                .append(", selectedIdsSha: ").append(trace.selectedItemsFingerprint)
                .append(", reservedChars: ").append(trace.reservedDynamicEvidenceChars).append('\n')
        }
    }

    /** One JSONL record for local debug diagnostics; no raw prompt or query is serialized. */
    fun toJsonLine(): String = buildString {
        append('{')
        jsonField("mode", mode.name)
        append(',')
        jsonField("querySha256", queryFingerprint)
        append(',')
        jsonField("modelFamily", modelFamily)
        append(',')
        jsonField("rendererProfile", rendererProfile)
        append(',')
        jsonField("renderedSha256", renderedFingerprint)
        append(',')
        jsonField("systemSha256", systemFingerprint)
        append(',')
        jsonField("userSha256", userFingerprint)
        append(",\"renderedChars\":").append(renderedChars)
        append(",\"systemChars\":").append(systemChars)
        append(",\"userChars\":").append(userChars)
        append(",\"contextChars\":").append(contextChars)
        append(",\"external\":")
        external.appendJson(this)
        append(",\"character\":")
        character?.appendJson(this) ?: append("null")
        append(",\"databaseStatusCodes\":")
        jsonArray(databaseStatusCodes)
        append(','); jsonField("datasetId", datasetId)
        append(','); jsonField("datasetFingerprint", datasetFingerprint)
        append(','); jsonField("indexFingerprint", indexFingerprint)
        append(",\"authorizedFactIds\":"); jsonArray(authorizedFactIds)
        append(",\"rejectedFactReasons\":"); jsonArray(rejectedFactReasons)
        append(",\"attribution\":")
        attribution?.appendJson(this) ?: append("null")
        append('}')
    }

    companion object {
        fun create(
            mode: RagMode,
            userInput: String,
            modelFamily: HarnessModelFamily,
            rendered: RenderedChatPrompt,
            contextText: String,
            vectorRetrieval: VectorRetrievalAttempt,
            externalInjectionRequested: Boolean,
            sources: List<RagSource>,
            contextDecisions: List<RagContextDecision>,
            characterDebug: CharacterPromptDebug?,
            databaseManifest: DatabaseBundleManifest? = null,
            attributionTrace: AttributionRewriteTrace? = null,
        ): RagTurnTrace = RagTurnTrace(
            mode = mode,
            queryFingerprint = ContentFingerprint.sha256Short(userInput),
            modelFamily = modelFamily.name,
            rendererProfile = rendered.profile,
            renderedFingerprint = ContentFingerprint.sha256Short(rendered.renderedSinglePrompt),
            systemFingerprint = ContentFingerprint.sha256Short(rendered.splitPrompt.systemPrompt),
            userFingerprint = ContentFingerprint.sha256Short(rendered.splitPrompt.userPrompt),
            renderedChars = rendered.renderedSinglePrompt.length,
            systemChars = rendered.splitPrompt.systemPrompt.length,
            userChars = rendered.splitPrompt.userPrompt.length,
            contextChars = contextText.length,
            external = ExternalRagTrace(
                vectorSearchExecuted = vectorRetrieval.executed,
                vectorCollection = vectorRetrieval.collection,
                vectorCandidateLimit = vectorRetrieval.candidateLimit,
                vectorCandidateIds = vectorRetrieval.candidateIds,
                vectorCandidateScores = vectorRetrieval.candidateScores,
                vectorCandidateScoreDetails = vectorRetrieval.candidateScoreDetails,
                vectorElapsedMs = vectorRetrieval.elapsedMs,
                vectorBackend = vectorRetrieval.backend,
                indexVersion = vectorRetrieval.indexVersion,
                retrievalMode = vectorRetrieval.retrievalMode,
                vectorFailureCode = vectorRetrieval.failureCode,
                externalInjectionRequested = externalInjectionRequested,
                injectedSourceIds = sources.map { source -> source.stableId() },
                decisionReasonCodes = contextDecisions.map { decision ->
                    "${decision.chunkId.ifBlank { decision.stableId() }}:parent=${decision.parentClaimId}:" +
                        "source=${decision.stableId()}:${decision.decision}:${decision.reason}:score=${decision.score}:" +
                        "chars=${decision.selectedChars}/${decision.originalChars}:" +
                        "spansUtf16=${decision.selectedChunkSpans.joinToString(",") { "${it.first}-${it.second}" }}:" +
                        "selectionBoost=${decision.selectionBoost ?: "none"}:selectionScore=${decision.selectionScore ?: "none"}"
                },
            ),
            character = characterDebug?.let(CharacterRagTrace::from),
            databaseStatusCodes = characterDebug?.databaseCapabilities.orEmpty(),
            datasetId = databaseManifest?.datasetId ?: "unavailable",
            datasetFingerprint = databaseManifest?.datasetFingerprint ?: "unavailable",
            indexFingerprint = databaseManifest?.paths?.get(
                if (vectorRetrieval.backend == "bge_onnx") "bge_index" else "vector_index"
            )?.let { databaseManifest.files[it] } ?: "unavailable",
            authorizedFactIds = characterDebug?.knowledgeGraphDecisions.orEmpty()
                .filter { it.disposition.name == "SELECTED" }.map { it.claimId },
            rejectedFactReasons = characterDebug?.knowledgeGraphDecisions.orEmpty()
                .filter { it.disposition.name == "DROPPED" }.map { "${it.claimId}:${it.reason.name}" },
            attribution = attributionTrace,
        )
    }
}

/** Debug-only append-only writer for content-free per-turn JSONL audit records. */
class RagTurnTraceWriter(
    private val outputFile: File,
) {
    @Synchronized
    fun append(trace: RagTurnTrace) {
        outputFile.parentFile?.let { parent ->
            check(parent.isDirectory || parent.mkdirs()) { "Failed to create RAG trace directory" }
        }
        FileWriter(outputFile, true).use { writer ->
            writer.append(trace.toJsonLine())
            writer.append('\n')
        }
    }
}

data class ExternalRagTrace(
    val vectorSearchExecuted: Boolean,
    val vectorCollection: String,
    val vectorCandidateLimit: Int,
    val vectorCandidateIds: List<String>,
    val vectorCandidateScores: List<Double>,
    val vectorCandidateScoreDetails: List<String> = emptyList(),
    val vectorElapsedMs: Long,
    val vectorBackend: String,
    val indexVersion: String,
    val vectorFailureCode: String?,
    val retrievalMode: String = "unknown",
    val externalInjectionRequested: Boolean,
    val injectedSourceIds: List<String>,
    val decisionReasonCodes: List<String>,
) {
    fun compact(): String = "vectorExecuted=$vectorSearchExecuted,collection=$vectorCollection," +
        "candidates=${vectorCandidateIds.size}/$vectorCandidateLimit,backend=$vectorBackend,indexVersion=$indexVersion,retrievalMode=$retrievalMode," +
        "elapsedMs=$vectorElapsedMs,failure=${vectorFailureCode ?: "none"}," +
        "injectRequested=$externalInjectionRequested," +
        "injected=${injectedSourceIds.ifEmpty { listOf("none") }.joinToString("+")}," +
        "decisions=${decisionReasonCodes.size}"

    internal fun appendJson(out: StringBuilder) {
        out.append('{')
        out.append("\"vectorSearchExecuted\":").append(vectorSearchExecuted)
        out.append(',')
        out.jsonField("vectorCollection", vectorCollection)
        out.append(",\"vectorCandidateLimit\":").append(vectorCandidateLimit)
        out.append(",\"vectorCandidateIds\":")
        out.jsonArray(vectorCandidateIds)
        out.append(",\"vectorCandidateScores\":[")
        out.append(vectorCandidateScores.joinToString(","))
        out.append(']')
        out.append(",\"vectorCandidateScoreDetails\":")
        out.jsonArray(vectorCandidateScoreDetails)
        out.append(",\"vectorElapsedMs\":").append(vectorElapsedMs)
        out.append(',')
        out.jsonField("vectorBackend", vectorBackend)
        out.append(',')
        out.jsonField("indexVersion", indexVersion)
        out.append(','); out.jsonField("retrievalMode", retrievalMode)
        out.append(',')
        if (vectorFailureCode == null) {
            out.append("\"vectorFailureCode\":null")
        } else {
            out.jsonField("vectorFailureCode", vectorFailureCode)
        }
        out.append(",\"externalInjectionRequested\":").append(externalInjectionRequested)
        out.append(",\"injectedSourceIds\":")
        out.jsonArray(injectedSourceIds)
        out.append(",\"decisionReasonCodes\":")
        out.jsonArray(decisionReasonCodes)
        out.append('}')
    }
}

data class CharacterRagTrace(
    val characterId: String,
    val storyCutoff: String,
    val intent: String,
    val followUpRoute: String,
    val selectedItemIds: List<String>,
    val droppedItemReasons: List<String>,
    val profileRoute: String,
    val stateRoute: String,
    val possessionRoute: String,
    val queryIntents: List<String>,
    val requestedKnowledgeSurfaces: List<String>,
    val queryExplanationCodes: List<String>,
    val v2Status: String,
    val v1ClaimStatus: String,
    val v1RelationshipStatus: String,
    val legacyStoryExecuted: Boolean,
    val basePromptFingerprint: String,
    val dynamicEvidenceFingerprint: String,
    val selectedItemsFingerprint: String,
    val reservedDynamicEvidenceChars: Int,
) {
    fun compact(): String = "npc=$characterId,cutoff=$storyCutoff,intent=$intent,followUp=$followUpRoute," +
        "selected=${selectedItemIds.size},dropped=${droppedItemReasons.size}," +
        "v2=$v2Status,v1=$v1ClaimStatus,relations=$v1RelationshipStatus,legacy=$legacyStoryExecuted," +
        "intents=${queryIntents.joinToString("+")},surfaces=${requestedKnowledgeSurfaces.joinToString("+")}," +
        "baseSha=$basePromptFingerprint,dynamicSha=$dynamicEvidenceFingerprint," +
        "reservedChars=$reservedDynamicEvidenceChars"

    companion object {
        fun from(debug: CharacterPromptDebug): CharacterRagTrace = CharacterRagTrace(
            characterId = debug.npcId,
            storyCutoff = debug.storyCutoff,
            intent = debug.knowledgeQueryIntent,
            followUpRoute = debug.followUpRoute,
            selectedItemIds = debug.selectedItems.map { item -> "${item.kind}:${item.id}" },
            droppedItemReasons = debug.droppedItems.map { item -> "${item.kind}:${item.id}:${item.reason}" },
            profileRoute = debug.profileRoute,
            stateRoute = debug.stateRoute,
            possessionRoute = debug.possessionRoute,
            queryIntents = debug.queryIntents,
            requestedKnowledgeSurfaces = debug.requestedKnowledgeSurfaces,
            queryExplanationCodes = debug.queryExplanationCodes,
            v2Status = debug.knowledgeGraphStatus,
            v1ClaimStatus = debug.v1ClaimGraphStatus,
            v1RelationshipStatus = debug.v1RelationshipGraphStatus,
            legacyStoryExecuted = debug.legacyStoryRetrievalExecuted,
            basePromptFingerprint = debug.basePromptFingerprint,
            dynamicEvidenceFingerprint = debug.dynamicEvidenceFingerprint,
            selectedItemsFingerprint = debug.selectedItemsFingerprint,
            reservedDynamicEvidenceChars = debug.reservedDynamicEvidenceChars,
        )
    }

    internal fun appendJson(out: StringBuilder) {
        out.append('{')
        out.jsonField("characterId", characterId)
        out.append(',')
        out.jsonField("storyCutoff", storyCutoff)
        out.append(',')
        out.jsonField("intent", intent)
        out.append(',')
        out.jsonField("followUpRoute", followUpRoute)
        out.append(",\"selectedItemIds\":")
        out.jsonArray(selectedItemIds)
        out.append(",\"droppedItemReasons\":")
        out.jsonArray(droppedItemReasons)
        out.append(',')
        out.jsonField("profileRoute", profileRoute)
        out.append(',')
        out.jsonField("stateRoute", stateRoute)
        out.append(',')
        out.jsonField("possessionRoute", possessionRoute)
        out.append(",\"queryIntents\":")
        out.jsonArray(queryIntents)
        out.append(",\"requestedKnowledgeSurfaces\":")
        out.jsonArray(requestedKnowledgeSurfaces)
        out.append(",\"queryExplanationCodes\":")
        out.jsonArray(queryExplanationCodes)
        out.append(',')
        out.jsonField("v2Status", v2Status)
        out.append(',')
        out.jsonField("v1ClaimStatus", v1ClaimStatus)
        out.append(',')
        out.jsonField("v1RelationshipStatus", v1RelationshipStatus)
        out.append(",\"legacyStoryExecuted\":").append(legacyStoryExecuted)
        out.append(',')
        out.jsonField("basePromptSha256", basePromptFingerprint)
        out.append(',')
        out.jsonField("dynamicEvidenceSha256", dynamicEvidenceFingerprint)
        out.append(',')
        out.jsonField("selectedItemsSha256", selectedItemsFingerprint)
        out.append(",\"reservedDynamicEvidenceChars\":").append(reservedDynamicEvidenceChars)
        out.append('}')
    }
}

private fun RagSource.stableId(): String = "$source@$start:$end"

private fun RagContextDecision.stableId(): String = "$source@$start:$end"

private fun AttributionRewriteTrace.appendJson(out: StringBuilder) {
    out.append('{')
    out.jsonField("status", status)
    out.append(',')
    out.jsonField("reason", reason ?: "none")
    out.append(',')
    out.jsonField("rawPromptSha256", rawPromptFingerprint)
    out.append(',')
    out.jsonField("finalPromptSha256", finalPromptFingerprint)
    out.append(',')
    out.jsonField("modelId", modelId ?: "none")
    out.append(",\"referenceCount\":").append(referenceCount)
    out.append(",\"includedReferenceCount\":").append(includedReferenceCount)
    out.append(',')
    out.jsonField("finalPromptFormat", finalPromptFormat.name)
    out.append(",\"finalPromptSchemaVersion\":").append(finalPromptSchemaVersion?.toString() ?: "null")
    out.append(',')
    out.jsonField("formatFallbackReason", formatFallbackReason ?: "none")
    out.append(",\"materializationElapsedMs\":").append(materializationElapsedMs?.toString() ?: "null")
    if (route != "legacy") {
        out.append(',')
        out.jsonField("route", route)
        out.append(",\"agentCallCount\":").append(agentCallCount ?: 0)
    }
    out.append('}')
}

private fun StringBuilder.jsonField(name: String, value: String) {
    append('"').append(name.jsonEscaped()).append("\":\"").append(value.jsonEscaped()).append('"')
}

private fun StringBuilder.jsonArray(values: List<String>) {
    append('[')
    values.forEachIndexed { index, value ->
        if (index > 0) append(',')
        append('"').append(value.jsonEscaped()).append('"')
    }
    append(']')
}

private fun String.jsonEscaped(): String = buildString(length) {
    for (char in this@jsonEscaped) {
        when (char) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> append(char)
        }
    }
}

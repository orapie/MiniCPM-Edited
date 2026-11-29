package com.example.minicpm_v_demo.harness

import android.util.Log
import com.example.minicpm_v_demo.LlamaState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/** 表示一次后端生成请求所需的提示词和诊断元数据。 */
data class HarnessChatRequest(
    val userPrompt: String,
    val systemPrompt: String? = null,
    /** Correlates prompt preflight logs with optional caller-side diagnostics. */
    val observationId: String? = null,
    /** Correlates all latency stages belonging to one user turn. */
    val traceId: String? = null,
) {
    init {
        require(userPrompt.isNotBlank()) { "User prompt must not be blank" }
        require(systemPrompt == null || systemPrompt.isNotBlank()) {
            "System prompt must be null or non-blank"
        }
        require(observationId == null || observationId.isNotBlank()) {
            "Observation id must be null or non-blank"
        }
        require(traceId == null || traceId.isNotBlank()) {
            "Trace id must be null or non-blank"
        }
    }
}

/** Result of preparing the system-prefix KV state for one structured request. */
data class SystemPromptPreparation(
    val cacheHit: Boolean,
    val resetMillis: Long,
    val prefillMillis: Long,
)

/** 应用层与推理实现之间的契约。统一模型生命周期、生成流和取消操作。 */
interface HarnessBackend {
    companion object {
        private const val TAG = "HarnessBackend"
    }

    val state: StateFlow<LlamaState>

    suspend fun loadModel(modelPath: String)
    suspend fun unloadModel()
    suspend fun setSystemPrompt(prompt: String)
    suspend fun clearContext()

    /**
     * Prepares an exact system prompt. Native backends may rewind to an identical cached prefix;
     * the default implementation preserves the previous full-reset behavior for tests/mocks.
     */
    suspend fun prepareSystemPrompt(prompt: String): SystemPromptPreparation {
        val resetStartedAt = System.nanoTime()
        clearContext()
        val resetMillis = TurnTimingLogger.elapsedMillis(resetStartedAt)
        val prefillStartedAt = System.nanoTime()
        setSystemPrompt(prompt)
        return SystemPromptPreparation(
            cacheHit = false,
            resetMillis = resetMillis,
            prefillMillis = TurnTimingLogger.elapsedMillis(prefillStartedAt),
        )
    }
    fun sendUserPrompt(message: String, predictLength: Int, traceId: String? = null): Flow<String>

    /** Exact tokenizer count when the active backend exposes one; null for test/mock backends. */
    suspend fun countPromptTokens(prompt: String): Int? = null

    /**
     * Sends a role-aware chat request to the runtime.
     *
     * A structured prompt starts from a fresh context because the native runtime only accepts a
     * system message immediately after model load/reset. This also prevents a previous turn from
     * changing the authority or position of the new system message. Conversation history needed by
     * character mode is already supplied explicitly by the Harness prompt compiler.
     */
    fun sendChatPrompt(request: HarnessChatRequest, predictLength: Int): Flow<String> = flow {
        val preflightStartedAt = System.nanoTime()
        val tokenCountStartedAt = System.nanoTime()
        val systemTokens = request.systemPrompt?.let { countPromptTokens(it) }
        val userTokens = countPromptTokens(request.userPrompt)
        TurnTimingLogger.stage(
            request.traceId,
            "prompt_token_count",
            TurnTimingLogger.elapsedMillis(tokenCountStartedAt),
            "system_tokens=${systemTokens ?: -1} user_tokens=${userTokens ?: -1}",
        )
        if (systemTokens != null || userTokens != null) {
            Log.i(
                TAG,
                "Prompt preflight tokens: system=${systemTokens ?: "n/a"}, " +
                    "user=${userTokens ?: "n/a"}, " +
                    "total=${if (systemTokens != null && userTokens != null) systemTokens + userTokens else "n/a"}, " +
                    "observationId=${request.observationId ?: "n/a"}",
            )
        }
        request.systemPrompt?.let { systemPrompt ->
            val preparationStartedAt = System.nanoTime()
            val preparation = prepareSystemPrompt(systemPrompt)
            TurnTimingLogger.stage(
                request.traceId,
                "model_b_context_reset",
                preparation.resetMillis,
                "system_cache_hit=${preparation.cacheHit}",
            )
            TurnTimingLogger.stage(
                request.traceId,
                "model_b_system_prefill",
                preparation.prefillMillis,
                "cache_hit=${preparation.cacheHit}",
            )
            TurnTimingLogger.stage(
                request.traceId,
                "model_b_system_prepare",
                TurnTimingLogger.elapsedMillis(preparationStartedAt),
                "cache_hit=${preparation.cacheHit}",
            )
        }
        TurnTimingLogger.stage(
            request.traceId,
            "model_b_preflight_total",
            TurnTimingLogger.elapsedMillis(preflightStartedAt),
        )
        emitAll(sendUserPrompt(request.userPrompt, predictLength, request.traceId))
    }

    fun cancelGeneration()
    fun resetToInitialized()
    fun destroy()
}

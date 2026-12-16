package com.example.minicpm_v_demo

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import com.example.minicpm_v_demo.harness.HarnessChatRequest
import com.example.minicpm_v_demo.harness.HarnessFacade
import com.example.minicpm_v_demo.harness.HarnessModelFamily
import com.example.minicpm_v_demo.harness.TurnTimingLogger
import com.example.minicpm_v_demo.harness.character.CharacterCard
import com.example.minicpm_v_demo.harness.character.CharacterPromptDebug
import com.example.minicpm_v_demo.harness.character.CharacterFollowUpResolver
import com.example.minicpm_v_demo.harness.character.RoleplayObservationContext
import com.example.minicpm_v_demo.harness.character.RoleplayAnswerabilityDecision
import com.example.minicpm_v_demo.harness.character.RoleplayAnswerabilityGate
import com.example.minicpm_v_demo.harness.character.RoleplayOutputObserver
import com.example.minicpm_v_demo.harness.character.RoleplayLeakDiagnostics
import com.example.minicpm_v_demo.harness.character.RoleplayGenerationAction
import com.example.minicpm_v_demo.harness.character.RoleplayCharacterIdentity
import com.example.minicpm_v_demo.harness.character.RoleplayGenerationCoordinator
import com.example.minicpm_v_demo.harness.character.RoleplayOutputDecision
import com.example.minicpm_v_demo.harness.character.RoleplayOutputGuard
import com.example.minicpm_v_demo.harness.character.RoleplayVisibleText
import com.example.minicpm_v_demo.harness.rag.AndroidRagOrchestrator
import com.example.minicpm_v_demo.harness.rag.CompiledAndroidPrompt
import com.example.minicpm_v_demo.harness.rag.CompactRoleplayDelivery
import com.example.minicpm_v_demo.harness.rag.RagMode
import com.example.minicpm_v_demo.harness.rag.RagPromptLogcatPrinter
import com.example.minicpm_v_demo.harness.rag.RagSource
import com.example.minicpm_v_demo.harness.rag.RagTurnTraceWriter
import com.example.minicpm_v_demo.harness.data.HarnessDataPaths
import com.example.minicpm_v_demo.harness.data.AssetBootstrapper
import com.example.minicpm_v_demo.harness.data.database.DatabaseRuntime
import com.example.minicpm_v_demo.harness.data.database.DatabaseBundleManifest
import com.example.minicpm_v_demo.harness.data.database.DatabaseIdentity
import com.example.minicpm_v_demo.harness.data.database.DatabaseBundleHandle
import com.example.minicpm_v_demo.harness.attribution.LocalAttributionRewriteService
import com.example.minicpm_v_demo.harness.attribution.AgentBPromptFormat
import com.example.minicpm_v_demo.harness.attribution.AttributionFeatureFlags
import com.example.minicpm_v_demo.harness.attribution.AttributionModelStore
import com.example.minicpm_v_demo.harness.attribution.AttributionModelFiles
import com.example.minicpm_v_demo.harness.data.database.DatabaseTurnLease
import com.example.minicpm_v_demo.harness.session.ChatSession
import com.example.minicpm_v_demo.harness.session.ChatSessionStore
import com.example.minicpm_v_demo.harness.session.ChatTurn
import com.example.minicpm_v_demo.harness.session.MemoryStore
import io.noties.markwon.Markwon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File

/** 聊天页入口，协调媒体输入、模型生成和会话恢复。角色回合用绑定的数据包、角色和剧情截止点贯穿检索、生成与保存。 */
class MainActivity : AppCompatActivity() {

    private lateinit var recyclerChat: RecyclerView
    private lateinit var chatAdapter: ChatAdapter
    private lateinit var etInput: TextInputEditText
    private lateinit var btnSend: ImageButton
    private lateinit var btnCharacter: ImageButton
    private lateinit var btnRagMode: ImageButton
    private lateinit var btnClearChat: ImageButton
    private lateinit var btnModelManager: ImageButton
    private lateinit var cardInputBar: View
    private lateinit var appBarLayout: AppBarLayout

    private lateinit var harness: HarnessFacade
    private lateinit var sessionStore: ChatSessionStore
    private lateinit var memoryStore: MemoryStore
    private var ragOrchestrator: AndroidRagOrchestrator? = null
    private var ragTurnTraceWriter: RagTurnTraceWriter? = null
    private var boundIdentity: DatabaseIdentity? = null
    private var databaseRebinding = false
    private enum class RetrievalState { PREPARING, READY, FAILED }
    private var retrievalState = RetrievalState.PREPARING
    private var databaseJob: Job? = null
    private var startedNewChat = false
    private lateinit var databaseStatus: TextView
    // Only the signed APK defaults are used to save early OFF turns. Never load unverified history.
    private val packagedDefaults by lazy {
        assets.open("database/manifest.json").bufferedReader().use { DatabaseBundleManifest.parse(it.readText()) }
            .also { require(it.computeFingerprint() == it.datasetFingerprint) }
    }
    private var currentSession: ChatSession? = null
    private var currentRagMode: RagMode = RagMode.OFF
    /** Session-only developer A/B switch; it never changes character data. */
    private var characterKnowledgeGraphEnabled: Boolean = true
    private var generationJob: Job? = null
    private var activeRoleplayMessageId: Long? = null
    private var followReply = true
    private var openingModelSettings = false
    private var attributionWarmupJob: Job? = null
    private var isModelReady = false
    private var hasAutoLoaded = false
    private var loadedModelId: String? = null
    private var messageIdCounter = 1L
    private val messages = mutableListOf<ChatMessage>()
    private var createdWithLocale: String? = null
    private var isLocaleRestart = false
    private var currentCharacterId = ""
    private var currentStoryCutoff: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        createdWithLocale = LocaleManager.currentLanguage(this).tag
        harness = HarnessFacade.getInstance(applicationContext)
        val harnessPaths = HarnessDataPaths.from(applicationContext)
        harnessPaths.ensureRuntimeDirs()
        if (isDebuggableBuild()) {
            ragTurnTraceWriter = RagTurnTraceWriter(harnessPaths.ragTurnTraceFile)
        }
        sessionStore = sessionStoreFor(null)
        memoryStore = MemoryStore(harnessPaths)

        setContentView(R.layout.minicpm_activity_main)

        // Edge-to-edge: pad the root content for status/nav bars and the IME
        // so the bottom input bar follows the soft keyboard up. Without this,
        // targetSdk=35+ draws content behind the IME and the input bar gets
        // covered.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val rootContent = findViewById<View>(android.R.id.content)
        ViewCompat.setOnApplyWindowInsetsListener(rootContent) { v, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.updatePadding(
                left = sysBars.left,
                top = sysBars.top,
                right = sysBars.right,
                bottom = maxOf(sysBars.bottom, ime.bottom)
            )
            insets
        }

        harness.migrateLegacyLayoutIfNeeded()

        initViews()
        setupRecyclerView()
        setupClickListeners()
        updateRagModeButton()
        updateCharacterButton()
        observeEngineState()
        prepareDatabase()
    }

    private fun initViews() {
        recyclerChat = findViewById(R.id.recycler_chat)
        etInput = findViewById(R.id.et_input)
        btnSend = findViewById(R.id.btn_send)
        btnCharacter = findViewById(R.id.btn_character)
        btnRagMode = findViewById(R.id.btn_rag_mode)
        databaseStatus = findViewById(R.id.database_status)
        databaseStatus.setOnClickListener { requestDatabase() }
        btnClearChat = findViewById(R.id.btn_clear_chat)
        btnModelManager = findViewById(R.id.btn_model_manager)
        cardInputBar = findViewById(R.id.card_input_bar)
        appBarLayout = findViewById(R.id.appBarLayout)
    }

    private fun setupRecyclerView() {
        chatAdapter = ChatAdapter(Markwon.create(this))
        chatAdapter.setOnStopClick {
            harness.cancelGeneration()
            if (activeRoleplayMessageId != null) generationJob?.cancel()
        }
        chatAdapter.setOnSourcesClick { message ->
            showSourcesDialog(message.sources)
        }
        chatAdapter.setOnPromptClick { message ->
            showPromptDialog(message.debugPrompt.orEmpty(), message.debugTrace)
        }
        chatAdapter.setOnSuggestionClick { suggestion ->
            if (isModelReady) {
                etInput.setText(suggestion)
                handleUserInput()
            } else {
                Toast.makeText(this, R.string.toast_load_model_first, Toast.LENGTH_SHORT).show()
            }
        }

        recyclerChat.layoutManager = LinearLayoutManager(this)
        recyclerChat.adapter = chatAdapter
        // 上翻阅读时不抢滚动位置。用户滑回底部或发送下一条消息后，继续跟随生成。
        recyclerChat.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                when (newState) {
                    RecyclerView.SCROLL_STATE_DRAGGING -> followReply = false
                    RecyclerView.SCROLL_STATE_IDLE -> followReply = !recyclerView.canScrollVertically(1)
                }
            }
        })

        cardInputBar.viewTreeObserver.addOnGlobalLayoutListener {
            recyclerChat.setPadding(
                recyclerChat.paddingLeft,
                recyclerChat.paddingTop,
                recyclerChat.paddingRight,
                cardInputBar.height
            )
        }

        messages.add(ChatMessage.WelcomeCard())
        restoreRecentSessionMessages()
        chatAdapter.submitList(messages.toList())
    }

    private fun restoreRecentSessionMessages() {
        val restoredTurns = currentSession?.turns.orEmpty().takeLast(20)
        if (restoredTurns.isEmpty()) return
        var nextId = messageIdCounter
        restoredTurns.forEach { turn ->
            messages.add(
                ChatMessage.UserMessage(
                    id = nextId++,
                    text = turn.userText,
                ),
            )
            messages.add(
                ChatMessage.AiMessage(
                    id = nextId++,
                    text = turn.assistantText,
                    isGenerating = false,
                    ragMode = runCatching { RagMode.valueOf(turn.ragMode) }.getOrNull(),
                    sources = turn.sources,
                    debugPrompt = turn.renderedPrompt,
                ),
            )
        }
        messageIdCounter = nextId
    }

    private fun setupClickListeners() {
        btnSend.setOnClickListener { handleUserInput() }
        btnCharacter.setOnClickListener { showCharacterDialog() }
        btnRagMode.setOnClickListener { showRagModeDialog() }
        btnClearChat.setOnClickListener { showClearChatDialog() }
        btnModelManager.setOnClickListener { openModelSettings() }

        etInput.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                collapseAppBar()
                scrollToBottom()
            }
        }
    }

    private fun collapseAppBar() {
        appBarLayout.setExpanded(false, true)
    }

    private fun scrollToBottom() {
        recyclerChat.post {
            val adapterCount = chatAdapter.itemCount
            if (adapterCount == 0) return@post
            val layoutManager = recyclerChat.layoutManager as? LinearLayoutManager ?: return@post
            val lastView = layoutManager.findViewByPosition(adapterCount - 1)
            if (lastView != null) {
                val offset = recyclerChat.height - recyclerChat.paddingBottom - lastView.height
                layoutManager.scrollToPositionWithOffset(adapterCount - 1, offset.coerceAtMost(0))
            } else {
                recyclerChat.scrollToPosition(adapterCount - 1)
            }
        }
    }

    private fun showClearChatDialog() {
        AlertDialog.Builder(this)
            .setTitle(R.string.clear_chat)
            .setMessage(R.string.clear_chat_confirm)
            .setPositiveButton(R.string.confirm) { _, _ ->
                clearChat()
            }
            .setNeutralButton(R.string.history_view) { _, _ -> showReadOnlyHistory() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun sessionStoreFor(bundle: DatabaseBundleHandle?): ChatSessionStore = ChatSessionStore(
        paths = HarnessDataPaths.from(applicationContext),
        datasetIdentity = bundle?.let(DatabaseIdentity::from),
        allowedCharacterIds = bundle?.validated?.characterIds,
        allowedCutoffs = bundle?.validated?.cutoffs?.keys,
    )

    private fun showReadOnlyHistory() {
        lifecycleScope.launch {
            val sessions = withContext(Dispatchers.IO) { sessionStore.listHistory() }
            if (sessions.isEmpty()) {
                Toast.makeText(this@MainActivity, R.string.history_empty, Toast.LENGTH_SHORT).show()
                return@launch
            }
            val labels = sessions.map { session ->
                val dataset = session.datasetId ?: getString(R.string.history_legacy)
                val date = java.text.DateFormat.getDateTimeInstance().format(java.util.Date(session.updatedAt))
                "${session.characterId} · $dataset · $date"
            }.toTypedArray()
            AlertDialog.Builder(this@MainActivity).setTitle(R.string.history_view)
                .setItems(labels) { _, which ->
                    val session = sessions[which]
                    val content = session.turns.joinToString("\n\n") { turn ->
                        "${getString(R.string.history_player)}：${turn.userText}\n${getString(R.string.history_character)}：${turn.assistantText}"
                    }.ifBlank { getString(R.string.history_empty) }
                    AlertDialog.Builder(this@MainActivity).setTitle(labels[which]).setMessage(content)
                        .setPositiveButton(android.R.string.ok, null).show()
                }.setNegativeButton(android.R.string.cancel, null).show()
        }
    }

    private fun clearChatUI() {
        chatAdapter.clearActiveAiMessage()
        messages.clear()
        messages.add(ChatMessage.WelcomeCard())
        messageIdCounter = 1L
        chatAdapter.submitList(messages.toList())
    }

    private fun clearChat() {
        if (databaseRebinding) return
        databaseRebinding = true
        enableInput(false)
        if (generationJob?.isActive == true) harness.cancelGeneration()
        lifecycleScope.launch {
            try {
                generationJob?.cancelAndJoin()
                withContext(Dispatchers.IO) {
                    if (harness.state.value is LlamaState.ModelReady) harness.clearContext()
                    if (boundIdentity != null) sessionStore.clearRecentSession()
                    else packagedSessionStore().clearRecentSession()
                }
                startedNewChat = true
                currentSession = null
                clearChatUI()
                Toast.makeText(this@MainActivity, R.string.clear_chat_toast, Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Log.e(TAG, "Error clearing context", e)
                Toast.makeText(this@MainActivity, getString(R.string.toast_clear_chat_failed, e.message), Toast.LENGTH_SHORT).show()
            } finally {
                databaseRebinding = false
                enableInput(isModelReady)
            }
        }
    }

    private fun observeEngineState() {
        lifecycleScope.launch {
            harness.state.collect { state ->
                isModelReady = state is LlamaState.ModelReady
                when (state) {
                    is LlamaState.Uninitialized,
                    is LlamaState.Initializing -> {
                        enableInput(false)
                    }
                    is LlamaState.Initialized -> {
                        enableInput(false)
                        if (!hasAutoLoaded) {
                            hasAutoLoaded = true
                            loadDefaultModel()
                        }
                    }
                    is LlamaState.LoadingModel -> {
                        enableInput(false)
                    }
                    is LlamaState.ModelReady -> {
                        loadedModelId = harness.getSelectedModel().id
                        enableInput(true)
                        warmAttributionModelIfNeeded()
                    }
                    is LlamaState.ProcessingSystemPrompt,
                    is LlamaState.ProcessingUserPrompt,
                    is LlamaState.Generating -> {
                        enableInput(false)
                    }
                    is LlamaState.UnloadingModel -> {
                        enableInput(false)
                    }
                    is LlamaState.Error -> {
                        enableInput(false)
                    }
                }
            }
        }
    }

    private fun enableInput(enable: Boolean) {
        val allowed = enable && !databaseRebinding && activeRoleplayMessageId == null
        etInput.isEnabled = allowed
        btnSend.isEnabled = allowed
    }

    private fun loadDefaultModel() {
        val availability = harness.getSelectedModelAvailability()
        val model = availability.model

        if (availability.ggufMissing) {
            promptDownloadModel()
            return
        }

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                harness.loadSelectedModel()
                loadedModelId = model.id
            } catch (e: Exception) {
                Log.e(TAG, "Error loading model", e)
                harness.resetToInitialized()
                hasAutoLoaded = false
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, getString(R.string.toast_model_load_failed, e.message), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /** Warm an enabled Agent A after B is ready, including after process restart or direct chat launch. */
    private fun warmAttributionModelIfNeeded() {
        if (attributionWarmupJob?.isActive == true) return
        val flags = AttributionFeatureFlags(applicationContext)
        if (!flags.localAgentAEnabled &&
            (currentRagMode != RagMode.CHARACTER_RAG || flags.useLegacyRoleplayRoute)
        ) return
        val files = AttributionModelStore(applicationContext).getSelectedModelFiles()
        if (!files.llmFile.isFile) return
        val engine = AttributionLlamaEngine.getInstance(applicationContext)
        if (engine.loadedModelPath.value == files.llmFile.absolutePath) return
        attributionWarmupJob = lifecycleScope.launch(Dispatchers.IO) {
            runCatching {
                engine.loadTextModel(files.entry.model, files.llmFile)
            }.onSuccess {
                Log.i(TAG, "Agent A warmup complete: ${files.entry.model.id}")
            }.onFailure { error ->
                if (error is CancellationException) throw error
                Log.w(TAG, "Agent A warmup failed; turn-time fallback remains available", error)
            }
        }
    }

    private fun openModelSettings(agentA: Boolean = false) {
        openingModelSettings = true
        val intent = Intent(this, ModelManagerActivity::class.java)
        if (agentA) intent.putExtra(ModelManagerActivity.EXTRA_OPEN_AGENT_A, true)
        startActivity(intent)
    }

    private fun promptDownloadModel() {
        AlertDialog.Builder(this)
            .setTitle(R.string.download_prompt_title)
            .setMessage(R.string.download_prompt_all_missing)
            .setCancelable(false)
            .setPositiveButton(R.string.go_download) { _, _ ->
                startActivity(Intent(this, ModelManagerActivity::class.java))
            }
            .setNegativeButton(R.string.later) { _, _ ->
                Toast.makeText(
                    this,
                    R.string.download_prompt_hint,
                    Toast.LENGTH_LONG
                ).show()
            }
            .show()
    }

    /** 提交输入前获取数据包租约，把本轮使用的角色、模型和会话固定到生成任务中，任务结束后释放租约。 */
    private fun handleUserInput() {
        if (databaseRebinding || activeRoleplayMessageId != null) return
        val turnStartedAt = System.nanoTime()
        val rawQuestion = etInput.text.toString()
        if (rawQuestion.isBlank()) {
            Toast.makeText(this, R.string.toast_empty_input, Toast.LENGTH_SHORT).show()
            return
        }
        // initialize() holds the runtime monitor throughout installation. An unbound OFF
        // turn must not call beginTurn() and block the UI behind that monitor.
        if (currentRagMode != RagMode.OFF && !requestDatabase()) return
        val lease = if (boundIdentity == null) null else DatabaseRuntime.beginTurn()
        if (lease?.identity != boundIdentity) {
            lease?.close()
            prepareDatabase(retryInput = true)
            return
        }
        if (lease == null) startedNewChat = true
        val flags = AttributionFeatureFlags(applicationContext)
        val binding = TurnBinding(
            identity = lease?.identity, mode = currentRagMode, characterId = currentCharacterId,
            storyCutoff = currentStoryCutoff, session = currentSession, store = sessionStore,
            orchestrator = ragOrchestrator, modelId = harness.getSelectedModel().id,
            modelFamily = harness.getSelectedModelSpec().family,
            compactRoleplay = currentRagMode == RagMode.CHARACTER_RAG && !flags.useLegacyRoleplayRoute,
            agentAModel = if (currentRagMode == RagMode.CHARACTER_RAG) {
                AttributionModelStore(applicationContext).getSelectedModelFiles()
            } else null,
            agentBPromptFormat = if (isDebuggableBuild()) flags.agentBPromptFormat else AgentBPromptFormat.TEXT,
            knowledgeGraphEnabled = characterKnowledgeGraphEnabled,
        )

        val userMsg = if (binding.compactRoleplay) rawQuestion else rawQuestion.trim()
        etInput.clearFocus()
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(etInput.windowToken, 0)

        etInput.text = null
        enableInput(false)

        collapseAppBar()

        val msgId = messageIdCounter++
        followReply = true
        val userMessage = ChatMessage.UserMessage(id = msgId, text = userMsg)
        messages.add(userMessage)
        chatAdapter.submitList(messages.toList()) {
            scrollToBottom()
        }

        val aiMsgId = messageIdCounter++
        if (binding.mode == RagMode.CHARACTER_RAG) activeRoleplayMessageId = aiMsgId
        val traceId = "turn-$aiMsgId-${System.currentTimeMillis()}"
        TurnTimingLogger.event(
            traceId,
            "turn_start",
            "mode=${binding.mode} model=${binding.modelId} input_chars=${userMsg.length}",
        )
        val aiMessage = ChatMessage.AiMessage(id = aiMsgId, text = "", isGenerating = true)
        messages.add(aiMessage)
        chatAdapter.setActiveAiMessage(aiMsgId)
        chatAdapter.submitList(messages.toList()) {
            scrollToBottom()
        }

        generationJob = lifecycleScope.launch(Dispatchers.Default) {
            TurnTimingLogger.stage(
                traceId,
                "dispatch_queue",
                TurnTimingLogger.elapsedMillis(turnStartedAt),
            )
            val compileStartedAt = System.nanoTime()
            val promptInput = compilePromptForHarness(userMsg, binding, traceId)
            TurnTimingLogger.stage(
                traceId,
                "prompt_pipeline_total",
                TurnTimingLogger.elapsedMillis(compileStartedAt),
                "mode=${promptInput.compiled?.mode ?: RagMode.OFF} sources=${promptInput.compiled?.sources?.size ?: 0}",
            )
            val responseStartedAt = System.nanoTime()
            currentCoroutineContext().ensureActive()
            if (binding.mode == RagMode.CHARACTER_RAG) ensureRoleplayBinding(binding)
            // 从点击发送计时。重试可以清空草稿，但每轮只记录一次首次展示。
            var firstTextShown = false
            fun recordFirstText(text: String) {
                if (firstTextShown || text.isBlank()) return
                firstTextShown = true
                TurnTimingLogger.stage(traceId, "ui_first_visible_text", TurnTimingLogger.elapsedMillis(turnStartedAt))
            }

            suspend fun showDraft(text: String) = withContext(Dispatchers.Main.immediate) {
                if (binding.mode == RagMode.CHARACTER_RAG) ensureRoleplayBinding(binding)
                val index = messages.indexOfFirst { it.id == aiMsgId }
                val message = messages.getOrNull(index) as? ChatMessage.AiMessage ?: return@withContext
                if (!message.isGenerating || message.text == text) return@withContext
                messages[index] = message.copy(text = text)
                chatAdapter.updateStreamingText(aiMsgId, text)
                recordFirstText(text)
                if (followReply) scrollToBottom()
            }

            val outcome = when {
                promptInput.compiled?.compactDelivery == CompactRoleplayDelivery.MissingAgentModel ->
                    GenerationOutcome(getString(R.string.compact_agent_required))
                promptInput.isCharacterRoleplay -> generateStreamingRoleplay(promptInput, userMsg, binding, ::showDraft)
                else -> generateStreamingResponse(promptInput, ::showDraft)
            }
            currentCoroutineContext().ensureActive()
            if (binding.mode == RagMode.CHARACTER_RAG) ensureRoleplayBinding(binding)
            TurnTimingLogger.stage(
                traceId,
                "response_pipeline_total",
                TurnTimingLogger.elapsedMillis(responseStartedAt),
                "output_chars=${outcome.visibleText.length}",
            )
            if (outcome.persistedAssistantText != null && (binding.mode == RagMode.OFF || promptInput.compiled != null)) {
                val persistenceStartedAt = System.nanoTime()
                saveCompletedHarnessTurn(
                    userMsg = userMsg,
                    assistantText = outcome.persistedAssistantText,
                    promptInput = promptInput,
                    aiMsgId = aiMsgId,
                    binding = binding,
                )
                TurnTimingLogger.stage(
                    traceId,
                    "session_persist",
                    TurnTimingLogger.elapsedMillis(persistenceStartedAt),
                )
            }
            val uiCommitStartedAt = System.nanoTime()
            withContext(Dispatchers.Main) {
                val index = messages.indexOfFirst { it.id == aiMsgId }
                if (index >= 0) {
                    messages[index] = (messages[index] as ChatMessage.AiMessage).copy(
                        text = outcome.visibleText,
                        isGenerating = false,
                        ragMode = promptInput.compiled?.mode,
                        sources = promptInput.compiled?.sources.orEmpty(),
                        debugPrompt = promptInput.debugPrompt,
                        debugTrace = promptInput.debugTrace,
                    )
                }
                chatAdapter.setGeneratingDone(aiMsgId)
                chatAdapter.clearActiveAiMessage()
                chatAdapter.submitList(messages.toList())
                recordFirstText(outcome.visibleText)
                if (activeRoleplayMessageId == aiMsgId) activeRoleplayMessageId = null
                enableInput(true)
                if (followReply) scrollToBottom()
                if (promptInput.compiled?.compactDelivery == CompactRoleplayDelivery.MissingAgentModel) {
                    Snackbar.make(recyclerChat, R.string.compact_agent_required, Snackbar.LENGTH_LONG)
                        .setAction(R.string.compact_configure_agent) { openModelSettings(agentA = true) }
                        .show()
                }
            }
            TurnTimingLogger.stage(
                traceId,
                "ui_final_commit",
                TurnTimingLogger.elapsedMillis(uiCommitStartedAt),
            )
        }
        generationJob?.invokeOnCompletion { error ->
            TurnTimingLogger.stage(
                traceId,
                "turn_total",
                TurnTimingLogger.elapsedMillis(turnStartedAt),
                "status=${when {
                    error == null -> "success"
                    error is CancellationException -> "cancelled"
                    else -> "failed"
                }}",
            )
            lease?.close()
            if (binding.mode == RagMode.CHARACTER_RAG) lifecycleScope.launch {
                if (activeRoleplayMessageId == aiMsgId) {
                    activeRoleplayMessageId = null
                    if (error != null) {
                        messages.removeAll { it.id == aiMsgId }
                        chatAdapter.clearActiveAiMessage()
                        chatAdapter.submitList(messages.toList())
                        enableInput(isModelReady)
                    }
                }
            }
        }
    }

    private fun ensureRoleplayBinding(binding: TurnBinding) {
        if (binding.identity != boundIdentity || binding.characterId != currentCharacterId ||
            binding.storyCutoff != currentStoryCutoff || binding.mode != currentRagMode ||
            binding.modelId != harness.getSelectedModel().id
        ) throw CancellationException("roleplay_binding_changed")
    }

    private fun setRetrievalState(state: RetrievalState) {
        retrievalState = state
        databaseStatus.visibility = if (state == RetrievalState.READY) View.INVISIBLE else View.VISIBLE
        databaseStatus.isEnabled = state == RetrievalState.FAILED
        databaseStatus.setText(if (state == RetrievalState.FAILED) R.string.database_retry else R.string.database_preparing)
    }

    /** Installation and binding are separate. Reuse the installed handle after a binding failure. */
    private fun prepareDatabase(retry: Boolean = false, retryInput: Boolean = false) {
        if (databaseJob?.isActive == true) return
        setRetrievalState(RetrievalState.PREPARING)
        databaseJob = lifecycleScope.launch {
            var lease: DatabaseTurnLease? = null
            var pending: AndroidRagOrchestrator? = null
            try {
                AssetBootstrapper.startAsync(applicationContext, retry).await()
                val start = System.nanoTime()
                val bundle = withContext(Dispatchers.IO) {
                    lease = DatabaseRuntime.beginTurn()
                    checkNotNull(lease?.bundle) { "database_installation_unavailable" }
                }
                val store = sessionStoreFor(bundle)
                val (recent, cards) = withContext(Dispatchers.IO) {
                    val orchestrator = AndroidRagOrchestrator.fromBundle(
                        bundle, File(miniCpmRoot, "program/prompts/roleplay_system.prompt"),
                        com.example.minicpm_v_demo.harness.rag.VectorRetrievalFeatureFlags.from(applicationContext),
                        LocalAttributionRewriteService(applicationContext, isForegroundRuntimeReady = {
                            harness.state.value is LlamaState.ModelReady
                        }),
                    )
                    pending = orchestrator
                    store.loadRecentSession() to orchestrator.availableCharacters()
                }
                // Never cancel an early plain chat, drop its messages or reset its KV context.
                while (generationJob?.isCompleted == false) generationJob?.join()
                val identity = DatabaseIdentity.from(bundle)
                val previous = ragOrchestrator
                // Changing an already active dataset is the only case that needs a native reset.
                if (boundIdentity != null && boundIdentity != identity && harness.state.value is LlamaState.ModelReady) {
                    databaseRebinding = true
                    enableInput(false)
                    try {
                        withContext(Dispatchers.IO) { harness.clearContext() }
                    } finally {
                        databaseRebinding = false
                        enableInput(isModelReady)
                    }
                }
                if (boundIdentity != identity) {
                    val keepChat = boundIdentity == null && startedNewChat
                    sessionStore = store
                    boundIdentity = identity
                    currentSession = if (keepChat) currentSession?.takeIf {
                        it.datasetId == identity.datasetId && it.datasetFingerprint == identity.fingerprint
                    } else recent
                    currentCharacterId = currentSession?.characterId ?: bundle.manifest.defaultCharacterId
                    currentStoryCutoff = currentSession?.storyCutoff ?: bundle.manifest.defaultStoryCutoff
                    if (!keepChat) {
                        clearChatUI()
                        restoreRecentSessionMessages()
                        chatAdapter.submitList(messages.toList())
                    }
                }
                ragOrchestrator = checkNotNull(pending)
                pending = null
                previous?.let { Thread({ it.close() }, "rag-encoder-close").start() }
                updateCharacterButton(cards.firstOrNull { it.npcId == currentCharacterId })
                setRetrievalState(RetrievalState.READY)
                Log.i(TAG, "Database retrieval ready bind_ms=${(System.nanoTime() - start) / 1_000_000}")
                if (retryInput && isModelReady && etInput.text?.isNotBlank() == true) handleUserInput()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.e(TAG, "Database preparation failed", e)
                setRetrievalState(RetrievalState.FAILED)
            } finally {
                lease?.close()
                pending?.let { Thread({ it.close() }, "rag-encoder-close").start() }
            }
        }
    }

    private fun requestDatabase(): Boolean {
        if (retrievalState == RetrievalState.READY && ragOrchestrator != null) return true
        if (retrievalState == RetrievalState.FAILED) prepareDatabase(retry = true)
        Toast.makeText(this, R.string.database_preparing, Toast.LENGTH_SHORT).show()
        return false
    }

    private suspend fun generateStreamingRoleplay(
        promptInput: HarnessPromptInput,
        userMsg: String,
        binding: TurnBinding,
        showDraft: suspend (String) -> Unit,
    ): GenerationOutcome {
        val coordinator = RoleplayGenerationCoordinator()
        var request = promptInput.request
        var useFixedResponse = promptInput.fixedResponse != null
        val identity = promptInput.roleplayIdentity ?: RoleplayCharacterIdentity("")
        val references = promptInput.compiled?.referenceTexts.orEmpty()
        val profile = promptInput.compiled?.publicProfileReply
        val previous = binding.session?.turns?.lastOrNull()?.assistantText
        for (attempt in 0..RoleplayGenerationCoordinator.MAX_REPAIR_ATTEMPTS) {
            val rawResult = collectRawResponse(
                request, promptInput.predictLength, promptInput.fixedResponse, useFixedResponse,
            ) { raw ->
                if (!useFixedResponse) {
                    RoleplayOutputGuard.preview(raw, identity, userMsg, references, previous, profile)
                        ?.let { showDraft(it) }
                }
            }
            when (rawResult) {
                is RawGenerationResult.Failed -> {
                    observeRoleplayAttempt(promptInput, userMsg, rawResult.partialOutput, attempt, null, "failed")
                    Log.e(TAG, "Roleplay generation failed", rawResult.error)
                    return GenerationOutcome(
                        visibleText = if (rawResult.error is CompactPromptTooLong) {
                            getString(R.string.compact_prompt_too_long)
                        } else getString(R.string.generation_failed, rawResult.error.message ?: rawResult.error::class.java.simpleName),
                    )
                }
                is RawGenerationResult.Completed -> {
                    val action = TurnTimingLogger.measure(request?.traceId ?: promptInput.traceId, "output_guard") {
                        coordinator.resolve(
                            attempt,
                            rawResult.rawOutput,
                            identity.name,
                            userMsg,
                            identity.aliases,
                            fixedResponse = useFixedResponse,
                            publicProfileReply = profile,
                            referenceTexts = references,
                            previousAssistantText = previous,
                        )
                    }
                    observeRoleplayAttempt(promptInput, userMsg, rawResult.rawOutput, attempt, action, "completed")
                    when (action) {
                        is RoleplayGenerationAction.Deliver -> return GenerationOutcome(
                            visibleText = action.visibleText,
                            persistedAssistantText = action.visibleText.takeIf { action.persistVisibleText },
                        )
                        is RoleplayGenerationAction.Fallback -> return GenerationOutcome(
                            visibleText = action.visibleText,
                            persistedAssistantText = action.visibleText.takeIf { action.persistVisibleText },
                        )
                        is RoleplayGenerationAction.Retry -> {
                            // The repair request contains only the new prompt and its explicit context.
                            if (request == null) return GenerationOutcome(RoleplayGenerationCoordinator.DEFAULT_SAFE_FALLBACK)
                            showDraft("")
                            request = request.withRoleplayRepairInstruction(action.ruleIds)
                            useFixedResponse = false
                            Log.i(TAG, "Retrying roleplay generation after rules=${action.ruleIds.joinToString(",")}")
                        }
                    }
                }
            }
        }
        return GenerationOutcome(visibleText = RoleplayGenerationCoordinator.DEFAULT_SAFE_FALLBACK)
    }

    /** 把普通聊天的累计输出增量刷新到当前气泡，并在本轮结束后返回可展示和可保存的结果。 */
    private suspend fun generateStreamingResponse(
        promptInput: HarnessPromptInput,
        showDraft: suspend (String) -> Unit,
    ): GenerationOutcome {
        val rawResult = collectRawResponse(
            request = promptInput.request,
            predictLength = promptInput.predictLength,
            fixedResponse = promptInput.fixedResponse,
            useFixedResponse = promptInput.fixedResponse != null,
            onCurrentText = showDraft,
        )
        return when (rawResult) {
            is RawGenerationResult.Failed -> {
                Log.e(TAG, "Generation failed", rawResult.error)
                GenerationOutcome(
                    visibleText = getString(
                        R.string.generation_failed,
                        rawResult.error.message ?: rawResult.error::class.java.simpleName,
                    ),
                )
            }
            is RawGenerationResult.Completed -> {
                val visible = RoleplayVisibleText.extract(rawResult.rawOutput).visibleText
                if (visible.isBlank()) {
                    GenerationOutcome(visibleText = getString(R.string.generation_empty_response))
                } else {
                    GenerationOutcome(
                        visibleText = rawResult.rawOutput,
                        persistedAssistantText = rawResult.rawOutput,
                    )
                }
            }
        }
    }

    /** 统一收集模型流和固定回应。协程取消向上透传，生成异常则连同已收集文本返回。 */
    private suspend fun collectRawResponse(
        request: HarnessChatRequest?,
        predictLength: Int,
        fixedResponse: String?,
        useFixedResponse: Boolean,
        onCurrentText: suspend (String) -> Unit,
    ): RawGenerationResult {
        val rawResponse = StringBuilder()
        val responseFlow: Flow<String> = if (useFixedResponse && fixedResponse != null) {
            flowOf(fixedResponse)
        } else {
            harness.sendChatPrompt(checkNotNull(request), predictLength)
        }
        return try {
            responseFlow.collect { token ->
                rawResponse.append(token)
                onCurrentText(rawResponse.toString())
            }
            RawGenerationResult.Completed(rawResponse.toString())
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            RawGenerationResult.Failed(error, rawResponse.toString())
        }
    }

    private fun observeRoleplayAttempt(
        promptInput: HarnessPromptInput,
        userInput: String,
        rawOutput: String,
        attempt: Int,
        action: RoleplayGenerationAction?,
        completion: String,
    ) {
        val observationContext = promptInput.roleplayObservationContext ?: return
        val visibleOutput = RoleplayVisibleText.extract(rawOutput).visibleText
        val decision = action?.toGuardDecision()
        val includeRawRoleplayOutput = RoleplayLeakDiagnostics
            .isRawOutputLoggingEnabled(applicationContext)
        val observation = RoleplayOutputObserver.observe(
            context = observationContext,
            rawOutput = rawOutput,
            visibleOutput = visibleOutput,
            completion = completion,
            includeRawText = includeRawRoleplayOutput,
            attempt = attempt,
            decision = decision,
            userInput = userInput,
        )
        Log.i(TAG, observation.toLogLine(includeRawText = includeRawRoleplayOutput))
    }

    /** 依据回合绑定选择普通聊天或 RAG 路径，并将编译结果转换为后端请求。 */
    private suspend fun compilePromptForHarness(
        userMsg: String,
        binding: TurnBinding,
        traceId: String,
    ): HarnessPromptInput {
        if (binding.mode == RagMode.OFF) {
            return HarnessPromptInput(HarnessChatRequest(userPrompt = userMsg, traceId = traceId), null)
        }
        val orchestrator = binding.orchestrator
            ?: return HarnessPromptInput(HarnessChatRequest(userPrompt = userMsg, traceId = traceId), null,
                fixedResponse = getString(R.string.database_compile_failed))
        val compiled = runCatching {
            val followUpTarget = TurnTimingLogger.measure(traceId, "follow_up_resolution") {
                CharacterFollowUpResolver.resolve(
                    session = binding.session,
                    userInput = userMsg,
                    characterId = binding.characterId,
                    storyCutoff = binding.storyCutoff,
                    knownCharacterNames = orchestrator.availableCharacters().flatMap { character ->
                        listOf(character.identity.name) + character.identity.aliases
                    },
                    datasetIdentity = requireNotNull(binding.identity),
                )
            }
            val conversationSession = binding.session?.takeIf {
                it.datasetId == binding.identity?.datasetId && it.datasetFingerprint == binding.identity?.fingerprint &&
                    it.characterPackId == binding.identity?.datasetId && it.characterId == binding.characterId &&
                    it.storyCutoff == binding.storyCutoff
            }
            val compiled = if (binding.compactRoleplay) {
                orchestrator.compileCompact(
                    userInput = userMsg, characterId = binding.characterId, storyCutoff = binding.storyCutoff,
                    conversationSession = conversationSession, knowledgeGraphEnabled = binding.knowledgeGraphEnabled,
                    followUpTarget = followUpTarget, modelFamily = binding.modelFamily, modelFiles = binding.agentAModel,
                    binding = listOf(binding.identity, binding.characterId, binding.storyCutoff,
                        binding.session?.sessionId, binding.modelId).joinToString("\u0000"),
                    traceId = traceId,
                )
            } else {
                orchestrator.compile(
                    userInput = userMsg, mode = binding.mode, characterId = binding.characterId,
                    storyCutoff = binding.storyCutoff, conversationSession = conversationSession,
                    knowledgeGraphEnabled = binding.knowledgeGraphEnabled, followUpTarget = followUpTarget,
                    modelFamily = binding.modelFamily, agentBPromptFormat = binding.agentBPromptFormat, traceId = traceId,
                )
            }
            val characterDebug = compiled.characterDebug as? CharacterPromptDebug
            Log.d(
                TAG,
                "Compiled ${compiled.mode} prompt: sources=${compiled.sources.size}, " +
                    "contextChars=${compiled.contextText.length}, renderedChars=${compiled.renderedPrompt.length}, " +
                    "systemChars=${compiled.rendered.splitPrompt.systemPrompt.length}, " +
                    "userChars=${compiled.rendered.splitPrompt.userPrompt.length}, " +
                    "graphEnabled=$characterKnowledgeGraphEnabled, " +
                    "knowledgeIntent=${characterDebug?.knowledgeQueryIntent}, " +
                    "followUp=${characterDebug?.followUpRoute}, " +
                    "v2=${characterDebug?.knowledgeGraphStatus}/${characterDebug?.knowledgeGraphInjectedChars}, " +
                    "v1Claims=${characterDebug?.v1ClaimGraphStatus}/${characterDebug?.v1ClaimGraphInjectedChars}, " +
                    "v1Relations=${characterDebug?.v1RelationshipGraphStatus}/${characterDebug?.v1RelationshipGraphInjectedChars}, " +
                    "profile=${characterDebug?.profileRoute}/${characterDebug?.profileCandidateCount}/" +
                        "${characterDebug?.profileSelectedIds?.size}/${characterDebug?.profileBudgetDroppedCount}/" +
                        "${characterDebug?.profileInjectedChars}, " +
                    "state=${characterDebug?.stateRoute}/${characterDebug?.stateCandidateCount}/" +
                        "${characterDebug?.stateSelectedIds?.size}/${characterDebug?.stateBudgetDroppedCount}/" +
                        "${characterDebug?.stateInjectedChars}, " +
                    "possession=${characterDebug?.possessionRoute}/${characterDebug?.possessionCandidateCount}/" +
                        "${characterDebug?.possessionSelectedCount}/${characterDebug?.possessionBudgetDroppedCount}/" +
                        "${characterDebug?.possessionInjectedChars}, " +
                    "legacyStory=${characterDebug?.legacyStoryRetrievalExecuted}, " +
                    "legacyMemory=${characterDebug?.legacyMemoryRetrievalExecuted}, " +
                    "estimatedSystemTokens=${characterDebug?.estimatedPromptTokens}, " +
                    "estimatedUserTokens=${characterDebug?.estimatedUserTokens}",
            )
            Log.d(TAG, compiled.turnTrace.toLogLine())
            val attributionTrace = compiled.attributionTrace
            Log.i(
                TAG,
                "ATTRIBUTION_TRACE " +
                    "status=${attributionTrace?.status ?: "not_applicable"} " +
                    "reason=${attributionTrace?.reason ?: "none"} " +
                    "model=${attributionTrace?.modelId ?: "none"} " +
                    "references=${attributionTrace?.referenceCount ?: 0} " +
                    "includedReferences=${attributionTrace?.includedReferenceCount ?: 0} " +
                    "format=${attributionTrace?.finalPromptFormat ?: "none"} " +
                    "schema=${attributionTrace?.finalPromptSchemaVersion ?: "none"} " +
                    "formatFallback=${attributionTrace?.formatFallbackReason ?: "none"} " +
                    "rawSha=${attributionTrace?.rawPromptFingerprint ?: "none"} " +
                    "finalSha=${attributionTrace?.finalPromptFingerprint ?: "none"}",
            )
            // Debug builds always print the complete Agent-A request/result and the exact
            // validated system/user messages delivered to Model B. Release builds never do.
            if (isDebuggableBuild() && compiled.stageLogs.isNotEmpty()) {
                runCatching {
                    RagPromptLogcatPrinter.print(traceId, compiled.stageLogs)
                }.onFailure { error ->
                    // Raw prompt diagnostics must never change compile or generation behavior.
                    Log.w(TAG, "Failed to print transient RAG prompt diagnostics", error)
                }
            }
            runCatching { ragTurnTraceWriter?.append(compiled.turnTrace) }
                .onFailure { error -> Log.w(TAG, "Failed to append content-free RAG trace", error) }
            compiled
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            Log.e(TAG, "Database prompt compilation failed", error)
            return HarnessPromptInput(HarnessChatRequest(userPrompt = userMsg, traceId = traceId), null,
                fixedResponse = getString(R.string.database_compile_failed))
        }
        val roleplayIdentity = if (compiled.mode == RagMode.CHARACTER_RAG) {
            RoleplayCharacterIdentity.fromCards(binding.characterId, orchestrator.availableCharacters())
        } else {
            null
        }
        val roleplayObservationContext = if (compiled.mode == RagMode.CHARACTER_RAG) {
            runCatching {
                val characterDebug = compiled.characterDebug as? CharacterPromptDebug
                RoleplayOutputObserver.createContext(
                    observationId = UUID.randomUUID().toString(),
                    characterId = binding.characterId,
                    characterName = roleplayIdentity?.name.orEmpty(),
                    characterAliases = roleplayIdentity?.aliases.orEmpty(),
                    storyCutoff = binding.storyCutoff,
                    modelId = binding.modelId,
                    ragMode = compiled.mode.name,
                    systemPrompt = compiled.rendered.splitPrompt.systemPrompt,
                    userPrompt = compiled.rendered.splitPrompt.userPrompt,
                    renderedPrompt = compiled.renderedPrompt,
                    estimatedSystemTokens = characterDebug?.estimatedPromptTokens,
                    estimatedUserTokens = characterDebug?.estimatedUserTokens,
                    contextChars = compiled.contextText.length,
                    sourceCount = compiled.sources.size,
                    predictLength = ROLEPLAY_PREDICT_LENGTH,
                )
            }.onFailure { error ->
                Log.w(TAG, "Failed to create roleplay observation; continuing generation", error)
            }.getOrNull()
        } else {
            null
        }
        val answerabilityDecision = if (compiled.mode == RagMode.CHARACTER_RAG && compiled.compactDelivery == null) {
            RoleplayAnswerabilityGate.evaluate(compiled.characterDebug as? CharacterPromptDebug, userMsg)
        } else {
            RoleplayAnswerabilityDecision.Allow
        }
        val fixedResponse = when (answerabilityDecision) {
            is RoleplayAnswerabilityDecision.BlockFutureFact -> answerabilityDecision.visibleResponse
            is RoleplayAnswerabilityDecision.BlockUnknownFact -> answerabilityDecision.visibleResponse
            RoleplayAnswerabilityDecision.Allow -> (compiled.compactDelivery as? CompactRoleplayDelivery.Fixed)?.text
                ?: compiled.authoritativeReply
        }
        if (compiled.mode == RagMode.CHARACTER_RAG) {
            Log.i(TAG, "RAG_GATE querySha=${compiled.turnTrace.queryFingerprint} " +
                "outcome=${answerabilityDecision.javaClass.simpleName} character=${binding.characterId}")
        }
        if (fixedResponse != null) {
            Log.i(TAG, "Character answerability gate=${answerabilityDecision.javaClass.simpleName} character=${binding.characterId}")
        }
        return HarnessPromptInput(
            request = if (compiled.rendered.messages.isEmpty()) null else HarnessChatRequest(
                systemPrompt = compiled.rendered.splitPrompt.systemPrompt.ifEmpty { null },
                userPrompt = compiled.rendered.splitPrompt.userPrompt,
                observationId = roleplayObservationContext?.observationId,
                traceId = traceId,
                compactRoleplay = compiled.compactDelivery == CompactRoleplayDelivery.Generate,
            ),
            compiled = compiled,
            traceId = traceId,
            roleplayObservationContext = roleplayObservationContext,
            roleplayIdentity = roleplayIdentity,
            fixedResponse = fixedResponse,
            debugTrace = if (isDebuggableBuild()) compiled.turnTrace.toDiagnosticText() else null,
        )
    }

    private fun isDebuggableBuild(): Boolean =
        applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

    private fun HarnessChatRequest.withRoleplayRepairInstruction(ruleIds: List<String>): HarnessChatRequest {
        if (compactRoleplay) {
            return copy(
                userPrompt = "$userPrompt\n本轮修复要求｜${RoleplayGenerationCoordinator.repairInstruction(ruleIds).replace('\n', ' ')}",
                observationId = observationId?.let { "$it-retry" },
                traceId = traceId?.let { "$it-retry" },
            )
        }
        val repairedSystemPrompt = listOfNotNull(systemPrompt?.trim()?.takeIf(String::isNotEmpty))
            .plus(RoleplayGenerationCoordinator.repairInstruction(ruleIds))
            .joinToString("\n\n")
        return copy(
            systemPrompt = repairedSystemPrompt,
            observationId = observationId?.let { "$it-retry" },
            traceId = traceId?.let { "$it-retry" },
        )
    }

    private fun RoleplayGenerationAction.toGuardDecision(): RoleplayOutputDecision = when (this) {
        is RoleplayGenerationAction.Deliver -> RoleplayOutputDecision.Accept(visibleText)
        is RoleplayGenerationAction.Retry -> RoleplayOutputDecision.RetryWithRepair(ruleIds)
        is RoleplayGenerationAction.Fallback -> RoleplayOutputDecision.SafeFallback(ruleIds)
    }

    private fun packagedSessionStore(): ChatSessionStore = ChatSessionStore(
        HarnessDataPaths.from(applicationContext),
        DatabaseIdentity(packagedDefaults.datasetId, packagedDefaults.datasetFingerprint),
        setOf(packagedDefaults.defaultCharacterId), setOf(packagedDefaults.defaultStoryCutoff),
    )

    /** 把已通过输出流程的回复和本轮元数据写入回合开始时绑定的会话存储。 */
    private fun saveCompletedHarnessTurn(
        userMsg: String,
        assistantText: String,
        promptInput: HarnessPromptInput,
        aiMsgId: Long,
        binding: TurnBinding,
    ) {
        runCatching {
            check(binding.identity == boundIdentity) { "database_changed_during_turn" }
            val early = binding.identity == null
            check(!early || binding.mode == RagMode.OFF)
            val store = if (early) packagedSessionStore() else binding.store
            val character = if (early) packagedDefaults.defaultCharacterId else binding.characterId
            val cutoff = if (early) packagedDefaults.defaultStoryCutoff else binding.storyCutoff
            val modelId = binding.modelId
            val session = binding.session?.takeIf {
                it.characterId == character && it.storyCutoff == cutoff &&
                    it.datasetId == (binding.identity?.datasetId ?: packagedDefaults.datasetId) &&
                    it.datasetFingerprint == (binding.identity?.fingerprint ?: packagedDefaults.datasetFingerprint)
            } ?: store.create(
                characterId = character,
                storyCutoff = cutoff,
                selectedModelId = modelId,
            )
            val turn = ChatTurn(
                turnId = "turn-${System.currentTimeMillis()}-$aiMsgId",
                userText = userMsg,
                assistantText = assistantText,
                ragMode = promptInput.compiled?.mode?.name ?: RagMode.OFF.name,
                sources = promptInput.compiled?.sources.orEmpty(),
                characterContextTargets = CharacterFollowUpResolver.persistableTargets(
                    promptInput.compiled?.characterDebug as? CharacterPromptDebug,
                ),
                renderedPrompt = promptInput.debugPrompt,
                characterId = session.characterId,
                modelId = modelId,
            )
            val updatedSession = store.appendTurn(session, turn)
            memoryStore.observeTurn(updatedSession, turn)
            currentSession = updatedSession
        }.onFailure { error ->
            Log.e(TAG, "Failed to persist harness session turn", error)
        }
    }

    private fun showRagModeDialog() {
        val labels = arrayOf(
            getString(R.string.rag_mode_off),
            getString(R.string.rag_mode_rag),
            getString(R.string.rag_mode_character_rag),
        )
        val modes = arrayOf(RagMode.OFF, RagMode.RAG, RagMode.CHARACTER_RAG)
        val checked = modes.indexOf(currentRagMode).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle(R.string.rag_mode_title)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                if (modes[which] != RagMode.OFF && !requestDatabase()) {
                    dialog.dismiss()
                    return@setSingleChoiceItems
                }
                currentRagMode = modes[which]
                updateRagModeButton()
                if (currentRagMode == RagMode.CHARACTER_RAG && isModelReady) warmAttributionModelIfNeeded()
                Toast.makeText(
                    this,
                    getString(R.string.rag_mode_changed, labels[which]),
                    Toast.LENGTH_SHORT,
                ).show()
                dialog.dismiss()
            }
            .setNeutralButton(
                getString(
                    if (characterKnowledgeGraphEnabled) R.string.character_graph_disable
                    else R.string.character_graph_enable,
                ),
            ) { _, _ ->
                characterKnowledgeGraphEnabled = !characterKnowledgeGraphEnabled
                Toast.makeText(
                    this,
                    getString(
                        if (characterKnowledgeGraphEnabled) R.string.character_graph_enabled
                        else R.string.character_graph_disabled,
                    ),
                    Toast.LENGTH_SHORT,
                ).show()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun updateRagModeButton() {
        btnRagMode.alpha = if (currentRagMode == RagMode.OFF) 0.45f else 1.0f
        btnRagMode.contentDescription = "${getString(R.string.rag_mode)}: ${ragModeLabel(currentRagMode)}"
    }

    private fun showCharacterDialog() {
        if (databaseRebinding || !requestDatabase()) return
        val identity = DatabaseRuntime.beginTurn()?.use { it.identity }
        if (identity != boundIdentity) {
            prepareDatabase()
            return
        }
        val orchestrator = ragOrchestrator ?: return
        val characters = runCatching { orchestrator.availableCharacters() }
            .onFailure { Log.e(TAG, "Failed to list characters", it) }
            .getOrDefault(emptyList())
        if (characters.isEmpty()) {
            Toast.makeText(this, R.string.character_list_failed, Toast.LENGTH_SHORT).show()
            return
        }
        val labels = characters.map { it.displayLabel() }.toTypedArray()
        val checked = characters.indexOfFirst { it.npcId == currentCharacterId }.coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle(R.string.character_select_title)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                switchCharacter(characters[which])
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun switchCharacter(character: CharacterCard) {
        if (character.npcId == currentCharacterId || databaseRebinding) return
        databaseRebinding = true
        enableInput(false)
        if (generationJob?.isActive == true) harness.cancelGeneration()
        lifecycleScope.launch {
            try {
                generationJob?.cancelAndJoin()
                withContext(Dispatchers.IO) {
                    if (harness.state.value is LlamaState.ModelReady) harness.clearContext()
                    if (boundIdentity != null) sessionStore.clearRecentSession()
                }
                currentCharacterId = character.npcId
                currentStoryCutoff = character.knowledgeScope.storyCutoff
                currentSession = null
                clearChatUI()
                updateCharacterButton(character)
                Toast.makeText(this@MainActivity, getString(R.string.character_changed, character.identity.name), Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.e(TAG, "Error switching character", e)
                Toast.makeText(this@MainActivity, getString(R.string.character_switch_failed, e.message), Toast.LENGTH_SHORT).show()
            } finally {
                databaseRebinding = false
                enableInput(isModelReady)
            }
        }
    }

    private fun updateCharacterButton(character: CharacterCard? = null) {
        val label = character?.identity?.name
            ?: runCatching {
                ragOrchestrator?.availableCharacters()
                    ?.firstOrNull { it.npcId == currentCharacterId }
                    ?.identity
                    ?.name
            }.getOrNull()
            ?: currentCharacterId
        btnCharacter.contentDescription = "${getString(R.string.character_select_title)}: $label"
    }

    private fun CharacterCard.displayLabel(): String {
        return "${identity.name} (${npcId})"
    }

    private fun showSourcesDialog(sources: List<RagSource>) {
        val text = if (sources.isEmpty()) {
            getString(R.string.rag_no_sources)
        } else {
            sources.mapIndexed { index, source ->
                "${index + 1}. ${source.source}\nspan=${source.start}:${source.end}  score=${"%.4f".format(source.score)}"
            }.joinToString("\n\n")
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.rag_sources_title)
            .setMessage(text)
            .setPositiveButton(R.string.confirm, null)
            .show()
    }

    private fun showPromptDialog(prompt: String, trace: String?) {
        val content = if (trace.isNullOrBlank()) prompt else "$prompt\n\n---\n$trace"
        AlertDialog.Builder(this)
            .setTitle(R.string.rag_prompt_title)
            .setMessage(content)
            .setPositiveButton(R.string.confirm, null)
            .show()
    }

    private fun ragModeLabel(mode: RagMode): String {
        return when (mode) {
            RagMode.OFF -> getString(R.string.rag_mode_off)
            RagMode.RAG -> getString(R.string.rag_mode_rag)
            RagMode.CHARACTER_RAG -> getString(R.string.rag_mode_character_rag)
        }
    }

    private data class HarnessPromptInput(
        val request: HarnessChatRequest?,
        val compiled: CompiledAndroidPrompt?,
        val roleplayObservationContext: RoleplayObservationContext? = null,
        val roleplayIdentity: RoleplayCharacterIdentity? = null,
        /** Non-null only for a matched graph fact unavailable at this cutoff. */
        val fixedResponse: String? = null,
        val debugTrace: String? = null,
        val traceId: String? = request?.traceId,
    ) {
        val predictLength: Int
            get() = when (compiled?.mode) {
                RagMode.CHARACTER_RAG -> ROLEPLAY_PREDICT_LENGTH
                RagMode.RAG -> RAG_PREDICT_LENGTH
                else -> CHAT_PREDICT_LENGTH
            }

        val debugPrompt: String?
            get() = compiled?.renderedPrompt?.takeIf(String::isNotEmpty)

        val isCharacterRoleplay: Boolean
            get() = compiled?.mode == RagMode.CHARACTER_RAG
    }

    /** 记录一轮聊天所使用的模型、数据包、角色、截止点和会话实例，供异步流程共享。 */
    private data class TurnBinding(
        val identity: DatabaseIdentity?,
        val mode: RagMode,
        val characterId: String,
        val storyCutoff: String?,
        val session: ChatSession?,
        val store: ChatSessionStore,
        val orchestrator: AndroidRagOrchestrator?,
        val modelId: String,
        val modelFamily: HarnessModelFamily,
        val compactRoleplay: Boolean,
        val agentAModel: AttributionModelFiles?,
        val agentBPromptFormat: AgentBPromptFormat,
        val knowledgeGraphEnabled: Boolean,
    )

    private data class GenerationOutcome(
        val visibleText: String,
        /** Null means this rendered text must not affect sessions, summaries, or memory. */
        val persistedAssistantText: String? = null,
    )

    private sealed interface RawGenerationResult {
        data class Completed(val rawOutput: String) : RawGenerationResult
        data class Failed(val error: Throwable, val partialOutput: String) : RawGenerationResult
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.action == MotionEvent.ACTION_DOWN) {
            val v = currentFocus
            if (v is TextInputEditText) {
                val barRect = android.graphics.Rect()
                cardInputBar.getGlobalVisibleRect(barRect)
                if (!barRect.contains(ev.rawX.toInt(), ev.rawY.toInt())) {
                    v.clearFocus()
                    val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                    imm.hideSoftInputFromWindow(v.windowToken, 0)
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onResume() {
        super.onResume()
        openingModelSettings = false
        val currentTag = LocaleManager.currentLanguage(this).tag
        if (createdWithLocale != null && createdWithLocale != currentTag) {
            isLocaleRestart = true
            LocaleManager.recreateSeamlessly(this)
            return
        }
        val selectedId = harness.getSelectedModel().id

        if (loadedModelId != null && loadedModelId != selectedId) {
            loadedModelId = null
            hasAutoLoaded = false
            reloadAfterModelSwitch()
        } else if (harness.consumeModelSwitched()) {
            loadedModelId = selectedId
            clearChatUI()
            restoreRecentSessionMessages()
            chatAdapter.submitList(messages.toList())
        }
    }

    private fun reloadAfterModelSwitch() {
        enableInput(false)
        harness.cancelGeneration()
        lifecycleScope.launch(Dispatchers.IO) {
            generationJob?.cancelAndJoin()
            try {
                if (harness.state.value is LlamaState.ModelReady) {
                    harness.unloadModel()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Error unloading during model switch", e)
            }
            withContext(Dispatchers.Main) {
                clearChatUI()
                restoreRecentSessionMessages()
                chatAdapter.submitList(messages.toList())
                loadDefaultModel()
            }
        }
    }

    override fun onStop() {
        if (!openingModelSettings) {
            if (generationJob?.isActive == true) harness.cancelGeneration()
            generationJob?.cancel()
        }
        super.onStop()
    }

    override fun onDestroy() {
        ragOrchestrator?.let { previous -> Thread({ previous.close() }, "rag-encoder-close").start() }
        ragOrchestrator = null
        if (isFinishing && !isLocaleRestart && !BuildConfig.MINICPM_EMBEDDED) {
            harness.destroy()
        }
        super.onDestroy()
    }

    companion object {
        private val TAG = MainActivity::class.java.simpleName
        private const val ROLEPLAY_PREDICT_LENGTH = 256
        private const val RAG_PREDICT_LENGTH = 384
        private const val CHAT_PREDICT_LENGTH = 512
    }
}

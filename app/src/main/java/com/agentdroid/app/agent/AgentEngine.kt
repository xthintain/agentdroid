package com.agentdroid.app.agent

import com.agentdroid.app.context.ContextManager
import com.agentdroid.app.diag.DiagnosticLogger
import com.agentdroid.app.llm.LlmClient
import com.agentdroid.app.model.AgentMessage
import com.agentdroid.app.model.AgentUiState
import com.agentdroid.app.model.LlmConfig
import com.agentdroid.app.model.Role
import com.agentdroid.app.model.SelfCheckReport
import com.agentdroid.app.plugin.BuiltInPlugins
import com.agentdroid.app.plugin.PluginRegistry
import com.agentdroid.app.shell.ShellExecutor
import com.agentdroid.app.shell.TermuxShellTools
import com.agentdroid.app.ssh.SshConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong
import java.util.UUID

/**
 * Plugin-Driven ReAct Agent Engine (v3.0 Microkernel).
 * Delegates tool discovery, tool dispatch, system prompt hooks, and self-check aggregation
 * dynamically through PluginRegistry.
 */
class AgentEngine(
    private val llmClient: LlmClient,
    private val shellTools: TermuxShellTools,
    private val shellExecutor: ShellExecutor,
    val pluginRegistry: PluginRegistry = PluginRegistry(),
    private val contextManager: ContextManager = ContextManager(),
    private val configProvider: () -> LlmConfig,
    private val maxIterations: Int = 0, // <= 0 means unlimited
    private val sessionId: String = "default",
    private val initialMessages: List<AgentMessage> = emptyList(),
    private val initialCompactionCount: Int = 0,
    private val onMessageAppended: ((AgentMessage) -> Unit)? = null,
    private val onMessagesReplaced: ((List<AgentMessage>, Int) -> Unit)? = null,
    private val sessionSshConfigProvider: (() -> SshConfig)? = null
) {
    private val runGeneration = AtomicLong(0L)
    private val _state = MutableStateFlow(AgentUiState())
    val state: StateFlow<AgentUiState> = _state.asStateFlow()

    init {
        if (pluginRegistry.states.value.isEmpty()) {
            BuiltInPlugins.registerDefaults(pluginRegistry, shellExecutor, shellTools, llmClient)
        }
        val cfg = configProvider()
        if (initialMessages.isNotEmpty()) {
            contextManager.restore(composeSystemPrompt(cfg), initialMessages, initialCompactionCount)
            emitState(isRunning = false, activeToolName = null, lastError = null)
        } else {
            contextManager.reset(composeSystemPrompt(cfg))
            emitState(isRunning = false, activeToolName = null, lastError = null)
        }
    }

    private fun composeSystemPrompt(cfg: LlmConfig): String {
        val base = "You are AgentDroid, an autonomous engineering agent on Android."
        val prompt = pluginRegistry.buildSystemPrompt(base, cfg)
        val followUpHint = "\n\n## Quick Follow-Up Suggestions\n" +
            "When delivering your final response to the user (with no tool calls), append a single hidden line at the very end: " +
            "<!--SUGGESTIONS:[\"选项1\",\"选项2\",\"选项3\"]--> with 3 concise, actionable next-step choices (each <= 14 chars, in the user's language)."
        val sc = sessionSshConfigProvider?.invoke()
        return if (sc != null && sc.isConfigured) {
            prompt + "\n\n## Remote SSH Plugin Enabled (Session-Isolated)\n" +
                "Remote host `${sc.username}@${sc.host}:${sc.port}` (OS=${sc.osHint.name}) is bound exclusively to this session via `ssh_exec`, `ssh_read_file`, `ssh_write_file`, `ssh_patch_file`, and `ssh_list_dir`. " +
                "Do NOT leave temporary files, daemons, or scripts on the remote machine; use SFTP tools for file operations and `ssh_exec` for stateless commands." + followUpHint
        } else {
            prompt + followUpHint
        }
    }

    private fun resolveSessionActiveTools(): List<com.agentdroid.app.model.ToolDefinition> {
        val sc = sessionSshConfigProvider?.invoke()
        val allTools = pluginRegistry.activeTools()
        return if (sc != null && !sc.isConfigured) {
            allTools.filterNot { it.name.startsWith("ssh_") }
        } else {
            allTools
        }
    }

    fun refreshContextStats() {
        val cfg = configProvider()
        contextManager.ensureSystemPrompt(composeSystemPrompt(cfg))
        val cur = _state.value
        emitState(
            isRunning = cur.isRunning,
            activeToolName = cur.activeToolName,
            lastError = cur.lastError,
            streamingContent = cur.streamingContent,
            activeToolDescription = cur.activeToolDescription,
            activeToolEstimatedDurationSec = cur.activeToolEstimatedDurationSec,
            activeToolStartedAtMs = cur.activeToolStartedAtMs
        )
    }

    fun resetSession() {
        val cfg = configProvider()
        contextManager.reset(composeSystemPrompt(cfg))
        onMessagesReplaced?.invoke(contextManager.snapshot(), 0)
        DiagnosticLogger.info("AGENT", "Session reset", mapOf("session" to sessionId, "model" to cfg.model, "tools" to pluginRegistry.activeTools().size.toString()))
        emitState(isRunning = false, activeToolName = null, lastError = null)
    }

    suspend fun manualCompact() {
        val cfg = configProvider()
        emitState(isRunning = true, activeToolName = "context_compactor", lastError = null)
        try {
            val did = contextManager.compactIfNeeded(llmClient, cfg, force = true)
            if (did) {
                onMessagesReplaced?.invoke(contextManager.snapshot(), contextManager.stats(cfg).compactionCount)
            }
            DiagnosticLogger.info("CTX", "Manual compaction finished", mapOf("session" to sessionId, "compacted" to did.toString()))
            emitState(isRunning = false, activeToolName = null, lastError = null)
        } catch (e: Exception) {
            DiagnosticLogger.error("CTX", "Manual compaction failed: ${e.message}")
            emitState(isRunning = false, activeToolName = null, lastError = "Compaction error: ${e.message}")
        }
    }

    suspend fun runFullSelfCheck(): SelfCheckReport {
        val cfg = configProvider()
        DiagnosticLogger.info("SELFCHECK", "Starting plugin-aggregated self-check")
        val report = pluginRegistry.runAggregatedSelfCheck(cfg) { idx, pluginId ->
            emitState(isRunning = true, activeToolName = "self-check [$idx]: $pluginId", lastError = null)
        }
        for (s in report.stages) {
            DiagnosticLogger.log(
                level = when (s.status.name) {
                    "FAIL" -> "ERROR"
                    "WARN" -> "WARN"
                    else -> "INFO"
                },
                tag = "SELFCHECK_${s.index}",
                message = "${s.id}: ${s.detail}",
                meta = mapOf("status" to s.status.name, "ms" to s.durationMs.toString())
            )
        }
        val msg = AgentMessage(
            role = Role.TOOL,
            content = report.toFormattedText(),
            toolCallId = "selfcheck_${UUID.randomUUID().toString().take(8)}",
            toolName = "self_check_workflow (${report.passedCount}/${report.stages.size} PASS)",
            toolDescription = "系统环境 7 阶段自检",
            metaExitCode = if (report.allHealthy) 0 else 1,
            metaDurationMs = report.totalDurationMs
        )
        contextManager.append(msg)
        onMessageAppended?.invoke(msg)
        emitState(
            isRunning = false,
            activeToolName = null,
            lastError = if (report.allHealthy) null else "Self-check reported ${report.failCount} failure(s)"
        )
        return report
    }

    /**
     * Immediately flips frontend UI state to idle/stopped (<1ms) and fences off any in-flight
     * coroutine so backend teardown can finish asynchronously without re-locking the UI.
     */
    fun forceCancelImmediate(reason: String = "已停止当前对话") {
        runGeneration.incrementAndGet()
        val cur = _state.value
        _state.value = cur.copy(
            isRunning = false,
            activeToolName = null,
            activeToolDescription = null,
            activeToolStartedAtMs = null,
            activeToolEstimatedDurationSec = null,
            streamingContent = "",
            lastError = reason
        )
    }

    suspend fun sendUserMessage(userText: String) {
        val myGen = runGeneration.incrementAndGet()
        if (userText.isBlank()) return
        val cfg = configProvider()
        contextManager.ensureSystemPrompt(composeSystemPrompt(cfg))
        val userMsg = AgentMessage(role = Role.USER, content = userText.trim())
        contextManager.append(userMsg)
        onMessageAppended?.invoke(userMsg)
        DiagnosticLogger.info("AGENT", "User message received", mapOf("len" to userText.length.toString()))
        emitState(isRunning = true, activeToolName = null, lastError = null, expectedGen = myGen)

        try {
            if (pluginRegistry.isEnabled("context.compaction") && contextManager.compactIfNeeded(llmClient, cfg)) {
                if (runGeneration.get() != myGen) return
                onMessagesReplaced?.invoke(contextManager.snapshot(), contextManager.stats(cfg).compactionCount)
                DiagnosticLogger.info("CTX", "Auto-compaction triggered", mapOf("session" to sessionId))
            }
            if (runGeneration.get() != myGen) return
            emitState(isRunning = true, activeToolName = null, lastError = null, expectedGen = myGen)

            var step = 0
            while (maxIterations <= 0 || step < maxIterations) {
                if (runGeneration.get() != myGen) return
                step++
                val t0 = System.currentTimeMillis()
                val activeTools = pluginRegistry.activeTools().let { list ->
                    val sc = sessionSshConfigProvider?.invoke()
                    if (sc != null && !sc.isConfigured) list.filterNot { it.name.startsWith("ssh_") } else list
                }
                val response = llmClient.chatStream(
                    messages = contextManager.snapshot(),
                    tools = activeTools,
                    config = cfg
                ) { partial ->
                    emitState(
                        isRunning = true,
                        activeToolName = null,
                        streamingContent = partial,
                        lastError = null,
                        expectedGen = myGen
                    )
                }
                DiagnosticLogger.info(
                    "LLM",
                    "Turn $step response",
                    mapOf(
                        "ms" to (System.currentTimeMillis() - t0).toString(),
                        "toolCalls" to response.toolCalls.size.toString(),
                        "tokens" to response.usage.totalTokens.toString()
                    )
                )

                val assistantMsg = AgentMessage(
                    role = Role.ASSISTANT,
                    content = response.content,
                    toolCalls = response.toolCalls
                )
                if (runGeneration.get() != myGen) return
                contextManager.append(assistantMsg)
                onMessageAppended?.invoke(assistantMsg)
                emitState(isRunning = response.toolCalls.isNotEmpty(), activeToolName = null, lastError = null, expectedGen = myGen)

                if (response.toolCalls.isEmpty()) break

                for (tc in response.toolCalls) {
                    if (runGeneration.get() != myGen) return
                    val toolDesc = tc.extractDescription()
                    val estDurationSec = tc.extractEstimatedDurationSec()
                    emitState(
                        isRunning = true,
                        activeToolName = tc.name,
                        activeToolDescription = toolDesc,
                        activeToolStartedAtMs = System.currentTimeMillis(),
                        activeToolEstimatedDurationSec = estDurationSec,
                        lastError = null,
                        expectedGen = myGen
                    )
                    val execRes = pluginRegistry.dispatchTool(tc)
                    DiagnosticLogger.log(
                        level = if (execRes.ok) "INFO" else "WARN",
                        tag = "TOOL",
                        message = "${tc.name} finished",
                        meta = mapOf("exit" to execRes.exitCode.toString(), "ms" to execRes.durationMs.toString())
                    )
                    val toolMsg = AgentMessage(
                        role = Role.TOOL,
                        content = execRes.toToolPayload(),
                        toolCallId = tc.id,
                        toolName = tc.name,
                        toolDescription = toolDesc,
                        metaExitCode = execRes.exitCode,
                        metaDurationMs = execRes.durationMs
                    )
                    if (runGeneration.get() != myGen) return
                    contextManager.append(toolMsg)
                    onMessageAppended?.invoke(toolMsg)
                    emitState(isRunning = true, activeToolName = null, activeToolDescription = null, lastError = null, expectedGen = myGen)
                }

                if (pluginRegistry.isEnabled("context.compaction") && contextManager.compactIfNeeded(llmClient, cfg)) {
                    if (runGeneration.get() != myGen) return
                    onMessagesReplaced?.invoke(contextManager.snapshot(), contextManager.stats(cfg).compactionCount)
                }
                emitState(isRunning = true, activeToolName = null, lastError = null, expectedGen = myGen)
            }
            emitState(isRunning = false, activeToolName = null, lastError = null, expectedGen = myGen)
        } catch (ce: CancellationException) {
            DiagnosticLogger.warn("AGENT", "Run cancelled by user")
            emitState(isRunning = false, activeToolName = null, lastError = "已停止当前对话", expectedGen = myGen)
            throw ce
        } catch (e: Exception) {
            DiagnosticLogger.error("AGENT", "Run failed: ${e.javaClass.simpleName}: ${e.message}")
            emitState(isRunning = false, activeToolName = null, lastError = e.message ?: e.toString(), expectedGen = myGen)
        }
    }

    private var hasEarlier: Boolean = false

    fun setHasEarlierMessages(hasEarlierMessages: Boolean) {
        this.hasEarlier = hasEarlierMessages
        val cur = _state.value
        _state.value = cur.copy(hasEarlierMessages = hasEarlierMessages)
    }

    fun restoreMoreMessages(allLoaded: List<AgentMessage>, hasMore: Boolean) {
        val cfg = configProvider()
        this.hasEarlier = hasMore
        contextManager.restore(composeSystemPrompt(cfg), allLoaded, contextManager.stats(cfg).compactionCount)
        emitState(isRunning = _state.value.isRunning, activeToolName = _state.value.activeToolName, lastError = _state.value.lastError)
    }

    private fun emitState(
        isRunning: Boolean,
        activeToolName: String?,
        lastError: String?,
        streamingContent: String = "",
        activeToolDescription: String? = null,
        activeToolStartedAtMs: Long? = null,
        activeToolEstimatedDurationSec: Int? = null,
        expectedGen: Long? = null
    ) {
        if (expectedGen != null && runGeneration.get() != expectedGen) return
        val cfg = configProvider()
        val resolvedStartMs = if (activeToolName != null) {
            activeToolStartedAtMs ?: _state.value.activeToolStartedAtMs ?: System.currentTimeMillis()
        } else {
            null
        }
        val activeTools = resolveSessionActiveTools()
        val (skillsSnippet, activeSkillsCount) = pluginRegistry.skillsContextInfo(cfg)
        _state.value = AgentUiState(
            messages = contextManager.snapshot().filter { it.role != Role.SYSTEM },
            contextStats = contextManager.stats(
                config = cfg,
                activeTools = activeTools,
                skillsPromptSnippet = skillsSnippet,
                activeSkillsCount = activeSkillsCount
            ),
            isRunning = isRunning,
            activeToolName = activeToolName,
            activeToolDescription = activeToolDescription,
            activeToolStartedAtMs = resolvedStartMs,
            activeToolEstimatedDurationSec = if (activeToolName != null) activeToolEstimatedDurationSec else null,
            streamingContent = streamingContent,
            hasEarlierMessages = hasEarlier,
            lastError = lastError
        )
    }
}

package com.agentdroid.app.session

import com.agentdroid.app.agent.AgentEngine
import com.agentdroid.app.context.ContextManager
import com.agentdroid.app.diag.DiagnosticLogger
import com.agentdroid.app.llm.LlmClient
import com.agentdroid.app.model.AgentUiState
import com.agentdroid.app.model.LlmConfig
import com.agentdroid.app.model.Role
import com.agentdroid.app.plugin.PluginRegistry
import com.agentdroid.app.shell.ShellExecutor
import com.agentdroid.app.shell.SessionWorkspaceOverride
import com.agentdroid.app.shell.TermuxShellTools
import kotlinx.coroutines.withContext
import com.agentdroid.app.ssh.PersistentSshManager
import com.agentdroid.app.ssh.SessionSshOverride
import com.agentdroid.app.ssh.SshConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Multi-Session Isolation & Concurrency Manager:
 * - Each session owns an isolated ContextManager, AgentEngine, localCwd, targetMode, and coroutine Job
 * - Background sessions keep running and persisting to SQLite WAL when the user switches sessions
 * - Supports both SHARED_WORKSPACE and ISOLATED_SANDBOX directory modes
 */
class SessionManager(
    private val store: SessionStore,
    private val scope: CoroutineScope,
    private val llmClient: LlmClient,
    private val shellTools: TermuxShellTools,
    private val shellExecutor: ShellExecutor,
    private val pluginRegistry: PluginRegistry,
    private val configProvider: () -> LlmConfig,
    private val sshConfigProvider: () -> SshConfig,
    private val knownHostsFile: File? = null,
    private val onRunningCountChanged: (Int, String) -> Unit = { _, _ -> }
) {
    private val engines = ConcurrentHashMap<String, AgentEngine>()
    private val jobs = ConcurrentHashMap<String, Job>()
    private val collectors = ConcurrentHashMap<String, Job>()
    private val sshManagers = ConcurrentHashMap<String, PersistentSshManager>()

    private val _sessions = MutableStateFlow<List<SessionMeta>>(emptyList())
    val sessions: StateFlow<List<SessionMeta>> = _sessions.asStateFlow()

    private val _activeSessionId = MutableStateFlow("")
    val activeSessionId: StateFlow<String> = _activeSessionId.asStateFlow()

    private val _runningSessionIds = MutableStateFlow<Set<String>>(emptySet())
    val runningSessionIds: StateFlow<Set<String>> = _runningSessionIds.asStateFlow()

    private val _activeUiState = MutableStateFlow(AgentUiState())
    val activeUiState: StateFlow<AgentUiState> = _activeUiState.asStateFlow()

    private val _activeTerminalRecords = MutableStateFlow<List<TerminalRecord>>(emptyList())
    val activeTerminalRecords: StateFlow<List<TerminalRecord>> = _activeTerminalRecords.asStateFlow()

    private val _activeSshConfig = MutableStateFlow(SshConfig())
    val activeSshConfig: StateFlow<SshConfig> = _activeSshConfig.asStateFlow()

    private val _resumeSyncTick = MutableStateFlow(0L)
    val resumeSyncTick: StateFlow<Long> = _resumeSyncTick.asStateFlow()

    private val loadedLimits = ConcurrentHashMap<String, Int>()

    init {
        val existing = store.listSessions()
        if (existing.isEmpty()) {
            val initial = createSession(
                title = "主会话",
                isolationMode = SessionIsolationMode.ISOLATED_SANDBOX,
                targetMode = TargetMode.LOCAL,
                switchTo = true
            )
            _activeSessionId.value = initial.id
        } else {
            _sessions.value = existing
            selectSession(existing.first().id)
        }
    }

    fun activeSessionMeta(): SessionMeta? =
        _sessions.value.firstOrNull { it.id == _activeSessionId.value } ?: store.getSession(_activeSessionId.value)

    /**
     * Called when the app returns to foreground from background suspension.
     * Immediately pushes the latest live engine state (streaming / tool progress) or
     * reloads latest persisted messages from SQLite, then emits a resumeSyncTick so the
     * chat viewport jumps to the newest progress.
     */
    fun syncOnForegroundResume() {
        val sid = _activeSessionId.value
        if (sid.isBlank()) return
        refreshSessions()
        val liveEngine = engines[sid]
        if (liveEngine != null && jobs[sid]?.isActive == true) {
            _activeUiState.value = liveEngine.state.value
        } else {
            val meta = store.getSession(sid)
            if (meta != null) {
                val limit = loadedLimits[sid] ?: 60
                val recent = store.loadRecentMessages(sid, limit = limit)
                val totalStored = store.countMessages(sid)
                val engine = engines[sid]
                if (engine != null && recent.size > engine.state.value.messages.size) {
                    engines.remove(sid)
                    collectors.remove(sid)?.cancel()
                    selectSession(sid)
                } else if (engine != null) {
                    engine.setHasEarlierMessages(totalStored > recent.size)
                    _activeUiState.value = engine.state.value
                }
            }
        }
        _activeTerminalRecords.value = store.loadTerminalRecords(sid)
        _resumeSyncTick.value = System.currentTimeMillis()
    }

    fun createSession(
        title: String = "新会话",
        isolationMode: SessionIsolationMode = SessionIsolationMode.ISOLATED_SANDBOX,
        targetMode: TargetMode = TargetMode.LOCAL,
        switchTo: Boolean = true
    ): SessionMeta {
        val cfg = configProvider()
        val id = "s_${UUID.randomUUID().toString().take(8)}"
        val cwd = if (isolationMode == SessionIsolationMode.ISOLATED_SANDBOX) {
            val sandboxDir = File(cfg.termuxWorkspace, "sessions/$id").apply { mkdirs() }
            sandboxDir.absolutePath
        } else {
            File(cfg.termuxWorkspace).apply { mkdirs() }
            cfg.termuxWorkspace
        }
        val now = System.currentTimeMillis()
        val initialSsh = SshConfig()
        val meta = SessionMeta(
            id = id,
            title = title.ifBlank { "新会话" },
            targetMode = targetMode,
            sshHostTag = "",
            sshConfig = initialSsh,
            isolationMode = isolationMode,
            localCwd = cwd,
            model = cfg.model,
            createdAtMs = now,
            updatedAtMs = now
        )
        store.upsertSession(meta)
        refreshSessions()
        if (switchTo) {
            selectSession(meta.id)
        }
        DiagnosticLogger.info("SESSION", "Created session", mapOf("id" to id, "isolation" to isolationMode.name))
        return meta
    }

    fun selectSession(sessionId: String) {
        val meta = store.getSession(sessionId) ?: return
        _activeSessionId.value = meta.id
        val engine = getOrCreateEngine(meta)
        _activeUiState.value = engine.state.value
        _activeTerminalRecords.value = store.loadTerminalRecords(meta.id)
        _activeSshConfig.value = meta.sshConfig
        DiagnosticLogger.info("SESSION", "Switched active session", mapOf("id" to meta.id, "msgs" to engine.state.value.messages.size.toString()))
    }

    fun renameSession(sessionId: String, newTitle: String) {
        val trimmed = newTitle.trim()
        if (trimmed.isEmpty()) return
        val meta = store.getSession(sessionId) ?: return
        store.upsertSession(meta.copy(title = trimmed, updatedAtMs = System.currentTimeMillis()))
        refreshSessions()
    }

    fun updateSessionCwd(sessionId: String, newCwd: String) {
        val meta = store.getSession(sessionId) ?: return
        store.upsertSession(meta.copy(localCwd = newCwd, updatedAtMs = System.currentTimeMillis()))
        refreshSessions()
    }

    fun getSessionSshConfig(sessionId: String): SshConfig =
        store.getSession(sessionId)?.sshConfig ?: SshConfig()

    fun getSshManager(sessionId: String): PersistentSshManager =
        sshManagers.getOrPut(sessionId) {
            PersistentSshManager(
                configProvider = { getSessionSshConfig(sessionId) },
                knownHostsFile = knownHostsFile
            )
        }

    fun activeSshManager(): PersistentSshManager = getSshManager(_activeSessionId.value)

    fun updateSessionSshConfig(sessionId: String, sshConfig: SshConfig) {
        val meta = store.getSession(sessionId) ?: return
        sshManagers[sessionId]?.disconnect()
        val updated = meta.copy(
            sshConfig = sshConfig,
            sshHostTag = if (sshConfig.isConfigured) sshConfig.host else "",
            targetMode = if (sshConfig.isConfigured) TargetMode.SSH else TargetMode.LOCAL,
            updatedAtMs = System.currentTimeMillis()
        )
        store.upsertSession(updated)
        if (_activeSessionId.value == sessionId) {
            _activeSshConfig.value = sshConfig
        }
        refreshSessions()
        DiagnosticLogger.info("SESSION", "Updated per-session SSH config", mapOf("id" to sessionId, "host" to sshConfig.host))
    }

    fun updateSessionTarget(sessionId: String, targetMode: TargetMode) {
        val meta = store.getSession(sessionId) ?: return
        val ssh = meta.sshConfig
        store.upsertSession(
            meta.copy(
                targetMode = targetMode,
                sshHostTag = if (ssh.isConfigured) ssh.host else "",
                updatedAtMs = System.currentTimeMillis()
            )
        )
        refreshSessions()
    }

    fun deleteSession(sessionId: String) {
        jobs.remove(sessionId)?.cancel()
        collectors.remove(sessionId)?.cancel()
        engines.remove(sessionId)
        sshManagers.remove(sessionId)?.disconnect()
        _runningSessionIds.value = _runningSessionIds.value - sessionId
        store.deleteSession(sessionId)
        val remaining = store.listSessions()
        if (remaining.isEmpty()) {
            createSession(title = "主会话", switchTo = true)
        } else {
            _sessions.value = remaining
            if (_activeSessionId.value == sessionId) {
                selectSession(remaining.first().id)
            }
        }
        DiagnosticLogger.info("SESSION", "Deleted session", mapOf("id" to sessionId))
    }

    fun sendToActive(userText: String) {
        val sid = _activeSessionId.value
        val meta = store.getSession(sid) ?: return
        if (meta.title == "新会话" || meta.title == "主会话") {
            val autoTitle = userText.trim().replace('\n', ' ').take(28).ifBlank { meta.title }
            store.upsertSession(meta.copy(title = autoTitle, updatedAtMs = System.currentTimeMillis()))
            refreshSessions()
        }
        val engine = getOrCreateEngine(meta)
        jobs[sid]?.cancel()
        jobs[sid] = scope.launch {
            val nextRunning = _runningSessionIds.value + sid
            _runningSessionIds.value = nextRunning
            onRunningCountChanged(nextRunning.size, meta.title)
            try {
                val latest = store.getSession(sid)
                val sessionCwd = latest?.localCwd?.ifBlank { configProvider().termuxWorkspace } ?: configProvider().termuxWorkspace
                val sessionSshCfg = latest?.sshConfig ?: SshConfig()
                val sessionSshMgr = getSshManager(sid)
                withContext(SessionWorkspaceOverride(sessionCwd) + SessionSshOverride(sessionSshMgr, sessionSshCfg)) {
                    engine.sendUserMessage(userText)
                }
            } finally {
                val afterRunning = _runningSessionIds.value - sid
                _runningSessionIds.value = afterRunning
                onRunningCountChanged(afterRunning.size, "")
                refreshSessions()
            }
        }
    }

    fun stopActive() {
        val sid = _activeSessionId.value
        val jobToCancel = jobs.remove(sid)
        // 1. Instant frontend state flip (<1ms): unlock composer & clear sticky banner immediately
        engines[sid]?.forceCancelImmediate("已停止当前对话")
        engines[sid]?.state?.value?.let { _activeUiState.value = it }
        val afterRunning = _runningSessionIds.value - sid
        _runningSessionIds.value = afterRunning
        onRunningCountChanged(afterRunning.size, "")

        // 2. Asynchronous teardown: cancel this session's coroutine. EmbeddedTermuxExecutor
        //    installs a cancellation hook per execute() that destroys only the worker owned
        //    by that coroutine, so other sessions' in-flight commands are left untouched.
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { jobToCancel?.cancel() }
            refreshSessions()
        }
    }

    fun runSelfCheckOnActive() {
        val sid = _activeSessionId.value
        val meta = store.getSession(sid) ?: return
        val engine = getOrCreateEngine(meta)
        jobs[sid]?.cancel()
        jobs[sid] = scope.launch {
            _runningSessionIds.value = _runningSessionIds.value + sid
            try {
                val latest = store.getSession(sid)
                val sessionCwd = latest?.localCwd?.ifBlank { configProvider().termuxWorkspace } ?: configProvider().termuxWorkspace
                val sessionSshCfg = latest?.sshConfig ?: SshConfig()
                val sessionSshMgr = getSshManager(sid)
                withContext(SessionWorkspaceOverride(sessionCwd) + SessionSshOverride(sessionSshMgr, sessionSshCfg)) {
                    engine.runFullSelfCheck()
                }
            } finally {
                _runningSessionIds.value = _runningSessionIds.value - sid
                refreshSessions()
            }
        }
    }

    fun compactActive() {
        val sid = _activeSessionId.value
        val meta = store.getSession(sid) ?: return
        val engine = getOrCreateEngine(meta)
        jobs[sid]?.cancel()
        jobs[sid] = scope.launch {
            _runningSessionIds.value = _runningSessionIds.value + sid
            try {
                engine.manualCompact()
            } finally {
                _runningSessionIds.value = _runningSessionIds.value - sid
                refreshSessions()
            }
        }
    }

    fun resetActive() {
        val sid = _activeSessionId.value
        jobs.remove(sid)?.cancel()
        _runningSessionIds.value = _runningSessionIds.value - sid
        val meta = store.getSession(sid) ?: return
        val engine = getOrCreateEngine(meta)
        engine.resetSession()
        refreshSessions()
    }

    fun refreshActiveContextStats() {
        val sid = _activeSessionId.value
        val engine = engines[sid] ?: return
        engine.refreshContextStats()
        _activeUiState.value = engine.state.value
    }

    fun getEngineForTesting(sessionId: String): AgentEngine? = engines[sessionId]

    private fun getOrCreateEngine(meta: SessionMeta): AgentEngine {
        return engines.getOrPut(meta.id) {
            val cm = ContextManager()
            val initialLimit = loadedLimits.getOrPut(meta.id) { 60 }
            val persisted = store.loadRecentMessages(meta.id, limit = initialLimit)
            val totalStored = store.countMessages(meta.id)
            val engine = AgentEngine(
                llmClient = llmClient,
                shellTools = shellTools,
                shellExecutor = shellExecutor,
                pluginRegistry = pluginRegistry,
                contextManager = cm,
                configProvider = {
                    val base = configProvider()
                    val latestMeta = store.getSession(meta.id)
                    if (latestMeta != null && latestMeta.localCwd.isNotBlank()) {
                        base.copy(termuxWorkspace = latestMeta.localCwd)
                    } else {
                        base
                    }
                },
                sessionId = meta.id,
                initialMessages = persisted,
                initialCompactionCount = meta.compactionCount,
                onMessageAppended = { msg ->
                    if (msg.role != Role.SYSTEM) {
                        store.appendMessage(meta.id, msg)
                        refreshSessions()
                    }
                },
                onMessagesReplaced = { allMsgs, compactions ->
                    val nonSys = allMsgs.filter { it.role != Role.SYSTEM }
                    store.replaceMessages(meta.id, nonSys)
                    store.getSession(meta.id)?.let { cur ->
                        store.upsertSession(
                            cur.copy(
                                compactionCount = compactions,
                                messageCount = nonSys.size,
                                updatedAtMs = System.currentTimeMillis()
                            )
                        )
                    }
                    refreshSessions()
                },
                sessionSshConfigProvider = { getSessionSshConfig(meta.id) }
            )
            engine.setHasEarlierMessages(totalStored > persisted.size)
            collectors[meta.id] = scope.launch {
                engine.state.collect { st ->
                    if (_activeSessionId.value == meta.id) {
                        _activeUiState.value = st
                    }
                }
            }
            engine
        }
    }

    private fun refreshSessions() {
        _sessions.value = store.listSessions()
    }

    fun loadEarlierForActive() {
        val sid = _activeSessionId.value
        val meta = store.getSession(sid) ?: return
        val nextLimit = (loadedLimits[sid] ?: 60) + 80
        loadedLimits[sid] = nextLimit
        val allLoaded = store.loadRecentMessages(sid, limit = nextLimit)
        val total = store.countMessages(sid)
        val engine = getOrCreateEngine(meta)
        engine.restoreMoreMessages(allLoaded, hasMore = total > allLoaded.size)
    }

    fun appendTerminalRecord(sessionId: String, record: TerminalRecord) {
        if (sessionId.isBlank()) return
        store.appendTerminalRecord(sessionId, record)
        if (_activeSessionId.value == sessionId) {
            _activeTerminalRecords.value = store.loadTerminalRecords(sessionId)
        }
    }

    fun appendTerminalForActive(record: TerminalRecord) {
        appendTerminalRecord(_activeSessionId.value, record)
    }

    fun clearTerminalForActive() {
        val sid = _activeSessionId.value
        if (sid.isBlank()) return
        store.clearTerminalRecords(sid)
        _activeTerminalRecords.value = emptyList()
    }
}

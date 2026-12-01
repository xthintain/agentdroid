package com.agentdroid.app

import android.app.Application
import android.content.Context
import android.os.Build
import com.agentdroid.app.config.ConfigStore
import com.agentdroid.app.diag.DiagnosticLogger
import com.agentdroid.app.llm.LlmCompatClient
import com.agentdroid.app.model.LlmConfig
import com.agentdroid.app.plugin.BuiltInPlugins
import com.agentdroid.app.plugin.PluginRegistry
import com.agentdroid.app.plugin.builtin.DynamicPluginManager
import com.agentdroid.app.plugin.builtin.FileCustomPluginStore
import com.agentdroid.app.plugin.builtin.PluginFactoryPlugin
import com.agentdroid.app.androidapi.AndroidDeviceBridge
import com.agentdroid.app.androidapi.AndroidLocalBridgeServer
import com.agentdroid.app.androidapi.ShizukuBridgeManager
import com.agentdroid.app.plugin.builtin.AndroidDevicePlugin
import com.agentdroid.app.plugin.builtin.ShizukuSystemPlugin
import com.agentdroid.app.plugin.builtin.SkillLibraryPlugin
import com.agentdroid.app.plugin.builtin.UiAutomationPlugin
import com.agentdroid.app.skill.FileSkillStore
import com.agentdroid.app.skill.SkillManager
import com.agentdroid.app.plugin.PluginStateStore
import com.agentdroid.app.plugin.SshRemotePlugin
import com.agentdroid.app.service.AgentForegroundService
import com.agentdroid.app.session.SessionManager
import com.agentdroid.app.session.SqliteSessionStore
import com.agentdroid.app.session.TerminalRecord
import com.agentdroid.app.shell.EmbeddedTermuxExecutor
import com.agentdroid.app.shell.TermuxBootstrapManager
import com.agentdroid.app.shell.TermuxShellTools
import com.agentdroid.app.ssh.EmbeddedSshdManager
import com.agentdroid.app.ssh.PersistentSshManager
import com.agentdroid.app.ssh.SshConfig
import com.agentdroid.app.ssh.SshdCredentials
import com.agentdroid.app.ssh.SshdServerConfig
import com.agentdroid.app.ui.AppThemeId
import com.agentdroid.app.ui.ChatLayoutTheme
import com.termux.terminal.JNI
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

private class SharedPrefsPluginStateStore(context: Context) : PluginStateStore {
    private val prefs = context.getSharedPreferences("agentdroid_plugins", Context.MODE_PRIVATE)
    override fun isEnabled(pluginId: String, defaultEnabled: Boolean): Boolean = prefs.getBoolean(pluginId, defaultEnabled)
    override fun setEnabled(pluginId: String, enabled: Boolean) {
        prefs.edit().putBoolean(pluginId, enabled).apply()
    }
}

/**
 * Process-scoped Application host managing:
 * - Embedded Dropbear SSHD daemon (`libdropbear.so`) kept alive in background via AgentForegroundService
 * - Multi-session AgentEngine & Terminal command execution on appScope (survives rotation & backgrounding)
 * - Persistent SQLite WAL store & Keystore-encrypted ConfigStore
 */
class AgentDroidApp : Application() {

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var configStore: ConfigStore
        private set
    lateinit var sessionStore: SqliteSessionStore
        private set
    lateinit var shellExecutor: EmbeddedTermuxExecutor
        private set
    lateinit var bootstrapManager: TermuxBootstrapManager
        private set
    lateinit var sshManager: PersistentSshManager
        private set
    lateinit var sshdManager: EmbeddedSshdManager
        private set
    lateinit var pluginRegistry: PluginRegistry
        private set
    lateinit var skillManager: SkillManager
        private set
    lateinit var dynamicPluginManager: DynamicPluginManager
        private set
    lateinit var shizukuManager: ShizukuBridgeManager
        private set
    lateinit var androidDeviceBridge: AndroidDeviceBridge
        private set
    lateinit var localBridgeServer: AndroidLocalBridgeServer
        private set
    lateinit var sessionManager: SessionManager
        private set

    private val _config = MutableStateFlow(LlmConfig())
    val config: StateFlow<LlmConfig> = _config.asStateFlow()

    private val _sshConfig = MutableStateFlow(SshConfig())
    val sshConfig: StateFlow<SshConfig> = _sshConfig.asStateFlow()

    private val _sshdConfig = MutableStateFlow(SshdServerConfig())
    val sshdConfig: StateFlow<SshdServerConfig> = _sshdConfig.asStateFlow()

    private val _themeId = MutableStateFlow(AppThemeId.OBSIDIAN_NIGHT)
    val themeId: StateFlow<AppThemeId> = _themeId.asStateFlow()

    private val _chatLayoutTheme = MutableStateFlow(ChatLayoutTheme.VERBOSE)
    val chatLayoutTheme: StateFlow<ChatLayoutTheme> = _chatLayoutTheme.asStateFlow()

    private val runningAgents = AtomicInteger(0)
    private val runningTerminals = AtomicInteger(0)
    @Volatile private var lastAgentTitle: String = ""
    @Volatile private var isAppInBackground: Boolean = false
    @Volatile private var liveToolStatus: String = ""
    @Volatile private var completedInBackground: Boolean = false

    private val _backgroundKeepAlive = MutableStateFlow(true)
    val backgroundKeepAlive: StateFlow<Boolean> = _backgroundKeepAlive.asStateFlow()

    var lastCrashLog: String? = null
        private set

    override fun onCreate() {
        super.onCreate()
        configStore = ConfigStore(this)
        _config.value = configStore.load()
        _sshConfig.value = configStore.loadSsh()
        _sshdConfig.value = configStore.loadSshd()
        _themeId.value = AppThemeId.fromId(configStore.loadThemeId())
        _chatLayoutTheme.value = ChatLayoutTheme.fromId(configStore.loadChatLayoutTheme())

        shellExecutor = EmbeddedTermuxExecutor(
            agentSpaceRootProvider = { _config.value.agentSpaceRoot },
            workspaceProvider = { _config.value.termuxWorkspace }
        )
        bootstrapManager = TermuxBootstrapManager(
            agentSpaceRootProvider = { _config.value.agentSpaceRoot },
            prootBinaryProvider = { File(applicationInfo.nativeLibraryDir, "libproot.so") },
            prootLoaderProvider = { File(applicationInfo.nativeLibraryDir, "libproot_loader.so") },
            abiProvider = { Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a" },
            scope = appScope,
            onStateChanged = { shellExecutor.resetWarmWorkers() }
        )
        shellExecutor.ensureSpaceInitialized()
        bootstrapManager.writeLoginShellWrapper()
        if (bootstrapManager.isReady()) {
            appScope.launch { bootstrapManager.runSecondStageIfNeeded() }
        }
        shellExecutor.attachBootstrapManager(bootstrapManager)
        shellExecutor.prewarmAsync(appScope)

        val knownHosts = File(filesDir, "ssh_known_hosts.txt")
        sshManager = PersistentSshManager(
            configProvider = { _sshConfig.value },
            knownHostsFile = knownHosts
        )
        sessionStore = SqliteSessionStore(this)

        DiagnosticLogger.init(
            baseDir = filesDir,
            envInfo = mapOf(
                "app_version" to BuildConfig.VERSION_NAME,
                "android_sdk" to Build.VERSION.SDK_INT.toString(),
                "target_sdk" to applicationInfo.targetSdkVersion.toString(),
                "device" to "${Build.MANUFACTURER} ${Build.MODEL}",
                "abi" to (Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"),
                "libtermux_jni" to JNI.NATIVE_LOADED.toString(),
                "libdropbear_exists" to File(applicationInfo.nativeLibraryDir, "libdropbear.so").exists().toString(),
                "libsftpserver_exists" to File(applicationInfo.nativeLibraryDir, "libsftpserver.so").exists().toString(),
                "libproot_exists" to File(applicationInfo.nativeLibraryDir, "libproot.so").exists().toString(),
                "termux_bootstrap_ready" to bootstrapManager.isReady().toString(),
                "session_store" to "sqlite_wal_blob_v4",
                "workspace" to _config.value.termuxWorkspace
            )
        )

        val crashFile = File(filesDir, "last_crash.txt")
        if (crashFile.exists()) {
            lastCrashLog = runCatching { crashFile.readText() }.getOrNull()
        }
        val prevHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val trace = "Thread=${thread.name}\n${throwable.stackTraceToString()}"
                crashFile.writeText(trace)
                DiagnosticLogger.error("CRASH", trace.take(1000))
            }
            prevHandler?.uncaughtException(thread, throwable)
        }

        val llmClient = LlmCompatClient()
        val shellTools = TermuxShellTools(
            executor = shellExecutor,
            agentSpaceRootProvider = { _config.value.agentSpaceRoot },
            workspaceProvider = { _config.value.termuxWorkspace }
        )
        pluginRegistry = PluginRegistry(SharedPrefsPluginStateStore(this))
        skillManager = SkillManager(FileSkillStore(File(filesDir, "skills_store.json")))
        BuiltInPlugins.registerDefaults(pluginRegistry, shellExecutor, shellTools, llmClient)
        pluginRegistry.register(SkillLibraryPlugin(skillManager))
        dynamicPluginManager = DynamicPluginManager(
            store = FileCustomPluginStore(File(filesDir, "custom_plugins.json")),
            registry = pluginRegistry,
            shellExecutor = shellExecutor,
            workspaceProvider = { sessionManager.activeSessionMeta()?.localCwd?.ifBlank { _config.value.termuxWorkspace } ?: _config.value.termuxWorkspace }
        )
        pluginRegistry.register(PluginFactoryPlugin(dynamicPluginManager))
        dynamicPluginManager.loadAndRegisterAll()
        shizukuManager = ShizukuBridgeManager(this).apply { registerListeners() }
        androidDeviceBridge = AndroidDeviceBridge(this) { shizukuManager.statusJson() }
        localBridgeServer = AndroidLocalBridgeServer(androidDeviceBridge, shizukuManager)
        runCatching {
            localBridgeServer.start()
            val bridgeEnvFile = File(_config.value.agentSpaceRoot, "config/bridge.env")
            bridgeEnvFile.parentFile?.mkdirs()
            bridgeEnvFile.writeText(
                "export AGENTDROID_BRIDGE_URL=\"${localBridgeServer.baseUrl}\"\n" +
                    "export AGENTDROID_BRIDGE_TOKEN=\"${localBridgeServer.token}\"\n"
            )
            shellExecutor.attachExtraEnvProvider {
                mapOf(
                    "AGENTDROID_BRIDGE_URL" to localBridgeServer.baseUrl,
                    "AGENTDROID_BRIDGE_TOKEN" to localBridgeServer.token
                )
            }
        }
        pluginRegistry.register(AndroidDevicePlugin(androidDeviceBridge, localBridgeServer))
        pluginRegistry.register(UiAutomationPlugin())
        pluginRegistry.register(ShizukuSystemPlugin(shizukuManager))
        pluginRegistry.register(SshRemotePlugin(sshManager, { _sshConfig.value }, injectGlobalPrompt = false))

        sessionManager = SessionManager(
            store = sessionStore,
            scope = appScope,
            llmClient = llmClient,
            shellTools = shellTools,
            shellExecutor = shellExecutor,
            pluginRegistry = pluginRegistry,
            configProvider = { _config.value },
            sshConfigProvider = { _sshConfig.value },
            knownHostsFile = knownHosts,
            onRunningCountChanged = { count, activeTitle ->
                runningAgents.set(count)
                if (activeTitle.isNotBlank()) lastAgentTitle = activeTitle
                syncForegroundService()
            }
        )

        sshdManager = EmbeddedSshdManager(
            binaryProvider = { File(applicationInfo.nativeLibraryDir, "libdropbear.so") },
            sftpServerBinaryProvider = { File(applicationInfo.nativeLibraryDir, "libsftpserver.so") },
            keyDir = File(filesDir, "ssh_server"),
            workspaceProvider = { _config.value.termuxWorkspace },
            agentSpaceRootProvider = { _config.value.agentSpaceRoot },
            scope = appScope,
            onRunningChanged = { _, _ -> syncForegroundService() }
        )

        val bgPrefs = getSharedPreferences("agentdroid_bg_prefs", MODE_PRIVATE)
        _backgroundKeepAlive.value = bgPrefs.getBoolean("keep_alive_enabled", true)

        // Observe active session progress to keep foreground notification live while running or backgrounded
        appScope.launch {
            sessionManager.activeUiState
                .map { st ->
                    Triple(
                        st.isRunning,
                        st.activeToolName ?: if (st.streamingContent.isNotBlank()) "正在生成回复..." else "",
                        st.messages.size
                    )
                }
                .distinctUntilChanged()
                .collect { (running, toolOrStream, _) ->
                    val prevWasRunning = liveToolStatus.isNotBlank()
                    liveToolStatus = if (running) toolOrStream.ifBlank { "思考中..." } else ""
                    if (!running && prevWasRunning && isAppInBackground) {
                        completedInBackground = true
                    }
                    syncForegroundService()
                }
        }

        if (_sshdConfig.value.enabled && _sshdConfig.value.autoStart) {
            sshdManager.start(_sshdConfig.value)
        }
        if (_backgroundKeepAlive.value) {
            syncForegroundService()
        }
    }

    fun toggleBackgroundKeepAlive(enabled: Boolean) {
        _backgroundKeepAlive.value = enabled
        getSharedPreferences("agentdroid_bg_prefs", MODE_PRIVATE)
            .edit()
            .putBoolean("keep_alive_enabled", enabled)
            .apply()
        DiagnosticLogger.info("BG", "Background keep-alive toggled", mapOf("enabled" to enabled.toString()))
        syncForegroundService()
    }

    fun onAppBackgrounded() {
        isAppInBackground = true
        completedInBackground = false
        DiagnosticLogger.info("BG", "App entered background", mapOf("keepAlive" to _backgroundKeepAlive.value.toString(), "runningAgents" to runningAgents.get().toString()))
        syncForegroundService()
    }

    fun onAppForegrounded() {
        val wasBg = isAppInBackground
        isAppInBackground = false
        completedInBackground = false
        if (wasBg) {
            DiagnosticLogger.info("BG", "App returned to foreground; syncing latest session progress")
            sessionManager.syncOnForegroundResume()
        }
        syncForegroundService()
    }

    fun switchAptMirror(mirrorId: String): String {
        val msg = bootstrapManager.switchAptMirror(mirrorId)
        shellExecutor.resetWarmWorkers()
        return msg
    }

    fun toggleSshd(enabled: Boolean) {
        var next = _sshdConfig.value.copy(enabled = enabled)
        if (enabled && next.password.isBlank()) {
            next = next.copy(password = SshdCredentials.generatePassword())
        }
        _sshdConfig.value = next
        configStore.saveSshd(next)
        if (enabled) {
            sshdManager.start(next)
        } else {
            sshdManager.stop()
        }
    }

    fun saveSshdConfig(updated: SshdServerConfig) {
        val next = if (updated.password.isBlank()) {
            updated.copy(password = SshdCredentials.generatePassword())
        } else {
            updated
        }
        _sshdConfig.value = next
        configStore.saveSshd(next)
        if (next.enabled) {
            sshdManager.start(next)
        } else {
            sshdManager.stop()
        }
    }

    fun runTerminalCommand(cmd: String, remote: Boolean) {
        appScope.launch {
            runningTerminals.incrementAndGet()
            syncForegroundService()
            try {
                val sid = sessionManager.activeSessionId.value
                val cwd = sessionManager.activeSessionMeta()?.localCwd?.ifBlank { _config.value.termuxWorkspace }
                    ?: _config.value.termuxWorkspace
                if (!remote && (cmd == "cd" || cmd.startsWith("cd "))) {
                    val t0 = System.currentTimeMillis()
                    val targetArg = cmd.removePrefix("cd").trim()
                    val baseDir = File(cwd)
                    val nextDir = when {
                        targetArg.isEmpty() || targetArg == "~" -> File(_config.value.termuxWorkspace)
                        targetArg.startsWith("/") -> File(targetArg)
                        else -> File(baseDir, targetArg)
                    }.canonicalFile
                    val ms = System.currentTimeMillis() - t0
                    if (nextDir.exists() && nextDir.isDirectory) {
                        sessionManager.updateSessionCwd(sid, nextDir.absolutePath)
                        sessionManager.appendTerminalRecord(sid, TerminalRecord(cmd, "cwd -> ${nextDir.absolutePath}", 0, ms))
                    } else {
                        sessionManager.appendTerminalRecord(sid, TerminalRecord(cmd, "cd: ${nextDir.absolutePath}: No such directory", 1, ms))
                    }
                    return@launch
                }
                val res = if (remote) {
                    sessionManager.getSshManager(sid).exec(cmd, timeoutSec = 120)
                } else {
                    shellExecutor.execute(cmd, cwd = cwd, timeoutSec = 120)
                }
                val combined = listOf(res.stdout, res.stderr, res.error.orEmpty())
                    .filter { it.isNotBlank() }
                    .joinToString("\n")
                val prefix = if (remote) "[SSH] " else ""
                sessionManager.appendTerminalRecord(sid, TerminalRecord("$prefix$cmd", combined, res.exitCode, res.durationMs))
            } finally {
                runningTerminals.decrementAndGet()
                syncForegroundService()
            }
        }
    }

    private fun syncForegroundService() {
        val sshdSt = if (::sshdManager.isInitialized) sshdManager.status.value else null
        val agents = runningAgents.get()
        val terms = runningTerminals.get()
        val keepAlive = _backgroundKeepAlive.value
        val parts = mutableListOf<String>()
        if (agents > 0) {
            val step = liveToolStatus.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""
            parts.add(if (agents == 1 && lastAgentTitle.isNotBlank()) "Agent($lastAgentTitle)$step" else "$agents 个对话运行中$step")
        } else if (completedInBackground) {
            parts.add("后台对话已完成，点击查看最新进度")
        }
        if (terms > 0) {
            parts.add("Terminal 执行中")
        }
        if (sshdSt?.running == true) {
            parts.add("SSHD ${sshdSt.lanIp}:${sshdSt.port}")
        }
        val shouldRun = parts.isNotEmpty() || keepAlive
        if (shouldRun) {
            val title = when {
                agents > 0 -> "AgentDroid · 后台执行中"
                completedInBackground -> "AgentDroid · 回复已完成"
                sshdSt?.running == true -> "AgentDroid · SSHD/后台保活中"
                else -> "AgentDroid · 后台挂起保护中"
            }
            val body = if (parts.isNotEmpty()) parts.joinToString(" | ") else "切后台或锁屏不断线，切回自动同步最新进度"
            AgentForegroundService.startOrUpdate(this, body, holdLocks = true, titleText = title)
        } else {
            AgentForegroundService.stop(this)
        }
    }

    fun saveConfigs(updated: LlmConfig, updatedSsh: SshConfig) {
        _config.value = updated
        configStore.save(updated)
        val activeSid = sessionManager.activeSessionId.value
        if (activeSid.isNotBlank()) {
            sessionManager.updateSessionSshConfig(activeSid, updatedSsh)
        }
        DiagnosticLogger.info(
            "CONFIG",
            "Updated config",
            mapOf("model" to updated.model, "sshHost" to updatedSsh.host, "sshOs" to updatedSsh.osHint.name)
        )
    }

    fun dismissCrashLog() {
        File(filesDir, "last_crash.txt").delete()
        lastCrashLog = null
    }

    fun setTheme(theme: AppThemeId) {
        _themeId.value = theme
        configStore.saveThemeId(theme.id)
    }

    fun setChatLayoutTheme(layout: ChatLayoutTheme) {
        _chatLayoutTheme.value = layout
        configStore.saveChatLayoutTheme(layout.id)
    }
}

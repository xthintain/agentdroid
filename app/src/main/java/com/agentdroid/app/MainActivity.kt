package com.agentdroid.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.agentdroid.app.diag.DiagnosticLogger
import com.agentdroid.app.session.SessionIsolationMode
import com.agentdroid.app.session.TargetMode
import com.agentdroid.app.ui.AgentScreen
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowInsetsControllerCompat
import com.agentdroid.app.ui.ObsidianTheme
import com.agentdroid.app.ui.TerminalEntry

class MainActivity : ComponentActivity() {

    private var batteryExemptState = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as AgentDroidApp
        batteryExemptState.value = checkBatteryOptimizationIgnored()
        requestNotificationPermissionIfNeeded()

        setContent {
            val currentTheme by app.themeId.collectAsState()
            val currentChatLayout by app.chatLayoutTheme.collectAsState()
            val view = LocalView.current
            SideEffect {
                val palette = currentTheme.palette
                @Suppress("DEPRECATION")
                window.statusBarColor = palette.bgDeep.toArgb()
                @Suppress("DEPRECATION")
                window.navigationBarColor = palette.bgDeep.toArgb()
                val controller = WindowInsetsControllerCompat(window, view)
                controller.isAppearanceLightStatusBars = !palette.isDark
                controller.isAppearanceLightNavigationBars = !palette.isDark
            }
            ObsidianTheme(themeId = currentTheme) {
                val currentConfig by app.config.collectAsState()
                val currentSshConfig by app.sessionManager.activeSshConfig.collectAsState()
                val currentSshdConfig by app.sshdConfig.collectAsState()
                val sshdStatus by app.sshdManager.status.collectAsState()
                val bootstrapStatus by app.bootstrapManager.status.collectAsState()
                val uiState by app.sessionManager.activeUiState.collectAsState()
                val sessions by app.sessionManager.sessions.collectAsState()
                val activeSessionId by app.sessionManager.activeSessionId.collectAsState()
                val runningSessionIds by app.sessionManager.runningSessionIds.collectAsState()
                val terminalRecords by app.sessionManager.activeTerminalRecords.collectAsState()
                val pluginStates by app.pluginRegistry.states.collectAsState()
                val skills by app.skillManager.skills.collectAsState()
                val diagEvents by DiagnosticLogger.events.collectAsState()
                val resumeSyncTick by app.sessionManager.resumeSyncTick.collectAsState()
                val backgroundKeepAlive by app.backgroundKeepAlive.collectAsState()
                val shizukuAlive by app.shizukuManager.binderAlive.collectAsState()
                val shizukuGranted by app.shizukuManager.permissionGranted.collectAsState()
                val isBatteryExempt by batteryExemptState
                var crashBanner by remember { mutableStateOf(app.lastCrashLog) }

                val activeMeta = sessions.firstOrNull { it.id == activeSessionId }
                val activeCwd = activeMeta?.localCwd?.ifBlank { currentConfig.termuxWorkspace } ?: currentConfig.termuxWorkspace
                val terminalEntries = remember(terminalRecords) {
                    terminalRecords.map { TerminalEntry(it.command, it.output, it.exitCode, it.durationMs) }
                }

                AgentScreen(
                    uiState = uiState,
                    currentTheme = currentTheme,
                    onSelectTheme = { theme -> app.setTheme(theme) },
                    chatLayoutTheme = currentChatLayout,
                    onSelectChatLayout = { layout -> app.setChatLayoutTheme(layout) },
                    bridgePort = app.localBridgeServer.port,
                    shizukuAlive = shizukuAlive,
                    shizukuGranted = shizukuGranted,
                    onOpenAccessibilitySettings = {
                        app.androidDeviceBridge.executeIntent("open_settings", "accessibility")
                    },
                    onRequestShizukuPermission = {
                        val (_, msg) = app.shizukuManager.requestPermission()
                        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                    },
                    onOpenShizukuApp = {
                        app.androidDeviceBridge.executeIntent("open_settings", "shizuku")
                    },
                    config = currentConfig,
                    sshConfig = currentSshConfig,
                    sshdConfig = currentSshdConfig,
                    sshdStatus = sshdStatus,
                    bootstrapStatus = bootstrapStatus,
                    onInstallBootstrap = { url -> app.bootstrapManager.startInstall(url) },
                    onUninstallBootstrap = { app.bootstrapManager.uninstall() },
                    onSwitchAptMirror = { mirror ->
                        val msg = app.switchAptMirror(mirror)
                        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                    },
                    sessions = sessions,
                    activeSessionId = activeSessionId,
                    runningSessionIds = runningSessionIds,
                    pluginStates = pluginStates,
                    skills = skills,
                    terminalHistory = terminalEntries,
                    terminalCwd = activeCwd,
                    diagEvents = diagEvents,
                    resumeSyncTick = resumeSyncTick,
                    backgroundKeepAlive = backgroundKeepAlive,
                    isBatteryOptimizationIgnored = isBatteryExempt,
                    onToggleBackgroundKeepAlive = { enabled -> app.toggleBackgroundKeepAlive(enabled) },
                    onRequestBatteryOptimization = { requestBatteryOptimizationExemption() },
                    lastCrashLog = crashBanner,
                    onToggleSshd = { enabled -> app.toggleSshd(enabled) },
                    onSaveSshdConfig = { cfg -> app.saveSshdConfig(cfg) },
                    onSelectSession = { sid -> app.sessionManager.selectSession(sid) },
                    onCreateSession = { mode ->
                        val label = if (mode == SessionIsolationMode.ISOLATED_SANDBOX) "沙盒会话" else "新会话"
                        app.sessionManager.createSession(title = label, isolationMode = mode, switchTo = true)
                    },
                    onRenameSession = { sid, title -> app.sessionManager.renameSession(sid, title) },
                    onDeleteSession = { sid -> app.sessionManager.deleteSession(sid) },
                    onUpdateSessionTarget = { useRemote ->
                        app.sessionManager.updateSessionTarget(
                            activeSessionId,
                            if (useRemote) TargetMode.SSH else TargetMode.LOCAL
                        )
                    },
                    onLoadEarlierMessages = { app.sessionManager.loadEarlierForActive() },
                    onTogglePlugin = { id, enabled ->
                        app.pluginRegistry.setEnabled(id, enabled)
                        app.sessionManager.refreshActiveContextStats()
                    },
                    onDeleteCustomPlugin = { id ->
                        if (app.dynamicPluginManager.delete(id)) {
                            app.sessionManager.refreshActiveContextStats()
                            Toast.makeText(this, "已删除自定义插件", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onToggleSkill = { id, enabled ->
                        app.skillManager.setEnabled(id, enabled)
                        app.sessionManager.refreshActiveContextStats()
                    },
                    onToggleSkillAutoInject = { id, auto ->
                        app.skillManager.setAutoInject(id, auto)
                        app.sessionManager.refreshActiveContextStats()
                    },
                    onSaveSkill = { id, name, desc, content, cat, enabled, auto ->
                        app.skillManager.upsertSkill(id, name, desc, content, cat, enabled, auto)
                        app.sessionManager.refreshActiveContextStats()
                    },
                    onResetSkill = { id ->
                        app.skillManager.resetBuiltIn(id)
                        app.sessionManager.refreshActiveContextStats()
                    },
                    onDeleteSkill = { id ->
                        app.skillManager.deleteCustom(id)
                        app.sessionManager.refreshActiveContextStats()
                    },
                    onRunTerminalCommand = { cmd, remote -> app.runTerminalCommand(cmd, remote) },
                    onClearTerminal = { app.sessionManager.clearTerminalForActive() },
                    onCopyText = { text ->
                        copyToClipboard("AgentDroid", text)
                        Toast.makeText(this, "已复制到剪贴板", Toast.LENGTH_SHORT).show()
                    },
                    onCopyDiagLogs = {
                        copyToClipboard("AgentDroid Diagnostic Log", DiagnosticLogger.exportDiagnosticBundle())
                        Toast.makeText(this, "已复制脱敏诊断日志", Toast.LENGTH_SHORT).show()
                    },
                    onShareDiagLogs = {
                        val share = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, "AgentDroid v${BuildConfig.VERSION_NAME} Diagnostic Log")
                            putExtra(Intent.EXTRA_TEXT, DiagnosticLogger.exportDiagnosticBundle(150))
                        }
                        startActivity(Intent.createChooser(share, "分享 AgentDroid 诊断日志"))
                    },
                    onClearDiagLogs = {
                        DiagnosticLogger.clear()
                        Toast.makeText(this, "诊断日志已清空", Toast.LENGTH_SHORT).show()
                    },
                    onDismissCrashLog = {
                        app.dismissCrashLog()
                        crashBanner = null
                    },
                    onSend = { text -> app.sessionManager.sendToActive(text) },
                    onStop = { app.sessionManager.stopActive() },
                    onShellSelfTest = { app.sessionManager.runSelfCheckOnActive() },
                    onCompact = { app.sessionManager.compactActive() },
                    onReset = { app.sessionManager.resetActive() },
                    onSaveConfig = { updated, updatedSsh -> app.saveConfigs(updated, updatedSsh) }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        batteryExemptState.value = checkBatteryOptimizationIgnored()
        (application as AgentDroidApp).onAppForegrounded()
    }

    override fun onPause() {
        (application as AgentDroidApp).onAppBackgrounded()
        super.onPause()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                runCatching {
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 3302)
                }
            }
        }
    }

    private fun checkBatteryOptimizationIgnored(): Boolean {
        return runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.isIgnoringBatteryOptimizations(packageName)
        }.getOrDefault(false)
    }

    private fun requestBatteryOptimizationExemption() {
        runCatching {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        }.onFailure {
            runCatching {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }
    }

    private fun copyToClipboard(label: String, text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
    }
}

package com.agentdroid.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.ui.draw.alpha
import kotlinx.coroutines.delay
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agentdroid.app.diag.DiagEvent
import com.agentdroid.app.model.AgentMessage
import com.agentdroid.app.model.AgentUiState
import com.agentdroid.app.model.CheckStatus
import com.agentdroid.app.model.ContextStats
import com.agentdroid.app.model.LlmConfig
import com.agentdroid.app.model.LlmProtocol
import com.agentdroid.app.model.Role
import com.agentdroid.app.plugin.PluginCategory
import com.agentdroid.app.plugin.PluginState
import com.agentdroid.app.skill.AgentSkill
import com.agentdroid.app.shell.TermuxBootstrapStatus
import com.agentdroid.app.skill.SkillCategory
import com.agentdroid.app.ssh.RemoteOsHint
import com.agentdroid.app.ssh.SshAuthType
import com.agentdroid.app.session.SessionIsolationMode
import com.agentdroid.app.session.SessionMeta
import com.agentdroid.app.session.TargetMode
import com.agentdroid.app.ssh.SshConfig
import com.agentdroid.app.ssh.SshdServerConfig
import com.agentdroid.app.ssh.SshdServerStatus
import kotlinx.coroutines.launch
import java.io.File

enum class AgentTab(val label: String) {
    CHAT("Agent"),
    TERMINAL("Terminal"),
    WORKSPACE("Files"),
    PLUGINS("Plugins")
}

data class TerminalEntry(
    val command: String,
    val output: String,
    val exitCode: Int,
    val durationMs: Long
)

@Composable
fun AgentScreen(
    uiState: AgentUiState,
    currentTheme: AppThemeId = AppThemeId.OBSIDIAN_NIGHT,
    onSelectTheme: (AppThemeId) -> Unit = {},
    config: LlmConfig,
    sshConfig: SshConfig,
    sshdConfig: SshdServerConfig = SshdServerConfig(),
    sshdStatus: SshdServerStatus = SshdServerStatus(),
    bootstrapStatus: TermuxBootstrapStatus = TermuxBootstrapStatus(),
    onInstallBootstrap: (String?) -> Unit = {},
    onUninstallBootstrap: () -> Unit = {},
    onSwitchAptMirror: (String) -> Unit = {},
    sessions: List<SessionMeta> = emptyList(),
    activeSessionId: String = "",
    runningSessionIds: Set<String> = emptySet(),
    pluginStates: List<PluginState>,
    skills: List<AgentSkill> = emptyList(),
    terminalHistory: List<TerminalEntry>,
    terminalCwd: String = config.termuxWorkspace,
    diagEvents: List<DiagEvent>,
    resumeSyncTick: Long = 0L,
    backgroundKeepAlive: Boolean = true,
    isBatteryOptimizationIgnored: Boolean = false,
    onToggleBackgroundKeepAlive: (Boolean) -> Unit = {},
    onRequestBatteryOptimization: () -> Unit = {},
    lastCrashLog: String? = null,
    onToggleSshd: (Boolean) -> Unit = {},
    onSaveSshdConfig: (SshdServerConfig) -> Unit = {},
    onSelectSession: (String) -> Unit = {},
    onCreateSession: (SessionIsolationMode) -> Unit = {},
    onRenameSession: (String, String) -> Unit = { _, _ -> },
    onDeleteSession: (String) -> Unit = {},
    onUpdateSessionTarget: (Boolean) -> Unit = {},
    onLoadEarlierMessages: () -> Unit = {},
    onTogglePlugin: (String, Boolean) -> Unit,
    onDeleteCustomPlugin: (String) -> Unit = {},
    onToggleSkill: (String, Boolean) -> Unit = { _, _ -> },
    onToggleSkillAutoInject: (String, Boolean) -> Unit = { _, _ -> },
    onSaveSkill: (String?, String, String, String, SkillCategory, Boolean, Boolean) -> Unit = { _, _, _, _, _, _, _ -> },
    onResetSkill: (String) -> Unit = {},
    onDeleteSkill: (String) -> Unit = {},
    onRunTerminalCommand: (String, Boolean) -> Unit,
    onClearTerminal: () -> Unit,
    onCopyText: (String) -> Unit,
    onCopyDiagLogs: () -> Unit,
    onShareDiagLogs: () -> Unit,
    onClearDiagLogs: () -> Unit,
    onDismissCrashLog: () -> Unit = {},
    onSend: (String) -> Unit,
    onStop: () -> Unit,
    onShellSelfTest: () -> Unit,
    onCompact: () -> Unit,
    onReset: () -> Unit,
    onSaveConfig: (LlmConfig, SshConfig) -> Unit
) {
    var activeTab by remember { mutableStateOf(AgentTab.CHAT) }
    val activeMeta = remember(sessions, activeSessionId) { sessions.firstOrNull { it.id == activeSessionId } }
    var useRemoteTarget by remember(activeSessionId) {
        mutableStateOf(activeMeta?.targetMode == TargetMode.SSH)
    }
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val drawerScope = rememberCoroutineScope()
    var renameTarget by remember { mutableStateOf<SessionMeta?>(null) }
    var showSettings by remember { mutableStateOf(false) }
    var showSshdDialog by remember { mutableStateOf(false) }
    var settingsInitialTab by remember { mutableStateOf(0) }
    var showDiagLogs by remember { mutableStateOf(false) }
    var showContextSheet by remember { mutableStateOf(false) }

    val hasDiagError = remember(diagEvents) { diagEvents.any { it.level == "ERROR" } }
    val enabledPluginsCount = remember(pluginStates) { pluginStates.count { it.enabled } }
    val hasBackgroundRunning = remember(runningSessionIds, activeSessionId) {
        runningSessionIds.any { it != activeSessionId }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ProSessionsDrawerContent(
                sessions = sessions,
                backgroundKeepAlive = backgroundKeepAlive,
                isBatteryOptimizationIgnored = isBatteryOptimizationIgnored,
                onToggleBackgroundKeepAlive = onToggleBackgroundKeepAlive,
                onRequestBatteryOptimization = onRequestBatteryOptimization,
                activeSessionId = activeSessionId,
                runningSessionIds = runningSessionIds,
                onSelect = { sid ->
                    onSelectSession(sid)
                    drawerScope.launch { drawerState.close() }
                },
                onCreate = { mode ->
                    onCreateSession(mode)
                    drawerScope.launch { drawerState.close() }
                },
                onRequestRename = { meta -> renameTarget = meta },
                onDelete = { sid -> onDeleteSession(sid) }
            )
        }
    ) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianColors.BgDeep)
    ) {
        // Subtle ambient top-center glow (Linear aesthetic)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(160.dp)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            if (useRemoteTarget && sshConfig.isConfigured) {
                                ObsidianColors.Cyan.copy(alpha = 0.09f)
                            } else {
                                ObsidianColors.AccentBlue.copy(alpha = 0.10f)
                            },
                            Color.Transparent
                        )
                    )
                )
        )

        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .imePadding(),
            containerColor = Color.Transparent,
            topBar = {
                TelemetryTopBar(
                    useRemote = useRemoteTarget && sshConfig.isConfigured,
                    sshConfig = sshConfig,
                    contextRatio = uiState.contextStats.usageRatio,
                    hasDiagError = hasDiagError,
                    hasBackgroundRunning = hasBackgroundRunning,
                    onOpenDrawer = { drawerScope.launch { drawerState.open() } },
                    onToggleTarget = {
                        if (sshConfig.isConfigured) {
                            val next = !useRemoteTarget
                            useRemoteTarget = next
                            onUpdateSessionTarget(next)
                        } else {
                            settingsInitialTab = 1
                            showSettings = true
                        }
                    },
                    onOpenContext = { showContextSheet = true },
                    onOpenLogs = { showDiagLogs = true },
                    onOpenSettings = {
                        settingsInitialTab = 0
                        showSettings = true
                    }
                )
            },
            bottomBar = {
                val isImeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
                if (!isImeVisible) {
                    ProBottomNavigationBar(
                        activeTab = activeTab,
                        enabledPlugins = enabledPluginsCount,
                        onSelectTab = { activeTab = it }
                    )
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                when (activeTab) {
                    AgentTab.CHAT -> ChatTabContent(
                        sessionKey = activeSessionId,
                        resumeSyncTick = resumeSyncTick,
                        uiState = uiState,
                        config = config,
                        useRemote = useRemoteTarget && sshConfig.isConfigured,
                        enabledPluginsCount = enabledPluginsCount,
                        totalPluginsCount = pluginStates.size,
                        lastCrashLog = lastCrashLog,
                        onDismissCrashLog = onDismissCrashLog,
                        onCopyText = onCopyText,
                        onOpenLogs = { showDiagLogs = true },
                        onOpenPlugins = { activeTab = AgentTab.PLUGINS },
                        onLoadEarlier = onLoadEarlierMessages,
                        onOpenSshSettings = {
                            settingsInitialTab = 1
                            showSettings = true
                        },
                        onSend = onSend,
                        onStop = onStop,
                        onSelfCheck = onShellSelfTest,
                        onCompact = onCompact,
                        onReset = onReset
                    )

                    AgentTab.TERMINAL -> TerminalTabContent(
                        workspacePath = terminalCwd,
                        sshConfig = sshConfig,
                        sshdStatus = sshdStatus,
                        bootstrapStatus = bootstrapStatus,
                        onInstallBootstrap = onInstallBootstrap,
                        onUninstallBootstrap = onUninstallBootstrap,
                        onSwitchAptMirror = onSwitchAptMirror,
                        onToggleSshd = onToggleSshd,
                        onOpenSshdConfig = { showSshdDialog = true },
                        useRemote = useRemoteTarget,
                        onSetUseRemote = { remote ->
                            if (remote && !sshConfig.isConfigured) {
                                settingsInitialTab = 1
                                showSettings = true
                            } else {
                                useRemoteTarget = remote
                            }
                        },
                        history = terminalHistory,
                        onRunCommand = onRunTerminalCommand,
                        onClear = onClearTerminal,
                        onCopyText = onCopyText
                    )

                    AgentTab.WORKSPACE -> WorkspaceTabContent(
                        workspacePath = terminalCwd,
                        onCopyText = onCopyText
                    )

                    AgentTab.PLUGINS -> PluginsTabContent(
                        plugins = pluginStates,
                        skills = skills,
                        isRunning = uiState.isRunning,
                        onToggle = onTogglePlugin,
                        onDeleteCustomPlugin = onDeleteCustomPlugin,
                        onToggleSkill = onToggleSkill,
                        onToggleSkillAutoInject = onToggleSkillAutoInject,
                        onSaveSkill = onSaveSkill,
                        onResetSkill = onResetSkill,
                        onDeleteSkill = onDeleteSkill,
                        onUseSkillInChat = { skill ->
                            activeTab = AgentTab.CHAT
                            onSend("@${skill.name} 请先查阅该技能并按其工作流协助我")
                        },
                        onRunAllSelfCheck = {
                            activeTab = AgentTab.CHAT
                            onShellSelfTest()
                        }
                    )
                }
            }
        }
    }
    } // end ModalNavigationDrawer

    renameTarget?.let { target ->
        var draftTitle by remember(target.id) { mutableStateOf(target.title) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            containerColor = ObsidianColors.SurfaceCard,
            title = { Text("重命名会话", fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                OutlinedTextField(
                    value = draftTitle,
                    onValueChange = { draftTitle = it },
                    singleLine = true,
                    label = { Text("会话标题") },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onRenameSession(target.id, draftTitle)
                    renameTarget = null
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("取消") }
            }
        )
    }

    if (showSshdDialog) {
        SshdConfigDialog(
            initial = sshdConfig,
            onDismiss = { showSshdDialog = false },
            onSave = { updated ->
                onSaveSshdConfig(updated)
                showSshdDialog = false
            }
        )
    }

    if (showSettings) {
        SettingsDialog(
            initial = config,
            currentTheme = currentTheme,
            onSelectTheme = onSelectTheme,
            initialSsh = sshConfig,
            initialTab = settingsInitialTab,
            onDismiss = { showSettings = false },
            onSave = { llm, ssh ->
                onSaveConfig(llm, ssh)
                showSettings = false
            }
        )
    }

    if (showDiagLogs) {
        DiagnosticLogDialog(
            events = diagEvents,
            onCopy = onCopyDiagLogs,
            onShare = onShareDiagLogs,
            onClear = onClearDiagLogs,
            onDismiss = { showDiagLogs = false }
        )
    }

    if (showContextSheet) {
        ContextDetailDialog(
            stats = uiState.contextStats,
            onCompact = {
                showContextSheet = false
                onCompact()
            },
            onReset = {
                showContextSheet = false
                onReset()
            },
            onDismiss = { showContextSheet = false }
        )
    }
}

@Composable
private fun TelemetryTopBar(
    useRemote: Boolean,
    sshConfig: SshConfig,
    contextRatio: Float,
    hasDiagError: Boolean,
    hasBackgroundRunning: Boolean,
    onOpenDrawer: () -> Unit,
    onToggleTarget: () -> Unit,
    onOpenContext: () -> Unit,
    onOpenLogs: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val pct = (contextRatio * 100).toInt().coerceIn(0, 100)
    val ringColor = when {
        pct >= 80 -> ObsidianColors.SemanticRed
        pct >= 65 -> ObsidianColors.SemanticAmber
        else -> ObsidianColors.AccentBlue
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Left: Sessions Drawer Button + Live Target Switcher Pill
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box {
                    IconButton(
                        onClick = onOpenDrawer,
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            Icons.Default.Menu,
                            contentDescription = "Sessions",
                            tint = ObsidianColors.TextPrimary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    if (hasBackgroundRunning) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(top = 5.dp, end = 5.dp)
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(ObsidianColors.Cyan)
                        )
                    }
                }
            Surface(
                color = Color(0x0BFFFFFF),
                shape = RoundedCornerShape(999.dp),
                border = BorderStroke(1.dp, ObsidianColors.BorderSpec),
                modifier = Modifier.clickable(onClick = onToggleTarget)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    val dotColor = if (useRemote) ObsidianColors.Cyan else ObsidianColors.SemanticGreen
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                    )
                    Text(
                        text = if (useRemote) "SSH" else "LOCAL",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ObsidianColors.TextPrimary
                    )
                    Text(
                        text = if (useRemote) "· ${sshConfig.host}" else "· Termux",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = ObsidianColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            }

            // Right Telemetry Controls: Radial Context Ring + Logs + Settings
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Surface(
                    color = ObsidianColors.SurfaceGlassHighlight,
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(1.dp, ObsidianColors.BorderHair),
                    modifier = Modifier.clickable(onClick = onOpenContext)
                ) {
                    Row(
                        modifier = Modifier.padding(start = 7.dp, end = 9.dp, top = 5.dp, bottom = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Canvas(modifier = Modifier.size(14.dp)) {
                            val stroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
                            drawArc(
                                color = Color(0x22FFFFFF),
                                startAngle = 0f,
                                sweepAngle = 360f,
                                useCenter = false,
                                style = stroke
                            )
                            drawArc(
                                color = ringColor,
                                startAngle = -90f,
                                sweepAngle = 360f * contextRatio.coerceIn(0.03f, 1f),
                                useCenter = false,
                                style = stroke
                            )
                        }
                        Text(
                            text = "${pct}%",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = ObsidianColors.TextSecondary
                        )
                    }
                }

                Box {
                    IconButton(
                        onClick = onOpenLogs,
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            Icons.Default.Info,
                            contentDescription = "Logs",
                            tint = ObsidianColors.TextSecondary,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                    if (hasDiagError) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(top = 5.dp, end = 5.dp)
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(ObsidianColors.SemanticRed)
                        )
                    }
                }

                IconButton(
                    onClick = onOpenSettings,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        Icons.Default.Settings,
                        contentDescription = "Settings",
                        tint = ObsidianColors.TextSecondary,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }
        }
        HorizontalDivider(color = ObsidianColors.BorderHair)
    }
}

@Composable
private fun ProBottomNavigationBar(
    activeTab: AgentTab,
    enabledPlugins: Int,
    onSelectTab: (AgentTab) -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(top = 1.dp, bottom = 5.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            color = ObsidianColors.SurfaceGlass,
            shape = RoundedCornerShape(999.dp),
            border = BorderStroke(1.dp, ObsidianColors.BorderSpec)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ProNavItem(
                    selected = activeTab == AgentTab.CHAT,
                    icon = Icons.Default.Home,
                    contentDesc = "Agent",
                    onClick = { onSelectTab(AgentTab.CHAT) }
                )
                ProNavItem(
                    selected = activeTab == AgentTab.TERMINAL,
                    icon = Icons.Default.PlayArrow,
                    contentDesc = "Terminal",
                    onClick = { onSelectTab(AgentTab.TERMINAL) }
                )
                ProNavItem(
                    selected = activeTab == AgentTab.WORKSPACE,
                    icon = Icons.AutoMirrored.Filled.List,
                    contentDesc = "Files",
                    onClick = { onSelectTab(AgentTab.WORKSPACE) }
                )
                ProNavItem(
                    selected = activeTab == AgentTab.PLUGINS,
                    icon = Icons.Default.Build,
                    contentDesc = "Plugins",
                    badgeCount = enabledPlugins,
                    onClick = { onSelectTab(AgentTab.PLUGINS) }
                )
            }
        }
    }
}

@Composable
private fun ProNavItem(
    selected: Boolean,
    icon: ImageVector,
    contentDesc: String,
    badgeCount: Int = 0,
    onClick: () -> Unit
) {
    val tint = if (selected) ObsidianColors.AccentBlue else ObsidianColors.TextMuted
    Box(
        modifier = Modifier
            .width(50.dp)
            .height(30.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) ObsidianColors.AccentGlow else Color.Transparent)
            .border(
                width = 1.dp,
                color = if (selected) ObsidianColors.AccentBlue.copy(alpha = 0.35f) else Color.Transparent,
                shape = RoundedCornerShape(999.dp)
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = contentDesc, tint = tint, modifier = Modifier.size(18.dp))
        if (badgeCount > 0) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 2.dp, end = 7.dp)
                    .clip(CircleShape)
                    .background(if (selected) ObsidianColors.AccentBlue else ObsidianColors.SurfaceElevated)
                    .border(0.8.dp, ObsidianColors.BorderSpec, CircleShape)
                    .padding(horizontal = 3.5.dp, vertical = 0.5.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (badgeCount > 99) "99" else badgeCount.toString(),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 8.sp,
                    lineHeight = 9.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (selected) ObsidianColors.OnAccent else ObsidianColors.TextSecondary
                )
            }
        }
    }
}

@Composable
private fun ChatTabContent(
    sessionKey: String,
    resumeSyncTick: Long = 0L,
    uiState: AgentUiState,
    config: LlmConfig,
    useRemote: Boolean,
    enabledPluginsCount: Int,
    totalPluginsCount: Int,
    lastCrashLog: String?,
    onDismissCrashLog: () -> Unit,
    onCopyText: (String) -> Unit,
    onOpenLogs: () -> Unit,
    onOpenPlugins: () -> Unit,
    onLoadEarlier: () -> Unit = {},
    onOpenSshSettings: () -> Unit,
    onSend: (String) -> Unit,
    onStop: () -> Unit,
    onSelfCheck: () -> Unit,
    onCompact: () -> Unit,
    onReset: () -> Unit
) {
    var inputText by remember(sessionKey) { mutableStateOf("") }
    var showSlashBar by remember(sessionKey) { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val scrollScope = rememberCoroutineScope()
    var autoFollowEnabled by remember(sessionKey) { mutableStateOf(true) }

    val isAtBottom by remember(listState) {
        derivedStateOf {
            val info = listState.layoutInfo
            val total = info.totalItemsCount
            if (total == 0) {
                true
            } else {
                val lastVisible = info.visibleItemsInfo.lastOrNull() ?: return@derivedStateOf true
                lastVisible.index >= total - 1 &&
                    (lastVisible.offset + lastVisible.size) <= info.viewportEndOffset + 72
            }
        }
    }

    // Separate user scroll focus from model output focus:
    // Whenever user actively scrolls, lock auto-follow to whether they landed at the bottom.
    LaunchedEffect(listState.isScrollInProgress, isAtBottom) {
        if (listState.isScrollInProgress) {
            autoFollowEnabled = isAtBottom
        } else if (isAtBottom) {
            autoFollowEnabled = true
        }
    }

    val followUpOptions = remember(uiState.messages, uiState.isRunning, uiState.streamingContent, useRemote) {
        if (!uiState.isRunning && uiState.streamingContent.isBlank() &&
            uiState.messages.lastOrNull()?.role == Role.ASSISTANT
        ) {
            FollowUpSuggestionEngine.extractOrGenerate(uiState.messages, useRemote)
        } else {
            emptyList()
        }
    }

    // When returning from background suspension, immediately load & jump to the latest chat progress
    LaunchedEffect(resumeSyncTick) {
        if (resumeSyncTick > 0L) {
            autoFollowEnabled = true
            val info = listState.layoutInfo
            val total = info.totalItemsCount
            if (total > 0) {
                listState.scrollToItem(total - 1)
                val updatedInfo = listState.layoutInfo
                val last = updatedInfo.visibleItemsInfo.lastOrNull()
                if (last != null) {
                    val overflow = (last.offset + last.size) - updatedInfo.viewportEndOffset
                    if (overflow > 0) {
                        listState.scrollBy(overflow.toFloat())
                    }
                }
            }
        }
    }

    // Only follow new messages / follow-up cards / streaming output when pinned to bottom & user is not scrolling
    val streamBucket = uiState.streamingContent.length / 40
    // Live elapsed timer for currently running tool (ticks every 150ms)
    var toolElapsedMs by remember(uiState.activeToolName, uiState.activeToolStartedAtMs) { mutableStateOf(0L) }
    LaunchedEffect(uiState.activeToolName, uiState.activeToolStartedAtMs) {
        if (!uiState.activeToolName.isNullOrBlank()) {
            val baseStart = uiState.activeToolStartedAtMs ?: System.currentTimeMillis()
            while (true) {
                toolElapsedMs = (System.currentTimeMillis() - baseStart).coerceAtLeast(0L)
                delay(150L)
            }
        } else {
            toolElapsedMs = 0L
        }
    }

    LaunchedEffect(uiState.messages.size, followUpOptions.size, streamBucket, uiState.activeToolName) {
        if (autoFollowEnabled && !listState.isScrollInProgress) {
            val info = listState.layoutInfo
            val total = info.totalItemsCount
            if (total > 0) {
                val last = info.visibleItemsInfo.lastOrNull()
                if (last != null && last.index == total - 1) {
                    val overflow = (last.offset + last.size) - info.viewportEndOffset
                    if (overflow > 0) {
                        listState.scrollBy(overflow.toFloat())
                    }
                } else {
                    listState.animateScrollToItem(total - 1)
                }
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        if (!uiState.activeToolName.isNullOrBlank()) {
            LiveToolTopBanner(
                toolName = uiState.activeToolName,
                toolDescription = uiState.activeToolDescription,
                elapsedMs = toolElapsedMs,
                onStop = onStop
            )
        }

        if (!lastCrashLog.isNullOrBlank()) {
            Surface(
                color = ObsidianColors.SemanticRedBg,
                border = BorderStroke(1.dp, ObsidianColors.SemanticRed.copy(alpha = 0.35f)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            ) {
                Column(modifier = Modifier.padding(11.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("上次启动捕获异常", color = ObsidianColors.SemanticRed, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                        TextButton(onClick = onDismissCrashLog) { Text("清除", fontSize = 11.sp) }
                    }
                    Text(lastCrashLog.take(360), fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = ObsidianColors.TextPrimary)
                }
            }
        }

        if (!uiState.lastError.isNullOrBlank()) {
            Surface(
                color = ObsidianColors.SemanticRedBg,
                border = BorderStroke(1.dp, ObsidianColors.SemanticRed.copy(alpha = 0.3f)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(uiState.lastError, color = ObsidianColors.SemanticRed, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = onOpenLogs) { Text("诊断日志", fontSize = 11.5.sp) }
                }
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (uiState.messages.isEmpty()) {
                item {
                    ProHeroWelcomeCard(
                        model = config.model,
                        enabledPlugins = enabledPluginsCount,
                        totalPlugins = totalPluginsCount,
                        onSelfCheck = onSelfCheck,
                        onOpenPlugins = onOpenPlugins,
                        onOpenSshSettings = onOpenSshSettings,
                        onOpenLogs = onOpenLogs
                    )
                }
            }
            if (uiState.hasEarlierMessages) {
                item(key = "load_earlier") {
                    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        SlashChip("↑ 加载更早历史消息", onLoadEarlier)
                    }
                }
            }
            items(uiState.messages, key = { it.id }) { msg ->
                ProMessageRow(
                    msg = msg,
                    modelName = config.model,
                    onCopyText = onCopyText
                )
            }
            if (!uiState.activeToolName.isNullOrBlank()) {
                item(key = "live_running_tool_${uiState.activeToolName}_${uiState.activeToolStartedAtMs}") {
                    LiveToolExecutionCard(
                        toolName = uiState.activeToolName,
                        toolDescription = uiState.activeToolDescription,
                        elapsedMs = toolElapsedMs,
                        onStop = onStop
                    )
                }
            }
            if (uiState.streamingContent.isNotBlank()) {
                item(key = "live_streaming") {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(ObsidianColors.Cyan)
                            )
                            Text(
                                text = "AgentDroid · streaming...",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                color = ObsidianColors.Cyan
                            )
                        }
                        MarkdownMessageContent(
                            text = FollowUpSuggestionEngine.stripSuggestionsTag(uiState.streamingContent) + " ▍",
                            onCopyCode = onCopyText,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
            if (followUpOptions.isNotEmpty()) {
                item(key = "follow_up_choices_${uiState.messages.lastOrNull()?.id}") {
                    FollowUpSuggestionsCard(
                        options = followUpOptions,
                        onSelect = { opt ->
                            inputText = ""
                            showSlashBar = false
                            autoFollowEnabled = true
                            onSend(opt.prompt)
                        }
                    )
                }
            }
        }

            // Floating Jump-to-Bottom Pill / Button (appears only when user scrolled away from bottom)
            val showScrollToBottom = !isAtBottom && uiState.messages.isNotEmpty()
            val hasLiveOutput = uiState.isRunning || uiState.streamingContent.isNotBlank()
            androidx.compose.animation.AnimatedVisibility(
                visible = showScrollToBottom,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 14.dp, bottom = 10.dp)
            ) {
                Surface(
                    color = ObsidianColors.SurfaceGlass,
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(
                        1.dp,
                        if (hasLiveOutput) ObsidianColors.Cyan.copy(alpha = 0.55f) else ObsidianColors.BorderSpec
                    ),
                    shadowElevation = 6.dp,
                    modifier = Modifier.clickable {
                        autoFollowEnabled = true
                        scrollScope.launch {
                            val total = listState.layoutInfo.totalItemsCount
                            if (total > 0) {
                                listState.animateScrollToItem(total - 1)
                                val info = listState.layoutInfo
                                val last = info.visibleItemsInfo.lastOrNull()
                                if (last != null) {
                                    val overflow = (last.offset + last.size) - info.viewportEndOffset
                                    if (overflow > 0) {
                                        listState.scrollBy(overflow.toFloat())
                                    }
                                }
                            }
                        }
                    }
                ) {
                    Row(
                        modifier = Modifier.padding(
                            horizontal = if (hasLiveOutput) 10.dp else 8.dp,
                            vertical = 6.dp
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        if (hasLiveOutput) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(ObsidianColors.Cyan)
                            )
                            Text(
                                text = "最新输出",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = ObsidianColors.Cyan
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowDown,
                            contentDescription = "置底",
                            tint = if (hasLiveOutput) ObsidianColors.Cyan else ObsidianColors.TextPrimary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }

        // Slash Command Popover Strip
        if (showSlashBar || inputText.startsWith("/")) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                SlashChip("/check 全插件自检") { inputText = ""; showSlashBar = false; onSelfCheck() }
                SlashChip("/compact 压缩上下文") { inputText = ""; showSlashBar = false; onCompact() }
                SlashChip("/plugins 插件中心") { inputText = ""; showSlashBar = false; onOpenPlugins() }
                SlashChip("/logs 诊断日志") { inputText = ""; showSlashBar = false; onOpenLogs() }
                SlashChip("/clear 新会话") { inputText = ""; showSlashBar = false; onReset() }
            }
        }

        // Ultra-Compact Floating Glass Capsule Composer (v3.6 Pro)
        Surface(
            color = ObsidianColors.SurfaceGlass,
            shape = RoundedCornerShape(22.dp),
            border = BorderStroke(
                1.dp,
                if (uiState.isRunning) ObsidianColors.Cyan.copy(alpha = 0.35f) else ObsidianColors.BorderSpec
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp)
        ) {
            Column(
                modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Left compact circular Slash trigger
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(if (showSlashBar) ObsidianColors.AccentGlow else Color(0x0DFFFFFF))
                            .border(
                                1.dp,
                                if (showSlashBar) ObsidianColors.AccentBlue.copy(alpha = 0.45f) else ObsidianColors.BorderHair,
                                CircleShape
                            )
                            .clickable { showSlashBar = !showSlashBar },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "/",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (showSlashBar) ObsidianColors.AccentBlue else ObsidianColors.TextSecondary
                        )
                    }

                    // Slim auto-expanding input field (1..4 lines, single-line placeholder)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 30.dp, max = 92.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (inputText.isEmpty()) {
                            Text(
                                text = if (useRemote) "向远端 SSH Agent 下达指令..." else "输入任务或 / 唤起快捷指令...",
                                fontSize = 13.5.sp,
                                color = ObsidianColors.TextMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        BasicTextField(
                            value = inputText,
                            onValueChange = { inputText = it },
                            textStyle = TextStyle(
                                color = ObsidianColors.TextPrimary,
                                fontSize = 13.5.sp,
                                lineHeight = 19.sp
                            ),
                            cursorBrush = SolidColor(ObsidianColors.AccentBlue),
                            maxLines = 4,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    // Right compact circular gradient Send / Stop button
                    val canSend = inputText.trim().isNotEmpty()
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    uiState.isRunning -> Brush.linearGradient(
                                        listOf(ObsidianColors.SemanticRedBg, ObsidianColors.SemanticRedBg)
                                    )
                                    canSend -> Brush.linearGradient(
                                        listOf(ObsidianColors.AccentBlue, ObsidianColors.Cyan)
                                    )
                                    else -> Brush.linearGradient(
                                        listOf(ObsidianColors.SurfaceElevated, ObsidianColors.SurfaceElevated)
                                    )
                                }
                            )
                            .border(
                                1.dp,
                                if (uiState.isRunning) ObsidianColors.SemanticRed.copy(alpha = 0.55f) else ObsidianColors.BorderHair,
                                CircleShape
                            )
                            .clickable {
                                if (uiState.isRunning) {
                                    onStop()
                                } else {
                                    val trimmed = inputText.trim()
                                    if (trimmed.isNotEmpty()) {
                                        inputText = ""
                                        showSlashBar = false
                                        when (trimmed.lowercase()) {
                                            "/check" -> onSelfCheck()
                                            "/compact" -> onCompact()
                                            "/plugins" -> onOpenPlugins()
                                            "/logs" -> onOpenLogs()
                                            "/clear" -> onReset()
                                            else -> {
                                                autoFollowEnabled = true
                                                onSend(trimmed)
                                            }
                                        }
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        if (uiState.isRunning) {
                            Icon(Icons.Default.Close, contentDescription = "Stop", tint = ObsidianColors.SemanticRed, modifier = Modifier.size(15.dp))
                        } else {
                            Icon(
                                Icons.AutoMirrored.Filled.Send,
                                contentDescription = "Send",
                                tint = if (canSend) ObsidianColors.OnAccent else ObsidianColors.TextMuted,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }
                }

                // Slim horizontally scrollable single-line telemetry chips (zero wrap bugs)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(start = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CompactStatusChip(
                        dotColor = ObsidianColors.AccentBlue,
                        label = config.model.take(22),
                        onClick = onOpenSshSettings
                    )
                    CompactStatusChip(
                        dotColor = ObsidianColors.SummaryPurpleInk,
                        label = "$enabledPluginsCount 插件",
                        onClick = onOpenPlugins
                    )
                    CompactStatusChip(
                        dotColor = if (useRemote) ObsidianColors.Cyan else ObsidianColors.SemanticGreen,
                        label = if (useRemote) "SSH 零痕迹" else "本地 Termux",
                        onClick = onOpenSshSettings
                    )
                }
            }
        }
    }
}

@Composable
private fun ProHeroWelcomeCard(
    model: String,
    enabledPlugins: Int,
    totalPlugins: Int,
    onSelfCheck: () -> Unit,
    onOpenPlugins: () -> Unit,
    onLoadEarlier: () -> Unit = {},
    onOpenSshSettings: () -> Unit,
    onOpenLogs: () -> Unit
) {
    Surface(
        color = ObsidianColors.SurfaceCard,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, ObsidianColors.BorderSpec),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            Brush.linearGradient(
                                listOf(ObsidianColors.AccentBlue, ObsidianColors.Cyan)
                            )
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text("A", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = ObsidianColors.OnAccent)
                }
                Column {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text("AgentDroid", fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold, color = ObsidianColors.TextPrimary)
                        Surface(
                            color = ObsidianColors.AccentGlow,
                            shape = RoundedCornerShape(999.dp),
                            border = BorderStroke(1.dp, ObsidianColors.AccentBlue.copy(alpha = 0.3f))
                        ) {
                            Text(
                                text = "v4.1 Pro",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                color = ObsidianColors.AccentBlue,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Text(
                        text = "$model · $enabledPlugins/$totalPlugins plugins active",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = ObsidianColors.TextMuted
                    )
                }
            }
            Text(
                text = "内置 Termux 执行内核 + 零残留 Linux/Windows SSH 远程开发已就绪。点击顶部目标胶囊可随时切换本地/远端执行。",
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = ObsidianColors.TextSecondary
            )
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SlashChip("/check 全插件自检", onSelfCheck)
                SlashChip("SSH 远程配置", onOpenSshSettings)
                SlashChip("/plugins 插件中心", onOpenPlugins)
                SlashChip("/logs 诊断日志", onOpenLogs)
            }
        }
    }
}

@Composable
private fun MicroMetaPill(text: String, accent: Boolean, onClick: () -> Unit) {
    Surface(
        color = if (accent) ObsidianColors.AccentGlow else ObsidianColors.SurfaceGlassHighlight,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(
            1.dp,
            if (accent) ObsidianColors.AccentBlue.copy(alpha = 0.35f) else ObsidianColors.BorderHair
        ),
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Text(
            text = text,
            fontFamily = FontFamily.Monospace,
            fontSize = 10.5.sp,
            fontWeight = if (accent) FontWeight.Bold else FontWeight.Normal,
            color = if (accent) ObsidianColors.AccentBlue else ObsidianColors.TextSecondary,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@Composable
private fun SlashChip(label: String, onClick: () -> Unit) {
    Surface(
        color = ObsidianColors.SurfaceElevated,
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(1.dp, ObsidianColors.BorderSpec),
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Text(
            text = label,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            color = ObsidianColors.AccentBlue,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
        )
    }
}

@Composable
private fun ProMessageRow(
    msg: AgentMessage,
    modelName: String,
    onCopyText: (String) -> Unit
) {
    when {
        msg.isCompactedSummary -> {
            Surface(
                color = ObsidianColors.SummaryPurpleBg,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, ObsidianColors.SummaryPurpleInk.copy(alpha = 0.22f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "CONTEXT COMPACTED",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ObsidianColors.SummaryPurpleInk
                    )
                    Text(msg.content, fontSize = 12.5.sp, lineHeight = 18.sp, color = ObsidianColors.SummaryPurpleInk)
                }
            }
        }

        msg.role == Role.TOOL -> {
            var expanded by remember(msg.id) { mutableStateOf(msg.toolName?.startsWith("self_check") == true) }
            val ok = msg.metaExitCode == 0
            val isSsh = msg.toolName?.startsWith("ssh_") == true
            val nodeColor = when {
                !ok -> ObsidianColors.SemanticRed
                isSsh -> ObsidianColors.Cyan
                else -> ObsidianColors.SemanticGreen
            }
            val looksLikeDiff = remember(msg.content) {
                msg.content.contains("\n@@ ") || (msg.content.contains("\n+++ ") && msg.content.contains("\n--- "))
            }

            // Connected Vertical Agentic Execution Trace Node
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.width(12.dp)
                ) {
                    Spacer(Modifier.height(10.dp))
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(nodeColor)
                    )
                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .height(if (expanded) 44.dp else 18.dp)
                            .background(ObsidianColors.BorderSpec)
                    )
                }

                Surface(
                    color = ObsidianColors.SurfaceCard,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, ObsidianColors.BorderHair),
                    modifier = Modifier
                        .weight(1f)
                        .clickable { expanded = !expanded }
                ) {
                    val rawToolName = msg.toolName ?: "shell_exec"
                    val descText = msg.toolDescription?.takeIf { it.isNotBlank() }
                    val descUnits = descText?.let { visualDisplayUnits(it) } ?: 0
                    // Progressive element omission for long descriptions on narrow mobile screens:
                    // - Short (<=16 units, ~8 CJK): description + short tool tag + duration pill + chevron
                    // - Medium (17..24 units, ~9-12 CJK): description + compact duration/err pill + chevron (omit tool tag)
                    // - Long (>24 units, ~13-15+ CJK): full-width description + chevron only (keep tiny ! badge on failure)
                    val showToolTag = descText == null || descUnits <= 16
                    val showDurationPill = descText == null || descUnits <= 24

                    Column(modifier = Modifier.padding(horizontal = 11.dp, vertical = 9.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    text = descText ?: rawToolName,
                                    fontFamily = if (descText != null) FontFamily.Default else FontFamily.Monospace,
                                    fontSize = if (descText != null) 13.sp else 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = ObsidianColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (showToolTag && descText != null) {
                                    Surface(
                                        color = if (isSsh) ObsidianColors.CyanBg else ObsidianColors.SurfaceElevated,
                                        shape = RoundedCornerShape(5.dp),
                                        border = BorderStroke(
                                            0.5.dp,
                                            if (isSsh) ObsidianColors.Cyan.copy(alpha = 0.25f) else ObsidianColors.BorderHair
                                        )
                                    ) {
                                        Text(
                                            text = shortToolLabel(rawToolName),
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 9.5.sp,
                                            color = if (isSsh) ObsidianColors.Cyan else ObsidianColors.TextSecondary,
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                        )
                                    }
                                } else if (descText == null && isSsh) {
                                    Surface(
                                        color = ObsidianColors.CyanBg,
                                        shape = RoundedCornerShape(4.dp)
                                    ) {
                                        Text(
                                            text = "SSH",
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 9.5.sp,
                                            color = ObsidianColors.Cyan,
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                if (showDurationPill) {
                                    Surface(
                                        color = if (ok) ObsidianColors.SemanticGreenBg else ObsidianColors.SemanticRedBg,
                                        shape = RoundedCornerShape(999.dp)
                                    ) {
                                        val pillText = if (descText != null) {
                                            if (ok) "${msg.metaDurationMs ?: 0}ms" else "ERR ${msg.metaExitCode ?: "?"}"
                                        } else {
                                            "${msg.metaExitCode ?: "?"} · ${msg.metaDurationMs ?: 0}ms"
                                        }
                                        Text(
                                            text = pillText,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 10.sp,
                                            color = if (ok) ObsidianColors.SemanticGreen else ObsidianColors.SemanticRed,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                        )
                                    }
                                } else if (!ok) {
                                    Surface(
                                        color = ObsidianColors.SemanticRedBg,
                                        shape = RoundedCornerShape(999.dp)
                                    ) {
                                        Text(
                                            text = "!",
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = ObsidianColors.SemanticRed,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                                Text(
                                    text = if (expanded) "▴" else "▾",
                                    fontSize = 11.sp,
                                    color = ObsidianColors.TextMuted
                                )
                            }
                        }

                        if (expanded) {
                            Spacer(Modifier.height(7.dp))
                            // Full metadata bar revealed on expand (always shows omitted tool name, target, exit code & duration)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = rawToolName,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.sp,
                                        color = if (isSsh) ObsidianColors.Cyan else ObsidianColors.TextSecondary
                                    )
                                    if (isSsh) {
                                        Text(
                                            text = "SSH",
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 9.5.sp,
                                            color = ObsidianColors.Cyan
                                        )
                                    }
                                }
                                Text(
                                    text = "exit ${msg.metaExitCode ?: "?"} · ${msg.metaDurationMs ?: 0}ms",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.5.sp,
                                    color = if (ok) ObsidianColors.SemanticGreen else ObsidianColors.SemanticRed
                                )
                            }
                            Surface(
                                color = ObsidianColors.SurfaceCode,
                                shape = RoundedCornerShape(9.dp),
                                border = BorderStroke(1.dp, ObsidianColors.BorderHair),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column {
                                    DiffOrCodeLines(code = msg.content, isDiff = looksLikeDiff)
                                    HorizontalDivider(color = ObsidianColors.BorderHair)
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 10.dp, vertical = 4.dp),
                                        horizontalArrangement = Arrangement.End
                                    ) {
                                        Text(
                                            text = "复制输出",
                                            fontSize = 11.sp,
                                            color = ObsidianColors.AccentBlue,
                                            modifier = Modifier
                                                .clickable { onCopyText(msg.content) }
                                                .padding(vertical = 2.dp, horizontal = 4.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        msg.role == Role.USER -> {
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp))
                        .background(
                            Brush.linearGradient(
                                colors = listOf(ObsidianColors.UserBubbleStart, ObsidianColors.UserBubbleEnd)
                            )
                        )
                        .border(
                            1.dp,
                            ObsidianColors.AccentBlue.copy(alpha = 0.28f),
                            RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp)
                        )
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Text(
                        text = msg.content,
                        fontSize = 14.sp,
                        lineHeight = 20.5.sp,
                        color = ObsidianColors.TextPrimary
                    )
                }
            }
        }

        else -> {
            // Borderless Editorial AI Response + Compact Planned Tool Trace
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (msg.content.isNotBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(ObsidianColors.AccentBlue)
                        )
                        Text(
                            text = "AgentDroid",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = ObsidianColors.TextSecondary
                        )
                        Text(
                            text = "· $modelName",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.5.sp,
                            color = ObsidianColors.TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    MarkdownMessageContent(
                        text = FollowUpSuggestionEngine.stripSuggestionsTag(msg.content),
                        onCopyCode = onCopyText,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (msg.toolCalls.isNotEmpty()) {
                    msg.toolCalls.forEach { tc ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(ObsidianColors.SummaryPurpleInk)
                            )
                            Surface(
                                color = ObsidianColors.SurfaceCard,
                                shape = RoundedCornerShape(9.dp),
                                border = BorderStroke(1.dp, ObsidianColors.BorderHair),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    text = "→ ${tc.name}(${tc.argumentsJson.take(72)})",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    color = ObsidianColors.AccentBlue,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TerminalTabContent(
    workspacePath: String,
    sshConfig: SshConfig,
    sshdStatus: SshdServerStatus,
    bootstrapStatus: TermuxBootstrapStatus = TermuxBootstrapStatus(),
    onInstallBootstrap: (String?) -> Unit = {},
    onUninstallBootstrap: () -> Unit = {},
    onSwitchAptMirror: (String) -> Unit = {},
    onToggleSshd: (Boolean) -> Unit,
    onOpenSshdConfig: () -> Unit,
    useRemote: Boolean,
    onSetUseRemote: (Boolean) -> Unit,
    history: List<TerminalEntry>,
    onRunCommand: (String, Boolean) -> Unit,
    onClear: () -> Unit,
    onCopyText: (String) -> Unit
) {
    var cmdInput by remember { mutableStateOf("") }
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(ObsidianColors.SurfaceCard)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TargetSegmentPill(
                label = "LOCAL · Termux",
                selected = !useRemote,
                activeColor = ObsidianColors.SemanticGreen,
                onClick = { onSetUseRemote(false) }
            )
            TargetSegmentPill(
                label = if (sshConfig.isConfigured) "SSH · ${sshConfig.host}" else "SSH · 配置",
                selected = useRemote && sshConfig.isConfigured,
                activeColor = ObsidianColors.Cyan,
                onClick = { onSetUseRemote(true) }
            )
            SlashChip("uname -a") { onRunCommand("uname -a", useRemote && sshConfig.isConfigured) }
            SlashChip("pwd") { onRunCommand("pwd", useRemote && sshConfig.isConfigured) }
            SlashChip("ls -la") { onRunCommand("ls -la", useRemote && sshConfig.isConfigured) }
            SlashChip("清空") { onClear() }
        }
        HorizontalDivider(color = ObsidianColors.BorderHair)

        // Embedded Termux/Dropbear SSHD Background Daemon Control Card
        Surface(
            color = ObsidianColors.SurfaceCard,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(
                1.dp,
                if (sshdStatus.running) ObsidianColors.Cyan.copy(alpha = 0.4f) else ObsidianColors.BorderHair
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(if (sshdStatus.running) ObsidianColors.Cyan else ObsidianColors.TextMuted)
                        )
                        Column {
                            Text(
                                text = if (sshdStatus.running) "Termux SSHD + SFTP 后台保活运行中" else "Termux SSHD + SFTP 服务端（已停止）",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = ObsidianColors.TextPrimary
                            )
                            Text(
                                text = if (sshdStatus.running) "已挂前台保活 + WakeLock · 支持 SSH / SFTP / SCP" else "开启后可从电脑 SSH / SFTP 远程连入本机工作区",
                                fontSize = 10.5.sp,
                                color = ObsidianColors.TextSecondary
                            )
                        }
                    }
                    Switch(
                        checked = sshdStatus.running,
                        onCheckedChange = onToggleSshd,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = ObsidianColors.OnAccent,
                            checkedTrackColor = ObsidianColors.Cyan
                        )
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        color = ObsidianColors.SurfaceCode,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, ObsidianColors.BorderHair),
                        modifier = Modifier
                            .weight(1f)
                            .clickable { onCopyText(sshdStatus.connectCommand) }
                    ) {
                        Text(
                            text = sshdStatus.connectCommand,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.5.sp,
                            color = if (sshdStatus.running) ObsidianColors.Cyan else ObsidianColors.TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    SlashChip("SFTP") { onCopyText(sshdStatus.sftpCommand) }
                    Spacer(Modifier.width(6.dp))
                    SlashChip("配置", onOpenSshdConfig)
                }
                if (!sshdStatus.lastError.isNullOrBlank()) {
                    Text(
                        text = sshdStatus.lastError,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.5.sp,
                        color = ObsidianColors.SemanticRed
                    )
                }
            }
        }

        // Warp-Style Command Blocks
                TermuxBootstrapCard(
            status = bootstrapStatus,
            onInstall = onInstallBootstrap,
            onUninstall = onUninstallBootstrap,
            onSwitchMirror = onSwitchAptMirror
        )
        // Quick 1-tap Terminal Command Chips + History Recall
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (history.isNotEmpty()) {
                SlashChip("↑ 上一条") {
                    cmdInput = history.last().command.removePrefix("[SSH] ")
                }
            }
            if (!useRemote && bootstrapStatus.installed) {
                SlashChip("pkg update") { onRunCommand("pkg update -y", false) }
                SlashChip("装 python+git") { onRunCommand("pkg install -y python git curl", false) }
                SlashChip("已装包") { onRunCommand("pkg list-installed | head -n 30", false) }
            }
            SlashChip("环境自检") { onRunCommand("echo SHELL=\$SHELL PREFIX=\$PREFIX; command -v bash pkg apt python git curl || true; uname -a", useRemote) }
            SlashChip("ls -la") { onRunCommand("ls -la", useRemote) }
        }
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(ObsidianColors.BgDeep),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                Text(
                    text = if (useRemote && sshConfig.isConfigured) {
                        "SSH ZERO-FOOTPRINT · ${sshConfig.username}@${sshConfig.host}:${sshConfig.port}"
                    } else {
                        "EMBEDDED TERMUX · $workspacePath"
                    },
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.5.sp,
                    color = ObsidianColors.TextMuted,
                    modifier = Modifier.padding(horizontal = 2.dp)
                )
            }
            if (history.isEmpty()) {
                item {
                    Surface(
                        color = ObsidianColors.SurfaceCard,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, ObsidianColors.BorderHair),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "输入任意 Shell 命令，或点按上方快捷命令。每条命令将以独立的 Warp 风格执行块呈现（点击可复制输出）。",
                            fontSize = 12.5.sp,
                            color = ObsidianColors.TextSecondary,
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                }
            }
            items(history) { item ->
                val ok = item.exitCode == 0
                val isSsh = item.command.startsWith("[SSH]")
                Surface(
                    color = ObsidianColors.SurfaceCard,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(
                        1.dp,
                        if (ok) ObsidianColors.BorderHair else ObsidianColors.SemanticRed.copy(alpha = 0.3f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onCopyText(item.output) }
                ) {
                    Column {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(ObsidianColors.SurfaceElevated)
                                .padding(horizontal = 11.dp, vertical = 7.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "$ ${item.command}",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isSsh) ObsidianColors.Cyan else ObsidianColors.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(Modifier.width(8.dp))
                            Surface(
                                color = if (ok) ObsidianColors.SemanticGreenBg else ObsidianColors.SemanticRedBg,
                                shape = RoundedCornerShape(999.dp)
                            ) {
                                Text(
                                    text = "${item.exitCode} · ${item.durationMs}ms",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    color = if (ok) ObsidianColors.SemanticGreen else ObsidianColors.SemanticRed,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                )
                            }
                        }
                        Text(
                            text = item.output.ifBlank { "(no output)" },
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.5.sp,
                            lineHeight = 16.5.sp,
                            color = if (item.output.isBlank()) ObsidianColors.TextMuted else ObsidianColors.TextPrimary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(ObsidianColors.SurfaceCode)
                                .padding(horizontal = 11.dp, vertical = if (item.output.isBlank()) 7.dp else 11.dp)
                        )
                    }
                }
            }
        }

        // Floating Terminal Command Input
        Surface(
            color = ObsidianColors.SurfaceGlass,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, ObsidianColors.BorderSpec),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = if (useRemote && sshConfig.isConfigured) "ssh>" else "$",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    color = if (useRemote && sshConfig.isConfigured) ObsidianColors.Cyan else ObsidianColors.SemanticGreen
                )
                Box(modifier = Modifier.weight(1f)) {
                    if (cmdInput.isEmpty()) {
                        Text(
                            text = "输入 Shell 命令直接执行...",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.5.sp,
                            color = ObsidianColors.TextMuted
                        )
                    }
                    BasicTextField(
                        value = cmdInput,
                        onValueChange = { cmdInput = it },
                        singleLine = true,
                        textStyle = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            color = ObsidianColors.TextPrimary
                        ),
                        cursorBrush = SolidColor(ObsidianColors.AccentBlue),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Surface(
                    color = ObsidianColors.AccentBlue,
                    shape = RoundedCornerShape(9.dp),
                    modifier = Modifier.clickable {
                        val c = cmdInput.trim()
                        if (c.isNotEmpty()) {
                            cmdInput = ""
                            onRunCommand(c, useRemote && sshConfig.isConfigured)
                        }
                    }
                ) {
                    Text(
                        text = "Run",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ObsidianColors.OnAccent,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun TargetSegmentPill(
    label: String,
    selected: Boolean,
    activeColor: Color,
    onClick: () -> Unit
) {
    Surface(
        color = if (selected) activeColor.copy(alpha = 0.14f) else ObsidianColors.SurfaceElevated,
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(1.dp, if (selected) activeColor.copy(alpha = 0.45f) else ObsidianColors.BorderHair),
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(if (selected) activeColor else ObsidianColors.TextMuted)
            )
            Text(
                text = label,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                color = if (selected) activeColor else ObsidianColors.TextSecondary
            )
        }
    }
}

@Composable
private fun WorkspaceTabContent(
    workspacePath: String,
    onCopyText: (String) -> Unit
) {
    var refreshTick by remember { mutableStateOf(0) }
    var selectedFile by remember { mutableStateOf<File?>(null) }

    val files = remember(workspacePath, refreshTick) {
        val root = File(workspacePath).apply { mkdirs() }
        root.walkTopDown()
            .onEnter { it.name !in setOf("node_modules", ".git", "build", "dist", "__pycache__") }
            .filter { it.isFile }
            .take(120)
            .toList()
            .sortedBy { it.absolutePath }
    }

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Workspace", fontWeight = FontWeight.SemiBold, fontSize = 15.5.sp, color = ObsidianColors.TextPrimary)
                    Surface(
                        color = ObsidianColors.SurfaceElevated,
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(1.dp, ObsidianColors.BorderHair)
                    ) {
                        Text(
                            text = "${files.size} files",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.5.sp,
                            color = ObsidianColors.TextSecondary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
                Text(
                    text = workspacePath,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.5.sp,
                    color = ObsidianColors.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = { refreshTick++ }) {
                Icon(Icons.Default.Refresh, contentDescription = "Refresh", tint = ObsidianColors.AccentBlue)
            }
        }
        Spacer(Modifier.height(10.dp))
        if (files.isEmpty()) {
            Surface(
                color = ObsidianColors.SurfaceCard,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, ObsidianColors.BorderHair),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "本地工作区目前为空。你可以在 Agent 或 Terminal 中创建/拉取代码，或通过 SSH 远程插件直接零残留读取远端项目。",
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    color = ObsidianColors.TextSecondary,
                    modifier = Modifier.padding(16.dp)
                )
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                items(files, key = { it.absolutePath }) { f ->
                    val rel = f.absolutePath.removePrefix(workspacePath).trimStart('/')
                    val ext = f.extension.uppercase().ifEmpty { "TXT" }.take(4)
                    val sizeLabel = if (f.length() >= 1024) "${f.length() / 1024} KB" else "${f.length()} B"
                    Surface(
                        color = ObsidianColors.SurfaceCard,
                        shape = RoundedCornerShape(11.dp),
                        border = BorderStroke(1.dp, ObsidianColors.BorderHair),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { selectedFile = f }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                color = ObsidianColors.SurfaceElevated,
                                shape = RoundedCornerShape(6.dp),
                                border = BorderStroke(1.dp, ObsidianColors.BorderHair)
                            ) {
                                Text(
                                    text = ext,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 9.5.sp,
                                    color = ObsidianColors.AccentBlue,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                                )
                            }
                            Text(
                                text = rel,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.5.sp,
                                color = ObsidianColors.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = sizeLabel,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.5.sp,
                                color = ObsidianColors.TextMuted
                            )
                        }
                    }
                }
            }
        }
    }

    selectedFile?.let { file ->
        val preview = remember(file) {
            runCatching {
                file.readLines().take(200).mapIndexed { i, l -> "${i + 1}: $l" }.joinToString("\n")
            }.getOrElse { "无法读取文件: ${it.message}" }
        }
        AlertDialog(
            onDismissRequest = { selectedFile = null },
            containerColor = ObsidianColors.SurfaceCard,
            title = { Text(file.name, fontFamily = FontFamily.Monospace, fontSize = 14.sp) },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Text(preview, fontFamily = FontFamily.Monospace, fontSize = 11.5.sp, lineHeight = 16.sp)
                }
            },
            confirmButton = {
                TextButton(onClick = { onCopyText(preview); selectedFile = null }) { Text("复制") }
            },
            dismissButton = {
                TextButton(onClick = { selectedFile = null }) { Text("关闭") }
            }
        )
    }
}

@Composable
private fun PluginsTabContent(
    plugins: List<PluginState>,
    skills: List<AgentSkill> = emptyList(),
    isRunning: Boolean,
    onToggle: (String, Boolean) -> Unit,
    onDeleteCustomPlugin: (String) -> Unit = {},
    onToggleSkill: (String, Boolean) -> Unit = { _, _ -> },
    onToggleSkillAutoInject: (String, Boolean) -> Unit = { _, _ -> },
    onSaveSkill: (String?, String, String, String, SkillCategory, Boolean, Boolean) -> Unit = { _, _, _, _, _, _, _ -> },
    onResetSkill: (String) -> Unit = {},
    onDeleteSkill: (String) -> Unit = {},
    onUseSkillInChat: (AgentSkill) -> Unit = {},
    onRunAllSelfCheck: () -> Unit
) {
    var selectedSubTab by remember { mutableStateOf(0) } // 0 = Plugins, 1 = Skills
    var editingSkill by remember { mutableStateOf<AgentSkill?>(null) }
    var creatingNewSkill by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize()) {
        // Dual Segmented Switch: Plugins | Skills Library
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 8.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(ObsidianColors.SurfaceCard)
                .border(1.dp, ObsidianColors.BorderHair, RoundedCornerShape(12.dp))
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            listOf(
                0 to "插件 (${plugins.count { it.enabled }}/${plugins.size})",
                1 to "Skills 技能库 (${skills.count { it.enabled }}/${skills.size})"
            ).forEach { (idx, label) ->
                val active = selectedSubTab == idx
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(9.dp))
                        .background(if (active) ObsidianColors.AccentGlow else Color.Transparent)
                        .border(
                            1.dp,
                            if (active) ObsidianColors.AccentBlue.copy(alpha = 0.35f) else Color.Transparent,
                            RoundedCornerShape(9.dp)
                        )
                        .clickable { selectedSubTab = idx }
                        .padding(vertical = 7.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        fontSize = 12.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (active) ObsidianColors.AccentBlue else ObsidianColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        if (selectedSubTab == 1) {
            SkillsLibrarySubTab(
                skills = skills,
                onToggleSkill = onToggleSkill,
                onOpenSkill = { editingSkill = it },
                onCreateNew = { creatingNewSkill = true },
                onUseInChat = onUseSkillInChat
            )
        } else {
    val grouped = plugins.groupBy { it.descriptor.category }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Surface(
                color = ObsidianColors.SurfaceCard,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, ObsidianColors.AccentBlue.copy(alpha = 0.28f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("Plugin Registry", fontWeight = FontWeight.SemiBold, fontSize = 15.5.sp, color = ObsidianColors.TextPrimary)
                        Text(
                            text = "${plugins.count { it.enabled }} / ${plugins.size} active · Everything Is Plugin",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = ObsidianColors.TextSecondary
                        )
                    }
                    Button(
                        onClick = onRunAllSelfCheck,
                        enabled = !isRunning,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ObsidianColors.AccentBlue,
                            contentColor = ObsidianColors.OnAccent
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text("全插件自检", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        for (cat in PluginCategory.entries) {
            val list = grouped[cat].orEmpty()
            if (list.isEmpty()) continue
            item {
                Text(
                    text = cat.label.uppercase(),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ObsidianColors.TextMuted,
                    modifier = Modifier.padding(top = 6.dp, start = 4.dp)
                )
            }
            items(list, key = { it.descriptor.id }) { p ->
                val isSshPlugin = p.descriptor.id.contains("ssh", ignoreCase = true)
                Surface(
                    color = ObsidianColors.SurfaceCard,
                    shape = RoundedCornerShape(13.dp),
                    border = BorderStroke(
                        1.dp,
                        if (p.enabled) ObsidianColors.BorderSpec else ObsidianColors.BorderHair
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(13.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                                ) {
                                    val dotColor = when (p.lastProbeStatus) {
                                        CheckStatus.PASS -> ObsidianColors.SemanticGreen
                                        CheckStatus.WARN -> ObsidianColors.SemanticAmber
                                        CheckStatus.FAIL -> ObsidianColors.SemanticRed
                                        null -> if (p.enabled) (if (isSshPlugin) ObsidianColors.Cyan else ObsidianColors.AccentBlue) else ObsidianColors.TextMuted
                                    }
                                    Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(dotColor))
                                    Text(
                                        text = p.descriptor.name,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 13.5.sp,
                                        color = ObsidianColors.TextPrimary
                                    )
                                    if (p.descriptor.isCore) {
                                        Surface(
                                            color = ObsidianColors.AccentGlow,
                                            shape = RoundedCornerShape(4.dp)
                                        ) {
                                            Text(
                                                text = "CORE",
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 9.5.sp,
                                                color = ObsidianColors.AccentBlue,
                                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                            )
                                        }
                                    }
                                    if (p.descriptor.id.startsWith("custom.")) {
                                        Surface(
                                            color = ObsidianColors.SummaryPurpleBg,
                                            shape = RoundedCornerShape(4.dp)
                                        ) {
                                            Text(
                                                text = "CUSTOM",
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 9.5.sp,
                                                color = ObsidianColors.SummaryPurpleInk,
                                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                            )
                                        }
                                        Text(
                                            text = "删除",
                                            fontSize = 10.sp,
                                            color = ObsidianColors.SemanticRed,
                                            modifier = Modifier
                                                .clickable { onDeleteCustomPlugin(p.descriptor.id) }
                                                .padding(horizontal = 4.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                                Text(p.descriptor.description, fontSize = 12.sp, color = ObsidianColors.TextSecondary)
                            }
                            Switch(
                                checked = p.enabled,
                                enabled = !p.descriptor.isCore,
                                onCheckedChange = { onToggle(p.descriptor.id, it) },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = ObsidianColors.OnAccent,
                                    checkedTrackColor = if (isSshPlugin) ObsidianColors.Cyan else ObsidianColors.AccentBlue
                                )
                            )
                        }
                        if (p.toolNames.isNotEmpty()) {
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                p.toolNames.forEach { tool ->
                                    Surface(
                                        color = ObsidianColors.SurfaceElevated,
                                        shape = RoundedCornerShape(6.dp),
                                        border = BorderStroke(1.dp, ObsidianColors.BorderHair)
                                    ) {
                                        Text(
                                            text = tool,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 10.5.sp,
                                            color = if (isSshPlugin) ObsidianColors.Cyan else ObsidianColors.AccentBlue,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                        )
                                    }
                                }
                            }
                        }
                        if (!p.lastProbeDetail.isNullOrBlank()) {
                            Text(
                                text = "[${p.lastProbeStatus?.name}] ${p.lastProbeDetail} (${p.lastProbeMs ?: 0}ms)",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.5.sp,
                                color = ObsidianColors.TextMuted
                            )
                        }
                    }
                }
            }
        }
    }
        }
    }

    if (creatingNewSkill || editingSkill != null) {
        SkillConfigDialog(
            initial = editingSkill,
            onDismiss = {
                creatingNewSkill = false
                editingSkill = null
            },
            onSave = { id, name, desc, content, cat, enabled, autoInject ->
                onSaveSkill(id, name, desc, content, cat, enabled, autoInject)
                creatingNewSkill = false
                editingSkill = null
            },
            onReset = { id ->
                onResetSkill(id)
                editingSkill = null
            },
            onDelete = { id ->
                onDeleteSkill(id)
                editingSkill = null
            },
            onUseInChat = { sk ->
                editingSkill = null
                onUseSkillInChat(sk)
            }
        )
    }
}


@Composable
private fun ContextDetailDialog(
    stats: ContextStats,
    onCompact: () -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit
) {
    val pct = (stats.usageRatio * 100).toInt().coerceIn(0, 100)
    val totalSafe = stats.estimatedTokens.coerceAtLeast(1).toFloat()
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ObsidianColors.SurfaceCard,
        title = { Text("上下文预算仪表盘", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "当前估算：${stats.estimatedTokens} / ${stats.maxContextTokens} tokens ($pct%)",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.5.sp,
                    color = ObsidianColors.TextPrimary
                )
                LinearProgressIndicator(
                    progress = { stats.usageRatio.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(5.dp),
                    color = ObsidianColors.AccentBlue,
                    trackColor = ObsidianColors.SurfaceElevated
                )
                // 4-part segmented token breakdown card
                Surface(
                    color = ObsidianColors.SurfaceElevated,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, ObsidianColors.BorderHair),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ContextBreakdownRow(
                            dotColor = ObsidianColors.Cyan,
                            label = "Skills & 工具指导 (${stats.activeSkillsCount} 启用)",
                            tokens = stats.skillsTokens,
                            pct = ((stats.skillsTokens / totalSafe) * 100).toInt()
                        )
                        ContextBreakdownRow(
                            dotColor = ObsidianColors.SummaryPurpleInk,
                            label = "工具 Schema (${stats.activeToolsCount} 工具)",
                            tokens = stats.toolSchemaTokens,
                            pct = ((stats.toolSchemaTokens / totalSafe) * 100).toInt()
                        )
                        ContextBreakdownRow(
                            dotColor = ObsidianColors.SemanticGreen,
                            label = "系统提示词 (System)",
                            tokens = stats.systemPromptTokens,
                            pct = ((stats.systemPromptTokens / totalSafe) * 100).toInt()
                        )
                        ContextBreakdownRow(
                            dotColor = ObsidianColors.AccentBlue,
                            label = "对话与工具输出 (${stats.messageCount} 条)",
                            tokens = stats.dialogueTokens,
                            pct = ((stats.dialogueTokens / totalSafe) * 100).toInt()
                        )
                    }
                }
                Text(
                    text = "累计压缩次数：${stats.compactionCount}",
                    fontSize = 11.5.sp,
                    color = ObsidianColors.TextMuted
                )
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = onCompact) { Text("立即压缩") }
                TextButton(onClick = onReset) { Text("新会话") }
                TextButton(onClick = onDismiss) { Text("关闭") }
            }
        }
    )
}

@Composable
private fun ContextBreakdownRow(
    dotColor: Color,
    label: String,
    tokens: Int,
    pct: Int
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.weight(1f)
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Text(
                text = label,
                fontSize = 11.5.sp,
                color = ObsidianColors.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Text(
            text = "$tokens tok ($pct%)",
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            color = ObsidianColors.TextPrimary
        )
    }
}

@Composable
private fun DiagnosticLogDialog(
    events: List<DiagEvent>,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ObsidianColors.SurfaceCard,
        title = { Text("精确诊断日志 (${events.size} 条 · 已脱敏)", fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (events.isEmpty()) {
                    Text("暂无日志记录", fontSize = 12.sp, color = ObsidianColors.TextSecondary)
                } else {
                    for (ev in events.takeLast(60).reversed()) {
                        val color = when (ev.level) {
                            "ERROR" -> ObsidianColors.SemanticRed
                            "WARN" -> ObsidianColors.SemanticAmber
                            else -> ObsidianColors.TextSecondary
                        }
                        val metaStr = if (ev.meta.isEmpty()) "" else " | " + ev.meta.entries.joinToString(", ") { "${it.key}=${it.value}" }
                        Text(
                            text = "[${ev.level}][${ev.tag}] ${ev.message}$metaStr",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 14.5.sp,
                            color = color
                        )
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onCopy) { Text("复制全文") }
                TextButton(onClick = onShare) { Text("分享") }
                TextButton(onClick = onDismiss) { Text("关闭") }
            }
        },
        dismissButton = {
            TextButton(onClick = onClear) { Text("清空") }
        }
    )
}

@Composable
private fun SettingsDialog(
    initial: LlmConfig,
    initialSsh: SshConfig,
    currentTheme: AppThemeId = AppThemeId.OBSIDIAN_NIGHT,
    onSelectTheme: (AppThemeId) -> Unit = {},
    initialTab: Int = 0,
    onDismiss: () -> Unit,
    onSave: (LlmConfig, SshConfig) -> Unit
) {
    var tab by remember { mutableStateOf(initialTab) }
    var protocol by remember { mutableStateOf(initial.protocol) }
    var baseUrl by remember { mutableStateOf(initial.baseUrl) }
    var apiKey by remember { mutableStateOf(initial.apiKey) }
    var model by remember { mutableStateOf(initial.model) }
    var maxTokens by remember { mutableStateOf(initial.maxContextTokens.toString()) }
    var workspace by remember { mutableStateOf(initial.termuxWorkspace) }

    var sshHost by remember { mutableStateOf(initialSsh.host) }
    var sshPort by remember { mutableStateOf(initialSsh.port.toString()) }
    var sshUser by remember { mutableStateOf(initialSsh.username) }
    var sshAuth by remember { mutableStateOf(initialSsh.authType) }
    var sshPass by remember { mutableStateOf(initialSsh.password) }
    var sshKey by remember { mutableStateOf(initialSsh.privateKeyPem) }
    var sshOs by remember { mutableStateOf(initialSsh.osHint) }
    var sshCwd by remember { mutableStateOf(initialSsh.defaultCwd) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ObsidianColors.SurfaceCard,
        title = { Text("设置 · 模型 / SSH / 主题", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = tab == 0, onClick = { tab = 0 }, label = { Text("LLM", fontSize = 12.sp) })
                    FilterChip(selected = tab == 1, onClick = { tab = 1 }, label = { Text("SSH 远程", fontSize = 12.sp) })
                    FilterChip(selected = tab == 2, onClick = { tab = 2 }, label = { Text("外观主题", fontSize = 12.sp) })
                }
                if (tab == 0) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = protocol == LlmProtocol.OPENAI_COMPAT,
                            onClick = {
                                protocol = LlmProtocol.OPENAI_COMPAT
                                if (baseUrl.contains("anthropic")) baseUrl = "https://api.openai.com/v1"
                            },
                            label = { Text("OpenAI 兼容") }
                        )
                        FilterChip(
                            selected = protocol == LlmProtocol.ANTHROPIC_COMPAT,
                            onClick = {
                                protocol = LlmProtocol.ANTHROPIC_COMPAT
                                if (baseUrl.contains("openai")) baseUrl = "https://api.anthropic.com/v1"
                            },
                            label = { Text("Anthropic 兼容") }
                        )
                    }
                    OutlinedTextField(value = baseUrl, onValueChange = { baseUrl = it }, label = { Text("Base URL") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = apiKey, onValueChange = { apiKey = it }, label = { Text("API Key") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = model, onValueChange = { model = it }, label = { Text("Model") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = maxTokens, onValueChange = { maxTokens = it.filter(Char::isDigit) }, label = { Text("Max Context Tokens") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = workspace, onValueChange = { workspace = it }, label = { Text("本地 Workspace 路径") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                } else if (tab == 1) {
                    Text("零残留模式：不在远端落文件或启动 Server，Linux 走 sh -s Stdin，Windows 走 PowerShell UTF-16LE Base64。", fontSize = 11.5.sp, color = ObsidianColors.TextSecondary)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(selected = sshOs == RemoteOsHint.AUTO, onClick = { sshOs = RemoteOsHint.AUTO }, label = { Text("Auto") })
                        FilterChip(selected = sshOs == RemoteOsHint.LINUX, onClick = { sshOs = RemoteOsHint.LINUX }, label = { Text("Linux") })
                        FilterChip(selected = sshOs == RemoteOsHint.WINDOWS, onClick = { sshOs = RemoteOsHint.WINDOWS }, label = { Text("Windows") })
                    }
                    OutlinedTextField(value = sshHost, onValueChange = { sshHost = it }, label = { Text("Host / IP") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(value = sshUser, onValueChange = { sshUser = it }, label = { Text("Username") }, singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(value = sshPort, onValueChange = { sshPort = it.filter(Char::isDigit) }, label = { Text("Port") }, singleLine = true, modifier = Modifier.width(88.dp))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = sshAuth == SshAuthType.PASSWORD, onClick = { sshAuth = SshAuthType.PASSWORD }, label = { Text("密码") })
                        FilterChip(selected = sshAuth == SshAuthType.PRIVATE_KEY, onClick = { sshAuth = SshAuthType.PRIVATE_KEY }, label = { Text("SSH 私钥") })
                    }
                    if (sshAuth == SshAuthType.PASSWORD) {
                        OutlinedTextField(value = sshPass, onValueChange = { sshPass = it }, label = { Text("Password") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                    } else {
                        OutlinedTextField(value = sshKey, onValueChange = { sshKey = it }, label = { Text("Private Key PEM") }, maxLines = 4, modifier = Modifier.fillMaxWidth())
                    }
                    OutlinedTextField(value = sshCwd, onValueChange = { sshCwd = it }, label = { Text("默认远端目录 (可选)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                } else {
                    Text(
                        "点击任意主题即可实时预览并自动保存（含 2 套亮色、3 套暖色与 1 套暗夜）。",
                        fontSize = 11.5.sp,
                        color = ObsidianColors.TextSecondary
                    )
                    ThemeToneGroup.entries.forEach { group ->
                        Text(
                            group.label,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = ObsidianColors.TextSecondary,
                            modifier = Modifier.padding(top = 6.dp, bottom = 2.dp)
                        )
                        AppThemeId.entries.filter { it.group == group }.forEach { item ->
                            val selected = item == currentTheme
                            val p = item.palette
                            Surface(
                                onClick = { onSelectTheme(item) },
                                shape = RoundedCornerShape(12.dp),
                                color = p.surfaceCard,
                                border = BorderStroke(
                                    width = if (selected) 2.dp else 1.dp,
                                    color = if (selected) p.accentBlue else p.borderSubtle
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    // Mini swatch preview: canvas + accent + semantic dots
                                    Box(
                                        modifier = Modifier
                                            .size(36.dp)
                                            .clip(RoundedCornerShape(9.dp))
                                            .background(p.bgDeep)
                                            .border(1.dp, p.borderSubtle, RoundedCornerShape(9.dp)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Box(Modifier.size(8.dp).clip(CircleShape).background(p.accentBlue))
                                            Box(Modifier.size(8.dp).clip(CircleShape).background(p.semanticGreen))
                                            Box(Modifier.size(8.dp).clip(CircleShape).background(p.semanticAmber))
                                        }
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            item.displayName,
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = p.textPrimary
                                        )
                                        Text(
                                            item.subtitle,
                                            fontSize = 11.sp,
                                            color = p.textSecondary
                                        )
                                    }
                                    if (selected) {
                                        Text(
                                            "当前",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = p.onAccent,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(p.accentBlue)
                                                .padding(horizontal = 7.dp, vertical = 3.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(
                    initial.copy(
                        protocol = protocol,
                        baseUrl = baseUrl.trim(),
                        apiKey = apiKey.trim(),
                        model = model.trim(),
                        maxContextTokens = maxTokens.toIntOrNull()?.coerceAtLeast(2048) ?: 32_000,
                        termuxWorkspace = workspace.trim()
                    ),
                    initialSsh.copy(
                        host = sshHost.trim(),
                        port = sshPort.toIntOrNull()?.coerceIn(1, 65535) ?: 22,
                        username = sshUser.trim(),
                        authType = sshAuth,
                        password = sshPass,
                        privateKeyPem = sshKey.trim(),
                        osHint = sshOs,
                        defaultCwd = sshCwd.trim()
                    )
                )
            }) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}


@Composable
private fun ProSessionsDrawerContent(
    sessions: List<SessionMeta>,
    backgroundKeepAlive: Boolean = true,
    isBatteryOptimizationIgnored: Boolean = false,
    onToggleBackgroundKeepAlive: (Boolean) -> Unit = {},
    onRequestBatteryOptimization: () -> Unit = {},
    activeSessionId: String,
    runningSessionIds: Set<String>,
    onSelect: (String) -> Unit,
    onCreate: (SessionIsolationMode) -> Unit,
    onRequestRename: (SessionMeta) -> Unit,
    onDelete: (String) -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }
    val filtered = remember(sessions, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) sessions
        else sessions.filter {
            it.title.lowercase().contains(q) || it.model.lowercase().contains(q) || it.sshHostTag.lowercase().contains(q)
        }
    }

    ModalDrawerSheet(
        drawerContainerColor = ObsidianColors.SurfaceCard,
        drawerContentColor = ObsidianColors.TextPrimary,
        modifier = Modifier.width(304.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Text("Sessions", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = ObsidianColors.TextPrimary)
                    Surface(
                        color = ObsidianColors.SurfaceElevated,
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(1.dp, ObsidianColors.BorderHair)
                    ) {
                        Text(
                            text = "${sessions.size}",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.5.sp,
                            color = ObsidianColors.TextSecondary,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                }
                Text(
                    text = "SQLite WAL",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    color = ObsidianColors.TextMuted
                )
            }

            // Background Suspend Keep-Alive Control Card
            Surface(
                color = if (backgroundKeepAlive) ObsidianColors.SemanticGreenBg else ObsidianColors.SurfaceElevated,
                shape = RoundedCornerShape(11.dp),
                border = BorderStroke(
                    1.dp,
                    if (backgroundKeepAlive) ObsidianColors.SemanticGreen.copy(alpha = 0.35f) else ObsidianColors.BorderHair
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(if (backgroundKeepAlive) ObsidianColors.SemanticGreen else ObsidianColors.TextMuted)
                            )
                            Text(
                                text = "后台挂起保活",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = ObsidianColors.TextPrimary
                            )
                        }
                        Switch(
                            checked = backgroundKeepAlive,
                            onCheckedChange = onToggleBackgroundKeepAlive,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = ObsidianColors.SemanticGreen,
                                checkedTrackColor = ObsidianColors.SemanticGreen.copy(alpha = 0.3f)
                            )
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (isBatteryOptimizationIgnored) "已豁免电池优化 · 不断线" else "建议豁免电池优化防杀后台",
                            fontSize = 10.5.sp,
                            color = ObsidianColors.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (!isBatteryOptimizationIgnored) {
                            Text(
                                text = "去开启",
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = ObsidianColors.AccentBlue,
                                modifier = Modifier
                                    .clickable(onClick = onRequestBatteryOptimization)
                                    .padding(start = 6.dp, top = 2.dp, bottom = 2.dp)
                            )
                        }
                    }
                }
            }

            // Create Shared vs Isolated Sandbox Session Buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    color = ObsidianColors.AccentGlow,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, ObsidianColors.AccentBlue.copy(alpha = 0.35f)),
                    modifier = Modifier
                        .weight(1f)
                        .clickable { onCreate(SessionIsolationMode.SHARED_WORKSPACE) }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, tint = ObsidianColors.AccentBlue, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("共享会话", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = ObsidianColors.AccentBlue)
                    }
                }
                Surface(
                    color = ObsidianColors.SummaryPurpleBg,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, ObsidianColors.SummaryPurpleInk.copy(alpha = 0.3f)),
                    modifier = Modifier
                        .weight(1f)
                        .clickable { onCreate(SessionIsolationMode.ISOLATED_SANDBOX) }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, tint = ObsidianColors.SummaryPurpleInk, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("独立沙盒", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = ObsidianColors.SummaryPurpleInk)
                    }
                }
            }

            // Compact Search Bar
            Surface(
                color = ObsidianColors.BgDeep,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, ObsidianColors.BorderHair),
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(modifier = Modifier.padding(horizontal = 11.dp, vertical = 9.dp)) {
                    if (searchQuery.isEmpty()) {
                        Text("搜索会话标题 / 模型...", fontSize = 12.sp, color = ObsidianColors.TextMuted)
                    }
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        singleLine = true,
                        textStyle = TextStyle(color = ObsidianColors.TextPrimary, fontSize = 12.5.sp),
                        cursorBrush = SolidColor(ObsidianColors.AccentBlue),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            HorizontalDivider(color = ObsidianColors.BorderHair)

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                items(filtered, key = { it.id }) { meta ->
                    val isActive = meta.id == activeSessionId
                    val isRunning = meta.id in runningSessionIds
                    val isSandbox = meta.isolationMode == SessionIsolationMode.ISOLATED_SANDBOX
                    Surface(
                        color = if (isActive) ObsidianColors.SurfaceElevated else ObsidianColors.BgDeep,
                        shape = RoundedCornerShape(11.dp),
                        border = BorderStroke(
                            1.dp,
                            if (isActive) ObsidianColors.AccentBlue.copy(alpha = 0.45f) else ObsidianColors.BorderHair
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(meta.id) }
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 9.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .background(
                                                when {
                                                    isRunning -> ObsidianColors.Cyan
                                                    meta.targetMode == TargetMode.SSH -> ObsidianColors.Cyan.copy(alpha = 0.6f)
                                                    else -> ObsidianColors.SemanticGreen
                                                }
                                            )
                                    )
                                    Text(
                                        text = meta.title,
                                        fontSize = 13.sp,
                                        fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (isActive) ObsidianColors.TextPrimary else ObsidianColors.TextSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                    IconButton(
                                        onClick = { onRequestRename(meta) },
                                        modifier = Modifier.size(26.dp)
                                    ) {
                                        Icon(Icons.Default.Edit, contentDescription = "Rename", tint = ObsidianColors.TextMuted, modifier = Modifier.size(14.dp))
                                    }
                                    IconButton(
                                        onClick = { onDelete(meta.id) },
                                        modifier = Modifier.size(26.dp)
                                    ) {
                                        Icon(Icons.Default.Delete, contentDescription = "Delete", tint = ObsidianColors.TextMuted, modifier = Modifier.size(14.dp))
                                    }
                                }
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (isRunning) {
                                    Text("RUNNING", fontFamily = FontFamily.Monospace, fontSize = 9.5.sp, color = ObsidianColors.Cyan)
                                }
                                if (isSandbox) {
                                    Text("SANDBOX", fontFamily = FontFamily.Monospace, fontSize = 9.5.sp, color = ObsidianColors.SummaryPurpleInk)
                                }
                                Text(
                                    text = "${meta.targetMode.label} · ${meta.messageCount} msgs",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    color = ObsidianColors.TextMuted
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}


@Composable
private fun SshdConfigDialog(
    initial: SshdServerConfig,
    onDismiss: () -> Unit,
    onSave: (SshdServerConfig) -> Unit
) {
    var port by remember { mutableStateOf(initial.port.toString()) }
    var username by remember { mutableStateOf(initial.username) }
    var password by remember { mutableStateOf(initial.password) }
    var authKeys by remember { mutableStateOf(initial.authorizedKeys) }
    var autoStart by remember { mutableStateOf(initial.autoStart) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ObsidianColors.SurfaceCard,
        title = { Text("本机 Termux SSHD 服务端配置", fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 400.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "内置 Dropbear SSHD 守护进程随前台服务 + WakeLock 后台保活，默认工作目录为当前 Agent workspace。",
                    fontSize = 11.5.sp,
                    color = ObsidianColors.TextSecondary
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = username, onValueChange = { username = it }, label = { Text("登录用户名") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(value = port, onValueChange = { port = it.filter(Char::isDigit) }, label = { Text("端口") }, singleLine = true, modifier = Modifier.width(92.dp))
                }
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("登录密码（Keystore 加密存储）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = authKeys,
                    onValueChange = { authKeys = it },
                    label = { Text("authorized_keys 公钥（可选，每行一把）") },
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("启动 App 时自动拉起 SSHD", fontSize = 12.5.sp, color = ObsidianColors.TextPrimary)
                    Switch(checked = autoStart, onCheckedChange = { autoStart = it })
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(
                    initial.copy(
                        port = port.toIntOrNull()?.coerceIn(1025, 65535) ?: 8022,
                        username = username.trim().ifBlank { "agent" },
                        password = password.trim().ifBlank { "agentdroid" },
                        authorizedKeys = authKeys.trim(),
                        autoStart = autoStart
                    )
                )
            }) { Text("保存并应用") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}


private fun visualDisplayUnits(text: String): Int {
    var units = 0
    for (ch in text) {
        units += if (ch.code > 0x7F) 2 else 1
    }
    return units
}

private fun shortToolLabel(toolName: String): String = when {
    toolName == "shell_exec" -> "shell"
    toolName == "file_read" -> "read"
    toolName == "file_write" -> "write"
    toolName == "file_patch" -> "patch"
    toolName == "file_find" -> "find"
    toolName == "code_grep" -> "grep"
    toolName == "symbol_search" -> "sym"
    toolName == "ssh_exec" -> "ssh"
    toolName == "ssh_read_file" -> "sftp·r"
    toolName == "ssh_write_file" -> "sftp·w"
    toolName == "ssh_patch_file" -> "sftp·p"
    toolName == "ssh_list_dir" -> "sftp·ls"
    toolName == "web_fetch" -> "web"
    toolName.startsWith("self_check") -> "check"
    else -> toolName.take(8)
}


@Composable
private fun CompactStatusChip(
    dotColor: Color,
    label: String,
    onClick: () -> Unit
) {
    Surface(
        color = ObsidianColors.SurfaceGlassHighlight,
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(1.dp, ObsidianColors.BorderHair),
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Text(
                text = label,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                color = ObsidianColors.TextSecondary,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun FollowUpSuggestionsCard(
    options: List<FollowUpOption>,
    onSelect: (FollowUpOption) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 2.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(horizontal = 2.dp)
        ) {
            Text(
                text = "✦",
                fontSize = 11.sp,
                color = ObsidianColors.AccentBlue
            )
            Text(
                text = "继续对话 · 轻触快速发送",
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = ObsidianColors.TextMuted
            )
        }
        options.take(3).forEachIndexed { idx, opt ->
            val accent = when (opt.accentIndex % 3) {
                0 -> ObsidianColors.AccentBlue
                1 -> ObsidianColors.Cyan
                else -> ObsidianColors.SemanticGreen
            }
            val badgeBg = when (opt.accentIndex % 3) {
                0 -> ObsidianColors.AccentGlow
                1 -> ObsidianColors.CyanBg
                else -> ObsidianColors.SemanticGreenBg
            }
            Surface(
                color = ObsidianColors.SurfaceCard,
                shape = RoundedCornerShape(13.dp),
                border = BorderStroke(1.dp, accent.copy(alpha = 0.24f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelect(opt) }
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 11.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(22.dp)
                            .clip(RoundedCornerShape(7.dp))
                            .background(badgeBg),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "${idx + 1}",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = accent
                        )
                    }
                    Text(
                        text = opt.label,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = ObsidianColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Surface(
                        color = Color(0x0AFFFFFF),
                        shape = RoundedCornerShape(6.dp),
                        border = BorderStroke(1.dp, ObsidianColors.BorderHair)
                    ) {
                        Text(
                            text = opt.badge,
                            fontSize = 10.sp,
                            color = ObsidianColors.TextSecondary,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Quick send",
                        tint = accent.copy(alpha = 0.85f),
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        }
    }
}


@Composable
private fun SkillsLibrarySubTab(
    skills: List<AgentSkill>,
    onToggleSkill: (String, Boolean) -> Unit,
    onOpenSkill: (AgentSkill) -> Unit,
    onCreateNew: () -> Unit,
    onUseInChat: (AgentSkill) -> Unit
) {
    var selectedCategory by remember { mutableStateOf<SkillCategory?>(null) }
    val filtered = remember(skills, selectedCategory) {
        if (selectedCategory == null) skills else skills.filter { it.category == selectedCategory }
    }
    val enabledCount = skills.count { it.enabled }
    val pinnedCount = skills.count { it.enabled && it.autoInject }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        item {
            Surface(
                color = ObsidianColors.SurfaceCard,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, ObsidianColors.Cyan.copy(alpha = 0.28f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(13.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("Skill Library", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = ObsidianColors.TextPrimary)
                        Text(
                            text = "$enabledCount/${skills.size} 启用 · $pinnedCount 常驻注入 · 支持 lookup_skill",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.5.sp,
                            color = ObsidianColors.TextSecondary
                        )
                    }
                    Button(
                        onClick = onCreateNew,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ObsidianColors.Cyan,
                            contentColor = ObsidianColors.OnAccent
                        ),
                        contentPadding = PaddingValues(horizontal = 11.dp, vertical = 6.dp)
                    ) {
                        Text("+ 新建 Skill", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val cats = listOf<Pair<SkillCategory?, String>>(
                    null to "全部 (${skills.size})",
                    SkillCategory.TOOL_GUIDE to "工具指导",
                    SkillCategory.WORKFLOW to "工程工作流",
                    SkillCategory.CUSTOM to "自定义"
                )
                cats.forEach { (cat, label) ->
                    val active = selectedCategory == cat
                    Surface(
                        color = if (active) ObsidianColors.AccentGlow else ObsidianColors.SurfaceCard,
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(
                            1.dp,
                            if (active) ObsidianColors.AccentBlue.copy(alpha = 0.45f) else ObsidianColors.BorderHair
                        ),
                        modifier = Modifier.clickable { selectedCategory = cat }
                    ) {
                        Text(
                            text = label,
                            fontSize = 11.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (active) ObsidianColors.AccentBlue else ObsidianColors.TextSecondary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
            }
        }

        items(filtered, key = { it.id }) { sk ->
            val catColor = when (sk.category) {
                SkillCategory.TOOL_GUIDE -> ObsidianColors.SemanticGreen
                SkillCategory.WORKFLOW -> ObsidianColors.Cyan
                SkillCategory.CUSTOM -> ObsidianColors.SummaryPurpleInk
            }
            Surface(
                color = ObsidianColors.SurfaceCard,
                shape = RoundedCornerShape(13.dp),
                border = BorderStroke(1.dp, if (sk.enabled) ObsidianColors.BorderSpec else ObsidianColors.BorderHair),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenSkill(sk) }
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(if (sk.enabled) catColor else ObsidianColors.TextMuted)
                                )
                                Text(
                                    text = sk.name,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp,
                                    color = ObsidianColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                Surface(
                                    color = catColor.copy(alpha = 0.14f),
                                    shape = RoundedCornerShape(5.dp)
                                ) {
                                    Text(
                                        text = sk.category.label,
                                        fontSize = 9.5.sp,
                                        color = catColor,
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                    )
                                }
                                if (sk.autoInject) {
                                    Surface(
                                        color = ObsidianColors.AccentGlow,
                                        shape = RoundedCornerShape(5.dp)
                                    ) {
                                        Text(
                                            text = "常驻注入",
                                            fontSize = 9.5.sp,
                                            color = ObsidianColors.AccentBlue,
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                            }
                        }
                        Switch(
                            checked = sk.enabled,
                            onCheckedChange = { onToggleSkill(sk.id, it) },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = ObsidianColors.OnAccent,
                                checkedTrackColor = catColor
                            )
                        )
                    }
                    Text(
                        text = sk.description,
                        fontSize = 11.5.sp,
                        lineHeight = 16.5.sp,
                        color = ObsidianColors.TextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "点击编辑配置与正文",
                            fontSize = 10.5.sp,
                            color = ObsidianColors.TextMuted
                        )
                        if (sk.enabled) {
                            Text(
                                text = "@在对话中使用 →",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = ObsidianColors.AccentBlue,
                                modifier = Modifier
                                    .clickable { onUseInChat(sk) }
                                    .padding(horizontal = 4.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SkillConfigDialog(
    initial: AgentSkill?,
    onDismiss: () -> Unit,
    onSave: (String?, String, String, String, SkillCategory, Boolean, Boolean) -> Unit,
    onReset: (String) -> Unit,
    onDelete: (String) -> Unit,
    onUseInChat: (AgentSkill) -> Unit
) {
    var name by remember(initial) { mutableStateOf(initial?.name ?: "") }
    var description by remember(initial) { mutableStateOf(initial?.description ?: "") }
    var content by remember(initial) { mutableStateOf(initial?.content ?: "") }
    var category by remember(initial) { mutableStateOf(initial?.category ?: SkillCategory.CUSTOM) }
    var enabled by remember(initial) { mutableStateOf(initial?.enabled ?: true) }
    var autoInject by remember(initial) { mutableStateOf(initial?.autoInject ?: false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ObsidianColors.SurfaceCard,
        titleContentColor = ObsidianColors.TextPrimary,
        textContentColor = ObsidianColors.TextSecondary,
        title = {
            Text(
                text = if (initial == null) "新建自定义 Skill" else "配置 Skill · ${initial.name}",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { if (initial?.isBuiltIn != true) name = it },
                    enabled = initial?.isBuiltIn != true,
                    label = { Text("技能名称 (slug)", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("简要描述（展示在 <skills> 目录）", fontSize = 11.sp) },
                    maxLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("启用该技能", fontSize = 12.sp, color = ObsidianColors.TextPrimary)
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("常驻注入 System Prompt", fontSize = 12.sp, color = ObsidianColors.TextPrimary)
                        Text("关闭时仅按需通过 lookup_skill 查阅", fontSize = 10.sp, color = ObsidianColors.TextMuted)
                    }
                    Switch(checked = autoInject, onCheckedChange = { autoInject = it })
                }
                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it },
                    label = { Text("Skill 指导正文 (Markdown)", fontSize = 11.sp) },
                    minLines = 6,
                    maxLines = 12,
                    modifier = Modifier.fillMaxWidth()
                )
                if (initial != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        if (initial.isBuiltIn) {
                            TextButton(onClick = { onReset(initial.id) }) {
                                Text("恢复默认", color = ObsidianColors.SemanticAmber, fontSize = 12.sp)
                            }
                        } else {
                            TextButton(onClick = { onDelete(initial.id) }) {
                                Text("删除技能", color = ObsidianColors.SemanticRed, fontSize = 12.sp)
                            }
                        }
                        if (enabled) {
                            TextButton(onClick = { onUseInChat(initial) }) {
                                Text("@在对话中使用", color = ObsidianColors.Cyan, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(initial?.id, name, description, content, category, enabled, autoInject) },
                colors = ButtonDefaults.buttonColors(containerColor = ObsidianColors.AccentBlue, contentColor = ObsidianColors.OnAccent)
            ) {
                Text("保存", fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = ObsidianColors.TextSecondary)
            }
        }
    )
}


private fun formatElapsedShort(elapsedMs: Long): String {
    val sec = elapsedMs / 1000.0
    return when {
        elapsedMs < 10_000L -> String.format(java.util.Locale.US, "%.1fs", sec)
        elapsedMs < 60_000L -> "${elapsedMs / 1000}s"
        else -> {
            val mins = elapsedMs / 60_000L
            val remSec = (elapsedMs % 60_000L) / 1000L
            "${mins}m ${remSec}s"
        }
    }
}

@Composable
private fun LiveToolTopBanner(
    toolName: String,
    toolDescription: String?,
    elapsedMs: Long,
    onStop: () -> Unit
) {
    val isSsh = toolName.startsWith("ssh_")
    val isStalled = elapsedMs >= 25_000L
    val isSlow = elapsedMs >= 8_000L && !isStalled
    val accent = when {
        isStalled -> ObsidianColors.SemanticRed
        isSlow -> ObsidianColors.SemanticAmber
        isSsh -> ObsidianColors.Cyan
        else -> ObsidianColors.AccentBlue
    }
    val bg = when {
        isStalled -> ObsidianColors.SemanticRedBg
        isSlow -> ObsidianColors.SemanticAmber.copy(alpha = 0.14f)
        isSsh -> ObsidianColors.CyanBg
        else -> ObsidianColors.AccentGlow
    }
    val statusText = when {
        isStalled -> "疑似卡住"
        isSlow -> "耗时较长"
        else -> "执行中"
    }
    val pulseTransition = rememberInfiniteTransition(label = "banner_pulse")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (isStalled) 450 else 750),
            repeatMode = RepeatMode.Reverse
        ),
        label = "banner_alpha"
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(bg)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .alpha(pulseAlpha)
                .clip(CircleShape)
                .background(accent)
        )
        val activeDesc = toolDescription?.takeIf { it.isNotBlank() }
        val activeText = activeDesc ?: shortToolLabel(toolName)
        Text(
            text = activeText,
            fontFamily = if (activeDesc != null) FontFamily.Default else FontFamily.Monospace,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = accent,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = "$statusText · ${formatElapsedShort(elapsedMs)}",
            fontFamily = FontFamily.Monospace,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = accent
        )
        if (isSlow || isStalled) {
            Surface(
                color = ObsidianColors.SemanticRedBg,
                shape = RoundedCornerShape(999.dp),
                border = BorderStroke(1.dp, ObsidianColors.SemanticRed.copy(alpha = 0.5f)),
                modifier = Modifier.clickable(onClick = onStop)
            ) {
                Text(
                    text = "中止",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ObsidianColors.SemanticRed,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                )
            }
        }
    }
}

@Composable
private fun LiveToolExecutionCard(
    toolName: String,
    toolDescription: String?,
    elapsedMs: Long,
    onStop: () -> Unit
) {
    val isSsh = toolName.startsWith("ssh_")
    val isStalled = elapsedMs >= 25_000L
    val isSlow = elapsedMs >= 8_000L && !isStalled
    val accent = when {
        isStalled -> ObsidianColors.SemanticRed
        isSlow -> ObsidianColors.SemanticAmber
        isSsh -> ObsidianColors.Cyan
        else -> ObsidianColors.AccentBlue
    }
    val statusLabel = when {
        isStalled -> "疑似卡住"
        isSlow -> "耗时较长"
        else -> "运行中"
    }
    val pulseTransition = rememberInfiniteTransition(label = "card_pulse")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (isStalled) 450 else 700),
            repeatMode = RepeatMode.Reverse
        ),
        label = "card_alpha"
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Pulsing live timeline node (distinct from static completed green dot)
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.width(12.dp)
        ) {
            Spacer(Modifier.height(10.dp))
            Box(
                modifier = Modifier
                    .size(12.dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = pulseAlpha * 0.35f)),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .alpha(pulseAlpha)
                        .clip(CircleShape)
                        .background(accent)
                )
            }
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(22.dp)
                    .background(accent.copy(alpha = 0.45f))
            )
        }

        Surface(
            color = ObsidianColors.SurfaceCard,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, accent.copy(alpha = 0.42f)),
            modifier = Modifier.weight(1f)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 11.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = toolDescription?.takeIf { it.isNotBlank() } ?: toolName,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = ObsidianColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${shortToolLabel(toolName)} · $statusLabel",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.5.sp,
                            color = accent
                        )
                    }
                    Surface(
                        color = accent.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(1.dp, accent.copy(alpha = 0.32f))
                    ) {
                        Text(
                            text = formatElapsedShort(elapsedMs),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = accent,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                    if (isSlow || isStalled) {
                        Surface(
                            color = ObsidianColors.SemanticRedBg,
                            shape = RoundedCornerShape(999.dp),
                            border = BorderStroke(1.dp, ObsidianColors.SemanticRed.copy(alpha = 0.5f)),
                            modifier = Modifier.clickable(onClick = onStop)
                        ) {
                            Text(
                                text = "中止",
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = ObsidianColors.SemanticRed,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                }
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp),
                    color = accent,
                    trackColor = accent.copy(alpha = 0.12f)
                )
            }
        }
    }
}


@Composable
private fun TermuxBootstrapCard(
    status: TermuxBootstrapStatus,
    onInstall: (String?) -> Unit,
    onUninstall: () -> Unit,
    onSwitchMirror: (String) -> Unit = {}
) {
    var showMirrorDialog by remember { mutableStateOf(false) }
    var customUrl by remember { mutableStateOf("") }
    val accent = when {
        status.installed -> ObsidianColors.SemanticGreen
        status.installing -> ObsidianColors.Cyan
        status.error != null -> ObsidianColors.SemanticRed
        else -> ObsidianColors.AccentBlue
    }
    Surface(
        color = ObsidianColors.SurfaceCard,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.30f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 5.dp)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(accent)
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(
                            text = "Termux pkg / apt 环境 (proot · ${status.arch})",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = ObsidianColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = status.stage,
                            fontSize = 10.5.sp,
                            color = if (status.error != null) ObsidianColors.SemanticRed else ObsidianColors.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (!status.installing && !status.installed) {
                        Text(
                            text = "镜像",
                            fontSize = 10.5.sp,
                            color = ObsidianColors.TextSecondary,
                            modifier = Modifier
                                .clickable { showMirrorDialog = true }
                                .padding(horizontal = 4.dp, vertical = 3.dp)
                        )
                        Surface(
                            color = ObsidianColors.AccentBlue,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.clickable { onInstall(null) }
                        ) {
                            Text(
                                text = "一键安装",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = ObsidianColors.OnAccent,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                            )
                        }
                    } else if (status.installed) {
                        Surface(
                            color = ObsidianColors.SemanticGreenBg,
                            shape = RoundedCornerShape(999.dp),
                            border = BorderStroke(1.dp, ObsidianColors.SemanticGreen.copy(alpha = 0.35f))
                        ) {
                            Text(
                                text = "pkg 已就绪",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                color = ObsidianColors.SemanticGreen,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                        Text(
                            text = "卸载",
                            fontSize = 10.5.sp,
                            color = ObsidianColors.TextMuted,
                            modifier = Modifier
                                .clickable(onClick = onUninstall)
                                .padding(horizontal = 3.dp, vertical = 2.dp)
                        )
                    }
                }
            }
            if (status.installed) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("APT 源:", fontSize = 10.sp, color = ObsidianColors.TextMuted)
                    listOf("tuna" to "清华 TUNA", "ustc" to "中科大 USTC", "official" to "官方源").forEach { (id, lbl) ->
                        Surface(
                            color = ObsidianColors.SurfaceElevated,
                            shape = RoundedCornerShape(6.dp),
                            border = BorderStroke(1.dp, ObsidianColors.BorderHair),
                            modifier = Modifier.clickable { onSwitchMirror(id) }
                        ) {
                            Text(
                                text = lbl,
                                fontSize = 10.sp,
                                color = ObsidianColors.TextSecondary,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }
            if (status.installing) {
                LinearProgressIndicator(
                    progress = { status.progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(3.dp),
                    color = ObsidianColors.Cyan,
                    trackColor = ObsidianColors.SurfaceElevated
                )
            }
            if (!status.error.isNullOrBlank()) {
                Text(
                    text = status.error,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    color = ObsidianColors.SemanticRed,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }

    if (showMirrorDialog) {
        AlertDialog(
            onDismissRequest = { showMirrorDialog = false },
            containerColor = ObsidianColors.SurfaceCard,
            title = { Text("自定义 Termux Bootstrap 镜像 URL", fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "默认自动尝试 GitHub 官方源与加速镜像；若需指定自定义 bootstrap-${status.arch}.zip 下载链接，请填在下方：",
                        fontSize = 12.sp,
                        color = ObsidianColors.TextSecondary
                    )
                    OutlinedTextField(
                        value = customUrl,
                        onValueChange = { customUrl = it },
                        placeholder = { Text("https://.../bootstrap-${status.arch}.zip", fontSize = 11.5.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    showMirrorDialog = false
                    onInstall(customUrl.takeIf { it.isNotBlank() })
                }) { Text("开始下载") }
            },
            dismissButton = {
                TextButton(onClick = { showMirrorDialog = false }) { Text("取消") }
            }
        )
    }
}

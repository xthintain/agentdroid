package com.agentdroid.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.agentdroid.app.BuildConfig
import com.agentdroid.app.androidapi.AgentAccessibilityService
import com.agentdroid.app.model.LlmConfig
import com.agentdroid.app.model.LlmProtocol
import com.agentdroid.app.ssh.RemoteOsHint
import com.agentdroid.app.ssh.SshAuthType
import com.agentdroid.app.ssh.SshConfig

private data class ProviderPreset(
    val label: String,
    val protocol: LlmProtocol,
    val baseUrl: String,
    val defaultModel: String
)

private val PROVIDER_PRESETS = listOf(
    ProviderPreset("DeepSeek", LlmProtocol.OPENAI_COMPAT, "https://api.deepseek.com/v1", "deepseek-chat"),
    ProviderPreset("OpenAI", LlmProtocol.OPENAI_COMPAT, "https://api.openai.com/v1", "gpt-4o-mini"),
    ProviderPreset("Anthropic", LlmProtocol.ANTHROPIC_COMPAT, "https://api.anthropic.com/v1", "claude-3-7-sonnet-20250219"),
    ProviderPreset("OpenRouter", LlmProtocol.OPENAI_COMPAT, "https://openrouter.ai/api/v1", "anthropic/claude-3.7-sonnet"),
    ProviderPreset("Ollama 本地", LlmProtocol.OPENAI_COMPAT, "http://127.0.0.1:11434/v1", "qwen2.5-coder:7b")
)

private val CONTEXT_PRESETS = listOf(
    "32K" to 32_000,
    "64K" to 64_000,
    "128K" to 128_000,
    "200K" to 200_000,
    "1M" to 1_000_000
)

@Composable
fun ProSettingsDialog(
    initial: LlmConfig,
    initialSsh: SshConfig,
    currentTheme: AppThemeId = AppThemeId.OBSIDIAN_NIGHT,
    onSelectTheme: (AppThemeId) -> Unit = {},
    chatLayoutTheme: ChatLayoutTheme = ChatLayoutTheme.VERBOSE,
    onSelectChatLayout: (ChatLayoutTheme) -> Unit = {},
    bridgePort: Int = 0,
    shizukuAlive: Boolean = false,
    shizukuGranted: Boolean = false,
    onOpenAccessibilitySettings: () -> Unit = {},
    onRequestShizukuPermission: () -> Unit = {},
    onOpenShizukuApp: () -> Unit = {},
    initialTab: Int = 0,
    onDismiss: () -> Unit,
    onSave: (LlmConfig, SshConfig) -> Unit
) {
    var tab by remember { mutableStateOf(initialTab.coerceIn(0, 3)) }

    var protocol by remember { mutableStateOf(initial.protocol) }
    var baseUrl by remember { mutableStateOf(initial.baseUrl) }
    var apiKey by remember { mutableStateOf(initial.apiKey) }
    var showApiKey by remember { mutableStateOf(false) }
    var model by remember { mutableStateOf(initial.model) }
    var maxTokens by remember { mutableStateOf(initial.maxContextTokens.toString()) }
    var workspace by remember { mutableStateOf(initial.termuxWorkspace) }

    var sshHost by remember { mutableStateOf(initialSsh.host) }
    var sshPort by remember { mutableStateOf(initialSsh.port.toString()) }
    var sshUser by remember { mutableStateOf(initialSsh.username) }
    var sshAuth by remember { mutableStateOf(initialSsh.authType) }
    var sshPass by remember { mutableStateOf(initialSsh.password) }
    var showSshPass by remember { mutableStateOf(false) }
    var sshKey by remember { mutableStateOf(initialSsh.privateKeyPem) }
    var sshOs by remember { mutableStateOf(initialSsh.osHint) }
    var sshCwd by remember { mutableStateOf(initialSsh.defaultCwd) }

    val accessibilityOn by AgentAccessibilityService.connected.collectAsState()

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .fillMaxHeight(0.86f),
            shape = RoundedCornerShape(24.dp),
            color = ObsidianColors.BgDeep,
            border = BorderStroke(1.dp, ObsidianColors.BorderSubtle),
            shadowElevation = 18.dp
        ) {
            Column(modifier = Modifier.fillMaxWidth().fillMaxHeight()) {
                // ── Sticky Header ─────────────────────────────────────────
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(ObsidianColors.SurfaceCard)
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "设置中心",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = ObsidianColors.TextPrimary
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "${model.ifBlank { "未配置模型" }} · ${currentTheme.displayName}",
                            fontSize = 11.5.sp,
                            color = ObsidianColors.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Surface(
                        onClick = onDismiss,
                        shape = CircleShape,
                        color = ObsidianColors.SurfaceElevated,
                        border = BorderStroke(1.dp, ObsidianColors.BorderHair),
                        modifier = Modifier.size(34.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text("✕", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = ObsidianColors.TextSecondary)
                        }
                    }
                }

                // ── Segmented Tab Bar ─────────────────────────────────────
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(ObsidianColors.SurfaceCard)
                        .padding(start = 14.dp, end = 14.dp, bottom = 12.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(ObsidianColors.SurfaceElevated)
                            .border(1.dp, ObsidianColors.BorderHair, RoundedCornerShape(14.dp))
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        val tabs = listOf("模型", "SSH", "外观主题", "系统接口")
                        tabs.forEachIndexed { idx, label ->
                            val active = tab == idx
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(11.dp))
                                    .background(if (active) ObsidianColors.SurfaceCard else Color.Transparent)
                                    .then(
                                        if (active) Modifier.border(1.dp, ObsidianColors.BorderSubtle, RoundedCornerShape(11.dp))
                                        else Modifier
                                    )
                                    .clickable { tab = idx }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = label,
                                    fontSize = 12.sp,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (active) ObsidianColors.AccentBlue else ObsidianColors.TextSecondary,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }

                HorizontalDivider(color = ObsidianColors.BorderHair)

                // ── Scrollable Body ───────────────────────────────────────
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    when (tab) {
                        0 -> LlmSettingsTab(
                            protocol = protocol,
                            onProtocolChange = { p ->
                                protocol = p
                                if (p == LlmProtocol.OPENAI_COMPAT && baseUrl.contains("anthropic")) {
                                    baseUrl = "https://api.openai.com/v1"
                                } else if (p == LlmProtocol.ANTHROPIC_COMPAT && baseUrl.contains("openai")) {
                                    baseUrl = "https://api.anthropic.com/v1"
                                }
                            },
                            baseUrl = baseUrl,
                            onBaseUrlChange = { baseUrl = it },
                            apiKey = apiKey,
                            onApiKeyChange = { apiKey = it },
                            showApiKey = showApiKey,
                            onToggleShowApiKey = { showApiKey = !showApiKey },
                            model = model,
                            onModelChange = { model = it },
                            maxTokens = maxTokens,
                            onMaxTokensChange = { maxTokens = it },
                            workspace = workspace,
                            onWorkspaceChange = { workspace = it },
                            onApplyPreset = { preset ->
                                protocol = preset.protocol
                                baseUrl = preset.baseUrl
                                model = preset.defaultModel
                            }
                        )
                        1 -> SshSettingsTab(
                            sshOs = sshOs,
                            onSshOsChange = { sshOs = it },
                            sshHost = sshHost,
                            onSshHostChange = { sshHost = it },
                            sshUser = sshUser,
                            onSshUserChange = { sshUser = it },
                            sshPort = sshPort,
                            onSshPortChange = { sshPort = it },
                            sshAuth = sshAuth,
                            onSshAuthChange = { sshAuth = it },
                            sshPass = sshPass,
                            onSshPassChange = { sshPass = it },
                            showSshPass = showSshPass,
                            onToggleShowSshPass = { showSshPass = !showSshPass },
                            sshKey = sshKey,
                            onSshKeyChange = { sshKey = it },
                            sshCwd = sshCwd,
                            onSshCwdChange = { sshCwd = it }
                        )
                        2 -> ThemeSettingsTab(
                            currentTheme = currentTheme,
                            onSelectTheme = onSelectTheme,
                            chatLayoutTheme = chatLayoutTheme,
                            onSelectChatLayout = onSelectChatLayout
                        )
                        3 -> SystemApiSettingsTab(
                            bridgePort = bridgePort,
                            accessibilityOn = accessibilityOn,
                            shizukuAlive = shizukuAlive,
                            shizukuGranted = shizukuGranted,
                            onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                            onRequestShizukuPermission = onRequestShizukuPermission,
                            onOpenShizukuApp = onOpenShizukuApp
                        )
                    }
                }

                HorizontalDivider(color = ObsidianColors.BorderHair)

                // ── Sticky Footer ─────────────────────────────────────────
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(ObsidianColors.SurfaceCard)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = if (tab >= 2) "主题与系统权限实时生效" else "修改后点击保存生效",
                        fontSize = 11.5.sp,
                        color = ObsidianColors.TextMuted
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = onDismiss,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, ObsidianColors.BorderSubtle)
                        ) {
                            Text("关闭", fontSize = 13.sp, color = ObsidianColors.TextSecondary)
                        }
                        Button(
                            onClick = {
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
                            },
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ObsidianColors.AccentBlue,
                                contentColor = ObsidianColors.OnAccent
                            )
                        ) {
                            Text("保存设置", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    subtitle: String? = null,
    content: @Composable () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = ObsidianColors.SurfaceCard,
        border = BorderStroke(1.dp, ObsidianColors.BorderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ObsidianColors.TextPrimary
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        fontSize = 11.sp,
                        color = ObsidianColors.TextMuted
                    )
                }
            }
            content()
        }
    }
}

@Composable
private fun ProInputField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier.fillMaxWidth(),
    singleLine: Boolean = true,
    maxLines: Int = 1,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    trailing: (@Composable () -> Unit)? = null
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label, fontSize = 12.sp) },
        singleLine = singleLine,
        maxLines = maxLines,
        visualTransformation = visualTransformation,
        trailingIcon = trailing,
        shape = RoundedCornerShape(12.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = ObsidianColors.AccentBlue,
            unfocusedBorderColor = ObsidianColors.BorderSubtle,
            focusedLabelColor = ObsidianColors.AccentBlue,
            unfocusedLabelColor = ObsidianColors.TextSecondary,
            focusedTextColor = ObsidianColors.TextPrimary,
            unfocusedTextColor = ObsidianColors.TextPrimary,
            cursorColor = ObsidianColors.AccentBlue,
            focusedContainerColor = ObsidianColors.SurfaceElevated.copy(alpha = 0.55f),
            unfocusedContainerColor = ObsidianColors.SurfaceElevated.copy(alpha = 0.35f)
        ),
        modifier = modifier
    )
}

@Composable
private fun SegmentedSelector(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(11.dp))
            .background(ObsidianColors.SurfaceElevated)
            .border(1.dp, ObsidianColors.BorderHair, RoundedCornerShape(11.dp))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        options.forEachIndexed { i, text ->
            val active = i == selectedIndex
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (active) ObsidianColors.AccentBlue else Color.Transparent)
                    .clickable { onSelect(i) }
                    .padding(vertical = 7.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = text,
                    fontSize = 12.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (active) ObsidianColors.OnAccent else ObsidianColors.TextSecondary
                )
            }
        }
    }
}

@Composable
private fun LlmSettingsTab(
    protocol: LlmProtocol,
    onProtocolChange: (LlmProtocol) -> Unit,
    baseUrl: String,
    onBaseUrlChange: (String) -> Unit,
    apiKey: String,
    onApiKeyChange: (String) -> Unit,
    showApiKey: Boolean,
    onToggleShowApiKey: () -> Unit,
    model: String,
    onModelChange: (String) -> Unit,
    maxTokens: String,
    onMaxTokensChange: (String) -> Unit,
    workspace: String,
    onWorkspaceChange: (String) -> Unit,
    onApplyPreset: (ProviderPreset) -> Unit
) {
    SettingsSectionCard(
        title = "快捷服务商预设",
        subtitle = "一键填充 Base URL 与默认模型，保留已填 API Key"
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PROVIDER_PRESETS.forEach { preset ->
                val matched = baseUrl.trim().equals(preset.baseUrl, ignoreCase = true)
                Surface(
                    onClick = { onApplyPreset(preset) },
                    shape = RoundedCornerShape(10.dp),
                    color = if (matched) ObsidianColors.AccentContainer else ObsidianColors.SurfaceElevated,
                    border = BorderStroke(1.dp, if (matched) ObsidianColors.AccentBlue else ObsidianColors.BorderHair)
                ) {
                    Text(
                        text = preset.label,
                        fontSize = 12.sp,
                        fontWeight = if (matched) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (matched) ObsidianColors.AccentBlue else ObsidianColors.TextPrimary,
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp)
                    )
                }
            }
        }
    }

    SettingsSectionCard(
        title = "模型接口与鉴权",
        subtitle = "支持 OpenAI / Anthropic 兼容协议与自定义代理"
    ) {
        SegmentedSelector(
            options = listOf("OpenAI 兼容", "Anthropic 兼容"),
            selectedIndex = if (protocol == LlmProtocol.OPENAI_COMPAT) 0 else 1,
            onSelect = { idx ->
                onProtocolChange(if (idx == 0) LlmProtocol.OPENAI_COMPAT else LlmProtocol.ANTHROPIC_COMPAT)
            }
        )
        ProInputField(value = baseUrl, onValueChange = onBaseUrlChange, label = "Base URL")
        ProInputField(
            value = apiKey,
            onValueChange = onApiKeyChange,
            label = "API Key",
            visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
            trailing = {
                TextButton(onClick = onToggleShowApiKey) {
                    Text(
                        if (showApiKey) "隐藏" else "显示",
                        fontSize = 11.5.sp,
                        color = ObsidianColors.AccentBlue
                    )
                }
            }
        )
        ProInputField(value = model, onValueChange = onModelChange, label = "Model 名称")
    }

    SettingsSectionCard(
        title = "上下文窗口与本地工作区",
        subtitle = "超过阈值将自动触发上下文压缩"
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            CONTEXT_PRESETS.forEach { (label, value) ->
                val active = maxTokens.toIntOrNull() == value
                Surface(
                    onClick = { onMaxTokensChange(value.toString()) },
                    shape = RoundedCornerShape(9.dp),
                    color = if (active) ObsidianColors.AccentContainer else ObsidianColors.SurfaceElevated,
                    border = BorderStroke(1.dp, if (active) ObsidianColors.AccentBlue else ObsidianColors.BorderHair)
                ) {
                    Text(
                        text = label,
                        fontSize = 11.5.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (active) ObsidianColors.AccentBlue else ObsidianColors.TextSecondary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
        }
        ProInputField(
            value = maxTokens,
            onValueChange = { onMaxTokensChange(it.filter(Char::isDigit)) },
            label = "Max Context Tokens"
        )
        ProInputField(
            value = workspace,
            onValueChange = onWorkspaceChange,
            label = "本地 Workspace 路径"
        )
    }
}

@Composable
private fun SshSettingsTab(
    sshOs: RemoteOsHint,
    onSshOsChange: (RemoteOsHint) -> Unit,
    sshHost: String,
    onSshHostChange: (String) -> Unit,
    sshUser: String,
    onSshUserChange: (String) -> Unit,
    sshPort: String,
    onSshPortChange: (String) -> Unit,
    sshAuth: SshAuthType,
    onSshAuthChange: (SshAuthType) -> Unit,
    sshPass: String,
    onSshPassChange: (String) -> Unit,
    showSshPass: Boolean,
    onToggleShowSshPass: () -> Unit,
    sshKey: String,
    onSshKeyChange: (String) -> Unit,
    sshCwd: String,
    onSshCwdChange: (String) -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = ObsidianColors.CyanBg,
        border = BorderStroke(1.dp, ObsidianColors.Cyan.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = "零残留 SSH 模式：不在远端落文件或常驻代理。Linux 走 sh -s Stdin 管道，Windows 走 PowerShell UTF-16LE Base64，每个会话独立通道。",
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
            color = ObsidianColors.TextPrimary,
            modifier = Modifier.padding(12.dp)
        )
    }

    SettingsSectionCard(title = "远端主机与系统类型") {
        SegmentedSelector(
            options = listOf("自动探测", "Linux / macOS", "Windows"),
            selectedIndex = when (sshOs) {
                RemoteOsHint.AUTO -> 0
                RemoteOsHint.LINUX -> 1
                RemoteOsHint.WINDOWS -> 2
            },
            onSelect = { idx ->
                onSshOsChange(
                    when (idx) {
                        1 -> RemoteOsHint.LINUX
                        2 -> RemoteOsHint.WINDOWS
                        else -> RemoteOsHint.AUTO
                    }
                )
            }
        )
        ProInputField(value = sshHost, onValueChange = onSshHostChange, label = "Host / IP 地址")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ProInputField(value = sshUser, onValueChange = onSshUserChange, label = "Username", modifier = Modifier.weight(1f))
            ProInputField(
                value = sshPort,
                onValueChange = { onSshPortChange(it.filter(Char::isDigit)) },
                label = "Port",
                modifier = Modifier.width(92.dp)
            )
        }
    }

    SettingsSectionCard(title = "身份认证与默认目录") {
        SegmentedSelector(
            options = listOf("密码登录", "SSH 私钥"),
            selectedIndex = if (sshAuth == SshAuthType.PASSWORD) 0 else 1,
            onSelect = { idx ->
                onSshAuthChange(if (idx == 0) SshAuthType.PASSWORD else SshAuthType.PRIVATE_KEY)
            }
        )
        if (sshAuth == SshAuthType.PASSWORD) {
            ProInputField(
                value = sshPass,
                onValueChange = onSshPassChange,
                label = "Password",
                visualTransformation = if (showSshPass) VisualTransformation.None else PasswordVisualTransformation(),
                trailing = {
                    TextButton(onClick = onToggleShowSshPass) {
                        Text(if (showSshPass) "隐藏" else "显示", fontSize = 11.5.sp, color = ObsidianColors.AccentBlue)
                    }
                }
            )
        } else {
            ProInputField(
                value = sshKey,
                onValueChange = onSshKeyChange,
                label = "Private Key PEM",
                singleLine = false,
                maxLines = 4
            )
        }
        ProInputField(value = sshCwd, onValueChange = onSshCwdChange, label = "默认远端工作目录 (可选)")
    }
}

@Composable
private fun ThemeSettingsTab(
    currentTheme: AppThemeId,
    onSelectTheme: (AppThemeId) -> Unit,
    chatLayoutTheme: ChatLayoutTheme = ChatLayoutTheme.VERBOSE,
    onSelectChatLayout: (ChatLayoutTheme) -> Unit = {}
) {
    // ── Chat Stream Layout Theme (Rule 3.3: verbose default, timeline_compact experimental) ──
    SettingsSectionCard(
        title = "对话排版主题",
        subtitle = "控制助手回复、思考过程与工具时间线的呈现方式（实时生效）"
    ) {
        ChatLayoutTheme.entries.forEach { layout ->
            val selected = layout == chatLayoutTheme
            Surface(
                onClick = { onSelectChatLayout(layout) },
                shape = RoundedCornerShape(12.dp),
                color = if (selected) ObsidianColors.AccentContainer.copy(alpha = 0.55f) else ObsidianColors.SurfaceElevated.copy(alpha = 0.5f),
                border = BorderStroke(
                    width = if (selected) 1.5.dp else 1.dp,
                    color = if (selected) ObsidianColors.AccentBlue else ObsidianColors.BorderHair
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = layout.displayName,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = ObsidianColors.TextPrimary
                            )
                            Text(
                                text = layout.badge,
                                fontSize = 10.sp,
                                color = if (layout == ChatLayoutTheme.TIMELINE_COMPACT) ObsidianColors.AccentBlue else ObsidianColors.TextMuted,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(if (layout == ChatLayoutTheme.TIMELINE_COMPACT) ObsidianColors.AccentGlow else ObsidianColors.SurfaceCard)
                                    .padding(horizontal = 5.dp, vertical = 1.dp)
                            )
                        }
                        Text(
                            text = layout.subtitle,
                            fontSize = 11.sp,
                            color = ObsidianColors.TextSecondary
                        )
                    }
                    if (selected) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(ObsidianColors.AccentBlue)
                                .padding(horizontal = 7.dp, vertical = 3.dp)
                        ) {
                            Text("当前", fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, color = ObsidianColors.OnAccent)
                        }
                    }
                }
            }
        }
    }

    // ── Live Mini-UI Preview Card ─────────────────────────────────────────
    val cur = currentTheme.palette
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = cur.bgDeep,
        border = BorderStroke(1.dp, cur.borderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(cur.semanticGreen))
                Text(
                    "实时预览 · ${currentTheme.displayName}",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = cur.textPrimary
                )
                Spacer(Modifier.weight(1f))
                Text(
                    currentTheme.group.label,
                    fontSize = 10.5.sp,
                    color = cur.accentBlue,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(cur.accentContainer)
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
            // Mock user bubble + assistant card
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(Brush.horizontalGradient(listOf(cur.userBubbleStart, cur.userBubbleEnd)))
                        .border(1.dp, cur.borderHair, RoundedCornerShape(12.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text("检查系统状态并切换主题", fontSize = 11.sp, color = cur.textPrimary)
                }
            }
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = cur.surfaceCard,
                border = BorderStroke(1.dp, cur.borderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(Modifier.size(7.dp).clip(CircleShape).background(cur.accentBlue))
                    Text("已切换至「${currentTheme.displayName}」，状态栏同步适配。", fontSize = 11.sp, color = cur.textSecondary, modifier = Modifier.weight(1f))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(cur.semanticGreenBg)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text("OK", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = cur.semanticGreen)
                    }
                }
            }
        }
    }

    // ── Grouped 2-Column Theme Grid ───────────────────────────────────────
    ThemeToneGroup.entries.forEach { group ->
        val groupItems = AppThemeId.entries.filter { it.group == group }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "${group.label} (${groupItems.size})",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = ObsidianColors.TextSecondary,
                modifier = Modifier.padding(start = 2.dp, top = 2.dp)
            )
            groupItems.chunked(2).forEach { pair ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    pair.forEach { item ->
                        ThemeVisualCard(
                            item = item,
                            selected = item == currentTheme,
                            onClick = { onSelectTheme(item) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (pair.size == 1) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun ThemeVisualCard(
    item: AppThemeId,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val p = item.palette
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(15.dp),
        color = p.surfaceCard,
        border = BorderStroke(
            width = if (selected) 2.dp else 1.dp,
            color = if (selected) p.accentBlue else p.borderSubtle
        ),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Miniature canvas thumbnail
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(p.bgDeep)
                    .border(1.dp, p.borderHair, RoundedCornerShape(10.dp))
                    .padding(7.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(7.dp).clip(CircleShape).background(p.accentBlue))
                        Box(Modifier.size(7.dp).clip(CircleShape).background(p.semanticGreen))
                        Box(Modifier.size(7.dp).clip(CircleShape).background(p.semanticAmber))
                        Spacer(Modifier.weight(1f))
                        if (selected) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(p.accentBlue)
                                    .padding(horizontal = 4.dp, vertical = 1.dp)
                            ) {
                                Text("✓", fontSize = 9.sp, fontWeight = FontWeight.Bold, color = p.onAccent)
                            }
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.75f)
                            .height(8.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(p.userBubbleStart)
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.52f)
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(p.surfaceElevated)
                    )
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    text = item.displayName,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = p.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = item.subtitle,
                    fontSize = 10.5.sp,
                    color = p.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun SystemApiSettingsTab(
    bridgePort: Int,
    accessibilityOn: Boolean,
    shizukuAlive: Boolean,
    shizukuGranted: Boolean,
    onOpenAccessibilitySettings: () -> Unit,
    onRequestShizukuPermission: () -> Unit,
    onOpenShizukuApp: () -> Unit
) {
    SettingsSectionCard(
        title = "1. 公开 Android SDK 与本地回环桥接",
        subtitle = "设备状态、剪贴板、应用列表、Intent、通知、TTS + Termux HTTP 桥接"
    ) {
        StatusActionRow(
            statusText = if (bridgePort > 0) "运行中 · 127.0.0.1:$bridgePort" else "未启动",
            healthy = bridgePort > 0,
            actionLabel = null,
            onAction = {}
        )
    }

    SettingsSectionCard(
        title = "2. 跨应用无障碍 UI 自动化",
        subtitle = "读取前台屏幕控件树并执行点击、滑动、输入与全局导航"
    ) {
        StatusActionRow(
            statusText = if (accessibilityOn) "已开启 · 可跨应用操作" else "未开启 · 需在系统无障碍中启用",
            healthy = accessibilityOn,
            actionLabel = if (accessibilityOn) "查看设置" else "去开启",
            onAction = onOpenAccessibilitySettings
        )
    }

    SettingsSectionCard(
        title = "3. Shizuku 免 Root 高权限桥接",
        subtitle = "通过无线调试获得 ADB Shell (uid=2000) 或 Root 权限"
    ) {
        val statusLabel = when {
            shizukuAlive && shizukuGranted -> "已连接并授权"
            shizukuAlive -> "服务已运行 · 待点击授权"
            else -> "未检测到 Shizuku 服务"
        }
        StatusActionRow(
            statusText = statusLabel,
            healthy = shizukuAlive && shizukuGranted,
            actionLabel = if (shizukuAlive && !shizukuGranted) "立即授权" else "打开 Shizuku",
            onAction = if (shizukuAlive && !shizukuGranted) onRequestShizukuPermission else onOpenShizukuApp
        )
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = ObsidianColors.SurfaceElevated,
        border = BorderStroke(1.dp, ObsidianColors.BorderHair),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "AgentDroid v${BuildConfig.VERSION_NAME} · com.agentdroid.app",
                fontSize = 11.5.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                color = ObsidianColors.TextPrimary
            )
            Text(
                "6 套主题 · 3 层 Android 接口 · Termux PTY + PRoot + Dropbear SSHD",
                fontSize = 11.sp,
                color = ObsidianColors.TextMuted
            )
        }
    }
}

@Composable
private fun StatusActionRow(
    statusText: String,
    healthy: Boolean,
    actionLabel: String?,
    onAction: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.weight(1f)
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (healthy) ObsidianColors.SemanticGreen else ObsidianColors.SemanticAmber)
            )
            Text(
                text = statusText,
                fontSize = 12.sp,
                color = if (healthy) ObsidianColors.SemanticGreen else ObsidianColors.TextSecondary
            )
        }
        if (!actionLabel.isNullOrBlank()) {
            Surface(
                onClick = onAction,
                shape = RoundedCornerShape(9.dp),
                color = ObsidianColors.AccentContainer,
                border = BorderStroke(1.dp, ObsidianColors.AccentBlue.copy(alpha = 0.5f))
            ) {
                Text(
                    text = actionLabel,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ObsidianColors.AccentBlue,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
        }
    }
}

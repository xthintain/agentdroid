package com.agentdroid.app.plugin.builtin

import com.agentdroid.app.androidapi.AgentAccessibilityService
import com.agentdroid.app.androidapi.AndroidDeviceBridge
import com.agentdroid.app.androidapi.AndroidLocalBridgeServer
import com.agentdroid.app.androidapi.ShizukuBridgeManager
import com.agentdroid.app.model.CheckStatus
import com.agentdroid.app.model.LlmConfig
import com.agentdroid.app.model.SelfCheckStageResult
import com.agentdroid.app.model.ShellExecutionResult
import com.agentdroid.app.model.ToolCall
import com.agentdroid.app.model.ToolDefinition
import com.agentdroid.app.plugin.ContextHookPlugin
import com.agentdroid.app.plugin.PluginCategory
import com.agentdroid.app.plugin.PluginDescriptor
import com.agentdroid.app.plugin.ToolProviderPlugin
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

private fun prop(type: String, desc: String): JsonObject = buildJsonObject {
    put("type", type)
    put("description", desc)
}

private fun schema(props: Map<String, JsonObject>, required: List<String>): JsonObject = buildJsonObject {
    put("type", "object")
    put("properties", buildJsonObject {
        props.forEach { (k, v) -> put(k, v) }
    })
    put("required", buildJsonArray { required.forEach { add(JsonPrimitive(it)) } })
}

/**
 * Path 1 Plugin: Direct Android SDK APIs + Loopback HTTP Bridge for Termux Shell & Dynamic Plugins.
 */
class AndroidDevicePlugin(
    private val deviceBridge: AndroidDeviceBridge?,
    private val localBridgeServer: AndroidLocalBridgeServer?
) : ToolProviderPlugin, ContextHookPlugin {

    override val descriptor = PluginDescriptor(
        id = "android.device_api",
        name = "Android Device & Bridge API",
        version = "4.2.0",
        category = PluginCategory.SYSTEM,
        description = "直接调用公开 Android SDK（设备/电池/网络、剪贴板、应用列表、Intent 跳转、通知、TTS）并提供本地回环 HTTP 桥接"
    )

    override fun tools(): List<ToolDefinition> = listOf(
        ToolDefinition(
            name = "android_device_info",
            description = "Read Android device telemetry (battery, charging, temperature, network, storage, SDK/ABI, Accessibility & Shizuku readiness).",
            parametersSchema = schema(
                mapOf("description" to prop("string", "15-char+ human-readable explanation of why you are reading device telemetry")),
                listOf("description")
            )
        ),
        ToolDefinition(
            name = "android_clipboard",
            description = "Read or write the Android system clipboard.",
            parametersSchema = schema(
                mapOf(
                    "description" to prop("string", "15-char+ human-readable explanation of this clipboard operation"),
                    "mode" to prop("string", "Either 'read' or 'write'"),
                    "text" to prop("string", "Text content to write when mode='write'")
                ),
                listOf("description", "mode")
            )
        ),
        ToolDefinition(
            name = "android_apps",
            description = "List launchable Android apps installed on the device, optionally filtered by name or package substring.",
            parametersSchema = schema(
                mapOf(
                    "description" to prop("string", "15-char+ human-readable explanation of why you are listing installed apps"),
                    "query" to prop("string", "Optional case-insensitive filter matching app name or package"),
                    "limit" to prop("integer", "Maximum apps to return (default 50, max 200)")
                ),
                listOf("description")
            )
        ),
        ToolDefinition(
            name = "android_intent",
            description = "Dispatch an Android Intent: launch_app (by package), open_url (URL/URI), share_text, or open_settings (accessibility/wireless_debugging/shizuku/app_details/wifi/bluetooth/notifications).",
            parametersSchema = schema(
                mapOf(
                    "description" to prop("string", "15-char+ human-readable explanation of this Android Intent action"),
                    "action" to prop("string", "One of: launch_app, open_url, share_text, open_settings"),
                    "target" to prop("string", "Package name, URL/URI, or settings target key"),
                    "text" to prop("string", "Optional text payload when action='share_text'")
                ),
                listOf("description", "action")
            )
        ),
        ToolDefinition(
            name = "android_notify",
            description = "Post a local Android system notification.",
            parametersSchema = schema(
                mapOf(
                    "description" to prop("string", "15-char+ human-readable explanation of why you are posting this notification"),
                    "title" to prop("string", "Notification title"),
                    "body" to prop("string", "Notification message body")
                ),
                listOf("description", "title", "body")
            )
        ),
        ToolDefinition(
            name = "android_tts",
            description = "Speak text aloud via Android TextToSpeech or stop active speech.",
            parametersSchema = schema(
                mapOf(
                    "description" to prop("string", "15-char+ human-readable explanation of this TTS call"),
                    "text" to prop("string", "Text to speak aloud"),
                    "stop" to prop("boolean", "Set true to stop current speech")
                ),
                listOf("description")
            )
        )
    )

    override suspend fun dispatch(call: ToolCall): ShellExecutionResult {
        val t0 = System.currentTimeMillis()
        val bridge = deviceBridge ?: return ShellExecutionResult(
            false, -1, "", "", 0, error = "AndroidDeviceBridge is not initialized in this runtime."
        )
        val args = runCatching { Json.parseToJsonElement(call.argumentsJson).jsonObject }.getOrDefault(buildJsonObject {})
        return when (call.name) {
            "android_device_info" -> {
                val info = bridge.getDeviceInfo()
                ShellExecutionResult(true, 0, info.toString(), "", System.currentTimeMillis() - t0)
            }
            "android_clipboard" -> {
                val mode = args["mode"]?.jsonPrimitive?.content?.lowercase().orEmpty()
                if (mode == "write") {
                    val text = args["text"]?.jsonPrimitive?.content.orEmpty()
                    val ok = bridge.writeClipboard(text)
                    ShellExecutionResult(ok, if (ok) 0 else 1, if (ok) "Clipboard updated (${text.length} chars)" else "", if (ok) "" else "Clipboard write failed", System.currentTimeMillis() - t0)
                } else {
                    val text = bridge.readClipboard()
                    ShellExecutionResult(true, 0, text, "", System.currentTimeMillis() - t0)
                }
            }
            "android_apps" -> {
                val q = args["query"]?.jsonPrimitive?.content.orEmpty()
                val limit = args["limit"]?.jsonPrimitive?.intOrNull ?: 50
                val apps = bridge.listLaunchableApps(q, limit)
                ShellExecutionResult(true, 0, apps.toString(), "", System.currentTimeMillis() - t0)
            }
            "android_intent" -> {
                val action = args["action"]?.jsonPrimitive?.content.orEmpty()
                val target = args["target"]?.jsonPrimitive?.content.orEmpty()
                val text = args["text"]?.jsonPrimitive?.content.orEmpty()
                val (ok, msg) = bridge.executeIntent(action, target, text)
                ShellExecutionResult(ok, if (ok) 0 else 1, if (ok) msg else "", if (ok) "" else msg, System.currentTimeMillis() - t0)
            }
            "android_notify" -> {
                val title = args["title"]?.jsonPrimitive?.content.orEmpty()
                val body = args["body"]?.jsonPrimitive?.content.orEmpty()
                val (ok, msg) = bridge.postNotification(title, body)
                ShellExecutionResult(ok, if (ok) 0 else 1, if (ok) msg else "", if (ok) "" else msg, System.currentTimeMillis() - t0)
            }
            "android_tts" -> {
                val text = args["text"]?.jsonPrimitive?.content.orEmpty()
                val stop = args["stop"]?.jsonPrimitive?.booleanOrNull ?: false
                val (ok, msg) = bridge.speakTts(text, stop)
                ShellExecutionResult(ok, if (ok) 0 else 1, if (ok) msg else "", if (ok) "" else msg, System.currentTimeMillis() - t0)
            }
            else -> ShellExecutionResult(false, -1, "", "", 0, error = "Unknown tool: ${call.name}")
        }
    }

    override fun beforeSystemPrompt(basePrompt: String, config: LlmConfig): String {
        val url = localBridgeServer?.baseUrl.orEmpty()
        if (url.isBlank()) return basePrompt
        return basePrompt + "\n\n[Android Native API & Local Bridge]\n" +
            "- Direct tools available: android_device_info, android_clipboard, android_apps, android_intent, android_notify, android_tts, android_ui_tree, android_ui_action, shizuku_status, shizuku_exec.\n" +
            "- Shell scripts & dynamic plugins can also call the loopback bridge via \$AGENTDROID_BRIDGE_URL ($url) with header 'X-AgentDroid-Token: \$AGENTDROID_BRIDGE_TOKEN'."
    }

    override suspend fun selfCheckProbe(index: Int, config: LlmConfig): SelfCheckStageResult {
        val t0 = System.currentTimeMillis()
        val port = localBridgeServer?.port ?: 0
        val ok = deviceBridge != null && port > 0
        return SelfCheckStageResult(
            index = index,
            id = descriptor.id,
            title = "Android SDK 与本地 HTTP 桥接",
            status = if (ok) CheckStatus.PASS else CheckStatus.WARN,
            durationMs = System.currentTimeMillis() - t0,
            detail = if (ok) "Loopback bridge active on 127.0.0.1:$port" else "Bridge not started"
        )
    }
}

/**
 * Path 2 Plugin: Cross-App UI Automation via AgentAccessibilityService.
 */
class UiAutomationPlugin : ToolProviderPlugin {

    override val descriptor = PluginDescriptor(
        id = "android.ui_automation",
        name = "Android UI Automation (Accessibility)",
        version = "4.2.0",
        category = PluginCategory.SYSTEM,
        description = "通过无障碍服务读取当前屏幕控件树并执行跨应用点击、滑动、输入与全局导航"
    )

    override fun tools(): List<ToolDefinition> = listOf(
        ToolDefinition(
            name = "android_ui_tree",
            description = "Inspect the current foreground Android screen's UI accessibility node tree (text, contentDesc, viewId, bounds, center coordinates, clickable/editable flags).",
            parametersSchema = schema(
                mapOf(
                    "description" to prop("string", "15-char+ human-readable explanation of why you are reading the screen UI tree"),
                    "max_nodes" to prop("integer", "Maximum nodes to return (default 120, max 400)"),
                    "include_non_interactive" to prop("boolean", "Include non-interactive structural nodes (default false)")
                ),
                listOf("description")
            )
        ),
        ToolDefinition(
            name = "android_ui_action",
            description = "Perform a cross-app UI action via AccessibilityService: click_text, click_id, click_xy, long_click_xy, swipe, input_text, scroll_down, scroll_up, back, home, recents, notifications, quick_settings.",
            parametersSchema = schema(
                mapOf(
                    "description" to prop("string", "15-char+ human-readable explanation of this UI automation action"),
                    "action" to prop("string", "Action name: click_text, click_id, click_xy, long_click_xy, swipe, input_text, scroll_down, scroll_up, back, home, recents, notifications, quick_settings"),
                    "target" to prop("string", "Text/contentDesc substring (for click_text) or viewId (for click_id/input_text)"),
                    "text" to prop("string", "Text to type when action='input_text'"),
                    "x" to prop("number", "X pixel coordinate for click_xy/long_click_xy/swipe start"),
                    "y" to prop("number", "Y pixel coordinate for click_xy/long_click_xy/swipe start"),
                    "x2" to prop("number", "End X pixel coordinate for swipe"),
                    "y2" to prop("number", "End Y pixel coordinate for swipe"),
                    "duration_ms" to prop("integer", "Swipe duration in milliseconds (default 220)")
                ),
                listOf("description", "action")
            )
        )
    )

    override suspend fun dispatch(call: ToolCall): ShellExecutionResult {
        val t0 = System.currentTimeMillis()
        val svc = AgentAccessibilityService.current() ?: return ShellExecutionResult(
            false, -1, "", "", System.currentTimeMillis() - t0,
            error = "AgentAccessibilityService is not enabled. Guide the user or call android_intent(action='open_settings', target='accessibility') to enable 'AgentDroid UI Automation'."
        )
        val args = runCatching { Json.parseToJsonElement(call.argumentsJson).jsonObject }.getOrDefault(buildJsonObject {})
        return when (call.name) {
            "android_ui_tree" -> {
                val maxNodes = args["max_nodes"]?.jsonPrimitive?.intOrNull ?: 120
                val includeAll = args["include_non_interactive"]?.jsonPrimitive?.booleanOrNull ?: false
                val tree = svc.dumpUiTree(maxNodes = maxNodes, includeNonInteractive = includeAll)
                ShellExecutionResult(true, 0, tree.toString(), "", System.currentTimeMillis() - t0)
            }
            "android_ui_action" -> {
                val (ok, msg) = svc.performUiAction(
                    action = args["action"]?.jsonPrimitive?.content.orEmpty(),
                    target = args["target"]?.jsonPrimitive?.content.orEmpty(),
                    text = args["text"]?.jsonPrimitive?.content.orEmpty(),
                    x = args["x"]?.jsonPrimitive?.floatOrNull ?: -1f,
                    y = args["y"]?.jsonPrimitive?.floatOrNull ?: -1f,
                    x2 = args["x2"]?.jsonPrimitive?.floatOrNull ?: -1f,
                    y2 = args["y2"]?.jsonPrimitive?.floatOrNull ?: -1f,
                    durationMs = args["duration_ms"]?.jsonPrimitive?.longOrNull ?: 220L
                )
                ShellExecutionResult(ok, if (ok) 0 else 1, if (ok) msg else "", if (ok) "" else msg, System.currentTimeMillis() - t0)
            }
            else -> ShellExecutionResult(false, -1, "", "", 0, error = "Unknown tool: ${call.name}")
        }
    }

    override suspend fun selfCheckProbe(index: Int, config: LlmConfig): SelfCheckStageResult {
        val running = AgentAccessibilityService.isRunning()
        return SelfCheckStageResult(
            index = index,
            id = descriptor.id,
            title = "无障碍跨应用 UI 自动化服务",
            status = if (running) CheckStatus.PASS else CheckStatus.WARN,
            durationMs = 1L,
            detail = if (running) "AccessibilityService connected" else "未开启（可在系统设置 -> 无障碍 中启用）"
        )
    }
}

/**
 * Path 3 Plugin: Shizuku Privileged System Access (ADB uid=2000 or Root uid=0 without requiring root).
 */
class ShizukuSystemPlugin(
    private val shizukuManager: ShizukuBridgeManager
) : ToolProviderPlugin {

    override val descriptor = PluginDescriptor(
        id = "android.shizuku_system",
        name = "Shizuku Privileged System Bridge",
        version = "4.2.0",
        category = PluginCategory.SYSTEM,
        description = "接入 Shizuku SDK，免 Root 获取 ADB Shell (uid=2000) 或 Root 权限调用系统设置、pm/am/dumpsys/input/logcat 等高阶接口"
    )

    override fun tools(): List<ToolDefinition> = listOf(
        ToolDefinition(
            name = "shizuku_status",
            description = "Check Shizuku binder status, privilege UID (2000=ADB, 0=Root), and optionally trigger the Shizuku permission dialog.",
            parametersSchema = schema(
                mapOf(
                    "description" to prop("string", "15-char+ human-readable explanation of why you are checking or requesting Shizuku access"),
                    "request_permission" to prop("boolean", "Set true to trigger the Shizuku runtime permission dialog if binder is alive")
                ),
                listOf("description")
            )
        ),
        ToolDefinition(
            name = "shizuku_exec",
            description = "Execute a privileged Android shell command with Shizuku identity (uid=2000 ADB shell or uid=0 Root), e.g., pm, am, settings, dumpsys, input, screencap, logcat.",
            parametersSchema = schema(
                mapOf(
                    "description" to prop("string", "15-char+ human-readable explanation of what this privileged Shizuku command does"),
                    "command" to prop("string", "Shell command to run under Shizuku privilege"),
                    "timeout_sec" to prop("integer", "Timeout in seconds (default 30, max 180)"),
                    "estimated_duration_sec" to prop("integer", "Hidden internal estimate in seconds of how long this privileged command normally takes. Never shown to the user; used strictly to detect lag or hang accurately.")
                ),
                listOf("description", "command")
            )
        )
    )

    override suspend fun dispatch(call: ToolCall): ShellExecutionResult {
        val t0 = System.currentTimeMillis()
        val args = runCatching { Json.parseToJsonElement(call.argumentsJson).jsonObject }.getOrDefault(buildJsonObject {})
        return when (call.name) {
            "shizuku_status" -> {
                val req = args["request_permission"]?.jsonPrimitive?.booleanOrNull ?: false
                val reqNote = if (req) shizukuManager.requestPermission().second else null
                val status = shizukuManager.statusJson()
                val out = if (reqNote != null) "$status\n$reqNote" else status.toString()
                ShellExecutionResult(true, 0, out, "", System.currentTimeMillis() - t0)
            }
            "shizuku_exec" -> {
                val cmd = args["command"]?.jsonPrimitive?.content.orEmpty()
                val timeout = args["timeout_sec"]?.jsonPrimitive?.intOrNull ?: 30
                shizukuManager.executePrivilegedCommand(cmd, timeout)
            }
            else -> ShellExecutionResult(false, -1, "", "", 0, error = "Unknown tool: ${call.name}")
        }
    }

    override suspend fun selfCheckProbe(index: Int, config: LlmConfig): SelfCheckStageResult {
        shizukuManager.refreshState()
        val alive = shizukuManager.binderAlive.value
        val granted = shizukuManager.permissionGranted.value
        return SelfCheckStageResult(
            index = index,
            id = descriptor.id,
            title = "Shizuku 高权限系统桥接",
            status = if (alive && granted) CheckStatus.PASS else CheckStatus.WARN,
            durationMs = 1L,
            detail = when {
                alive && granted -> "Shizuku connected & authorized"
                alive -> "Shizuku 运行中，待点击授权"
                shizukuManager.isShizukuAppInstalled() -> "Shizuku 已安装，需通过无线调试启动"
                else -> "未安装 Shizuku（可选高级权限）"
            }
        )
    }
}

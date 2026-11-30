package com.agentdroid.app.plugin

import com.agentdroid.app.diag.DiagnosticLogger
import com.agentdroid.app.model.CheckStatus
import com.agentdroid.app.model.LlmConfig
import com.agentdroid.app.model.SelfCheckReport
import com.agentdroid.app.model.SelfCheckStageResult
import com.agentdroid.app.model.ShellExecutionResult
import com.agentdroid.app.model.ToolCall
import com.agentdroid.app.model.ToolDefinition
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

interface PluginStateStore {
    fun isEnabled(pluginId: String, defaultEnabled: Boolean): Boolean
    fun setEnabled(pluginId: String, enabled: Boolean)
}

class InMemoryPluginStateStore : PluginStateStore {
    private val map = mutableMapOf<String, Boolean>()
    override fun isEnabled(pluginId: String, defaultEnabled: Boolean): Boolean = map[pluginId] ?: defaultEnabled
    override fun setEnabled(pluginId: String, enabled: Boolean) {
        map[pluginId] = enabled
    }
}

/**
 * Everything-Is-Plugin Microkernel Registry.
 * Manages lifecycle, hot enable/disable, dynamic tool routing, system prompt hooks,
 * and aggregated SelfCheck probes across all registered plugins.
 */
class PluginRegistry(
    private val store: PluginStateStore = InMemoryPluginStateStore()
) {
    private val plugins = linkedMapOf<String, AgentPlugin>()
    private val enabledMap = linkedMapOf<String, Boolean>()
    private val lastProbeMap = linkedMapOf<String, SelfCheckStageResult>()

    private val _states = MutableStateFlow<List<PluginState>>(emptyList())
    val states: StateFlow<List<PluginState>> = _states.asStateFlow()

    fun register(plugin: AgentPlugin) {
        val desc = plugin.descriptor
        plugins[desc.id] = plugin
        val enabled = if (desc.isCore) true else store.isEnabled(desc.id, desc.enabledByDefault)
        enabledMap[desc.id] = enabled
        if (enabled) plugin.onEnable()
        emitStates()
    }

    fun unregister(pluginId: String): Boolean {
        val removed = plugins.remove(pluginId) ?: return false
        if (enabledMap.remove(pluginId) == true) {
            runCatching { removed.onDisable() }
        }
        lastProbeMap.remove(pluginId)
        emitStates()
        return true
    }

    fun setEnabled(pluginId: String, enabled: Boolean): Boolean {
        val plugin = plugins[pluginId] ?: return false
        if (plugin.descriptor.isCore && !enabled) return false
        val prev = enabledMap[pluginId] ?: false
        if (prev == enabled) return true
        enabledMap[pluginId] = enabled
        store.setEnabled(pluginId, enabled)
        if (enabled) plugin.onEnable() else plugin.onDisable()
        DiagnosticLogger.info("PLUGIN", "Toggled plugin", mapOf("id" to pluginId, "enabled" to enabled.toString()))
        emitStates()
        return true
    }

    fun isEnabled(pluginId: String): Boolean = enabledMap[pluginId] == true

    fun activeTools(): List<ToolDefinition> {
        val out = mutableListOf<ToolDefinition>()
        for ((id, plugin) in plugins) {
            if (enabledMap[id] == true && plugin is ToolProviderPlugin) {
                out.addAll(plugin.tools().map(::ensureRequiredDescriptionSchema))
            }
        }
        return out
    }

    private fun ensureRequiredDescriptionSchema(tool: ToolDefinition): ToolDefinition {
        val orig = tool.parametersSchema
        val origProps = orig["properties"]?.jsonObject ?: buildJsonObject {}
        val updatedProps = buildJsonObject {
            for ((k, v) in origProps) {
                if (k != "description") put(k, v)
            }
            put("description", buildJsonObject {
                put("type", "string")
                put("description", "简短描述本次执行的操作目的，严格限制在15字以内（例如：查看工作区文件列表）")
                put("maxLength", 15)
            })
        }
        val origRequired = orig["required"]?.jsonArray
            ?.mapNotNull { it.jsonPrimitive.contentOrNull }
            ?.toMutableList()
            ?: mutableListOf()
        if ("description" !in origRequired) {
            origRequired.add("description")
        }
        val updatedSchema = buildJsonObject {
            for ((k, v) in orig) {
                if (k != "properties" && k != "required") put(k, v)
            }
            if ("type" !in orig) put("type", "object")
            put("properties", updatedProps)
            put("required", buildJsonArray {
                origRequired.forEach { add(JsonPrimitive(it)) }
            })
        }
        return tool.copy(parametersSchema = updatedSchema)
    }

    suspend fun dispatchTool(call: ToolCall): ShellExecutionResult {
        for ((id, plugin) in plugins) {
            if (enabledMap[id] == true && plugin is ToolProviderPlugin) {
                if (plugin.tools().any { it.name == call.name }) {
                    return plugin.dispatch(call)
                }
            }
        }
        return ShellExecutionResult(
            ok = false,
            exitCode = 127,
            stdout = "",
            stderr = "Tool '${call.name}' is unavailable or its plugin is disabled.",
            durationMs = 0,
            error = "Tool '${call.name}' is unavailable or disabled in Plugin Center."
        )
    }

    fun buildSystemPrompt(basePrompt: String, config: LlmConfig): String {
        var prompt = basePrompt
        for ((id, plugin) in plugins) {
            if (enabledMap[id] == true && plugin is ContextHookPlugin) {
                prompt = plugin.beforeSystemPrompt(prompt, config)
            }
        }
        return prompt
    }

    /**
     * Returns (injectedSkillsPromptText, activeEnabledSkillsCount) from SkillLibraryPlugin
     * so ContextManager can accurately account for Skill & Tool-Guidance tokens separately.
     */
    fun skillsContextInfo(config: LlmConfig): Pair<String, Int> {
        val plugin = plugins["core.skill_library"]
        if (plugin != null && enabledMap["core.skill_library"] == true && plugin is com.agentdroid.app.plugin.builtin.SkillLibraryPlugin) {
            val snippet = plugin.beforeSystemPrompt("", config)
            return snippet to plugin.enabledSkillCount()
        }
        return "" to 0
    }

    suspend fun runAggregatedSelfCheck(
        config: LlmConfig,
        onStageStart: (Int, String) -> Unit = { _, _ -> }
    ): SelfCheckReport {
        val t0 = System.currentTimeMillis()
        val results = mutableListOf<SelfCheckStageResult>()
        var idx = 1
        for ((id, plugin) in plugins) {
            if (enabledMap[id] != true) continue
            onStageStart(idx, plugin.descriptor.id)
            val probe = try {
                plugin.selfCheckProbe(idx, config)
            } catch (e: Exception) {
                SelfCheckStageResult(
                    index = idx,
                    id = plugin.descriptor.id,
                    title = plugin.descriptor.name,
                    status = CheckStatus.FAIL,
                    durationMs = 0,
                    detail = "Plugin probe threw ${e.javaClass.simpleName}: ${e.message}"
                )
            }
            if (probe != null) {
                results.add(probe)
                lastProbeMap[id] = probe
                idx++
            }
        }
        emitStates()
        return SelfCheckReport(
            stages = results,
            totalDurationMs = System.currentTimeMillis() - t0
        )
    }

    private fun emitStates() {
        _states.value = plugins.values.map { p ->
            val id = p.descriptor.id
            val probe = lastProbeMap[id]
            PluginState(
                descriptor = p.descriptor,
                enabled = enabledMap[id] == true,
                toolNames = if (p is ToolProviderPlugin) p.tools().map { it.name } else emptyList(),
                lastProbeStatus = probe?.status,
                lastProbeDetail = probe?.detail,
                lastProbeMs = probe?.durationMs
            )
        }
    }
}

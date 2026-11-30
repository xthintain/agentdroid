package com.agentdroid.app.plugin

import com.agentdroid.app.model.CheckStatus
import com.agentdroid.app.model.LlmConfig
import com.agentdroid.app.model.SelfCheckStageResult
import com.agentdroid.app.model.ShellExecutionResult
import com.agentdroid.app.model.ToolCall
import com.agentdroid.app.model.ToolDefinition

enum class PluginCategory(val label: String) {
    RUNTIME("运行时与执行"),
    WORKSPACE("工作区与索引"),
    MODEL("模型与协议"),
    CONTEXT("上下文与技能"),
    SYSTEM("系统与可观测")
}

data class PluginDescriptor(
    val id: String,
    val name: String,
    val version: String,
    val category: PluginCategory,
    val description: String,
    val enabledByDefault: Boolean = true,
    val isCore: Boolean = false
)

data class PluginState(
    val descriptor: PluginDescriptor,
    val enabled: Boolean,
    val toolNames: List<String> = emptyList(),
    val lastProbeStatus: CheckStatus? = null,
    val lastProbeDetail: String? = null,
    val lastProbeMs: Long? = null
)

interface AgentPlugin {
    val descriptor: PluginDescriptor
    fun onEnable() {}
    fun onDisable() {}
    suspend fun selfCheckProbe(index: Int, config: LlmConfig): SelfCheckStageResult? = null
}

interface ToolProviderPlugin : AgentPlugin {
    fun tools(): List<ToolDefinition>
    suspend fun dispatch(call: ToolCall): ShellExecutionResult
}

interface ContextHookPlugin : AgentPlugin {
    fun beforeSystemPrompt(basePrompt: String, config: LlmConfig): String = basePrompt
}

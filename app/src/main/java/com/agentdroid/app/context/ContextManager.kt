package com.agentdroid.app.context

import com.agentdroid.app.llm.LlmClient
import com.agentdroid.app.model.AgentMessage
import com.agentdroid.app.model.ContextStats
import com.agentdroid.app.model.LlmConfig
import com.agentdroid.app.model.Role
import com.agentdroid.app.model.ToolDefinition

/**
 * Manages conversation context budget and automatic/manual Context Compaction.
 * Preserves:
 * 1. The System Prompt (index 0)
 * 2. Recent N messages WITHOUT ever splitting an assistant(tool_calls) / tool result pair
 * Compresses older turns into a structured `[Compacted Context Summary]` message via LLM,
 * with a deterministic local extractive fallback so compaction never fails offline.
 */
class ContextManager(
    private val keepRecentMessages: Int = 6
) {
    private val messages = mutableListOf<AgentMessage>()
    private var compactionCount: Int = 0

    fun reset(systemPrompt: String) {
        messages.clear()
        compactionCount = 0
        messages.add(AgentMessage(role = Role.SYSTEM, content = systemPrompt))
    }

    fun restore(systemPrompt: String, persistedMessages: List<AgentMessage>, persistedCompactionCount: Int = 0) {
        messages.clear()
        compactionCount = persistedCompactionCount
        messages.add(AgentMessage(role = Role.SYSTEM, content = systemPrompt))
        messages.addAll(persistedMessages.filter { it.role != Role.SYSTEM })
    }

    fun ensureSystemPrompt(systemPrompt: String) {
        if (messages.isEmpty()) {
            messages.add(AgentMessage(role = Role.SYSTEM, content = systemPrompt))
        } else if (messages[0].role == Role.SYSTEM) {
            messages[0] = messages[0].copy(content = systemPrompt)
        } else {
            messages.add(0, AgentMessage(role = Role.SYSTEM, content = systemPrompt))
        }
    }

    fun append(message: AgentMessage) {
        messages.add(message)
    }

    fun snapshot(): List<AgentMessage> = messages.toList()

    fun estimateTokens(text: String): Int {
        if (text.isEmpty()) return 0
        var cjk = 0
        var ascii = 0
        for (ch in text) {
            if (ch.code > 0x2E80) cjk++ else ascii++
        }
        // Approx: ~1.5 chars per token for CJK, ~4 chars per token for ASCII
        return ((cjk / 1.5) + (ascii / 4.0)).toInt().coerceAtLeast(1)
    }

    fun estimateMessageTokens(msg: AgentMessage): Int {
        var total = 6 + estimateTokens(msg.content)
        for (tc in msg.toolCalls) {
            total += 8 + estimateTokens(tc.name) + estimateTokens(tc.argumentsJson)
        }
        return total
    }

    fun estimateToolSchemasTokens(tools: List<ToolDefinition>): Int {
        if (tools.isEmpty()) return 0
        var total = 16
        for (t in tools) {
            total += 12 + estimateTokens(t.name) + estimateTokens(t.description) + estimateTokens(t.parametersSchema.toString())
        }
        return total
    }

    fun stats(
        config: LlmConfig,
        activeTools: List<ToolDefinition> = emptyList(),
        skillsPromptSnippet: String = "",
        activeSkillsCount: Int = 0
    ): ContextStats {
        val sysMsg = messages.firstOrNull { it.role == Role.SYSTEM }
        val totalSysTokens = sysMsg?.let { estimateMessageTokens(it) } ?: 0
        val injectedSkillTokens = if (skillsPromptSnippet.isNotBlank()) estimateTokens(skillsPromptSnippet).coerceAtMost(totalSysTokens) else 0
        val pureSystemTokens = (totalSysTokens - injectedSkillTokens).coerceAtLeast(0)

        var loadedSkillToolTokens = 0
        var dialogueTokens = 0
        for (m in messages) {
            if (m.role == Role.SYSTEM) continue
            val tok = estimateMessageTokens(m)
            if (m.role == Role.TOOL && m.toolName == "lookup_skill") {
                loadedSkillToolTokens += tok
            } else {
                dialogueTokens += tok
            }
        }

        val skillsTokens = injectedSkillTokens + loadedSkillToolTokens
        val toolSchemaTokens = estimateToolSchemasTokens(activeTools)
        val est = pureSystemTokens + skillsTokens + toolSchemaTokens + dialogueTokens
        val maxTok = config.maxContextTokens.coerceAtLeast(1024)
        return ContextStats(
            estimatedTokens = est,
            maxContextTokens = maxTok,
            usageRatio = (est.toFloat() / maxTok.toFloat()).coerceIn(0f, 1.5f),
            messageCount = messages.size,
            compactionCount = compactionCount,
            systemPromptTokens = pureSystemTokens,
            skillsTokens = skillsTokens,
            toolSchemaTokens = toolSchemaTokens,
            dialogueTokens = dialogueTokens,
            activeToolsCount = activeTools.size,
            activeSkillsCount = activeSkillsCount
        )
    }

    fun needsCompaction(config: LlmConfig): Boolean {
        val s = stats(config)
        return s.usageRatio >= config.compactionThresholdRatio && messages.size > keepRecentMessages + 2
    }

    suspend fun compactIfNeeded(
        llmClient: LlmClient?,
        config: LlmConfig,
        force: Boolean = false
    ): Boolean {
        if (!force && !needsCompaction(config)) return false
        if (messages.size <= keepRecentMessages + 1) return false

        val systemMsg = messages.firstOrNull { it.role == Role.SYSTEM }
        val nonSystem = messages.filter { it.role != Role.SYSTEM }
        if (nonSystem.size <= keepRecentMessages) return false

        // Find safe split index that does NOT orphan any Role.TOOL message from its preceding Assistant(toolCalls)
        var splitIdx = (nonSystem.size - keepRecentMessages).coerceAtLeast(1)
        while (splitIdx > 0 && nonSystem[splitIdx].role == Role.TOOL) {
            splitIdx--
        }
        if (splitIdx <= 0) return false

        val toCompact = nonSystem.subList(0, splitIdx)
        val toKeep = nonSystem.subList(splitIdx, nonSystem.size)

        val summaryBody = summarizeViaLlmOrFallback(toCompact, llmClient, config)
        val summaryMsg = AgentMessage(
            role = Role.USER,
            content = "[Compacted Context Summary #${compactionCount + 1}]\n$summaryBody",
            isCompactedSummary = true
        )

        messages.clear()
        if (systemMsg != null) messages.add(systemMsg)
        messages.add(summaryMsg)
        messages.addAll(toKeep)
        compactionCount++
        return true
    }

    private suspend fun summarizeViaLlmOrFallback(
        olderMessages: List<AgentMessage>,
        llmClient: LlmClient?,
        config: LlmConfig
    ): String {
        val transcript = buildString {
            for (m in olderMessages) {
                append('[').append(m.role.name).append(']')
                if (m.toolName != null) append('(').append(m.toolName).append(')')
                append(": ")
                if (m.toolCalls.isNotEmpty()) {
                    append("tool_calls=").append(m.toolCalls.joinToString { "${it.name}(${it.argumentsJson.take(120)})" })
                    if (m.content.isNotBlank()) append(" | ")
                }
                append(m.content.take(600))
                append('\n')
            }
        }

        if (llmClient != null && config.baseUrl.isNotBlank()) {
            try {
                val prompt = listOf(
                    AgentMessage(
                        role = Role.SYSTEM,
                        content = "You are a concise technical session compactor. Summarize the prior Android/Termux agent conversation into bullet points preserving: user goals, verified file paths, commands run, key findings, errors, and open next steps. Keep under 300 words."
                    ),
                    AgentMessage(role = Role.USER, content = transcript)
                )
                val resp = llmClient.chat(prompt, emptyList(), config)
                if (resp.content.isNotBlank()) {
                    return resp.content.trim()
                }
            } catch (_: Exception) {
                // Fall back to deterministic local extractive compaction
            }
        }

        return deterministicSummary(olderMessages)
    }

    private fun deterministicSummary(olderMessages: List<AgentMessage>): String {
        val sb = StringBuilder()
        sb.append("Compressed ").append(olderMessages.size).append(" earlier messages (local extractive fallback):\n")
        for (m in olderMessages) {
            when (m.role) {
                Role.USER -> sb.append("- User: ").append(m.content.replace('\n', ' ').take(160)).append('\n')
                Role.ASSISTANT -> {
                    if (m.toolCalls.isNotEmpty()) {
                        sb.append("- Agent called: ")
                            .append(m.toolCalls.joinToString { "${it.name}(${it.argumentsJson.take(80)})" })
                            .append('\n')
                    } else if (m.content.isNotBlank()) {
                        sb.append("- Assistant: ").append(m.content.replace('\n', ' ').take(160)).append('\n')
                    }
                }
                Role.TOOL -> {
                    val firstLine = m.content.lineSequence().firstOrNull().orEmpty().take(120)
                    sb.append("- Tool[").append(m.toolName ?: "shell").append("]: ").append(firstLine).append('\n')
                }
                Role.SYSTEM -> {}
            }
        }
        return sb.toString().trim()
    }
}

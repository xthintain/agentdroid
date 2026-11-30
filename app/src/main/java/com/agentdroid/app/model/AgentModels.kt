package com.agentdroid.app.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID

enum class Role {
    SYSTEM,
    USER,
    ASSISTANT,
    TOOL
}

@Serializable
data class ToolCall(
    val id: String,
    val name: String,
    val argumentsJson: String
) {
    fun extractDescription(): String? = runCatching {
        val raw = Json.parseToJsonElement(argumentsJson)
            .jsonObject["description"]?.jsonPrimitive?.contentOrNull
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
        raw?.takeIf { it.isNotEmpty() }
    }.getOrNull()

    /**
     * Hidden model-provided estimate (seconds) for how long a command normally takes.
     * Never displayed in UI; used solely to accurately judge NORMAL / SLOW / SUSPECTED_STUCK.
     */
    fun extractEstimatedDurationSec(): Int? = runCatching {
        val prim = Json.parseToJsonElement(argumentsJson)
            .jsonObject["estimated_duration_sec"]?.jsonPrimitive ?: return@runCatching null
        val sec = prim.intOrNull ?: prim.contentOrNull?.trim()?.toIntOrNull()
        sec?.takeIf { it > 0 }?.coerceIn(1, 1800)
    }.getOrNull()
}

enum class ToolExecutionHealth(val label: String) {
    NORMAL("运行中"),
    SLOW("有点卡"),
    SUSPECTED_STUCK("疑似卡住")
}

object ExecutionHealthEvaluator {
    const val DEFAULT_ESTIMATE_SEC = 15

    fun evaluate(elapsedMs: Long, estimatedDurationSec: Int?): ToolExecutionHealth {
        val estSec = (estimatedDurationSec ?: DEFAULT_ESTIMATE_SEC).coerceIn(2, 1800)
        val slowThresholdMs = maxOf(estSec * 1500L, (estSec + 8) * 1000L)
        val stuckThresholdMs = maxOf(estSec * 2500L, (estSec + 20) * 1000L)
        return when {
            elapsedMs >= stuckThresholdMs -> ToolExecutionHealth.SUSPECTED_STUCK
            elapsedMs >= slowThresholdMs -> ToolExecutionHealth.SLOW
            else -> ToolExecutionHealth.NORMAL
        }
    }
}

data class ToolDefinition(
    val name: String,
    val description: String,
    val parametersSchema: JsonObject
)

data class AgentMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: Role,
    val content: String,
    val toolCalls: List<ToolCall> = emptyList(),
    val toolCallId: String? = null,
    val toolName: String? = null,
    val toolDescription: String? = null,
    val timestampMs: Long = System.currentTimeMillis(),
    val isCompactedSummary: Boolean = false,
    val metaExitCode: Int? = null,
    val metaDurationMs: Long? = null
)

enum class LlmProtocol {
    OPENAI_COMPAT,
    ANTHROPIC_COMPAT
}

data class LlmConfig(
    val providerName: String = "OpenAI Compatible",
    val protocol: LlmProtocol = LlmProtocol.OPENAI_COMPAT,
    val baseUrl: String = "https://api.openai.com/v1",
    val apiKey: String = "",
    val model: String = "gpt-4o-mini",
    val maxContextTokens: Int = 32_000,
    val compactionThresholdRatio: Float = 0.75f,
    val temperature: Double = 0.2,
    val termuxWorkspace: String = "/data/data/com.termux/files/home/agent-space/workspace",
    val agentSpaceRoot: String = "/data/data/com.termux/files/home/agent-space"
)

data class TokenUsage(
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val totalTokens: Int = 0
)

data class LlmResponse(
    val content: String,
    val toolCalls: List<ToolCall> = emptyList(),
    val usage: TokenUsage = TokenUsage(),
    val finishReason: String = "stop"
)

data class ShellExecutionResult(
    val ok: Boolean,
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val durationMs: Long,
    val truncated: Boolean = false,
    val error: String? = null
) {
    fun toToolPayload(): String {
        val sb = StringBuilder()
        sb.append("exit_code=").append(exitCode)
        sb.append(" duration_ms=").append(durationMs)
        if (truncated) sb.append(" truncated=true")
        if (!error.isNullOrBlank()) {
            sb.append("\n[error] ").append(error)
        }
        if (stdout.isNotBlank()) {
            sb.append("\n[stdout]\n").append(stdout)
        }
        if (stderr.isNotBlank()) {
            sb.append("\n[stderr]\n").append(stderr)
        }
        return sb.toString().trim()
    }
}

enum class CheckStatus {
    PASS,
    WARN,
    FAIL
}

data class SelfCheckStageResult(
    val index: Int,
    val id: String,
    val title: String,
    val status: CheckStatus,
    val durationMs: Long,
    val detail: String,
    val remediation: String? = null
)

data class SelfCheckReport(
    val stages: List<SelfCheckStageResult>,
    val totalDurationMs: Long
) {
    val passedCount: Int get() = stages.count { it.status == CheckStatus.PASS }
    val warnCount: Int get() = stages.count { it.status == CheckStatus.WARN }
    val failCount: Int get() = stages.count { it.status == CheckStatus.FAIL }
    val allHealthy: Boolean get() = failCount == 0

    fun toFormattedText(): String = buildString {
        append("Self-Check Summary: ")
            .append(passedCount).append(" PASS, ")
            .append(warnCount).append(" WARN, ")
            .append(failCount).append(" FAIL")
            .append(" (total ").append(totalDurationMs).append("ms)\n")
        for (s in stages) {
            append("\n[").append(s.status.name).append("] ")
                .append(s.index).append(". ").append(s.title)
                .append(" (").append(s.durationMs).append("ms)\n")
                .append("  ").append(s.detail)
            if (!s.remediation.isNullOrBlank()) {
                append("\n  Fix: ").append(s.remediation)
            }
        }
    }.trim()
}

data class ContextStats(
    val estimatedTokens: Int = 0,
    val maxContextTokens: Int = 32_000,
    val usageRatio: Float = 0f,
    val messageCount: Int = 0,
    val compactionCount: Int = 0,
    val systemPromptTokens: Int = 0,
    val skillsTokens: Int = 0,
    val toolSchemaTokens: Int = 0,
    val dialogueTokens: Int = 0,
    val activeToolsCount: Int = 0,
    val activeSkillsCount: Int = 0
)

data class AgentUiState(
    val messages: List<AgentMessage> = emptyList(),
    val contextStats: ContextStats = ContextStats(),
    val isRunning: Boolean = false,
    val activeToolName: String? = null,
    val activeToolDescription: String? = null,
    val activeToolStartedAtMs: Long? = null,
    val activeToolEstimatedDurationSec: Int? = null,
    val streamingContent: String = "",
    val hasEarlierMessages: Boolean = false,
    val lastError: String? = null
)

package com.agentdroid.app.ui

import com.agentdroid.app.model.AgentMessage
import com.agentdroid.app.model.Role
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

data class FollowUpOption(
    val label: String,
    val prompt: String,
    val badge: String,
    val accentIndex: Int // 0 = AccentBlue, 1 = Cyan, 2 = SemanticGreen
)

object FollowUpSuggestionEngine {
    private val TAG_REGEX = Regex("""\s*<!--\s*SUGGESTIONS\s*:\s*(\[[\s\S]*?])\s*-->\s*$""")
    private val PARTIAL_TAG_REGEX = Regex("""\s*<!--\s*SUGGESTIONS[\s\S]*$""")

    /**
     * Strips any completed or in-progress hidden <!--SUGGESTIONS:[...]--> block
     * before rendering assistant markdown in chat or streaming view.
     */
    fun stripSuggestionsTag(raw: String): String {
        if (raw.isEmpty()) return raw
        val stripped = TAG_REGEX.replace(raw, "")
        return PARTIAL_TAG_REGEX.replace(stripped, "").trimEnd()
    }

    /**
     * Parses up to 3 LLM-provided suggestions from the final assistant message,
     * falling back to context-aware smart suggestions when absent or incomplete.
     */
    fun extractOrGenerate(messages: List<AgentMessage>, useRemote: Boolean): List<FollowUpOption> {
        val lastAssistant = messages.lastOrNull { it.role == Role.ASSISTANT && !it.isCompactedSummary }
            ?: return emptyList()
        val raw = lastAssistant.content
        if (stripSuggestionsTag(raw).isBlank()) return emptyList()

        val parsed = parseFromTag(raw)
        val fallback = generateContextualFallback(messages, raw, useRemote)

        val merged = mutableListOf<FollowUpOption>()
        val badges = listOf("继续", "深入", "整理")
        parsed.forEachIndexed { idx, text ->
            if (merged.size < 3) {
                merged += FollowUpOption(
                    label = text.take(22),
                    prompt = text,
                    badge = badges.getOrElse(idx) { "建议" },
                    accentIndex = idx % 3
                )
            }
        }
        for (opt in fallback) {
            if (merged.size >= 3) break
            if (merged.none { it.label == opt.label }) {
                merged += opt.copy(accentIndex = merged.size % 3)
            }
        }
        return merged.take(3)
    }

    private fun parseFromTag(raw: String): List<String> {
        val match = TAG_REGEX.find(raw) ?: return emptyList()
        val jsonArrayStr = match.groupValues.getOrNull(1) ?: return emptyList()
        return runCatching {
            Json.parseToJsonElement(jsonArrayStr).jsonArray
                .mapNotNull { runCatching { it.jsonPrimitive.content.trim() }.getOrNull() }
                .filter { it.isNotBlank() }
                .distinct()
                .take(3)
        }.getOrDefault(emptyList())
    }

    private fun generateContextualFallback(
        messages: List<AgentMessage>,
        assistantText: String,
        useRemote: Boolean
    ): List<FollowUpOption> {
        val recentTools = messages.takeLast(8).filter { it.role == Role.TOOL }
        val hasError = recentTools.any { (it.metaExitCode ?: 0) != 0 } ||
            assistantText.contains("失败") || assistantText.contains("报错") || assistantText.contains("error", ignoreCase = true)
        val hasCodeEdit = recentTools.any {
            val n = it.toolName.orEmpty()
            n.contains("write") || n.contains("patch") || n.contains("edit")
        }
        val hasProbe = recentTools.any {
            val n = it.toolName.orEmpty()
            n.contains("shell") || n.contains("ssh_exec") || n.contains("self_check")
        }

        return when {
            hasError -> listOf(
                FollowUpOption("定位根因并自动修复", "请定位上面报错的根本原因，并直接帮我修复。", "修复", 0),
                FollowUpOption("查看详细日志继续排查", "请进一步收集相关日志和上下文，继续排查异常细节。", "排查", 1),
                FollowUpOption("换一种替代方案重试", "请换一种更稳妥的替代方案重新执行并验证结果。", "重试", 2)
            )
            hasCodeEdit -> listOf(
                FollowUpOption("运行测试验证本次改动", "请运行相关测试或校验命令，验证刚才的改动是否正常。", "验证", 0),
                FollowUpOption("检查变更与潜在隐患", "请审查刚才修改的代码，检查是否有边界条件或遗漏。", "审查", 1),
                FollowUpOption("继续下一步优化", "基于当前结果，请直接继续推进下一步优化。", "推进", 2)
            )
            useRemote -> listOf(
                FollowUpOption("检查远端服务与端口状态", "请检查远端主机当前关键服务进程与端口监听状态。", "远端", 0),
                FollowUpOption("拉取关键日志深入分析", "请读取远端相关日志并帮我提炼关键问题。", "日志", 1),
                FollowUpOption("汇总结论并给运维建议", "请汇总本次远端排查结论，并给出下一步运维建议。", "总结", 2)
            )
            hasProbe -> listOf(
                FollowUpOption("汇总关键结论与建议", "请把上面的探测结果整理成清晰结论，并给出下一步建议。", "总结", 0),
                FollowUpOption("继续深入排查细节", "请针对上面发现的关键点继续深入排查更多细节。", "深入", 1),
                FollowUpOption("导出排查报告到工作区", "请将本次排查结果整理为 Markdown 报告保存到当前工作区。", "保存", 2)
            )
            else -> listOf(
                FollowUpOption("展开详细执行步骤", "请把上面的方案展开为可直接执行的详细步骤。", "展开", 0),
                FollowUpOption("直接帮我自动执行", "请直接按你建议的方案帮我执行并汇报结果。", "执行", 1),
                FollowUpOption("提炼要点与下一步建议", "请提炼核心要点，并给出最优先的下一步行动。", "总结", 2)
            )
        }
    }
}

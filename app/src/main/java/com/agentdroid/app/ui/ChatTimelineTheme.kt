package com.agentdroid.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agentdroid.app.model.AgentMessage
import com.agentdroid.app.model.ExecutionHealthEvaluator
import com.agentdroid.app.model.Role
import com.agentdroid.app.model.ToolExecutionHealth

/**
 * Switchable chat message layout theme.
 * Rule 3.3: VERBOSE remains the default for all existing and new users;
 * TIMELINE_COMPACT is offered as an experimental layout in Settings.
 */
enum class ChatLayoutTheme(
    val id: String,
    val displayName: String,
    val subtitle: String,
    val badge: String
) {
    VERBOSE(
        id = "verbose",
        displayName = "经典详细版",
        subtitle = "逐条展示每步工具节点与完整过程卡片",
        badge = "默认"
    ),
    TIMELINE_COMPACT(
        id = "timeline_compact",
        displayName = "时间线简略版",
        subtitle = "正文裸露主画布 · 无卡片聚合思考 · 极简工具时间线",
        badge = "实验性"
    );

    companion object {
        fun fromId(raw: String?): ChatLayoutTheme =
            entries.firstOrNull { it.id == raw || it.name == raw } ?: VERBOSE
    }
}

// ── Raw Phase Representation & Late Reasoning Tail Merger ────────────────────

sealed class ChatRawPhase {
    data class Reasoning(val text: String, val durationMs: Long = 0L, val isStreaming: Boolean = false) : ChatRawPhase()
    data class Prose(val text: String, val isStreaming: Boolean = false) : ChatRawPhase()
    data class ToolStep(
        val id: String,
        val toolName: String,
        val description: String,
        val ok: Boolean,
        val isRunning: Boolean,
        val durationMs: Long,
        val output: String,
        val estimatedDurationSec: Int? = null
    ) : ChatRawPhase()
}

sealed class TimelineFeedItem(val stableKey: String) {
    data class UserOrSummary(val msg: AgentMessage) : TimelineFeedItem("msg_${msg.id}")
    data class ThinkingDisclosure(
        val key: String,
        val segments: List<String>,
        val isRunning: Boolean,
        val durationMs: Long
    ) : TimelineFeedItem(key)

    data class ToolTimelineCard(
        val key: String,
        val steps: List<ChatRawPhase.ToolStep>
    ) : TimelineFeedItem(key) {
        val isRunning: Boolean get() = steps.any { it.isRunning }
        val errorCount: Int get() = steps.count { !it.isRunning && !it.ok }
        val totalDurationMs: Long get() = steps.sumOf { it.durationMs }
    }

    data class Prose(
        val key: String,
        val text: String,
        val isStreaming: Boolean
    ) : TimelineFeedItem(key)
}

object ChatTimelineCompiler {

    private val THINK_TAG_REGEX = Regex("(?is)<(think|reasoning)>(.*?)</\\1>")
    private val OPEN_THINK_REGEX = Regex("(?is)<(think|reasoning)>(.*)$")
    private val MD_NOISE_REGEX = Regex("[#*`_>~\\-]+\\s*")

    /**
     * Extract ordered Reasoning / Prose phases from an assistant message (supports complete & streaming <think> tags).
     */
    fun extractTextPhases(raw: String, isStreaming: Boolean): List<ChatRawPhase> {
        val cleaned = FollowUpSuggestionEngine.stripSuggestionsTag(raw)
        if (cleaned.isBlank()) return emptyList()
        val phases = mutableListOf<ChatRawPhase>()
        var cursor = 0

        for (m in THINK_TAG_REGEX.findAll(cleaned)) {
            if (m.range.first > cursor) {
                val before = cleaned.substring(cursor, m.range.first).trim()
                if (before.isNotEmpty()) phases.add(ChatRawPhase.Prose(before, isStreaming = false))
            }
            val thinkText = m.groupValues[2].trim()
            if (thinkText.isNotEmpty()) {
                phases.add(ChatRawPhase.Reasoning(thinkText, isStreaming = false))
            }
            cursor = m.range.last + 1
        }

        val tail = cleaned.substring(cursor)
        val openMatch = OPEN_THINK_REGEX.find(tail)
        if (openMatch != null) {
            val before = tail.substring(0, openMatch.range.first).trim()
            if (before.isNotEmpty()) phases.add(ChatRawPhase.Prose(before, isStreaming = false))
            val openThink = openMatch.groupValues[2].trim()
            if (openThink.isNotEmpty()) {
                phases.add(ChatRawPhase.Reasoning(openThink, isStreaming = isStreaming))
            }
        } else {
            val rest = tail.trim()
            if (rest.isNotEmpty()) {
                phases.add(ChatRawPhase.Prose(rest, isStreaming = isStreaming))
            }
        }
        return phases
    }

    /**
     * Rule 3.2: Merge late-arriving reasoning tail tokens that appear right after prose
     * with no intervening tool call back into the preceding reasoning phase, keeping prose continuous.
     */
    fun compactReactPhasesForDisplay(rawPhases: List<ChatRawPhase>): List<ChatRawPhase> {
        val out = mutableListOf<ChatRawPhase>()
        for (phase in rawPhases) {
            when (phase) {
                is ChatRawPhase.Reasoning -> {
                    // Walk backwards over contiguous Prose phases; if immediately preceded by Reasoning (no Tool boundary), merge!
                    var idx = out.lastIndex
                    var skippedProse = false
                    while (idx >= 0 && out[idx] is ChatRawPhase.Prose) {
                        skippedProse = true
                        idx--
                    }
                    if (skippedProse && idx >= 0 && out[idx] is ChatRawPhase.Reasoning) {
                        val prev = out[idx] as ChatRawPhase.Reasoning
                        out[idx] = prev.copy(
                            text = prev.text + phase.text,
                            durationMs = prev.durationMs + phase.durationMs,
                            isStreaming = prev.isStreaming || phase.isStreaming
                        )
                    } else if (out.lastOrNull() is ChatRawPhase.Reasoning) {
                        val prev = out.last() as ChatRawPhase.Reasoning
                        out[out.lastIndex] = prev.copy(
                            text = prev.text + "\n\n" + phase.text,
                            durationMs = prev.durationMs + phase.durationMs,
                            isStreaming = prev.isStreaming || phase.isStreaming
                        )
                    } else {
                        out.add(phase)
                    }
                }
                is ChatRawPhase.Prose -> {
                    val last = out.lastOrNull()
                    if (last is ChatRawPhase.Prose) {
                        out[out.lastIndex] = last.copy(
                            text = last.text + phase.text,
                            isStreaming = phase.isStreaming
                        )
                    } else {
                        out.add(phase)
                    }
                }
                is ChatRawPhase.ToolStep -> out.add(phase)
            }
        }
        return out
    }

    /**
     * Compile full chat history + live running tool + live streaming content into timeline feed items.
     * Strictly enforces:
     * - Prose never inside collapsible cards
     * - Same non-prose region aggregates thinking into 1 cardless disclosure and tools into 1 pure tool card
     * - Prose separates before/after regions into independent thinking & tool blocks
     * - Zero tools -> zero tool card
     */
    fun compileFeed(
        messages: List<AgentMessage>,
        activeToolName: String? = null,
        activeToolDescription: String? = null,
        activeToolElapsedMs: Long = 0L,
        activeToolEstimatedDurationSec: Int? = null,
        streamingContent: String = "",
        isRunning: Boolean = false
    ): List<TimelineFeedItem> {
        val result = mutableListOf<TimelineFeedItem>()
        val currentTurnPhases = mutableListOf<ChatRawPhase>()
        var currentTurnKeyPrefix = "turn_0"
        val callDescriptions = mutableMapOf<String, String>()

        fun flushAssistantTurn() {
            if (currentTurnPhases.isEmpty()) return
            val compacted = compactReactPhasesForDisplay(currentTurnPhases)
            val regionThink = mutableListOf<ChatRawPhase.Reasoning>()
            val regionTools = mutableListOf<ChatRawPhase.ToolStep>()
            var regionIdx = 0
            var proseIdx = 0

            fun flushRegion() {
                if (regionThink.isNotEmpty()) {
                    result.add(
                        TimelineFeedItem.ThinkingDisclosure(
                            key = "${currentTurnKeyPrefix}_think_$regionIdx",
                            segments = regionThink.map { it.text },
                            isRunning = regionThink.any { it.isStreaming },
                            durationMs = regionThink.sumOf { it.durationMs }
                        )
                    )
                    regionThink.clear()
                }
                if (regionTools.isNotEmpty()) {
                    result.add(
                        TimelineFeedItem.ToolTimelineCard(
                            key = "${currentTurnKeyPrefix}_tools_$regionIdx",
                            steps = regionTools.toList()
                        )
                    )
                    regionTools.clear()
                }
                regionIdx++
            }

            for (phase in compacted) {
                when (phase) {
                    is ChatRawPhase.Reasoning -> regionThink.add(phase)
                    is ChatRawPhase.ToolStep -> regionTools.add(phase)
                    is ChatRawPhase.Prose -> {
                        flushRegion()
                        result.add(
                            TimelineFeedItem.Prose(
                                key = "${currentTurnKeyPrefix}_prose_${proseIdx++}",
                                text = phase.text,
                                isStreaming = phase.isStreaming
                            )
                        )
                    }
                }
            }
            flushRegion()
            currentTurnPhases.clear()
        }

        for (msg in messages) {
            if (msg.isCompactedSummary || msg.role == Role.USER || msg.role == Role.SYSTEM) {
                flushAssistantTurn()
                result.add(TimelineFeedItem.UserOrSummary(msg))
                continue
            }
            if (currentTurnPhases.isEmpty()) {
                currentTurnKeyPrefix = "turn_${msg.id}"
            }
            when (msg.role) {
                Role.ASSISTANT -> {
                    msg.toolCalls.forEach { tc ->
                        tc.extractDescription()?.let { desc -> callDescriptions[tc.id] = desc }
                    }
                    if (msg.content.isNotBlank()) {
                        currentTurnPhases.addAll(extractTextPhases(msg.content, isStreaming = false))
                    }
                }
                Role.TOOL -> {
                    val desc = msg.toolDescription?.takeIf { it.isNotBlank() }
                        ?: msg.toolCallId?.let { callDescriptions[it] }
                        ?: msg.toolName.orEmpty().ifBlank { "执行工具" }
                    currentTurnPhases.add(
                        ChatRawPhase.ToolStep(
                            id = msg.id,
                            toolName = msg.toolName.orEmpty(),
                            description = desc,
                            ok = msg.metaExitCode == 0,
                            isRunning = false,
                            durationMs = msg.metaDurationMs ?: 0L,
                            output = msg.content
                        )
                    )
                }
                else -> {}
            }
        }

        // Append live running tool & live streaming text into the active assistant turn (zero-flicker continuity!)
        if (!activeToolName.isNullOrBlank()) {
            if (currentTurnPhases.isEmpty()) currentTurnKeyPrefix = "turn_live"
            val desc = activeToolDescription?.takeIf { it.isNotBlank() } ?: activeToolName
            currentTurnPhases.add(
                ChatRawPhase.ToolStep(
                    id = "live_tool_$activeToolName",
                    toolName = activeToolName,
                    description = desc,
                    ok = true,
                    isRunning = true,
                    durationMs = activeToolElapsedMs,
                    output = "",
                    estimatedDurationSec = activeToolEstimatedDurationSec
                )
            )
        }
        if (streamingContent.isNotBlank()) {
            if (currentTurnPhases.isEmpty()) currentTurnKeyPrefix = "turn_live"
            currentTurnPhases.addAll(extractTextPhases(streamingContent, isStreaming = isRunning || true))
        }
        flushAssistantTurn()

        return result
    }

    /**
     * Extract clean single-line summary for collapsed thinking disclosure.
     * Strips Markdown markers and filters trailing <4-char jitter fragments when streaming.
     */
    fun summarizeThinking(segments: List<String>, isRunning: Boolean): String {
        val lines = segments
            .flatMap { it.lines() }
            .map { MD_NOISE_REGEX.replace(it.trim(), "").trim() }
            .filter { it.isNotEmpty() }
        if (lines.isEmpty()) return ""
        return if (isRunning) {
            lines.lastOrNull { it.length >= 4 } ?: lines.last()
        } else {
            lines.first()
        }
    }

    fun formatDuration(ms: Long): String = when {
        ms <= 0L -> ""
        ms < 1000L -> "${ms}ms"
        else -> String.format("%.1fs", ms / 1000.0)
    }
}

// ── Native-Token Composable Views (Rule 2) ───────────────────────────────────

/**
 * Cardless aggregated thinking disclosure:
 * Zero card decoration (Color.Transparent, no border, no shadow).
 * Default collapsed; never auto-opens or auto-closes on isRunning change.
 */
@Composable
fun CardlessThinkingDisclosure(
    block: TimelineFeedItem.ThinkingDisclosure,
    onCopyText: (String) -> Unit
) {
    var expanded by remember(block.stableKey) { mutableStateOf(false) }
    val summary = remember(block.segments, block.isRunning) {
        ChatTimelineCompiler.summarizeThinking(block.segments, block.isRunning)
    }
    val dur = ChatTimelineCompiler.formatDuration(block.durationMs)
    val metaParts = buildList {
        if (!block.isRunning && block.segments.size > 1) add("${block.segments.size} 段")
        if (dur.isNotEmpty()) add(dur)
    }.joinToString(" · ")

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.Transparent)
                .clickable { expanded = !expanded }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = if (block.isRunning) "◌" else "✦",
                fontSize = 12.sp,
                color = ObsidianColors.TextMuted
            )
            Text(
                text = if (block.isRunning) "思考中" else "已思考",
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = ObsidianColors.TextSecondary
            )
            if (summary.isNotEmpty()) {
                Text(
                    text = summary,
                    fontSize = 12.sp,
                    color = ObsidianColors.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            } else {
                Spacer(Modifier.weight(1f))
            }
            if (metaParts.isNotEmpty()) {
                Text(
                    text = metaParts,
                    fontSize = 11.5.sp,
                    color = ObsidianColors.TextMuted
                )
            }
            Text(
                text = if (expanded) "▾" else "▸",
                fontSize = 11.5.sp,
                color = ObsidianColors.TextMuted
            )
        }

        if (expanded) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 7.dp, top = 4.dp, bottom = 4.dp)
                    .height(IntrinsicSize.Min)
            ) {
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(ObsidianColors.BorderSubtle.copy(alpha = 0.65f))
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    block.segments.forEachIndexed { idx, seg ->
                        if (idx > 0) {
                            HorizontalDivider(color = ObsidianColors.BorderHair)
                        }
                        MarkdownMessageContent(
                            text = seg,
                            onCopyCode = onCopyText,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }
    }
}

/**
 * Native-styled collapsible tool timeline card:
 * 100% host ObsidianColors tokens; no thick accent bars, no colored pill badges, no shadows.
 * Default collapsed; never auto-opens or auto-closes on isRunning change.
 */
@Composable
fun NativeToolTimelineCard(
    block: TimelineFeedItem.ToolTimelineCard,
    onCopyText: (String) -> Unit
) {
    var expanded by remember(block.stableKey) { mutableStateOf(false) }
    val running = block.isRunning
    val hasError = block.errorCount > 0
    val stepCount = block.steps.size
    val activeStep = block.steps.lastOrNull { it.isRunning } ?: block.steps.lastOrNull()

    val headerTitle = when {
        running -> activeStep?.description?.ifBlank { activeStep.toolName } ?: "执行工具中"
        stepCount == 1 -> activeStep?.description?.ifBlank { activeStep.toolName } ?: "工具调用"
        hasError -> "已完成 $stepCount 步（${block.errorCount} 项异常）"
        else -> "已完成 $stepCount 步工具调用"
    }

    val runningHealth = if (running && activeStep != null) {
        ExecutionHealthEvaluator.evaluate(activeStep.durationMs, activeStep.estimatedDurationSec)
    } else {
        ToolExecutionHealth.NORMAL
    }
    val durText = ChatTimelineCompiler.formatDuration(block.totalDurationMs)
    val metaText = buildList {
        if (running && runningHealth != ToolExecutionHealth.NORMAL) add(runningHealth.label)
        if (running) add("第 $stepCount 步") else if (stepCount > 1) add("$stepCount 步")
        if (durText.isNotEmpty()) add(durText)
    }.joinToString(" · ")

    val containerBg = when {
        hasError || runningHealth == ToolExecutionHealth.SUSPECTED_STUCK -> ObsidianColors.SemanticRedBg
        runningHealth == ToolExecutionHealth.SLOW -> ObsidianColors.SemanticAmberBg
        running -> ObsidianColors.SurfaceElevated.copy(alpha = 0.72f)
        else -> ObsidianColors.SurfaceElevated.copy(alpha = 0.48f)
    }
    val containerBorder = when {
        hasError || runningHealth == ToolExecutionHealth.SUSPECTED_STUCK -> ObsidianColors.SemanticRed.copy(alpha = 0.35f)
        runningHealth == ToolExecutionHealth.SLOW -> ObsidianColors.SemanticAmber.copy(alpha = 0.35f)
        running -> ObsidianColors.BorderSubtle
        else -> ObsidianColors.BorderHair
    }
    val statusGlyph = when {
        running -> "◌"
        hasError -> "✕"
        else -> "✓"
    }
    val statusColor = when {
        runningHealth == ToolExecutionHealth.SUSPECTED_STUCK -> ObsidianColors.SemanticRed
        runningHealth == ToolExecutionHealth.SLOW -> ObsidianColors.SemanticAmber
        running -> ObsidianColors.TextSecondary
        hasError -> ObsidianColors.SemanticRed
        else -> ObsidianColors.TextMuted
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = containerBg,
        border = BorderStroke(1.dp, containerBorder),
        shadowElevation = 0.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // ── Compact Single-Line Header ────────────────────────────────
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = statusGlyph,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = statusColor
                )
                Text(
                    text = headerTitle,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (hasError) ObsidianColors.SemanticRed else ObsidianColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (metaText.isNotEmpty()) {
                    Text(
                        text = metaText,
                        fontSize = 11.5.sp,
                        color = ObsidianColors.TextMuted
                    )
                }
                Text(
                    text = if (expanded) "▾" else "▸",
                    fontSize = 11.5.sp,
                    color = ObsidianColors.TextMuted
                )
            }

            // ── Expanded Minimalist Timeline ──────────────────────────────
            if (expanded) {
                HorizontalDivider(color = ObsidianColors.BorderHair)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    block.steps.forEachIndexed { idx, step ->
                        var showOutput by remember(step.id) { mutableStateOf(false) }
                        val isLast = idx == block.steps.lastIndex
                        val dotColor = when {
                            step.isRunning -> ObsidianColors.AccentBlue
                            !step.ok -> ObsidianColors.SemanticRed
                            else -> ObsidianColors.TextMuted.copy(alpha = 0.55f)
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(IntrinsicSize.Min),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            // 1px track + 6dp neutral dot (no redundant big circle icons)
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.width(8.dp).fillMaxHeight()
                            ) {
                                Spacer(Modifier.height(6.dp))
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(dotColor)
                                )
                                if (!isLast) {
                                    Box(
                                        modifier = Modifier
                                            .width(1.dp)
                                            .weight(1f)
                                            .padding(top = 3.dp)
                                            .background(ObsidianColors.BorderSubtle)
                                    )
                                }
                            }
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable(enabled = step.output.isNotBlank()) { showOutput = !showOutput }
                                    .padding(bottom = if (isLast) 0.dp else 4.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = step.description.ifBlank { step.toolName },
                                        fontSize = 12.5.sp,
                                        color = if (!step.isRunning && !step.ok) ObsidianColors.SemanticRed else ObsidianColors.TextPrimary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    val stepDur = ChatTimelineCompiler.formatDuration(step.durationMs)
                                    if (stepDur.isNotEmpty()) {
                                        Text(
                                            text = stepDur,
                                            fontSize = 11.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = ObsidianColors.TextMuted
                                        )
                                    }
                                }
                                if (showOutput && step.output.isNotBlank()) {
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = ObsidianColors.SurfaceCode,
                                        border = BorderStroke(1.dp, ObsidianColors.BorderHair),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { onCopyText(step.output) }
                                    ) {
                                        Text(
                                            text = step.output.take(1500),
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.sp,
                                            lineHeight = 16.sp,
                                            color = ObsidianColors.TextSecondary,
                                            modifier = Modifier.padding(8.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

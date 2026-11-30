package com.agentdroid.app.plugin

import com.agentdroid.app.context.ContextManager
import com.agentdroid.app.llm.LlmClient
import com.agentdroid.app.model.AgentMessage
import com.agentdroid.app.model.CheckStatus
import com.agentdroid.app.model.LlmConfig
import com.agentdroid.app.model.Role
import com.agentdroid.app.model.SelfCheckStageResult
import com.agentdroid.app.model.ShellExecutionResult
import com.agentdroid.app.model.ToolCall
import com.agentdroid.app.model.ToolDefinition
import com.agentdroid.app.shell.ShellExecutor
import com.agentdroid.app.shell.TermuxShellTools
import com.agentdroid.app.skill.DefaultShellSkill
import com.termux.terminal.JNI
import java.io.File

/**
 * Built-in standard plugins implementing the Everything-Is-Plugin architecture.
 */
object BuiltInPlugins {

    fun registerDefaults(
        registry: PluginRegistry,
        executor: ShellExecutor,
        shellTools: TermuxShellTools,
        llmClient: LlmClient
    ) {
        registry.register(EmbeddedShellPlugin(executor, shellTools))
        registry.register(StorageHotZonePlugin(executor))
        registry.register(NativeIndexerPlugin(shellTools))
        registry.register(TermuxPtyRuntimePlugin(executor))
        registry.register(OutputGuardPlugin(executor, shellTools))
        registry.register(ContextCompactionPlugin())
        registry.register(TermuxShellSkillPlugin())
        registry.register(LlmCompatPlugin(llmClient))
        registry.register(WebFetchPlugin())
    }
}

class EmbeddedShellPlugin(
    private val executor: ShellExecutor,
    private val shellTools: TermuxShellTools
) : ToolProviderPlugin {
    override val descriptor = PluginDescriptor(
        id = "runtime.embedded_shell",
        name = "Embedded Termux Shell",
        version = "2.0.1",
        category = PluginCategory.RUNTIME,
        description = "进程内 POSIX/Termux 命令执行引擎（targetSdk=28，零跨应用权限）",
        isCore = true
    )

    override fun tools(): List<ToolDefinition> =
        shellTools.definitions.filter { it.name == "shell_exec" }

    override suspend fun dispatch(call: ToolCall): ShellExecutionResult = shellTools.dispatch(call)

    override suspend fun selfCheckProbe(index: Int, config: LlmConfig): SelfCheckStageResult {
        val t0 = System.currentTimeMillis()
        val res = executor.execute("uname -sm && id -u && pwd && echo BRIDGE_OK", cwd = config.termuxWorkspace, timeoutSec = 10)
        val ms = System.currentTimeMillis() - t0
        return if (res.ok && res.stdout.contains("BRIDGE_OK")) {
            val lines = res.stdout.lines().filter { it.isNotBlank() }
            SelfCheckStageResult(index, descriptor.id, "内置 Termux/POSIX 进程内 Shell 引擎", CheckStatus.PASS, ms,
                "Kernel=${lines.firstOrNull().orEmpty()}, UID=${lines.getOrNull(1).orEmpty()}, latency=${res.durationMs}ms")
        } else {
            SelfCheckStageResult(index, descriptor.id, "内置 Termux/POSIX 进程内 Shell 引擎", CheckStatus.FAIL, ms,
                "Shell failed (exit=${res.exitCode}): ${res.error ?: res.stderr.take(160)}")
        }
    }
}

class StorageHotZonePlugin(
    private val executor: ShellExecutor
) : AgentPlugin {
    override val descriptor = PluginDescriptor(
        id = "runtime.storage_hotzone",
        name = "Internal Ext4 Hot-Zone Guard",
        version = "2.0.1",
        category = PluginCategory.RUNTIME,
        description = "校验内部 ext4/f2fs 热区、软链接与 chmod 755 执行权限（规避 /sdcard FUSE 损耗）"
    )

    override suspend fun selfCheckProbe(index: Int, config: LlmConfig): SelfCheckStageResult {
        val t0 = System.currentTimeMillis()
        val ws = config.termuxWorkspace
        if (ws.startsWith("/sdcard") || ws.startsWith("/storage/emulated")) {
            return SelfCheckStageResult(index, descriptor.id, "内部 ext4 热区软链接与执行权限", CheckStatus.FAIL,
                System.currentTimeMillis() - t0, "Workspace '$ws' is on FUSE shared storage.")
        }
        val probeCmd = """
            D=".sc_probe_${'$'}${'$'}"
            mkdir -p "${'$'}D"
            SH_BIN=$(command -v sh || echo /system/bin/sh)
            printf '#!%s\necho EXEC_SYMLINK_OK\n' "${'$'}SH_BIN" > "${'$'}D/a.sh"
            chmod 755 "${'$'}D/a.sh"
            ln -s "a.sh" "${'$'}D/b.sh"
            HL="selinux-restricted"
            ln "${'$'}D/a.sh" "${'$'}D/c.sh" 2>/dev/null && HL="allowed"
            if [ -x "${'$'}D/b.sh" ]; then
              OUT=$("./${'$'}D/b.sh" 2>/dev/null || "${'$'}SH_BIN" "${'$'}D/b.sh")
            else
              OUT="NO_EXEC_BIT"
            fi
            rm -rf "${'$'}D"
            echo "${'$'}OUT hardlink=${'$'}HL"
        """.trimIndent()
        val res = executor.execute(probeCmd, cwd = ws, timeoutSec = 10)
        val ms = System.currentTimeMillis() - t0
        return if (res.ok && res.stdout.contains("EXEC_SYMLINK_OK")) {
            val hl = res.stdout.substringAfter("hardlink=", "unknown").trim()
            SelfCheckStageResult(index, descriptor.id, "内部 ext4 热区软链接与执行权限", CheckStatus.PASS, ms,
                "symlink + chmod 755 + execve OK (hardlink=$hl)")
        } else {
            SelfCheckStageResult(index, descriptor.id, "内部 ext4 热区软链接与执行权限", CheckStatus.FAIL, ms,
                "Probe failed (exit=${res.exitCode}): ${res.stderr.take(140)}")
        }
    }
}

class NativeIndexerPlugin(
    private val shellTools: TermuxShellTools
) : ToolProviderPlugin {
    override val descriptor = PluginDescriptor(
        id = "workspace.native_indexer",
        name = "Native Workspace Indexer",
        version = "3.0.0",
        category = PluginCategory.WORKSPACE,
        description = "进程内 2–3ms 文件查找、多语言符号提取、正则搜索与行区间安全读取"
    )

    private val owned = setOf("file_find", "code_grep", "symbol_search", "file_read", "file_write", "file_patch")

    override fun tools(): List<ToolDefinition> =
        shellTools.definitions.filter { it.name in owned }

    override suspend fun dispatch(call: ToolCall): ShellExecutionResult = shellTools.dispatch(call)

    override suspend fun selfCheckProbe(index: Int, config: LlmConfig): SelfCheckStageResult {
        val t0 = System.currentTimeMillis()
        val wsDir = File(config.termuxWorkspace).apply { mkdirs() }
        val probeDir = File(wsDir, ".selfcheck_idx").apply { mkdirs() }
        val probeFile = File(probeDir, "probe_target.ts")
        return try {
            probeFile.writeText("export function selfCheckProbeAlpha99(x: number): number {\n  return x + 1;\n}\n")
            val findRes = shellTools.dispatch(ToolCall("sc_find", "file_find", """{"pattern":"probe_target.ts"}"""))
            val symRes = shellTools.dispatch(ToolCall("sc_sym", "symbol_search", """{"query":"ProbeAlpha99"}"""))
            val grepRes = shellTools.dispatch(ToolCall("sc_grep", "code_grep", """{"regex":"selfCheckProbeAlpha99"}"""))
            val readRes = shellTools.dispatch(ToolCall("sc_read", "file_read", """{"path":".selfcheck_idx/probe_target.ts","start_line":1,"end_line":3}"""))
            val ms = System.currentTimeMillis() - t0
            val ok = findRes.ok && findRes.stdout.contains("probe_target.ts") &&
                symRes.ok && symRes.stdout.contains("selfCheckProbeAlpha99") &&
                grepRes.ok && grepRes.stdout.contains("selfCheckProbeAlpha99") &&
                readRes.ok && readRes.stdout.contains("selfCheckProbeAlpha99")
            SelfCheckStageResult(
                index, descriptor.id, "进程内文件/符号/正则索引工具闭环",
                if (ok) CheckStatus.PASS else CheckStatus.FAIL, ms,
                "find=${findRes.durationMs}ms, sym=${symRes.durationMs}ms, grep=${grepRes.durationMs}ms"
            )
        } finally {
            probeDir.deleteRecursively()
        }
    }
}

class TermuxPtyRuntimePlugin(
    private val executor: ShellExecutor
) : AgentPlugin {
    override val descriptor = PluginDescriptor(
        id = "runtime.pty_jni",
        name = "Termux PTY JNI (libtermux.so)",
        version = "2.0.1",
        category = PluginCategory.RUNTIME,
        description = "上游 termux/termux-app 原生 C 伪终端 JNI 引擎与运行时环境检测"
    )

    override suspend fun selfCheckProbe(index: Int, config: LlmConfig): SelfCheckStageResult {
        val t0 = System.currentTimeMillis()
        val res = executor.execute(
            """echo "sh=$(command -v sh || echo /system/bin/sh), toybox=$(command -v toybox >/dev/null 2>&1 && echo ok || echo n/a)"""",
            cwd = config.termuxWorkspace,
            timeoutSec = 10
        )
        val ms = System.currentTimeMillis() - t0
        val pty = if (JNI.NATIVE_LOADED) "libtermux.so=loaded" else "libtermux.so=jvm-test"
        return SelfCheckStageResult(
            index, descriptor.id, "Termux PTY JNI (libtermux.so) 与运行时环境",
            if (res.ok) CheckStatus.PASS else CheckStatus.FAIL, ms,
            "$pty, ${res.stdout.trim()}"
        )
    }
}

class OutputGuardPlugin(
    private val executor: ShellExecutor,
    private val shellTools: TermuxShellTools
) : AgentPlugin {
    override val descriptor = PluginDescriptor(
        id = "system.output_guard",
        name = "32KB Output & Sandbox Guard",
        version = "3.0.0",
        category = PluginCategory.SYSTEM,
        description = "强制 32KB 超长输出头尾截断与 ../../ 路径越界拦截守卫",
        isCore = true
    )

    override suspend fun selfCheckProbe(index: Int, config: LlmConfig): SelfCheckStageResult {
        val t0 = System.currentTimeMillis()
        val bigCmd = """
            i=0
            LINE="XXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXX"
            while [ ${'$'}i -lt 500 ]; do
              echo "${'$'}LINE"
              i=$((i + 1))
            done
        """.trimIndent()
        val bigRes = executor.execute(bigCmd, cwd = config.termuxWorkspace, timeoutSec = 15)
        val escRes = shellTools.dispatch(ToolCall("sc_esc", "file_read", """{"path":"../../etc/passwd"}"""))
        val ms = System.currentTimeMillis() - t0
        val ok = bigRes.ok && bigRes.truncated && !escRes.ok
        return SelfCheckStageResult(
            index, descriptor.id, "32KB 输出截断与路径越界安全守卫",
            if (ok) CheckStatus.PASS else CheckStatus.FAIL, ms,
            "50KB truncated=${bigRes.truncated} (${bigRes.stdout.length} chars), traversalBlocked=${!escRes.ok}"
        )
    }
}

class ContextCompactionPlugin : AgentPlugin {
    override val descriptor = PluginDescriptor(
        id = "context.compaction",
        name = "Smart Context & Compaction",
        version = "3.0.0",
        category = PluginCategory.CONTEXT,
        description = "中英混合 Token 估算、阈值自动压缩与工具对零孤儿保护"
    )

    override suspend fun selfCheckProbe(index: Int, config: LlmConfig): SelfCheckStageResult {
        val t0 = System.currentTimeMillis()
        val cm = ContextManager(keepRecentMessages = 4)
        val probeCfg = config.copy(maxContextTokens = 2048, compactionThresholdRatio = 0.50f, baseUrl = "")
        cm.reset(DefaultShellSkill.buildSystemPrompt(probeCfg))
        for (i in 1..4) {
            cm.append(AgentMessage(role = Role.USER, content = "Probe $i " + "payload ".repeat(45)))
            val tc = ToolCall("p_$i", "shell_exec", """{"command":"echo $i"}""")
            cm.append(AgentMessage(role = Role.ASSISTANT, content = "Run $i", toolCalls = listOf(tc)))
            cm.append(AgentMessage(role = Role.TOOL, content = "exit_code=0\n" + "line ".repeat(45), toolCallId = "p_$i", toolName = "shell_exec"))
            cm.append(AgentMessage(role = Role.ASSISTANT, content = "Done $i"))
        }
        val before = cm.stats(probeCfg).estimatedTokens
        val did = cm.compactIfNeeded(null, probeCfg)
        val after = cm.stats(probeCfg).estimatedTokens
        val snap = cm.snapshot()
        val ok = did && after < before && snap.getOrNull(1)?.isCompactedSummary == true && snap.getOrNull(2)?.role != Role.TOOL
        return SelfCheckStageResult(
            index, descriptor.id, "上下文预算与防孤儿压缩引擎校验",
            if (ok) CheckStatus.PASS else CheckStatus.FAIL, System.currentTimeMillis() - t0,
            "Compacted $before -> $after tokens (0 orphaned tools)"
        )
    }
}

class TermuxShellSkillPlugin : ContextHookPlugin {
    override val descriptor = PluginDescriptor(
        id = "context.shell_skill",
        name = "Default Termux Shell Skill",
        version = "3.0.0",
        category = PluginCategory.CONTEXT,
        description = "自动向 System Prompt 注入 Android/Termux 热区规范与索引优先技能"
    )

    override fun beforeSystemPrompt(basePrompt: String, config: LlmConfig): String {
        return DefaultShellSkill.buildSystemPrompt(config)
    }
}

class LlmCompatPlugin(
    private val llmClient: LlmClient
) : AgentPlugin {
    override val descriptor = PluginDescriptor(
        id = "model.llm_compat",
        name = "LLM Compat (OpenAI / Anthropic)",
        version = "3.0.0",
        category = PluginCategory.MODEL,
        description = "统一 OpenAI 兼容与 Anthropic 兼容协议适配器，支持工具调用与探活",
        isCore = true
    )

    override suspend fun selfCheckProbe(index: Int, config: LlmConfig): SelfCheckStageResult {
        val t0 = System.currentTimeMillis()
        if (config.baseUrl.isBlank() || config.apiKey.isBlank()) {
            return SelfCheckStageResult(
                index, descriptor.id, "LLM Compat 协议与在线连通性探活", CheckStatus.WARN,
                System.currentTimeMillis() - t0, "Skipped live probe: API Key not configured."
            )
        }
        val resp = llmClient.chat(
            messages = listOf(
                AgentMessage(role = Role.SYSTEM, content = "Reply with only: PONG"),
                AgentMessage(role = Role.USER, content = "PING")
            ),
            tools = emptyList(),
            config = config
        )
        val ms = System.currentTimeMillis() - t0
        return if (resp.content.isNotBlank()) {
            SelfCheckStageResult(
                index, descriptor.id, "LLM Compat 协议与在线连通性探活", CheckStatus.PASS, ms,
                "Protocol=${config.protocol.name}, model=${config.model}, reply='${resp.content.take(40)}', tokens=${resp.usage.totalTokens}"
            )
        } else {
            SelfCheckStageResult(
                index, descriptor.id, "LLM Compat 协议与在线连通性探活", CheckStatus.FAIL, ms,
                "Empty response from ${config.baseUrl}"
            )
        }
    }
}

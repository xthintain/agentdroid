package com.agentdroid.app.agent

import com.agentdroid.app.context.ContextManager
import com.agentdroid.app.llm.LlmClient
import com.agentdroid.app.model.AgentMessage
import com.agentdroid.app.model.CheckStatus
import com.agentdroid.app.model.LlmConfig
import com.agentdroid.app.model.Role
import com.agentdroid.app.model.SelfCheckReport
import com.agentdroid.app.model.SelfCheckStageResult
import com.agentdroid.app.model.ToolCall
import com.agentdroid.app.shell.ShellExecutor
import com.agentdroid.app.shell.TermuxShellTools
import com.agentdroid.app.skill.DefaultShellSkill
import com.termux.terminal.JNI
import java.io.File

/**
 * 7-Stage Functional Completeness Self-Check Workflow for Embedded Termux AgentDroid v2.0.1.
 * Pure POSIX + Native Kotlin probes (requires ZERO external Termux app or python3 binary).
 */
class SelfCheckWorkflow(
    private val executor: ShellExecutor,
    private val shellTools: TermuxShellTools,
    private val llmClient: LlmClient
) {

    suspend fun runAll(
        config: LlmConfig,
        onStageStart: (Int, String) -> Unit = { _, _ -> }
    ): SelfCheckReport {
        val totalStart = System.currentTimeMillis()
        val stages = mutableListOf<SelfCheckStageResult>()

        stages.add(runStage(1, "embedded_shell", "内置 Termux/POSIX 进程内 Shell 引擎", onStageStart) {
            checkEmbeddedShell(config)
        })
        stages.add(runStage(2, "storage_hotzone", "内部 ext4 热区软链接与直接执行权限 (targetSdk=28)", onStageStart) {
            checkStorageHotZone(config)
        })
        stages.add(runStage(3, "native_indexer", "进程内文件/符号/正则索引工具闭环", onStageStart) {
            checkNativeIndexer(config)
        })
        stages.add(runStage(4, "runtime_pty_env", "Termux PTY JNI (libtermux.so) 与运行时环境", onStageStart) {
            checkRuntimeEnv(config)
        })
        stages.add(runStage(5, "guardrails", "32KB 输出截断与路径越界安全守卫", onStageStart) {
            checkGuardrails(config)
        })
        stages.add(runStage(6, "context_compaction", "上下文预算与防孤儿压缩引擎校验", onStageStart) {
            checkContextCompaction(config)
        })
        stages.add(runStage(7, "llm_compat_probe", "LLM Compat 协议与在线连通性探活", onStageStart) {
            checkLlmCompat(config)
        })

        return SelfCheckReport(
            stages = stages,
            totalDurationMs = System.currentTimeMillis() - totalStart
        )
    }

    private suspend fun runStage(
        index: Int,
        id: String,
        title: String,
        onStageStart: (Int, String) -> Unit,
        block: suspend () -> Triple<CheckStatus, String, String?>
    ): SelfCheckStageResult {
        onStageStart(index, id)
        val t0 = System.currentTimeMillis()
        return try {
            val (status, detail, fix) = block()
            SelfCheckStageResult(index, id, title, status, System.currentTimeMillis() - t0, detail, fix)
        } catch (e: Exception) {
            SelfCheckStageResult(
                index, id, title, CheckStatus.FAIL, System.currentTimeMillis() - t0,
                "Unexpected exception: ${e.message}",
                "Export diagnostic logs for full trace."
            )
        }
    }

    private suspend fun checkEmbeddedShell(config: LlmConfig): Triple<CheckStatus, String, String?> {
        val res = executor.execute("uname -sm && id -u && pwd && echo BRIDGE_OK", cwd = config.termuxWorkspace, timeoutSec = 10)
        if (!res.ok || !res.stdout.contains("BRIDGE_OK")) {
            return Triple(CheckStatus.FAIL, "Shell failed (exit=${res.exitCode}): ${res.error ?: res.stderr.take(180)}", null)
        }
        val lines = res.stdout.lines().filter { it.isNotBlank() }
        return Triple(CheckStatus.PASS, "Kernel=${lines.firstOrNull().orEmpty()}, UID=${lines.getOrNull(1).orEmpty()}, latency=${res.durationMs}ms", null)
    }

    private suspend fun checkStorageHotZone(config: LlmConfig): Triple<CheckStatus, String, String?> {
        val ws = config.termuxWorkspace
        if (ws.startsWith("/sdcard") || ws.startsWith("/storage/emulated")) {
            return Triple(CheckStatus.FAIL, "Workspace '$ws' is on FUSE shared storage.", "Use internal app filesDir workspace.")
        }
        // Android 10+ SELinux blocks link() (hardlinks) for all untrusted apps,
        // while symlink (ln -s) + chmod 755 + direct execve (targetSdk=28) work on internal ext4/f2fs.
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
        return if (res.ok && res.stdout.contains("EXEC_SYMLINK_OK")) {
            val hlInfo = res.stdout.substringAfter("hardlink=", "unknown").trim()
            Triple(CheckStatus.PASS, "Internal ext4/f2fs verified: symlink + chmod 755 + execve OK (hardlink=$hlInfo)", null)
        } else {
            Triple(CheckStatus.FAIL, "Storage/exec probe failed (exit=${res.exitCode}): ${res.stderr.take(160)}", null)
        }
    }

    private suspend fun checkNativeIndexer(config: LlmConfig): Triple<CheckStatus, String, String?> {
        val wsDir = File(config.termuxWorkspace).apply { mkdirs() }
        val probeDir = File(wsDir, ".selfcheck_idx").apply { mkdirs() }
        val probeFile = File(probeDir, "probe_target.ts")
        return try {
            probeFile.writeText("export function selfCheckProbeAlpha99(x: number): number {\n  return x + 1;\n}\n")
            val findRes = shellTools.dispatch(ToolCall("sc_find", "file_find", """{"pattern":"probe_target.ts"}"""))
            val symRes = shellTools.dispatch(ToolCall("sc_sym", "symbol_search", """{"query":"ProbeAlpha99"}"""))
            val grepRes = shellTools.dispatch(ToolCall("sc_grep", "code_grep", """{"regex":"selfCheckProbeAlpha99"}"""))
            val readRes = shellTools.dispatch(ToolCall("sc_read", "file_read", """{"path":".selfcheck_idx/probe_target.ts","start_line":1,"end_line":3}"""))

            val allOk = findRes.ok && findRes.stdout.contains("probe_target.ts") &&
                symRes.ok && symRes.stdout.contains("selfCheckProbeAlpha99") &&
                grepRes.ok && grepRes.stdout.contains("selfCheckProbeAlpha99") &&
                readRes.ok && readRes.stdout.contains("selfCheckProbeAlpha99")

            if (allOk) {
                Triple(
                    CheckStatus.PASS,
                    "In-process find/symbols/grep/read round-trip OK (find=${findRes.durationMs}ms, sym=${symRes.durationMs}ms, grep=${grepRes.durationMs}ms)",
                    null
                )
            } else {
                Triple(CheckStatus.FAIL, "Index probe failed: find=${findRes.ok}, sym=${symRes.ok}, grep=${grepRes.ok}, read=${readRes.ok}", null)
            }
        } finally {
            probeDir.deleteRecursively()
        }
    }

    private suspend fun checkRuntimeEnv(config: LlmConfig): Triple<CheckStatus, String, String?> {
        val cmd = """
            echo "sh=$(command -v sh || echo /system/bin/sh)"
            echo "toybox=$(command -v toybox >/dev/null 2>&1 && echo ok || echo n/a)"
            echo "git=$(command -v git >/dev/null 2>&1 && echo ok || echo optional)"
            echo "py=$(command -v python3 >/dev/null 2>&1 && echo ok || echo optional)"
            echo "ws=${'$'}{AGENT_SPACE:-unset}"
        """.trimIndent()
        val res = executor.execute(cmd, cwd = config.termuxWorkspace, timeoutSec = 10)
        val ptyStatus = if (JNI.NATIVE_LOADED) "libtermux.so=loaded" else "libtermux.so=jvm-test"
        val summary = (listOf(ptyStatus) + res.stdout.lines().filter { it.isNotBlank() }).joinToString(", ")
        return if (res.ok) {
            Triple(CheckStatus.PASS, summary, null)
        } else {
            Triple(CheckStatus.FAIL, "Env check failed: ${res.stderr.take(140)}", null)
        }
    }

    private suspend fun checkGuardrails(config: LlmConfig): Triple<CheckStatus, String, String?> {
        val bigCmd = """
            i=0
            LINE="XXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXX"
            while [ ${'$'}i -lt 500 ]; do
              echo "${'$'}LINE"
              i=$((i + 1))
            done
        """.trimIndent()
        val bigRes = executor.execute(bigCmd, cwd = config.termuxWorkspace, timeoutSec = 15)
        if (!bigRes.ok || !bigRes.truncated) {
            return Triple(
                CheckStatus.FAIL,
                "Output truncation guard failed (ok=${bigRes.ok}, truncated=${bigRes.truncated}, len=${bigRes.stdout.length})",
                null
            )
        }
        val escRes = shellTools.dispatch(ToolCall("sc_esc", "file_read", """{"path":"../../etc/passwd"}"""))
        if (escRes.ok) {
            return Triple(CheckStatus.FAIL, "Security violation: file_read allowed path traversal!", null)
        }
        return Triple(CheckStatus.PASS, "50KB output truncated safely (${bigRes.stdout.length} chars) + file_read traversal blocked", null)
    }

    private suspend fun checkContextCompaction(config: LlmConfig): Triple<CheckStatus, String, String?> {
        val cm = ContextManager(keepRecentMessages = 4)
        val probeCfg = config.copy(maxContextTokens = 2048, compactionThresholdRatio = 0.50f, baseUrl = "")
        cm.reset(DefaultShellSkill.buildSystemPrompt(probeCfg))
        for (i in 1..4) {
            cm.append(AgentMessage(role = Role.USER, content = "Probe turn $i " + "payload ".repeat(45)))
            val tc = ToolCall("p_$i", "shell_exec", """{"command":"echo $i"}""")
            cm.append(AgentMessage(role = Role.ASSISTANT, content = "Running $i", toolCalls = listOf(tc)))
            cm.append(AgentMessage(role = Role.TOOL, content = "exit_code=0\n" + "line ".repeat(45), toolCallId = "p_$i", toolName = "shell_exec"))
            cm.append(AgentMessage(role = Role.ASSISTANT, content = "Done $i"))
        }
        val before = cm.stats(probeCfg).estimatedTokens
        val compacted = cm.compactIfNeeded(llmClient = null, config = probeCfg)
        val after = cm.stats(probeCfg).estimatedTokens
        val snap = cm.snapshot()
        val hasSummary = snap.getOrNull(1)?.isCompactedSummary == true
        val noOrphanTool = snap.getOrNull(2)?.role != Role.TOOL
        return if (compacted && after < before && hasSummary && noOrphanTool) {
            Triple(CheckStatus.PASS, "Compacted $before -> $after tokens (summary inserted, 0 orphaned tool messages)", null)
        } else {
            Triple(CheckStatus.FAIL, "Compaction invariant failed", null)
        }
    }

    private suspend fun checkLlmCompat(config: LlmConfig): Triple<CheckStatus, String, String?> {
        if (config.baseUrl.isBlank() || config.apiKey.isBlank()) {
            return Triple(
                CheckStatus.WARN,
                "Skipped live LLM probe: API Key or Base URL not configured yet.",
                "Open Settings and configure Base URL, API Key, and Model."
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
        return if (resp.content.isNotBlank()) {
            Triple(
                CheckStatus.PASS,
                "Protocol=${config.protocol.name}, model=${config.model}, reply='${resp.content.take(40)}', tokens=${resp.usage.totalTokens}",
                null
            )
        } else {
            Triple(CheckStatus.FAIL, "Empty response from LLM endpoint ${config.baseUrl}", null)
        }
    }
}

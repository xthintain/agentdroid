package com.agentdroid.app.skill

import com.agentdroid.app.diag.DiagnosticLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

@Serializable
enum class SkillCategory(val label: String) {
    TOOL_GUIDE("工具指导"),
    WORKFLOW("工程工作流"),
    CUSTOM("自定义")
}

@Serializable
data class AgentSkill(
    val id: String,
    val name: String,
    val description: String,
    val category: SkillCategory = SkillCategory.CUSTOM,
    val content: String,
    val enabled: Boolean = true,
    val autoInject: Boolean = false,
    val isBuiltIn: Boolean = false,
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Serializable
private data class SkillStoreSnapshot(
    val customSkills: List<AgentSkill> = emptyList(),
    val builtInOverrides: Map<String, BuiltInOverride> = emptyMap()
)

@Serializable
private data class BuiltInOverride(
    val enabled: Boolean,
    val autoInject: Boolean,
    val customContent: String? = null,
    val customDescription: String? = null
)

interface SkillStore {
    fun loadAll(builtIns: List<AgentSkill>): List<AgentSkill>
    fun saveState(skills: List<AgentSkill>, builtInDefaults: Map<String, AgentSkill>)
}

class InMemorySkillStore : SkillStore {
    private var snapshot = SkillStoreSnapshot()

    override fun loadAll(builtIns: List<AgentSkill>): List<AgentSkill> = merge(builtIns, snapshot)

    override fun saveState(skills: List<AgentSkill>, builtInDefaults: Map<String, AgentSkill>) {
        snapshot = buildSnapshot(skills, builtInDefaults)
    }
}

class FileSkillStore(private val file: File) : SkillStore {
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    override fun loadAll(builtIns: List<AgentSkill>): List<AgentSkill> {
        val snap = if (file.exists()) {
            runCatching {
                json.decodeFromString<SkillStoreSnapshot>(file.readText())
            }.getOrDefault(SkillStoreSnapshot())
        } else {
            SkillStoreSnapshot()
        }
        return merge(builtIns, snap)
    }

    override fun saveState(skills: List<AgentSkill>, builtInDefaults: Map<String, AgentSkill>) {
        runCatching {
            file.parentFile?.mkdirs()
            val snap = buildSnapshot(skills, builtInDefaults)
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(json.encodeToString(snap))
            if (!tmp.renameTo(file)) {
                file.writeText(tmp.readText())
                tmp.delete()
            }
        }.onFailure {
            DiagnosticLogger.warn("SKILL", "Failed to save skill store: ${it.message}")
        }
    }
}

private fun merge(builtIns: List<AgentSkill>, snap: SkillStoreSnapshot): List<AgentSkill> {
    val mergedBuiltIns = builtIns.map { base ->
        val ov = snap.builtInOverrides[base.id]
        if (ov == null) base else base.copy(
            enabled = ov.enabled,
            autoInject = ov.autoInject,
            content = ov.customContent ?: base.content,
            description = ov.customDescription ?: base.description
        )
    }
    return mergedBuiltIns + snap.customSkills
}

private fun buildSnapshot(
    skills: List<AgentSkill>,
    builtInDefaults: Map<String, AgentSkill>
): SkillStoreSnapshot {
    val overrides = mutableMapOf<String, BuiltInOverride>()
    val custom = mutableListOf<AgentSkill>()
    for (sk in skills) {
        if (sk.isBuiltIn) {
            val def = builtInDefaults[sk.id]
            overrides[sk.id] = BuiltInOverride(
                enabled = sk.enabled,
                autoInject = sk.autoInject,
                customContent = if (def != null && sk.content != def.content) sk.content else null,
                customDescription = if (def != null && sk.description != def.description) sk.description else null
            )
        } else {
            custom.add(sk)
        }
    }
    return SkillStoreSnapshot(customSkills = custom, builtInOverrides = overrides)
}

/**
 * Manages AgentDroid's built-in Tool-Guidance Skills, Engineering Workflow Skills,
 * and user-created Custom Skills with persistence and reactive UI state.
 */
class SkillManager(
    private val store: SkillStore = InMemorySkillStore()
) {
    private val builtIns: List<AgentSkill> = BuiltInSkillLibrary.all()
    private val builtInMap: Map<String, AgentSkill> = builtIns.associateBy { it.id }

    private val _skills = MutableStateFlow(store.loadAll(builtIns))
    val skills: StateFlow<List<AgentSkill>> = _skills.asStateFlow()

    fun enabledSkills(): List<AgentSkill> = _skills.value.filter { it.enabled }

    fun findEnabledByName(query: String): AgentSkill? {
        val q = query.trim().removePrefix("@").lowercase()
        if (q.isEmpty()) return null
        val list = enabledSkills()
        return list.firstOrNull { it.name.lowercase() == q || it.id.lowercase() == q }
            ?: list.firstOrNull { it.name.lowercase().contains(q) || it.description.lowercase().contains(q) }
    }

    fun setEnabled(id: String, enabled: Boolean) {
        updateList { list ->
            list.map { if (it.id == id) it.copy(enabled = enabled, updatedAtMs = System.currentTimeMillis()) else it }
        }
        DiagnosticLogger.info("SKILL", "Toggled skill", mapOf("id" to id, "enabled" to enabled.toString()))
    }

    fun setAutoInject(id: String, autoInject: Boolean) {
        updateList { list ->
            list.map { if (it.id == id) it.copy(autoInject = autoInject, updatedAtMs = System.currentTimeMillis()) else it }
        }
        DiagnosticLogger.info("SKILL", "Updated autoInject", mapOf("id" to id, "autoInject" to autoInject.toString()))
    }

    fun upsertSkill(
        id: String? = null,
        name: String,
        description: String,
        content: String,
        category: SkillCategory = SkillCategory.CUSTOM,
        enabled: Boolean = true,
        autoInject: Boolean = false
    ): AgentSkill {
        val cleanName = name.trim().ifBlank { "custom-skill" }
        val cleanDesc = description.trim().ifBlank { "用户自定义技能" }
        val cleanContent = content.trim()
        val now = System.currentTimeMillis()
        val existing = id?.let { targetId -> _skills.value.firstOrNull { it.id == targetId } }
        val saved = if (existing != null) {
            existing.copy(
                name = if (existing.isBuiltIn) existing.name else cleanName,
                description = cleanDesc,
                content = cleanContent,
                category = if (existing.isBuiltIn) existing.category else category,
                enabled = enabled,
                autoInject = autoInject,
                updatedAtMs = now
            )
        } else {
            AgentSkill(
                id = "custom_${UUID.randomUUID().toString().take(8)}",
                name = cleanName,
                description = cleanDesc,
                category = category,
                content = cleanContent,
                enabled = enabled,
                autoInject = autoInject,
                isBuiltIn = false,
                updatedAtMs = now
            )
        }
        updateList { list ->
            if (existing != null) list.map { if (it.id == saved.id) saved else it } else list + saved
        }
        DiagnosticLogger.info("SKILL", "Saved skill", mapOf("id" to saved.id, "name" to saved.name))
        return saved
    }

    fun resetBuiltIn(id: String) {
        val def = builtInMap[id] ?: return
        updateList { list -> list.map { if (it.id == id) def else it } }
        DiagnosticLogger.info("SKILL", "Reset built-in skill to default", mapOf("id" to id))
    }

    fun deleteCustom(id: String): Boolean {
        val target = _skills.value.firstOrNull { it.id == id } ?: return false
        if (target.isBuiltIn) return false
        updateList { list -> list.filterNot { it.id == id } }
        DiagnosticLogger.info("SKILL", "Deleted custom skill", mapOf("id" to id))
        return true
    }

    private fun updateList(transform: (List<AgentSkill>) -> List<AgentSkill>) {
        val next = transform(_skills.value)
        _skills.value = next
        store.saveState(next, builtInMap)
    }
}

object BuiltInSkillLibrary {
    fun all(): List<AgentSkill> = listOf(
        // === Tool-Guidance Skills (Auto-enabled to guide tool usage) ===
        AgentSkill(
            id = "tool_termux_shell",
            name = "termux-shell-mastery",
            description = "本地 Termux 常驻 Shell 池执行规范：高效过滤输出、避免阻塞命令与子 Shell 隔离技巧。",
            category = SkillCategory.TOOL_GUIDE,
            enabled = true,
            autoInject = true,
            isBuiltIn = true,
            content = """
# termux-shell-mastery

## Core Rules for `shell_exec`
- **Every tool call MUST include a concise `description` (<= 15 chars)** explaining the intent (e.g., `查看工作区文件列表`, `检查端口监听状态`).
- **Warm Subshell Isolation**: Commands execute inside an isolated subshell of a warm persistent shell pool. `cd` or `export` does not persist across separate `shell_exec` calls—pass `cwd` or chain commands with `&&`.
- **Keep Output Compact**: Never dump raw huge files (`cat big.log` or unbounded `dexdump`). Always pipe through `head`, `tail`, `grep -n`, or `wc -l` first, or use `read_file` with line ranges.
- **Avoid Interactive / Hanging Commands**: Never run interactive REPLs, `top` (use `top -n 1 -b`), `vi`, or foreground servers without backgrounding/redirection (`nohup ... >/dev/null 2>&1 &`).
- **Prefer Dedicated File Tools**: Use `list_dir`, `search_files`, `read_file`, `write_file`, and `patch_file` instead of fragile shell `sed -i` or `echo >` quoting whenever editing files.
- **Android SELinux Directory Rules**: Android blocks `ls /system/bin` for non-root apps; always probe system binaries with `command -v <bin>` or `[ -x /system/bin/<bin> ]`. Inside Termux Bootstrap (`${'$'}PREFIX/bin`), `ls` and `pkg` work freely.
- **Non-Interactive `pkg` / `apt`**: Always pass `-y` (e.g., `pkg install -y python git curl`); `DEBIAN_FRONTEND=noninteractive` and `TERMUX_PKG_NO_MIRROR_SELECT=1` are preconfigured.
            """.trimIndent()
        ),
        AgentSkill(
            id = "tool_workspace_files",
            name = "workspace-file-engineering",
            description = "工作区文件读写与增量补丁规范：优先用 search_files/read_file/patch_file 精准修改并验证。",
            category = SkillCategory.TOOL_GUIDE,
            enabled = true,
            autoInject = false,
            isBuiltIn = true,
            content = """
# workspace-file-engineering

## File Editing Playbook
1. **Locate First**: Use `list_dir` and `search_files` to find exact file paths and matching symbols before reading.
2. **Read Targeted Ranges**: Use `read_file` with `start_line` / `end_line` to inspect surrounding context without flooding token budget.
3. **Prefer `patch_file` Over Full Rewrites**: For existing code/configs, use `patch_file` with exact unique `old_text` -> `new_text` replacements rather than rewriting the entire file.
4. **Verify After Edit**: Re-read the modified range or run syntax/unit checks via `shell_exec` to confirm zero regressions.
            """.trimIndent()
        ),
        AgentSkill(
            id = "tool_zero_footprint_ssh",
            name = "zero-footprint-ssh-ops",
            description = "零痕迹远端 SSH/SFTP 运维指南：Linux/Windows 跨平台命令与内存级 SFTP 读写规范。",
            category = SkillCategory.TOOL_GUIDE,
            enabled = true,
            autoInject = false,
            isBuiltIn = true,
            content = """
# zero-footprint-ssh-ops

## Zero-Footprint Remote Operations
- **Never Leave Artifacts on Remote Host**: Do not upload temporary scripts, daemons, or scratch files to `/tmp` unless explicitly requested.
- **Use SFTP Tools for Files**: Prefer `ssh_list_dir`, `ssh_read_file`, `ssh_write_file`, and `ssh_patch_file` (in-memory SFTP operations) over echoing files through `ssh_exec`.
- **Stateless `ssh_exec`**: Combine `cd` and command in a single `ssh_exec` call; limit log output with `tail -n 100` or `journalctl -n 80 --no-pager`.
- **Session Isolation**: SSH config and connections are strictly isolated per session; verify the target host before destructive actions.
            """.trimIndent()
        ),
        AgentSkill(
            id = "tool_android_diagnostics",
            name = "android-diagnostics-selfcheck",
            description = "Android 真机排查与自检工作流：结合自检报告、进程/权限检查与日志定位根因。",
            category = SkillCategory.TOOL_GUIDE,
            enabled = true,
            autoInject = false,
            isBuiltIn = true,
            content = """
# android-diagnostics-selfcheck

## Structured Triage Steps
1. **Gather Facts First**: Check environment (`uname -a`, `id`, `pwd`, available binaries in `PATH`), permissions, and storage paths before assuming failure causes.
2. **Inspect Logs Incrementally**: Filter by timestamp, `ERROR`, `CRASH`, or specific tag rather than dumping entire log files.
3. **Verify Real Runtime Behavior**: Test the actual binary/port/file with a concrete probe (exit code + latency + observed output) before declaring a fix complete.
            """.trimIndent()
        ),

        // === Engineering Workflow Skills (Built-in User Skill Library) ===
        AgentSkill(
            id = "wf_adversarial_debate_audit",
            name = "adversarial-debate-audit",
            description = "红蓝对抗辩论审查工作流（Red Team 攻击 -> Blue Team 验证 -> Judge 裁决 -> 修复回归），深挖隐藏 Bug、崩溃与测试盲区。",
            category = SkillCategory.WORKFLOW,
            enabled = true,
            autoInject = false,
            isBuiltIn = true,
            content = """
# adversarial-debate-audit

Uncover hidden defects, runtime crashes, and test blind spots by pitting an adversarial Red Team against a defending Blue Team under an evidence-driven Judge, then converting every confirmed gap into a verified fix and regression test.

## Adversarial Debate Workflow (4 Strict Rounds)

### Round 1: Red Team Attack (Break the System)
- Audit runtime startup paths, manifests, permissions, threading, timeouts, ProGuard/R8, and API-level behavior line by line.
- Audit test-vs-reality gaps (what JVM/mocks stub out that real OS/hardware/SDK enforces).
- Produce a numbered list of Attack Hypotheses with severity (`CRITICAL`, `HIGH`, `MEDIUM`), exact code location, and predicted runtime failure mode.

### Round 2: Blue Team Defense and Verification
- For each Red Team hypothesis, inspect the actual code, manifest, built artifact, or run targeted probes to verify or refute it.
- Never dismiss a hypothesis by intuition alone; prove it with concrete evidence.

### Round 3: Judge Verdict and Root-Cause Ranking
- Synthesize a ranked **Confirmed Gap Table**:
  - **Confirmed Root Causes**: Ranked by likelihood and blast radius with exact mechanism.
  - **Test Blind Spots**: Explicitly state why existing tests missed each confirmed bug.
  - **Required Guardrails**: Specify both the code fix and the regression test/safeguard needed.

### Stage 4: Patch, Rebuild, and Adversarial Re-Test
1. Fix all `CRITICAL` and `HIGH` confirmed gaps without breaking existing behavior.
2. Add at least one automated regression test or runtime safeguard covering the blind spot.
3. Rebuild and re-run the full verification suite until zero `CRITICAL` or `HIGH` gaps remain.
            """.trimIndent()
        ),
        AgentSkill(
            id = "wf_functional_completeness_check",
            name = "functional-completeness-check",
            description = "5 阶段闭环功能完备性审查工作流（契约清单 -> 分层验证 -> 实测探针 -> 修复闭环 -> 证据门禁）。",
            category = SkillCategory.WORKFLOW,
            enabled = true,
            autoInject = false,
            isBuiltIn = true,
            content = """
# functional-completeness-check

Orchestrate an autonomous, closed-loop Agent Workflow that extracts every claimed feature and contract from a project, verifies each layer with live probes, fixes discovered defects, and gates delivery on concrete runtime evidence.

## 5-Stage Agent Loop
1. **Stage 1: Contract and Feature Inventory** — Build a Feature & Contract Matrix listing every required capability, interface, UI flow, and negative guardrail (timeouts, size limits, path boundaries). Flag stubs/placeholders.
2. **Stage 2: Staged Verification Plan (Bottom-Up)** — Order checks: (1) Build & Static Integrity, (2) Transport & Environment, (3) Core End-to-End Round-Trip, (4) Guardrails & Negative Probes, (5) State & Protocol Invariants.
3. **Stage 3: Execute Live Probes with Isolated Fixtures** — Run real commands/tests in isolated temp directories, recording exact command, exit code, `duration_ms`, and observed output; clean up in `finally`.
4. **Stage 4: Diagnose, Patch, and Re-Verify Loop** — On `FAIL`, isolate root cause (never weaken assertions), patch, and re-run affected stages (cap 2-3 rounds per defect).
5. **Stage 5: Completeness Gate and Evidence Report** — Classify every item strictly as `PASS` (verified by live execution), `WARN` (fallback verified + `Fix:` step), or `FAIL`. Summarize `X PASS / Y WARN / Z FAIL`.
            """.trimIndent()
        ),
        AgentSkill(
            id = "wf_spec_plan",
            name = "spec-plan",
            description = "Spec-Driven Development (SDD) 架构规划工作流（Constitution -> Specify -> Clarify -> Plan -> Tasks & Converge）。",
            category = SkillCategory.WORKFLOW,
            enabled = true,
            autoInject = false,
            isBuiltIn = true,
            content = """
# spec-plan

Produce executable, traceable, Spec-Kit-grade engineering specifications and architecture plans before writing code.

## 5 Sequential Stages
1. **Stage 1: Constitution** — Establish 4-6 non-negotiable engineering principles (Modularity Over Monoliths, Observability Over Opacity, Integration-First Verification, Explicit Uncertainty Markers).
2. **Stage 2: Specify** — Expand the Feature Tree into capability branches and leaf features, list explicit Non-Goals, and define observable Acceptance Scenarios.
3. **Stage 3: Clarify & Constitutional Check** — Resolve contradictions and verify every branch satisfies modularity, observability, and simplicity gates.
4. **Stage 4: Plan** — Define System Architecture, Data Models & Contracts, UI/UX Architecture, and Tradeoffs/Fallbacks.
5. **Stage 5: Tasks & Convergence Gate** — Break into dependency-ordered tasks (`T001`, `T002`, ...) with verifiable completion criteria and a Converge Gate backed by runtime evidence.
            """.trimIndent()
        ),
        AgentSkill(
            id = "wf_find_skills",
            name = "find-skills",
            description = "发现与安装开放 Agent Skills 生态技能（npx skills find / add / update 与 skills.sh 质量核验）。",
            category = SkillCategory.WORKFLOW,
            enabled = true,
            autoInject = false,
            isBuiltIn = true,
            content = """
# find-skills

Discover and evaluate modular agent skills from the open skills ecosystem (`https://skills.sh/`).

## Workflow
1. **Identify Need**: Clarify the domain, specific task, and whether an installable skill fits.
2. **Search via Skills CLI**:
   - `npx skills find [query] [--owner <owner>]`
   - `npx skills add <owner/repo@skill> -g -y`
   - `npx skills update`
3. **Verify Quality Before Recommending**: Check install count (prefer 1K+), source reputation, and GitHub stars.
4. **Present Options**: Share skill name, summary, install command, and skills.sh link; if none found, offer to solve directly or scaffold a custom skill (`npx skills init`).
            """.trimIndent()
        )
    )
}

package com.agentdroid.app.plugin.builtin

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
import com.agentdroid.app.skill.SkillCategory
import com.agentdroid.app.skill.SkillManager
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Built-in Skill Library Plugin:
 * 1. Injects the enabled Skills catalog (plus any autoInject pinned skill playbooks) into System Prompt.
 * 2. Exposes `lookup_skill` tool so the Agent can dynamically load full playbooks on demand.
 */
class SkillLibraryPlugin(
    private val skillManager: SkillManager
) : ToolProviderPlugin, ContextHookPlugin {

    fun enabledSkillCount(): Int = skillManager.enabledSkills().size

    override val descriptor = PluginDescriptor(
        id = "core.skill_library",
        name = "Skill Library & Tool Guidance",
        version = "1.0.0",
        description = "内置工具指导技能与工程工作流技能库，支持按需 lookup_skill 查阅与常驻注入",
        category = PluginCategory.SYSTEM,
        isCore = false,
        enabledByDefault = true
    )

    override fun tools(): List<ToolDefinition> {
        val list = mutableListOf<ToolDefinition>()
        if (skillManager.enabledSkills().isNotEmpty()) {
            list.add(
                ToolDefinition(
                    name = "lookup_skill",
                    description = "Load the full playbook/instructions for an enabled skill from the built-in Skill Library by name (e.g., adversarial-debate-audit, termux-shell-mastery, spec-plan).",
                    parametersSchema = buildJsonObject {
                        put("type", "object")
                        put("properties", buildJsonObject {
                            put("name", buildJsonObject {
                                put("type", "string")
                                put("description", "Exact or partial skill name from <skills> catalog")
                            })
                        })
                        put("required", buildJsonArray {
                            add(JsonPrimitive("name"))
                        })
                    }
                )
            )
        }
        list.add(
            ToolDefinition(
                name = "create_skill",
                description = "Create and save a new reusable Markdown skill (create-skill) into the Skill Library. Immediately appears in the Skills UI and is available via lookup_skill or auto_inject.",
                parametersSchema = buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject {
                        put("name", buildJsonObject {
                            put("type", "string")
                            put("description", "Skill slug name (e.g. 'docker-triage', 'python-debug')")
                        })
                        put("summary", buildJsonObject {
                            put("type", "string")
                            put("description", "Concise 1-sentence summary shown in the <skills> catalog")
                        })
                        put("content", buildJsonObject {
                            put("type", "string")
                            put("description", "Full Markdown playbook / instructions for the skill")
                        })
                        put("category", buildJsonObject {
                            put("type", "string")
                            put("description", "Category: CUSTOM (default), TOOL_GUIDE, or WORKFLOW")
                        })
                        put("auto_inject", buildJsonObject {
                            put("type", "boolean")
                            put("description", "If true, pin full skill body into System Prompt on every turn")
                        })
                        put("overwrite", buildJsonObject {
                            put("type", "boolean")
                            put("description", "Set true to overwrite an existing skill with the same name")
                        })
                    })
                    put("required", buildJsonArray {
                        add(JsonPrimitive("name"))
                        add(JsonPrimitive("summary"))
                        add(JsonPrimitive("content"))
                    })
                }
            )
        )
        return list
    }

    override suspend fun dispatch(call: ToolCall): ShellExecutionResult {
        val t0 = System.currentTimeMillis()
        if (call.name == "create_skill") {
            return handleCreateSkill(call, t0)
        }
        if (call.name != "lookup_skill") {
            return ShellExecutionResult(false, 127, "", "Unknown skill tool: ${call.name}", 0, error = "Unknown tool")
        }
        val argsObj = runCatching { Json.parseToJsonElement(call.argumentsJson).jsonObject }.getOrNull()
        val query = argsObj?.get("name")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (query.isEmpty()) {
            val available = skillManager.enabledSkills().joinToString(", ") { it.name }
            return ShellExecutionResult(
                ok = false,
                exitCode = 1,
                stdout = "",
                stderr = "Missing required parameter 'name'. Enabled skills: $available",
                durationMs = System.currentTimeMillis() - t0,
                error = "Missing skill name"
            )
        }
        val matched = skillManager.findEnabledByName(query)
        return if (matched != null) {
            val body = buildString {
                append("---\n")
                append("name: ").append(matched.name).append('\n')
                append("category: ").append(matched.category.label).append('\n')
                append("description: ").append(matched.description).append('\n')
                append("---\n\n")
                append(matched.content)
            }
            ShellExecutionResult(
                ok = true,
                exitCode = 0,
                stdout = body,
                stderr = "",
                durationMs = System.currentTimeMillis() - t0
            )
        } else {
            val available = skillManager.enabledSkills().joinToString(", ") { it.name }
            ShellExecutionResult(
                ok = false,
                exitCode = 404,
                stdout = "",
                stderr = "Skill '$query' not found or disabled. Enabled skills: $available",
                durationMs = System.currentTimeMillis() - t0,
                error = "Skill not found"
            )
        }
    }

    override fun beforeSystemPrompt(currentPrompt: String, config: LlmConfig): String {
        val enabled = skillManager.enabledSkills()
        if (enabled.isEmpty()) return currentPrompt

        val sb = StringBuilder(currentPrompt)
        sb.append("\n\n## Built-in Skill Library (<skills>)\n")
        sb.append("When a task matches one of the enabled skills below (or when the user mentions `@skill-name`), call `lookup_skill(name=...)` first and follow its instructions:\n")
        for (sk in enabled) {
            sb.append("- **").append(sk.name).append("** [").append(sk.category.label).append("]: ")
                .append(sk.description).append('\n')
        }

        val pinned = enabled.filter { it.autoInject }
        if (pinned.isNotEmpty()) {
            sb.append("\n## Active Pinned Skill Playbooks\n")
            for (sk in pinned) {
                sb.append("\n### ").append(sk.name).append('\n')
                sb.append(sk.content).append('\n')
            }
        }
        return sb.toString()
    }

    override suspend fun selfCheckProbe(stageIndex: Int, config: LlmConfig): SelfCheckStageResult {
        val t0 = System.currentTimeMillis()
        val all = skillManager.skills.value
        val enabled = all.count { it.enabled }
        val pinned = all.count { it.enabled && it.autoInject }
        return SelfCheckStageResult(
            index = stageIndex,
            id = descriptor.id,
            title = "Skill Library & Tool Guidance",
            status = if (enabled > 0) CheckStatus.PASS else CheckStatus.WARN,
            durationMs = System.currentTimeMillis() - t0,
            detail = "$enabled/${all.size} skills active ($pinned auto-injected)"
        )
    }

    private fun handleCreateSkill(call: ToolCall, t0: Long): ShellExecutionResult {
        val args = runCatching { Json.parseToJsonElement(call.argumentsJson).jsonObject }.getOrNull()
            ?: return ShellExecutionResult(false, 1, "", "Invalid JSON arguments", 0, error = "Invalid JSON")
        val name = args["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val summary = args["summary"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val content = args["content"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val catStr = args["category"]?.jsonPrimitive?.contentOrNull?.trim()?.uppercase()
        val autoInject = args["auto_inject"]?.jsonPrimitive?.booleanOrNull ?: false
        val overwrite = args["overwrite"]?.jsonPrimitive?.booleanOrNull ?: false

        if (name.isEmpty() || content.isEmpty()) {
            return ShellExecutionResult(false, 1, "", "Both 'name' and 'content' are required.", System.currentTimeMillis() - t0, error = "Missing required fields")
        }
        val existing = skillManager.skills.value.firstOrNull { it.name.equals(name, ignoreCase = true) }
        if (existing != null && !overwrite) {
            return ShellExecutionResult(
                ok = false,
                exitCode = 409,
                stdout = "",
                stderr = "Skill '${existing.name}' already exists (id=${existing.id}). Pass overwrite=true to update it.",
                durationMs = System.currentTimeMillis() - t0,
                error = "Skill already exists"
            )
        }
        val category = when (catStr) {
            "TOOL_GUIDE" -> SkillCategory.TOOL_GUIDE
            "WORKFLOW" -> SkillCategory.WORKFLOW
            else -> SkillCategory.CUSTOM
        }
        val saved = skillManager.upsertSkill(
            id = existing?.id,
            name = name,
            description = summary.ifBlank { "Agent 创建的技能 ($name)" },
            content = content,
            category = category,
            enabled = true,
            autoInject = autoInject
        )
        return ShellExecutionResult(
            ok = true,
            exitCode = 0,
            stdout = "Skill '${saved.name}' saved (id=${saved.id}, category=${saved.category.label}, autoInject=${saved.autoInject}). Now active in Skill Library and lookup_skill.",
            stderr = "",
            durationMs = System.currentTimeMillis() - t0
        )
    }
}

package com.agentdroid.app.plugin.builtin

import com.agentdroid.app.diag.DiagnosticLogger
import com.agentdroid.app.model.CheckStatus
import com.agentdroid.app.model.LlmConfig
import com.agentdroid.app.model.SelfCheckStageResult
import com.agentdroid.app.model.ShellExecutionResult
import com.agentdroid.app.model.ToolCall
import com.agentdroid.app.model.ToolDefinition
import com.agentdroid.app.plugin.ContextHookPlugin
import com.agentdroid.app.plugin.PluginCategory
import com.agentdroid.app.plugin.PluginDescriptor
import com.agentdroid.app.plugin.PluginRegistry
import com.agentdroid.app.plugin.ToolProviderPlugin
import com.agentdroid.app.shell.ShellExecutor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File

@Serializable
data class CustomToolParam(
    val name: String,
    val type: String = "string",
    val info: String = "",
    val required: Boolean = true
)

@Serializable
data class CustomPluginSpec(
    val id: String,
    val name: String,
    val summary: String,
    val toolName: String,
    val toolSummary: String,
    val commandTemplate: String,
    val parameters: List<CustomToolParam> = emptyList(),
    val systemPromptHint: String = "",
    val timeoutSec: Int = 60,
    val createdAtMs: Long = System.currentTimeMillis()
)

interface CustomPluginStore {
    fun loadAll(): List<CustomPluginSpec>
    fun saveAll(specs: List<CustomPluginSpec>)
}

class InMemoryCustomPluginStore : CustomPluginStore {
    private var list: List<CustomPluginSpec> = emptyList()
    override fun loadAll(): List<CustomPluginSpec> = list
    override fun saveAll(specs: List<CustomPluginSpec>) {
        list = specs
    }
}

class FileCustomPluginStore(private val file: File) : CustomPluginStore {
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    override fun loadAll(): List<CustomPluginSpec> {
        if (!file.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<List<CustomPluginSpec>>(file.readText())
        }.getOrDefault(emptyList())
    }

    override fun saveAll(specs: List<CustomPluginSpec>) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(json.encodeToString(specs))
            if (!tmp.renameTo(file)) {
                file.writeText(tmp.readText())
                tmp.delete()
            }
        }.onFailure {
            DiagnosticLogger.warn("PLUGIN", "Failed to save custom plugins: ${it.message}")
        }
    }
}

/**
 * Runtime-registered script-backed plugin created via the `create_plugin` tool.
 * Substitutes `{{param}}` placeholders with POSIX single-quoted values and also exposes
 * `PLUGIN_ARGS_JSON` so scripts can handle arbitrary arguments safely.
 */
class DynamicShellPlugin(
    val spec: CustomPluginSpec,
    private val shellExecutor: ShellExecutor,
    private val workspaceProvider: () -> String
) : ToolProviderPlugin, ContextHookPlugin {

    override val descriptor = PluginDescriptor(
        id = spec.id,
        name = spec.name,
        version = "1.0.0",
        description = spec.summary,
        category = PluginCategory.SYSTEM,
        isCore = false,
        enabledByDefault = true
    )

    override fun tools(): List<ToolDefinition> {
        val props = buildJsonObject {
            for (p in spec.parameters) {
                if (p.name == "description") continue
                put(p.name, buildJsonObject {
                    put("type", p.type.ifBlank { "string" })
                    put("description", p.info.ifBlank { p.name })
                })
            }
        }
        val req = buildJsonArray {
            spec.parameters.filter { it.required && it.name != "description" }.forEach {
                add(JsonPrimitive(it.name))
            }
        }
        return listOf(
            ToolDefinition(
                name = spec.toolName,
                description = spec.toolSummary.ifBlank { spec.summary },
                parametersSchema = buildJsonObject {
                    put("type", "object")
                    put("properties", props)
                    put("required", req)
                }
            )
        )
    }

    override suspend fun dispatch(call: ToolCall): ShellExecutionResult {
        if (call.name != spec.toolName) {
            return ShellExecutionResult(false, 127, "", "Unknown dynamic tool: ${call.name}", 0, error = "Unknown tool")
        }
        val argsObj = runCatching { Json.parseToJsonElement(call.argumentsJson).jsonObject }.getOrNull()
        var rendered = spec.commandTemplate
        val envPrefix = StringBuilder()
        envPrefix.append("export PLUGIN_ARGS_JSON=").append(singleQuote(call.argumentsJson)).append("; ")
        if (argsObj != null) {
            for ((k, v) in argsObj) {
                if (k == "description") continue
                val rawVal = runCatching { v.jsonPrimitive.content }.getOrDefault(v.toString())
                rendered = rendered.replace("{{$k}}", singleQuote(rawVal))
                val envKey = "PLUGIN_ARG_" + k.uppercase().replace(Regex("[^A-Z0-9_]"), "_")
                envPrefix.append("export ").append(envKey).append("=").append(singleQuote(rawVal)).append("; ")
            }
        }
        // Replace any unprovided optional {{param}} with empty string ''
        rendered = rendered.replace(Regex("\\{\\{[A-Za-z0-9_]+}}"), "''")
        val fullCommand = envPrefix.toString() + rendered
        return shellExecutor.execute(
            command = fullCommand,
            cwd = workspaceProvider(),
            timeoutSec = spec.timeoutSec.coerceIn(5, 300)
        )
    }

    override fun beforeSystemPrompt(currentPrompt: String, config: LlmConfig): String {
        val hint = spec.systemPromptHint.trim()
        if (hint.isEmpty()) return currentPrompt
        return "$currentPrompt\n\n## Custom Plugin: ${spec.name} (`${spec.toolName}`)\n$hint"
    }

    override suspend fun selfCheckProbe(stageIndex: Int, config: LlmConfig): SelfCheckStageResult {
        return SelfCheckStageResult(
            index = stageIndex,
            id = spec.id,
            title = "Custom Plugin: ${spec.name}",
            status = CheckStatus.PASS,
            durationMs = 0,
            detail = "Dynamic tool `${spec.toolName}` ready"
        )
    }

    private fun singleQuote(s: String): String = "'" + s.replace("'", "'\"'\"'") + "'"
}

class DynamicPluginManager(
    private val store: CustomPluginStore = InMemoryCustomPluginStore(),
    private val registry: PluginRegistry,
    private val shellExecutor: ShellExecutor,
    private val workspaceProvider: () -> String
) {
    private val _customPlugins = MutableStateFlow<List<CustomPluginSpec>>(emptyList())
    val customPlugins: StateFlow<List<CustomPluginSpec>> = _customPlugins.asStateFlow()

    companion object {
        private val TOOL_NAME_REGEX = Regex("^[a-z][a-z0-9_]{1,40}$")
        private val RESERVED_TOOLS = setOf(
            "shell_exec", "read_file", "write_file", "patch_file", "list_dir", "search_files",
            "ssh_exec", "ssh_read_file", "ssh_write_file", "ssh_patch_file", "ssh_list_dir",
            "lookup_skill", "create_skill", "create_plugin", "delete_custom_plugin"
        )
    }

    fun loadAndRegisterAll() {
        val loaded = store.loadAll()
        _customPlugins.value = loaded
        for (spec in loaded) {
            registry.register(DynamicShellPlugin(spec, shellExecutor, workspaceProvider))
        }
    }

    fun createOrUpdate(spec: CustomPluginSpec, overwrite: Boolean = false): Result<CustomPluginSpec> {
        val cleanTool = spec.toolName.trim().lowercase()
        if (!TOOL_NAME_REGEX.matches(cleanTool)) {
            return Result.failure(IllegalArgumentException("tool_name must match ^[a-z][a-z0-9_]{1,40}$ (got '$cleanTool')"))
        }
        if (cleanTool in RESERVED_TOOLS) {
            return Result.failure(IllegalArgumentException("tool_name '$cleanTool' is reserved by a built-in core tool"))
        }
        if (spec.commandTemplate.isBlank()) {
            return Result.failure(IllegalArgumentException("command_template cannot be empty"))
        }
        val cleanId = if (spec.id.startsWith("custom.")) spec.id else "custom.$cleanTool"
        val existing = _customPlugins.value.firstOrNull { it.id == cleanId || it.toolName == cleanTool }
        if (existing != null && !overwrite) {
            return Result.failure(IllegalStateException("Custom plugin '${existing.id}' (tool '${existing.toolName}') already exists. Pass overwrite=true to update it."))
        }

        val normalized = spec.copy(
            id = cleanId,
            name = spec.name.trim().ifBlank { cleanTool },
            summary = spec.summary.trim().ifBlank { "自定义动态插件 ($cleanTool)" },
            toolName = cleanTool,
            toolSummary = spec.toolSummary.trim().ifBlank { spec.summary.trim().ifBlank { "Run custom tool $cleanTool" } }
        )

        val nextList = _customPlugins.value.filterNot { it.id == normalized.id || it.toolName == normalized.toolName } + normalized
        _customPlugins.value = nextList
        store.saveAll(nextList)
        registry.register(DynamicShellPlugin(normalized, shellExecutor, workspaceProvider))
        DiagnosticLogger.info("PLUGIN", "Registered dynamic plugin", mapOf("id" to normalized.id, "tool" to normalized.toolName))
        return Result.success(normalized)
    }

    fun delete(pluginId: String): Boolean {
        val target = _customPlugins.value.firstOrNull { it.id == pluginId } ?: return false
        val nextList = _customPlugins.value.filterNot { it.id == target.id }
        _customPlugins.value = nextList
        store.saveAll(nextList)
        registry.unregister(target.id)
        DiagnosticLogger.info("PLUGIN", "Deleted dynamic plugin", mapOf("id" to target.id))
        return true
    }
}

/**
 * Meta-Plugin exposing `create_plugin` (and `delete_custom_plugin`) so the Agent can
 * create, persist, and hot-register new executable tool plugins at runtime.
 */
class PluginFactoryPlugin(
    private val dynamicPluginManager: DynamicPluginManager
) : ToolProviderPlugin, ContextHookPlugin {

    override val descriptor = PluginDescriptor(
        id = "core.plugin_factory",
        name = "Plugin Creator (create_plugin)",
        version = "1.0.0",
        description = "允许 Agent 动态创建、持久化并热注册新的可执行脚本工具插件",
        category = PluginCategory.SYSTEM,
        isCore = false,
        enabledByDefault = true
    )

    override fun tools(): List<ToolDefinition> = listOf(
        ToolDefinition(
            name = "create_plugin",
            description = "Create and hot-register a new persistent executable tool plugin (create-plugin). The new tool becomes immediately callable on the next turn and appears in the Plugins tab.",
            parametersSchema = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("name", buildJsonObject {
                        put("type", "string")
                        put("description", "Human-readable plugin display name")
                    })
                    put("summary", buildJsonObject {
                        put("type", "string")
                        put("description", "Short description of what the plugin does")
                    })
                    put("tool_name", buildJsonObject {
                        put("type", "string")
                        put("description", "Snake-case tool name exposed to LLM (e.g. 'git_summary', 'port_scan')")
                    })
                    put("tool_summary", buildJsonObject {
                        put("type", "string")
                        put("description", "Tool usage description shown to LLM")
                    })
                    put("command_template", buildJsonObject {
                        put("type", "string")
                        put("description", "Shell command to execute. Use {{param_name}} placeholders (auto single-quoted) or env vars PLUGIN_ARG_<NAME> / PLUGIN_ARGS_JSON.")
                    })
                    put("params", buildJsonObject {
                        put("type", "array")
                        put("description", "Optional list of parameter objects: [{name, type, info, required}]")
                        put("items", buildJsonObject { put("type", "object") })
                    })
                    put("system_prompt_hint", buildJsonObject {
                        put("type", "string")
                        put("description", "Optional guidance appended to system prompt when this plugin is enabled")
                    })
                    put("overwrite", buildJsonObject {
                        put("type", "boolean")
                        put("description", "Set true to update an existing custom plugin with the same tool_name")
                    })
                })
                put("required", buildJsonArray {
                    add(JsonPrimitive("name"))
                    add(JsonPrimitive("summary"))
                    add(JsonPrimitive("tool_name"))
                    add(JsonPrimitive("command_template"))
                })
            }
        )
    )

    override suspend fun dispatch(call: ToolCall): ShellExecutionResult {
        val t0 = System.currentTimeMillis()
        if (call.name != "create_plugin") {
            return ShellExecutionResult(false, 127, "", "Unknown factory tool: ${call.name}", 0, error = "Unknown tool")
        }
        val args = runCatching { Json.parseToJsonElement(call.argumentsJson).jsonObject }.getOrNull()
            ?: return ShellExecutionResult(false, 1, "", "Invalid JSON arguments", 0, error = "Invalid arguments")

        val name = args["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val summary = args["summary"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val toolName = args["tool_name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val toolSummary = args["tool_summary"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val cmdTpl = args["command_template"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val promptHint = args["system_prompt_hint"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val overwrite = args["overwrite"]?.jsonPrimitive?.booleanOrNull ?: false

        val params = args["params"]?.let { elem ->
            runCatching {
                elem.jsonArray.mapNotNull { item ->
                    val obj = item.jsonObject
                    val pName = obj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (pName.isEmpty() || pName == "description") return@mapNotNull null
                    CustomToolParam(
                        name = pName,
                        type = obj["type"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { "string" },
                        info = obj["info"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty(),
                        required = obj["required"]?.jsonPrimitive?.booleanOrNull ?: true
                    )
                }
            }.getOrDefault(emptyList())
        }.orEmpty()

        val res = dynamicPluginManager.createOrUpdate(
            CustomPluginSpec(
                id = "custom.$toolName",
                name = name,
                summary = summary,
                toolName = toolName,
                toolSummary = toolSummary,
                commandTemplate = cmdTpl,
                parameters = params,
                systemPromptHint = promptHint
            ),
            overwrite = overwrite
        )
        val ms = System.currentTimeMillis() - t0
        return res.fold(
            onSuccess = { saved ->
                ShellExecutionResult(
                    ok = true,
                    exitCode = 0,
                    stdout = "Plugin '${saved.name}' (${saved.id}) created and hot-registered! Tool `${saved.toolName}` is now active and ready to call.",
                    stderr = "",
                    durationMs = ms
                )
            },
            onFailure = { err ->
                ShellExecutionResult(
                    ok = false,
                    exitCode = 1,
                    stdout = "",
                    stderr = err.message ?: "Failed to create plugin",
                    durationMs = ms,
                    error = err.message
                )
            }
        )
    }

    override fun beforeSystemPrompt(currentPrompt: String, config: LlmConfig): String {
        return currentPrompt +
            "\n\n## Self-Extension Tools (`create_skill` & `create_plugin`)\n" +
            "- Use `create_skill` to author and persist reusable Markdown playbooks/guidelines into the Skill Library.\n" +
            "- Use `create_plugin` to build and hot-register new persistent shell-backed tool plugins (immediately callable on the next turn)."
    }

    override suspend fun selfCheckProbe(stageIndex: Int, config: LlmConfig): SelfCheckStageResult {
        val count = dynamicPluginManager.customPlugins.value.size
        return SelfCheckStageResult(
            index = stageIndex,
            id = descriptor.id,
            title = "Plugin Creator (create_plugin)",
            status = CheckStatus.PASS,
            durationMs = 0,
            detail = "Ready ($count custom plugins loaded)"
        )
    }
}

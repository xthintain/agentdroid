package com.agentdroid.app.plugin

import com.agentdroid.app.model.CheckStatus
import com.agentdroid.app.model.LlmConfig
import com.agentdroid.app.model.SelfCheckStageResult
import com.agentdroid.app.model.ShellExecutionResult
import com.agentdroid.app.model.ToolCall
import com.agentdroid.app.model.ToolDefinition
import com.agentdroid.app.ssh.PersistentSshManager
import com.agentdroid.app.ssh.SessionSshOverride
import com.agentdroid.app.ssh.SshConfig
import kotlin.coroutines.coroutineContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * Zero-Footprint Remote SSH2/SFTP Plugin (Linux & Windows).
 * - Leaves zero files, daemons, or sessions on the remote host
 * - Keeps all conversation & state 100% local on Android
 * - Uses persistent multiplexed SSH2 session + Linux stdin / Windows UTF-16LE Base64 + SFTP
 */
class SshRemotePlugin(
    private val sshManager: PersistentSshManager,
    private val sshConfigProvider: () -> SshConfig,
    private val injectGlobalPrompt: Boolean = true
) : ToolProviderPlugin, ContextHookPlugin {

    private val json = Json { ignoreUnknownKeys = true }

    override val descriptor = PluginDescriptor(
        id = "runtime.ssh_remote",
        name = "Zero-Footprint SSH Remote (Linux/Win)",
        version = "3.0.0-rc",
        category = PluginCategory.RUNTIME,
        description = "零残留 SSH2 长连接复用（Linux sh -s Stdin / Windows PowerShell Base64 / SFTP 内存直读）",
        enabledByDefault = true,
        isCore = false
    )

    override fun onDisable() {
        sshManager.disconnect()
    }

    override fun beforeSystemPrompt(basePrompt: String, config: LlmConfig): String {
        if (!injectGlobalPrompt) return basePrompt
        val sc = sshConfigProvider()
        if (!sc.isConfigured) return basePrompt
        return basePrompt + "\n\n## Remote SSH Plugin Enabled\n" +
            "Remote host `${sc.username}@${sc.host}:${sc.port}` (OS=${sc.osHint.name}) is available via `ssh_exec`, `ssh_read_file`, and `ssh_list_dir`. " +
            "Do NOT leave temporary files, daemons, or scripts on the remote machine; use `ssh_read_file` (SFTP) for reading remote files and `ssh_exec` for stateless commands."
    }

    override fun tools(): List<ToolDefinition> {
        if (injectGlobalPrompt && !sshConfigProvider().isConfigured) return emptyList()
        return listOf(
        ToolDefinition(
            name = "ssh_exec",
            description = "Execute a command on the configured remote Linux/Windows host over persistent SSH2 (zero escaping, zero remote files).",
            parametersSchema = buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("command") {
                        put("type", "string")
                        put("description", "Raw shell (Linux) or PowerShell (Windows) command.")
                    }
                    putJsonObject("cwd") {
                        put("type", "string")
                        put("description", "Optional remote working directory.")
                    }
                    putJsonObject("timeout_sec") {
                        put("type", "integer")
                        put("description", "Timeout in seconds (default 60).")
                    }
                    putJsonObject("estimated_duration_sec") {
                        put("type", "integer")
                        put("description", "Hidden internal estimate in seconds of how long this remote command normally takes (e.g. 3 for ls/uname, 30 for builds/tests, 120 for package installs). Never shown to the user; used strictly to detect lag or hang accurately.")
                    }
                }
                put("required", buildJsonArray { add(JsonPrimitive("command")) })
            }
        ),
        ToolDefinition(
            name = "ssh_read_file",
            description = "Read bounded line range from a remote file directly into memory over SFTP (zero shell escaping).",
            parametersSchema = buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("path") {
                        put("type", "string")
                        put("description", "Remote file path.")
                    }
                    putJsonObject("start_line") { put("type", "integer") }
                    putJsonObject("end_line") { put("type", "integer") }
                }
                put("required", buildJsonArray { add(JsonPrimitive("path")) })
            }
        ),
        ToolDefinition(
            name = "ssh_list_dir",
            description = "List entries in a remote directory over SFTP (zero shell invocation).",
            parametersSchema = buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("path") {
                        put("type", "string")
                        put("description", "Remote directory path (optional, defaults to configured remote cwd).")
                    }
                }
            }
        ),
        ToolDefinition(
            name = "ssh_write_file",
            description = "Write or overwrite a remote file directly over SFTP (zero shell escaping, zero temp files) and return Unified Diff.",
            parametersSchema = buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("path") { put("type", "string"); put("description", "Remote file path.") }
                    putJsonObject("content") { put("type", "string"); put("description", "UTF-8 file content.") }
                }
                put("required", buildJsonArray { add(JsonPrimitive("path")); add(JsonPrimitive("content")) })
            }
        ),
        ToolDefinition(
            name = "ssh_patch_file",
            description = "Apply exact search-and-replace patch to a remote file in memory over SFTP (zero temp files) and return Unified Diff.",
            parametersSchema = buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("path") { put("type", "string"); put("description", "Remote file path.") }
                    putJsonObject("old_text") { put("type", "string"); put("description", "Exact text to replace.") }
                    putJsonObject("new_text") { put("type", "string"); put("description", "Replacement text.") }
                }
                put("required", buildJsonArray { add(JsonPrimitive("path")); add(JsonPrimitive("old_text")); add(JsonPrimitive("new_text")) })
            }
        )
    )
    }

    override suspend fun dispatch(call: ToolCall): ShellExecutionResult {
        val args: JsonObject = try {
            if (call.argumentsJson.isBlank()) JsonObject(emptyMap())
            else json.parseToJsonElement(call.argumentsJson).jsonObject
        } catch (e: Exception) {
            return ShellExecutionResult(false, 2, "", "", 0, error = "Invalid JSON args: ${e.message}")
        }

        val activeMgr = coroutineContext[SessionSshOverride]?.sshManager ?: sshManager
        return when (call.name) {
            "ssh_exec" -> {
                val cmd = args["command"]?.jsonPrimitive?.content.orEmpty()
                if (cmd.isBlank()) return ShellExecutionResult(false, 2, "", "", 0, error = "Missing required argument: command")
                val cwd = args["cwd"]?.jsonPrimitive?.content
                val timeout = args["timeout_sec"]?.jsonPrimitive?.intOrNull ?: 60
                activeMgr.exec(cmd, cwd, timeout)
            }
            "ssh_read_file" -> {
                val path = args["path"]?.jsonPrimitive?.content.orEmpty()
                if (path.isBlank()) return ShellExecutionResult(false, 2, "", "", 0, error = "Missing required argument: path")
                val s = args["start_line"]?.jsonPrimitive?.intOrNull ?: 1
                val e = args["end_line"]?.jsonPrimitive?.intOrNull ?: 250
                activeMgr.sftpReadFile(path, s, e)
            }
            "ssh_list_dir" -> {
                val path = args["path"]?.jsonPrimitive?.content.orEmpty()
                activeMgr.sftpListDir(path)
            }
            "ssh_write_file" -> {
                val path = args["path"]?.jsonPrimitive?.content.orEmpty()
                val content = args["content"]?.jsonPrimitive?.content ?: return ShellExecutionResult(false, 2, "", "", 0, error = "Missing content")
                activeMgr.sftpWriteFile(path, content)
            }
            "ssh_patch_file" -> {
                val path = args["path"]?.jsonPrimitive?.content.orEmpty()
                val oldText = args["old_text"]?.jsonPrimitive?.content.orEmpty()
                val newText = args["new_text"]?.jsonPrimitive?.content.orEmpty()
                activeMgr.sftpPatchFile(path, oldText, newText)
            }
            else -> ShellExecutionResult(false, 127, "", "", 0, error = "Unknown SSH tool: ${call.name}")
        }
    }

    override suspend fun selfCheckProbe(index: Int, config: LlmConfig): SelfCheckStageResult {
        val t0 = System.currentTimeMillis()
        val override = coroutineContext[SessionSshOverride]
        val sc = override?.sshConfig ?: sshConfigProvider()
        val activeMgr = override?.sshManager ?: sshManager
        if (!sc.isConfigured) {
            return SelfCheckStageResult(
                index, descriptor.id, "SSH 远程主机长连接探活 (Linux/Win)",
                CheckStatus.WARN, System.currentTimeMillis() - t0,
                "Skipped: SSH remote host not configured yet (configure in Settings -> SSH)."
            )
        }
        val res = activeMgr.exec("echo SSH_REMOTE_PROBE_OK", timeoutSec = 15)
        val ms = System.currentTimeMillis() - t0
        return if (res.ok && res.stdout.contains("SSH_REMOTE_PROBE_OK")) {
            SelfCheckStageResult(
                index, descriptor.id, "SSH 远程主机长连接探活 (Linux/Win)",
                CheckStatus.PASS, ms,
                "Connected ${sc.username}@${sc.host}:${sc.port}, round-trip=${res.durationMs}ms (zero remote files)"
            )
        } else {
            SelfCheckStageResult(
                index, descriptor.id, "SSH 远程主机长连接探活 (Linux/Win)",
                CheckStatus.FAIL, ms,
                "SSH probe failed: ${res.error ?: res.stderr.take(160)}"
            )
        }
    }
}

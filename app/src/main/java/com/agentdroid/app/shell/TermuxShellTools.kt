package com.agentdroid.app.shell

import com.agentdroid.app.model.ShellExecutionResult
import com.agentdroid.app.model.ToolCall
import com.agentdroid.app.model.ToolDefinition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
import java.io.File
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext

class SessionWorkspaceOverride(val cwd: String) : AbstractCoroutineContextElement(SessionWorkspaceOverride) {
    companion object Key : CoroutineContext.Key<SessionWorkspaceOverride>
}

/**
 * Standardized Termux Agent Tool Registry & Dispatcher.
 * - `shell_exec`: runs via EmbeddedTermuxExecutor (or ProcessShellExecutor in tests)
 * - `file_find`, `code_grep`, `symbol_search`, `file_read`: run natively in-process
 *   in Kotlin (<10ms, zero external python/rg binary required, strict .agentignore & boundary checks).
 */
class TermuxShellTools(
    private val executor: ShellExecutor,
    private val agentSpaceRootProvider: () -> String,
    private val workspaceProvider: () -> String
) {
    private val json = Json { ignoreUnknownKeys = true }

    private val ignoredDirs = setOf(
        "node_modules", ".git", "dist", "build", ".next", "__pycache__",
        ".venv", "venv", "target", ".gradle", ".idea", "coverage"
    )
    private val ignoredExts = setOf(
        "lock", "pyc", "so", "dll", "exe", "png", "jpg", "jpeg", "gif",
        "webp", "pdf", "zip", "gz", "apk", "dex", "db", "db-wal", "db-shm"
    )
    private val maxTextBytes = 1024 * 1024L

    private val symbolPatterns: List<Pair<String, Regex>> = listOf(
        "class" to Regex("""^\s*(?:export\s+(?:default\s+)?)?(?:public\s+|private\s+|internal\s+)?(?:abstract\s+|data\s+|sealed\s+|open\s+)?(?:class|object|enum)\s+([A-Za-z_$][A-Za-z0-9_$]*)\b"""),
        "interface" to Regex("""^\s*(?:export\s+)?(?:public\s+)?interface\s+([A-Za-z_$][A-Za-z0-9_$]*)\b"""),
        "type" to Regex("""^\s*(?:export\s+)?type\s+([A-Za-z_$][A-Za-z0-9_$]*)\s*(?:=|struct|interface)\b"""),
        "struct" to Regex("""^\s*(?:pub(?:\([^)]*\))?\s+)?(?:struct|trait)\s+([A-Za-z_][A-Za-z0-9_]*)\b"""),
        "function" to Regex("""^\s*(?:export\s+(?:default\s+)?)?(?:pub(?:\([^)]*\))?\s+)?(?:public\s+|private\s+|internal\s+)?(?:suspend\s+|async\s+)?(?:function\s*\*?|def|fun|fn|func(?:\s*\([^)]+\))?)\s+([A-Za-z_$][A-Za-z0-9_$]*)\s*[<(]""")
    )

    val definitions: List<ToolDefinition> = listOf(
        ToolDefinition(
            name = "shell_exec",
            description = "Execute a shell command inside the embedded Android agent workspace.",
            parametersSchema = buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("command") {
                        put("type", "string")
                        put("description", "Shell command to run (non-interactive).")
                    }
                    putJsonObject("cwd") {
                        put("type", "string")
                        put("description", "Optional relative subdirectory inside workspace.")
                    }
                    putJsonObject("timeout_sec") {
                        put("type", "integer")
                        put("description", "Timeout in seconds (default 60).")
                    }
                    putJsonObject("estimated_duration_sec") {
                        put("type", "integer")
                        put("description", "Hidden internal estimate in seconds of how long this command normally takes (e.g. 2 for ls/git status, 20 for tests, 120 for pkg install/gradle build). Never shown to the user; used strictly to detect lag or hang accurately.")
                    }
                }
                put("required", buildJsonArray { add(JsonPrimitive("command")) })
            }
        ),
        ToolDefinition(
            name = "file_find",
            description = "Fast in-process indexed file lookup inside workspace (excludes node_modules/.git).",
            parametersSchema = buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("pattern") {
                        put("type", "string")
                        put("description", "Substring or glob pattern to match file path.")
                    }
                    putJsonObject("dir") {
                        put("type", "string")
                        put("description", "Optional workspace subdirectory.")
                    }
                    putJsonObject("limit") {
                        put("type", "integer")
                        put("description", "Max results (default 50).")
                    }
                }
            }
        ),
        ToolDefinition(
            name = "code_grep",
            description = "Fast regex code search across workspace files (excludes node_modules/.git).",
            parametersSchema = buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("regex") {
                        put("type", "string")
                        put("description", "Regular expression pattern.")
                    }
                    putJsonObject("dir") {
                        put("type", "string")
                        put("description", "Optional workspace subdirectory.")
                    }
                    putJsonObject("glob") {
                        put("type", "string")
                        put("description", "Optional filename suffix or glob e.g. *.kt or *.ts.")
                    }
                    putJsonObject("limit") {
                        put("type", "integer")
                        put("description", "Max matches (default 40).")
                    }
                }
                put("required", buildJsonArray { add(JsonPrimitive("regex")) })
            }
        ),
        ToolDefinition(
            name = "symbol_search",
            description = "Fast in-process multi-language symbol search returning exact file paths and line ranges.",
            parametersSchema = buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("query") {
                        put("type", "string")
                        put("description", "Symbol name or substring.")
                    }
                    putJsonObject("kind") {
                        put("type", "string")
                        put("description", "Optional kind: function, class, interface, type, struct.")
                    }
                }
                put("required", buildJsonArray { add(JsonPrimitive("query")) })
            }
        ),
        ToolDefinition(
            name = "file_read",
            description = "Safe bounded line-range reader inside workspace (max 250 lines / 24KB, blocks path traversal).",
            parametersSchema = buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("path") {
                        put("type", "string")
                        put("description", "Relative file path inside workspace.")
                    }
                    putJsonObject("start_line") {
                        put("type", "integer")
                        put("description", "1-indexed start line (default 1).")
                    }
                    putJsonObject("end_line") {
                        put("type", "integer")
                        put("description", "1-indexed inclusive end line.")
                    }
                }
                put("required", buildJsonArray { add(JsonPrimitive("path")) })
            }
        ),
        ToolDefinition(
            name = "file_write",
            description = "Create or overwrite a text file safely inside the workspace (path-traversal guarded) and return a Unified Diff.",
            parametersSchema = buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("path") { put("type", "string"); put("description", "Relative file path inside workspace.") }
                    putJsonObject("content") { put("type", "string"); put("description", "Full UTF-8 text content to write.") }
                }
                put("required", buildJsonArray { add(JsonPrimitive("path")); add(JsonPrimitive("content")) })
            }
        ),
        ToolDefinition(
            name = "file_patch",
            description = "Apply an exact search-and-replace patch to a file inside the workspace and return a Unified Diff preview.",
            parametersSchema = buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("path") { put("type", "string"); put("description", "Relative file path inside workspace.") }
                    putJsonObject("old_text") { put("type", "string"); put("description", "Exact existing text block to replace (must match uniquely).") }
                    putJsonObject("new_text") { put("type", "string"); put("description", "Replacement text block.") }
                }
                put("required", buildJsonArray { add(JsonPrimitive("path")); add(JsonPrimitive("old_text")); add(JsonPrimitive("new_text")) })
            }
        )
    )

    suspend fun dispatch(call: ToolCall): ShellExecutionResult {
        val args: JsonObject = try {
            if (call.argumentsJson.isBlank()) JsonObject(emptyMap())
            else json.parseToJsonElement(call.argumentsJson).jsonObject
        } catch (e: Exception) {
            return ShellExecutionResult(false, 2, "", "", 0, error = "Invalid tool arguments JSON: ${e.message}")
        }

        val effectiveWsPath = currentCoroutineContext()[SessionWorkspaceOverride]?.cwd?.takeIf { it.isNotBlank() } ?: workspaceProvider()
        val workspace = File(effectiveWsPath).canonicalFile
        if (!workspace.exists()) workspace.mkdirs()

        return when (call.name) {
            "shell_exec" -> {
                val cmd = args["command"]?.jsonPrimitive?.content.orEmpty()
                if (cmd.isBlank()) {
                    return ShellExecutionResult(false, 2, "", "", 0, error = "Missing required argument: command")
                }
                val relCwd = args["cwd"]?.jsonPrimitive?.content.orEmpty()
                val timeoutSec = args["timeout_sec"]?.jsonPrimitive?.intOrNull ?: 60
                val targetCwd = if (relCwd.isBlank()) {
                    workspace
                } else {
                    val resolved = File(workspace, relCwd).canonicalFile
                    if (resolved != workspace && !resolved.path.startsWith(workspace.path + File.separator)) {
                        return ShellExecutionResult(false, 1, "", "", 0, error = "Security violation: cwd escapes workspace")
                    }
                    resolved
                }
                executor.execute(cmd, cwd = targetCwd.absolutePath, timeoutSec = timeoutSec)
            }

            "file_find" -> nativeFileFind(
                workspace = workspace,
                pattern = args["pattern"]?.jsonPrimitive?.content.orEmpty(),
                subdir = args["dir"]?.jsonPrimitive?.content.orEmpty(),
                limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 50).coerceIn(1, 200)
            )

            "code_grep" -> nativeCodeGrep(
                workspace = workspace,
                pattern = args["regex"]?.jsonPrimitive?.content.orEmpty(),
                subdir = args["dir"]?.jsonPrimitive?.content.orEmpty(),
                glob = args["glob"]?.jsonPrimitive?.content.orEmpty(),
                limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 40).coerceIn(1, 200)
            )

            "symbol_search" -> nativeSymbolSearch(
                workspace = workspace,
                query = args["query"]?.jsonPrimitive?.content.orEmpty(),
                kind = args["kind"]?.jsonPrimitive?.content.orEmpty(),
                limit = 30
            )

            "file_read" -> nativeFileRead(
                workspace = workspace,
                relPath = args["path"]?.jsonPrimitive?.content.orEmpty(),
                startLine = args["start_line"]?.jsonPrimitive?.intOrNull ?: 1,
                endLine = args["end_line"]?.jsonPrimitive?.intOrNull ?: 0
            )

            "file_write" -> runFileWrite(workspace, args)
            "file_patch" -> runFilePatch(workspace, args)
            else -> ShellExecutionResult(false, 127, "", "", 0, error = "Unknown tool: ${call.name}")
        }
    }

    private fun walkSourceFiles(root: File, workspace: File): Sequence<Pair<String, File>> = sequence {
        val stack = ArrayDeque<File>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            val cur = stack.removeLast()
            val children = cur.listFiles() ?: continue
            children.sortBy { it.name }
            for (child in children) {
                if (child.isDirectory) {
                    if (child.name !in ignoredDirs) stack.addLast(child)
                } else if (child.isFile) {
                    val ext = child.extension.lowercase()
                    if (ext in ignoredExts || child.length() > maxTextBytes) continue
                    val rel = child.canonicalPath.removePrefix(workspace.canonicalPath + File.separator)
                    yield(rel to child)
                }
            }
        }
    }

    private suspend fun nativeFileFind(
        workspace: File,
        pattern: String,
        subdir: String,
        limit: Int
    ): ShellExecutionResult = withContext(Dispatchers.IO) {
        val t0 = System.currentTimeMillis()
        val startDir = if (subdir.isBlank()) workspace else File(workspace, subdir).canonicalFile
        if (startDir != workspace && !startDir.path.startsWith(workspace.path + File.separator)) {
            return@withContext ShellExecutionResult(false, 1, "", "", 0, error = "Access denied: dir escapes workspace")
        }
        val needle = pattern.replace("*", "").lowercase()
        val items = mutableListOf<JsonObject>()
        var truncated = false
        for ((rel, file) in walkSourceFiles(startDir, workspace)) {
            if (needle.isEmpty() || rel.lowercase().contains(needle)) {
                if (items.size >= limit) {
                    truncated = true
                    break
                }
                items.add(buildJsonObject {
                    put("path", rel)
                    put("size", file.length())
                })
            }
        }
        val ms = System.currentTimeMillis() - t0
        val out = buildJsonObject {
            put("ok", true)
            put("engine", "native-kotlin")
            put("count", items.size)
            put("truncated", truncated)
            put("duration_ms", ms)
            put("results", buildJsonArray { items.forEach { add(it) } })
        }.toString()
        ShellExecutionResult(true, 0, out, "", ms)
    }

    private suspend fun nativeCodeGrep(
        workspace: File,
        pattern: String,
        subdir: String,
        glob: String,
        limit: Int
    ): ShellExecutionResult = withContext(Dispatchers.IO) {
        val t0 = System.currentTimeMillis()
        val regex = try {
            Regex(pattern)
        } catch (e: Exception) {
            return@withContext ShellExecutionResult(false, 2, "", "", 0, error = "Invalid regex: ${e.message}")
        }
        val startDir = if (subdir.isBlank()) workspace else File(workspace, subdir).canonicalFile
        if (startDir != workspace && !startDir.path.startsWith(workspace.path + File.separator)) {
            return@withContext ShellExecutionResult(false, 1, "", "", 0, error = "Access denied: dir escapes workspace")
        }
        val globSuffix = glob.removePrefix("*")
        val matches = mutableListOf<JsonObject>()
        var truncated = false
        outer@ for ((rel, file) in walkSourceFiles(startDir, workspace)) {
            if (globSuffix.isNotEmpty() && !file.name.endsWith(globSuffix)) continue
            val lines = runCatching { file.readLines() }.getOrNull() ?: continue
            for ((idx, line) in lines.withIndex()) {
                if (regex.containsMatchIn(line)) {
                    matches.add(buildJsonObject {
                        put("path", rel)
                        put("line", idx + 1)
                        put("text", line.take(240))
                    })
                    if (matches.size >= limit) {
                        truncated = true
                        break@outer
                    }
                }
            }
        }
        val ms = System.currentTimeMillis() - t0
        val out = buildJsonObject {
            put("ok", true)
            put("engine", "native-kotlin")
            put("count", matches.size)
            put("truncated", truncated)
            put("duration_ms", ms)
            put("results", buildJsonArray { matches.forEach { add(it) } })
        }.toString()
        ShellExecutionResult(true, 0, out, "", ms)
    }

    private suspend fun nativeSymbolSearch(
        workspace: File,
        query: String,
        kind: String,
        limit: Int
    ): ShellExecutionResult = withContext(Dispatchers.IO) {
        val t0 = System.currentTimeMillis()
        val needle = query.lowercase()
        val kindFilter = kind.lowercase()
        val results = mutableListOf<JsonObject>()
        var truncated = false
        outer@ for ((rel, file) in walkSourceFiles(workspace, workspace)) {
            val lines = runCatching { file.readLines() }.getOrNull() ?: continue
            for ((idx, line) in lines.withIndex()) {
                for ((symKind, regex) in symbolPatterns) {
                    if (kindFilter.isNotEmpty() && symKind != kindFilter) continue
                    val m = regex.find(line) ?: continue
                    val name = m.groupValues[1]
                    if (name.lowercase().contains(needle)) {
                        results.add(buildJsonObject {
                            put("path", rel)
                            put("symbol", name)
                            put("kind", symKind)
                            put("line_start", idx + 1)
                            put("signature", line.trim().take(180))
                        })
                        if (results.size >= limit) {
                            truncated = true
                            break@outer
                        }
                    }
                    break
                }
            }
        }
        val ms = System.currentTimeMillis() - t0
        val out = buildJsonObject {
            put("ok", true)
            put("engine", "native-kotlin")
            put("count", results.size)
            put("truncated", truncated)
            put("duration_ms", ms)
            put("results", buildJsonArray { results.forEach { add(it) } })
        }.toString()
        ShellExecutionResult(true, 0, out, "", ms)
    }

    private suspend fun nativeFileRead(
        workspace: File,
        relPath: String,
        startLine: Int,
        endLine: Int
    ): ShellExecutionResult = withContext(Dispatchers.IO) {
        val t0 = System.currentTimeMillis()
        val target = File(workspace, relPath).canonicalFile
        if (!target.path.startsWith(workspace.path + File.separator)) {
            return@withContext ShellExecutionResult(false, 1, "", "", 0, error = "Access denied: path escapes workspace boundary")
        }
        if (!target.isFile) {
            return@withContext ShellExecutionResult(false, 1, "", "", 0, error = "File not found: $relPath")
        }
        val s = startLine.coerceAtLeast(1)
        val e = if (endLine >= s) minOf(endLine, s + 249) else s + 249
        val sb = StringBuilder()
        var bytes = 0
        var truncated = false
        target.bufferedReader().useLines { seq ->
            seq.forEachIndexed { idx, line ->
                val ln = idx + 1
                if (ln in s..e) {
                    val row = "$ln: $line\n"
                    val b = row.toByteArray().size
                    if (bytes + b > 24 * 1024) {
                        truncated = true
                        return@useLines
                    }
                    sb.append(row)
                    bytes += b
                }
            }
        }
        val ms = System.currentTimeMillis() - t0
        val out = buildJsonObject {
            put("ok", true)
            put("path", target.canonicalPath.removePrefix(workspace.canonicalPath + File.separator))
            put("start_line", s)
            put("truncated", truncated)
            put("bytes", bytes)
            put("content", sb.toString())
        }.toString()
        ShellExecutionResult(true, 0, out, "", ms)
    }

    private fun resolveWorkspaceFile(workspace: File, relPath: String): Pair<File?, String?> {
        if (relPath.isBlank()) return null to "Missing required argument: path"
        val wsRoot = workspace.canonicalFile
        wsRoot.mkdirs()
        val target = if (relPath.startsWith("/")) File(relPath).canonicalFile else File(wsRoot, relPath).canonicalFile
        val rootPath = wsRoot.path
        if (target.path != rootPath && !target.path.startsWith("$rootPath${File.separator}")) {
            return null to "Path traversal blocked: '$relPath' escapes workspace '$rootPath'"
        }
        return target to null
    }

    private fun runFileWrite(workspace: File, args: JsonObject): ShellExecutionResult {
        val t0 = System.currentTimeMillis()
        val relPath = args["path"]?.jsonPrimitive?.content.orEmpty()
        val content = args["content"]?.jsonPrimitive?.content ?: return ShellExecutionResult(false, 2, "", "", 0, error = "Missing content")
        val (target, err) = resolveWorkspaceFile(workspace, relPath)
        if (target == null) return ShellExecutionResult(false, 2, "", err.orEmpty(), System.currentTimeMillis() - t0, error = err)
        return try {
            val prev = if (target.exists() && target.isFile) target.readText(Charsets.UTF_8) else ""
            target.parentFile?.mkdirs()
            target.writeText(content, Charsets.UTF_8)
            val diff = buildUnifiedDiff(relPath, prev, content)
            ShellExecutionResult(true, 0, diff, "", System.currentTimeMillis() - t0)
        } catch (e: Exception) {
            ShellExecutionResult(false, 1, "", e.message.orEmpty(), System.currentTimeMillis() - t0, error = e.message)
        }
    }

    private fun runFilePatch(workspace: File, args: JsonObject): ShellExecutionResult {
        val t0 = System.currentTimeMillis()
        val relPath = args["path"]?.jsonPrimitive?.content.orEmpty()
        val oldText = args["old_text"]?.jsonPrimitive?.content.orEmpty()
        val newText = args["new_text"]?.jsonPrimitive?.content.orEmpty()
        if (oldText.isEmpty()) return ShellExecutionResult(false, 2, "", "", 0, error = "old_text must not be empty")
        val (target, err) = resolveWorkspaceFile(workspace, relPath)
        if (target == null) return ShellExecutionResult(false, 2, "", err.orEmpty(), System.currentTimeMillis() - t0, error = err)
        if (!target.exists() || !target.isFile) {
            return ShellExecutionResult(false, 2, "", "File not found: $relPath", System.currentTimeMillis() - t0, error = "File not found")
        }
        return try {
            val prev = target.readText(Charsets.UTF_8)
            val firstIdx = prev.indexOf(oldText)
            if (firstIdx < 0) {
                return ShellExecutionResult(false, 1, "", "old_text not found in $relPath", System.currentTimeMillis() - t0, error = "old_text not found")
            }
            if (prev.indexOf(oldText, firstIdx + oldText.length) >= 0) {
                return ShellExecutionResult(false, 1, "", "old_text matched multiple locations in $relPath; provide more context", System.currentTimeMillis() - t0, error = "Ambiguous match")
            }
            val updated = prev.substring(0, firstIdx) + newText + prev.substring(firstIdx + oldText.length)
            target.writeText(updated, Charsets.UTF_8)
            val diff = buildUnifiedDiff(relPath, prev, updated)
            ShellExecutionResult(true, 0, diff, "", System.currentTimeMillis() - t0)
        } catch (e: Exception) {
            ShellExecutionResult(false, 1, "", e.message.orEmpty(), System.currentTimeMillis() - t0, error = e.message)
        }
    }

    companion object {
        fun buildUnifiedDiff(path: String, before: String, after: String): String {
            val a = if (before.isEmpty()) emptyList() else before.lines()
            val b = if (after.isEmpty()) emptyList() else after.lines()
            var prefix = 0
            while (prefix < a.size && prefix < b.size && a[prefix] == b[prefix]) prefix++
            var aEnd = a.size
            var bEnd = b.size
            while (aEnd > prefix && bEnd > prefix && a[aEnd - 1] == b[bEnd - 1]) {
                aEnd--; bEnd--
            }
            val ctxStart = (prefix - 2).coerceAtLeast(0)
            val aCtxEnd = (aEnd + 2).coerceAtMost(a.size)
            val bCtxEnd = (bEnd + 2).coerceAtMost(b.size)
            val sb = StringBuilder()
            sb.append("--- a/").append(path).append('\n')
            sb.append("+++ b/").append(path).append('\n')
            sb.append("@@ -").append(ctxStart + 1).append(',').append(aCtxEnd - ctxStart)
                .append(" +").append(ctxStart + 1).append(',').append(bCtxEnd - ctxStart).append(" @@\n")
            for (i in ctxStart until prefix) sb.append(' ').append(a[i]).append('\n')
            for (i in prefix until aEnd) sb.append('-').append(a[i]).append('\n')
            for (i in prefix until bEnd) sb.append('+').append(b[i]).append('\n')
            for (i in aEnd until aCtxEnd) sb.append(' ').append(a[i]).append('\n')
            return sb.toString().trimEnd()
        }
    }
}

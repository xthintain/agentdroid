package com.agentdroid.app.plugin

import com.agentdroid.app.BuildConfig
import com.agentdroid.app.diag.DiagnosticLogger
import com.agentdroid.app.model.CheckStatus
import com.agentdroid.app.model.LlmConfig
import com.agentdroid.app.model.SelfCheckStageResult
import com.agentdroid.app.model.ShellExecutionResult
import com.agentdroid.app.model.ToolCall
import com.agentdroid.app.model.ToolDefinition
import com.agentdroid.app.shell.OutputGuard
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
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Lightweight Web Fetch & Docs Reader plugin:
 * Fetches HTTP/HTTPS documentation, raw GitHub files, or API error references cleanly
 * with HTML script/style stripping and OutputGuard truncation.
 */
class WebFetchPlugin(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()
) : ToolProviderPlugin {

    private val json = Json { ignoreUnknownKeys = true }

    override val descriptor = PluginDescriptor(
        id = "network.web_fetch",
        name = "Web Fetch & Docs Reader",
        version = "3.3.0",
        category = PluginCategory.WORKSPACE,
        description = "联网拉取技术文档、GitHub Raw 源码或报错链接（自动清洗 HTML 标签与 24KB 截断）",
        enabledByDefault = true,
        isCore = false
    )

    override fun tools(): List<ToolDefinition> = listOf(
        ToolDefinition(
            name = "web_fetch",
            description = "Fetch a public HTTP/HTTPS webpage, raw source file, or JSON endpoint and return clean readable text.",
            parametersSchema = buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("url") {
                        put("type", "string")
                        put("description", "Full http:// or https:// URL to fetch.")
                    }
                    putJsonObject("max_chars") {
                        put("type", "integer")
                        put("description", "Optional max characters to return (default 12000, max 24000).")
                    }
                }
                put("required", buildJsonArray { add(JsonPrimitive("url")) })
            }
        )
    )

    override suspend fun dispatch(call: ToolCall): ShellExecutionResult = withContext(Dispatchers.IO) {
        if (call.name != "web_fetch") {
            return@withContext ShellExecutionResult(false, 127, "", "", 0, error = "Unknown tool: ${call.name}")
        }
        val t0 = System.currentTimeMillis()
        val args: JsonObject = try {
            if (call.argumentsJson.isBlank()) JsonObject(emptyMap())
            else json.parseToJsonElement(call.argumentsJson).jsonObject
        } catch (e: Exception) {
            return@withContext ShellExecutionResult(false, 2, "", "", 0, error = "Invalid JSON args: ${e.message}")
        }
        val url = args["url"]?.jsonPrimitive?.content.orEmpty().trim()
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return@withContext ShellExecutionResult(false, 2, "", "", 0, error = "URL must start with http:// or https://")
        }
        val maxChars = (args["max_chars"]?.jsonPrimitive?.intOrNull ?: 12_000).coerceIn(500, 24_000)
        try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "AgentDroid/${BuildConfig.VERSION_NAME} (Android)")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val ms = System.currentTimeMillis() - t0
                if (!resp.isSuccessful) {
                    return@withContext ShellExecutionResult(
                        false, resp.code, "", "HTTP ${resp.code}: ${raw.take(400)}", ms,
                        error = "HTTP ${resp.code} fetching $url"
                    )
                }
                val ct = resp.header("Content-Type").orEmpty()
                val cleaned = if (ct.contains("html", ignoreCase = true) || raw.trimStart().startsWith("<")) {
                    stripHtml(raw)
                } else {
                    raw
                }
                val clipped = if (cleaned.length > maxChars) cleaned.take(maxChars) + "\n...[truncated at $maxChars chars]" else cleaned
                val (safe, trunc) = OutputGuard.truncate(clipped)
                DiagnosticLogger.info("WEB_FETCH", "Fetched $url", mapOf("code" to resp.code.toString(), "ms" to ms.toString(), "len" to safe.length.toString()))
                ShellExecutionResult(true, 0, safe, "", ms, truncated = trunc || cleaned.length > maxChars)
            }
        } catch (e: Exception) {
            val ms = System.currentTimeMillis() - t0
            DiagnosticLogger.warn("WEB_FETCH", "Failed $url: ${e.message}")
            ShellExecutionResult(false, -1, "", e.message.orEmpty(), ms, error = "web_fetch error: ${e.message}")
        }
    }

    override suspend fun selfCheckProbe(index: Int, config: LlmConfig): SelfCheckStageResult {
        return SelfCheckStageResult(
            index, descriptor.id, "Web Fetch 联网文档检索插件",
            CheckStatus.PASS, 0,
            "Ready (web_fetch tool registered with HTML sanitizer & 24KB guard)"
        )
    }

    private fun stripHtml(html: String): String {
        var s = html
            .replace(Regex("(?is)<script[^>]*>.*?</script>"), " ")
            .replace(Regex("(?is)<style[^>]*>.*?</style>"), " ")
            .replace(Regex("(?is)<(br|p|div|li|tr|h[1-6])[^>]*>"), "\n")
            .replace(Regex("(?s)<[^>]+>"), " ")
        s = s.replace("&nbsp;", " ")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
        return s.lines()
            .map { it.replace(Regex("[ \\t]+"), " ").trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
    }
}

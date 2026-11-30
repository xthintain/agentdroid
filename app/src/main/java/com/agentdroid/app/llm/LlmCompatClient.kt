package com.agentdroid.app.llm

import com.agentdroid.app.diag.DiagnosticLogger
import com.agentdroid.app.model.AgentMessage
import com.agentdroid.app.model.LlmConfig
import com.agentdroid.app.model.LlmProtocol
import com.agentdroid.app.model.LlmResponse
import com.agentdroid.app.model.Role
import com.agentdroid.app.model.TokenUsage
import com.agentdroid.app.model.ToolCall
import com.agentdroid.app.model.ToolDefinition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

interface LlmClient {
    suspend fun chat(
        messages: List<AgentMessage>,
        tools: List<ToolDefinition>,
        config: LlmConfig
    ): LlmResponse

    suspend fun chatStream(
        messages: List<AgentMessage>,
        tools: List<ToolDefinition>,
        config: LlmConfig,
        onDelta: (String) -> Unit
    ): LlmResponse = chat(messages, tools, config)
}

private class HttpStatusException(val code: Int, message: String) : IOException(message)

/**
 * Unified LLM Compatibility Layer supporting:
 * 1. OpenAI-Compatible API (/chat/completions) with SSE streaming (content + reasoning_content + tool_calls)
 * 2. Anthropic-Compatible API (/messages) with SSE streaming (text_delta + tool_use input_json_delta)
 * 3. Automatic exponential backoff retry on HTTP 429/500/502/503/504 & transient IOExceptions
 */
class LlmCompatClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build(),
    private val maxRetries: Int = 3,
    private val baseRetryDelayMs: Long = 1000L
) : LlmClient {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    override suspend fun chat(
        messages: List<AgentMessage>,
        tools: List<ToolDefinition>,
        config: LlmConfig
    ): LlmResponse = withContext(Dispatchers.IO) {
        withRetry {
            when (config.protocol) {
                LlmProtocol.OPENAI_COMPAT -> callOpenAi(messages, tools, config, stream = false, onDelta = null)
                LlmProtocol.ANTHROPIC_COMPAT -> callAnthropic(messages, tools, config, stream = false, onDelta = null)
            }
        }
    }

    override suspend fun chatStream(
        messages: List<AgentMessage>,
        tools: List<ToolDefinition>,
        config: LlmConfig,
        onDelta: (String) -> Unit
    ): LlmResponse = withContext(Dispatchers.IO) {
        withRetry {
            when (config.protocol) {
                LlmProtocol.OPENAI_COMPAT -> callOpenAi(messages, tools, config, stream = true, onDelta = onDelta)
                LlmProtocol.ANTHROPIC_COMPAT -> callAnthropic(messages, tools, config, stream = true, onDelta = onDelta)
            }
        }
    }

    private suspend fun <T> withRetry(block: () -> T): T {
        var attempt = 0
        var lastErr: Exception? = null
        while (attempt < maxRetries.coerceAtLeast(1)) {
            attempt++
            try {
                return block()
            } catch (e: HttpStatusException) {
                lastErr = e
                val retryable = e.code == 429 || e.code in 500..504
                if (!retryable || attempt >= maxRetries) throw e
                val backoff = baseRetryDelayMs * (1L shl (attempt - 1))
                DiagnosticLogger.warn("LLM_RETRY", "HTTP ${e.code}, retrying in ${backoff}ms (attempt $attempt/$maxRetries)")
                delay(backoff)
            } catch (e: IOException) {
                lastErr = e
                if (attempt >= maxRetries) throw e
                val backoff = baseRetryDelayMs * (1L shl (attempt - 1))
                DiagnosticLogger.warn("LLM_RETRY", "Network error (${e.javaClass.simpleName}), retrying in ${backoff}ms (attempt $attempt/$maxRetries)")
                delay(backoff)
            }
        }
        throw lastErr ?: IOException("LLM request failed after $maxRetries attempts")
    }

    private fun callOpenAi(
        messages: List<AgentMessage>,
        tools: List<ToolDefinition>,
        config: LlmConfig,
        stream: Boolean,
        onDelta: ((String) -> Unit)?
    ): LlmResponse {
        val payload = buildJsonObject {
            put("model", config.model)
            put("temperature", config.temperature)
            if (stream) {
                put("stream", true)
                putJsonObject("stream_options") { put("include_usage", true) }
            }
            put("messages", buildJsonArray {
                for (msg in messages) {
                    add(buildJsonObject {
                        put("role", when (msg.role) {
                            Role.SYSTEM -> "system"
                            Role.USER -> "user"
                            Role.ASSISTANT -> "assistant"
                            Role.TOOL -> "tool"
                        })
                        if (msg.role == Role.TOOL) {
                            put("tool_call_id", msg.toolCallId ?: "unknown")
                            if (!msg.toolName.isNullOrBlank()) put("name", msg.toolName)
                            put("content", msg.content)
                        } else if (msg.role == Role.ASSISTANT && msg.toolCalls.isNotEmpty()) {
                            if (msg.content.isNotBlank()) put("content", msg.content)
                            put("tool_calls", buildJsonArray {
                                for (tc in msg.toolCalls) {
                                    add(buildJsonObject {
                                        put("id", tc.id)
                                        put("type", "function")
                                        putJsonObject("function") {
                                            put("name", tc.name)
                                            put("arguments", tc.argumentsJson)
                                        }
                                    })
                                }
                            })
                        } else {
                            put("content", msg.content)
                        }
                    })
                }
            })
            if (tools.isNotEmpty()) {
                put("tool_choice", "auto")
                put("tools", buildJsonArray {
                    for (t in tools) {
                        add(buildJsonObject {
                            put("type", "function")
                            putJsonObject("function") {
                                put("name", t.name)
                                put("description", t.description)
                                put("parameters", t.parametersSchema)
                            }
                        })
                    }
                })
            }
        }

        val url = config.baseUrl.trimEnd('/') + "/chat/completions"
        val reqBuilder = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(jsonMediaType))
            .header("Content-Type", "application/json")
        if (stream) reqBuilder.header("Accept", "text/event-stream")
        if (config.apiKey.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer ${config.apiKey}")
        }

        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            ensureSuccess(resp, url)
            val ct = resp.header("Content-Type").orEmpty()
            return if (stream && ct.contains("text/event-stream", ignoreCase = true)) {
                parseOpenAiSse(resp, onDelta)
            } else {
                val body = resp.body?.string().orEmpty()
                if (stream && body.trimStart().startsWith("data:")) {
                    parseOpenAiSseFromText(body, onDelta)
                } else {
                    val parsed = parseOpenAiJson(body)
                    if (stream && parsed.content.isNotBlank()) onDelta?.invoke(parsed.content)
                    parsed
                }
            }
        }
    }

    private fun parseOpenAiJson(respBody: String): LlmResponse {
        val root = json.parseToJsonElement(respBody).jsonObject
        val choice = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject
            ?: throw IOException("Missing choices in OpenAI response: ${respBody.take(300)}")
        val messageObj = choice["message"]?.jsonObject
            ?: throw IOException("Missing message in OpenAI choice")

        val content = messageObj["content"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val finishReason = choice["finish_reason"]?.jsonPrimitive?.contentOrNull ?: "stop"
        val toolCalls = messageObj["tool_calls"]?.jsonArray?.mapNotNull { el ->
            val obj = el.jsonObject
            val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val fn = obj["function"]?.jsonObject ?: return@mapNotNull null
            val name = fn["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val args = fn["arguments"]?.jsonPrimitive?.contentOrNull ?: "{}"
            ToolCall(id = id, name = name, argumentsJson = args)
        }.orEmpty()

        val usageObj = root["usage"]?.jsonObject
        val usage = TokenUsage(
            promptTokens = usageObj?.get("prompt_tokens")?.jsonPrimitive?.intOrNull ?: 0,
            completionTokens = usageObj?.get("completion_tokens")?.jsonPrimitive?.intOrNull ?: 0,
            totalTokens = usageObj?.get("total_tokens")?.jsonPrimitive?.intOrNull ?: 0
        )
        return LlmResponse(content, toolCalls, usage, finishReason)
    }

    private class ToolCallAcc(var id: String = "", var name: String = "", val args: StringBuilder = StringBuilder())

    private fun parseOpenAiSse(resp: Response, onDelta: ((String) -> Unit)?): LlmResponse {
        val reader = resp.body?.charStream()?.buffered() ?: throw IOException("Empty SSE stream")
        val contentBuf = StringBuilder()
        val toolAccs = linkedMapOf<Int, ToolCallAcc>()
        var finishReason = "stop"
        var usage = TokenUsage()

        reader.useLines { lines ->
            for (line in lines) {
                val trimmed = line.trim()
                if (!trimmed.startsWith("data:")) continue
                val data = trimmed.removePrefix("data:").trim()
                if (data.isEmpty() || data == "[DONE]") continue
                val chunk = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: continue
                chunk["usage"]?.jsonObject?.let { u ->
                    usage = TokenUsage(
                        promptTokens = u["prompt_tokens"]?.jsonPrimitive?.intOrNull ?: usage.promptTokens,
                        completionTokens = u["completion_tokens"]?.jsonPrimitive?.intOrNull ?: usage.completionTokens,
                        totalTokens = u["total_tokens"]?.jsonPrimitive?.intOrNull ?: usage.totalTokens
                    )
                }
                val choice = chunk["choices"]?.jsonArray?.firstOrNull()?.jsonObject ?: continue
                choice["finish_reason"]?.jsonPrimitive?.contentOrNull?.let { if (it.isNotBlank()) finishReason = it }
                val delta = choice["delta"]?.jsonObject ?: continue

                val deltaContent = delta["content"]?.jsonPrimitive?.contentOrNull
                if (!deltaContent.isNullOrEmpty()) {
                    contentBuf.append(deltaContent)
                    onDelta?.invoke(contentBuf.toString())
                }
                delta["tool_calls"]?.jsonArray?.forEach { tcEl ->
                    val tcObj = tcEl.jsonObject
                    val idx = tcObj["index"]?.jsonPrimitive?.intOrNull ?: 0
                    val acc = toolAccs.getOrPut(idx) { ToolCallAcc() }
                    tcObj["id"]?.jsonPrimitive?.contentOrNull?.let { if (it.isNotBlank()) acc.id = it }
                    val fn = tcObj["function"]?.jsonObject
                    fn?.get("name")?.jsonPrimitive?.contentOrNull?.let { if (it.isNotBlank()) acc.name += it }
                    fn?.get("arguments")?.jsonPrimitive?.contentOrNull?.let { acc.args.append(it) }
                }
            }
        }

        val calls = toolAccs.values
            .filter { it.name.isNotBlank() }
            .mapIndexed { i, acc ->
                ToolCall(
                    id = acc.id.ifBlank { "call_stream_$i" },
                    name = acc.name,
                    argumentsJson = acc.args.toString().ifBlank { "{}" }
                )
            }
        return LlmResponse(contentBuf.toString(), calls, usage, finishReason)
    }

    private fun parseOpenAiSseFromText(raw: String, onDelta: ((String) -> Unit)?): LlmResponse {
        val contentBuf = StringBuilder()
        val toolAccs = linkedMapOf<Int, ToolCallAcc>()
        var finishReason = "stop"
        var usage = TokenUsage()
        for (line in raw.lineSequence()) {
            val trimmed = line.trim()
            if (!trimmed.startsWith("data:")) continue
            val data = trimmed.removePrefix("data:").trim()
            if (data.isEmpty() || data == "[DONE]") continue
            val chunk = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: continue
            chunk["usage"]?.jsonObject?.let { u ->
                usage = TokenUsage(
                    promptTokens = u["prompt_tokens"]?.jsonPrimitive?.intOrNull ?: usage.promptTokens,
                    completionTokens = u["completion_tokens"]?.jsonPrimitive?.intOrNull ?: usage.completionTokens,
                    totalTokens = u["total_tokens"]?.jsonPrimitive?.intOrNull ?: usage.totalTokens
                )
            }
            val choice = chunk["choices"]?.jsonArray?.firstOrNull()?.jsonObject ?: continue
            choice["finish_reason"]?.jsonPrimitive?.contentOrNull?.let { if (it.isNotBlank()) finishReason = it }
            val delta = choice["delta"]?.jsonObject ?: continue
            val deltaContent = delta["content"]?.jsonPrimitive?.contentOrNull
            if (!deltaContent.isNullOrEmpty()) {
                contentBuf.append(deltaContent)
                onDelta?.invoke(contentBuf.toString())
            }
            delta["tool_calls"]?.jsonArray?.forEach { tcEl ->
                val tcObj = tcEl.jsonObject
                val idx = tcObj["index"]?.jsonPrimitive?.intOrNull ?: 0
                val acc = toolAccs.getOrPut(idx) { ToolCallAcc() }
                tcObj["id"]?.jsonPrimitive?.contentOrNull?.let { if (it.isNotBlank()) acc.id = it }
                val fn = tcObj["function"]?.jsonObject
                fn?.get("name")?.jsonPrimitive?.contentOrNull?.let { if (it.isNotBlank()) acc.name += it }
                fn?.get("arguments")?.jsonPrimitive?.contentOrNull?.let { acc.args.append(it) }
            }
        }
        val calls = toolAccs.values
            .filter { it.name.isNotBlank() }
            .mapIndexed { i, acc -> ToolCall(acc.id.ifBlank { "call_stream_$i" }, acc.name, acc.args.toString().ifBlank { "{}" }) }
        return LlmResponse(contentBuf.toString(), calls, usage, finishReason)
    }

    private fun callAnthropic(
        messages: List<AgentMessage>,
        tools: List<ToolDefinition>,
        config: LlmConfig,
        stream: Boolean,
        onDelta: ((String) -> Unit)?
    ): LlmResponse {
        val systemText = messages.filter { it.role == Role.SYSTEM }.joinToString("\n\n") { it.content }
        val nonSystem = messages.filter { it.role != Role.SYSTEM }

        val payload = buildJsonObject {
            put("model", config.model)
            put("max_tokens", 4096)
            put("temperature", config.temperature)
            if (stream) put("stream", true)
            if (systemText.isNotBlank()) put("system", systemText)
            put("messages", buildJsonArray {
                var i = 0
                while (i < nonSystem.size) {
                    val msg = nonSystem[i]
                    when (msg.role) {
                        Role.USER -> {
                            add(buildJsonObject {
                                put("role", "user")
                                put("content", msg.content)
                            })
                            i++
                        }
                        Role.ASSISTANT -> {
                            add(buildJsonObject {
                                put("role", "assistant")
                                put("content", buildJsonArray {
                                    if (msg.content.isNotBlank()) {
                                        add(buildJsonObject {
                                            put("type", "text")
                                            put("text", msg.content)
                                        })
                                    }
                                    for (tc in msg.toolCalls) {
                                        val parsedInput: JsonElement = try {
                                            json.parseToJsonElement(tc.argumentsJson)
                                        } catch (_: Exception) {
                                            JsonObject(emptyMap())
                                        }
                                        add(buildJsonObject {
                                            put("type", "tool_use")
                                            put("id", tc.id)
                                            put("name", tc.name)
                                            put("input", parsedInput)
                                        })
                                    }
                                })
                            })
                            i++
                        }
                        Role.TOOL -> {
                            val toolBlocks = mutableListOf<AgentMessage>()
                            while (i < nonSystem.size && nonSystem[i].role == Role.TOOL) {
                                toolBlocks.add(nonSystem[i])
                                i++
                            }
                            add(buildJsonObject {
                                put("role", "user")
                                put("content", buildJsonArray {
                                    for (tb in toolBlocks) {
                                        add(buildJsonObject {
                                            put("type", "tool_result")
                                            put("tool_use_id", tb.toolCallId ?: "unknown")
                                            put("content", tb.content)
                                        })
                                    }
                                })
                            })
                        }
                        Role.SYSTEM -> i++
                    }
                }
            })
            if (tools.isNotEmpty()) {
                put("tools", buildJsonArray {
                    for (t in tools) {
                        add(buildJsonObject {
                            put("name", t.name)
                            put("description", t.description)
                            put("input_schema", t.parametersSchema)
                        })
                    }
                })
            }
        }

        val url = config.baseUrl.trimEnd('/') + "/messages"
        val reqBuilder = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(jsonMediaType))
            .header("Content-Type", "application/json")
            .header("anthropic-version", "2023-06-01")
        if (stream) reqBuilder.header("Accept", "text/event-stream")
        if (config.apiKey.isNotBlank()) {
            reqBuilder.header("x-api-key", config.apiKey)
        }

        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            ensureSuccess(resp, url)
            val ct = resp.header("Content-Type").orEmpty()
            return if (stream && ct.contains("text/event-stream", ignoreCase = true)) {
                parseAnthropicSse(resp, onDelta)
            } else {
                val body = resp.body?.string().orEmpty()
                val parsed = parseAnthropicJson(body)
                if (stream && parsed.content.isNotBlank()) onDelta?.invoke(parsed.content)
                parsed
            }
        }
    }

    private fun parseAnthropicJson(respBody: String): LlmResponse {
        val root = json.parseToJsonElement(respBody).jsonObject
        val contentBlocks = root["content"]?.jsonArray ?: JsonArray(emptyList())
        val textParts = mutableListOf<String>()
        val toolCalls = mutableListOf<ToolCall>()
        for (el in contentBlocks) {
            val block = el.jsonObject
            when (block["type"]?.jsonPrimitive?.contentOrNull) {
                "text" -> block["text"]?.jsonPrimitive?.contentOrNull?.let { textParts.add(it) }
                "tool_use" -> {
                    val id = block["id"]?.jsonPrimitive?.contentOrNull ?: continue
                    val name = block["name"]?.jsonPrimitive?.contentOrNull ?: continue
                    val inputStr = block["input"]?.toString() ?: "{}"
                    toolCalls.add(ToolCall(id = id, name = name, argumentsJson = inputStr))
                }
            }
        }
        val usageObj = root["usage"]?.jsonObject
        val inTok = usageObj?.get("input_tokens")?.jsonPrimitive?.intOrNull ?: 0
        val outTok = usageObj?.get("output_tokens")?.jsonPrimitive?.intOrNull ?: 0
        return LlmResponse(
            content = textParts.joinToString("\n"),
            toolCalls = toolCalls,
            usage = TokenUsage(inTok, outTok, inTok + outTok),
            finishReason = root["stop_reason"]?.jsonPrimitive?.contentOrNull ?: "end_turn"
        )
    }

    private fun parseAnthropicSse(resp: Response, onDelta: ((String) -> Unit)?): LlmResponse {
        val reader = resp.body?.charStream()?.buffered() ?: throw IOException("Empty Anthropic SSE stream")
        val contentBuf = StringBuilder()
        val toolAccs = linkedMapOf<Int, ToolCallAcc>()
        var inTok = 0
        var outTok = 0
        var stopReason = "end_turn"

        reader.useLines { lines ->
            for (line in lines) {
                val trimmed = line.trim()
                if (!trimmed.startsWith("data:")) continue
                val data = trimmed.removePrefix("data:").trim()
                if (data.isEmpty()) continue
                val obj = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: continue
                when (obj["type"]?.jsonPrimitive?.contentOrNull) {
                    "message_start" -> {
                        val u = obj["message"]?.jsonObject?.get("usage")?.jsonObject
                        inTok = u?.get("input_tokens")?.jsonPrimitive?.intOrNull ?: inTok
                    }
                    "content_block_start" -> {
                        val idx = obj["index"]?.jsonPrimitive?.intOrNull ?: 0
                        val cb = obj["content_block"]?.jsonObject
                        if (cb?.get("type")?.jsonPrimitive?.contentOrNull == "tool_use") {
                            toolAccs[idx] = ToolCallAcc(
                                id = cb["id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                                name = cb["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                            )
                        }
                    }
                    "content_block_delta" -> {
                        val idx = obj["index"]?.jsonPrimitive?.intOrNull ?: 0
                        val delta = obj["delta"]?.jsonObject ?: continue
                        when (delta["type"]?.jsonPrimitive?.contentOrNull) {
                            "text_delta" -> {
                                val t = delta["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                                if (t.isNotEmpty()) {
                                    contentBuf.append(t)
                                    onDelta?.invoke(contentBuf.toString())
                                }
                            }
                            "input_json_delta" -> {
                                val pj = delta["partial_json"]?.jsonPrimitive?.contentOrNull.orEmpty()
                                toolAccs[idx]?.args?.append(pj)
                            }
                        }
                    }
                    "message_delta" -> {
                        obj["delta"]?.jsonObject?.get("stop_reason")?.jsonPrimitive?.contentOrNull?.let { stopReason = it }
                        obj["usage"]?.jsonObject?.get("output_tokens")?.jsonPrimitive?.intOrNull?.let { outTok = it }
                    }
                }
            }
        }
        val calls = toolAccs.values
            .filter { it.name.isNotBlank() }
            .mapIndexed { i, acc -> ToolCall(acc.id.ifBlank { "toolu_$i" }, acc.name, acc.args.toString().ifBlank { "{}" }) }
        return LlmResponse(contentBuf.toString(), calls, TokenUsage(inTok, outTok, inTok + outTok), stopReason)
    }

    private fun ensureSuccess(resp: Response, url: String) {
        if (!resp.isSuccessful) {
            val body = resp.body?.string().orEmpty()
            throw HttpStatusException(resp.code, "HTTP ${resp.code} from $url: ${body.take(400)}")
        }
    }
}

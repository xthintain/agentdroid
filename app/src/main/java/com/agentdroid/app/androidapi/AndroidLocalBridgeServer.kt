package com.agentdroid.app.androidapi

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Zero-dependency loopback-only (127.0.0.1) HTTP bridge exposing Android SDK (Path 1),
 * Accessibility UI Automation (Path 2), and Shizuku Privileged Shell (Path 3) to
 * embedded Termux Shell scripts and dynamic plugins via $AGENTDROID_BRIDGE_URL + $AGENTDROID_BRIDGE_TOKEN.
 */
class AndroidLocalBridgeServer(
    private val deviceBridge: AndroidDeviceBridge?,
    private val shizukuManager: ShizukuBridgeManager?
) {
    private val json = Json { ignoreUnknownKeys = true }
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private val workerPool: ExecutorService = Executors.newCachedThreadPool { r ->
        Thread(r, "agentdroid-bridge-http").apply { isDaemon = true }
    }

    val token: String = generateToken()

    @Volatile
    var port: Int = 0
        private set

    val baseUrl: String
        get() = if (port > 0) "http://127.0.0.1:$port" else ""

    @Synchronized
    fun start(): Int {
        if (serverSocket != null && port > 0) return port
        val ss = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        serverSocket = ss
        port = ss.localPort
        acceptThread = Thread({
            while (!ss.isClosed) {
                val client = runCatching { ss.accept() }.getOrNull() ?: break
                workerPool.execute { handleClient(client) }
            }
        }, "agentdroid-bridge-accept").apply {
            isDaemon = true
            start()
        }
        return port
    }

    @Synchronized
    fun stop() {
        runCatching { serverSocket?.close() }
        serverSocket = null
        port = 0
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 10_000
            val input = BufferedInputStream(s.getInputStream())
            val req = readHttpRequest(input) ?: return
            val authToken = req.headers["x-agentdroid-token"]
                ?: req.headers["authorization"]?.removePrefix("Bearer ")?.trim()
                ?: ""

            if (req.path != "/health" && authToken != token) {
                writeJson(s.getOutputStream(), 401, buildJsonObject {
                    put("ok", false)
                    put("error", "Unauthorized: missing or invalid X-AgentDroid-Token")
                })
                return
            }

            val (status, payload) = route(req)
            writeJson(s.getOutputStream(), status, payload)
        }
    }

    private fun route(req: HttpReq): Pair<Int, JsonObject> {
        return when {
            req.method == "GET" && req.path == "/health" -> 200 to buildJsonObject {
                put("ok", true)
                put("port", port)
                put("accessibility", AgentAccessibilityService.isRunning())
                put("shizuku", shizukuManager?.statusJson() ?: buildJsonObject { put("binderAlive", false) })
            }
            req.method == "GET" && req.path == "/device/info" -> {
                val info = deviceBridge?.getDeviceInfo()
                    ?: return 503 to errJson("AndroidDeviceBridge unavailable")
                200 to info
            }
            req.method == "GET" && req.path == "/device/apps" -> {
                val q = req.query["q"].orEmpty()
                val limit = req.query["limit"]?.toIntOrNull() ?: 50
                val apps = deviceBridge?.listLaunchableApps(q, limit)
                    ?: return 503 to errJson("AndroidDeviceBridge unavailable")
                200 to buildJsonObject {
                    put("ok", true)
                    put("count", apps.size)
                    put("apps", apps)
                }
            }
            req.method == "GET" && req.path == "/clipboard" -> {
                val text = deviceBridge?.readClipboard() ?: ""
                200 to buildJsonObject { put("ok", true); put("text", text) }
            }
            req.method == "POST" && req.path == "/clipboard" -> {
                val body = parseBody(req.body)
                val text = body["text"]?.jsonPrimitive?.content.orEmpty()
                val ok = deviceBridge?.writeClipboard(text) ?: false
                200 to buildJsonObject { put("ok", ok) }
            }
            req.method == "POST" && req.path == "/notify" -> {
                val body = parseBody(req.body)
                val title = body["title"]?.jsonPrimitive?.content.orEmpty()
                val msg = body["body"]?.jsonPrimitive?.content.orEmpty()
                val (ok, detail) = deviceBridge?.postNotification(title, msg)
                    ?: (false to "AndroidDeviceBridge unavailable")
                200 to buildJsonObject { put("ok", ok); put("message", detail) }
            }
            req.method == "POST" && req.path == "/intent" -> {
                val body = parseBody(req.body)
                val action = body["action"]?.jsonPrimitive?.content.orEmpty()
                val target = body["target"]?.jsonPrimitive?.content.orEmpty()
                val text = body["text"]?.jsonPrimitive?.content.orEmpty()
                val (ok, detail) = deviceBridge?.executeIntent(action, target, text)
                    ?: (false to "AndroidDeviceBridge unavailable")
                200 to buildJsonObject { put("ok", ok); put("message", detail) }
            }
            req.method == "POST" && req.path == "/tts" -> {
                val body = parseBody(req.body)
                val text = body["text"]?.jsonPrimitive?.content.orEmpty()
                val stop = body["stop"]?.jsonPrimitive?.content?.toBooleanStrictOrNull() ?: false
                val (ok, detail) = deviceBridge?.speakTts(text, stop)
                    ?: (false to "AndroidDeviceBridge unavailable")
                200 to buildJsonObject { put("ok", ok); put("message", detail) }
            }
            req.method == "GET" && req.path == "/ui/tree" -> {
                val svc = AgentAccessibilityService.current()
                    ?: return 503 to errJson("AccessibilityService is not enabled")
                val maxNodes = req.query["max"]?.toIntOrNull() ?: 120
                200 to svc.dumpUiTree(maxNodes = maxNodes)
            }
            req.method == "POST" && req.path == "/ui/action" -> {
                val svc = AgentAccessibilityService.current()
                    ?: return 503 to errJson("AccessibilityService is not enabled")
                val body = parseBody(req.body)
                val (ok, detail) = svc.performUiAction(
                    action = body["action"]?.jsonPrimitive?.content.orEmpty(),
                    target = body["target"]?.jsonPrimitive?.content.orEmpty(),
                    text = body["text"]?.jsonPrimitive?.content.orEmpty(),
                    x = body["x"]?.jsonPrimitive?.floatOrNull ?: -1f,
                    y = body["y"]?.jsonPrimitive?.floatOrNull ?: -1f,
                    x2 = body["x2"]?.jsonPrimitive?.floatOrNull ?: -1f,
                    y2 = body["y2"]?.jsonPrimitive?.floatOrNull ?: -1f,
                    durationMs = body["durationMs"]?.jsonPrimitive?.longOrNull ?: 220L
                )
                200 to buildJsonObject { put("ok", ok); put("message", detail) }
            }
            req.method == "GET" && req.path == "/shizuku/status" -> {
                200 to (shizukuManager?.statusJson() ?: errJson("Shizuku unavailable"))
            }
            req.method == "POST" && req.path == "/shizuku/exec" -> {
                val mgr = shizukuManager ?: return 503 to errJson("Shizuku unavailable")
                val body = parseBody(req.body)
                val cmd = body["command"]?.jsonPrimitive?.content.orEmpty()
                val timeout = body["timeout_sec"]?.jsonPrimitive?.intOrNull ?: 30
                val res = runBlocking { mgr.executePrivilegedCommand(cmd, timeout) }
                200 to buildJsonObject {
                    put("ok", res.ok)
                    put("exitCode", res.exitCode)
                    put("stdout", res.stdout)
                    put("stderr", res.stderr)
                    put("durationMs", res.durationMs)
                    res.error?.let { put("error", it) }
                }
            }
            else -> 404 to errJson("Not found: ${req.method} ${req.path}")
        }
    }

    private fun parseBody(raw: String): JsonObject {
        if (raw.isBlank()) return buildJsonObject {}
        return runCatching { json.parseToJsonElement(raw).jsonObject }.getOrDefault(buildJsonObject {})
    }

    private fun errJson(msg: String): JsonObject = buildJsonObject {
        put("ok", false)
        put("error", msg)
    }

    private data class HttpReq(
        val method: String,
        val path: String,
        val query: Map<String, String>,
        val headers: Map<String, String>,
        val body: String
    )

    private fun readHttpRequest(input: BufferedInputStream): HttpReq? {
        val headerBytes = ByteArray(16_384)
        var len = 0
        var headerEnd = -1
        while (len < headerBytes.size) {
            val b = input.read()
            if (b == -1) break
            headerBytes[len++] = b.toByte()
            if (len >= 4 &&
                headerBytes[len - 4] == '\r'.code.toByte() &&
                headerBytes[len - 3] == '\n'.code.toByte() &&
                headerBytes[len - 2] == '\r'.code.toByte() &&
                headerBytes[len - 1] == '\n'.code.toByte()
            ) {
                headerEnd = len
                break
            }
        }
        if (headerEnd <= 0) return null
        val headerText = String(headerBytes, 0, headerEnd - 4, StandardCharsets.UTF_8)
        val lines = headerText.split("\r\n")
        if (lines.isEmpty()) return null
        val parts = lines[0].split(" ")
        if (parts.size < 2) return null
        val method = parts[0].uppercase()
        val fullTarget = parts[1]
        val path = fullTarget.substringBefore('?')
        val queryStr = fullTarget.substringAfter('?', "")
        val query = mutableMapOf<String, String>()
        if (queryStr.isNotEmpty()) {
            queryStr.split('&').forEach { pair ->
                val k = pair.substringBefore('=')
                val v = pair.substringAfter('=', "")
                if (k.isNotEmpty()) {
                    query[URLDecoder.decode(k, "UTF-8")] = URLDecoder.decode(v, "UTF-8")
                }
            }
        }
        val headers = mutableMapOf<String, String>()
        for (i in 1 until lines.size) {
            val idx = lines[i].indexOf(':')
            if (idx > 0) {
                headers[lines[i].substring(0, idx).trim().lowercase()] = lines[i].substring(idx + 1).trim()
            }
        }
        val contentLen = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 262_144) ?: 0
        val body = if (contentLen > 0) {
            val buf = ByteArray(contentLen)
            var read = 0
            while (read < contentLen) {
                val n = input.read(buf, read, contentLen - read)
                if (n <= 0) break
                read += n
            }
            String(buf, 0, read, StandardCharsets.UTF_8)
        } else ""
        return HttpReq(method, path, query, headers, body)
    }

    private fun writeJson(out: OutputStream, status: Int, payload: JsonObject) {
        val statusText = when (status) {
            200 -> "OK"
            401 -> "Unauthorized"
            404 -> "Not Found"
            503 -> "Service Unavailable"
            else -> "Error"
        }
        val bytes = payload.toString().toByteArray(StandardCharsets.UTF_8)
        val header = "HTTP/1.1 $status $statusText\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        out.write(header.toByteArray(StandardCharsets.UTF_8))
        out.write(bytes)
        out.flush()
    }

    private fun generateToken(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }
}

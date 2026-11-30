package com.agentdroid.app.diag

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Serializable
data class DiagEvent(
    val tsMs: Long,
    val level: String,
    val tag: String,
    val message: String,
    val meta: Map<String, String> = emptyMap()
)

/**
 * Structured, secret-redacting Diagnostic Logging System for AgentDroid.
 * - Writes JSONL to filesDir/diagnostics/agentdroid_diag.jsonl (auto-rotates > 1MB)
 * - Keeps in-memory ring buffer (latest 300 events) for instant UI viewing & one-tap copy/share
 */
object DiagnosticLogger {
    private const val MAX_MEMORY_EVENTS = 300
    private const val MAX_FILE_BYTES = 1024 * 1024L

    private val json = Json { encodeDefaults = true }
    private val lock = Any()
    private val diskWriter = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "agent-diag-io").apply { isDaemon = true }
    }
    private val ring = ArrayDeque<DiagEvent>(MAX_MEMORY_EVENTS)
    private val _events = MutableStateFlow<List<DiagEvent>>(emptyList())
    val events: StateFlow<List<DiagEvent>> = _events.asStateFlow()

    @Volatile
    private var logFile: File? = null

    @Volatile
    private var deviceHeader: Map<String, String> = emptyMap()

    private val secretRegex = Regex(
        """(sk-[A-Za-z0-9_\-]{8,}|Bearer\s+[A-Za-z0-9._\-]{8,}|x-api-key[:=]\s*[A-Za-z0-9._\-]{8,})""",
        RegexOption.IGNORE_CASE
    )

    fun init(baseDir: File, envInfo: Map<String, String>) {
        synchronized(lock) {
            deviceHeader = envInfo.mapValues { redact(it.value) }
            val dir = File(baseDir, "diagnostics")
            dir.mkdirs()
            logFile = File(dir, "agentdroid_diag.jsonl")
            loadTailFromDisk()
        }
        info("SYS", "DiagnosticLogger initialized", envInfo)
    }

    fun redact(input: String): String {
        return secretRegex.replace(input) { "[REDACTED]" }
    }

    fun info(tag: String, message: String, meta: Map<String, String> = emptyMap()) =
        log("INFO", tag, message, meta)

    fun warn(tag: String, message: String, meta: Map<String, String> = emptyMap()) =
        log("WARN", tag, message, meta)

    fun error(tag: String, message: String, meta: Map<String, String> = emptyMap()) =
        log("ERROR", tag, message, meta)

    fun log(level: String, tag: String, message: String, meta: Map<String, String> = emptyMap()) {
        val ev = DiagEvent(
            tsMs = System.currentTimeMillis(),
            level = level,
            tag = tag,
            message = redact(message).take(1200),
            meta = meta.mapValues { redact(it.value).take(400) }
        )
        synchronized(lock) {
            if (ring.size >= MAX_MEMORY_EVENTS) {
                ring.removeFirst()
            }
            ring.addLast(ev)
            _events.value = ring.toList()
            diskWriter.execute { appendToDisk(ev) }
        }
    }

    fun clear() {
        synchronized(lock) {
            ring.clear()
            _events.value = emptyList()
            runCatching { logFile?.writeText("") }
        }
    }

    fun exportDiagnosticBundle(maxEvents: Int = 80): String {
        runCatching { diskWriter.submit {}.get(500, java.util.concurrent.TimeUnit.MILLISECONDS) }
        val snap: List<DiagEvent>
        val hdr: Map<String, String>
        synchronized(lock) {
            snap = ring.takeLast(maxEvents)
            hdr = deviceHeader.toMap()
        }
        val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
        return buildString {
            append("=== AgentDroid Diagnostic Bundle ===\n")
            if (hdr.isNotEmpty()) {
                for ((k, v) in hdr) {
                    append(k).append(": ").append(v).append('\n')
                }
            }
            append("exported_events: ").append(snap.size).append('\n')
            append("--- LOGS (newest last) ---\n")
            for (ev in snap) {
                append(fmt.format(Date(ev.tsMs)))
                    .append(" [").append(ev.level).append("][").append(ev.tag).append("] ")
                    .append(ev.message)
                if (ev.meta.isNotEmpty()) {
                    append(" | ")
                    append(ev.meta.entries.joinToString(", ") { "${it.key}=${it.value}" })
                }
                append('\n')
            }
        }.trim()
    }

    private fun appendToDisk(ev: DiagEvent) {
        val f = logFile ?: return
        runCatching {
            if (f.exists() && f.length() > MAX_FILE_BYTES) {
                val backup = File(f.parentFile, "agentdroid_diag.prev.jsonl")
                f.copyTo(backup, overwrite = true)
                f.writeText("")
            }
            f.appendText(json.encodeToString(ev) + "\n")
        }
    }

    private fun loadTailFromDisk() {
        val f = logFile ?: return
        if (!f.exists()) return
        runCatching {
            val lines = f.readLines().takeLast(MAX_MEMORY_EVENTS)
            ring.clear()
            for (line in lines) {
                if (line.isBlank()) continue
                runCatching { json.decodeFromString<DiagEvent>(line) }.getOrNull()?.let { ring.addLast(it) }
            }
            _events.value = ring.toList()
        }
    }
}

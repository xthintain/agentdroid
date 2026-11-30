package com.agentdroid.app.session

import com.agentdroid.app.model.AgentMessage
import com.agentdroid.app.ssh.SshConfig
import java.io.File
import java.util.UUID

enum class SessionIsolationMode(val label: String) {
    SHARED_WORKSPACE("共享工作区"),
    ISOLATED_SANDBOX("独立沙盒目录")
}

enum class TargetMode(val label: String) {
    LOCAL("LOCAL"),
    SSH("SSH")
}

data class SessionMeta(
    val id: String = UUID.randomUUID().toString().take(12),
    val title: String = "新会话",
    val targetMode: TargetMode = TargetMode.LOCAL,
    val sshHostTag: String = "",
    val sshConfig: SshConfig = SshConfig(),
    val isolationMode: SessionIsolationMode = SessionIsolationMode.ISOLATED_SANDBOX,
    val localCwd: String = "",
    val model: String = "",
    val compactionCount: Int = 0,
    val messageCount: Int = 0,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

/**
 * Offloads large message payloads (> 4KB) into dedicated read-only files under `blobs/<sessionId>/`
 * so SQLite rows stay tiny and never hit Android's 2MB CursorWindow limit during fast pagination.
 */
class MessageBlobStorage(private val blobsRoot: File) {
    companion object {
        const val BLOB_THRESHOLD_CHARS = 4096
        const val PREVIEW_CHARS = 240
    }

    init {
        blobsRoot.mkdirs()
    }

    fun offloadIfLarge(sessionId: String, messageId: String, content: String): Pair<String, String?> {
        if (content.length <= BLOB_THRESHOLD_CHARS) {
            return content to null
        }
        val sessionDir = File(blobsRoot, sanitize(sessionId)).apply { mkdirs() }
        val fileName = "${sanitize(messageId)}.txt"
        val blobFile = File(sessionDir, fileName)
        blobFile.writeText(content, Charsets.UTF_8)
        val relPath = "${sanitize(sessionId)}/$fileName"
        val preview = content.take(PREVIEW_CHARS) + "\n… [offloaded ${content.length} chars]"
        return preview to relPath
    }

    fun readBlob(relPath: String?): String? {
        if (relPath.isNullOrBlank()) return null
        val file = File(blobsRoot, relPath)
        if (!file.exists() || !file.isFile) return null
        return runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
    }

    fun deleteSessionBlobs(sessionId: String) {
        val sessionDir = File(blobsRoot, sanitize(sessionId))
        if (sessionDir.exists()) {
            sessionDir.deleteRecursively()
        }
    }

    private fun sanitize(raw: String): String =
        raw.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(64).ifBlank { "default" }
}

interface SessionStore {
    fun listSessions(query: String = ""): List<SessionMeta>
    fun getSession(sessionId: String): SessionMeta?
    fun upsertSession(meta: SessionMeta)
    fun deleteSession(sessionId: String)
    fun appendMessage(sessionId: String, message: AgentMessage)
    fun replaceMessages(sessionId: String, messages: List<AgentMessage>)
    fun loadRecentMessages(sessionId: String, limit: Int = 80): List<AgentMessage>
    fun countMessages(sessionId: String): Int = loadRecentMessages(sessionId, Int.MAX_VALUE).size
    fun appendTerminalRecord(sessionId: String, record: TerminalRecord) {}
    fun loadTerminalRecords(sessionId: String, limit: Int = 100): List<TerminalRecord> = emptyList()
    fun clearTerminalRecords(sessionId: String) {}
}

data class TerminalRecord(
    val command: String,
    val output: String,
    val exitCode: Int,
    val durationMs: Long,
    val timestampMs: Long = System.currentTimeMillis()
)

/**
 * Pure-JVM in-memory + real MessageBlobStorage implementation for unit testing and fallback.
 */
class InMemorySessionStore(blobsRoot: File? = null) : SessionStore {
    private val sessions = LinkedHashMap<String, SessionMeta>()
    private val messagesBySession = LinkedHashMap<String, MutableList<Pair<AgentMessage, String?>>>()
    private val terminalBySession = LinkedHashMap<String, MutableList<TerminalRecord>>()
    private val blobStorage = blobsRoot?.let { MessageBlobStorage(it) }

    @Synchronized
    override fun listSessions(query: String): List<SessionMeta> {
        val q = query.trim().lowercase()
        return sessions.values
            .filter { q.isEmpty() || it.title.lowercase().contains(q) || it.model.lowercase().contains(q) }
            .sortedByDescending { it.updatedAtMs }
    }

    @Synchronized
    override fun getSession(sessionId: String): SessionMeta? = sessions[sessionId]

    @Synchronized
    override fun upsertSession(meta: SessionMeta) {
        sessions[meta.id] = meta
    }

    @Synchronized
    override fun deleteSession(sessionId: String) {
        sessions.remove(sessionId)
        messagesBySession.remove(sessionId)
        terminalBySession.remove(sessionId)
        blobStorage?.deleteSessionBlobs(sessionId)
    }

    @Synchronized
    override fun appendMessage(sessionId: String, message: AgentMessage) {
        val list = messagesBySession.getOrPut(sessionId) { mutableListOf() }
        val (preview, blobRef) = blobStorage?.offloadIfLarge(sessionId, message.id, message.content)
            ?: (message.content to null)
        list.add(message.copy(content = preview) to blobRef)
        sessions[sessionId]?.let { cur ->
            sessions[sessionId] = cur.copy(
                messageCount = list.size,
                updatedAtMs = System.currentTimeMillis()
            )
        }
    }

    @Synchronized
    override fun replaceMessages(sessionId: String, messages: List<AgentMessage>) {
        blobStorage?.deleteSessionBlobs(sessionId)
        val list = mutableListOf<Pair<AgentMessage, String?>>()
        for (m in messages) {
            val (preview, blobRef) = blobStorage?.offloadIfLarge(sessionId, m.id, m.content)
                ?: (m.content to null)
            list.add(m.copy(content = preview) to blobRef)
        }
        messagesBySession[sessionId] = list
        sessions[sessionId]?.let { cur ->
            sessions[sessionId] = cur.copy(
                messageCount = list.size,
                updatedAtMs = System.currentTimeMillis()
            )
        }
    }

    @Synchronized
    override fun loadRecentMessages(sessionId: String, limit: Int): List<AgentMessage> {
        val list = messagesBySession[sessionId].orEmpty()
        return list.takeLast(limit).map { (msg, blobRef) ->
            val hydrated = blobRef?.let { blobStorage?.readBlob(it) } ?: msg.content
            msg.copy(content = hydrated)
        }
    }

    @Synchronized
    override fun countMessages(sessionId: String): Int = messagesBySession[sessionId]?.size ?: 0

    @Synchronized
    override fun appendTerminalRecord(sessionId: String, record: TerminalRecord) {
        terminalBySession.getOrPut(sessionId) { mutableListOf() }.add(record)
    }

    @Synchronized
    override fun loadTerminalRecords(sessionId: String, limit: Int): List<TerminalRecord> =
        terminalBySession[sessionId].orEmpty().takeLast(limit)

    @Synchronized
    override fun clearTerminalRecords(sessionId: String) {
        terminalBySession.remove(sessionId)
    }
}

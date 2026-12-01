package com.agentdroid.app.session

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.agentdroid.app.config.CredentialCipher
import com.agentdroid.app.model.AgentMessage
import com.agentdroid.app.ssh.SshConfig
import com.agentdroid.app.model.Role
import com.agentdroid.app.model.ToolCall
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * High-performance Android SQLite WAL SessionStore:
 * - WAL mode + PRAGMA synchronous = NORMAL for low-latency concurrent reads/writes
 * - Composite index (session_id, seq DESC) for O(log N) paged history reads
 * - >4KB payloads offloaded to MessageBlobStorage to avoid Android's 2MB CursorWindow limit
 * - 3-session in-memory LRU cache for 0ms hot session switching
 */
class SqliteSessionStore(
    context: Context,
    blobsRoot: File = File(context.filesDir, "session_blobs")
) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION), SessionStore {

    companion object {
        private const val DB_NAME = "agentdroid_sessions.db"
        private const val DB_VERSION = 4
        private const val HOT_CACHE_CAPACITY = 3
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val blobStorage = MessageBlobStorage(blobsRoot)

    private val hotCache = object : LinkedHashMap<String, MutableList<AgentMessage>>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MutableList<AgentMessage>>?): Boolean {
            return size > HOT_CACHE_CAPACITY
        }
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
        db.execSQL("PRAGMA synchronous = NORMAL;")
        db.execSQL("PRAGMA foreign_keys = ON;")
        db.execSQL("PRAGMA temp_store = MEMORY;")
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS sessions (
                id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                target_mode TEXT NOT NULL,
                ssh_host_tag TEXT NOT NULL,
                isolation_mode TEXT NOT NULL,
                local_cwd TEXT NOT NULL,
                model TEXT NOT NULL,
                compaction_count INTEGER NOT NULL,
                message_count INTEGER NOT NULL,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                ssh_config_enc TEXT
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_sessions_updated ON sessions(updated_at DESC)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS messages (
                seq INTEGER PRIMARY KEY AUTOINCREMENT,
                id TEXT NOT NULL,
                session_id TEXT NOT NULL,
                role TEXT NOT NULL,
                content_preview TEXT NOT NULL,
                blob_ref TEXT,
                tool_calls_json TEXT NOT NULL,
                tool_call_id TEXT,
                tool_name TEXT,
                tool_description TEXT,
                timestamp_ms INTEGER NOT NULL,
                is_compacted_summary INTEGER NOT NULL,
                meta_exit_code INTEGER,
                meta_duration_ms INTEGER,
                FOREIGN KEY(session_id) REFERENCES sessions(id) ON DELETE CASCADE
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_messages_session_seq ON messages(session_id, seq DESC)")
    
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS terminal_entries (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                session_id TEXT NOT NULL,
                command TEXT NOT NULL,
                output TEXT NOT NULL,
                exit_code INTEGER NOT NULL,
                duration_ms INTEGER NOT NULL,
                timestamp_ms INTEGER NOT NULL,
                FOREIGN KEY(session_id) REFERENCES sessions(id) ON DELETE CASCADE
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_terminal_session_id ON terminal_entries(session_id, id DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS terminal_entries (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                session_id TEXT NOT NULL,
                command TEXT NOT NULL,
                output TEXT NOT NULL,
                exit_code INTEGER NOT NULL,
                duration_ms INTEGER NOT NULL,
                timestamp_ms INTEGER NOT NULL,
                FOREIGN KEY(session_id) REFERENCES sessions(id) ON DELETE CASCADE
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_terminal_session_id ON terminal_entries(session_id, id DESC)")
        }
        if (oldVersion < 3) {
            runCatching { db.execSQL("ALTER TABLE messages ADD COLUMN tool_description TEXT") }
        }
        if (oldVersion < 4) {
            runCatching { db.execSQL("ALTER TABLE sessions ADD COLUMN ssh_config_enc TEXT") }
        }
    }

    @Synchronized
    override fun listSessions(query: String): List<SessionMeta> {
        val db = readableDatabase
        val q = query.trim()
        val cursor = if (q.isEmpty()) {
            db.rawQuery(
                "SELECT id, title, target_mode, ssh_host_tag, isolation_mode, local_cwd, model, compaction_count, message_count, created_at, updated_at, ssh_config_enc FROM sessions ORDER BY updated_at DESC",
                null
            )
        } else {
            val like = "%$q%"
            db.rawQuery(
                "SELECT id, title, target_mode, ssh_host_tag, isolation_mode, local_cwd, model, compaction_count, message_count, created_at, updated_at, ssh_config_enc FROM sessions WHERE title LIKE ? OR model LIKE ? OR ssh_host_tag LIKE ? ORDER BY updated_at DESC",
                arrayOf(like, like, like)
            )
        }
        val out = mutableListOf<SessionMeta>()
        cursor.use { c ->
            while (c.moveToNext()) {
                out.add(readMetaRow(c))
            }
        }
        return out
    }

    @Synchronized
    override fun getSession(sessionId: String): SessionMeta? {
        val db = readableDatabase
        val cursor = db.rawQuery(
            "SELECT id, title, target_mode, ssh_host_tag, isolation_mode, local_cwd, model, compaction_count, message_count, created_at, updated_at, ssh_config_enc FROM sessions WHERE id = ? LIMIT 1",
            arrayOf(sessionId)
        )
        return cursor.use { c -> if (c.moveToFirst()) readMetaRow(c) else null }
    }

    @Synchronized
    override fun upsertSession(meta: SessionMeta) {
        val db = writableDatabase
        val cv = ContentValues().apply {
            put("id", meta.id)
            put("title", meta.title)
            put("target_mode", meta.targetMode.name)
            put("ssh_host_tag", meta.sshHostTag)
            put("isolation_mode", meta.isolationMode.name)
            put("local_cwd", meta.localCwd)
            put("model", meta.model)
            put("compaction_count", meta.compactionCount)
            put("message_count", meta.messageCount)
            put("created_at", meta.createdAtMs)
            put("updated_at", meta.updatedAtMs)
            val encSsh = if (meta.sshConfig.host.isNotBlank() || meta.sshConfig.username.isNotBlank()) {
                CredentialCipher.encrypt(json.encodeToString(meta.sshConfig))
            } else {
                ""
            }
            put("ssh_config_enc", encSsh)
        }
        // NEVER use CONFLICT_REPLACE here: with PRAGMA foreign_keys = ON and ON DELETE CASCADE
        // on messages/terminal_entries, INSERT OR REPLACE deletes the parent row first and
        // silently wipes all persisted messages and terminal history for that session!
        db.beginTransactionNonExclusive()
        try {
            val updated = db.update("sessions", cv, "id = ?", arrayOf(meta.id))
            if (updated == 0) {
                db.insertOrThrow("sessions", null, cv)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    override fun deleteSession(sessionId: String) {
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            db.delete("messages", "session_id = ?", arrayOf(sessionId))
            db.delete("sessions", "id = ?", arrayOf(sessionId))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        hotCache.remove(sessionId)
        blobStorage.deleteSessionBlobs(sessionId)
    }

    @Synchronized
    override fun appendMessage(sessionId: String, message: AgentMessage) {
        val db = writableDatabase
        val (preview, blobRef) = blobStorage.offloadIfLarge(sessionId, message.id, message.content)
        val now = System.currentTimeMillis()
        db.beginTransactionNonExclusive()
        try {
            db.insert("messages", null, toMessageValues(sessionId, message, preview, blobRef))
            db.execSQL(
                "UPDATE sessions SET message_count = message_count + 1, updated_at = ? WHERE id = ?",
                arrayOf(now, sessionId)
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        hotCache[sessionId]?.add(message)
    }

    @Synchronized
    override fun replaceMessages(sessionId: String, messages: List<AgentMessage>) {
        val db = writableDatabase
        blobStorage.deleteSessionBlobs(sessionId)
        val now = System.currentTimeMillis()
        db.beginTransactionNonExclusive()
        try {
            db.delete("messages", "session_id = ?", arrayOf(sessionId))
            for (msg in messages) {
                val (preview, blobRef) = blobStorage.offloadIfLarge(sessionId, msg.id, msg.content)
                db.insert("messages", null, toMessageValues(sessionId, msg, preview, blobRef))
            }
            db.execSQL(
                "UPDATE sessions SET message_count = ?, updated_at = ? WHERE id = ?",
                arrayOf(messages.size, now, sessionId)
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        hotCache[sessionId] = messages.toMutableList()
    }

    @Synchronized
    override fun loadRecentMessages(sessionId: String, limit: Int): List<AgentMessage> {
        hotCache[sessionId]?.let { cached ->
            return cached.takeLast(limit)
        }
        val db = readableDatabase
        val cursor = db.rawQuery(
            """
            SELECT id, role, content_preview, blob_ref, tool_calls_json, tool_call_id, tool_name,
                   timestamp_ms, is_compacted_summary, meta_exit_code, meta_duration_ms, tool_description
            FROM messages
            WHERE session_id = ?
            ORDER BY seq DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(sessionId, limit.toString())
        )
        val reversed = mutableListOf<AgentMessage>()
        cursor.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)
                val role = runCatching { Role.valueOf(c.getString(1)) }.getOrDefault(Role.USER)
                val preview = c.getString(2)
                val blobRef = if (c.isNull(3)) null else c.getString(3)
                val fullContent = blobRef?.let { blobStorage.readBlob(it) } ?: preview
                val toolCallsRaw = c.getString(4)
                val toolCalls = if (toolCallsRaw.isBlank() || toolCallsRaw == "[]") {
                    emptyList()
                } else {
                    runCatching { json.decodeFromString<List<ToolCall>>(toolCallsRaw) }.getOrDefault(emptyList())
                }
                val toolCallId = if (c.isNull(5)) null else c.getString(5)
                val toolName = if (c.isNull(6)) null else c.getString(6)
                val ts = c.getLong(7)
                val compacted = c.getInt(8) != 0
                val exitCode = if (c.isNull(9)) null else c.getInt(9)
                val durationMs = if (c.isNull(10)) null else c.getLong(10)
                val toolDescription = if (c.columnCount > 11 && !c.isNull(11)) c.getString(11) else null
                reversed.add(
                    AgentMessage(
                        id = id,
                        role = role,
                        content = fullContent,
                        toolCalls = toolCalls,
                        toolCallId = toolCallId,
                        toolName = toolName,
                        toolDescription = toolDescription,
                        timestampMs = ts,
                        isCompactedSummary = compacted,
                        metaExitCode = exitCode,
                        metaDurationMs = durationMs
                    )
                )
            }
        }
        val chronological = reversed.asReversed()
        hotCache[sessionId] = chronological.toMutableList()
        return chronological
    }

    private fun toMessageValues(
        sessionId: String,
        msg: AgentMessage,
        preview: String,
        blobRef: String?
    ): ContentValues = ContentValues().apply {
        put("id", msg.id)
        put("session_id", sessionId)
        put("role", msg.role.name)
        put("content_preview", preview)
        if (blobRef != null) put("blob_ref", blobRef) else putNull("blob_ref")
        put("tool_calls_json", if (msg.toolCalls.isEmpty()) "[]" else json.encodeToString(msg.toolCalls))
        if (msg.toolCallId != null) put("tool_call_id", msg.toolCallId) else putNull("tool_call_id")
        if (msg.toolName != null) put("tool_name", msg.toolName) else putNull("tool_name")
        if (msg.toolDescription != null) put("tool_description", msg.toolDescription) else putNull("tool_description")
        put("timestamp_ms", msg.timestampMs)
        put("is_compacted_summary", if (msg.isCompactedSummary) 1 else 0)
        if (msg.metaExitCode != null) put("meta_exit_code", msg.metaExitCode) else putNull("meta_exit_code")
        if (msg.metaDurationMs != null) put("meta_duration_ms", msg.metaDurationMs) else putNull("meta_duration_ms")
    }

    private fun readMetaRow(c: android.database.Cursor): SessionMeta {
        val rawEnc = if (c.columnCount > 11 && !c.isNull(11)) c.getString(11) else ""
        val decodedSsh = if (rawEnc.isNotBlank()) {
            runCatching {
                val plain = CredentialCipher.decrypt(rawEnc)
                json.decodeFromString<SshConfig>(plain)
            }.getOrDefault(SshConfig())
        } else {
            SshConfig()
        }
        return SessionMeta(
            id = c.getString(0),
            title = c.getString(1),
            targetMode = runCatching { TargetMode.valueOf(c.getString(2)) }.getOrDefault(TargetMode.LOCAL),
            sshHostTag = c.getString(3),
            sshConfig = decodedSsh,
            isolationMode = runCatching { SessionIsolationMode.valueOf(c.getString(4)) }.getOrDefault(SessionIsolationMode.ISOLATED_SANDBOX),
            localCwd = c.getString(5),
            model = c.getString(6),
            compactionCount = c.getInt(7),
            messageCount = c.getInt(8),
            createdAtMs = c.getLong(9),
            updatedAtMs = c.getLong(10)
        )
    }

    @Synchronized
    override fun countMessages(sessionId: String): Int {
        val cursor = readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM messages WHERE session_id = ?",
            arrayOf(sessionId)
        )
        return cursor.use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
    }

    @Synchronized
    override fun appendTerminalRecord(sessionId: String, record: TerminalRecord) {
        val cv = ContentValues().apply {
            put("session_id", sessionId)
            put("command", record.command)
            put("output", record.output.take(16_384))
            put("exit_code", record.exitCode)
            put("duration_ms", record.durationMs)
            put("timestamp_ms", record.timestampMs)
        }
        writableDatabase.insert("terminal_entries", null, cv)
    }

    @Synchronized
    override fun loadTerminalRecords(sessionId: String, limit: Int): List<TerminalRecord> {
        val cursor = readableDatabase.rawQuery(
            "SELECT command, output, exit_code, duration_ms, timestamp_ms FROM terminal_entries WHERE session_id = ? ORDER BY id DESC LIMIT ?",
            arrayOf(sessionId, limit.toString())
        )
        val rev = mutableListOf<TerminalRecord>()
        cursor.use { c ->
            while (c.moveToNext()) {
                rev.add(TerminalRecord(c.getString(0), c.getString(1), c.getInt(2), c.getLong(3), c.getLong(4)))
            }
        }
        return rev.asReversed()
    }

    @Synchronized
    override fun clearTerminalRecords(sessionId: String) {
        writableDatabase.delete("terminal_entries", "session_id = ?", arrayOf(sessionId))
    }
}

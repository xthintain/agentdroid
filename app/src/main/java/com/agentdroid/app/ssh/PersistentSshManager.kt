package com.agentdroid.app.ssh

import com.agentdroid.app.diag.DiagnosticLogger
import com.agentdroid.app.model.ShellExecutionResult
import com.agentdroid.app.shell.OutputGuard
import com.agentdroid.app.shell.TermuxShellTools
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.Properties

/**
 * Persistent Multiplexed SSH2 & SFTP Manager.
 * - Single persistent SSH2 Session kept alive in Android memory (zero handshake overhead per command)
 * - Zero remote footprint: never uploads scripts, daemons, or temp files
 * - Auto-detects Linux vs Windows remote OS once per connection
 * - Uses Linux `sh -s` stdin streaming and Windows PowerShell `-EncodedCommand` UTF-16LE Base64
 * - Uses SFTP subsystem over the same SSH2 connection for binary-safe in-memory file reads & dir listing
 */
class PersistentSshManager(
    private val configProvider: () -> SshConfig,
    private val knownHostsFile: File? = null
) {
    private val lock = Any()
    private var session: Session? = null
    private var activeFingerprint: String = ""
    private var detectedOs: RemoteOsHint = RemoteOsHint.LINUX
    private var usePwshOnWin: Boolean = false
    private var useBashOnLinux: Boolean = false

    fun disconnect() {
        synchronized(lock) {
            runCatching { session?.disconnect() }
            session = null
            activeFingerprint = ""
        }
    }

    private fun fingerprint(cfg: SshConfig): String =
        "${cfg.username}@${cfg.host}:${cfg.port}:${cfg.authType}:${cfg.osHint}:${cfg.password.hashCode()}:${cfg.privateKeyPem.hashCode()}"

    private fun ensureSessionLocked(cfg: SshConfig): Session {
        val fp = fingerprint(cfg)
        val cur = session
        if (cur != null && cur.isConnected && activeFingerprint == fp) {
            return cur
        }
        runCatching { cur?.disconnect() }
        session = null

        val t0 = System.currentTimeMillis()
        val jsch = JSch()
        if (cfg.authType == SshAuthType.PRIVATE_KEY && cfg.privateKeyPem.isNotBlank()) {
            val keyBytes = cfg.privateKeyPem.toByteArray(StandardCharsets.UTF_8)
            val passBytes = cfg.keyPassphrase.takeIf { it.isNotBlank() }?.toByteArray(StandardCharsets.UTF_8)
            jsch.addIdentity("agentdroid_key", keyBytes, null, passBytes)
        }

        val newSession = jsch.getSession(cfg.username, cfg.host, cfg.port.coerceIn(1, 65535))
        if (cfg.authType == SshAuthType.PASSWORD) {
            newSession.setPassword(cfg.password)
        }
        val props = Properties().apply {
            put("StrictHostKeyChecking", "no")
            put("PreferredAuthentications", if (cfg.authType == SshAuthType.PRIVATE_KEY) "publickey,password" else "password,keyboard-interactive,publickey")
        }
        newSession.setConfig(props)
        newSession.serverAliveInterval = 15_000
        newSession.serverAliveCountMax = 3
        newSession.connect(12_000)
        verifyHostKeyTofuLocked(newSession, cfg)

        session = newSession
        activeFingerprint = fp
        detectRemoteOsLocked(newSession, cfg)

        DiagnosticLogger.info(
            "SSH",
            "Connected persistent SSH2 session",
            mapOf(
                "host" to "${cfg.username}@${cfg.host}:${cfg.port}",
                "os" to detectedOs.name,
                "ms" to (System.currentTimeMillis() - t0).toString()
            )
        )
        return newSession
    }

    private fun detectRemoteOsLocked(sess: Session, cfg: SshConfig) {
        if (cfg.osHint == RemoteOsHint.LINUX) {
            detectedOs = RemoteOsHint.LINUX
            useBashOnLinux = runRawProbeLocked(sess, "command -v bash").first == 0
            return
        }
        if (cfg.osHint == RemoteOsHint.WINDOWS) {
            detectedOs = RemoteOsHint.WINDOWS
            usePwshOnWin = runRawProbeLocked(sess, "where pwsh").first == 0
            return
        }
        val (unameCode, unameOut) = runRawProbeLocked(sess, "uname -s")
        if (unameCode == 0 && unameOut.contains("Linux", ignoreCase = true)) {
            detectedOs = RemoteOsHint.LINUX
            useBashOnLinux = runRawProbeLocked(sess, "command -v bash").first == 0
        } else {
            detectedOs = RemoteOsHint.WINDOWS
            usePwshOnWin = runRawProbeLocked(sess, "where pwsh").first == 0
        }
    }

    private fun runRawProbeLocked(sess: Session, cmd: String): Pair<Int, String> {
        val ch = sess.openChannel("exec") as ChannelExec
        return try {
            ch.setCommand(cmd)
            ch.inputStream = null
            val outBuf = ByteArrayOutputStream()
            ch.outputStream = outBuf
            ch.setErrStream(ByteArrayOutputStream())
            ch.connect(5_000)
            val deadline = System.currentTimeMillis() + 5_000
            while (!ch.isClosed && System.currentTimeMillis() < deadline) {
                Thread.sleep(15)
            }
            ch.exitStatus to outBuf.toString(StandardCharsets.UTF_8.name()).trim()
        } catch (_: Exception) {
            -1 to ""
        } finally {
            runCatching { ch.disconnect() }
        }
    }

    suspend fun exec(command: String, cwd: String? = null, timeoutSec: Int = 60): ShellExecutionResult =
        withContext(Dispatchers.IO) {
            val cfg = configProvider()
            if (!cfg.isConfigured) {
                return@withContext ShellExecutionResult(
                    ok = false, exitCode = -1, stdout = "", stderr = "",
                    durationMs = 0, error = "SSH remote host not configured. Open Settings to set host, username, and credentials."
                )
            }
            val t0 = System.currentTimeMillis()
            try {
                val sess = synchronized(lock) { ensureSessionLocked(cfg) }
                val effectiveCwd = cwd?.takeIf { it.isNotBlank() } ?: cfg.defaultCwd.takeIf { it.isNotBlank() }
                val spec = when (detectedOs) {
                    RemoteOsHint.WINDOWS -> RemoteCommandEncoder.buildWindowsEncodedSpec(command, effectiveCwd, usePwshOnWin)
                    else -> RemoteCommandEncoder.buildLinuxStdinSpec(command, effectiveCwd, useBashOnLinux)
                }

                val ch = sess.openChannel("exec") as ChannelExec
                val stdoutStream = ByteArrayOutputStream()
                val stderrStream = ByteArrayOutputStream()
                var timedOut = false
                try {
                    ch.setCommand(spec.remoteExecCommand)
                    ch.setErrStream(stderrStream)
                    val input = ch.inputStream
                    val stdinOut = if (spec.stdinBytes.isNotEmpty()) ch.outputStream else null
                    ch.connect(10_000)

                    if (stdinOut != null) {
                        stdinOut.write(spec.stdinBytes)
                        stdinOut.flush()
                        stdinOut.close() // send EOF so `sh -s` executes & terminates cleanly
                    }

                    val buf = ByteArray(8192)
                    val deadline = System.currentTimeMillis() + timeoutSec.coerceAtLeast(1) * 1000L
                    while (true) {
                        while (input.available() > 0) {
                            val n = input.read(buf)
                            if (n < 0) break
                            if (stdoutStream.size() < 256 * 1024) {
                                stdoutStream.write(buf, 0, n)
                            }
                        }
                        if (ch.isClosed) {
                            if (input.available() > 0) continue
                            break
                        }
                        if (System.currentTimeMillis() > deadline) {
                            timedOut = true
                            runCatching { ch.sendSignal("KILL") }
                            break
                        }
                        Thread.sleep(15)
                    }

                    val ms = System.currentTimeMillis() - t0
                    val (safeOut, truncOut) = OutputGuard.truncate(stdoutStream.toString(StandardCharsets.UTF_8.name()).trimEnd())
                    val (safeErr, truncErr) = OutputGuard.truncate(stderrStream.toString(StandardCharsets.UTF_8.name()).trimEnd())

                    val exitCode = if (timedOut) 124 else ch.exitStatus
                    DiagnosticLogger.log(
                        level = if (exitCode == 0 && !timedOut) "INFO" else "WARN",
                        tag = "SSH_EXEC",
                        message = "Remote exec (${detectedOs.name})",
                        meta = mapOf("exit" to exitCode.toString(), "ms" to ms.toString(), "outLen" to safeOut.length.toString())
                    )
                    ShellExecutionResult(
                        ok = exitCode == 0 && !timedOut,
                        exitCode = exitCode,
                        stdout = safeOut,
                        stderr = safeErr,
                        durationMs = ms,
                        truncated = truncOut || truncErr,
                        error = if (timedOut) "Remote SSH command timed out after ${timeoutSec}s" else null
                    )
                } finally {
                    runCatching { ch.disconnect() }
                }
            } catch (e: Exception) {
                val ms = System.currentTimeMillis() - t0
                val err = "SSH exec error: ${e.javaClass.simpleName}: ${e.message}"
                DiagnosticLogger.error("SSH_EXEC", err)
                ShellExecutionResult(false, -1, "", err, ms, error = err)
            }
        }

    suspend fun sftpReadFile(remotePath: String, startLine: Int = 1, endLine: Int = 250): ShellExecutionResult =
        withContext(Dispatchers.IO) {
            val cfg = configProvider()
            if (!cfg.isConfigured) {
                return@withContext ShellExecutionResult(false, -1, "", "", 0, error = "SSH remote host not configured.")
            }
            val t0 = System.currentTimeMillis()
            try {
                val sess = synchronized(lock) { ensureSessionLocked(cfg) }
                val sftp = sess.openChannel("sftp") as ChannelSftp
                try {
                    sftp.connect(10_000)
                    val s = startLine.coerceAtLeast(1)
                    val e = if (endLine >= s) minOf(endLine, s + 249) else s + 249
                    val sb = StringBuilder()
                    var bytes = 0
                    var truncated = false
                    sftp.get(remotePath).bufferedReader(StandardCharsets.UTF_8).useLines { seq ->
                        seq.forEachIndexed { idx, line ->
                            val ln = idx + 1
                            if (ln in s..e) {
                                val row = "$ln: $line\n"
                                val b = row.toByteArray(StandardCharsets.UTF_8).size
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
                    DiagnosticLogger.info("SSH_SFTP", "Read remote file", mapOf("path" to remotePath, "ms" to ms.toString()))
                    ShellExecutionResult(true, 0, sb.toString().trimEnd(), "", ms, truncated = truncated)
                } finally {
                    runCatching { sftp.disconnect() }
                }
            } catch (e: Exception) {
                val ms = System.currentTimeMillis() - t0
                val err = "SFTP read error: ${e.message}"
                DiagnosticLogger.error("SSH_SFTP", err)
                ShellExecutionResult(false, -1, "", err, ms, error = err)
            }
        }

    @Suppress("UNCHECKED_CAST")
    suspend fun sftpListDir(remoteDir: String): ShellExecutionResult =
        withContext(Dispatchers.IO) {
            val cfg = configProvider()
            if (!cfg.isConfigured) {
                return@withContext ShellExecutionResult(false, -1, "", "", 0, error = "SSH remote host not configured.")
            }
            val t0 = System.currentTimeMillis()
            try {
                val sess = synchronized(lock) { ensureSessionLocked(cfg) }
                val sftp = sess.openChannel("sftp") as ChannelSftp
                try {
                    sftp.connect(10_000)
                    val target = remoteDir.ifBlank { cfg.defaultCwd.ifBlank { "." } }
                    val entries = sftp.ls(target) as java.util.Vector<ChannelSftp.LsEntry>
                    val lines = entries
                        .filter { it.filename != "." && it.filename != ".." }
                        .sortedBy { it.filename }
                        .take(150)
                        .map { entry ->
                            val kind = if (entry.attrs.isDir) "dir " else "file"
                            "$kind  ${entry.attrs.size.toString().padStart(9)}  ${entry.filename}"
                        }
                    val ms = System.currentTimeMillis() - t0
                    ShellExecutionResult(true, 0, lines.joinToString("\n"), "", ms)
                } finally {
                    runCatching { sftp.disconnect() }
                }
            } catch (e: Exception) {
                val ms = System.currentTimeMillis() - t0
                val err = "SFTP ls error: ${e.message}"
                DiagnosticLogger.error("SSH_SFTP", err)
                ShellExecutionResult(false, -1, "", err, ms, error = err)
            }
        }

    private fun verifyHostKeyTofuLocked(sess: Session, cfg: SshConfig) {
        val khFile = knownHostsFile ?: return
        val hk = sess.hostKey ?: return
        val digest = MessageDigest.getInstance("SHA-256").digest(hk.key.toByteArray(StandardCharsets.UTF_8))
        val fp = "SHA256:" + java.util.Base64.getEncoder().encodeToString(digest).trimEnd('=')
        val hostTag = "${cfg.host}:${cfg.port}"
        val existing = if (khFile.exists()) {
            khFile.readLines().mapNotNull { line ->
                val parts = line.split(" ", limit = 2)
                if (parts.size == 2) parts[0] to parts[1].trim() else null
            }.toMap().toMutableMap()
        } else mutableMapOf()

        val prevFp = existing[hostTag]
        if (prevFp == null) {
            existing[hostTag] = fp
            khFile.parentFile?.mkdirs()
            khFile.writeText(existing.entries.joinToString("\n") { "${it.key} ${it.value}" } + "\n")
            DiagnosticLogger.info("SSH_TOFU", "Trusted new host key on first use", mapOf("host" to hostTag, "fp" to fp.take(24)))
        } else if (prevFp != fp) {
            runCatching { sess.disconnect() }
            DiagnosticLogger.error("SSH_TOFU", "Host key mismatch!", mapOf("host" to hostTag, "expected" to prevFp.take(24), "actual" to fp.take(24)))
            throw SecurityException("SSH host key changed for $hostTag! Expected $prevFp but got $fp. Possible MITM attack.")
        }
    }

    suspend fun sftpWriteFile(remotePath: String, content: String): ShellExecutionResult =
        withContext(Dispatchers.IO) {
            val cfg = configProvider()
            if (!cfg.isConfigured) {
                return@withContext ShellExecutionResult(false, -1, "", "", 0, error = "SSH remote host not configured.")
            }
            val t0 = System.currentTimeMillis()
            try {
                val sess = synchronized(lock) { ensureSessionLocked(cfg) }
                val sftp = sess.openChannel("sftp") as ChannelSftp
                try {
                    sftp.connect(10_000)
                    val prev = runCatching {
                        sftp.get(remotePath).bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
                    }.getOrDefault("")
                    val bytes = content.toByteArray(StandardCharsets.UTF_8)
                    sftp.put(ByteArrayInputStream(bytes), remotePath, ChannelSftp.OVERWRITE)
                    val diff = TermuxShellTools.buildUnifiedDiff(remotePath, prev, content)
                    val ms = System.currentTimeMillis() - t0
                    DiagnosticLogger.info("SSH_SFTP", "Wrote remote file", mapOf("path" to remotePath, "bytes" to bytes.size.toString(), "ms" to ms.toString()))
                    ShellExecutionResult(true, 0, diff, "", ms)
                } finally {
                    runCatching { sftp.disconnect() }
                }
            } catch (e: Exception) {
                val ms = System.currentTimeMillis() - t0
                ShellExecutionResult(false, -1, "", e.message.orEmpty(), ms, error = "SFTP write error: ${e.message}")
            }
        }

    suspend fun sftpPatchFile(remotePath: String, oldText: String, newText: String): ShellExecutionResult =
        withContext(Dispatchers.IO) {
            val cfg = configProvider()
            if (!cfg.isConfigured) {
                return@withContext ShellExecutionResult(false, -1, "", "", 0, error = "SSH remote host not configured.")
            }
            if (oldText.isEmpty()) {
                return@withContext ShellExecutionResult(false, 2, "", "", 0, error = "old_text must not be empty")
            }
            val t0 = System.currentTimeMillis()
            try {
                val sess = synchronized(lock) { ensureSessionLocked(cfg) }
                val sftp = sess.openChannel("sftp") as ChannelSftp
                try {
                    sftp.connect(10_000)
                    val prev = sftp.get(remotePath).bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
                    val idx = prev.indexOf(oldText)
                    if (idx < 0) {
                        return@withContext ShellExecutionResult(false, 1, "", "old_text not found in $remotePath", System.currentTimeMillis() - t0, error = "old_text not found")
                    }
                    if (prev.indexOf(oldText, idx + oldText.length) >= 0) {
                        return@withContext ShellExecutionResult(false, 1, "", "old_text matched multiple locations in $remotePath", System.currentTimeMillis() - t0, error = "Ambiguous match")
                    }
                    val updated = prev.substring(0, idx) + newText + prev.substring(idx + oldText.length)
                    sftp.put(ByteArrayInputStream(updated.toByteArray(StandardCharsets.UTF_8)), remotePath, ChannelSftp.OVERWRITE)
                    val diff = TermuxShellTools.buildUnifiedDiff(remotePath, prev, updated)
                    val ms = System.currentTimeMillis() - t0
                    DiagnosticLogger.info("SSH_SFTP", "Patched remote file", mapOf("path" to remotePath, "ms" to ms.toString()))
                    ShellExecutionResult(true, 0, diff, "", ms)
                } finally {
                    runCatching { sftp.disconnect() }
                }
            } catch (e: Exception) {
                val ms = System.currentTimeMillis() - t0
                ShellExecutionResult(false, -1, "", e.message.orEmpty(), ms, error = "SFTP patch error: ${e.message}")
            }
        }
}

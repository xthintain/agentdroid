package com.agentdroid.app.shell

import com.agentdroid.app.model.ShellExecutionResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

interface ShellExecutor {
    suspend fun execute(
        command: String,
        cwd: String? = null,
        timeoutSec: Int = 60
    ): ShellExecutionResult
}

/**
 * In-memory correlation bus linking Termux RUN_COMMAND PendingIntent callbacks
 * back to awaiting coroutines.
 */
object TermuxResultBus {
    private val pending = ConcurrentHashMap<String, CompletableDeferred<ShellExecutionResult>>()

    fun register(executionId: String): CompletableDeferred<ShellExecutionResult> {
        val deferred = CompletableDeferred<ShellExecutionResult>()
        pending[executionId] = deferred
        return deferred
    }

    fun complete(executionId: String, result: ShellExecutionResult) {
        pending.remove(executionId)?.complete(result)
    }

    fun cancel(executionId: String) {
        pending.remove(executionId)?.cancel()
    }
}

object OutputGuard {
    const val MAX_INLINE_CHARS = 32_768
    private const val HEAD_CHARS = 8_192
    private const val TAIL_CHARS = 8_192

    fun truncate(text: String, maxChars: Int = MAX_INLINE_CHARS): Pair<String, Boolean> {
        if (text.length <= maxChars) return text to false
        val head = text.take(HEAD_CHARS)
        val tail = text.takeLast(TAIL_CHARS)
        val omitted = text.length - HEAD_CHARS - TAIL_CHARS
        return "$head\n\n... [TRUNCATED $omitted chars] ...\n\n$tail" to true
    }
}

/**
 * Real POSIX ProcessBuilder shell executor.
 * Used for JVM/CI interface testing against real termux-agent-space scripts,
 * and as an optional in-process fallback when Termux is unavailable.
 */
class ProcessShellExecutor(
    private val agentSpaceRoot: String,
    private val defaultWorkDir: String
) : ShellExecutor {

    override suspend fun execute(
        command: String,
        cwd: String?,
        timeoutSec: Int
    ): ShellExecutionResult = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        val workDir = File(cwd?.takeIf { it.isNotBlank() } ?: defaultWorkDir).absoluteFile
        if (!workDir.exists()) {
            workDir.mkdirs()
        }

        val envFile = File(agentSpaceRoot, "config/env.sh")
        val quotedDir = "'" + workDir.absolutePath.replace("'", "'\"'\"'") + "'"
        val wrapped = buildString {
            append("cd ").append(quotedDir).append(" && ")
            if (envFile.exists()) {
                append("source \"").append(envFile.absolutePath).append("\" && ")
            }
            append(command)
        }

        val pb = ProcessBuilder("bash", "--noprofile", "--norc", "-c", wrapped)
        pb.directory(workDir)
        pb.environment()["AGENT_SPACE"] = agentSpaceRoot
        pb.environment()["PWD"] = workDir.absolutePath
        pb.redirectErrorStream(false)

        try {
            val proc = pb.start()
            val stdoutBuf = StringBuilder()
            val stderrBuf = StringBuilder()

            val maxCap = 262_144
            val outThread = Thread {
                runCatching {
                    proc.inputStream.bufferedReader().use { reader ->
                        reader.forEachLine { line ->
                            if (stdoutBuf.length < maxCap) {
                                stdoutBuf.append(line).append('\n')
                            }
                        }
                    }
                }
            }.apply { isDaemon = true; name = "agent-proc-out" }
            val errThread = Thread {
                runCatching {
                    proc.errorStream.bufferedReader().use { reader ->
                        reader.forEachLine { line ->
                            if (stderrBuf.length < maxCap) {
                                stderrBuf.append(line).append('\n')
                            }
                        }
                    }
                }
            }.apply { isDaemon = true; name = "agent-proc-err" }
            outThread.start()
            errThread.start()

            val timedOut = AtomicBoolean(false)
            val watchdog = Executors.newSingleThreadScheduledExecutor { r ->
                Thread(r, "agent-proc-watchdog").apply { isDaemon = true }
            }
            val killTask = watchdog.schedule({
                if (timedOut.compareAndSet(false, true)) {
                    proc.destroyForcibly()
                }
            }, timeoutSec.coerceAtLeast(1).toLong(), TimeUnit.SECONDS)
            try {
                proc.waitFor()
            } finally {
                killTask.cancel(false)
                watchdog.shutdownNow()
            }
            val finished = !timedOut.get()
            outThread.join(1000)
            errThread.join(1000)
            if (outThread.isAlive) {
                runCatching { proc.inputStream.close() }
                outThread.interrupt()
            }
            if (errThread.isAlive) {
                runCatching { proc.errorStream.close() }
                errThread.interrupt()
            }

            val durationMs = System.currentTimeMillis() - startMs
            val (safeOut, truncOut) = OutputGuard.truncate(stdoutBuf.toString().trimEnd())
            val (safeErr, truncErr) = OutputGuard.truncate(stderrBuf.toString().trimEnd())

            if (!finished) {
                ShellExecutionResult(
                    ok = false,
                    exitCode = 124,
                    stdout = safeOut,
                    stderr = safeErr,
                    durationMs = durationMs,
                    truncated = truncOut || truncErr,
                    error = "Command timed out after ${timeoutSec}s"
                )
            } else {
                val code = proc.exitValue()
                ShellExecutionResult(
                    ok = code == 0,
                    exitCode = code,
                    stdout = safeOut,
                    stderr = safeErr,
                    durationMs = durationMs,
                    truncated = truncOut || truncErr
                )
            }
        } catch (e: Exception) {
            ShellExecutionResult(
                ok = false,
                exitCode = -1,
                stdout = "",
                stderr = "",
                durationMs = System.currentTimeMillis() - startMs,
                error = "Execution error: ${e.message}"
            )
        }
    }
}

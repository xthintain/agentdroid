package com.agentdroid.app.shell

import com.agentdroid.app.diag.DiagnosticLogger
import com.agentdroid.app.model.ShellExecutionResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * High-Performance In-Process Embedded Termux/POSIX Shell Executor (v3.6.3).
 *
 * Eliminates the 100ms+ per-command latency caused by Android ART's Process.waitFor(timeout, unit)
 * 100ms polling loop and per-command cold fork+execve+Thread creation:
 * - Maintains a warm pool of persistent /system/bin/sh workers (up to 3 concurrent workers).
 * - Executes each command inside an isolated subshell via single-quoted `eval` with unique
 *   stdout/stderr sentinel framing -> zero ProcessBuilder/execve overhead, zero state leakage.
 * - Uses a shared daemon ScheduledExecutorService timeout watchdog (instant wakeup, zero 100ms polling).
 * - Caches space initialization and shell binary resolution to avoid repeated stat/mkdirs syscalls.
 */
class EmbeddedTermuxExecutor(
    private val agentSpaceRootProvider: () -> String,
    private val workspaceProvider: () -> String
) : ShellExecutor {

    @Volatile
    private var initializedRoot: String? = null

    @Volatile
    private var cachedShellBin: String? = null

    private val workerPool = ConcurrentLinkedDeque<WarmShellWorker>()

    @Volatile
    private var bootstrapManager: TermuxBootstrapManager? = null

    @Volatile
    private var extraEnvProvider: (() -> Map<String, String>)? = null

    fun attachBootstrapManager(manager: TermuxBootstrapManager) {
        this.bootstrapManager = manager
        resetWarmWorkers()
    }

    fun attachExtraEnvProvider(provider: () -> Map<String, String>) {
        this.extraEnvProvider = provider
        resetWarmWorkers()
    }

    fun resetWarmWorkers() {
        while (true) {
            val w = workerPool.pollFirst() ?: break
            w.destroy()
        }
    }

    companion object {
        private const val MAX_POOLED_WORKERS = 3
        private const val MAX_CAPTURE_CHARS = 262_144

        private val watchdogScheduler = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "agent-sh-watchdog").apply { isDaemon = true }
        }
        private val stderrReaderPool = Executors.newCachedThreadPool { r ->
            Thread(r, "agent-sh-err-pool").apply { isDaemon = true }
        }
    }

    fun ensureSpaceInitialized() {
        val rootPath = agentSpaceRootProvider()
        if (initializedRoot == rootPath) return
        val root = File(rootPath)
        val dirs = listOf("workspace", "bin", "cache", "config", "tmp", "usr/bin")
        for (d in dirs) {
            File(root, d).mkdirs()
        }
        initializedRoot = rootPath
    }

    private fun resolveShellBinary(root: File): String {
        cachedShellBin?.let { cached ->
            if (File(cached).canExecute()) return cached
        }
        val candidates = listOf(
            File(root, "usr/bin/bash").absolutePath,
            File(root, "usr/bin/sh").absolutePath,
            "/system/bin/sh",
            "/bin/bash",
            "/usr/bin/bash",
            "/bin/sh"
        )
        val resolved = candidates.firstOrNull { File(it).canExecute() } ?: "/system/bin/sh"
        cachedShellBin = resolved
        return resolved
    }

    private fun acquireWorker(root: File, defaultWs: File, shellBin: String): WarmShellWorker {
        val wantProot = bootstrapManager?.isReady() == true
        while (true) {
            val w = workerPool.pollFirst() ?: break
            if (w.isAlive() && w.rootPath == root.absolutePath && w.shellBin == shellBin && w.usesProot == wantProot) {
                return w
            }
            w.destroy()
        }
        val extraEnv = extraEnvProvider?.invoke().orEmpty()
        val prootPb = if (wantProot) bootstrapManager?.buildProotShellProcessBuilder(defaultWs) else null
        return if (prootPb != null) {
            prootPb.environment().putAll(extraEnv)
            WarmShellWorker.spawnWithBuilder(root.absolutePath, shellBin, usesProot = true, pb = prootPb)
        } else {
            WarmShellWorker.spawn(root, defaultWs, shellBin, extraEnv)
        }
    }

    private fun releaseWorker(worker: WarmShellWorker) {
        if (!worker.isAlive() || workerPool.size >= MAX_POOLED_WORKERS) {
            worker.destroy()
        } else {
            workerPool.offerFirst(worker)
        }
    }

    override suspend fun execute(
        command: String,
        cwd: String?,
        timeoutSec: Int
    ): ShellExecutionResult = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        ensureSpaceInitialized()

        val root = File(agentSpaceRootProvider()).absoluteFile
        val defaultWs = File(workspaceProvider()).absoluteFile
        if (!defaultWs.exists()) defaultWs.mkdirs()

        val workDir = if (!cwd.isNullOrBlank()) {
            val f = File(cwd)
            if (f.isAbsolute) f.absoluteFile else File(defaultWs, cwd).absoluteFile
        } else {
            defaultWs
        }
        if (!workDir.exists()) workDir.mkdirs()

        val shellBin = resolveShellBinary(root)
        val envFile = File(root, "config/env.sh")

        DiagnosticLogger.info(
            "EMBED_SH",
            "Exec via $shellBin (warm)",
            mapOf("cwd" to workDir.absolutePath, "cmd" to command.take(100))
        )

        var worker: WarmShellWorker? = null
        try {
            worker = acquireWorker(root, defaultWs, shellBin)
            var result = worker.runCommand(
                command = command,
                workDir = workDir,
                envFile = envFile.takeIf { it.exists() },
                timeoutSec = timeoutSec.coerceAtLeast(1),
                startMs = startMs
            )
            // If proot worker died unexpectedly on startup (e.g. kernel ptrace block), fall back cleanly to /system/bin/sh
            if (worker.usesProot && !worker.isAlive() && result.exitCode != 124 && result.error?.contains("terminated unexpectedly") == true) {
                DiagnosticLogger.warn("EMBED_SH", "proot worker exited unexpectedly, falling back to /system/bin/sh: ${result.stderr.take(200)}")
                worker.destroy()
                worker = WarmShellWorker.spawn(root, defaultWs, shellBin)
                result = worker.runCommand(
                    command = command,
                    workDir = workDir,
                    envFile = envFile.takeIf { it.exists() },
                    timeoutSec = timeoutSec.coerceAtLeast(1),
                    startMs = startMs
                )
            }
            if (result.exitCode == 124 || !worker.isAlive()) {
                worker.destroy()
            } else {
                releaseWorker(worker)
            }

            DiagnosticLogger.log(
                level = if (result.ok) "INFO" else "WARN",
                tag = "EMBED_SH",
                message = "Completed",
                meta = mapOf(
                    "exit" to result.exitCode.toString(),
                    "ms" to result.durationMs.toString(),
                    "outLen" to result.stdout.length.toString(),
                    "truncated" to result.truncated.toString()
                )
            )
            result
        } catch (e: Exception) {
            worker?.destroy()
            val err = "Embedded shell error: ${e.javaClass.simpleName}: ${e.message}"
            DiagnosticLogger.error("EMBED_SH", err)
            ShellExecutionResult(
                ok = false,
                exitCode = -1,
                stdout = "",
                stderr = err,
                durationMs = System.currentTimeMillis() - startMs,
                error = err
            )
        }
    }

    private class WarmShellWorker(
        val rootPath: String,
        val shellBin: String,
        val usesProot: Boolean,
        private val proc: Process,
        private val stdin: BufferedWriter,
        private val stdout: BufferedReader,
        private val stderr: BufferedReader
    ) {
        fun isAlive(): Boolean = proc.isAlive

        fun destroy() {
            runCatching { stdin.close() }
            runCatching { stdout.close() }
            runCatching { stderr.close() }
            runCatching { proc.destroyForcibly() }
        }

        fun runCommand(
            command: String,
            workDir: File,
            envFile: File?,
            timeoutSec: Int,
            startMs: Long
        ): ShellExecutionResult {
            val token = UUID.randomUUID().toString().replace("-", "").take(16)
            val outSentinel = "__AD_OUT_${token}__:"
            val errSentinel = "__AD_ERR_${token}__"

            val quotedDir = singleQuote(workDir.absolutePath)
            val innerScript = buildString {
                append("cd ").append(quotedDir).append(" && ")
                if (envFile != null) {
                    append(". ").append(singleQuote(envFile.absolutePath)).append(" && ")
                }
                append(command)
            }
            val quotedScript = singleQuote(innerScript)

            // Execute inside isolated subshell via eval so `exit`, `cd`, and `export`
            // never kill or pollute the warm parent shell.
            val payload = "( eval $quotedScript )\n" +
                "__ad_rc=$?\n" +
                "printf '\\n%s%d\\n' '$outSentinel' \"\$__ad_rc\"\n" +
                "printf '\\n%s\\n' '$errSentinel' >&2\n"

            val timedOut = AtomicBoolean(false)
            val timeoutFuture = watchdogScheduler.schedule({
                if (timedOut.compareAndSet(false, true)) {
                    destroy()
                }
            }, timeoutSec.toLong(), TimeUnit.SECONDS)

            val stdoutBuf = StringBuilder()
            val stderrBuf = StringBuilder()
            var exitCode = 0

            val errFuture = stderrReaderPool.submit {
                runCatching {
                    while (true) {
                        val line = stderr.readLine() ?: break
                        if (line == errSentinel) break
                        if (line.endsWith(errSentinel)) {
                            val prefix = line.removeSuffix(errSentinel)
                            if (prefix.isNotEmpty() && stderrBuf.length < MAX_CAPTURE_CHARS) {
                                stderrBuf.append(prefix)
                            }
                            break
                        }
                        if (stderrBuf.length < MAX_CAPTURE_CHARS) {
                            stderrBuf.append(line).append('\n')
                        }
                    }
                }
            }

            try {
                stdin.write(payload)
                stdin.flush()

                var foundSentinel = false
                while (true) {
                    val line = runCatching { stdout.readLine() }.getOrNull() ?: break
                    val idx = line.indexOf(outSentinel)
                    if (idx >= 0) {
                        if (idx > 0 && stdoutBuf.length < MAX_CAPTURE_CHARS) {
                            stdoutBuf.append(line.substring(0, idx))
                        }
                        exitCode = line.substring(idx + outSentinel.length).trim().toIntOrNull() ?: 0
                        foundSentinel = true
                        break
                    }
                    if (stdoutBuf.length < MAX_CAPTURE_CHARS) {
                        stdoutBuf.append(line).append('\n')
                    }
                }

                runCatching { errFuture.get(1500, TimeUnit.MILLISECONDS) }
                timeoutFuture.cancel(false)

                val durationMs = System.currentTimeMillis() - startMs
                val (safeOut, truncOut) = OutputGuard.truncate(stdoutBuf.toString().trimEnd())
                val (safeErr, truncErr) = OutputGuard.truncate(stderrBuf.toString().trimEnd())

                return if (timedOut.get()) {
                    ShellExecutionResult(
                        ok = false,
                        exitCode = 124,
                        stdout = safeOut,
                        stderr = safeErr,
                        durationMs = durationMs,
                        truncated = truncOut || truncErr,
                        error = "Command timed out after ${timeoutSec}s"
                    )
                } else if (!foundSentinel) {
                    val code = runCatching { proc.waitFor() }.getOrDefault(-1)
                    ShellExecutionResult(
                        ok = code == 0,
                        exitCode = code,
                        stdout = safeOut,
                        stderr = safeErr,
                        durationMs = durationMs,
                        truncated = truncOut || truncErr,
                        error = if (code != 0) "Shell worker terminated unexpectedly (exit=$code)" else null
                    )
                } else {
                    ShellExecutionResult(
                        ok = exitCode == 0,
                        exitCode = exitCode,
                        stdout = safeOut,
                        stderr = safeErr,
                        durationMs = durationMs,
                        truncated = truncOut || truncErr
                    )
                }
            } finally {
                timeoutFuture.cancel(false)
                if (!errFuture.isDone) {
                    errFuture.cancel(true)
                }
            }
        }

        companion object {
            private fun singleQuote(s: String): String = "'" + s.replace("'", "'\"'\"'") + "'"

            fun spawn(root: File, defaultWs: File, shellBin: String, extraEnv: Map<String, String> = emptyMap()): WarmShellWorker {
                val tmpDir = File(root, "tmp").apply { mkdirs() }
                val binDir = File(root, "bin")
                val usrBin = File(root, "usr/bin")

                val pb = ProcessBuilder(shellBin)
                pb.directory(defaultWs)
                val env = pb.environment()
                env["AGENT_SPACE"] = root.absolutePath
                env["HOME"] = root.absolutePath
                env["TMPDIR"] = tmpDir.absolutePath
                env["PREFIX"] = File(root, "usr").absolutePath
                env["PWD"] = defaultWs.absolutePath
                env["npm_config_script_shell"] = shellBin
                val basePath = env["PATH"] ?: "/system/bin:/system/xbin:/usr/bin:/bin"
                env["PATH"] = "${binDir.absolutePath}:${usrBin.absolutePath}:$basePath"
                if (extraEnv.isNotEmpty()) env.putAll(extraEnv)
                pb.redirectErrorStream(false)

                return spawnWithBuilder(root.absolutePath, shellBin, usesProot = false, pb = pb)
            }

            fun spawnWithBuilder(
                rootPath: String,
                shellBin: String,
                usesProot: Boolean,
                pb: ProcessBuilder
            ): WarmShellWorker {
                val proc = pb.start()
                return WarmShellWorker(
                    rootPath = rootPath,
                    shellBin = shellBin,
                    usesProot = usesProot,
                    proc = proc,
                    stdin = BufferedWriter(OutputStreamWriter(proc.outputStream, StandardCharsets.UTF_8)),
                    stdout = BufferedReader(InputStreamReader(proc.inputStream, StandardCharsets.UTF_8)),
                    stderr = BufferedReader(InputStreamReader(proc.errorStream, StandardCharsets.UTF_8))
                )
            }
        }
    }
}

package com.agentdroid.app.shell

import com.agentdroid.app.diag.DiagnosticLogger
import com.agentdroid.app.model.ShellExecutionResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

enum class ExecutionLane {
    NATIVE_FAST,
    PROOT_TERMUX
}

/**
 * Classifies shell commands into Zero-Ptrace Native Host Fast-Lane vs Seccomp-PRoot Termux Lane.
 * Pure POSIX / Android Toybox commands run directly in warm /system/bin/sh (~1-3ms, 18x+ faster
 * than PRoot), while Termux packages (pkg/apt/python/node/git/curl/etc.) and $PREFIX paths run
 * inside the Seccomp-BPF accelerated PRoot worker pool.
 */
object ShellFastPathRouter {

    private val NATIVE_SAFE_CMDS = setOf(
        "ls", "ll", "cat", "head", "tail", "grep", "egrep", "fgrep", "find", "wc",
        "sort", "uniq", "cut", "tr", "sed", "awk", "pwd", "echo", "printf",
        "mkdir", "rmdir", "rm", "cp", "mv", "touch", "chmod", "ln", "stat",
        "readlink", "realpath", "basename", "dirname", "du", "df", "uname",
        "id", "whoami", "date", "env", "printenv", "ps", "kill", "sleep",
        "true", "false", "test", "[", "which", "command", "md5sum", "sha256sum",
        "base64", "tar", "gzip", "gunzip", "unzip", "diff", "cmp", "xargs",
        "tee", "seq", "expr", "cd", "export", "unset", "type", "uptime", "free",
        "getprop", "pm", "am", "dumpsys", "settings", "logcat"
    )

    private val PROOT_MARKERS = listOf(
        "/data/data/com.termux",
        "\$PREFIX",
        "\${PREFIX}",
        "pkg ", "apt ", "apt-get ", "dpkg ", "python", "pip", "node", "npm", "npx",
        "git", "curl", "wget", "gcc", "clang", "make", "cmake", "cargo", "rustc",
        "go ", "ruby", "perl", "php", "sqlite3", "jq", "rg", "fd", "vim", "nano",
        "ssh ", "scp", "rsync", "openssl", "ffmpeg", "bash"
    )

    private val SEGMENT_SPLIT = Regex("""(?:&&|\|\||[;|&\n])""")
    private val ASSIGN_PREFIX = Regex("""^[A-Za-z_][A-Za-z0-9_]*=.*$""")
    private val UNSAFE_ZERO_FORK = Regex(
        """\b(exit|exec|trap|return|export|unset|set|readonly|declare|typeset|alias|hash|ulimit|umask)\b"""
    )

    fun extractFirstCommands(command: String): List<String> {
        val out = mutableListOf<String>()
        for (rawSeg in SEGMENT_SPLIT.split(command)) {
            val tokens = rawSeg.trim().split(Regex("""\s+""")).filter { it.isNotEmpty() }
            var idx = 0
            while (idx < tokens.size && ASSIGN_PREFIX.matches(tokens[idx])) idx++
            if (idx < tokens.size) {
                var tok = tokens[idx].trimStart('(', '{', '!')
                if (tok.contains('/')) tok = tok.substringAfterLast('/')
                if (tok.isNotEmpty()) out.add(tok)
            }
        }
        return out
    }

    fun classify(
        command: String,
        bootstrapReady: Boolean,
        learnedProotCommands: Set<String> = emptySet()
    ): ExecutionLane {
        if (!bootstrapReady) return ExecutionLane.NATIVE_FAST
        val trimmed = command.trim()
        if (trimmed.isEmpty()) return ExecutionLane.NATIVE_FAST
        for (marker in PROOT_MARKERS) {
            if (trimmed.contains(marker)) return ExecutionLane.PROOT_TERMUX
        }
        if (trimmed.contains("<<") || trimmed.contains("[[")) {
            return ExecutionLane.PROOT_TERMUX
        }
        val cmds = extractFirstCommands(trimmed)
        if (cmds.isEmpty()) return ExecutionLane.NATIVE_FAST
        for (c in cmds) {
            if (c in learnedProotCommands) return ExecutionLane.PROOT_TERMUX
            if (c !in NATIVE_SAFE_CMDS) return ExecutionLane.PROOT_TERMUX
        }
        return ExecutionLane.NATIVE_FAST
    }

    /**
     * Determines whether a command can run directly in the warm shell (`{ eval ...; }`) without
     * spawning an extra subshell `fork()` (which avoids expensive PTRACE_EVENT_CLONE inside PRoot).
     */
    fun canRunZeroFork(command: String): Boolean {
        if (command.contains('\n')) return false
        val padded = " $command "
        if (UNSAFE_ZERO_FORK.containsMatchIn(padded)) return false
        // A bare assignment would mutate the shared warm shell's environment. Reject the
        // whole segment range so state cannot leak across commands or sessions.
        for (rawSeg in SEGMENT_SPLIT.split(command)) {
            val first = rawSeg.trim().split(Regex("""\s+""")).firstOrNull() ?: continue
            if (ASSIGN_PREFIX.matches(first)) return false
        }
        return true
    }
}

/**
 * High-Performance Hybrid Embedded Termux/POSIX Shell Executor (v4.7.2).
 *
 * Dual-pool architecture:
 * - Native Fast-Lane Pool: zero-ptrace warm /system/bin/sh workers (~1-3ms per command, 18x+ faster).
 * - PRoot Termux Pool: Seccomp-BPF accelerated warm Termux bash workers for pkg/apt/python/node/git.
 * - Zero-Fork Execution: avoids unnecessary subshell `fork()` (`PTRACE_EVENT_CLONE`) for safe commands.
 * - Transparent Exit-127 Auto-Promotion: if a fast-lane command isn't in /system/bin, retries on PRoot
 *   and caches the binary name for future direct PRoot routing.
 */
class EmbeddedTermuxExecutor(
    private val agentSpaceRootProvider: () -> String,
    private val workspaceProvider: () -> String
) : ShellExecutor {

    @Volatile
    private var initializedRoot: String? = null

    @Volatile
    private var cachedShellBin: String? = null

    private val nativeWorkerPool = ConcurrentLinkedDeque<WarmShellWorker>()
    private val prootWorkerPool = ConcurrentLinkedDeque<WarmShellWorker>()
    private val learnedProotCommands = ConcurrentHashMap.newKeySet<String>()
    private val activeWorkers = ConcurrentHashMap.newKeySet<WarmShellWorker>()

    /**
     * Forcefully terminates all currently executing shell workers in the background
     * so blocking readLine() calls unblock immediately on user cancel.
     */
    fun forceCancelRunningWorkers() {
        val snapshot = activeWorkers.toList()
        activeWorkers.clear()
        for (w in snapshot) {
            runCatching { w.destroy() }
        }
    }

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
            val w = nativeWorkerPool.pollFirst() ?: break
            w.destroy()
        }
        while (true) {
            val w = prootWorkerPool.pollFirst() ?: break
            w.destroy()
        }
    }

    /**
     * Background pre-warmer invoked on app startup to eliminate cold-start latency on first command.
     */
    fun prewarmAsync(scope: CoroutineScope) {
        scope.launch(Dispatchers.IO) {
            runCatching {
                ensureSpaceInitialized()
                val root = File(agentSpaceRootProvider()).absoluteFile
                val defaultWs = File(workspaceProvider()).absoluteFile.apply { mkdirs() }
                val shellBin = resolveShellBinary(root)
                if (nativeWorkerPool.isEmpty()) {
                    val nw = spawnNativeWorker(root, defaultWs, shellBin)
                    releaseWorker(nw)
                }
                if (bootstrapManager?.isReady() == true && prootWorkerPool.isEmpty()) {
                    val pw = spawnProotWorker(root, defaultWs, shellBin)
                    if (pw != null) releaseWorker(pw)
                }
            }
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

    private fun spawnNativeWorker(root: File, defaultWs: File, shellBin: String): WarmShellWorker {
        val extraEnv = extraEnvProvider?.invoke().orEmpty()
        return WarmShellWorker.spawn(root, defaultWs, shellBin, extraEnv)
    }

    private fun spawnProotWorker(root: File, defaultWs: File, shellBin: String): WarmShellWorker? {
        val prootPb = bootstrapManager?.buildProotShellProcessBuilder(defaultWs) ?: return null
        val extraEnv = extraEnvProvider?.invoke().orEmpty()
        if (extraEnv.isNotEmpty()) prootPb.environment().putAll(extraEnv)
        return WarmShellWorker.spawnWithBuilder(root.absolutePath, shellBin, usesProot = true, pb = prootPb)
    }

    private fun acquireWorker(root: File, defaultWs: File, shellBin: String, lane: ExecutionLane): WarmShellWorker {
        val wantProot = (lane == ExecutionLane.PROOT_TERMUX) && (bootstrapManager?.isReady() == true)
        val pool = if (wantProot) prootWorkerPool else nativeWorkerPool
        while (true) {
            val w = pool.pollFirst() ?: break
            if (w.isAlive() && w.rootPath == root.absolutePath && w.usesProot == wantProot) {
                return w
            }
            w.destroy()
        }
        if (wantProot) {
            val pw = spawnProotWorker(root, defaultWs, shellBin)
            if (pw != null) return pw
        }
        return spawnNativeWorker(root, defaultWs, shellBin)
    }

    private fun releaseWorker(worker: WarmShellWorker) {
        val pool = if (worker.usesProot) prootWorkerPool else nativeWorkerPool
        if (!worker.isAlive() || pool.size >= MAX_POOLED_WORKERS) {
            worker.destroy()
        } else {
            pool.offerFirst(worker)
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
        val bootstrapReady = bootstrapManager?.isReady() == true
        val initialLane = ShellFastPathRouter.classify(command, bootstrapReady, learnedProotCommands)
        val zeroFork = ShellFastPathRouter.canRunZeroFork(command)

        var worker: WarmShellWorker? = null
        val jobHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                worker?.let { w ->
                    activeWorkers.remove(w)
                    runCatching { w.destroy() }
                }
            }
        }
        try {
            worker = acquireWorker(root, defaultWs, shellBin, initialLane)
            activeWorkers.add(worker)
            var result = worker.runCommand(
                command = command,
                workDir = workDir,
                defaultWs = defaultWs,
                envFile = envFile.takeIf { it.exists() },
                timeoutSec = timeoutSec.coerceAtLeast(1),
                startMs = startMs,
                zeroFork = zeroFork
            )

            // Transparent auto-promotion: if a Fast-Lane single command returned exit=127
            // (binary only in Termux), retry automatically inside PRoot and cache the name.
            // Compound commands are never re-run: their prefix may already have had side
            // effects before a later segment failed with 127.
            val firstCommands = ShellFastPathRouter.extractFirstCommands(command)
            if (!worker.usesProot && bootstrapReady && result.exitCode == 127 && firstCommands.size == 1) {
                activeWorkers.remove(worker)
                releaseWorker(worker)
                firstCommands.forEach { learnedProotCommands.add(it) }
                worker = acquireWorker(root, defaultWs, shellBin, ExecutionLane.PROOT_TERMUX)
                activeWorkers.add(worker)
                result = worker.runCommand(
                    command = command,
                    workDir = workDir,
                    defaultWs = defaultWs,
                    envFile = envFile.takeIf { it.exists() },
                    timeoutSec = timeoutSec.coerceAtLeast(1),
                    startMs = startMs,
                    zeroFork = zeroFork
                )
            }

            // If proot worker died unexpectedly on startup, fall back cleanly to native host shell
            if (worker.usesProot && !worker.isAlive() && result.exitCode != 124 && result.error?.contains("terminated unexpectedly") == true) {
                DiagnosticLogger.warn("EMBED_SH", "proot worker exited unexpectedly, falling back to /system/bin/sh: ${result.stderr.take(200)}")
                activeWorkers.remove(worker)
                worker.destroy()
                worker = spawnNativeWorker(root, defaultWs, shellBin)
                activeWorkers.add(worker)
                result = worker.runCommand(
                    command = command,
                    workDir = workDir,
                    defaultWs = defaultWs,
                    envFile = envFile.takeIf { it.exists() },
                    timeoutSec = timeoutSec.coerceAtLeast(1),
                    startMs = startMs,
                    zeroFork = zeroFork
                )
            }

            activeWorkers.remove(worker)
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
                    "lane" to if (worker.usesProot) "proot_seccomp" else "native_fast",
                    "zeroFork" to zeroFork.toString(),
                    "exit" to result.exitCode.toString(),
                    "ms" to result.durationMs.toString(),
                    "outLen" to result.stdout.length.toString()
                )
            )
            result
        } catch (e: Exception) {
            worker?.let { activeWorkers.remove(it); it.destroy() }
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
        } finally {
            jobHandle?.dispose()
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
            defaultWs: File,
            envFile: File?,
            timeoutSec: Int,
            startMs: Long,
            zeroFork: Boolean
        ): ShellExecutionResult {
            val token = UUID.randomUUID().toString().replace("-", "").take(16)
            val outSentinel = "__AD_OUT_${token}__:"
            val errSentinel = "__AD_ERR_${token}__"

            val quotedDir = singleQuote(workDir.absolutePath)
            val quotedDefaultWs = singleQuote(defaultWs.absolutePath)
            val innerScript = buildString {
                append("cd ").append(quotedDir).append(" && ")
                if (envFile != null) {
                    append(". ").append(singleQuote(envFile.absolutePath)).append(" && ")
                }
                append(command)
            }
            val quotedScript = singleQuote(innerScript)

            // Zero-fork path avoids spawning an extra subshell process (critical inside PRoot!)
            val execLine = if (zeroFork) {
                "{ eval $quotedScript; }\n__ad_rc=\$?\ncd $quotedDefaultWs 2>/dev/null || true\n"
            } else {
                "( eval $quotedScript )\n__ad_rc=\$?\n"
            }

            val payload = execLine +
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

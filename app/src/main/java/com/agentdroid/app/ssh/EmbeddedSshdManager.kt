package com.agentdroid.app.ssh

import com.agentdroid.app.diag.DiagnosticLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface

data class SshdServerConfig(
    val enabled: Boolean = false,
    val port: Int = 8022,
    val username: String = "agent",
    /** Empty means "not configured"; ConfigStore generates a random secret on first load. */
    val password: String = "",
    val authorizedKeys: String = "",
    val autoStart: Boolean = true
)

data class SshdServerStatus(
    val running: Boolean = false,
    val port: Int = 8022,
    val username: String = "agent",
    val lanIp: String = "127.0.0.1",
    val restartCount: Int = 0,
    val lastError: String? = null,
    val sftpSupported: Boolean = false
) {
    val connectCommand: String get() = "ssh -p $port $username@$lanIp"
    val sftpCommand: String get() = "sftp -P $port $username@$lanIp"
}

/**
 * Supervises the embedded Android-patched Dropbear SSHD binary (`libdropbear.so` unpacked into nativeLibraryDir)
 * as a persistent background daemon with auto-restart watchdog, Ed25519 host key auto-generation,
 * password + authorized_keys authentication, and LAN IP detection.
 */
class EmbeddedSshdManager(
    private val binaryProvider: () -> File,
    private val sftpServerBinaryProvider: () -> File? = { null },
    private val keyDir: File,
    private val workspaceProvider: () -> String,
    private val agentSpaceRootProvider: () -> String,
    private val scope: CoroutineScope,
    private val onRunningChanged: (Boolean, SshdServerStatus) -> Unit = { _, _ -> }
) {
    private val _status = MutableStateFlow(SshdServerStatus(lanIp = detectLanIpv4()))
    val status: StateFlow<SshdServerStatus> = _status.asStateFlow()

    @Volatile
    private var currentProcess: Process? = null
    private var supervisorJob: Job? = null
    private var desiredEnabled: Boolean = false

    fun start(config: SshdServerConfig) {
        stopInternal(emitState = false)
        if (config.password.isBlank()) {
            desiredEnabled = false
            DiagnosticLogger.warn("SSHD", "Refusing to start without a login password")
            publish(
                SshdServerStatus(
                    running = false,
                    port = config.port,
                    username = config.username.ifBlank { "agent" },
                    lanIp = detectLanIpv4(),
                    lastError = "未设置登录密码，SSHD 未启动"
                )
            )
            return
        }
        desiredEnabled = true
        supervisorJob = scope.launch(Dispatchers.IO) {
            var restarts = 0
            while (isActive && desiredEnabled) {
                val bin = binaryProvider()
                if (!bin.exists()) {
                    val err = "Embedded sshd binary not found: ${bin.absolutePath}"
                    DiagnosticLogger.error("SSHD", err)
                    publish(
                        SshdServerStatus(
                            running = false,
                            port = config.port,
                            username = config.username,
                            lanIp = detectLanIpv4(),
                            restartCount = restarts,
                            lastError = err
                        )
                    )
                    desiredEnabled = false
                    break
                }

                val wsDir = File(workspaceProvider()).apply { mkdirs() }
                keyDir.mkdirs()
                val hostKey = File(keyDir, "dropbear_ed25519_host_key")
                writeAuthorizedKeys(wsDir, config.authorizedKeys)

                val loginWrapper = File(agentSpaceRootProvider(), "bin/agentdroid-login-shell")
                val shBin = when {
                    loginWrapper.exists() && loginWrapper.canExecute() -> loginWrapper.absolutePath
                    File("/system/bin/sh").exists() -> "/system/bin/sh"
                    else -> "/bin/sh"
                }
                val cmd = listOf(
                    bin.absolutePath,
                    "-F", // foreground for clean supervision
                    "-E", // log to stderr
                    "-R", // auto-generate host key if missing
                    "-p", "0.0.0.0:${config.port.coerceIn(1025, 65535)}"
                )

                try {
                    val pb = ProcessBuilder(cmd)
                        .directory(wsDir)
                        .redirectErrorStream(true)
                    val env = pb.environment()
                    env["AGENTDROID_SSH_USER"] = config.username.ifBlank { "agent" }
                    env["AGENTDROID_SSH_PASS"] = config.password
                    env["AGENTDROID_SSH_HOME"] = wsDir.absolutePath
                    env["AGENTDROID_SSH_SHELL"] = shBin
                    env["AGENTDROID_HOST_KEY"] = hostKey.absolutePath
                    env["HOME"] = wsDir.absolutePath
                    env["TMPDIR"] = File(agentSpaceRootProvider(), "tmp").apply { mkdirs() }.absolutePath
                    val binDir = File(agentSpaceRootProvider(), "bin").absolutePath
                    val sshPath = "$binDir:/system/bin:/system/xbin:/vendor/bin:/usr/bin:/bin"
                    env["PATH"] = sshPath
                    env["AGENTDROID_SSH_PATH"] = sshPath
                    val sftpBin = sftpServerBinaryProvider()?.takeIf { it.exists() }
                    if (sftpBin != null) {
                        env["AGENTDROID_SFTPSERVER"] = sftpBin.absolutePath
                    }

                    val proc = pb.start()
                    currentProcess = proc
                    val ip = detectLanIpv4()
                    val runningState = SshdServerStatus(
                        running = true,
                        port = config.port,
                        username = config.username.ifBlank { "agent" },
                        lanIp = ip,
                        restartCount = restarts,
                        lastError = null,
                        sftpSupported = sftpBin != null
                    )
                    publish(runningState)
                    DiagnosticLogger.info(
                        "SSHD",
                        "Embedded dropbear SSHD started",
                        mapOf("listen" to "0.0.0.0:${config.port}", "lanIp" to ip, "user" to runningState.username)
                    )

                    proc.inputStream.bufferedReader().useLines { lines ->
                        for (line in lines) {
                            if (line.isNotBlank()) {
                                DiagnosticLogger.info("SSHD", line.take(240))
                            }
                        }
                    }
                    val exitCode = proc.waitFor()
                    currentProcess = null
                    if (!desiredEnabled) break
                    restarts++
                    DiagnosticLogger.warn("SSHD", "SSHD exited unexpectedly (exit=$exitCode), restarting in 1.5s (#$restarts)")
                    publish(
                        runningState.copy(
                            running = false,
                            restartCount = restarts,
                            lastError = "Exited (code=$exitCode), restarting..."
                        )
                    )
                    delay(1500)
                } catch (e: Exception) {
                    currentProcess = null
                    if (!desiredEnabled) break
                    restarts++
                    DiagnosticLogger.error("SSHD", "SSHD launch error: ${e.message}")
                    publish(
                        SshdServerStatus(
                            running = false,
                            port = config.port,
                            username = config.username,
                            lanIp = detectLanIpv4(),
                            restartCount = restarts,
                            lastError = e.message
                        )
                    )
                    delay(2500)
                }
            }
        }
    }

    fun stop() {
        stopInternal(emitState = true)
    }

    private fun stopInternal(emitState: Boolean) {
        desiredEnabled = false
        supervisorJob?.cancel()
        supervisorJob = null
        runCatching { currentProcess?.destroy() }
        runCatching { currentProcess?.destroyForcibly() }
        currentProcess = null
        if (emitState) {
            val cur = _status.value
            publish(cur.copy(running = false, lanIp = detectLanIpv4(), lastError = null))
            DiagnosticLogger.info("SSHD", "Embedded dropbear SSHD stopped")
        }
    }

    fun refreshLanIp() {
        val cur = _status.value
        _status.value = cur.copy(lanIp = detectLanIpv4())
    }

    private fun publish(next: SshdServerStatus) {
        _status.value = next
        onRunningChanged(next.running, next)
    }

    private fun writeAuthorizedKeys(wsDir: File, keysText: String) {
        val trimmed = keysText.trim()
        if (trimmed.isEmpty()) return
        runCatching {
            val sshDir = File(wsDir, ".ssh").apply { mkdirs() }
            sshDir.setReadable(true, true)
            sshDir.setWritable(true, true)
            sshDir.setExecutable(true, true)
            val ak = File(sshDir, "authorized_keys")
            ak.writeText(trimmed + "\n", Charsets.UTF_8)
            ak.setReadable(true, true)
            ak.setWritable(true, true)
        }
    }

    companion object {
        fun detectLanIpv4(): String {
            return runCatching {
                val ifaces = NetworkInterface.getNetworkInterfaces() ?: return "127.0.0.1"
                val candidates = mutableListOf<Pair<Int, String>>()
                for (ni in ifaces) {
                    if (!ni.isUp || ni.isLoopback) continue
                    for (addr in ni.inetAddresses) {
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            val ip = addr.hostAddress ?: continue
                            val priority = when {
                                ni.name.startsWith("wlan") -> 0
                                ni.name.startsWith("eth") -> 1
                                ip.startsWith("192.168.") || ip.startsWith("10.") -> 2
                                else -> 3
                            }
                            candidates.add(priority to ip)
                        }
                    }
                }
                candidates.minByOrNull { it.first }?.second ?: "127.0.0.1"
            }.getOrDefault("127.0.0.1")
        }
    }
}

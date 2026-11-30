package com.agentdroid.app.ssh

import kotlinx.serialization.Serializable
import java.nio.charset.StandardCharsets
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import java.util.Base64

@Serializable
enum class RemoteOsHint {
    AUTO,
    LINUX,
    WINDOWS
}

@Serializable
enum class SshAuthType {
    PASSWORD,
    PRIVATE_KEY
}

@Serializable
data class SshConfig(
    val host: String = "",
    val port: Int = 22,
    val username: String = "",
    val authType: SshAuthType = SshAuthType.PASSWORD,
    val password: String = "",
    val privateKeyPem: String = "",
    val keyPassphrase: String = "",
    val osHint: RemoteOsHint = RemoteOsHint.AUTO,
    val defaultCwd: String = ""
) {
    val isConfigured: Boolean
        get() = host.isNotBlank() && username.isNotBlank() &&
            (if (authType == SshAuthType.PASSWORD) password.isNotBlank() else privateKeyPem.isNotBlank())
}

/**
 * Zero-Escaping, Zero-Footprint Remote Command Encoder for Linux & Windows.
 * - Linux: streams raw UTF-8 script over ChannelExec("sh -s") stdin + EOF (zero nested quotes, zero temp files).
 * - Windows: encodes PowerShell script as UTF-16LE Base64 via `-EncodedCommand` (100% immune to cmd/PS escaping).
 */
object RemoteCommandEncoder {

    data class EncodedExecSpec(
        val remoteExecCommand: String,
        val stdinBytes: ByteArray
    )

    fun buildLinuxStdinSpec(command: String, cwd: String? = null, useBash: Boolean = false): EncodedExecSpec {
        val shell = if (useBash) "bash -s" else "sh -s"
        val script = buildString {
            if (!cwd.isNullOrBlank()) {
                val safeCwd = "'" + cwd.replace("'", "'\"'\"'") + "'"
                append("cd -- ").append(safeCwd).append(" || exit 1\n")
            }
            append(command)
            if (!command.endsWith('\n')) append('\n')
        }
        return EncodedExecSpec(
            remoteExecCommand = shell,
            stdinBytes = script.toByteArray(StandardCharsets.UTF_8)
        )
    }

    fun buildWindowsEncodedSpec(command: String, cwd: String? = null, usePwsh: Boolean = false): EncodedExecSpec {
        val exe = if (usePwsh) "pwsh" else "powershell"
        val psScript = buildString {
            append("[Console]::OutputEncoding = [System.Text.Encoding]::UTF8\n")
            if (!cwd.isNullOrBlank()) {
                // Single-quote literal path in PowerShell: only single quote doubles to ''
                val safePath = cwd.replace("'", "''")
                append("Set-Location -LiteralPath '").append(safePath).append("'\n")
            }
            append(command)
        }
        val b64 = Base64.getEncoder().encodeToString(psScript.toByteArray(StandardCharsets.UTF_16LE))
        return EncodedExecSpec(
            remoteExecCommand = "$exe -NoProfile -NonInteractive -ExecutionPolicy Bypass -EncodedCommand $b64",
            stdinBytes = ByteArray(0)
        )
    }
}

/**
 * Coroutine-scoped SSH override so concurrent sessions use strictly isolated
 * PersistentSshManager connections and SshConfig instances without cross-session contention.
 */
class SessionSshOverride(
    val sshManager: PersistentSshManager,
    val sshConfig: SshConfig
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<SessionSshOverride>
}

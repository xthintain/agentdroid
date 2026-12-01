package com.agentdroid.app.config

import android.content.Context
import com.agentdroid.app.model.LlmConfig
import com.agentdroid.app.model.LlmProtocol
import com.agentdroid.app.ssh.RemoteOsHint
import com.agentdroid.app.ssh.SshAuthType
import com.agentdroid.app.ssh.SshConfig
import com.agentdroid.app.ssh.SshdCredentials
import com.agentdroid.app.ssh.SshdServerConfig
import java.io.File

class ConfigStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("agentdroid_config", Context.MODE_PRIVATE)

    fun defaultAgentSpaceRoot(): String = File(context.filesDir, "agent-space").absolutePath
    fun defaultWorkspace(): String = File(context.filesDir, "agent-space/workspace").absolutePath

    fun load(): LlmConfig {
        val protoName = prefs.getString("protocol", LlmProtocol.OPENAI_COMPAT.name)
        val protocol = runCatching { LlmProtocol.valueOf(protoName ?: "") }
            .getOrDefault(LlmProtocol.OPENAI_COMPAT)

        val savedWs = prefs.getString("termuxWorkspace", null)
        val savedRoot = prefs.getString("agentSpaceRoot", null)

        val ws = if (savedWs.isNullOrBlank() || savedWs.startsWith("/data/data/com.termux/")) {
            defaultWorkspace()
        } else savedWs

        val root = if (savedRoot.isNullOrBlank() || savedRoot.startsWith("/data/data/com.termux/")) {
            defaultAgentSpaceRoot()
        } else savedRoot

        return LlmConfig(
            providerName = prefs.getString("providerName", "OpenAI Compatible") ?: "OpenAI Compatible",
            protocol = protocol,
            baseUrl = prefs.getString("baseUrl", "https://api.openai.com/v1") ?: "https://api.openai.com/v1",
            apiKey = CredentialCipher.decrypt(prefs.getString("apiKey", "") ?: ""),
            model = prefs.getString("model", "gpt-4o-mini") ?: "gpt-4o-mini",
            maxContextTokens = prefs.getInt("maxContextTokens", 32_000),
            compactionThresholdRatio = prefs.getFloat("compactionThresholdRatio", 0.75f),
            termuxWorkspace = ws,
            agentSpaceRoot = root
        )
    }

    fun save(config: LlmConfig) {
        prefs.edit()
            .putString("providerName", config.providerName)
            .putString("protocol", config.protocol.name)
            .putString("baseUrl", config.baseUrl)
            .putString("apiKey", CredentialCipher.encrypt(config.apiKey))
            .putString("model", config.model)
            .putInt("maxContextTokens", config.maxContextTokens)
            .putFloat("compactionThresholdRatio", config.compactionThresholdRatio)
            .putString("termuxWorkspace", config.termuxWorkspace)
            .putString("agentSpaceRoot", config.agentSpaceRoot)
            .apply()
    }

    fun loadSsh(): SshConfig {
        val auth = runCatching { SshAuthType.valueOf(prefs.getString("ssh_auth", "PASSWORD") ?: "PASSWORD") }
            .getOrDefault(SshAuthType.PASSWORD)
        val osHint = runCatching { RemoteOsHint.valueOf(prefs.getString("ssh_os", "AUTO") ?: "AUTO") }
            .getOrDefault(RemoteOsHint.AUTO)
        return SshConfig(
            host = prefs.getString("ssh_host", "") ?: "",
            port = prefs.getInt("ssh_port", 22),
            username = prefs.getString("ssh_user", "") ?: "",
            authType = auth,
            password = CredentialCipher.decrypt(prefs.getString("ssh_pass", "") ?: ""),
            privateKeyPem = CredentialCipher.decrypt(prefs.getString("ssh_key", "") ?: ""),
            keyPassphrase = CredentialCipher.decrypt(prefs.getString("ssh_passphrase", "") ?: ""),
            osHint = osHint,
            defaultCwd = prefs.getString("ssh_cwd", "") ?: ""
        )
    }

    fun saveSsh(cfg: SshConfig) {
        prefs.edit()
            .putString("ssh_host", cfg.host)
            .putInt("ssh_port", cfg.port)
            .putString("ssh_user", cfg.username)
            .putString("ssh_auth", cfg.authType.name)
            .putString("ssh_pass", CredentialCipher.encrypt(cfg.password))
            .putString("ssh_key", CredentialCipher.encrypt(cfg.privateKeyPem))
            .putString("ssh_passphrase", CredentialCipher.encrypt(cfg.keyPassphrase))
            .putString("ssh_os", cfg.osHint.name)
            .putString("ssh_cwd", cfg.defaultCwd)
            .apply()
    }

    fun loadSshd(): SshdServerConfig {
        val enabled = prefs.getBoolean("sshd_enabled", false)
        val stored = CredentialCipher.decrypt(prefs.getString("sshd_pass", "") ?: "")
        // Generate lazily: a disabled, never-configured SSHD must not create Keystore
        // material during app startup. An enabled server always gets a secret before
        // auto-start, and legacy installs are rotated immediately.
        val password = when {
            stored.isNotBlank() && SshdCredentials.isLegacyDefault(stored) -> rotateSshdPassword()
            stored.isNotBlank() -> stored
            enabled -> rotateSshdPassword()
            else -> ""
        }
        return SshdServerConfig(
            enabled = enabled,
            port = prefs.getInt("sshd_port", 8022),
            username = prefs.getString("sshd_user", "agent") ?: "agent",
            password = password,
            authorizedKeys = prefs.getString("sshd_auth_keys", "") ?: "",
            autoStart = prefs.getBoolean("sshd_autostart", true)
        )
    }

    /** Generates a fresh per-install secret and persists it encrypted. */
    private fun rotateSshdPassword(): String {
        val generated = SshdCredentials.generatePassword()
        prefs.edit().putString("sshd_pass", CredentialCipher.encrypt(generated)).apply()
        return generated
    }

    fun saveSshd(cfg: SshdServerConfig) {
        prefs.edit()
            .putBoolean("sshd_enabled", cfg.enabled)
            .putInt("sshd_port", cfg.port)
            .putString("sshd_user", cfg.username)
            .putString("sshd_pass", CredentialCipher.encrypt(cfg.password))
            .putString("sshd_auth_keys", cfg.authorizedKeys)
            .putBoolean("sshd_autostart", cfg.autoStart)
            .apply()
    }

    fun loadThemeId(): String = prefs.getString("ui_theme_id", "obsidian_night") ?: "obsidian_night"

    fun saveThemeId(themeId: String) {
        prefs.edit().putString("ui_theme_id", themeId).apply()
    }

    fun loadChatLayoutTheme(): String = prefs.getString("chat_layout_theme", "verbose") ?: "verbose"

    fun saveChatLayoutTheme(layoutId: String) {
        prefs.edit().putString("chat_layout_theme", layoutId).apply()
    }
}

package com.agentdroid.app.ssh

import java.security.SecureRandom

/**
 * Credential helpers for the embedded Dropbear SSHD.
 *
 * Older builds shipped the fixed password [LEGACY_DEFAULT_PASSWORD]. It is kept only so
 * [com.agentdroid.app.config.ConfigStore] can recognise and rotate such installs; it is
 * never used as a working default any more. New installs get a random password that is
 * generated once and stored encrypted with Android Keystore.
 */
object SshdCredentials {
    /** Fixed password used by builds up to v4.7.1; migration marker only. */
    const val LEGACY_DEFAULT_PASSWORD = "agentdroid"

    /** 57 unambiguous alphanumerics (no 0/O/1/l/I), ~5.83 bits of entropy per character (~117 bits for 20 chars). */
    private const val ALPHABET =
        "abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"

    private val random = SecureRandom()

    fun generatePassword(length: Int = 20): String {
        require(length >= 12) { "SSHD password must be at least 12 characters" }
        val out = StringBuilder(length)
        repeat(length) { out.append(ALPHABET[random.nextInt(ALPHABET.length)]) }
        return out.toString()
    }

    fun isLegacyDefault(password: String): Boolean = password == LEGACY_DEFAULT_PASSWORD
}

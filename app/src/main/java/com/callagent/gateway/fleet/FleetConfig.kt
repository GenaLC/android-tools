package com.callagent.gateway.fleet

import java.security.SecureRandom

/**
 * How the device reaches the panel, and how the panel knows it is talking to
 * the device it thinks it is.
 *
 * The secret is generated here and never leaves the phone except over TLS:
 * the panel stores only its hash.
 */
object FleetConfig {

    private val random = SecureRandom()

    /**
     * The panel's address.  A bare host means https — the panel is only ever
     * reachable over TLS, because the secret crosses this link.
     */
    fun normalizeServerUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val withScheme = if (trimmed.contains("://")) trimmed else "https://$trimmed"
        val scheme = withScheme.substringBefore("://").lowercase()
        if (scheme != "http" && scheme != "https") return null
        val host = withScheme.substringAfter("://").trim('/')
        if (host.isEmpty()) return null
        return "$scheme://$host"
    }

    /** The one-time code the administrator types into the phone. */
    fun isValidPairingCode(code: String): Boolean =
        code.trim().length == 6 && code.trim().all { it.isDigit() }

    /** The device's own secret: 128 bits, hex. */
    fun newDeviceSecret(): String = randomHex(16)

    private fun randomHex(bytes: Int): String {
        val out = ByteArray(bytes)
        random.nextBytes(out)
        return out.joinToString("") { "%02x".format(it) }
    }
}

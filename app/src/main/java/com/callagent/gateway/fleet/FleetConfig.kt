package com.callagent.gateway.fleet

import java.net.URI
import java.security.SecureRandom

/**
 * How the device reaches the panel, and how the panel knows it is talking to
 * the device it thinks it is.
 *
 * The secret is generated here and never leaves the phone except over the
 * link to the panel: with an https address it travels over TLS, while an
 * explicit http address is kept for a panel on the local network — there the
 * secret travels in the clear.
 */
object FleetConfig {

    private val random = SecureRandom()

    /**
     * The panel's address.  A bare host means https, because the secret
     * crosses this link.
     *
     * The address decides where the secret is sent, so it has to name a host
     * and nothing else: credentials, a path or a query are refused.
     */
    fun normalizeServerUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val withScheme = if (trimmed.contains("://")) trimmed else "https://$trimmed"
        val scheme = withScheme.substringBefore("://").lowercase()
        if (scheme != "http" && scheme != "https") return null
        val rest = withScheme.substringAfter("://").trim('/')
        if (rest.isEmpty()) return null
        val uri = try {
            URI("$scheme://$rest")
        } catch (e: Exception) {
            return null
        }
        if (uri.userInfo != null) return null
        val host = uri.host ?: return null
        if (host.isEmpty()) return null
        if (uri.path.isNotEmpty() && uri.path != "/") return null
        if (uri.query != null || uri.fragment != null) return null
        val port = if (uri.port >= 0) ":${uri.port}" else ""
        return "$scheme://$host$port"
    }

    /** The one-time code the administrator types into the phone. */
    fun isValidPairingCode(code: String): Boolean {
        val trimmed = code.trim()
        return trimmed.length == 6 && trimmed.all { it in '0'..'9' }
    }

    /** The device's own secret: 128 bits, hex. */
    fun newDeviceSecret(): String = randomHex(16)

    private fun randomHex(bytes: Int): String {
        val out = ByteArray(bytes)
        random.nextBytes(out)
        return out.joinToString("") { "%02x".format(it) }
    }
}

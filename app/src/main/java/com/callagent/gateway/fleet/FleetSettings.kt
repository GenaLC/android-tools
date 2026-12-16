package com.callagent.gateway.fleet

import android.content.Context

/**
 * Where the device keeps what it needs to talk to the panel.
 *
 * The secret lives here and nowhere else.  Losing it means pairing the device
 * again, which is the point: the panel can revoke a device by refusing it.
 */
class FleetSettings(
    val serverUrl: String,
    val deviceId: String,
    val deviceSecret: String,
    val deviceName: String,
    val enabled: Boolean
) {
    val paired: Boolean get() = deviceId.isNotEmpty() && deviceSecret.isNotEmpty()

    companion object {
        const val PREFS = "fleet"
        private const val KEY_URL = "server_url"
        private const val KEY_ID = "device_id"
        private const val KEY_SECRET = "device_secret"
        private const val KEY_NAME = "device_name"
        private const val KEY_ENABLED = "enabled"

        /** Both an address and a well-formed code are needed to pair. */
        fun isReady(serverUrl: String, pairingCode: String): Boolean =
            FleetConfig.normalizeServerUrl(serverUrl) != null &&
                FleetConfig.isValidPairingCode(pairingCode)

        fun load(context: Context): FleetSettings {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return FleetSettings(
                serverUrl = prefs.getString(KEY_URL, "").orEmpty(),
                deviceId = prefs.getString(KEY_ID, "").orEmpty(),
                deviceSecret = prefs.getString(KEY_SECRET, "").orEmpty(),
                deviceName = prefs.getString(KEY_NAME, "").orEmpty(),
                enabled = prefs.getBoolean(KEY_ENABLED, false)
            )
        }

        fun save(
            context: Context,
            serverUrl: String,
            deviceId: String,
            deviceSecret: String,
            deviceName: String,
            enabled: Boolean
        ) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_URL, serverUrl)
                .putString(KEY_ID, deviceId)
                .putString(KEY_SECRET, deviceSecret)
                .putString(KEY_NAME, deviceName)
                .putBoolean(KEY_ENABLED, enabled)
                .apply()
        }

        /** Forget the secret: the device has to be paired again. */
        fun clearSecret(context: Context) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .remove(KEY_SECRET)
                .apply()
        }
    }
}

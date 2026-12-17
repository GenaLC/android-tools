package com.callagent.gateway.fleet

import android.content.Context
import android.content.SharedPreferences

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

    /**
     * Whether the agent should be running for these settings.
     *
     * The switch has to be on, the address has to be there and the secret has
     * to be there: without the secret the agent has nothing to say to the
     * panel with — and without the secret on the disk the pairing was never
     * really done.
     */
    val agentWanted: Boolean
        get() = enabled && serverUrl.isNotBlank() && deviceSecret.isNotBlank()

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

        fun load(context: Context): FleetSettings =
            load(prefsOf(context))

        /** The settings as they are kept in [prefs]. */
        fun load(prefs: SharedPreferences): FleetSettings = FleetSettings(
            serverUrl = prefs.getString(KEY_URL, "").orEmpty(),
            deviceId = prefs.getString(KEY_ID, "").orEmpty(),
            deviceSecret = prefs.getString(KEY_SECRET, "").orEmpty(),
            deviceName = prefs.getString(KEY_NAME, "").orEmpty(),
            enabled = prefs.getBoolean(KEY_ENABLED, false)
        )

        /**
         * Write the settings down.
         *
         * The ordinary write is asynchronous: the values are in the memory at
         * once and reach the disk a moment later.  A pairing does not go
         * this way — it is written by [savePairing], which waits for the
         * disk.
         */
        fun save(
            context: Context,
            serverUrl: String,
            deviceId: String,
            deviceSecret: String,
            deviceName: String,
            enabled: Boolean
        ) {
            save(prefsOf(context), serverUrl, deviceId, deviceSecret, deviceName, enabled)
        }

        /** The settings as they are kept in [prefs]. */
        fun save(
            prefs: SharedPreferences,
            serverUrl: String,
            deviceId: String,
            deviceSecret: String,
            deviceName: String,
            enabled: Boolean
        ) {
            prefs.edit()
                .putString(KEY_URL, serverUrl)
                .putString(KEY_ID, deviceId)
                .putString(KEY_SECRET, deviceSecret)
                .putString(KEY_NAME, deviceName)
                .putBoolean(KEY_ENABLED, enabled)
                .apply()
        }

        /**
         * Write the pairing down, or take it back.
         *
         * A pairing is written to the disk before it is called a pairing:
         * the code is one-time, the panel has already given the secret away,
         * and a process that dies right after would leave the panel with a
         * line and the phone with nothing — and no way back without an
         * administrator.
         *
         * A refused write is not a pairing.  commit() puts the values into
         * the memory before it writes them to the disk, so after a refusal
         * the phone would look paired and would run an agent whose secret
         * is not on the disk.  The secret goes out again: the phone looks
         * "not paired", the agent stops, and the pairing is done anew.
         *
         * It answers whether the pairing went to the disk.
         */
        fun savePairing(
            context: Context,
            serverUrl: String,
            deviceId: String,
            deviceSecret: String,
            deviceName: String,
            enabled: Boolean
        ): Boolean = savePairing(
            prefsOf(context), serverUrl, deviceId, deviceSecret, deviceName, enabled
        )

        /** The pairing as it is kept in [prefs]. */
        fun savePairing(
            prefs: SharedPreferences,
            serverUrl: String,
            deviceId: String,
            deviceSecret: String,
            deviceName: String,
            enabled: Boolean
        ): Boolean {
            val written = prefs.edit()
                .putString(KEY_URL, serverUrl)
                .putString(KEY_ID, deviceId)
                .putString(KEY_SECRET, deviceSecret)
                .putString(KEY_NAME, deviceName)
                .putBoolean(KEY_ENABLED, enabled)
                .commit()
            if (!written) {
                clearSecret(prefs)
            }
            return written
        }

        /** Forget the secret: the device has to be paired again. */
        fun clearSecret(context: Context) {
            clearSecret(prefsOf(context))
        }

        /** Forget the secret in [prefs]. */
        fun clearSecret(prefs: SharedPreferences) {
            prefs.edit().remove(KEY_SECRET).apply()
        }

        private fun prefsOf(context: Context): SharedPreferences =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }
}

package com.callagent.gateway.fleet

import org.json.JSONArray
import org.json.JSONObject

/** What one SIM card of the device is doing right now. */
data class SimStatus(
    val slot: Int,
    val subscriptionId: Int,
    val carrierName: String,
    val number: String,
    val networkType: String,
    val dbm: Int?,
    val hasService: Boolean
)

/** Everything the panel shows on a device card. */
data class FleetStatus(
    val deviceId: String,
    val deviceName: String,
    val model: String,
    val androidRelease: String,
    val appVersion: String,
    val batteryPercent: Int,
    val charging: Boolean,
    val sims: List<SimStatus>,
    val sipRegistered: Boolean,
    val bridgeState: String,
    val onlineSinceMs: Long,
    val collectedAtMs: Long
)

/** The network generation a SIM is on, in words the panel shows. */
object FleetNetwork {

    fun name(networkType: Int): String = when (networkType) {
        android.telephony.TelephonyManager.NETWORK_TYPE_NR -> "5G"
        android.telephony.TelephonyManager.NETWORK_TYPE_LTE -> "LTE"
        android.telephony.TelephonyManager.NETWORK_TYPE_HSPAP,
        android.telephony.TelephonyManager.NETWORK_TYPE_HSPA,
        android.telephony.TelephonyManager.NETWORK_TYPE_HSDPA,
        android.telephony.TelephonyManager.NETWORK_TYPE_UMTS -> "HSPA"
        android.telephony.TelephonyManager.NETWORK_TYPE_GPRS,
        android.telephony.TelephonyManager.NETWORK_TYPE_EDGE -> "EDGE"
        android.telephony.TelephonyManager.NETWORK_TYPE_CDMA -> "CDMA"
        else -> "нет сети"
    }
}

/** The status as the panel reads it. */
object FleetStatusJson {

    /** Below this the signal is not usable for a call. */
    private const val WEAK_DBM = -100

    /** From here up the signal is good. */
    private const val GOOD_DBM = -85

    /** The word the card shows instead of a number. */
    fun signalLabel(dbm: Int?): String = when {
        dbm == null -> "нет сети"
        dbm < WEAK_DBM -> "слабо"
        dbm < GOOD_DBM -> "средне"
        else -> "хорошо"
    }

    fun toJson(s: FleetStatus): String {
        val sims = JSONArray()
        for (sim in s.sims) {
            sims.put(JSONObject().apply {
                put("slot", sim.slot)
                put("subscription_id", sim.subscriptionId)
                put("carrier", sim.carrierName)
                put("number", sim.number)
                put("network_type", sim.networkType)
                if (sim.dbm != null) put("dbm", sim.dbm) else put("dbm", JSONObject.NULL)
                put("label", signalLabel(sim.dbm))
                put("has_service", sim.hasService)
            })
        }
        return JSONObject().apply {
            put("device_id", s.deviceId)
            put("device_name", s.deviceName)
            put("model", s.model)
            put("android", s.androidRelease)
            put("app_version", s.appVersion)
            put("battery", s.batteryPercent)
            put("charging", s.charging)
            put("sims", sims)
            put("sip_registered", s.sipRegistered)
            put("bridge_state", s.bridgeState)
            put("online_since", s.onlineSinceMs)
            put("collected_at", s.collectedAtMs)
        }.toString()
    }
}

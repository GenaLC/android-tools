package com.callagent.gateway.fleet

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.telephony.CellInfo
import android.telephony.ServiceState
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import com.callagent.gateway.BuildConfig

/**
 * The phone's own readings, taken from the platform.
 *
 * Every call in here can fail: a permission is not granted, the radio is
 * off, the modem hands over nothing.  The collector answers with what it
 * knows and never throws -- it runs on the agent's background thread, and
 * a crash there kills the agent.
 */
class TelemetryCollector(private val context: Context) : TelemetrySource {

    /** The word a card shows when there is nothing to show. */
    private val noNetwork = "нет сети"

    override fun deviceId(): String = FleetSettings.load(context).deviceId

    override fun deviceName(): String = FleetSettings.load(context).deviceName

    override fun model(): String = Build.MODEL.orEmpty()

    override fun androidRelease(): String = Build.VERSION.RELEASE.orEmpty()

    override fun appVersion(): String = BuildConfig.VERSION_NAME

    /**
     * The battery in percent and whether it is charging.
     *
     * The percent comes from the battery manager, the charging flag from
     * the sticky battery broadcast -- that one carries the full status,
     * and a full battery counts as charging.  The two are read apart, so
     * that a refusal of one leaves the other standing.
     */
    override fun battery(): Pair<Int, Boolean> {
        val percent = try {
            val manager = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: 0
        } catch (e: Exception) {
            0
        }
        val charging = try {
            val status = context.registerReceiver(
                null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            )?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
        } catch (e: Exception) {
            false
        }
        return percent.coerceIn(0, 100) to charging
    }

    /**
     * Every SIM the platform reports as active, in slot order.
     *
     * A SIM that is in the phone but not registered on the network is
     * still listed: the card shows it as a line with no service, which is
     * what it is.
     */
    @SuppressLint("MissingPermission")
    override fun sims(): List<SimStatus> = try {
        val subscriptions = context.getSystemService(SubscriptionManager::class.java)
            ?.activeSubscriptionInfoList ?: emptyList()
        val cells = cells()
        subscriptions.map { simStatus(it, cells) }.sortedBy { it.slot }
    } catch (e: Exception) {
        emptyList()
    }

    /**
     * The network the SIM in [slot] is on, in the words the panel shows.
     *
     * A slot with no SIM, or a SIM without service, has no network to
     * name.
     */
    fun networkType(slot: Int): String {
        val subscription = subscriptionOf(slot) ?: return noNetwork
        return if (inService(subscription)) {
            FleetNetwork.name(networkTypeOf(subscription))
        } else {
            noNetwork
        }
    }

    /**
     * One SIM, read from the platform.
     */
    private fun simStatus(info: SubscriptionInfo, cells: List<CellInfo>): SimStatus {
        val subscriptionId = info.subscriptionId
        val service = inService(subscriptionId)
        return SimStatus(
            slot = info.simSlotIndex,
            subscriptionId = subscriptionId,
            carrierName = (info.carrierName ?: info.displayName ?: "").toString().trim(),
            number = numberOf(info),
            // No service means no network to name: the card must not claim
            // one.
            networkType = if (service) {
                FleetNetwork.name(networkTypeOf(subscriptionId))
            } else {
                noNetwork
            },
            // The reading follows the service.  A dBm without service is a
            // number the card would show as a signal that is not there.
            dbm = if (service) dbmOf(cells) else null,
            hasService = service
        )
    }

    /**
     * The phone number of the SIM, or an empty string when the platform
     * will not hand it over.
     *
     * Reading a number needs a permission the app asks for at runtime, and
     * the platform throws when it is missing.
     */
    private fun numberOf(info: SubscriptionInfo): String = try {
        info.number?.toString()?.trim().orEmpty()
    } catch (e: Exception) {
        ""
    }

    /**
     * Whether the subscription is registered on the network.
     *
     * ServiceState arrived in Android 8 (API 26) and the app runs on
     * Android 7 as well, so the class is only reached on a device that has
     * it, and only in a method of its own.  A state the platform will not
     * tell is no service: the card must not claim a signal it cannot
     * prove.
     */
    private fun inService(subscriptionId: Int): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        return stateOf(subscriptionId) == ServiceState.STATE_IN_SERVICE
    }

    /** The service state of the subscription, or null when it is unknown. */
    private fun stateOf(subscriptionId: Int): Int? = try {
        telephonyFor(subscriptionId)?.serviceState?.state
    } catch (e: Exception) {
        null
    }

    /**
     * The generation the data connection of the subscription runs on.
     */
    private fun networkTypeOf(subscriptionId: Int): Int = try {
        telephonyFor(subscriptionId)?.dataNetworkType ?: TelephonyManager.NETWORK_TYPE_UNKNOWN
    } catch (e: Exception) {
        TelephonyManager.NETWORK_TYPE_UNKNOWN
    }

    /**
     * The signal in dBm, or null when the platform has no reading.
     */
    private fun dbmOf(cells: List<CellInfo>): Int? {
        if (cells.isEmpty()) return null
        // The registered cell is the one the phone is actually on; the
        // others are neighbours, and their readings are not this SIM's
        // signal.
        val cell = cells.firstOrNull { it.isRegistered } ?: cells.first()
        return dbmOf(cell)
    }

    /**
     * The dBm of one cell, or null when the cell has no reading.
     *
     * The reading lives on the signal strength of the cell, not on the
     * cell itself: an LTE cell carries CellSignalStrengthLte, a UMTS one
     * CellSignalStrengthWcdma, a GSM one CellSignalStrengthGsm and a 5G
     * one CellSignalStrengthNr.  Reading it through the common base class
     * keeps the 5G class -- which arrived in Android 10 (API 29) -- out of
     * an app that runs on Android 7 as well.
     */
    private fun dbmOf(cell: CellInfo): Int? {
        val dbm = try {
            cell.cellSignalStrength?.dbm
        } catch (e: Exception) {
            null
        }
        // The platform says "no reading" as Integer.MAX_VALUE, which would
        // look like a very good signal on the card.  A number no radio can
        // produce is no reading.
        return if (dbm != null && dbm in -200..0) dbm else null
    }

    /**
     * The cells the modem sees.
     *
     * The list is the device's, not one SIM's.  TelephonyManager.getCellInfo(),
     * which answered for a single subscription, is not in the platform from
     * Android 10 (API 29) on -- the SDK carries only getAllCellInfo(), and
     * AOSP fills that one from the whole device: the call takes no
     * subscription id.  On a phone with two SIMs on the network both
     * registered cells are in the list, so the reading of one line can be
     * the cell of the other one.
     */
    private fun cells(): List<CellInfo> = try {
        context.getSystemService(TelephonyManager::class.java)?.allCellInfo ?: emptyList()
    } catch (e: Exception) {
        emptyList()
    }

    /** The subscription in [slot], or null when the slot holds no SIM. */
    private fun subscriptionOf(slot: Int): Int? = try {
        context.getSystemService(SubscriptionManager::class.java)
            ?.activeSubscriptionInfoList
            ?.firstOrNull { it.simSlotIndex == slot }
            ?.subscriptionId
    } catch (e: Exception) {
        null
    }

    /**
     * The telephony of one subscription, or null when the platform refuses
     * to open it.
     */
    private fun telephonyFor(subscriptionId: Int): TelephonyManager? = try {
        context.getSystemService(TelephonyManager::class.java)
            ?.createForSubscriptionId(subscriptionId)
    } catch (e: Exception) {
        null
    }
}

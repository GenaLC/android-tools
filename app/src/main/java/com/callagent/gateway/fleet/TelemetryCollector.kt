package com.callagent.gateway.fleet

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.telephony.CellInfo
import android.telephony.CellInfoCdma
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfoWcdma
import android.telephony.CellSignalStrength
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
 *
 * The catches are on Throwable, not on Exception: a method the platform
 * does not have raises NoSuchMethodError, and that is an Error -- it walks
 * straight through a catch of Exception and takes the agent with it.
 */
class TelemetryCollector(private val context: Context) : TelemetrySource {

    /** The word a card shows for a line that is not on a network. */
    private val noNetwork = "нет сети"

    /** The word a card shows for a generation the platform cannot name. */
    private val unknownNetwork = "—"

    override fun deviceId(): String = try {
        FleetSettings.load(context).deviceId
    } catch (e: Throwable) {
        ""
    }

    override fun deviceName(): String = try {
        FleetSettings.load(context).deviceName
    } catch (e: Throwable) {
        ""
    }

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
        } catch (e: Throwable) {
            0
        }
        val charging = try {
            val status = context.registerReceiver(
                null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            )?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
        } catch (e: Throwable) {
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
        val service = subscriptions.associate { it.subscriptionId to inService(it.subscriptionId) }
        // The cells are a binder call to the modem: they are asked for only
        // when a line is on the network and can use them.
        val cells = if (service.values.any { it }) cells() else emptyList()
        subscriptions.map { simStatus(it, service[it.subscriptionId] == true, cells) }
            .sortedBy { it.slot }
    } catch (e: Throwable) {
        emptyList()
    }

    /**
     * The network the SIM in [slot] is on, in the words the panel shows.
     *
     * A slot with no SIM, or a SIM without service, has no network to
     * name.
     */
    @SuppressLint("MissingPermission")
    fun networkType(slot: Int): String {
        val subscription = subscriptionOf(slot) ?: return noNetwork
        return generationOf(subscription, inService(subscription))
    }

    /**
     * One SIM, read from the platform.
     */
    private fun simStatus(info: SubscriptionInfo, service: Boolean, cells: List<CellInfo>): SimStatus {
        val subscriptionId = info.subscriptionId
        return SimStatus(
            slot = info.simSlotIndex,
            subscriptionId = subscriptionId,
            carrierName = (info.carrierName ?: info.displayName ?: "").toString().trim(),
            number = numberOf(info),
            networkType = generationOf(subscriptionId, service),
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
     * the platform throws when it is missing.  The accessor itself is
     * deprecated since Android 13 (API 33), where the number went behind
     * the role of the default SMS app -- it still answers for an app that
     * holds READ_PHONE_NUMBERS, which is what this one asks for.
     */
    @Suppress("DEPRECATION")
    private fun numberOf(info: SubscriptionInfo): String = try {
        info.number?.toString()?.trim().orEmpty()
    } catch (e: Throwable) {
        ""
    }

    /**
     * Whether the subscription is registered on the network.
     *
     * Android 8 (API 26) brought ServiceState, which says outright whether
     * the radio is in service.  Android 7 has nothing of the kind, so
     * there the operator of the network stands in for it.  A state the
     * platform will not tell is no service: the card must not claim a
     * signal it cannot prove.
     */
    private fun inService(subscriptionId: Int): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            stateOf(subscriptionId) == ServiceState.STATE_IN_SERVICE
        } else {
            operatorRegistered(subscriptionId)
        }

    /** The service state of the subscription, or null when it is unknown. */
    private fun stateOf(subscriptionId: Int): Int? = try {
        telephonyFor(subscriptionId)?.serviceState?.state
    } catch (e: Throwable) {
        null
    }

    /**
     * Whether the radio of the subscription is registered with an
     * operator, for the platforms that have no ServiceState yet.
     *
     * The operator is the MCCMNC of the network the radio is registered
     * with, and it is empty while the SIM is not registered.  The manager
     * is pinned to the subscription, so the answer is about this SIM
     * alone: TelephonyManager takes the phone id of its own subscription
     * when it asks the modem for the operator.
     */
    private fun operatorRegistered(subscriptionId: Int): Boolean = try {
        val telephony = telephonyFor(subscriptionId)
        !telephony?.networkOperator.isNullOrEmpty() ||
            !telephony?.networkOperatorName.isNullOrEmpty()
    } catch (e: Throwable) {
        false
    }

    /**
     * The generation the data connection of the subscription runs on.
     */
    private fun networkTypeOf(subscriptionId: Int): Int = try {
        telephonyFor(subscriptionId)?.dataNetworkType ?: TelephonyManager.NETWORK_TYPE_UNKNOWN
    } catch (e: Throwable) {
        TelephonyManager.NETWORK_TYPE_UNKNOWN
    }

    /**
     * The generation of the line, in the words the panel shows.
     *
     * A line without service has no network to name, and that is
     * «нет сети».  A line with service always gets a word: «нет сети»
     * would stand next to a live signal and contradict itself, so a
     * generation the platform cannot name -- a SIM that is registered for
     * voice with the mobile data off, say -- is «—», as the app's own
     * diagnostics show it.
     */
    private fun generationOf(subscriptionId: Int, service: Boolean): String {
        if (!service) return noNetwork
        val named = FleetNetwork.name(networkTypeOf(subscriptionId))
        return if (named == noNetwork) unknownNetwork else named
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
     * The reading is taken off the concrete class of the cell.  The
     * accessor on the base class only arrived in Android 11 (API 30): on
     * Android 8, 9 and 10 the call raises NoSuchMethodError, and that is
     * an Error -- it would walk straight through a catch of Exception and
     * kill the agent.  The classes below have carried their own accessor
     * since Android 4.2 (API 17), and the 5G one since Android 10 (API
     * 29) -- which is why the test for it sits behind a version check: an
     * `is` test resolves the class before any guard inside the branch
     * could run.
     *
     * The dBm itself is read through the common base class of the signal
     * strengths, which has carried getDbm() since API 17.
     */
    private fun dbmOf(cell: CellInfo): Int? {
        val strength: CellSignalStrength? = try {
            when {
                cell is CellInfoLte -> cell.cellSignalStrength
                cell is CellInfoGsm -> cell.cellSignalStrength
                cell is CellInfoWcdma -> cell.cellSignalStrength
                cell is CellInfoCdma -> cell.cellSignalStrength
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && cell is CellInfoNr ->
                    cell.cellSignalStrength
                else -> null
            }
        } catch (e: Throwable) {
            null
        }
        val dbm = try {
            strength?.dbm
        } catch (e: Throwable) {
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
    } catch (e: Throwable) {
        emptyList()
    }

    /** The subscription in [slot], or null when the slot holds no SIM. */
    private fun subscriptionOf(slot: Int): Int? = try {
        context.getSystemService(SubscriptionManager::class.java)
            ?.activeSubscriptionInfoList
            ?.firstOrNull { it.simSlotIndex == slot }
            ?.subscriptionId
    } catch (e: Throwable) {
        null
    }

    /**
     * The telephony of one subscription, or null when the platform refuses
     * to open it.
     */
    private fun telephonyFor(subscriptionId: Int): TelephonyManager? = try {
        context.getSystemService(TelephonyManager::class.java)
            ?.createForSubscriptionId(subscriptionId)
    } catch (e: Throwable) {
        null
    }
}

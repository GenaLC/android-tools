package com.callagent.gateway.fleet

/**
 * What the agent is allowed to ask of the phone.
 *
 * The agent holds no Context and no radio of its own: everything it needs
 * from the device it asks for here, through the gateway service, which is
 * where the SMS outbox and the GSM call manager live.
 *
 * Every method here can fail — the modem is busy, the store is unreadable,
 * a platform method is missing on this release — and the agent calls them
 * defensively: a failure is reported to the panel, never thrown at it.
 */
interface FleetHost {
    /** Whether the SIP client holds a registration right now. */
    fun sipRegistered(): Boolean

    /** The bridge state, as the panel shows it ("IDLE", "BRIDGED", ...). */
    fun bridgeStateName(): String

    /** When the gateway came online, in millis since the epoch. */
    fun onlineSinceMs(): Long

    /** The call log, newest first, as ready-made JSON strings. */
    fun journal(limit: Int): List<String>

    /** Send a message; answers with the id of the queued message. */
    fun sendSms(to: String, text: String): String

    /** Run a USSD code; answers with what the operator said. */
    fun sendUssd(code: String): String
}

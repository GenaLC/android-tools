package com.callagent.gateway.fleet

/**
 * What a USSD request came back with.
 *
 * The operator's answer and the refusal of the request are two different
 * things, and the panel has to be able to tell them apart: a refusal that
 * looks like an answer is a phone that did nothing but says it did.
 */
sealed class UssdOutcome {

    /** The operator answered. */
    data class Answer(val text: String) : UssdOutcome()

    /** The request did not get through, or nobody answered in time. */
    data class Failed(val reason: String) : UssdOutcome()
}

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

    /** Run a USSD code; answers with what the operator said, or why not. */
    fun sendUssd(code: String): UssdOutcome
}

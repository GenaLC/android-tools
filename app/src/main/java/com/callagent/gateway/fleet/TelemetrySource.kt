package com.callagent.gateway.fleet

/**
 * Everything the panel needs to know about the phone — without an Android
 * Context.
 *
 * The agent depends on this interface, not on the platform: the agent can
 * then be tested on a plain JVM, and it never holds a Context it could
 * misuse.
 */
interface TelemetrySource {
    fun deviceId(): String
    fun deviceName(): String
    fun model(): String
    fun androidRelease(): String
    fun appVersion(): String
    fun battery(): Pair<Int, Boolean>       // percent, charging
    fun sims(): List<SimStatus>
}

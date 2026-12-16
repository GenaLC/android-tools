package com.callagent.gateway.fleet

import android.util.Log
import org.json.JSONObject

/**
 * The device's half of the panel connection.
 *
 * It runs on its own thread and shares nothing with the SIP client except
 * the host interface, which it calls defensively: an exception — or an Error,
 * such as the NoSuchMethodError a platform method that vanished throws — is
 * caught here, logged, and the agent carries on.  A panel that asks for
 * something impossible must not be able to take the gateway down.
 *
 * There is no Context in here on purpose: the agent learns about the phone
 * through [TelemetrySource] and can therefore be tested on a plain JVM.
 */
class FleetAgent(
    private val telemetry: TelemetrySource,
    private val host: FleetHost,
    private val client: FleetClient?
) {

    @Volatile private var started = false
    @Volatile private var worker: Thread? = null
    @Volatile private var connected = false

    /** True from start() until stop(): the agent is meant to be alive. */
    val running: Boolean get() = started

    companion object {
        private const val TAG = "FleetAgent"

        /** How often the device reports what it is doing. */
        private const val STATUS_INTERVAL_MS = 30_000L

        /** How long to wait for a command before looking around again. */
        private const val POLL_TIMEOUT_MS = 25_000

        /**
         * The panel's answer to a journal command.  The entries are already
         * JSON objects; they go into an array, so an empty journal is `[]`
         * and never a broken document.
         */
        internal fun journalResult(entries: List<String>): String =
            """{"ok":true,"entries":[${entries.joinToString(",")}]}"""

        /** For tests: an agent with no network. */
        fun withoutNetwork(telemetry: TelemetrySource, host: FleetHost) =
            FleetAgent(telemetry, host, null)
    }

    fun start() {
        if (started) return
        started = true
        worker = Thread({ loop() }, "fleet-agent").apply { isDaemon = true; start() }
    }

    fun stop() {
        started = false
        worker?.interrupt()
        worker = null
        connected = false
    }

    fun statusLine(): String = when {
        !running -> "Off"
        connected -> "Connected"
        else -> "Waiting for the panel"
    }

    /** One pass of the loop, exposed so a test can drive it. */
    fun tick() {
        if (!started) return
        val link = client
        if (link == null) {
            connected = false
            return
        }
        try {
            sendStatus()
            connected = true
        } catch (e: Throwable) {
            Log.w(TAG, "status failed: ${e.message}")
            connected = false
        }
    }

    private fun loop() {
        while (!Thread.currentThread().isInterrupted) {
            try {
                tick()
                val command = client?.pollCommand(POLL_TIMEOUT_MS)
                if (command != null) handle(command)
                Thread.sleep(STATUS_INTERVAL_MS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (e: Throwable) {
                Log.w(TAG, "agent pass failed: ${e.message}")
                try { Thread.sleep(5_000) } catch (i: InterruptedException) { return }
            }
        }
    }

    private fun sendStatus() {
        val (percent, charging) = telemetry.battery()
        val status = FleetStatus(
            deviceId = telemetry.deviceId(),
            deviceName = telemetry.deviceName(),
            model = telemetry.model(),
            androidRelease = telemetry.androidRelease(),
            appVersion = telemetry.appVersion(),
            batteryPercent = percent,
            charging = charging,
            sims = telemetry.sims(),
            sipRegistered = host.sipRegistered(),
            bridgeState = host.bridgeStateName(),
            onlineSinceMs = host.onlineSinceMs(),
            collectedAtMs = System.currentTimeMillis()
        )
        client?.postStatus(FleetStatusJson.toJson(status))
    }

    /** Run one command; a failure is reported, never thrown. */
    fun handle(commandJson: String) {
        // A command polled just before stop() must not run after it: the
        // long-poll sits in a socket read that interrupt() cannot abort, so
        // the worker can still come back holding a command.
        if (!started) return
        try {
            val obj = JSONObject(commandJson)
            val name = obj.optString("command")
            // The panel sends the arguments as a JSON object, not as a string.
            val args = obj.optJSONObject("args")?.toString() ?: "{}"
            when (val parsed = CommandRouter.parse(name, args)) {
                is Parsed.Ok -> run(parsed.command)
                is Parsed.Err -> client?.postResult(
                    """{"ok":false,"error":${JSONObject.quote(parsed.reason)}}"""
                )
            }
        } catch (e: Throwable) {
            Log.w(TAG, "command failed: ${e.message}")
        }
    }

    private fun run(command: FleetCommand) {
        when (command) {
            is FleetCommand.SendSms -> {
                val id = host.sendSms(command.to, command.text)
                client?.postResult("""{"ok":true,"id":${JSONObject.quote(id)}}""")
            }
            is FleetCommand.Ussd -> {
                val response = host.sendUssd(command.code)
                client?.postResult("""{"ok":true,"response":${JSONObject.quote(response)}}""")
            }
            is FleetCommand.Journal -> {
                val entries = host.journal(command.limit)
                client?.postResult(journalResult(entries))
            }
            else -> client?.postResult("""{"ok":true}""")
        }
    }
}

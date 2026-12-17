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
    private val client: FleetClient?,
    private val clock: AgentClock = SystemAgentClock()
) {

    @Volatile private var started = false
    @Volatile private var worker: Thread? = null
    @Volatile private var connected = false

    /** True from start() until stop(): the agent is meant to be alive. */
    val running: Boolean get() = started

    companion object {
        private const val TAG = "FleetAgent"

        /**
         * How often the device reports what it is doing.
         *
         * It is the period between two reports, counted on the clock and not
         * on the turns of the loop: a report goes out every thirty seconds
         * whether the loop was busy with a command or not.
         */
        private const val STATUS_INTERVAL_MS = 30_000L

        /**
         * How long a poll may wait for a command before it gives the panel
         * back and asks again.
         */
        private const val POLL_TIMEOUT_MS = 25_000

        /**
         * The shortest a poll may be.
         *
         * The client divides the timeout by a thousand and cuts it off, so a
         * timeout under a second would reach the panel as zero.
         */
        private const val MIN_POLL_TIMEOUT_MS = 1_000

        /**
         * The shortest pause between two polls.
         *
         * A poll that comes back at once means the panel refused it, or the
         * connection broke.  The agent waits a second before it asks again,
         * so a broken panel cannot spin the loop.
         */
        private const val MIN_POLL_GAP_MS = 1_000L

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
        markRunning()
        worker = Thread({ runLoop { !Thread.currentThread().isInterrupted } }, "fleet-agent")
            .apply { isDaemon = true; start() }
    }

    fun stop() {
        started = false
        worker?.interrupt()
        worker = null
        connected = false
    }

    /**
     * Put the agent into the running state without a thread behind it.
     *
     * [start] does this before it puts the loop on a thread.  A test that
     * drives the loop itself calls it, so the agent answers as it would when
     * it runs for real.
     */
    internal fun markRunning() {
        started = true
    }

    fun statusLine(): String = when {
        !running -> "Off"
        connected -> "Connected"
        else -> "Waiting for the panel"
    }

    /** One report, exposed so a test can drive it. */
    fun tick() {
        if (!started) return
        val link = client
        if (link == null) {
            connected = false
            return
        }
        connected = try {
            sendStatus()
        } catch (e: Throwable) {
            Log.w(TAG, "status failed: ${e.message}")
            false
        }
    }

    /**
     * The agent's loop.
     *
     * Two things run in it, and each of them keeps its own pace.  The
     * report goes out every [STATUS_INTERVAL_MS] by the clock, whether the
     * loop was busy with a command or not.  The poll asks the panel for a
     * command as long as there is time for it, and a command that came is
     * handled at once — the next poll follows right after it, because the
     * panel may have more.
     *
     * The poll never outlasts the next report: it waits for the time that is
     * left, so a report is never late because a poll was slow.
     *
     * [keepGoing] says when the loop is over: the thread [start] creates runs
     * it until it is interrupted, and a test runs it with a fake clock and a
     * rule of its own, so the timings of the loop can be checked without
     * waiting for them.
     */
    internal fun runLoop(keepGoing: () -> Boolean) {
        var nextStatusAt = 0L
        while (keepGoing()) {
            try {
                if (clock.nowMs() >= nextStatusAt) {
                    tick()
                    nextStatusAt = clock.nowMs() + STATUS_INTERVAL_MS
                }
                val left = nextStatusAt - clock.nowMs()
                val timeout = minOf(POLL_TIMEOUT_MS.toLong(), left)
                    .coerceAtLeast(MIN_POLL_TIMEOUT_MS.toLong())
                    .toInt()
                val askedAt = clock.nowMs()
                val command = client?.pollCommand(timeout)
                val waited = clock.nowMs() - askedAt
                if (command != null) {
                    handle(command)
                } else if (waited < MIN_POLL_GAP_MS) {
                    // The poll came back at once: the panel refused it, or
                    // the connection broke.  A second of quiet keeps the
                    // loop from spinning on a broken panel.
                    //
                    // The wait is capped: a clock that was set back while
                    // the agent was waiting would otherwise hold it for as
                    // long as the clock was off — an hour, for an hour that
                    // was corrected.
                    val pause = (MIN_POLL_GAP_MS - waited).coerceIn(0L, MIN_POLL_GAP_MS)
                    clock.sleep(pause)
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return
            } catch (e: Throwable) {
                Log.w(TAG, "agent pass failed: ${e.message}")
                try {
                    clock.sleep(5_000)
                } catch (i: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return
                }
            }
        }
    }

    /**
     * Send the report; answers whether the panel took it.
     *
     * The answer is the truth about the connection: a panel that refused
     * the report does not have this phone, and the status line must not say
     * otherwise.
     */
    private fun sendStatus(): Boolean {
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
        return client?.postStatus(FleetStatusJson.toJson(status)) ?: false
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
            // The command failed on the phone.  The panel waits ten seconds
            // for the answer and calls the phone silent when it does not
            // come, so the failure has to be told: an administrator who
            // repeats the command must not send the message twice.
            Log.w(TAG, "command failed: ${e.message}")
            client?.postResult(
                """{"ok":false,"error":${JSONObject.quote(reasonOf(e))}}"""
            )
        }
    }

    /**
     * Why a command failed, in words the panel can show.
     *
     * The message of the failure is the best of it there is — but it may be
     * empty, and a reason that says nothing is no reason at all.
     */
    private fun reasonOf(e: Throwable): String {
        val message = e.message?.trim()
        return if (!message.isNullOrEmpty()) {
            message
        } else {
            "the command failed (${e.javaClass.simpleName})"
        }
    }

    private fun run(command: FleetCommand) {
        when (command) {
            is FleetCommand.SendSms -> {
                val id = host.sendSms(command.to, command.text)
                client?.postResult("""{"ok":true,"id":${JSONObject.quote(id)}}""")
            }
            is FleetCommand.Ussd -> {
                // The answer of the operator and the refusal of the request
                // are two different things, and the panel has to be able to
                // tell them apart.
                when (val outcome = host.sendUssd(command.code)) {
                    is UssdOutcome.Answer -> client?.postResult(
                        """{"ok":true,"response":${JSONObject.quote(outcome.text)}}"""
                    )
                    is UssdOutcome.Failed -> client?.postResult(
                        """{"ok":false,"error":${JSONObject.quote(outcome.reason)}}"""
                    )
                }
            }
            is FleetCommand.Journal -> {
                val entries = host.journal(command.limit)
                client?.postResult(journalResult(entries))
            }
            // Everything stage 1 does not carry out is refused, and refused
            // out loud: a command that was not done must not be reported as
            // done, or the journal of the line grows an event that never
            // happened.
            else -> client?.postResult(
                """{"ok":false,"error":"not implemented in stage 1"}"""
            )
        }
    }
}

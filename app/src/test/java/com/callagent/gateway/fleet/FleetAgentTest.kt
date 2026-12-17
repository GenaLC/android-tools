package com.callagent.gateway.fleet

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FleetAgentTest {

    /** A telemetry source that fails every call the agent might make. */
    private class BrokenTelemetry : TelemetrySource {
        override fun deviceId(): String = throw RuntimeException("device is down")
        override fun deviceName(): String = throw RuntimeException("device is down")
        override fun model(): String = throw RuntimeException("device is down")
        override fun androidRelease(): String = throw RuntimeException("device is down")
        override fun appVersion(): String = throw RuntimeException("device is down")
        override fun battery(): Pair<Int, Boolean> = throw RuntimeException("device is down")
        override fun sims(): List<SimStatus> = throw RuntimeException("device is down")
    }

    /** A telemetry source of a healthy, quiet phone. */
    private class QuietTelemetry : TelemetrySource {
        override fun deviceId(): String = "gw-test"
        override fun deviceName(): String = "Test phone"
        override fun model(): String = "Pixel 4a"
        override fun androidRelease(): String = "13"
        override fun appVersion(): String = "1.4.29"
        override fun battery(): Pair<Int, Boolean> = 80 to false
        override fun sims(): List<SimStatus> = emptyList()
    }

    /** A host that fails every call the agent might make. */
    private class BrokenHost : FleetHost {
        override fun sipRegistered(): Boolean = throw RuntimeException("host is down")
        override fun bridgeStateName(): String = throw RuntimeException("host is down")
        override fun onlineSinceMs(): Long = throw RuntimeException("host is down")
        override fun journal(limit: Int): List<String> = throw RuntimeException("host is down")
        override fun sendSms(to: String, text: String): String = throw RuntimeException("host is down")
        override fun sendUssd(code: String): UssdOutcome =
            throw RuntimeException("host is down")
    }

    /** A host that fails the way the platform does: with an Error, not an
     *  Exception — a method that vanished on an older release throws
     *  NoSuchMethodError, and catch (e: Exception) does not contain it. */
    private class ErrorHost : FleetHost {
        override fun sipRegistered(): Boolean = throw NoSuchMethodError("platform method is gone")
        override fun bridgeStateName(): String = throw NoSuchMethodError("platform method is gone")
        override fun onlineSinceMs(): Long = throw NoSuchMethodError("platform method is gone")
        override fun journal(limit: Int): List<String> = throw NoSuchMethodError("platform method is gone")
        override fun sendSms(to: String, text: String): String = throw NoSuchMethodError("platform method is gone")
        override fun sendUssd(code: String): UssdOutcome =
            throw NoSuchMethodError("platform method is gone")
    }

    @Test
    fun `a failing host does not stop the agent`() {
        val agent = FleetAgent.withoutNetwork(BrokenTelemetry(), BrokenHost())
        agent.start()
        agent.tick()
        assertTrue(agent.running)
        agent.stop()
    }

    @Test
    fun `the agent says when it is not connected`() {
        val agent = FleetAgent.withoutNetwork(BrokenTelemetry(), BrokenHost())
        assertEquals("Off", agent.statusLine())
        agent.start()
        agent.tick()
        assertEquals("Waiting for the panel", agent.statusLine())
        agent.stop()
    }

    @Test
    fun `stopping the agent is final`() {
        val agent = FleetAgent.withoutNetwork(BrokenTelemetry(), BrokenHost())
        agent.start()
        agent.stop()
        agent.tick()
        assertTrue(!agent.running)
    }

    @Test
    fun `a failing host cannot take the agent down`() {
        val agent = FleetAgent.withoutNetwork(BrokenTelemetry(), BrokenHost())
        agent.start()
        // send_sms is the command the agent hands to the host, and the host
        // throws: handle() has to swallow it, so nothing escapes and the
        // agent stays alive.
        agent.handle("""{"command":"send_sms","args":{"to":"+79001234567","text":"hi"}}""")
        assertTrue(agent.running)
        agent.stop()
    }

    @Test
    fun `an Error in the host cannot take the agent down`() {
        val agent = FleetAgent.withoutNetwork(BrokenTelemetry(), ErrorHost())
        agent.start()
        // The platform fails with an Error, not an Exception: a method that
        // vanished on this release throws NoSuchMethodError.
        agent.handle("""{"command":"send_sms","args":{"to":"+79001234567","text":"hi"}}""")
        assertTrue(agent.running)
        agent.stop()
    }

    /** A host that records what the agent asked it to do. */
    private class CountingHost : FleetHost {
        var sendSmsCalls = 0
        override fun sipRegistered(): Boolean = false
        override fun bridgeStateName(): String = "IDLE"
        override fun onlineSinceMs(): Long = 0L
        override fun journal(limit: Int): List<String> = emptyList()
        override fun sendSms(to: String, text: String): String {
            sendSmsCalls++
            return "id"
        }
        override fun sendUssd(code: String): UssdOutcome = UssdOutcome.Answer("")
    }

    @Test
    fun `a command that arrives after stop is not executed`() {
        // The long-poll sits in a socket read that interrupt() cannot abort,
        // so the worker can still come back holding a command after stop().
        val host = CountingHost()
        val agent = FleetAgent.withoutNetwork(BrokenTelemetry(), host)
        agent.start()
        agent.stop()
        agent.handle("""{"command":"send_sms","args":{"to":"+79001234567","text":"hi"}}""")
        assertEquals(0, host.sendSmsCalls)
    }

    @Test
    fun `the journal result is a JSON array`() {
        val json = FleetAgent.journalResult(listOf("""{"n":"1"}""", """{"n":"2"}"""))
        assertEquals(2, JSONObject(json).getJSONArray("entries").length())
        val empty = FleetAgent.journalResult(emptyList())
        assertEquals(0, JSONObject(empty).getJSONArray("entries").length())
    }

    // ── The loop: the report on time, the poll without a pause ──

    /**
     * A clock that moves only when it is told to.
     *
     * The loop asks it for the time and waits on it, so a whole minute of
     * the agent's life passes in the time it takes to read a test.
     */
    private class FakeClock : AgentClock {
        var now = 0L

        /** Every wait the agent did, in millis. */
        val sleeps = mutableListOf<Long>()

        override fun nowMs(): Long = now

        override fun sleep(ms: Long) {
            sleeps += ms
            now += ms
        }
    }

    /** A command that waits in the panel's queue for its turn. */
    private class Queued(val atMs: Long, val command: String)

    /**
     * The panel, faked.
     *
     * A poll waits for the next command, the way the panel's long poll
     * waits, and comes back empty when there is none.  A broken panel
     * answers at once, the way a refusal or a dropped connection does.
     */
    private class FakePanel(
        private val clock: FakeClock,
        private val waiting: MutableList<Queued> = mutableListOf()
    ) : FleetClient("http://127.0.0.1:1", "gw-test", "secret") {

        /** Every answer the agent sent to the panel. */
        val results = mutableListOf<String>()

        /** The moments the agent reported, in millis of the fake clock. */
        val statusTimes = mutableListOf<Long>()

        /** The moments the agent asked the panel for a command. */
        val pollTimes = mutableListOf<Long>()

        /** Whether the panel takes the report. */
        var statusAccepted = true

        /** Whether every poll comes back empty at once. */
        var broken = false

        /** How far the clock of the phone is set back during the first poll. */
        var clockJumpBackMs = 0L

        fun queueCommand(atMs: Long, command: String) {
            waiting += Queued(atMs, command)
        }

        override fun pollCommand(timeoutMs: Int): String? {
            pollTimes += clock.now
            if (broken) {
                jumpClockBack()
                return null
            }
            val next = waiting.firstOrNull()
            if (next != null && next.atMs <= clock.now + timeoutMs) {
                clock.now = maxOf(clock.now, next.atMs)
                waiting.removeAt(0)
                return next.command
            }
            clock.now += timeoutMs
            jumpClockBack()
            return null
        }

        /** The clock of the phone is set back while the agent is waiting. */
        private fun jumpClockBack() {
            if (clockJumpBackMs <= 0) return
            clock.now -= clockJumpBackMs
            clockJumpBackMs = 0
        }

        override fun postStatus(json: String): Boolean {
            statusTimes += clock.now
            return statusAccepted
        }

        override fun postResult(json: String): Boolean {
            results += json
            return true
        }
    }

    /** A host that records what it was asked to do, and when. */
    private class RecordingHost(private val clock: FakeClock) : FleetHost {
        val smsTimes = mutableListOf<Long>()
        override fun sipRegistered(): Boolean = true
        override fun bridgeStateName(): String = "IDLE"
        override fun onlineSinceMs(): Long = 0L
        override fun journal(limit: Int): List<String> = emptyList()
        override fun sendSms(to: String, text: String): String {
            smsTimes += clock.now
            return "sms-1"
        }
        override fun sendUssd(code: String): UssdOutcome = UssdOutcome.Answer("42")
    }

    /** A host whose radio is broken. */
    private class ThrowingHost : FleetHost {
        override fun sipRegistered(): Boolean = false
        override fun bridgeStateName(): String = "IDLE"
        override fun onlineSinceMs(): Long = 0L
        override fun journal(limit: Int): List<String> = emptyList()
        override fun sendSms(to: String, text: String): String =
            throw RuntimeException("the modem is busy")
        override fun sendUssd(code: String): UssdOutcome =
            throw RuntimeException("the modem is busy")
    }

    /** A host that answers a USSD code the way it was told to. */
    private class UssdHost(private val outcome: UssdOutcome) : FleetHost {
        override fun sipRegistered(): Boolean = false
        override fun bridgeStateName(): String = "IDLE"
        override fun onlineSinceMs(): Long = 0L
        override fun journal(limit: Int): List<String> = emptyList()
        override fun sendSms(to: String, text: String): String = "sms-1"
        override fun sendUssd(code: String): UssdOutcome = outcome
    }

    private fun agent(clock: FakeClock, panel: FakePanel, host: FleetHost) =
        FleetAgent(QuietTelemetry(), host, panel, clock)

    private fun smsCommand(text: String) =
        """{"command":"send_sms","args":{"to":"+79001234567","text":"$text"}}"""

    @Test
    fun `the report goes out every thirty seconds while the poll goes on`() {
        val clock = FakeClock()
        val panel = FakePanel(clock)
        val agent = agent(clock, panel, RecordingHost(clock))
        agent.markRunning()
        // Ninety seconds of the agent's own time.
        agent.runLoop { clock.now < 90_000 }
        assertEquals(listOf(0L, 30_000L, 60_000L), panel.statusTimes)
    }

    @Test
    fun `a command that arrives during the poll is handled at once`() {
        val clock = FakeClock()
        val panel = FakePanel(clock)
        val host = RecordingHost(clock)
        // The command arrives while the agent is waiting for the panel.
        panel.queueCommand(26_000, smsCommand("hi"))
        val agent = agent(clock, panel, host)
        agent.markRunning()
        agent.runLoop { clock.now < 60_000 }
        assertEquals(listOf(26_000L), host.smsTimes)
    }

    @Test
    fun `three commands in a row are handled without a pause between them`() {
        val clock = FakeClock()
        val panel = FakePanel(clock)
        val host = RecordingHost(clock)
        panel.queueCommand(5_000, smsCommand("one"))
        panel.queueCommand(6_000, smsCommand("two"))
        panel.queueCommand(7_000, smsCommand("three"))
        val agent = agent(clock, panel, host)
        agent.markRunning()
        agent.runLoop { clock.now < 30_000 }
        assertEquals(listOf(5_000L, 6_000L, 7_000L), host.smsTimes)
    }

    @Test
    fun `a panel that fails every poll does not spin the loop`() {
        val clock = FakeClock()
        val panel = FakePanel(clock)
        panel.broken = true
        val agent = agent(clock, panel, RecordingHost(clock))
        agent.markRunning()
        agent.runLoop { clock.now < 10_000 }
        // The agent keeps asking the panel for a command ...
        assertTrue(
            "the panel was polled ${panel.pollTimes.size} times in ten seconds",
            panel.pollTimes.size >= 5
        )
        // ... but never twice inside the same second.
        panel.pollTimes.zipWithNext { earlier, later ->
            assertTrue("two polls ${later - earlier} ms apart", later - earlier >= 1_000)
        }
    }

    @Test
    fun `a clock that is set back does not hold the agent for an hour`() {
        val clock = FakeClock()
        val panel = FakePanel(clock)
        panel.broken = true
        // The clock of the phone is set back an hour while the agent waits
        // for the panel.
        panel.clockJumpBackMs = 3_600_000
        val agent = agent(clock, panel, RecordingHost(clock))
        agent.markRunning()
        agent.runLoop { clock.now < 10_000 }
        // The wait between two polls is a second — and not an hour, however
        // far the clock was set back.
        clock.sleeps.forEach { pause ->
            assertTrue("the agent waited ${pause} ms", pause <= 1_000)
        }
        // The agent keeps asking the panel all the same.
        assertTrue(
            "the panel was polled ${panel.pollTimes.size} times",
            panel.pollTimes.size >= 5
        )
    }

    // ── What the agent tells the panel ──

    @Test
    fun `a failure on the phone is reported to the panel`() {
        val clock = FakeClock()
        val panel = FakePanel(clock)
        val agent = agent(clock, panel, ThrowingHost())
        agent.markRunning()
        agent.handle(smsCommand("hi"))
        assertEquals(1, panel.results.size)
        val result = JSONObject(panel.results[0])
        assertFalse(result.getBoolean("ok"))
        assertTrue(result.getString("error").isNotEmpty())
        assertTrue(agent.running)
    }

    @Test
    fun `a command that stage one does not carry out is refused`() {
        val clock = FakeClock()
        val panel = FakePanel(clock)
        val agent = agent(clock, panel, RecordingHost(clock))
        agent.markRunning()
        agent.handle("""{"command":"listen_start","args":{}}""")
        assertEquals(1, panel.results.size)
        val result = JSONObject(panel.results[0])
        assertFalse(result.getBoolean("ok"))
        assertEquals("not implemented in stage 1", result.getString("error"))
    }

    @Test
    fun `the answer of the operator is a success`() {
        val clock = FakeClock()
        val panel = FakePanel(clock)
        val agent = agent(clock, panel, UssdHost(UssdOutcome.Answer("Your balance is 100")))
        agent.markRunning()
        agent.handle("""{"command":"ussd","args":{"code":"*100#"}}""")
        assertEquals(1, panel.results.size)
        val result = JSONObject(panel.results[0])
        assertTrue(result.getBoolean("ok"))
        assertEquals("Your balance is 100", result.getString("response"))
    }

    @Test
    fun `a refused ussd is a failure`() {
        val clock = FakeClock()
        val panel = FakePanel(clock)
        val agent = agent(clock, panel, UssdHost(UssdOutcome.Failed("a code starts with * or #")))
        agent.markRunning()
        agent.handle("""{"command":"ussd","args":{"code":"100#"}}""")
        assertEquals(1, panel.results.size)
        val result = JSONObject(panel.results[0])
        assertFalse(result.getBoolean("ok"))
        assertEquals("a code starts with * or #", result.getString("error"))
    }

    @Test
    fun `a panel that refuses the report is not connected`() {
        val clock = FakeClock()
        val panel = FakePanel(clock)
        panel.statusAccepted = false
        val agent = agent(clock, panel, RecordingHost(clock))
        agent.markRunning()
        agent.tick()
        assertEquals("Waiting for the panel", agent.statusLine())
    }
}

package com.callagent.gateway.fleet

import org.json.JSONObject
import org.junit.Assert.assertEquals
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

    /** A host that fails every call the agent might make. */
    private class BrokenHost : FleetHost {
        override fun sipRegistered(): Boolean = throw RuntimeException("host is down")
        override fun bridgeStateName(): String = throw RuntimeException("host is down")
        override fun onlineSinceMs(): Long = throw RuntimeException("host is down")
        override fun journal(limit: Int): List<String> = throw RuntimeException("host is down")
        override fun sendSms(to: String, text: String): String = throw RuntimeException("host is down")
        override fun sendUssd(code: String): String = throw RuntimeException("host is down")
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
        override fun sendUssd(code: String): String = throw NoSuchMethodError("platform method is gone")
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
        override fun sendUssd(code: String): String = ""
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
}

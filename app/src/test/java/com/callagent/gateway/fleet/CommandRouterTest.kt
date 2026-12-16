package com.callagent.gateway.fleet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandRouterTest {

    @Test
    fun `an sms command is read`() {
        val parsed = CommandRouter.parse("send_sms", """{"to":"+79001234567","text":"привет"}""")
        assertTrue(parsed is Parsed.Ok)
        val cmd = (parsed as Parsed.Ok).command
        assertEquals(FleetCommand.SendSms("+79001234567", "привет"), cmd)
    }

    @Test
    fun `a ussd command needs a code`() {
        val parsed = CommandRouter.parse("ussd", """{"code":"*100#"}""")
        assertEquals(FleetCommand.Ussd("*100#"), (parsed as Parsed.Ok).command)
        assertTrue(CommandRouter.parse("ussd", "{}") is Parsed.Err)
    }

    @Test
    fun `an unknown command is refused with a reason`() {
        val parsed = CommandRouter.parse("reboot", "{}")
        assertTrue(parsed is Parsed.Err)
        assertTrue((parsed as Parsed.Err).reason.isNotEmpty())
    }

    @Test
    fun `malformed arguments are refused`() {
        assertTrue(CommandRouter.parse("send_sms", "not json") is Parsed.Err)
        assertTrue(CommandRouter.parse("tap", """{"x":"a","y":2}""") is Parsed.Err)
    }

    @Test
    fun `a tap outside the screen is refused`() {
        assertTrue(CommandRouter.parse("tap", """{"x":-1,"y":2}""") is Parsed.Err)
    }

    @Test
    fun `the listening commands take no arguments`() {
        assertEquals(FleetCommand.ListenStart, (CommandRouter.parse("listen_start", "{}") as Parsed.Ok).command)
        assertEquals(FleetCommand.ListenStop, (CommandRouter.parse("listen_stop", "{}") as Parsed.Ok).command)
    }
}

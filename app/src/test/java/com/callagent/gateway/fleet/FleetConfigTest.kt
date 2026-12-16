package com.callagent.gateway.fleet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FleetConfigTest {

    @Test
    fun `a bare host becomes an https address`() {
        assertEquals("https://fleet.example.com", FleetConfig.normalizeServerUrl("fleet.example.com"))
    }

    @Test
    fun `a trailing slash is dropped`() {
        assertEquals("https://fleet.example.com", FleetConfig.normalizeServerUrl("https://fleet.example.com/"))
    }

    @Test
    fun `an http address is kept as it is`() {
        assertEquals("http://10.0.0.5:8080", FleetConfig.normalizeServerUrl(" http://10.0.0.5:8080 "))
    }

    @Test
    fun `nothing is not an address`() {
        assertNull(FleetConfig.normalizeServerUrl(""))
        assertNull(FleetConfig.normalizeServerUrl("   "))
        assertNull(FleetConfig.normalizeServerUrl("ftp://host"))
    }

    @Test
    fun `a pairing code is six digits`() {
        assertTrue(FleetConfig.isValidPairingCode("123456"))
        assertFalse(FleetConfig.isValidPairingCode("12345"))
        assertFalse(FleetConfig.isValidPairingCode("1234567"))
        assertFalse(FleetConfig.isValidPairingCode("12345a"))
    }

    @Test
    fun `the device secret is random and long enough`() {
        val secret = FleetConfig.newDeviceSecret()
        assertEquals(32, secret.length)
        assertTrue(secret.all { it in "0123456789abcdef" })
        assertFalse(secret == FleetConfig.newDeviceSecret())
    }
}

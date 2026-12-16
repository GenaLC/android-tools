package com.callagent.gateway.fleet

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FleetSettingsTest {

    @Test
    fun `a panel is usable when it has an address and a pairing code`() {
        assertTrue(FleetSettings.isReady("https://fleet.example.com", "123456"))
    }

    @Test
    fun `without an address there is nothing to talk to`() {
        assertFalse(FleetSettings.isReady("", "123456"))
        assertFalse(FleetSettings.isReady("not a url", "123456"))
    }

    @Test
    fun `a wrong pairing code is not usable`() {
        assertFalse(FleetSettings.isReady("https://fleet.example.com", "12345"))
    }
}

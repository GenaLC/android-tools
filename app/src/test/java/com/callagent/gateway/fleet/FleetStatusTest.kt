package com.callagent.gateway.fleet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FleetStatusTest {

    @Test
    fun `no reading means no network`() {
        assertEquals("нет сети", FleetStatusJson.signalLabel(null))
    }

    @Test
    fun `signal strength is reported in words`() {
        assertEquals("слабо", FleetStatusJson.signalLabel(-110))
        assertEquals("средне", FleetStatusJson.signalLabel(-95))
        assertEquals("хорошо", FleetStatusJson.signalLabel(-70))
    }

    @Test
    fun `the boundaries belong to the stronger side`() {
        assertEquals("средне", FleetStatusJson.signalLabel(-100))
        assertEquals("средне", FleetStatusJson.signalLabel(-86))
        assertEquals("хорошо", FleetStatusJson.signalLabel(-85))
    }

    @Test
    fun `status carries every sim of the device`() {
        val status = FleetStatus(
            deviceId = "gw-abc", deviceName = "Bandit-1001", model = "Pixel 4a",
            androidRelease = "13", appVersion = "1.4.29", batteryPercent = 63,
            charging = false,
            sims = listOf(
                SimStatus(0, 3, "Beeline", "+79001234567", "LTE", -91, true),
                SimStatus(1, 4, "MTS", "", "нет сети", null, false)
            ),
            sipRegistered = true, bridgeState = "IDLE", onlineSinceMs = 1_700_000_000_000,
            collectedAtMs = 1_700_000_030_000
        )
        val json = FleetStatusJson.toJson(status)
        assertTrue(json.contains("\"carrier\":\"Beeline\""))
        assertTrue(json.contains("\"label\":\"средне\""))
        assertTrue(json.contains("\"label\":\"нет сети\""))
        assertTrue(json.contains("\"battery\":63"))
        assertTrue(json.contains("\"sip_registered\":true"))
    }
}

package com.callagent.gateway.fleet

import org.junit.Assert.assertEquals
import org.junit.Test

class NetworkTypeTest {

    @Test
    fun `the network type is named`() {
        assertEquals("5G", FleetNetwork.name(android.telephony.TelephonyManager.NETWORK_TYPE_NR))
        assertEquals("LTE", FleetNetwork.name(android.telephony.TelephonyManager.NETWORK_TYPE_LTE))
        assertEquals("HSPA", FleetNetwork.name(android.telephony.TelephonyManager.NETWORK_TYPE_HSPAP))
        assertEquals("нет сети", FleetNetwork.name(android.telephony.TelephonyManager.NETWORK_TYPE_UNKNOWN))
    }
}

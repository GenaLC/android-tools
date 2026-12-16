package com.callagent.gateway.fleet

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class JsonProbeTest {

    @Test
    fun `org json works in unit tests`() {
        val obj = JSONObject()
        obj.put("v", "hello \"world\"")
        assertEquals("{\"v\":\"hello \\\"world\\\"\"}", obj.toString())
    }
}

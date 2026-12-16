package com.callagent.gateway.fleet

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FleetProtocolTest {

    @Test
    fun `a chunk round-trips through the wire format`() {
        val payload = byteArrayOf(1, 2, 3, 4, 5)
        val encoded = FleetProtocol.encodeChunk(FleetProtocol.CHUNK_AUDIO, payload)
        val chunks = FleetProtocol.decodeChunks(encoded)
        assertEquals(1, chunks.size)
        assertEquals(FleetProtocol.CHUNK_AUDIO, chunks[0].type)
        assertArrayEquals(payload, chunks[0].payload)
    }

    @Test
    fun `several chunks in one buffer are all decoded`() {
        val buffer = FleetProtocol.encodeChunk(FleetProtocol.CHUNK_FRAME, byteArrayOf(9)) +
            FleetProtocol.encodeChunk(FleetProtocol.CHUNK_AUDIO, byteArrayOf(8, 7))
        val chunks = FleetProtocol.decodeChunks(buffer)
        assertEquals(2, chunks.size)
        assertEquals(FleetProtocol.CHUNK_FRAME, chunks[0].type)
        assertEquals(FleetProtocol.CHUNK_AUDIO, chunks[1].type)
    }

    @Test
    fun `an incomplete chunk is not decoded`() {
        val full = FleetProtocol.encodeChunk(FleetProtocol.CHUNK_AUDIO, ByteArray(10) { 1 })
        val chunks = FleetProtocol.decodeChunks(full.copyOf(full.size - 3))
        assertTrue(chunks.isEmpty())
    }

    @Test
    fun `a payload longer than the limit is refused`() {
        val tooBig = ByteArray(FleetProtocol.MAX_PAYLOAD + 1)
        assertTrue(FleetProtocol.encodeChunk(FleetProtocol.CHUNK_AUDIO, tooBig).isEmpty())
    }
}

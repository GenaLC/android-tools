package com.callagent.gateway.fleet

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FleetProtocolTest {

    @Test
    fun `a chunk round-trips through the wire format`() {
        val payload = byteArrayOf(1, 2, 3, 4, 5)
        val encoded = FleetProtocol.encodeChunk(FleetProtocol.CHUNK_AUDIO, payload)
        val result = FleetProtocol.decodeChunks(encoded)
        assertEquals(1, result.chunks.size)
        assertEquals(FleetProtocol.CHUNK_AUDIO, result.chunks[0].type)
        assertArrayEquals(payload, result.chunks[0].payload)
        assertNull(result.error)
    }

    @Test
    fun `several chunks in one buffer are all decoded`() {
        val buffer = FleetProtocol.encodeChunk(FleetProtocol.CHUNK_FRAME, byteArrayOf(9)) +
            FleetProtocol.encodeChunk(FleetProtocol.CHUNK_AUDIO, byteArrayOf(8, 7))
        val result = FleetProtocol.decodeChunks(buffer)
        assertEquals(2, result.chunks.size)
        assertEquals(FleetProtocol.CHUNK_FRAME, result.chunks[0].type)
        assertEquals(FleetProtocol.CHUNK_AUDIO, result.chunks[1].type)
        assertEquals(buffer.size, result.consumed)
        assertNull(result.error)
    }

    @Test
    fun `an incomplete chunk is not decoded`() {
        val full = FleetProtocol.encodeChunk(FleetProtocol.CHUNK_AUDIO, ByteArray(10) { 1 })
        val result = FleetProtocol.decodeChunks(full.copyOf(full.size - 3))
        assertTrue(result.chunks.isEmpty())
        assertEquals(0, result.consumed)
        assertNull(result.error)
    }

    @Test
    fun `a payload longer than the limit is refused`() {
        val tooBig = ByteArray(FleetProtocol.MAX_PAYLOAD + 1)
        assertTrue(FleetProtocol.encodeChunk(FleetProtocol.CHUNK_AUDIO, tooBig).isEmpty())
    }

    @Test
    fun `the decoder says how many bytes it took`() {
        val first = FleetProtocol.encodeChunk(FleetProtocol.CHUNK_AUDIO, byteArrayOf(1, 2))
        val second = FleetProtocol.encodeChunk(FleetProtocol.CHUNK_FRAME, byteArrayOf(3))
        val result = FleetProtocol.decodeChunks(first + second)
        assertEquals(2, result.chunks.size)
        assertEquals(first.size + second.size, result.consumed)
        assertNull(result.error)
    }

    @Test
    fun `a trailing partial chunk is left for the next read`() {
        val whole = FleetProtocol.encodeChunk(FleetProtocol.CHUNK_AUDIO, byteArrayOf(1, 2, 3))
        val result = FleetProtocol.decodeChunks(whole + byteArrayOf(9, 9))
        assertEquals(1, result.chunks.size)
        assertEquals(whole.size, result.consumed)
        assertNull(result.error)
    }

    @Test
    fun `an impossible length is a protocol error and not a wait`() {
        // Type, then a length of 0x00200001 — one byte past the limit.
        val broken = byteArrayOf(1, 0, 0x20, 0, 1)
        val result = FleetProtocol.decodeChunks(broken)
        assertTrue(result.chunks.isEmpty())
        assertEquals(0, result.consumed)
        assertNotNull(result.error)
    }

    @Test
    fun `an empty buffer is nothing to decode and no error`() {
        val result = FleetProtocol.decodeChunks(ByteArray(0))
        assertTrue(result.chunks.isEmpty())
        assertEquals(0, result.consumed)
        assertNull(result.error)
    }

    @Test
    fun `a chunk may carry no payload at all`() {
        val result = FleetProtocol.decodeChunks(
            FleetProtocol.encodeChunk(FleetProtocol.CHUNK_AUDIO, ByteArray(0)))
        assertEquals(1, result.chunks.size)
        assertEquals(0, result.chunks[0].payload.size)
        assertEquals(5, result.consumed)
        assertNull(result.error)
    }

    @Test
    fun `the biggest allowed payload survives the round trip`() {
        val payload = ByteArray(FleetProtocol.MAX_PAYLOAD) { 7 }
        val result = FleetProtocol.decodeChunks(
            FleetProtocol.encodeChunk(FleetProtocol.CHUNK_FRAME, payload))
        assertEquals(1, result.chunks.size)
        assertEquals(FleetProtocol.MAX_PAYLOAD, result.chunks[0].payload.size)
        assertNull(result.error)
    }
}

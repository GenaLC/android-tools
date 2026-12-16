package com.callagent.gateway.fleet

/**
 * The binary framing of the stream channel.
 *
 * A chunk is one byte of type, four bytes of length (big-endian) and the
 * payload.  The same framing carries the audio frames and the screen
 * captures, so a reader never has to know which is which beyond the type.
 */
object FleetProtocol {

    /** Audio: µ-law, 8 kHz, mono, 20 ms per chunk. */
    const val CHUNK_AUDIO = 1

    /** A screen capture: JPEG. */
    const val CHUNK_FRAME = 2

    /** Nothing bigger than a JPEG frame may be declared. */
    const val MAX_PAYLOAD = 1 shl 20

    data class Chunk(val type: Int, val payload: ByteArray)

    /**
     * What one decoding pass found.
     *
     * [consumed] is how many bytes were taken from the buffer: the caller
     * keeps the remainder for the next read.  [error] is null while the
     * stream is healthy.  A broken length means the stream is out of step —
     * the reader has to give up instead of waiting for bytes that will never
     * make sense.
     */
    data class DecodeResult(
        val chunks: List<Chunk>,
        val consumed: Int,
        val error: String? = null
    )

    /**
     * Frame one payload.  An empty array means the payload did not fit, which
     * is a programming error rather than a network condition: the caller must
     * not put more than [MAX_PAYLOAD] into a chunk.
     */
    fun encodeChunk(type: Int, payload: ByteArray): ByteArray {
        if (payload.size > MAX_PAYLOAD) return ByteArray(0)
        val out = ByteArray(5 + payload.size)
        out[0] = type.toByte()
        out[1] = (payload.size ushr 24).toByte()
        out[2] = (payload.size ushr 16).toByte()
        out[3] = (payload.size ushr 8).toByte()
        out[4] = payload.size.toByte()
        System.arraycopy(payload, 0, out, 5, payload.size)
        return out
    }

    /**
     * Decode every complete chunk in the buffer.  A trailing partial chunk is
     * left for the next read — a stream has no message boundaries — and
     * [DecodeResult.consumed] says where that remainder starts.
     */
    fun decodeChunks(buffer: ByteArray): DecodeResult {
        val out = mutableListOf<Chunk>()
        var offset = 0
        while (buffer.size - offset >= 5) {
            val type = buffer[offset].toInt() and 0xFF
            val length = ((buffer[offset + 1].toInt() and 0xFF) shl 24) or
                ((buffer[offset + 2].toInt() and 0xFF) shl 16) or
                ((buffer[offset + 3].toInt() and 0xFF) shl 8) or
                (buffer[offset + 4].toInt() and 0xFF)
            if (length < 0 || length > MAX_PAYLOAD) {
                return DecodeResult(out, offset, "impossible length $length")
            }
            if (buffer.size - offset - 5 < length) break
            out += Chunk(type, buffer.copyOfRange(offset + 5, offset + 5 + length))
            offset += 5 + length
        }
        return DecodeResult(out, offset, null)
    }
}

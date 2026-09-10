package `fun`.abbas.session_replay_player.replay.crypto

/**
 * Envelope v2 (ASRENC02): chunked AES-GCM. See Android `ReplayEnvelopeV2` for wire layout.
 */
object ReplayEnvelopeV2 {
    val MAGIC: ByteArray = "ASRENC02".toByteArray(Charsets.US_ASCII)
    const val MAGIC_ASCII = "ASRENC02"
    const val ENVELOPE_ID = ReplayEnvelopeV1.ENVELOPE_ID
    const val VERSION = 2
    const val CIPHER_NAME = ReplayEnvelopeV1.CIPHER_NAME
    const val CIPHER_TRANSFORMATION = ReplayEnvelopeV1.CIPHER_TRANSFORMATION
    const val TAG_BYTES = ReplayEnvelopeV1.TAG_BYTES
    const val NONCE_BYTES = ReplayEnvelopeV1.NONCE_BYTES
    const val PREFIX_BYTES = ReplayEnvelopeV1.PREFIX_BYTES
    const val MAX_HEADER_BYTES = ReplayEnvelopeV1.MAX_HEADER_BYTES
    const val CHUNK_BYTES = 64 * 1024
    const val CHUNK_FRAME_BYTES = 8

    fun nonceForChunk(baseNonce: ByteArray, sequence: Long): ByteArray {
        require(baseNonce.size == NONCE_BYTES)
        require(sequence >= 0L)
        return baseNonce.copyOf().also { nonce ->
            for (i in 0 until 8) {
                val shift = (7 - i) * 8
                nonce[4 + i] = (nonce[4 + i].toInt() xor
                    ((sequence ushr shift) and 0xff).toInt()).toByte()
            }
        }
    }

    fun chunkAad(
        headerUtf8: ByteArray,
        sequence: Long,
        plaintextBytes: Int,
    ): ByteArray {
        require(headerUtf8.isNotEmpty())
        require(headerUtf8.size <= MAX_HEADER_BYTES)
        require(plaintextBytes in 1..CHUNK_BYTES)
        val buffer = java.nio.ByteBuffer.allocate(headerUtf8.size + Long.SIZE_BYTES + Int.SIZE_BYTES)
        buffer.put(headerUtf8)
        buffer.putLong(sequence)
        buffer.putInt(plaintextBytes)
        return buffer.array()
    }

    fun maxEnvelopeBytes(maxPayloadBytes: Long): Long {
        // Worst-case framing: every byte in its own chunk is impossible (min chunk framing);
        // bound by max chunks at CHUNK_BYTES.
        val maxChunks = (maxPayloadBytes + CHUNK_BYTES - 1) / CHUNK_BYTES + 1
        return maxPayloadBytes +
            PREFIX_BYTES +
            MAX_HEADER_BYTES +
            maxChunks * (CHUNK_FRAME_BYTES + TAG_BYTES)
    }
}

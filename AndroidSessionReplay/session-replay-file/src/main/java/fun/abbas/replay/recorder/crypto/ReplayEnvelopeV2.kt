package `fun`.abbas.replay.recorder.crypto

import java.nio.ByteBuffer

/**
 * Envelope v2 (ASRENC02): chunked AES-GCM so each block is authenticated before plaintext
 * is exposed to streaming validators. Peak memory is O(chunk), not O(payload).
 *
 * Layout after the shared 12-byte prefix + header JSON:
 * ```
 * repeated {
 *   u32be plaintextBytes
 *   u32be ciphertextBytes   // plaintextBytes + TAG_BYTES
 *   ciphertext || tag
 * }
 * ```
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
    /** Per-chunk framing: plaintextLen + ciphertextLen. */
    const val CHUNK_FRAME_BYTES = 8
    const val CHUNK_OVERHEAD_BYTES: Long = (CHUNK_FRAME_BYTES + TAG_BYTES).toLong()

    fun magicMatches(magic: ByteArray): Boolean =
        magic.size == MAGIC.size && magic.contentEquals(MAGIC)

    /**
     * Derive a per-chunk 12-byte nonce: copy [baseNonce], XOR the last 8 bytes with [sequence].
     */
    fun nonceForChunk(baseNonce: ByteArray, sequence: Long): ByteArray {
        require(baseNonce.size == NONCE_BYTES) { "base nonce must be $NONCE_BYTES bytes" }
        require(sequence >= 0L) { "chunk sequence must be non-negative" }
        return baseNonce.copyOf().also { nonce ->
            for (i in 0 until 8) {
                val shift = (7 - i) * 8
                nonce[4 + i] = (nonce[4 + i].toInt() xor
                    ((sequence ushr shift) and 0xff).toInt()).toByte()
            }
        }
    }

    /**
     * AAD binds the sealed header bytes, chunk sequence, and plaintext length for this chunk.
     */
    fun chunkAad(
        headerUtf8: ByteArray,
        sequence: Long,
        plaintextBytes: Int,
    ): ByteArray {
        require(headerUtf8.isNotEmpty()) { "header must not be empty" }
        require(headerUtf8.size <= MAX_HEADER_BYTES) { "header exceeds max" }
        require(plaintextBytes in 1..CHUNK_BYTES) { "invalid chunk plaintext length" }
        return ByteBuffer.allocate(headerUtf8.size + Long.SIZE_BYTES + Int.SIZE_BYTES)
            .put(headerUtf8)
            .putLong(sequence)
            .putInt(plaintextBytes)
            .array()
    }

    fun chunkCount(plaintextBytes: Long): Long {
        if (plaintextBytes <= 0L) return 0L
        return (plaintextBytes + CHUNK_BYTES - 1) / CHUNK_BYTES
    }

    fun projectedEnvelopeBytes(headerLength: Int, plaintextBytes: Long): Long {
        require(headerLength in 1..MAX_HEADER_BYTES)
        if (plaintextBytes <= 0L) {
            return PREFIX_BYTES.toLong() + headerLength.toLong()
        }
        return PREFIX_BYTES.toLong() +
            headerLength.toLong() +
            plaintextBytes +
            chunkCount(plaintextBytes) * CHUNK_OVERHEAD_BYTES
    }

    /**
     * Largest plaintext that fits in [maxFileBytes] including prefix, header, and chunk framing.
     */
    fun maxPlaintextBytes(headerLength: Int, maxFileBytes: Long): Long {
        require(headerLength in 1..MAX_HEADER_BYTES)
        val base = PREFIX_BYTES.toLong() + headerLength.toLong()
        if (maxFileBytes <= base) return 0L
        var lo = 0L
        var hi = maxFileBytes - base
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (projectedEnvelopeBytes(headerLength, mid) <= maxFileBytes) {
                lo = mid
            } else {
                hi = mid - 1
            }
        }
        return lo
    }
}

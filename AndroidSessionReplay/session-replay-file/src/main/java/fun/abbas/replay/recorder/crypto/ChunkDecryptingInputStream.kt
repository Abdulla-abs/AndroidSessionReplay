package `fun`.abbas.replay.recorder.crypto

import java.io.EOFException
import java.io.InputStream
import javax.crypto.AEADBadTagException

/**
 * Presents authenticated ASRENC02 plaintext chunks as a continuous [InputStream].
 * Each chunk is AEAD-verified before any of its bytes are returned to callers.
 */
internal class ChunkDecryptingInputStream(
    private val input: InputStream,
    private val dek: ByteArray,
    private val baseNonce: ByteArray,
    private val headerUtf8: ByteArray,
) : InputStream() {
    private var sequence = 0L
    private var current: ByteArray = EMPTY
    private var pos = 0
    private var eof = false
    private var closed = false

    override fun read(): Int {
        if (!ensureChunk()) return -1
        return current[pos++].toInt() and 0xff
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (!ensureChunk()) return -1
        val n = minOf(len, current.size - pos)
        System.arraycopy(current, pos, b, off, n)
        pos += n
        return n
    }

    private fun ensureChunk(): Boolean {
        check(!closed) { "stream closed" }
        if (pos < current.size) return true
        if (eof) return false
        val next = decryptNextChunk()
        if (next == null) {
            eof = true
            current = EMPTY
            pos = 0
            return false
        }
        current = next
        pos = 0
        return true
    }

    private fun decryptNextChunk(): ByteArray? {
        val plaintextBytes = try {
            EnvelopeBinary.readIntBigEndianOrNull(input) ?: return null
        } catch (error: EOFException) {
            throw AuthFailedException(error)
        }
        if (plaintextBytes !in 1..ReplayEnvelopeV2.CHUNK_BYTES) {
            throw AuthFailedException(
                IllegalArgumentException("invalid chunk plaintext length $plaintextBytes"),
            )
        }
        val ciphertextBytes = try {
            EnvelopeBinary.readIntBigEndian(input)
        } catch (error: EOFException) {
            throw AuthFailedException(error)
        }
        if (ciphertextBytes != plaintextBytes + ReplayEnvelopeV2.TAG_BYTES) {
            throw AuthFailedException(
                IllegalArgumentException(
                    "invalid chunk ciphertext length $ciphertextBytes for plaintext $plaintextBytes",
                ),
            )
        }
        val ciphertext = try {
            EnvelopeBinary.readExactly(input, ciphertextBytes)
        } catch (error: EOFException) {
            throw AuthFailedException(error)
        }
        val plaintext = try {
            ReplayEnvelopeV2Crypto.decryptChunk(
                ciphertextAndTag = ciphertext,
                plaintextBytes = plaintextBytes,
                baseNonce = baseNonce,
                headerUtf8 = headerUtf8,
                sequence = sequence,
                dek = dek,
            )
        } catch (error: AuthFailedException) {
            throw error
        } catch (error: AEADBadTagException) {
            throw AuthFailedException(error)
        } catch (error: Exception) {
            throw AuthFailedException(error)
        }
        sequence++
        return plaintext
    }

    override fun close() {
        closed = true
        // Caller owns [input].
    }

    companion object {
        private val EMPTY = ByteArray(0)
    }
}

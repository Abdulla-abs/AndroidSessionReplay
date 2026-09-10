package `fun`.abbas.replay.recorder.crypto

import java.io.IOException
import java.io.InputStream
import javax.crypto.AEADBadTagException
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.IllegalBlockSizeException

/**
 * Decrypting stream for **ASRENC01** single-blob AES-GCM.
 *
 * Prefer this over [javax.crypto.CipherInputStream], which may swallow
 * [AEADBadTagException] / [BadPaddingException] on close for AEAD modes.
 *
 * **Not a fixed-memory stream on typical JCA providers (SunJCE / Conscrypt):**
 * GCM decrypt buffers ciphertext until [Cipher.doFinal], which may allocate a
 * full-payload plaintext [ByteArray]. Use ASRENC02 / [ChunkDecryptingInputStream]
 * when peak memory must stay O(chunk).
 *
 * Does not close [input]; callers must drain to EOF so [Cipher.doFinal] runs.
 */
internal class AesGcmDecryptingInputStream(
    private val input: InputStream,
    private val cipher: Cipher,
) : InputStream() {
    private val inBuf = ByteArray(BUFFER_BYTES)
    private var outBuf: ByteArray = EMPTY
    private var outPos = 0
    private var done = false
    private var closed = false

    override fun read(): Int {
        if (outPos >= outBuf.size && !fill()) return -1
        return outBuf[outPos++].toInt() and 0xff
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (outPos >= outBuf.size && !fill()) return -1
        val n = minOf(len, outBuf.size - outPos)
        System.arraycopy(outBuf, outPos, b, off, n)
        outPos += n
        return n
    }

    /**
     * Pulls ciphertext until plaintext is available or EOF+[Cipher.doFinal] completes.
     * SunJCE GCM typically buffers ciphertext until doFinal; tag failures surface here.
     */
    private fun fill(): Boolean {
        check(!closed) { "stream closed" }
        if (done) return false
        while (true) {
            val read = input.read(inBuf)
            if (read < 0) {
                done = true
                outBuf = try {
                    cipher.doFinal() ?: EMPTY
                } catch (error: AEADBadTagException) {
                    throw AuthFailedException(error)
                } catch (error: BadPaddingException) {
                    throw AuthFailedException(error)
                } catch (error: IllegalBlockSizeException) {
                    throw AuthFailedException(error)
                }
                outPos = 0
                return outBuf.isNotEmpty()
            }
            if (read == 0) continue
            val updated = try {
                cipher.update(inBuf, 0, read)
            } catch (error: IllegalStateException) {
                throw IOException("AES-GCM decrypt update failed", error)
            }
            if (updated != null && updated.isNotEmpty()) {
                outBuf = updated
                outPos = 0
                return true
            }
        }
    }

    override fun close() {
        closed = true
        // Do not close [input]; do not call doFinal here (would hide auth errors).
        // Callers must [drainToEof] so tag verification runs via [fill].
    }

    companion object {
        private const val BUFFER_BYTES = 16 * 1024
        private val EMPTY = ByteArray(0)
    }
}

/** Wrapped so integrity checker can map auth failures to [EnvelopeError.InvalidKeyOrCorruptEnvelope]. */
internal class AuthFailedException(
    cause: Throwable,
) : IOException("AES-GCM authentication failed", cause)

package `fun`.abbas.replay.recorder.crypto

import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.IllegalBlockSizeException
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Big-endian int helpers for ASRENC02 chunk framing. */
internal object EnvelopeBinary {
    fun writeIntBigEndian(out: OutputStream, value: Int) {
        out.write((value ushr 24) and 0xff)
        out.write((value ushr 16) and 0xff)
        out.write((value ushr 8) and 0xff)
        out.write(value and 0xff)
    }

    fun readIntBigEndian(input: InputStream): Int {
        val b0 = input.read()
        val b1 = input.read()
        val b2 = input.read()
        val b3 = input.read()
        if ((b0 or b1 or b2 or b3) < 0) {
            throw EOFException("truncated int")
        }
        return (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
    }

    /** Returns null on clean EOF before the first length byte; otherwise requires a full int. */
    fun readIntBigEndianOrNull(input: InputStream): Int? {
        val b0 = input.read()
        if (b0 < 0) return null
        val b1 = input.read()
        val b2 = input.read()
        val b3 = input.read()
        if ((b1 or b2 or b3) < 0) {
            throw EOFException("truncated int")
        }
        return (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
    }

    fun readExactly(input: InputStream, length: Int): ByteArray {
        val buffer = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val n = input.read(buffer, offset, length - offset)
            if (n < 0) throw EOFException("truncated read ($offset/$length)")
            offset += n
        }
        return buffer
    }
}

/**
 * Encrypts one ASRENC02 chunk (≤ [ReplayEnvelopeV2.CHUNK_BYTES] plaintext).
 * Peak allocation is O(chunk), not O(payload).
 */
internal object ReplayEnvelopeV2Crypto {
    fun writeChunk(
        out: OutputStream,
        plaintext: ByteArray,
        count: Int,
        baseNonce: ByteArray,
        headerUtf8: ByteArray,
        sequence: Long,
        dek: ByteArray,
    ) {
        require(count in 1..ReplayEnvelopeV2.CHUNK_BYTES)
        val cipher = Cipher.getInstance(ReplayEnvelopeV2.CIPHER_TRANSFORMATION).apply {
            init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(dek, "AES"),
                GCMParameterSpec(ReplayEnvelopeV2.TAG_BYTES * 8, ReplayEnvelopeV2.nonceForChunk(baseNonce, sequence)),
            )
            updateAAD(ReplayEnvelopeV2.chunkAad(headerUtf8, sequence, count))
        }
        val encrypted = cipher.doFinal(plaintext, 0, count)
        require(encrypted.size == count + ReplayEnvelopeV2.TAG_BYTES) {
            "unexpected ciphertext length ${encrypted.size}"
        }
        require(encrypted.size <= ReplayEnvelopeV2.CHUNK_BYTES + ReplayEnvelopeV2.TAG_BYTES)
        EnvelopeBinary.writeIntBigEndian(out, count)
        EnvelopeBinary.writeIntBigEndian(out, encrypted.size)
        out.write(encrypted)
    }

    fun decryptChunk(
        ciphertextAndTag: ByteArray,
        plaintextBytes: Int,
        baseNonce: ByteArray,
        headerUtf8: ByteArray,
        sequence: Long,
        dek: ByteArray,
    ): ByteArray {
        require(plaintextBytes in 1..ReplayEnvelopeV2.CHUNK_BYTES)
        require(ciphertextAndTag.size == plaintextBytes + ReplayEnvelopeV2.TAG_BYTES)
        return try {
            Cipher.getInstance(ReplayEnvelopeV2.CIPHER_TRANSFORMATION).run {
                init(
                    Cipher.DECRYPT_MODE,
                    SecretKeySpec(dek, "AES"),
                    GCMParameterSpec(
                        ReplayEnvelopeV2.TAG_BYTES * 8,
                        ReplayEnvelopeV2.nonceForChunk(baseNonce, sequence),
                    ),
                )
                updateAAD(ReplayEnvelopeV2.chunkAad(headerUtf8, sequence, plaintextBytes))
                doFinal(ciphertextAndTag)
            }
        } catch (error: AEADBadTagException) {
            throw AuthFailedException(error)
        } catch (error: BadPaddingException) {
            throw AuthFailedException(error)
        } catch (error: IllegalBlockSizeException) {
            throw AuthFailedException(error)
        }.also { plaintext ->
            require(plaintext.size == plaintextBytes) {
                "plaintext length mismatch: ${plaintext.size} != $plaintextBytes"
            }
        }
    }
}

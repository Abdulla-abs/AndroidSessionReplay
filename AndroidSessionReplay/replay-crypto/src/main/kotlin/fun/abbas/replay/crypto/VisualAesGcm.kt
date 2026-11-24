package `fun`.abbas.replay.crypto

import `fun`.abbas.replay.format.VisualAead
import `fun`.abbas.replay.format.VisualAuthenticationFailed
import `fun`.abbas.replay.format.VisualEncryptionProvider
import java.io.IOException
import java.security.GeneralSecurityException
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.IllegalBlockSizeException
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * JCA AES-256-GCM for desktop and modern Android. The supplier transfers a fresh, disposable
 * copy of a 32-byte randomly generated portable access key each time a file is opened.
 */
class VisualAesGcm(private val acquireKey: () -> ByteArray) : VisualEncryptionProvider {
    override fun isSupported(): Boolean = try {
        Cipher.getInstance(TRANSFORMATION)
        Mac.getInstance(HMAC)
        Cipher.getMaxAllowedKeyLength(TRANSFORMATION) >= KEY_BYTES * 8
    } catch (_: GeneralSecurityException) {
        false
    }

    override fun open(salt: ByteArray): VisualAead {
        require(salt.size == 32)
        val key = acquireKey()
        try {
            if (key.size != KEY_BYTES) throw IOException("Portable access key must contain 32 bytes")
            return FileCipher(deriveFileKey(key, salt))
        } catch (error: GeneralSecurityException) {
            throw IOException("Unable to derive the visual replay file key", error)
        } finally {
            key.fill(0)
        }
    }
}

/** RFC 5869 extract and a single SHA-256 expand block for this file format and suite. */
private fun deriveFileKey(key: ByteArray, salt: ByteArray): ByteArray {
    val mac = Mac.getInstance(HMAC)
    mac.init(SecretKeySpec(salt, HMAC))
    val prk = mac.doFinal(key)
    try {
        mac.init(SecretKeySpec(prk, HMAC))
        mac.update("ASR VSC3 AES-256-GCM file key".toByteArray(Charsets.US_ASCII))
        return mac.doFinal(byteArrayOf(1))
    } finally {
        prk.fill(0)
    }
}

private class FileCipher(private val key: ByteArray) : VisualAead {
    private var closed = false
    private var encryptor: Cipher? = null
    private var decryptor: Cipher? = null

    override fun seal(nonce: ByteArray, aad: ByteArray, plaintext: ByteArray): ByteArray =
        try {
            check(!closed)
            val cipher = encryptor ?: Cipher.getInstance(TRANSFORMATION).also { encryptor = it }
            crypt(cipher, Cipher.ENCRYPT_MODE, nonce, aad, plaintext)
        } catch (error: GeneralSecurityException) {
            throw IOException("Visual replay encryption failed", error)
        }

    override fun open(nonce: ByteArray, aad: ByteArray, ciphertext: ByteArray): ByteArray =
        try {
            check(!closed)
            val cipher = decryptor ?: Cipher.getInstance(TRANSFORMATION).also { decryptor = it }
            crypt(cipher, Cipher.DECRYPT_MODE, nonce, aad, ciphertext)
        } catch (error: BadPaddingException) {
            throw VisualAuthenticationFailed(error)
        } catch (error: IllegalBlockSizeException) {
            throw VisualAuthenticationFailed(error)
        } catch (error: GeneralSecurityException) {
            throw IOException("Visual replay decryption is unavailable", error)
        }

    private fun crypt(cipher: Cipher, mode: Int, nonce: ByteArray, aad: ByteArray, bytes: ByteArray): ByteArray {
        cipher.init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD(aad)
        return cipher.doFinal(bytes)
    }

    override fun close() {
        closed = true
        key.fill(0)
        encryptor = null
        decryptor = null
    }
}

private const val KEY_BYTES = 32
private const val TRANSFORMATION = "AES/GCM/NoPadding"
private const val HMAC = "HmacSHA256"

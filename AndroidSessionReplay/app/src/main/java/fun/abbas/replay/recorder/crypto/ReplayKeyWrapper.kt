package `fun`.abbas.replay.recorder.crypto

import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Platform-agnostic AES-256-GCM wrap/unwrap for portable (and test) DEK slots.
 * Does not use AndroidKeyStore provider.
 */
object ReplayKeyWrapper {
    fun wrapDek(
        wrappingKey: ByteArray,
        dek: ByteArray,
        nonce: ByteArray,
        aad: ByteArray,
    ): ByteArray {
        require(wrappingKey.size == ReplayEnvelopeV1.DEK_BYTES)
        require(dek.size == ReplayEnvelopeV1.DEK_BYTES)
        require(nonce.size == ReplayEnvelopeV1.NONCE_BYTES)
        return gcmEncrypt(
            key = SecretKeySpec(wrappingKey, "AES"),
            nonce = nonce,
            aad = aad,
            plaintext = dek,
        )
    }

    fun unwrapDek(
        wrappingKey: ByteArray,
        wrappedDek: ByteArray,
        nonce: ByteArray,
        aad: ByteArray,
    ): ByteArray {
        require(wrappingKey.size == ReplayEnvelopeV1.DEK_BYTES)
        require(nonce.size == ReplayEnvelopeV1.NONCE_BYTES)
        require(wrappedDek.size == ReplayEnvelopeV1.DEK_BYTES + ReplayEnvelopeV1.TAG_BYTES) {
            "wrappedDek must be 48 bytes"
        }
        return try {
            gcmDecrypt(
                key = SecretKeySpec(wrappingKey, "AES"),
                nonce = nonce,
                aad = aad,
                ciphertextAndTag = wrappedDek,
            )
        } catch (_: Exception) {
            throw EnvelopeError.InvalidKeyOrCorruptEnvelope()
        }
    }

    fun encryptContent(
        dek: ByteArray,
        nonce: ByteArray,
        aad: ByteArray,
        plaintext: ByteArray,
    ): ByteArray {
        require(dek.size == ReplayEnvelopeV1.DEK_BYTES)
        require(nonce.size == ReplayEnvelopeV1.NONCE_BYTES)
        return gcmEncrypt(
            key = SecretKeySpec(dek, "AES"),
            nonce = nonce,
            aad = aad,
            plaintext = plaintext,
        )
    }

    fun decryptContent(
        dek: ByteArray,
        nonce: ByteArray,
        aad: ByteArray,
        ciphertextAndTag: ByteArray,
    ): ByteArray {
        require(dek.size == ReplayEnvelopeV1.DEK_BYTES)
        require(nonce.size == ReplayEnvelopeV1.NONCE_BYTES)
        if (ciphertextAndTag.size < ReplayEnvelopeV1.TAG_BYTES) {
            throw EnvelopeError.InvalidKeyOrCorruptEnvelope()
        }
        return try {
            gcmDecrypt(
                key = SecretKeySpec(dek, "AES"),
                nonce = nonce,
                aad = aad,
                ciphertextAndTag = ciphertextAndTag,
            )
        } catch (_: Exception) {
            throw EnvelopeError.InvalidKeyOrCorruptEnvelope()
        }
    }

    fun gcmEncrypt(
        key: SecretKey,
        nonce: ByteArray,
        aad: ByteArray,
        plaintext: ByteArray,
    ): ByteArray {
        val cipher = Cipher.getInstance(ReplayEnvelopeV1.CIPHER_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(ReplayEnvelopeV1.TAG_BYTES * 8, nonce))
        cipher.updateAAD(aad)
        return cipher.doFinal(plaintext)
    }

    fun gcmDecrypt(
        key: SecretKey,
        nonce: ByteArray,
        aad: ByteArray,
        ciphertextAndTag: ByteArray,
    ): ByteArray {
        val cipher = Cipher.getInstance(ReplayEnvelopeV1.CIPHER_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(ReplayEnvelopeV1.TAG_BYTES * 8, nonce))
        cipher.updateAAD(aad)
        return cipher.doFinal(ciphertextAndTag)
    }
}

/** Length-prefixed big-endian helpers used by tests. */
internal fun intToBigEndian(value: Int): ByteArray =
    ByteBuffer.allocate(4).putInt(value).array()

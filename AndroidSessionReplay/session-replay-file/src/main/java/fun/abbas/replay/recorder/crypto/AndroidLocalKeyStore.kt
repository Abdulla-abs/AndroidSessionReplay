package `fun`.abbas.replay.recorder.crypto

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Result of wrapping a DEK with the Android Keystore LRK.
 * [nonce] is Keystore-generated (required when randomizedEncryptionRequired=true).
 */
data class LocalWrapResult(
    val nonce: ByteArray,
    val wrappedDek: ByteArray,
)

/**
 * Android Keystore Local Recovery Key (LRK). Only component allowed to use AndroidKeyStore provider.
 */
class AndroidLocalKeyStore(
    private val alias: String = ReplayEnvelopeV1.LOCAL_KEY_ALIAS,
) {
    fun ensureKey(): Result<SecretKey> = runCatching {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(alias, null) as? SecretKey
        if (existing != null) return@runCatching existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setKeySize(ReplayEnvelopeV1.DEK_BYTES * 8)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .setUserAuthenticationRequired(false)
            .build()
        keyGenerator.init(spec)
        keyGenerator.generateKey()
    }.recoverCatching { error ->
        throw EnvelopeError.KeyStoreUnavailable(error.message ?: "Keystore init failed")
    }

    /**
     * Wraps [dek] using a Keystore-chosen GCM IV (do not supply a caller nonce —
     * [KeyGenParameterSpec.setRandomizedEncryptionRequired] forbids it).
     */
    fun wrapDek(
        dek: ByteArray,
        aad: ByteArray,
    ): Result<LocalWrapResult> {
        val key = ensureKey().getOrElse { return Result.failure(it) }
        return runCatching {
            val cipher = Cipher.getInstance(ReplayEnvelopeV1.CIPHER_TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.updateAAD(aad)
            val wrapped = cipher.doFinal(dek)
            val nonce = cipher.iv
                ?: throw EnvelopeError.KeyStoreUnavailable("Keystore did not return GCM IV")
            require(nonce.size == ReplayEnvelopeV1.NONCE_BYTES) {
                "unexpected Keystore IV length ${nonce.size}"
            }
            LocalWrapResult(nonce = nonce.copyOf(), wrappedDek = wrapped)
        }.recoverCatching { error ->
            throw EnvelopeError.KeyStoreUnavailable(error.message ?: "Keystore wrap failed")
        }
    }

    fun unwrapDek(
        wrappedDek: ByteArray,
        nonce: ByteArray,
        aad: ByteArray,
        keyAlias: String = alias,
    ): Result<ByteArray> {
        return try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val key = keyStore.getKey(keyAlias, null) as? SecretKey
                ?: return Result.failure(EnvelopeError.KeyStoreUnavailable("local key missing"))
            val cipher = Cipher.getInstance(ReplayEnvelopeV1.CIPHER_TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                key,
                GCMParameterSpec(ReplayEnvelopeV1.TAG_BYTES * 8, nonce),
            )
            cipher.updateAAD(aad)
            Result.success(cipher.doFinal(wrappedDek))
        } catch (error: EnvelopeError) {
            Result.failure(error)
        } catch (_: Exception) {
            Result.failure(EnvelopeError.InvalidKeyOrCorruptEnvelope())
        }
    }

    fun deleteKeyForTests() {
        runCatching {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(alias)) {
                keyStore.deleteEntry(alias)
            }
        }
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    }
}

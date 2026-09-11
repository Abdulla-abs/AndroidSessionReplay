package `fun`.abbas.replay.recorder.crypto

import `fun`.abbas.replay.recorder.api.ReplayPortableKeyMaterial
import java.security.SecureRandom
import java.util.Arrays

/**
 * Source-compatible alias for the API [fun.abbas.replay.recorder.api.ReplayPortableKeyProvider] port.
 * Prefer importing from `fun.abbas.replay.recorder.api`.
 */
typealias ReplayPortableKeyProvider = `fun`.abbas.replay.recorder.api.ReplayPortableKeyProvider

/**
 * Acquires a PAK from [provider], runs [block], then always destroys the acquired instance.
 * Delegates to the API helper of the same name.
 */
inline fun <T> withAcquiredPortableKey(
    provider: ReplayPortableKeyProvider,
    block: (ReplayPortableKeyMaterial) -> T,
): T = `fun`.abbas.replay.recorder.api.withAcquiredPortableKey(provider, block)

/**
 * Portable Access Key (PAK): 32 random bytes, Base64URL without padding (43 chars).
 * Never log, Bundle, Intent, or persist adjacent to the replay file.
 *
 * Implements the API [ReplayPortableKeyMaterial] contract used by encrypted start.
 */
class ReplayPortableKey private constructor(
    private val secret: ReplaySecret,
) : ReplayPortableKeyMaterial {
    fun encodeBase64Url(destination: Appendable) {
        secret.withBytes { bytes ->
            ReplayBase64Url.encodeTo(destination, bytes)
        }
    }

    fun encodeBase64Url(): String {
        val sb = StringBuilder(43)
        encodeBase64Url(sb)
        return sb.toString()
    }

    /** Defensive copy of raw key bytes; caller must [ReplaySecret.wipe] the result. */
    override fun copyBytes(): ByteArray = secret.copyBytes()

    /**
     * Independent key instance with copied material. Caller owns the result and must [destroy] it.
     * Useful for [ReplayPortableKeyProvider] so [PreparedEncryptionSession.prepare] can work from a
     * disposable copy while the long-lived PAK remains usable for encode/export.
     */
    fun copyForUse(): ReplayPortableKey {
        val bytes = copyBytes()
        return try {
            ReplayPortableKey(ReplaySecret.wrap(bytes))
        } finally {
            ReplaySecret.wipe(bytes)
        }
    }

    override fun close() {
        secret.destroy()
    }

    override fun destroy() {
        secret.destroy()
    }

    fun isDestroyed(): Boolean = secret.isDestroyed()

    companion object {
        const val KEY_BYTES = ReplayEnvelopeV1.DEK_BYTES
        const val ENCODED_LENGTH = 43

        fun generate(random: SecureRandom = SecureRandom()): ReplayPortableKey =
            ReplayPortableKey(ReplaySecret.random(KEY_BYTES, random))

        fun decodeBase64Url(value: CharArray): Result<ReplayPortableKey> {
            if (value.size != ENCODED_LENGTH) {
                return Result.failure(
                    EnvelopeError.MalformedEnvelope("portable key length must be $ENCODED_LENGTH"),
                )
            }
            return try {
                val decoded = ReplayBase64Url.decode(value)
                if (decoded.size != KEY_BYTES) {
                    ReplaySecret.wipe(decoded)
                    return Result.failure(
                        EnvelopeError.MalformedEnvelope("portable key must decode to $KEY_BYTES bytes"),
                    )
                }
                Result.success(ReplayPortableKey(ReplaySecret.wrap(decoded)).also {
                    ReplaySecret.wipe(decoded)
                })
            } catch (error: Exception) {
                Result.failure(EnvelopeError.MalformedEnvelope("invalid portable key encoding"))
            } finally {
                Arrays.fill(value, '\u0000')
            }
        }

        fun decodeBase64Url(value: String): Result<ReplayPortableKey> =
            decodeBase64Url(value.toCharArray())

        /** Test / vector helper — copies [bytes]. */
        fun fromBytes(bytes: ByteArray): Result<ReplayPortableKey> {
            if (bytes.size != KEY_BYTES) {
                return Result.failure(
                    EnvelopeError.MalformedEnvelope("portable key must be $KEY_BYTES bytes"),
                )
            }
            return Result.success(ReplayPortableKey(ReplaySecret.wrap(bytes)))
        }
    }
}

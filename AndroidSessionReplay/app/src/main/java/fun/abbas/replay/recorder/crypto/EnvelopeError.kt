package `fun`.abbas.replay.recorder.crypto

/**
 * Envelope errors. External messages must not include keys, nonces, tags, or plaintext.
 */
sealed class EnvelopeError(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    class UnsupportedEnvelopeVersion(val version: Int) :
        EnvelopeError("Unsupported envelope version: $version")

    class MalformedEnvelope(reason: String = "malformed envelope") :
        EnvelopeError(reason)

    class NoSupportedKeySlot :
        EnvelopeError("No supported key slot available")

    class PortableKeyRequired :
        EnvelopeError("Portable access key required")

    class InvalidKeyOrCorruptEnvelope :
        EnvelopeError("Invalid key or corrupt envelope")

    class EnvelopeTooLarge(val size: Long, val max: Long) :
        EnvelopeError("Envelope exceeds size limit")

    class HeaderTooLarge(val size: Int, val max: Int) :
        EnvelopeError("Envelope header exceeds size limit")

    class KeyStoreUnavailable(reason: String = "Android Keystore unavailable") :
        EnvelopeError(reason)

    class EncryptionFailed(reason: String = "Encryption failed", cause: Throwable? = null) :
        EnvelopeError(reason, cause)

    class EncryptedIntegrityFailed(reason: String = "Encrypted integrity check failed", cause: Throwable? = null) :
        EnvelopeError(reason, cause)

    class PlaintextOutputForbidden :
        EnvelopeError("Plaintext output is forbidden for this path")
}

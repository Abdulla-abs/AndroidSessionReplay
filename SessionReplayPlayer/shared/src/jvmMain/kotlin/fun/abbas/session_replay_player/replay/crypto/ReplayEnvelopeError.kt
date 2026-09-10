package `fun`.abbas.session_replay_player.replay.crypto

import `fun`.abbas.replay.protocol.ReplayPayloadFormat

sealed class ReplayEnvelopeError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class UnsupportedEnvelopeVersion(val version: Int) :
        ReplayEnvelopeError("Unsupported envelope version: $version")

    class MalformedEnvelope(reason: String = "malformed envelope") :
        ReplayEnvelopeError(reason)

    class NoSupportedKeySlot : ReplayEnvelopeError("No supported key slot available")

    class PortableKeyRequired : ReplayEnvelopeError("Portable access key required")

    class InvalidKeyOrCorruptEnvelope : ReplayEnvelopeError("Invalid key or corrupt envelope")

    class EnvelopeTooLarge(val size: Long, val max: Long) :
        ReplayEnvelopeError("Envelope exceeds size limit")

    class HeaderTooLarge(val size: Int, val max: Int) :
        ReplayEnvelopeError("Envelope header exceeds size limit")

    /**
     * Decryption succeeded but the caller requested a representation that does not match
     * the sealed payload format (e.g. [EncryptedReplaySource.readText] on Protobuf).
     */
    class UnsupportedPayloadRepresentation(
        val expected: ReplayPayloadFormat,
        val actual: ReplayPayloadFormat,
    ) : ReplayEnvelopeError(
        "unsupported payload representation: expected ${expected.wireName}, got ${actual.wireName}",
    )
}

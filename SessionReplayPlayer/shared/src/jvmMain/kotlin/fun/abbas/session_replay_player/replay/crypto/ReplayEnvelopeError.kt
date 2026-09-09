package `fun`.abbas.session_replay_player.replay.crypto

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
}

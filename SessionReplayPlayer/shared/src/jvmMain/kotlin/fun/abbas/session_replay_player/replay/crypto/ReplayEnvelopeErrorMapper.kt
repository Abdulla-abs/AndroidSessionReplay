package `fun`.abbas.session_replay_player.replay.crypto

import `fun`.abbas.session_replay_player.replay.ReplayCore
import `fun`.abbas.session_replay_player.replay.decoder.ReplayDecodeError

object ReplayEnvelopeErrorMapper {
    fun map(error: Throwable): String = when (error) {
        is ReplayEnvelopeError.InvalidKeyOrCorruptEnvelope,
        is ReplayEnvelopeError.MalformedEnvelope,
        is ReplayEnvelopeError.NoSupportedKeySlot,
        -> "Invalid key or corrupt envelope"
        is ReplayEnvelopeError.UnsupportedPayloadRepresentation ->
            "Encrypted replay payload is ${error.actual.wireName}; open via decodeDocument"
        is ReplayEnvelopeError.UnsupportedEnvelopeVersion ->
            "Unsupported encrypted replay version"
        is ReplayEnvelopeError.EnvelopeTooLarge,
        is ReplayEnvelopeError.HeaderTooLarge,
        -> "Encrypted replay exceeds size limit"
        is ReplayEnvelopeError.PortableKeyRequired ->
            "Access key required"
        is ReplayDecodeError -> ReplayCore.mapErrorMessage(error)
        else -> error.message ?: "Unknown replay error"
    }
}

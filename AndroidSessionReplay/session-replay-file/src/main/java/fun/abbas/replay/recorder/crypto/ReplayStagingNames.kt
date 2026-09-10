package `fun`.abbas.replay.recorder.crypto

/**
 * Local on-disk staging names for encrypted recording.
 * Not part of the cross-endpoint wire protocol — see [fun.abbas.replay.protocol.ReplayPayloadFormat].
 */
object ReplayStagingNames {
    /** Plaintext payload sibling used only during encrypted finalize (never pending-recovered). */
    const val PAYLOAD_SUFFIX = ".payload.tmp"
}

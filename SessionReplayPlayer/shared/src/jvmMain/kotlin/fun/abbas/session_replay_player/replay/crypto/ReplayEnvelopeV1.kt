package `fun`.abbas.session_replay_player.replay.crypto

import `fun`.abbas.replay.protocol.ReplayPayloadFormat

object ReplayEnvelopeV1 {
    val MAGIC: ByteArray = "ASRENC01".toByteArray(Charsets.US_ASCII)
    const val ENVELOPE_ID = "android-session-replay-encrypted"
    const val VERSION = 1
    /** @deprecated Prefer [CONTENT_TYPE_JSON]. */
    val CONTENT_TYPE: String get() = ReplayPayloadFormat.CONTENT_TYPE_JSON
    val CONTENT_TYPE_JSON: String get() = ReplayPayloadFormat.CONTENT_TYPE_JSON
    val CONTENT_TYPE_PROTOBUF: String get() = ReplayPayloadFormat.CONTENT_TYPE_PROTOBUF
    const val CIPHER_NAME = "AES-256-GCM"
    const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"
    const val TAG_BYTES = 16
    const val NONCE_BYTES = 12
    const val DEK_BYTES = 32
    const val FILE_ID_BYTES = 16
    const val PREFIX_BYTES = 12
    const val MAX_HEADER_BYTES = 16_384
    const val MAX_KEY_SLOTS = 8
    const val MAX_SLOT_ID_CHARS = 64
    const val MAX_SLOT_TYPE_CHARS = 128
    const val MAX_BASE64_FIELD_CHARS = 128
    const val PORTABLE_SLOT_TYPE = "portable-key-aes256gcm-v1"
    const val DEK_WRAP_LABEL = "dek-wrap-v1"
    const val DEFAULT_PORTABLE_SLOT_ID = "portable-1"
    const val FIXED_OVERHEAD_BYTES: Long = (PREFIX_BYTES + TAG_BYTES).toLong()

    fun envelopeOverheadBytes(headerLength: Int): Long =
        FIXED_OVERHEAD_BYTES + headerLength.toLong()

    /** Physical file limit = JSON limit + max header + fixed overhead. */
    fun maxEnvelopeBytes(maxJsonBytes: Long): Long =
        maxJsonBytes + FIXED_OVERHEAD_BYTES + MAX_HEADER_BYTES
}

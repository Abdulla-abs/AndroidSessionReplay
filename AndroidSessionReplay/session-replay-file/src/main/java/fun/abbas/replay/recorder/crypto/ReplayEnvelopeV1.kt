package `fun`.abbas.replay.recorder.crypto

import `fun`.abbas.replay.protocol.ReplayPayloadFormat

/**
 * Frozen envelope v1 constants. Changing layout, AAD, or cipher requires a new envelope version.
 */
object ReplayEnvelopeV1 {
    val MAGIC: ByteArray = "ASRENC01".toByteArray(Charsets.US_ASCII)
    const val MAGIC_ASCII = "ASRENC01"
    const val ENVELOPE_ID = "android-session-replay-encrypted"
    const val VERSION = 1
    /** @deprecated Prefer [CONTENT_TYPE_JSON]; kept for call-site compatibility. */
    val CONTENT_TYPE: String get() = ReplayPayloadFormat.CONTENT_TYPE_JSON
    val CONTENT_TYPE_JSON: String get() = ReplayPayloadFormat.CONTENT_TYPE_JSON
    val CONTENT_TYPE_PROTOBUF: String get() = ReplayPayloadFormat.CONTENT_TYPE_PROTOBUF
    /** Plaintext payload staging for encrypted recordings (not scanned by pending recovery). */
    const val PAYLOAD_STAGE_SUFFIX = ReplayStagingNames.PAYLOAD_SUFFIX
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
    const val LOCAL_SLOT_TYPE = "android-keystore-aes256gcm-v1"
    const val DEK_WRAP_LABEL = "dek-wrap-v1"
    const val LOCAL_KEY_ALIAS = "session-replay-local-v1"
    const val DEFAULT_PORTABLE_SLOT_ID = "portable-1"
    const val DEFAULT_LOCAL_SLOT_ID = "android-local-1"
    const val ENC_EXTENSION = ".replay.enc"
    const val ENC_TEMP_SUFFIX = ".replay.enc.tmp"

    /** Fixed overhead excluding variable-length header JSON. */
    const val FIXED_OVERHEAD_BYTES: Long = (PREFIX_BYTES + TAG_BYTES).toLong()

    fun envelopeOverheadBytes(headerLength: Int): Long =
        FIXED_OVERHEAD_BYTES + headerLength.toLong()
}

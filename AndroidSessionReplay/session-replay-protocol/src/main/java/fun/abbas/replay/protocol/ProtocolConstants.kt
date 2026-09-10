package `fun`.abbas.replay.protocol

/**
 * Wire constants for `.replay.pb` (ASRP container).
 * Independent of JSON Format v1 (`android-session-replay` / version 1).
 */
object ProtocolConstants {
    const val MAGIC: String = "ASRP"
    val MAGIC_BYTES: ByteArray = byteArrayOf(
        'A'.code.toByte(),
        'S'.code.toByte(),
        'R'.code.toByte(),
        'P'.code.toByte(),
    )

    const val FORMAT: String = "android-session-replay-pb"
    const val VERSION: Int = 1
    const val CONTAINER_VERSION: Int = 1
    /** Baseline protocol: uncompressed chunk payloads only. */
    const val PROTOCOL_VERSION: Int = 1
    /**
     * Protocol that may emit gzip-compressed chunk payloads.
     * Writers that enable compression must advertise at least this version.
     */
    const val PROTOCOL_VERSION_WITH_COMPRESSION: Int = 2
    /** Highest protocol version this Reader accepts. */
    const val MAX_PROTOCOL_VERSION: Int = PROTOCOL_VERSION_WITH_COMPRESSION

    /** Reject length-prefixed chunks larger than this to avoid OOM on corrupt files. */
    const val MAX_CHUNK_BYTES: Int = 16 * 1024 * 1024

    /** Cap for gunzip output (same order as max chunk) to bound corrupt-file expansion. */
    const val MAX_UNCOMPRESSED_CHUNK_BYTES: Int = MAX_CHUNK_BYTES

    /** Fixed footer trailer magic (`ASRF`) for O(1) footer locate. */
    const val FOOTER_TRAILER_MAGIC: String = "ASRF"
    val FOOTER_TRAILER_MAGIC_BYTES: ByteArray = byteArrayOf(
        'A'.code.toByte(),
        'S'.code.toByte(),
        'R'.code.toByte(),
        'F'.code.toByte(),
    )
    /** Trailer = uint32 footer_record_length + magic. */
    const val FOOTER_TRAILER_BYTES: Int = 8
}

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
    const val PROTOCOL_VERSION: Int = 1

    /** Reject length-prefixed chunks larger than this to avoid OOM on corrupt files. */
    const val MAX_CHUNK_BYTES: Int = 16 * 1024 * 1024
}

package `fun`.abbas.replay.protocol

/**
 * Failures while reading or writing the ASRP length-prefixed container.
 */
sealed class ProtoWireException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    class InvalidMagic(
        message: String = "invalid ASRP magic",
    ) : ProtoWireException(message)

    class InvalidHeader(
        message: String,
        cause: Throwable? = null,
    ) : ProtoWireException(message, cause)

    class OversizedRecord(
        val length: Int,
        val maxBytes: Int,
    ) : ProtoWireException("record length $length exceeds max $maxBytes")

    class OversizedPayload(
        val length: Int,
        val maxBytes: Int,
    ) : ProtoWireException("uncompressed payload length $length exceeds max $maxBytes")

    class InvalidLength(
        val length: Int,
    ) : ProtoWireException("invalid record length $length")

    class Truncated(
        message: String = "truncated ASRP record",
        cause: Throwable? = null,
    ) : ProtoWireException(message, cause)

    class CorruptCrc(
        val sequence: Long,
        val expected: Int,
        val actual: Int,
    ) : ProtoWireException(
        "CRC mismatch for sequence=$sequence expected=0x${expected.toUInt().toString(16)} actual=0x${actual.toUInt().toString(16)}",
    )

    class CorruptContainer(
        message: String,
        cause: Throwable? = null,
    ) : ProtoWireException(message, cause)

    class InvalidDocument(
        message: String,
        cause: Throwable? = null,
    ) : ProtoWireException(message, cause)

    class InvalidChunk(
        message: String,
        cause: Throwable? = null,
    ) : ProtoWireException(message, cause)
}

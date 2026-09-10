package `fun`.abbas.replay.protocol

import java.security.MessageDigest

/** Shared framing helpers so writer/reader digest the same byte sequence. */
internal object ProtoWireFraming {
    fun intToBytes(value: Int): ByteArray =
        byteArrayOf(
            (value ushr 24).toByte(),
            (value ushr 16).toByte(),
            (value ushr 8).toByte(),
            value.toByte(),
        )

    fun newSha256(): MessageDigest = MessageDigest.getInstance("SHA-256")
}

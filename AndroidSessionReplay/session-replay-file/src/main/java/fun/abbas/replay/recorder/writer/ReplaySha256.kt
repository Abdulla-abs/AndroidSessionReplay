package `fun`.abbas.replay.recorder.writer

import java.security.MessageDigest

/**
 * SHA-256 helpers for Replay resource integrity.
 * Hex output is lowercase; comparisons are case-insensitive.
 */
object ReplaySha256 {
    private val HEX_64 = Regex("^[0-9a-fA-F]{64}$")

    fun hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { byte -> "%02x".format(byte) }
    }

    fun isValidHex(value: String): Boolean = HEX_64.matches(value)

    fun matches(expected: String, actualLowerHex: String): Boolean =
        actualLowerHex.equals(expected, ignoreCase = true)
}

package `fun`.abbas.replay.protocol

import java.security.MessageDigest
import java.util.Base64

/**
 * File-level resource deduplication helpers.
 * Dedup keys are SHA-256 of decoded payload bytes (not Base64 text).
 */
object ResourceContentHash {
    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { byte -> "%02x".format(byte) }
    }

    fun decodeBase64OrNull(data: String?): ByteArray? {
        if (data.isNullOrEmpty()) return null
        return try {
            Base64.getDecoder().decode(data)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    /**
     * @return true when [resourceBytes] should be written in full;
     * false when content was already stored (caller may write a metadata alias).
     */
    fun registerOrSkip(
        sha256: String,
        resourceBytes: ByteArray,
        resourcesByHash: HashMap<String, ByteArray>,
    ): Boolean {
        val existing = resourcesByHash[sha256]
        if (existing != null) {
            require(existing.contentEquals(resourceBytes)) {
                "resource hash collision or inconsistent resource payload for sha256=$sha256"
            }
            return false
        }
        resourcesByHash[sha256] = resourceBytes
        return true
    }
}

package `fun`.abbas.session_replay_player.replay.crypto

import java.util.Arrays
import java.util.Base64

object ReplayBase64Url {
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()

    fun encode(bytes: ByteArray): String = encoder.encodeToString(bytes)

    fun encodeTo(destination: Appendable, bytes: ByteArray) {
        destination.append(encode(bytes))
    }

    fun decode(value: String): ByteArray = decoder.decode(value)

    fun decode(chars: CharArray): ByteArray = decode(String(chars))

    fun tryDecode(value: String): Result<ByteArray> = runCatching { decode(value) }
}

class ReplaySecret private constructor(private val bytes: ByteArray) : AutoCloseable {
    @Volatile
    private var destroyed = false

    fun copyBytes(): ByteArray {
        check(!destroyed)
        return bytes.copyOf()
    }

    fun <T> useBytes(block: (ByteArray) -> T): T {
        check(!destroyed)
        return block(bytes)
    }

    override fun close() = destroy()

    fun destroy() {
        if (destroyed) return
        destroyed = true
        Arrays.fill(bytes, 0)
    }

    fun isDestroyed(): Boolean = destroyed

    companion object {
        fun wrap(bytes: ByteArray): ReplaySecret = ReplaySecret(bytes.copyOf())

        fun wipe(array: ByteArray?) {
            if (array != null) Arrays.fill(array, 0)
        }
    }
}

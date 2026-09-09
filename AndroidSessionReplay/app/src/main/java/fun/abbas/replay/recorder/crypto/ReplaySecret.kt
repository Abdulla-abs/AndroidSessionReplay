package `fun`.abbas.replay.recorder.crypto

import java.security.SecureRandom
import java.util.Arrays

/**
 * Wipeable sensitive byte buffer. JVM/ART cannot guarantee every internal copy is erased;
 * callers must still destroy buffers they own.
 */
class ReplaySecret private constructor(
    private val bytes: ByteArray,
) : AutoCloseable {
    @Volatile
    private var destroyed = false

    val size: Int get() = bytes.size

    fun isDestroyed(): Boolean = destroyed

    /** Returns a defensive copy; caller must destroy the result when finished. */
    fun copyBytes(): ByteArray {
        checkNotDestroyed()
        return bytes.copyOf()
    }

    fun withBytes(block: (ByteArray) -> Unit) {
        checkNotDestroyed()
        block(bytes)
    }

    fun <T> useBytes(block: (ByteArray) -> T): T {
        checkNotDestroyed()
        return block(bytes)
    }

    override fun close() {
        destroy()
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        Arrays.fill(bytes, 0)
    }

    private fun checkNotDestroyed() {
        check(!destroyed) { "secret already destroyed" }
    }

    companion object {
        fun wrap(bytes: ByteArray): ReplaySecret = ReplaySecret(bytes.copyOf())

        fun random(size: Int, random: SecureRandom = SecureRandom()): ReplaySecret {
            require(size > 0) { "size must be > 0" }
            val bytes = ByteArray(size)
            random.nextBytes(bytes)
            return ReplaySecret(bytes)
        }

        fun wipe(array: ByteArray?) {
            if (array != null) Arrays.fill(array, 0)
        }

        fun wipe(arrays: Array<out ByteArray?>) {
            for (array in arrays) wipe(array)
        }
    }
}

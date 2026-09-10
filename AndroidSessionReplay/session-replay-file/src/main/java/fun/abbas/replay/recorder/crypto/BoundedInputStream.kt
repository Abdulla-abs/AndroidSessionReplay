package `fun`.abbas.replay.recorder.crypto

import java.io.FilterInputStream
import java.io.InputStream

/**
 * Limits reads to exactly [maxBytes] from [input], then returns EOF.
 * Does not close [input] on its own close (caller owns the digest/file stream).
 */
internal class BoundedInputStream(
    input: InputStream,
    private val maxBytes: Long,
) : FilterInputStream(input) {
    private var remaining = maxBytes

    init {
        require(maxBytes >= 0L) { "maxBytes must be non-negative" }
    }

    override fun read(): Int {
        if (remaining <= 0L) return -1
        val value = super.read()
        if (value >= 0) remaining--
        return value
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (remaining <= 0L) return -1
        val toRead = minOf(len.toLong(), remaining).toInt()
        val n = super.read(b, off, toRead)
        if (n > 0) remaining -= n.toLong()
        return n
    }

    override fun skip(n: Long): Long {
        if (remaining <= 0L || n <= 0L) return 0L
        val skipped = super.skip(minOf(n, remaining))
        remaining -= skipped
        return skipped
    }

    override fun available(): Int =
        minOf(super.available().toLong(), remaining.coerceAtMost(Int.MAX_VALUE.toLong())).toInt()

    override fun close() {
        // Caller owns the underlying stream (DigestInputStream / FileInputStream).
    }
}

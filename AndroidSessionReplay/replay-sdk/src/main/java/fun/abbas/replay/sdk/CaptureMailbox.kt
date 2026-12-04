package `fun`.abbas.replay.sdk

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReferenceArray

/**
 * Bounded single-producer/single-consumer handoff. The consumer also owns [close].
 * Publication never acquires an Android MessageQueue monitor or calls consumer code.
 */
internal class CaptureMailbox<T : Any>(capacity: Int) {
    init { require(capacity > 0) }

    private val slots = AtomicReferenceArray<T?>(capacity)
    private val closed = AtomicBoolean()
    private var writeIndex = 0 // Producer only.
    private var readIndex = 0 // Consumer only.
    val isClosed: Boolean get() = closed.get()

    fun offer(value: T): Boolean {
        if (closed.get()) return false
        val index = writeIndex
        if (!slots.compareAndSet(index, null, value)) return false
        writeIndex = (index + 1) % slots.length()
        // close may run between the first check and publication. Do not retain a late result.
        if (closed.get()) {
            slots.compareAndSet(index, value, null)
            return false
        }
        return true
    }

    fun poll(): T? {
        val value = slots.getAndSet(readIndex, null) ?: return null
        readIndex = (readIndex + 1) % slots.length()
        return value
    }

    fun close() {
        closed.set(true)
        for (index in 0 until slots.length()) slots.set(index, null)
    }
}

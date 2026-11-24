package `fun`.abbas.replay.recorder.internal

import `fun`.abbas.replay.recorder.capture.CapturedTree
import kotlinx.serialization.json.JsonElement
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicLong

sealed interface RecorderTask {
    /** Lifecycle / forced full snapshots must not be silently dropped. */
    val critical: Boolean

    data class FullSnapshot(
        val timestampMs: Long,
        val tree: CapturedTree,
        override val critical: Boolean,
    ) : RecorderTask

    /** Shares immutable scene geometry; only sampled pixels and committed image IDs change. */
    data class ImageUpdate internal constructor(
        val timestampMs: Long,
        val tree: CapturedTree,
        internal val images: `fun`.abbas.replay.recorder.capture.image.CapturedImages,
        override val critical: Boolean = false,
    ) : RecorderTask

    /** Forces scene aggregator attach flush (new window visible). */
    data class WindowAttached(
        val timestampMs: Long,
        val tree: CapturedTree,
        override val critical: Boolean = true,
    ) : RecorderTask

    /** Forces scene aggregator detach flush (window gone). */
    data class WindowDetached(
        val timestampMs: Long,
        val windowId: String,
        override val critical: Boolean = true,
    ) : RecorderTask

    data class Event(
        val type: String,
        val timestampMs: Long,
        val payload: JsonElement? = null,
        override val critical: Boolean = true,
    ) : RecorderTask
}

private fun RecorderTask.releaseImageSample() {
    if (this is RecorderTask.ImageUpdate) images.samples.forEach { it.release() }
    (this as? RecorderTask.FullSnapshot)?.tree?.images?.samples?.forEach { it.release() }
}

sealed interface OfferResult {
    data object Accepted : OfferResult
    data object DroppedSample : OfferResult
    data object RejectedCritical : OfferResult
}

/**
 * Truly capacity-bounded queue between main-thread capture and the background writer.
 *
 * - Non-critical tasks are dropped when full.
 * - Critical tasks try to free space by evicting the oldest non-critical task.
 * - If the queue is full of critical tasks, critical offer fails ([OfferResult.RejectedCritical]).
 * - Shutdown is signaled separately so it cannot block or grow the queue.
 */
class RecordingTaskQueue(
    private val capacity: Int,
    private val onSizeChanged: ((Int) -> Unit)? = null,
) {
    init {
        require(capacity > 0) { "capacity must be > 0" }
    }

    private val lock = Any()
    private val deque = ArrayDeque<RecorderTask>(capacity)
    private val droppedSamples = AtomicLong(0)
    private val rejectedCritical = AtomicLong(0)
    private var peakSize = 0

    @Volatile
    private var shutdownRequested = false

    val droppedSampleCount: Long get() = droppedSamples.get()

    val rejectedCriticalCount: Long get() = rejectedCritical.get()

    val peak: Int
        get() = synchronized(lock) { peakSize }

    val size: Int
        get() = synchronized(lock) { deque.size }

    fun offer(task: RecorderTask): OfferResult = synchronized(lock) {
        if (shutdownRequested) {
            task.releaseImageSample()
            return if (task.critical) {
                rejectedCritical.incrementAndGet()
                OfferResult.RejectedCritical
            } else {
                OfferResult.DroppedSample
            }
        }
        if (!task.critical) {
            if (deque.size >= capacity) {
                task.releaseImageSample()
                droppedSamples.incrementAndGet()
                return OfferResult.DroppedSample
            }
            deque.addLast(task)
            noteSizeLocked()
            (lock as Object).notifyAll()
            return OfferResult.Accepted
        }

        if (deque.size < capacity) {
            deque.addLast(task)
            noteSizeLocked()
            (lock as Object).notifyAll()
            return OfferResult.Accepted
        }

        val iterator = deque.iterator()
        var evicted = false
        while (iterator.hasNext()) {
            val existing = iterator.next()
            if (!existing.critical) {
                iterator.remove()
                existing.releaseImageSample()
                droppedSamples.incrementAndGet()
                evicted = true
                break
            }
        }
        if (!evicted) {
            task.releaseImageSample()
            rejectedCritical.incrementAndGet()
            return OfferResult.RejectedCritical
        }
        deque.addLast(task)
        noteSizeLocked()
        (lock as Object).notifyAll()
        return OfferResult.Accepted
    }

    private fun noteSizeLocked() {
        val current = deque.size
        if (current > peakSize) {
            peakSize = current
        }
        onSizeChanged?.invoke(current)
    }

    fun requestShutdown() = synchronized(lock) {
        shutdownRequested = true
        (lock as Object).notifyAll()
    }

    /**
     * @return next task, or `null` when shutdown was requested and the queue is empty.
     */
    fun poll(timeoutMs: Long): RecorderTask? = synchronized(lock) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (deque.isEmpty()) {
            if (shutdownRequested) return null
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0L) return null
            (lock as Object).wait(remaining)
        }
        return deque.removeFirst()
    }

    fun drainTo(destination: MutableCollection<RecorderTask>) = synchronized(lock) {
        while (deque.isNotEmpty()) {
            destination.add(deque.removeFirst())
        }
    }

    fun isShutdownRequested(): Boolean = shutdownRequested

    fun clear() = synchronized(lock) {
        deque.forEach { it.releaseImageSample() }
        deque.clear()
        peakSize = 0
        shutdownRequested = false
        (lock as Object).notifyAll()
    }
}

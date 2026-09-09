package `fun`.abbas.replay.recorder.internal

import android.os.Debug
import `fun`.abbas.replay.recorder.api.RecordingPerformanceSummary
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Mutable collector attached to one recording session.
 * Counters are atomic so main-thread capture and writer-thread finalize can update safely.
 */
class RecordingPerformanceMetrics(
    val queueCapacity: Int,
) {
    val capture = TimingHistogram()
    val signature = TimingHistogram()
    val preDraw = TimingHistogram()

    private val fullSnapshotCount = AtomicInteger(0)
    private val queuePeak = AtomicInteger(0)
    private val rejectedCriticalCount = AtomicLong(0)
    private val finalizeTimeMs = AtomicLong(0)

    val javaHeapStartBytes: Long = usedJavaHeapBytes()
    val nativeHeapStartBytes: Long = Debug.getNativeHeapAllocatedSize()

    fun noteQueueSize(size: Int) {
        queuePeak.accumulateAndGet(size) { current, next -> maxOf(current, next) }
    }

    fun noteRejectedCritical() {
        rejectedCriticalCount.incrementAndGet()
    }

    fun noteFullSnapshot() {
        fullSnapshotCount.incrementAndGet()
    }

    fun mergeQueuePeak(peak: Int) {
        noteQueueSize(peak)
    }

    fun mergeRejectedCriticalCount(count: Long) {
        rejectedCriticalCount.accumulateAndGet(count) { current, next -> maxOf(current, next) }
    }

    fun setFinalizeTimeMs(value: Long) {
        finalizeTimeMs.set(value.coerceAtLeast(0L))
    }

    fun buildSummary(): RecordingPerformanceSummary {
        val javaEnd = usedJavaHeapBytes()
        val nativeEnd = Debug.getNativeHeapAllocatedSize()
        return RecordingPerformanceSummary(
            fullSnapshotCount = fullSnapshotCount.get(),
            queueCapacity = queueCapacity,
            queuePeak = queuePeak.get(),
            rejectedCriticalCount = rejectedCriticalCount.get(),
            capture = capture.snapshot(),
            signature = signature.snapshot(),
            preDraw = preDraw.snapshot(),
            finalizeTimeMs = finalizeTimeMs.get(),
            javaHeapStartBytes = javaHeapStartBytes,
            javaHeapEndBytes = javaEnd,
            javaHeapDeltaBytes = javaEnd - javaHeapStartBytes,
            nativeHeapStartBytes = nativeHeapStartBytes,
            nativeHeapEndBytes = nativeEnd,
            nativeHeapDeltaBytes = nativeEnd - nativeHeapStartBytes,
        )
    }

    private fun usedJavaHeapBytes(): Long {
        val runtime = Runtime.getRuntime()
        return runtime.totalMemory() - runtime.freeMemory()
    }
}

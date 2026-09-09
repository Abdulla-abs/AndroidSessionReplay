package `fun`.abbas.replay.recorder.internal

import `fun`.abbas.replay.recorder.api.RecordingStopReason
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Schedules delayed/repeating limit checks without holding Activity references.
 */
interface LimitTaskScheduler {
    fun schedule(delayMs: Long, token: Any, action: () -> Unit)
    fun cancel(token: Any)
    fun cancelAll()
}

/**
 * Duration deadline + periodic disk checks. First limit callback wins; further schedules stop.
 *
 * [scheduler] must not be the main looper: [checkDisk] runs storage probes synchronously on the
 * scheduled thread. Callers should hop [onLimit] back to the main thread when requesting stop.
 */
class RecordingLimitMonitor(
    private val maxDurationMs: Long,
    private val diskCheckIntervalMs: Long,
    private val minFreeDiskBytes: Long,
    private val storageProbe: ReplayStorageProbe,
    private val directory: () -> File?,
    private val estimatedDocumentBytes: () -> Long,
    private val onLimit: (RecordingStopReason) -> Unit,
    private val scheduler: LimitTaskScheduler,
) {
    private val durationToken = Any()
    private val diskToken = Any()
    private val triggered = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)

    fun start() {
        cancelled.set(false)
        triggered.set(false)
        scheduler.schedule(maxDurationMs, durationToken) {
            fire(RecordingStopReason.DurationLimit)
        }
        scheduleDiskCheck()
    }

    fun cancel() {
        cancelled.set(true)
        scheduler.cancel(durationToken)
        scheduler.cancel(diskToken)
    }

    private fun scheduleDiskCheck() {
        if (cancelled.get() || triggered.get()) return
        scheduler.schedule(diskCheckIntervalMs, diskToken) {
            if (cancelled.get() || triggered.get()) return@schedule
            checkDisk()
            scheduleDiskCheck()
        }
    }

    private fun checkDisk() {
        val dir = directory() ?: return
        val estimated = estimatedDocumentBytes().coerceAtLeast(0L)
        val required = safeRequiredBytes(estimated, minFreeDiskBytes) ?: run {
            fire(RecordingStopReason.LowDiskSpace)
            return
        }
        val check = requireUsableSpace(storageProbe, dir, required)
        if (check.isFailure) {
            fire(RecordingStopReason.LowDiskSpace)
        }
    }

    private fun fire(reason: RecordingStopReason) {
        if (cancelled.get()) return
        if (!triggered.compareAndSet(false, true)) return
        scheduler.cancel(durationToken)
        scheduler.cancel(diskToken)
        onLimit(reason)
    }
}

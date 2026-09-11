package `fun`.abbas.replay.recorder.api

/**
 * Aggregate recorder performance metrics for one recording session.
 * Values are computed with a monotonic clock; no per-frame payloads are retained.
 */
data class RecordingPerformanceSummary(
    val fullSnapshotCount: Int,
    val queueCapacity: Int,
    val queuePeak: Int,
    val rejectedCriticalCount: Long,
    val capture: TimingStats,
    val signature: TimingStats,
    val preDraw: TimingStats,
    val finalizeTimeMs: Long,
    val javaHeapStartBytes: Long,
    val javaHeapEndBytes: Long,
    val javaHeapDeltaBytes: Long,
    /** Heap sample taken after writer drain and before segment assemble / JSON encode. */
    val javaHeapBeforeFinalizeBytes: Long = javaHeapEndBytes,
    /** Recording-period growth only: beforeFinalize - start. Excludes finalize assemble peak. */
    val javaHeapRecordingDeltaBytes: Long = javaHeapDeltaBytes,
    val nativeHeapStartBytes: Long,
    val nativeHeapEndBytes: Long,
    val nativeHeapDeltaBytes: Long,
)

data class TimingStats(
    val count: Long,
    val averageMs: Double,
    val p50Ms: Double,
    val p95Ms: Double,
    val maxMs: Double,
) {
    companion object {
        val EMPTY = TimingStats(
            count = 0,
            averageMs = 0.0,
            p50Ms = 0.0,
            p95Ms = 0.0,
            maxMs = 0.0,
        )
    }
}

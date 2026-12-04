package `fun`.abbas.replay.sdk

/** Soft budget: finish an atomic scene, then yield before starting more main-thread work. */
internal class CaptureBudget(val millis: Long) {
    init { require(millis in 1..100) }
    fun exhausted(elapsedNanos: Long) = elapsedNanos >= millis * 1_000_000L
    fun delayAfter(elapsedNanos: Long): Long =
        if (exhausted(elapsedNanos)) (elapsedNanos / 1_000_000L * 4).coerceIn(100L, 1_000L) else 100L
}

/** Cumulative per-session nanoseconds. Text time is a subset of scene time, not an extra phase. */
data class CapturePerformanceDiagnostics(
    val sceneNanos: Long,
    val maxSceneNanos: Long,
    val textNanos: Long,
    val imageNanos: Long,
    val maxImageNanos: Long,
    val imageJobs: Long,
    val budgetOverruns: Long,
    val backpressureSkips: Long,
    val textCacheHits: Long,
    val visitedViews: Long,
)

internal class CapturePerformance {
    var sceneNanos = 0L
    var maxSceneNanos = 0L
    var textNanos = 0L
    var imageNanos = 0L
    var maxImageNanos = 0L
    var imageJobs = 0L
    var budgetOverruns = 0L
    var backpressureSkips = 0L
    var textCacheHits = 0L
    var visitedViews = 0L
    fun snapshot() = CapturePerformanceDiagnostics(sceneNanos, maxSceneNanos, textNanos,
        imageNanos, maxImageNanos, imageJobs, budgetOverruns, backpressureSkips, textCacheHits, visitedViews)
}

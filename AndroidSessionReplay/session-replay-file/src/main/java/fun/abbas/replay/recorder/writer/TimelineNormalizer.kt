package `fun`.abbas.replay.recorder.writer

/**
 * Ensures frame/event timestamps are non-negative and non-decreasing
 * relative to recording start (monotonic clock).
 */
class TimelineNormalizer(
    private val maxDurationMs: Long,
) {
    private var lastFrameMs: Long = -1L
    private var lastEventMs: Long = -1L

    fun normalizeFrame(rawMs: Long): Long = normalize(rawMs, lastFrameMs).also { lastFrameMs = it }

    fun normalizeEvent(rawMs: Long): Long = normalize(rawMs, lastEventMs).also { lastEventMs = it }

    private fun normalize(rawMs: Long, lastMs: Long): Long {
        require(rawMs <= maxDurationMs) {
            "timestamp $rawMs exceeds maxDurationMs=$maxDurationMs"
        }
        val clamped = rawMs.coerceAtLeast(0L)
        return if (lastMs < 0L) clamped else maxOf(clamped, lastMs)
    }

    fun reset() {
        lastFrameMs = -1L
        lastEventMs = -1L
    }
}

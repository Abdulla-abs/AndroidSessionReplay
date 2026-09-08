package `fun`.abbas.session_replay_player.replay.timeline

import `fun`.abbas.session_replay_player.replay.model.DiffFrame
import `fun`.abbas.session_replay_player.replay.model.FullSnapshotFrame
import `fun`.abbas.session_replay_player.replay.model.ReplayFrame
import `fun`.abbas.session_replay_player.replay.model.ScreenshotFrame

/**
 * Time index over [ReplayFrame]s for Full Snapshot segments and Diff / Screenshot lookup.
 */
class SnapshotIndex(
    private val frames: List<ReplayFrame>,
) {
    data class IndexedFull(
        val frameIndex: Int,
        val frame: FullSnapshotFrame,
    )

    data class IndexedDiff(
        val frameIndex: Int,
        val frame: DiffFrame,
    )

    data class IndexedScreenshot(
        val frameIndex: Int,
        val frame: ScreenshotFrame,
    )

    val fullSnapshots: List<IndexedFull> = frames.mapIndexedNotNull { index, frame ->
        (frame as? FullSnapshotFrame)?.let { IndexedFull(index, it) }
    }

    /**
     * Distinct frame timestamps in ascending order (Full, Diff, and Screenshot).
     * Used for previous/next frame stepping in the player.
     *
     * Stepping includes Screenshot timestamps so analysts can land on capture points;
     * the status chip reports [fun.abbas.session_replay_player.replay.model.ReplayFrameKind.Screenshot]
     * only when no Full/Diff shares that exact timestamp.
     */
    val frameTimestamps: List<Long> = frames.map { it.timestampMs }.distinct().sorted()

    private val screenshots: List<IndexedScreenshot> = frames.mapIndexedNotNull { index, frame ->
        (frame as? ScreenshotFrame)?.let { IndexedScreenshot(index, it) }
    }

    /** Largest frame timestamp strictly less than [positionMs], or null. */
    fun previousFrameTimestamp(positionMs: Long): Long? {
        val index = findLastIndexStrictlyLessThan(frameTimestamps, positionMs) { it }
        return if (index < 0) null else frameTimestamps[index]
    }

    /** Smallest frame timestamp strictly greater than [positionMs], or null. */
    fun nextFrameTimestamp(positionMs: Long): Long? {
        val index = findFirstIndexGreaterThan(frameTimestamps, positionMs) { it }
        return if (index < 0) null else frameTimestamps[index]
    }

    /** True when a Screenshot frame exists at exactly [positionMs]. */
    fun hasScreenshotAtExact(positionMs: Long): Boolean =
        screenshots.any { it.frame.timestampMs == positionMs }

    /** True when a Full Snapshot exists at exactly [positionMs]. */
    fun hasFullAtExact(positionMs: Long): Boolean =
        fullSnapshots.any { it.frame.timestampMs == positionMs }

    /** True when a Diff frame exists at exactly [positionMs]. */
    fun hasDiffAtExact(positionMs: Long): Boolean =
        frames.any { it is DiffFrame && it.timestampMs == positionMs }

    /**
     * Screenshot frame at [positionMs] with no co-timed Full/Diff — used for status chip.
     */
    fun isScreenshotOnlyAt(positionMs: Long): Boolean =
        hasScreenshotAtExact(positionMs) &&
            !hasFullAtExact(positionMs) &&
            !hasDiffAtExact(positionMs)

    fun lastFullSnapshotAt(positionMs: Long): IndexedFull? {
        val index = findLastIndex(fullSnapshots, positionMs) { it.frame.timestampMs }
        return if (index < 0) null else fullSnapshots[index]
    }

    fun nextFullSnapshotAfter(frameIndex: Int): IndexedFull? =
        fullSnapshots.firstOrNull { it.frameIndex > frameIndex }

    /**
     * Diff frames after [fullFrameIndex] and before the next Full Snapshot,
     * with timestamp <= [positionMs].
     */
    fun diffsInSegmentUpTo(fullFrameIndex: Int, positionMs: Long): List<IndexedDiff> {
        val nextFull = nextFullSnapshotAfter(fullFrameIndex)?.frameIndex ?: frames.size
        val result = ArrayList<IndexedDiff>()
        for (i in (fullFrameIndex + 1) until nextFull) {
            val frame = frames[i]
            if (frame is DiffFrame && frame.timestampMs <= positionMs) {
                result += IndexedDiff(i, frame)
            }
        }
        return result
    }

    fun lastDiffTimestampInSegment(fullFrameIndex: Int, positionMs: Long): Long? =
        diffsInSegmentUpTo(fullFrameIndex, positionMs).lastOrNull()?.frame?.timestampMs

    fun screenshotAt(positionMs: Long): IndexedScreenshot? {
        val index = findLastIndex(screenshots, positionMs) { it.frame.timestampMs }
        return if (index < 0) null else screenshots[index]
    }

    private fun <T> findFirstIndexGreaterThan(
        items: List<T>,
        positionMs: Long,
        timestampOf: (T) -> Long,
    ): Int {
        var low = 0
        var high = items.lastIndex
        var result = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            val timestamp = timestampOf(items[mid])
            if (timestamp > positionMs) {
                result = mid
                high = mid - 1
            } else {
                low = mid + 1
            }
        }
        return result
    }

    /** Largest index with timestampOf(item) < positionMs (no positionMs - 1 overflow). */
    private fun <T> findLastIndexStrictlyLessThan(
        items: List<T>,
        positionMs: Long,
        timestampOf: (T) -> Long,
    ): Int {
        var low = 0
        var high = items.lastIndex
        var result = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            val timestamp = timestampOf(items[mid])
            if (timestamp < positionMs) {
                result = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return result
    }

    private fun <T> findLastIndex(
        items: List<T>,
        positionMs: Long,
        timestampOf: (T) -> Long,
    ): Int {
        var low = 0
        var high = items.lastIndex
        var result = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            val timestamp = timestampOf(items[mid])
            if (timestamp <= positionMs) {
                result = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return result
    }
}

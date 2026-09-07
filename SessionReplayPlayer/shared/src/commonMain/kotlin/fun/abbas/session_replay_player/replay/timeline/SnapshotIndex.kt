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

    private val screenshots: List<IndexedScreenshot> = frames.mapIndexedNotNull { index, frame ->
        (frame as? ScreenshotFrame)?.let { IndexedScreenshot(index, it) }
    }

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

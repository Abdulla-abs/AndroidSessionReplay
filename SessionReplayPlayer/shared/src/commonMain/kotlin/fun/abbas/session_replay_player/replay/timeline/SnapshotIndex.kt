package `fun`.abbas.session_replay_player.replay.timeline

import `fun`.abbas.session_replay_player.replay.model.DiffFrame
import `fun`.abbas.session_replay_player.replay.model.FullSnapshotFrame
import `fun`.abbas.session_replay_player.replay.model.ReplayFrame
import `fun`.abbas.session_replay_player.replay.model.SceneSnapshotFrame
import `fun`.abbas.session_replay_player.replay.model.ScreenshotFrame
import `fun`.abbas.session_replay_player.replay.model.WindowDiffFrame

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

    data class IndexedScene(
        val frameIndex: Int,
        val frame: SceneSnapshotFrame,
    )

    data class IndexedDiff(
        val frameIndex: Int,
        val frame: DiffFrame,
    )

    data class IndexedScreenshot(
        val frameIndex: Int,
        val frame: ScreenshotFrame,
    )

    data class IndexedWindowDiff(val frameIndex: Int, val frame: WindowDiffFrame)

    val fullSnapshots: List<IndexedFull> = frames.mapIndexedNotNull { index, frame ->
        (frame as? FullSnapshotFrame)?.let { IndexedFull(index, it) }
    }

    /** Full Snapshots that have at least one renderable root (non-zero visible area). */
    val renderableFullSnapshots: List<IndexedFull> = fullSnapshots.filter { it.frame.hasRenderableRoot() }

    val sceneSnapshots: List<IndexedScene> = frames.mapIndexedNotNull { index, frame ->
        (frame as? SceneSnapshotFrame)?.let { IndexedScene(index, it) }
    }

    /** True when the document uses SceneSnapshotFrame as the primary structure source. */
    val hasSceneSnapshots: Boolean get() = sceneSnapshots.isNotEmpty()

    /**
     * Distinct frame timestamps in ascending order (Full, Diff, Screenshot, and Scene).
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
        fullSnapshots.any { it.frame.timestampMs == positionMs } ||
            sceneSnapshots.any { it.frame.timestampMs == positionMs }

    /** True when a Diff or WindowDiff frame exists at exactly [positionMs]. */
    fun hasDiffAtExact(positionMs: Long): Boolean =
        frames.any {
            (it is DiffFrame || it is WindowDiffFrame) && it.timestampMs == positionMs
        }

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

    /**
     * Latest Full Snapshot at or before [positionMs] that has a renderable root.
     * Historical zero-sized Full frames fall back to the previous valid scene
     * (while [skippedInvalidFullAt] still exposes the newer screenId for the player).
     */
    fun lastRenderableFullSnapshotAt(positionMs: Long): IndexedFull? {
        val index = findLastIndex(renderableFullSnapshots, positionMs) { it.frame.timestampMs }
        return if (index < 0) null else renderableFullSnapshots[index]
    }

    /**
     * When [positionMs] lands on (or after) a non-renderable Full that is newer than the
     * last renderable Full, returns that skipped frame so callers can adopt its screenId
     * and surface a diagnostic banner.
     */
    fun skippedInvalidFullAt(positionMs: Long): IndexedFull? {
        val lastAny = lastFullSnapshotAt(positionMs) ?: return null
        if (lastAny.frame.hasRenderableRoot()) return null
        val lastGood = lastRenderableFullSnapshotAt(positionMs)
        if (lastGood != null && lastGood.frameIndex >= lastAny.frameIndex) return null
        return lastAny
    }

    fun lastSceneSnapshotAt(positionMs: Long): IndexedScene? {
        val index = findLastIndex(sceneSnapshots, positionMs) { it.frame.timestampMs }
        return if (index < 0) null else sceneSnapshots[index]
    }

    fun nextFullSnapshotAfter(frameIndex: Int): IndexedFull? =
        fullSnapshots.firstOrNull { it.frameIndex > frameIndex }

    fun nextRenderableFullSnapshotAfter(frameIndex: Int): IndexedFull? =
        renderableFullSnapshots.firstOrNull { it.frameIndex > frameIndex }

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

    fun windowDiffsInSegmentUpTo(fullFrameIndex: Int, positionMs: Long): List<IndexedWindowDiff> {
        val nextBoundary = frames.indices.firstOrNull { i ->
            i > fullFrameIndex &&
                (frames[i] is FullSnapshotFrame || frames[i] is SceneSnapshotFrame)
        } ?: frames.size
        val result = ArrayList<IndexedWindowDiff>()
        for (i in (fullFrameIndex + 1) until nextBoundary) {
            val frame = frames[i]
            if (frame is WindowDiffFrame && frame.timestampMs <= positionMs) {
                result += IndexedWindowDiff(i, frame)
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

/**
 * True when this Full should drive timeline resolution.
 *
 * Only historical "roots exist but none are drawable" frames (typical 0×0 decor)
 * are treated as non-renderable. Empty `nodes` / multi-window scaffolding must
 * remain valid so future protocol semantics and WindowDiff bases are preserved.
 */
internal fun FullSnapshotFrame.hasRenderableRoot(): Boolean {
    if (windows.isNotEmpty() || windowId != null) return true
    val roots = nodes.filter { it.parentId == null }
    if (roots.isEmpty()) return true
    return roots.any { node ->
        node.visibility.equals("visible", ignoreCase = true) &&
            node.right > node.left &&
            node.bottom > node.top &&
            node.alpha > 0.0
    }
}

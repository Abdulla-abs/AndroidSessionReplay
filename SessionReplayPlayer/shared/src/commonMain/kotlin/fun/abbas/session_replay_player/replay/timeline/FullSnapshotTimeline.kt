package `fun`.abbas.session_replay_player.replay.timeline

import `fun`.abbas.session_replay_player.replay.decoder.ReplayDecodeError
import `fun`.abbas.session_replay_player.replay.decoder.ReplayValidator
import `fun`.abbas.session_replay_player.replay.model.DiffRecoveryWarning
import `fun`.abbas.session_replay_player.replay.model.ReplayDocument
import `fun`.abbas.session_replay_player.replay.model.ReplayEvent
import `fun`.abbas.session_replay_player.replay.model.ReplayResolveResult
import `fun`.abbas.session_replay_player.replay.model.ReplayState
import `fun`.abbas.session_replay_player.replay.model.classifyReplayFrameKind

/**
 * Timeline built from a validated [ReplayDocument].
 * Implements [ReplayStateResolver] using [SnapshotIndex] + [ReplayStateReducer].
 * Prefer [create] so callers cannot bypass decoder validation.
 *
 * Frame stepping visits Full, Diff, and Screenshot timestamps. The status chip
 * ([ReplayResolveResult.frameKind]) prefers Recovery, then Screenshot-only,
 * then Diff / Full for the active structure.
 */
class FullSnapshotTimeline private constructor(
    private val document: ReplayDocument,
) : ReplayStateResolver {
    private val index = SnapshotIndex(document.frames)

    /** Failed Diff frames discovered during resolve (frameIndex → error). */
    private val failedDiffs = HashMap<Int, ReplayDecodeError.DiffApplyError>()

    val header = document.header

    val events: List<ReplayEvent> = document.events

    val resources = document.resources

    /**
     * Distinct Full / Diff / Screenshot timestamps for frame stepping.
     * Screenshot-only landings are labeled [fun.abbas.session_replay_player.replay.model.ReplayFrameKind.Screenshot].
     */
    val frameTimestamps: List<Long> = index.frameTimestamps

    /** Playback length: max of last frame and last event timestamps. */
    val durationMs: Long = run {
        val lastFrame = document.frames.maxOfOrNull { it.timestampMs } ?: 0L
        val lastEvent = document.events.maxOfOrNull { it.timestampMs } ?: 0L
        maxOf(lastFrame, lastEvent)
    }

    fun previousFrameTimestamp(positionMs: Long): Long? =
        index.previousFrameTimestamp(positionMs)

    fun nextFrameTimestamp(positionMs: Long): Long? =
        index.nextFrameTimestamp(positionMs)

    override fun stateAt(positionMs: Long): Result<ReplayState> =
        resolveAt(positionMs).map { it.state }

    override fun resolveAt(positionMs: Long): Result<ReplayResolveResult> {
        if (index.fullSnapshots.isEmpty()) {
            return Result.failure(ReplayDecodeError.NoFullSnapshot)
        }

        val screenshotId = index.screenshotAt(positionMs)?.frame?.resourceId
        val visibleEvents = eventsUpTo(positionMs)
        val screenshotOnly = index.isScreenshotOnlyAt(positionMs)

        var cursor: SnapshotIndex.IndexedFull = index.lastFullSnapshotAt(positionMs)
            ?: return Result.success(
                resultOf(
                    state = ReplayState.empty(positionMs).copy(
                        visibleEvents = visibleEvents,
                        screenshotResourceId = screenshotId,
                    ),
                    recoveryWarning = null,
                    activeFullSnapshotTimestampMs = null,
                    structureRevisionMs = null,
                    screenshotOnlyAtPosition = screenshotOnly,
                ),
            )

        var recoveryWarning: DiffRecoveryWarning? = null

        while (true) {
            val working = ReplayStateReducer.MutableReplayState.fromFull(cursor.frame)
            val diffs = index.diffsInSegmentUpTo(cursor.frameIndex, positionMs)
            var failed: ReplayDecodeError.DiffApplyError? = null
            var lastGoodDiffTimestampMs: Long? = null

            for (diff in diffs) {
                val cached = failedDiffs[diff.frameIndex]
                if (cached != null) {
                    failed = cached
                    break
                }
                val applyResult = ReplayStateReducer.applyDiff(working, diff.frame, diff.frameIndex)
                val error = applyResult.exceptionOrNull() as? ReplayDecodeError.DiffApplyError
                if (error != null) {
                    failedDiffs[diff.frameIndex] = error
                    failed = error
                    break
                }
                lastGoodDiffTimestampMs = diff.frame.timestampMs
            }

            if (failed == null) {
                val structureRevision = lastGoodDiffTimestampMs ?: cursor.frame.timestampMs
                return Result.success(
                    resultOf(
                        state = working.toReplayState(positionMs, visibleEvents, screenshotId),
                        recoveryWarning = recoveryWarning,
                        activeFullSnapshotTimestampMs = cursor.frame.timestampMs,
                        structureRevisionMs = structureRevision,
                        screenshotOnlyAtPosition = screenshotOnly,
                    ),
                )
            }

            val next = index.nextFullSnapshotAfter(failed.frameIndex)
            // Never jump to a Full Snapshot that is still in the future relative to positionMs.
            if (next != null && next.frame.timestampMs <= positionMs) {
                recoveryWarning = DiffRecoveryWarning(
                    frameIndex = failed.frameIndex,
                    operationIndex = failed.operationIndex,
                    reason = failed.reason,
                    recoveredToFullSnapshotTimestampMs = next.frame.timestampMs,
                )
                cursor = next
                continue
            }

            // Hold last valid state in this segment (Full + successful Diffs before the failure).
            recoveryWarning = DiffRecoveryWarning(
                frameIndex = failed.frameIndex,
                operationIndex = failed.operationIndex,
                reason = failed.reason,
                recoveredToFullSnapshotTimestampMs = null,
            )
            val structureRevision = lastGoodDiffTimestampMs ?: cursor.frame.timestampMs
            return Result.success(
                resultOf(
                    state = working.toReplayState(positionMs, visibleEvents, screenshotId),
                    recoveryWarning = recoveryWarning,
                    activeFullSnapshotTimestampMs = cursor.frame.timestampMs,
                    structureRevisionMs = structureRevision,
                    screenshotOnlyAtPosition = screenshotOnly,
                ),
            )
        }
    }

    private fun resultOf(
        state: ReplayState,
        recoveryWarning: DiffRecoveryWarning?,
        activeFullSnapshotTimestampMs: Long?,
        structureRevisionMs: Long?,
        screenshotOnlyAtPosition: Boolean,
    ): ReplayResolveResult = ReplayResolveResult(
        state = state,
        recoveryWarning = recoveryWarning,
        activeFullSnapshotTimestampMs = activeFullSnapshotTimestampMs,
        structureRevisionMs = structureRevisionMs,
        frameKind = classifyReplayFrameKind(
            recoveryWarning = recoveryWarning,
            activeFullSnapshotTimestampMs = activeFullSnapshotTimestampMs,
            structureRevisionMs = structureRevisionMs,
            screenshotOnlyAtPosition = screenshotOnlyAtPosition,
        ),
    )

    /**
     * Structure revision at [positionMs] for player node-map reuse, or null before first frame.
     */
    fun structureRevisionAt(positionMs: Long): Long? {
        val resolved = resolveAt(positionMs).getOrNull() ?: return null
        return resolved.structureRevisionMs
    }

    /**
     * Timestamp of the Full Snapshot segment active at [positionMs], or null when before the first frame.
     */
    fun fullSnapshotTimestampAt(positionMs: Long): Long? {
        val resolved = resolveAt(positionMs).getOrNull() ?: return null
        return resolved.activeFullSnapshotTimestampMs
    }

    fun eventsUpTo(positionMs: Long): List<ReplayEvent> =
        document.events.filter { it.timestampMs <= positionMs }

    companion object {
        fun create(document: ReplayDocument): Result<FullSnapshotTimeline> {
            val error = ReplayValidator.validate(document)
            if (error != null) {
                return Result.failure(error)
            }
            return Result.success(FullSnapshotTimeline(document))
        }
    }
}

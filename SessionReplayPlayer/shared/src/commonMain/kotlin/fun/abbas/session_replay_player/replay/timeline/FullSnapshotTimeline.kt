package `fun`.abbas.session_replay_player.replay.timeline

import `fun`.abbas.session_replay_player.replay.decoder.ReplayDecodeError
import `fun`.abbas.session_replay_player.replay.decoder.ReplayValidator
import `fun`.abbas.session_replay_player.replay.model.DiffRecoveryWarning
import `fun`.abbas.session_replay_player.replay.model.ReplayDocument
import `fun`.abbas.session_replay_player.replay.model.ReplayEvent
import `fun`.abbas.session_replay_player.replay.model.ReplayResolveResult
import `fun`.abbas.session_replay_player.replay.model.ReplayState
import `fun`.abbas.session_replay_player.replay.model.FullSnapshotFrame
import `fun`.abbas.session_replay_player.replay.model.ReplayWindowSnapshot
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
        if (index.fullSnapshots.isEmpty() && index.sceneSnapshots.isEmpty()) {
            return Result.failure(ReplayDecodeError.NoFullSnapshot)
        }

        if (index.hasSceneSnapshots) {
            return resolveScene(positionMs)
        }

        // Recorder-side multi-session output may contain one Full frame per window.
        // Resolve each window independently instead of letting the last frame hide
        // all preceding windows.
        if (index.fullSnapshots.any { it.frame.windowId != null }) {
            return resolveIndependentWindows(positionMs)
        }

        val screenshotId = index.screenshotAt(positionMs)?.frame?.resourceId
        val visibleEvents = eventsUpTo(positionMs)
        val screenshotOnly = index.isScreenshotOnlyAt(positionMs)
        val skippedInvalid = index.skippedInvalidFullAt(positionMs)
        val skippedMessage = skippedInvalid?.let { skipped ->
            "Skipped invalid zero-sized snapshot @ ${formatReplayClock(skipped.frame.timestampMs)}"
        }

        var cursor: SnapshotIndex.IndexedFull = index.lastRenderableFullSnapshotAt(positionMs)
            ?: return Result.success(
                resultOf(
                    state = ReplayState.empty(positionMs).copy(
                        visibleEvents = visibleEvents,
                        screenshotResourceId = screenshotId,
                        screenId = skippedInvalid?.frame?.screenId,
                    ),
                    recoveryWarning = null,
                    activeFullSnapshotTimestampMs = null,
                    structureRevisionMs = null,
                    screenshotOnlyAtPosition = screenshotOnly,
                    skippedInvalidSnapshotMessage = skippedMessage,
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
                val windowDiffs = index.windowDiffsInSegmentUpTo(cursor.frameIndex, positionMs)
                val lastWindowDiffTs = windowDiffs.lastOrNull()?.frame?.timestampMs
                val structureRevision = maxOf(
                    lastGoodDiffTimestampMs ?: cursor.frame.timestampMs,
                    lastWindowDiffTs ?: cursor.frame.timestampMs,
                )
                val baseState = working.toReplayState(positionMs, visibleEvents, screenshotId, cursor.frame.windows)
                val sceneState = applyWindowDiffs(baseState, windowDiffs)
                    .withSkippedScreenId(skippedInvalid)
                return Result.success(
                    resultOf(
                        state = sceneState,
                        recoveryWarning = recoveryWarning,
                        activeFullSnapshotTimestampMs = cursor.frame.timestampMs,
                        structureRevisionMs = structureRevision,
                        screenshotOnlyAtPosition = screenshotOnly,
                        skippedInvalidSnapshotMessage = skippedMessage,
                    ),
                )
            }

            val next = index.nextRenderableFullSnapshotAfter(failed.frameIndex)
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
                    state = working.toReplayState(positionMs, visibleEvents, screenshotId)
                        .withSkippedScreenId(skippedInvalid),
                    recoveryWarning = recoveryWarning,
                    activeFullSnapshotTimestampMs = cursor.frame.timestampMs,
                    structureRevisionMs = structureRevision,
                    screenshotOnlyAtPosition = screenshotOnly,
                    skippedInvalidSnapshotMessage = skippedMessage,
                ),
            )
        }
    }

    private fun resolveScene(positionMs: Long): Result<ReplayResolveResult> {
        val visibleEvents = eventsUpTo(positionMs)
        val screenshotId = index.screenshotAt(positionMs)?.frame?.resourceId
        val screenshotOnly = index.isScreenshotOnlyAt(positionMs)
        val scene = index.lastSceneSnapshotAt(positionMs)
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

        val baseState = ReplayState(
            timestampMs = positionMs,
            screenId = null,
            nodes = emptyMap(),
            rootIds = emptyList(),
            visibleEvents = visibleEvents,
            screenshotResourceId = screenshotId,
            windows = scene.frame.windows.sortedWith(
                compareBy<ReplayWindowSnapshot> { it.zIndex }.thenBy { it.id },
            ),
        )
        val windowDiffs = index.windowDiffsInSegmentUpTo(scene.frameIndex, positionMs)
        val withDiffs = applyWindowDiffs(baseState, windowDiffs)
        val lastWindowDiffTs = windowDiffs.lastOrNull()?.frame?.timestampMs
        return Result.success(
            resultOf(
                state = withDiffs,
                recoveryWarning = null,
                activeFullSnapshotTimestampMs = scene.frame.timestampMs,
                structureRevisionMs = lastWindowDiffTs ?: scene.frame.timestampMs,
                screenshotOnlyAtPosition = screenshotOnly,
            ),
        )
    }

    private fun resolveIndependentWindows(positionMs: Long): Result<ReplayResolveResult> {
        val latest = LinkedHashMap<String, SnapshotIndex.IndexedFull>()
        for (indexed in index.fullSnapshots) {
            if (indexed.frame.timestampMs > positionMs) continue
            val id = indexed.frame.windowId ?: continue
            val previous = latest[id]
            if (previous == null || indexed.frame.timestampMs >= previous.frame.timestampMs) {
                latest[id] = indexed
            }
        }
        val windows = latest.values.map { indexed ->
            val frame = indexed.frame
            ReplayWindowSnapshot(
                id = frame.windowId!!,
                name = frame.screenId ?: frame.windowId,
                nodes = frame.nodes,
                zIndex = latest.keys.indexOf(frame.windowId),
            )
        }.sortedBy { it.zIndex }
        val state = ReplayState(
            timestampMs = positionMs,
            screenId = null,
            nodes = emptyMap(),
            rootIds = emptyList(),
            visibleEvents = eventsUpTo(positionMs),
            windows = windows,
        )
        return Result.success(
            resultOf(
                state = state,
                recoveryWarning = null,
                activeFullSnapshotTimestampMs = latest.values.maxOfOrNull { it.frame.timestampMs },
                structureRevisionMs = latest.values.maxOfOrNull { it.frame.timestampMs },
                screenshotOnlyAtPosition = index.isScreenshotOnlyAt(positionMs),
            ),
        )
    }

    /**
     * Applies [WindowDiffFrame]s in order. Each diff uses that window's post-previous-diff
     * state as the baseline so consecutive updates accumulate.
     */
    private fun applyWindowDiffs(
        state: ReplayState,
        windowDiffs: List<SnapshotIndex.IndexedWindowDiff>,
    ): ReplayState {
        if (state.windows.isEmpty() || windowDiffs.isEmpty()) return state
        val windows = state.windows.associateBy { it.id }.toMutableMap()

        for (indexed in windowDiffs) {
            val windowId = indexed.frame.windowId
            val current = windows[windowId] ?: continue

            val mutable = ReplayStateReducer.MutableReplayState.fromFull(
                FullSnapshotFrame(
                    timestampMs = indexed.frame.timestampMs,
                    nodes = current.nodes,
                ),
            )

            val result = ReplayStateReducer.applyDiff(
                base = mutable,
                frame = `fun`.abbas.session_replay_player.replay.model.DiffFrame(
                    timestampMs = indexed.frame.timestampMs,
                    operations = indexed.frame.operations,
                ),
                frameIndex = indexed.frameIndex,
            )
            if (result.isFailure) {
                // Keep prior window state; surface via resolve warning in a later pass.
                continue
            }

            val reduced = mutable.toReplayState(
                positionMs = indexed.frame.timestampMs,
                visibleEvents = emptyList(),
            )
            windows[windowId] = current.copy(
                nodes = reduced.nodes.values.toList(),
            )
        }

        return state.copy(
            windows = windows.values.sortedWith(
                compareBy<ReplayWindowSnapshot> { it.zIndex }.thenBy { it.id },
            ),
        )
    }

    private fun resultOf(
        state: ReplayState,
        recoveryWarning: DiffRecoveryWarning?,
        activeFullSnapshotTimestampMs: Long?,
        structureRevisionMs: Long?,
        screenshotOnlyAtPosition: Boolean,
        skippedInvalidSnapshotMessage: String? = null,
    ): ReplayResolveResult = ReplayResolveResult(
        state = state.withLegacyViewportFallback(
            headerWidth = document.header.screenWidthPx,
            headerHeight = document.header.screenHeightPx,
        ),
        recoveryWarning = recoveryWarning,
        activeFullSnapshotTimestampMs = activeFullSnapshotTimestampMs,
        structureRevisionMs = structureRevisionMs,
        frameKind = classifyReplayFrameKind(
            recoveryWarning = recoveryWarning,
            activeFullSnapshotTimestampMs = activeFullSnapshotTimestampMs,
            structureRevisionMs = structureRevisionMs,
            screenshotOnlyAtPosition = screenshotOnlyAtPosition,
        ),
        skippedInvalidSnapshotMessage = skippedInvalidSnapshotMessage,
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

/**
 * When a newer Full is skipped as non-renderable (typical 0×0 decor during Activity
 * switch), keep the previous visual tree but adopt that skipped frame's [screenId]
 * so the player still reports the navigated-to screen.
 */
internal fun ReplayState.withSkippedScreenId(
    skipped: SnapshotIndex.IndexedFull?,
): ReplayState {
    val nextScreenId = skipped?.frame?.screenId ?: return this
    return if (screenId == nextScreenId) this else copy(screenId = nextScreenId)
}

/**
 * For single-window v1 files whose header used displayMetrics while the decor root
 * was a different size, map using the root bounds instead of the header.
 */
internal fun ReplayState.withLegacyViewportFallback(
    headerWidth: Int,
    headerHeight: Int,
): ReplayState {
    if (windows.isNotEmpty()) return this
    if (rootIds.size != 1) return this
    val root = nodes[rootIds.single()] ?: return this
    if (root.left != 0.0 || root.top != 0.0) return this
    val width = (root.right - root.left).toInt()
    val height = (root.bottom - root.top).toInt()
    if (width <= 0 || height <= 0) return this
    if (width == headerWidth && height == headerHeight) return this
    return copy(renderViewportWidth = width, renderViewportHeight = height)
}

internal fun formatReplayClock(timestampMs: Long): String {
    val clamped = timestampMs.coerceAtLeast(0L)
    val totalSeconds = clamped / 1_000L
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    val millis = clamped % 1_000L
    val mm = minutes.toString().padStart(2, '0')
    val ss = seconds.toString().padStart(2, '0')
    val mmm = millis.toString().padStart(3, '0')
    return "$mm:$ss.$mmm"
}

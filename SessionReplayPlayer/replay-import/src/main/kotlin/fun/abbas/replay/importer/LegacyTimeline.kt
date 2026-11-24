package `fun`.abbas.replay.importer

import `fun`.abbas.session_replay_player.replay.model.DiffFrame
import `fun`.abbas.session_replay_player.replay.model.FullSnapshotFrame
import `fun`.abbas.session_replay_player.replay.model.ReplayFrame
import `fun`.abbas.session_replay_player.replay.model.ReplayNode
import `fun`.abbas.session_replay_player.replay.model.ReplayState
import `fun`.abbas.session_replay_player.replay.model.ReplayWindowSnapshot
import `fun`.abbas.session_replay_player.replay.model.SceneSnapshotFrame
import `fun`.abbas.session_replay_player.replay.model.ScreenshotFrame
import `fun`.abbas.session_replay_player.replay.model.UnknownDiffOperation
import `fun`.abbas.session_replay_player.replay.model.WindowDiffFrame
import `fun`.abbas.session_replay_player.replay.timeline.ReplayStateReducer
import java.io.IOException

/** Applies each historical frame once. The legacy reducer remains the authority on diff semantics. */
internal class LegacyTimeline {
    private var single: ReplayStateReducer.MutableReplayState? = null
    private val windows = LinkedHashMap<String, Window>()
    var screenshotId: String? = null
        private set
    var framesWithoutVisualState = 0
        private set

    fun apply(frame: ReplayFrame, index: Int) {
        when (frame) {
            is FullSnapshotFrame -> when {
                frame.windows.isNotEmpty() -> replaceWindows(frame.windows)
                frame.windowId != null -> {
                    single = null
                    val id = checkNotNull(frame.windowId)
                    val old = windows[id]
                    val snapshot = ReplayWindowSnapshot(id, frame.screenId ?: id,
                        zIndex = old?.snapshot?.zIndex ?: windows.size, nodes = frame.nodes)
                    windows[id] = Window(snapshot, ReplayStateReducer.MutableReplayState.fromFull(frame))
                }
                frame.nodes.none { it.parentId == null && it.hasArea() } -> framesWithoutVisualState++
                else -> {
                    windows.clear()
                    single = ReplayStateReducer.MutableReplayState.fromFull(frame)
                }
            }
            is SceneSnapshotFrame -> replaceWindows(frame.windows)
            is DiffFrame -> {
                val tree = single
                if (tree == null) {
                    if (windows.isNotEmpty() || frame.operations.any { it is UnknownDiffOperation }) {
                        throw IOException("Frame $index has a diff without a matching full snapshot")
                    }
                    framesWithoutVisualState++
                } else ReplayStateReducer.applyDiff(tree, frame, index).getOrThrow()
            }
            is WindowDiffFrame -> {
                val window = windows[frame.windowId]
                    ?: throw IOException("Frame $index has a diff for an inactive window")
                ReplayStateReducer.applyDiff(window.tree, DiffFrame(frame.timestampMs, frame.operations), index)
                    .getOrThrow()
            }
            is ScreenshotFrame -> screenshotId = frame.resourceId
        }
    }

    fun singleTree(time: Long): ReplayState? = single?.toReplayState(time, emptyList())

    fun windows(time: Long): List<Pair<ReplayWindowSnapshot, ReplayState>> =
        windows.values.sortedWith(compareBy<Window> { it.snapshot.zIndex }.thenBy { it.snapshot.id })
            .map { it.snapshot to it.tree.toReplayState(time, emptyList()) }

    private fun replaceWindows(snapshots: List<ReplayWindowSnapshot>) {
        single = null
        windows.clear()
        for (snapshot in snapshots) {
            val frame = FullSnapshotFrame(0, nodes = snapshot.nodes)
            windows[snapshot.id] = Window(snapshot, ReplayStateReducer.MutableReplayState.fromFull(frame))
        }
    }

    private fun ReplayNode.hasArea(): Boolean =
        right > left && bottom > top && visibility.equals("visible", ignoreCase = true) && alpha > 0

    private data class Window(val snapshot: ReplayWindowSnapshot, val tree: ReplayStateReducer.MutableReplayState)
}

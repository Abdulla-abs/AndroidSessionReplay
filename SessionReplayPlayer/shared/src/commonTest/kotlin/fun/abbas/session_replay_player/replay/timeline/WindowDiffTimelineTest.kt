package `fun`.abbas.session_replay_player.replay.timeline

import `fun`.abbas.session_replay_player.replay.model.AddNode
import `fun`.abbas.session_replay_player.replay.model.FullSnapshotFrame
import `fun`.abbas.session_replay_player.replay.model.NodeChanges
import `fun`.abbas.session_replay_player.replay.model.ReplayDocument
import `fun`.abbas.session_replay_player.replay.model.ReplayHeader
import `fun`.abbas.session_replay_player.replay.model.ReplayNode
import `fun`.abbas.session_replay_player.replay.model.ReplayWindowSnapshot
import `fun`.abbas.session_replay_player.replay.model.SceneSnapshotFrame
import `fun`.abbas.session_replay_player.replay.model.SetRootIds
import `fun`.abbas.session_replay_player.replay.model.UpdateNode
import `fun`.abbas.session_replay_player.replay.model.WindowDiffFrame
import kotlin.test.Test
import kotlin.test.assertEquals

class WindowDiffTimelineTest {
    @Test
    fun appliesDiffOnlyToTargetWindow() {
        val dialogNode = ReplayNode(
            10,
            type = "text",
            left = 1.0,
            top = 1.0,
            right = 20.0,
            bottom = 20.0,
            visibility = "visible",
            alpha = 1.0,
        )
        val document = ReplayDocument(
            format = "android-session-replay",
            version = 2,
            header = ReplayHeader(0, 100, 100, 1.0, "portrait", "test"),
            frames = listOf(
                FullSnapshotFrame(
                    0,
                    windows = listOf(
                        ReplayWindowSnapshot("activity", zIndex = 0),
                        ReplayWindowSnapshot("dialog", windowType = "dialog", zIndex = 1),
                    ),
                ),
                WindowDiffFrame(10, "dialog", listOf(AddNode(dialogNode), SetRootIds(listOf(10)))),
            ),
        )
        val timeline = FullSnapshotTimeline.create(document).getOrThrow()
        val state = timeline.stateAt(10).getOrThrow()
        assertEquals(listOf(10L), state.windows.single { it.id == "dialog" }.nodes.map { it.id })
        assertEquals(emptyList<Long>(), state.windows.single { it.id == "activity" }.nodes.map { it.id })
    }

    @Test
    fun consecutiveWindowDiffsAccumulateOnSameWindow() {
        val node = ReplayNode(
            id = 1,
            type = "text",
            left = 0.0,
            top = 0.0,
            right = 40.0,
            bottom = 20.0,
            visibility = "visible",
            alpha = 1.0,
            text = "old",
        )
        val document = ReplayDocument(
            format = "android-session-replay",
            version = 2,
            header = ReplayHeader(0, 100, 100, 1.0, "portrait", "test"),
            frames = listOf(
                SceneSnapshotFrame(
                    timestampMs = 0,
                    windows = listOf(
                        ReplayWindowSnapshot(
                            id = "dialog",
                            windowType = "dialog",
                            zIndex = 1,
                            nodes = listOf(node),
                        ),
                    ),
                ),
                WindowDiffFrame(
                    10,
                    "dialog",
                    listOf(UpdateNode(1, NodeChanges(text = "new"))),
                ),
                WindowDiffFrame(
                    20,
                    "dialog",
                    listOf(UpdateNode(1, NodeChanges(alpha = 0.5))),
                ),
            ),
        )
        val timeline = FullSnapshotTimeline.create(document).getOrThrow()
        val at20 = timeline.stateAt(20).getOrThrow()
        val dialogNode = at20.windows.single { it.id == "dialog" }.nodes.single { it.id == 1L }
        assertEquals("new", dialogNode.text)
        assertEquals(0.5, dialogNode.alpha)
    }
}

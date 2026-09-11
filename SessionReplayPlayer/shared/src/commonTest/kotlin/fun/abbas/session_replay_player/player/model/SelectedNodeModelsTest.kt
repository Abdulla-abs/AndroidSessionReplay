package `fun`.abbas.session_replay_player.player.model

import `fun`.abbas.session_replay_player.replay.model.ReplayFrameKind
import `fun`.abbas.session_replay_player.replay.model.ReplayNode
import `fun`.abbas.session_replay_player.replay.model.ReplayNodeRef
import `fun`.abbas.session_replay_player.replay.model.ReplayState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SelectedNodeModelsTest {

    @Test
    fun derivesInspectorFieldsFromNodeWithoutCopyingIntoState() {
        val node = ReplayNode(
            id = 7,
            parentId = 1,
            type = "text",
            left = 10.0,
            top = 20.0,
            right = 110.0,
            bottom = 40.0,
            visibility = "visible",
            alpha = 0.75,
            text = "Hello",
            children = listOf(8, 9),
        )
        val info = node.toSelectedNodeInfo(ReplayFrameKind.Diff)
        assertEquals(7L, info.id)
        assertEquals("text", info.type)
        assertEquals("Hello", info.text)
        assertEquals(NodeBounds(10.0, 20.0, 110.0, 40.0), info.bounds)
        assertEquals("visible", info.visibility)
        assertEquals(0.75, info.alpha)
        assertEquals(1L, info.parentId)
        assertEquals(2, info.childCount)
        assertEquals(ReplayFrameKind.Diff, info.frameKind)
    }

    @Test
    fun selectedNodeInfoIsNullWhenIdMissingFromCurrentState() {
        val state = PlayerUiState(
            loadState = PlayerLoadState.Ready(
                durationMs = 1000,
                sourceName = "x.replay",
                screenWidthPx = 1080,
                screenHeightPx = 2400,
            ),
            selectedNode = ReplayNodeRef(null, 99L),
            currentState = ReplayState(
                timestampMs = 0,
                screenId = "home",
                nodes = mapOf(
                    1L to ReplayNode(
                        id = 1,
                        type = "container",
                        left = 0.0,
                        top = 0.0,
                        right = 10.0,
                        bottom = 10.0,
                        visibility = "visible",
                        alpha = 1.0,
                    ),
                ),
                rootIds = listOf(1),
                visibleEvents = emptyList(),
            ),
            frameKind = ReplayFrameKind.Full,
        )
        assertNull(state.selectedReplayNode)
        assertNull(state.selectedNodeInfo)
    }

    @Test
    fun selectedNodeInfoTracksCurrentFrameKind() {
        val node = ReplayNode(
            id = 1,
            type = "container",
            left = 0.0,
            top = 0.0,
            right = 10.0,
            bottom = 10.0,
            visibility = "visible",
            alpha = 1.0,
        )
        val state = PlayerUiState(
            selectedNode = ReplayNodeRef(null, 1L),
            currentState = ReplayState(
                timestampMs = 0,
                screenId = null,
                nodes = mapOf(1L to node),
                rootIds = listOf(1),
                visibleEvents = emptyList(),
            ),
            frameKind = ReplayFrameKind.Recovery,
        )
        assertEquals(ReplayFrameKind.Recovery, state.selectedNodeInfo?.frameKind)
    }
}

package `fun`.abbas.session_replay_player.player.viewmodel

import `fun`.abbas.session_replay_player.player.model.PlayerAction
import `fun`.abbas.session_replay_player.player.model.PlayerLoadState
import `fun`.abbas.session_replay_player.replay.ReplayFixtures
import `fun`.abbas.session_replay_player.replay.model.ReplayFrameKind
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain

@OptIn(ExperimentalCoroutinesApi::class)
class ReplayPlayerViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun loadsAndStepsPreviousNextFrame() = runTest(dispatcher) {
        val viewModel = ReplayPlayerViewModel(loadDispatcher = dispatcher)
        viewModel.onAction(
            PlayerAction.FileSelected(
                sourceName = "fullThenDiff.replay",
                content = ReplayFixtures.fullThenDiff,
            ),
        )
        advanceUntilIdle()

        val ready = assertIs<PlayerLoadState.Ready>(viewModel.state.value.loadState)
        assertEquals("fullThenDiff.replay", ready.sourceName)
        assertEquals(0L, viewModel.state.value.positionMs)
        assertEquals(ReplayFrameKind.Full, viewModel.state.value.frameKind)
        assertFalse(viewModel.state.value.canGoPreviousFrame)
        assertTrue(viewModel.state.value.canGoNextFrame)

        viewModel.onAction(PlayerAction.NextFrame)
        advanceUntilIdle()
        assertEquals(100L, viewModel.state.value.positionMs)
        assertEquals(ReplayFrameKind.Diff, viewModel.state.value.frameKind)
        assertTrue(viewModel.state.value.canGoPreviousFrame)

        viewModel.onAction(PlayerAction.NextFrame)
        advanceUntilIdle()
        assertEquals(200L, viewModel.state.value.positionMs)

        viewModel.onAction(PlayerAction.PreviousFrame)
        advanceUntilIdle()
        assertEquals(100L, viewModel.state.value.positionMs)
        assertFalse(viewModel.state.value.isPlaying)
    }

    @Test
    fun playPauseStopAndSeekKeepFrameStatusConsistent() = runTest(dispatcher) {
        val viewModel = ReplayPlayerViewModel(loadDispatcher = dispatcher)
        viewModel.onAction(
            PlayerAction.FileSelected(
                sourceName = "fullThenDiff.replay",
                content = ReplayFixtures.fullThenDiff,
            ),
        )
        advanceUntilIdle()

        viewModel.onAction(PlayerAction.SeekTo(250))
        advanceUntilIdle()
        assertEquals(250L, viewModel.state.value.positionMs)
        assertEquals(ReplayFrameKind.Diff, viewModel.state.value.frameKind)
        assertEquals(0L, viewModel.state.value.activeFullSnapshotTimestampMs)
        assertEquals(200L, viewModel.state.value.structureRevisionMs)

        // Do not advanceUntilIdle while playing: the loop uses wall-clock time + delay,
        // which does not drain cleanly under a virtual test dispatcher.
        viewModel.onAction(PlayerAction.Play)
        assertTrue(viewModel.state.value.isPlaying)

        viewModel.onAction(PlayerAction.Pause)
        assertFalse(viewModel.state.value.isPlaying)
        assertEquals(250L, viewModel.state.value.positionMs)

        viewModel.onAction(PlayerAction.Stop)
        assertEquals(0L, viewModel.state.value.positionMs)
        assertEquals(ReplayFrameKind.Full, viewModel.state.value.frameKind)
        assertFalse(viewModel.state.value.isPlaying)
    }

    @Test
    fun setSpeedUpdatesState() = runTest(dispatcher) {
        val viewModel = ReplayPlayerViewModel(loadDispatcher = dispatcher)
        viewModel.onAction(
            PlayerAction.FileSelected(
                sourceName = "minimal.replay",
                content = ReplayFixtures.minimalFull,
            ),
        )
        advanceUntilIdle()

        viewModel.onAction(PlayerAction.SetSpeed(2f))
        assertEquals(2f, viewModel.state.value.speed)
    }

    @Test
    fun jumpToEventPausesAndSeeksToTimestamp() = runTest(dispatcher) {
        val viewModel = ReplayPlayerViewModel(loadDispatcher = dispatcher)
        viewModel.onAction(
            PlayerAction.FileSelected(
                sourceName = "minimal.replay",
                content = ReplayFixtures.minimalFull,
            ),
        )
        advanceUntilIdle()

        assertEquals(1, viewModel.state.value.events.size)
        assertEquals(100L, viewModel.state.value.events.single().timestampMs)

        viewModel.onAction(PlayerAction.Play)
        assertTrue(viewModel.state.value.isPlaying)

        viewModel.onAction(PlayerAction.JumpToEvent(0))
        assertFalse(viewModel.state.value.isPlaying)
        assertEquals(100L, viewModel.state.value.positionMs)
        assertEquals(0, viewModel.state.value.selectedEventIndex)
        assertTrue(viewModel.state.value.eventListItems.single().isSelected)
        assertTrue(viewModel.state.value.eventListItems.single().isNearPosition)
    }

    @Test
    fun jumpToEventIgnoresOutOfRangeIndex() = runTest(dispatcher) {
        val viewModel = ReplayPlayerViewModel(loadDispatcher = dispatcher)
        viewModel.onAction(
            PlayerAction.FileSelected(
                sourceName = "minimal.replay",
                content = ReplayFixtures.minimalFull,
            ),
        )
        advanceUntilIdle()

        viewModel.onAction(PlayerAction.SeekTo(50))
        viewModel.onAction(PlayerAction.JumpToEvent(99))
        assertEquals(50L, viewModel.state.value.positionMs)
        assertEquals(null, viewModel.state.value.selectedEventIndex)
    }

    @Test
    fun loadsEmptyEventsListForSessionWithoutEvents() = runTest(dispatcher) {
        val viewModel = ReplayPlayerViewModel(loadDispatcher = dispatcher)
        viewModel.onAction(
            PlayerAction.FileSelected(
                sourceName = "fullThenDiff.replay",
                content = ReplayFixtures.fullThenDiff,
            ),
        )
        advanceUntilIdle()

        assertTrue(viewModel.state.value.events.isEmpty())
        assertTrue(viewModel.state.value.eventListItems.isEmpty())
    }

    @Test
    fun selectAtSourceSetsSelectedNodeInfoFromCurrentState() = runTest(dispatcher) {
        val viewModel = ReplayPlayerViewModel(loadDispatcher = dispatcher)
        viewModel.onAction(
            PlayerAction.FileSelected(
                sourceName = "minimal.replay",
                content = ReplayFixtures.minimalFull,
            ),
        )
        advanceUntilIdle()

        // Text node #2 is at [40,80]â€“[400,140]
        viewModel.onAction(PlayerAction.SelectAtSource(x = 100.0, y = 100.0))
        val info = viewModel.state.value.selectedNodeInfo
        assertEquals(2L, info?.id)
        assertEquals("text", info?.type)
        assertEquals("Hello", info?.text)
        assertEquals(ReplayFrameKind.Full, info?.frameKind)
        assertEquals(1L, info?.parentId)
        assertEquals(0, info?.childCount)
    }

    @Test
    fun selectionClearsWhenNodeDisappearsAfterSeek() = runTest(dispatcher) {
        val viewModel = ReplayPlayerViewModel(loadDispatcher = dispatcher)
        viewModel.onAction(
            PlayerAction.FileSelected(
                sourceName = "fullThenDiff.replay",
                content = ReplayFixtures.fullThenDiff,
            ),
        )
        advanceUntilIdle()

        viewModel.onAction(PlayerAction.SeekTo(200))
        advanceUntilIdle()
        // Child node #3 added at 200
        viewModel.onAction(PlayerAction.SelectAtSource(x = 50.0, y = 180.0))
        assertEquals(3L, viewModel.state.value.selectedNode?.nodeId)
        assertEquals("Child", viewModel.state.value.selectedNodeInfo?.text)
        assertEquals(ReplayFrameKind.Diff, viewModel.state.value.selectedNodeInfo?.frameKind)

        // Node #3 removed at 300
        viewModel.onAction(PlayerAction.SeekTo(300))
        advanceUntilIdle()
        assertEquals(null, viewModel.state.value.selectedNode?.nodeId)
        assertEquals(null, viewModel.state.value.selectedNodeInfo)
    }

    @Test
    fun selectionClearsOnNewFileLoad() = runTest(dispatcher) {
        val viewModel = ReplayPlayerViewModel(loadDispatcher = dispatcher)
        viewModel.onAction(
            PlayerAction.FileSelected(
                sourceName = "minimal.replay",
                content = ReplayFixtures.minimalFull,
            ),
        )
        advanceUntilIdle()
        viewModel.onAction(PlayerAction.SelectAtSource(100.0, 100.0))
        assertEquals(2L, viewModel.state.value.selectedNode?.nodeId)

        viewModel.onAction(
            PlayerAction.FileSelected(
                sourceName = "fullThenDiff.replay",
                content = ReplayFixtures.fullThenDiff,
            ),
        )
        advanceUntilIdle()
        assertEquals(null, viewModel.state.value.selectedNode?.nodeId)
        assertEquals(null, viewModel.state.value.selectedNodeInfo)
    }

    @Test
    fun selectAtSourcePrefersDeepestOverlappingChild() = runTest(dispatcher) {
        val viewModel = ReplayPlayerViewModel(loadDispatcher = dispatcher)
        viewModel.onAction(
            PlayerAction.FileSelected(
                sourceName = "minimal.replay",
                content = ReplayFixtures.minimalFull,
            ),
        )
        advanceUntilIdle()

        // Overlap of container #1 and text #2 â†?deepest wins
        viewModel.onAction(PlayerAction.SelectAtSource(x = 100.0, y = 100.0))
        assertEquals(2L, viewModel.state.value.selectedNode?.nodeId)

        // Outside text, still inside container
        viewModel.onAction(PlayerAction.SelectAtSource(x = 500.0, y = 500.0))
        assertEquals(1L, viewModel.state.value.selectedNode?.nodeId)
    }

    @Test
    fun inspectorFrameKindFollowsRecoveryAndScreenshotPositions() = runTest(dispatcher) {
        val viewModel = ReplayPlayerViewModel(loadDispatcher = dispatcher)
        viewModel.onAction(
            PlayerAction.FileSelected(
                sourceName = "goodDiffThenInvalid.replay",
                content = ReplayFixtures.goodDiffThenInvalidDiff,
            ),
        )
        advanceUntilIdle()

        viewModel.onAction(PlayerAction.SelectAtSource(x = 5.0, y = 5.0))
        assertEquals(1L, viewModel.state.value.selectedNode?.nodeId)

        viewModel.onAction(PlayerAction.SeekTo(200))
        advanceUntilIdle()
        assertEquals(ReplayFrameKind.Recovery, viewModel.state.value.frameKind)
        assertEquals(1L, viewModel.state.value.selectedNode?.nodeId)
        assertEquals(ReplayFrameKind.Recovery, viewModel.state.value.selectedNodeInfo?.frameKind)
        assertEquals("Updated", viewModel.state.value.selectedNodeInfo?.text)

        viewModel.onAction(
            PlayerAction.FileSelected(
                sourceName = "screenshot.replay",
                content = ReplayFixtures.fullThenScreenshotOnly,
            ),
        )
        advanceUntilIdle()
        viewModel.onAction(PlayerAction.SelectAtSource(5.0, 5.0))
        viewModel.onAction(PlayerAction.SeekTo(500))
        advanceUntilIdle()
        assertEquals(ReplayFrameKind.Screenshot, viewModel.state.value.frameKind)
        assertEquals(1L, viewModel.state.value.selectedNode?.nodeId)
        assertEquals(ReplayFrameKind.Screenshot, viewModel.state.value.selectedNodeInfo?.frameKind)
    }
}

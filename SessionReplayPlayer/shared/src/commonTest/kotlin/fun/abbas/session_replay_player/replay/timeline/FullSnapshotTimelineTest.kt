package `fun`.abbas.session_replay_player.replay.timeline

import `fun`.abbas.session_replay_player.replay.ReplayFixtures
import `fun`.abbas.session_replay_player.replay.decoder.JsonReplayDecoder
import `fun`.abbas.session_replay_player.replay.decoder.ReplayDecodeError
import `fun`.abbas.session_replay_player.replay.model.FullSnapshotFrame
import `fun`.abbas.session_replay_player.replay.model.ReplayDocument
import `fun`.abbas.session_replay_player.replay.model.ReplayHeader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class FullSnapshotTimelineTest {

    private val decoder = JsonReplayDecoder()

    @Test
    fun restoresNearestFullSnapshotAndRootIds() {
        val document = decoder.decode(ReplayFixtures.minimalFull).getOrThrow()
        val timeline = FullSnapshotTimeline.create(document).getOrThrow()

        val state = timeline.stateAt(0).getOrThrow()

        assertEquals(0, state.timestampMs)
        assertEquals("home", state.screenId)
        assertEquals(listOf(1L), state.rootIds)
        assertEquals(2, state.nodes.size)
        assertEquals("Hello", state.nodes.getValue(2).text)
        assertTrue(state.visibleEvents.isEmpty())
    }

    @Test
    fun switchesBetweenFullSnapshots() {
        val document = decoder.decode(ReplayFixtures.multipleFullSnapshots).getOrThrow()
        val timeline = FullSnapshotTimeline.create(document).getOrThrow()

        val beforeSwitch = timeline.stateAt(999).getOrThrow()
        assertEquals("home", beforeSwitch.screenId)
        assertEquals(listOf(1L), beforeSwitch.rootIds)
        assertEquals(1, beforeSwitch.visibleEvents.size)

        val atSecond = timeline.stateAt(1000).getOrThrow()
        assertEquals("detail", atSecond.screenId)
        assertEquals(listOf(10L), atSecond.rootIds)
        assertEquals(1, atSecond.visibleEvents.size)

        val afterSecond = timeline.stateAt(2000).getOrThrow()
        assertEquals("detail", afterSecond.screenId)
        assertEquals(2, afterSecond.visibleEvents.size)
    }

    @Test
    fun beforeFirstFrameReturnsEmptyState() {
        val document = decoder.decode(ReplayFixtures.multipleFullSnapshots).getOrThrow()
        val timeline = FullSnapshotTimeline.create(document).getOrThrow()

        val state = timeline.stateAt(-1).getOrThrow()
        assertTrue(state.nodes.isEmpty())
        assertTrue(state.rootIds.isEmpty())
        assertEquals(null, state.screenId)
    }

    @Test
    fun afterLastFrameKeepsLastSnapshot() {
        val document = decoder.decode(ReplayFixtures.multipleFullSnapshots).getOrThrow()
        val timeline = FullSnapshotTimeline.create(document).getOrThrow()

        val state = timeline.stateAt(50_000).getOrThrow()
        assertEquals("detail", state.screenId)
        assertEquals(listOf(10L), state.rootIds)
    }

    @Test
    fun equalTimestampShowsThatFrame() {
        val document = decoder.decode(ReplayFixtures.multipleFullSnapshots).getOrThrow()
        val timeline = FullSnapshotTimeline.create(document).getOrThrow()

        val state = timeline.stateAt(0).getOrThrow()
        assertEquals("home", state.screenId)
    }

    @Test
    fun emptyFramesYieldNoFullSnapshot() {
        val document = decoder.decode(ReplayFixtures.emptyFrames).getOrThrow()
        val timeline = FullSnapshotTimeline.create(document).getOrThrow()

        val error = timeline.stateAt(0).exceptionOrNull()
        assertIs<ReplayDecodeError.NoFullSnapshot>(error)
    }

    @Test
    fun stateCopiesNodesIndependentlyFromDocument() {
        val document = decoder.decode(ReplayFixtures.minimalFull).getOrThrow()
        val originalChildren =
            (document.frames.first() as FullSnapshotFrame)
                .nodes
                .first()
                .children

        val state = FullSnapshotTimeline.create(document).getOrThrow().stateAt(0).getOrThrow()
        val stateChildren = state.nodes.getValue(1).children

        assertEquals(listOf(2L), originalChildren)
        assertEquals(listOf(2L), stateChildren)
        assertTrue(originalChildren !== stateChildren)
    }

    @Test
    fun createRejectsInvalidDocument() {
        val invalid = ReplayDocument(
            format = "android-session-replay",
            version = 1,
            header = ReplayHeader(
                createdAtMs = 1,
                screenWidthPx = 0,
                screenHeightPx = 100,
                density = 1.0,
                orientation = "portrait",
                recorderVersion = "0.1.0",
            ),
            frames = emptyList(),
        )

        val error = FullSnapshotTimeline.create(invalid).exceptionOrNull()
        assertIs<ReplayDecodeError.InvalidHeader>(error)
    }
}

package `fun`.abbas.session_replay_player.replay.timeline

import `fun`.abbas.session_replay_player.replay.ReplayFixtures
import `fun`.abbas.session_replay_player.replay.decoder.JsonReplayDecoder
import `fun`.abbas.session_replay_player.replay.model.DiffFrame
import `fun`.abbas.session_replay_player.replay.model.UnknownDiffOperation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DiffTimelineTest {

    private val decoder = JsonReplayDecoder()

    @Test
    fun appliesUpdateAddSetChildrenAndRemove() {
        val document = decoder.decode(ReplayFixtures.fullThenDiff).getOrThrow()
        val timeline = FullSnapshotTimeline.create(document).getOrThrow()

        val atUpdate = timeline.stateAt(100).getOrThrow()
        assertEquals("Updated", atUpdate.nodes.getValue(2).text)
        assertEquals(listOf(1L), atUpdate.rootIds)

        val atAdd = timeline.stateAt(200).getOrThrow()
        assertEquals(listOf(2L, 3L), atAdd.nodes.getValue(1).children)
        assertEquals(1L, atAdd.nodes.getValue(3).parentId)
        assertEquals("Child", atAdd.nodes.getValue(3).text)

        val atRemove = timeline.stateAt(300).getOrThrow()
        assertEquals(listOf(2L), atRemove.nodes.getValue(1).children)
        assertNull(atRemove.nodes[3])
    }

    @Test
    fun continuousDiffThenFullSnapshot() {
        val document = decoder.decode(ReplayFixtures.fullThenDiff).getOrThrow()
        val timeline = FullSnapshotTimeline.create(document).getOrThrow()

        val mid = timeline.stateAt(250).getOrThrow()
        assertEquals("home", mid.screenId)
        assertEquals(3, mid.nodes.size)

        val afterFull = timeline.stateAt(1000).getOrThrow()
        assertEquals("detail", afterFull.screenId)
        assertEquals(listOf(10L), afterFull.rootIds)
        assertEquals(1, afterFull.nodes.size)
    }

    @Test
    fun structureRevisionChangesWithDiff() {
        val document = decoder.decode(ReplayFixtures.fullThenDiff).getOrThrow()
        val timeline = FullSnapshotTimeline.create(document).getOrThrow()

        val at0 = timeline.resolveAt(0).getOrThrow()
        val at100 = timeline.resolveAt(100).getOrThrow()
        assertEquals(0L, at0.structureRevisionMs)
        assertEquals(100L, at100.structureRevisionMs)
        assertEquals(0L, at100.activeFullSnapshotTimestampMs)
    }

    @Test
    fun holdsLastValidStateWhenNextFullIsInFuture() {
        val document = decoder.decode(ReplayFixtures.diffInvalidThenLateFull).getOrThrow()
        val timeline = FullSnapshotTimeline.create(document).getOrThrow()

        val at500 = timeline.resolveAt(500).getOrThrow()
        assertEquals("home", at500.state.screenId)
        assertEquals("Before", at500.state.nodes.getValue(1).text)
        assertEquals(0L, at500.activeFullSnapshotTimestampMs)
        val warningAt500 = assertNotNull(at500.recoveryWarning)
        assertEquals(1, warningAt500.frameIndex)
        assertNull(warningAt500.recoveredToFullSnapshotTimestampMs)

        val at1000 = timeline.resolveAt(1000).getOrThrow()
        assertEquals("later", at1000.state.screenId)
        assertEquals("Later", at1000.state.nodes.getValue(10).text)
        assertEquals(1000L, at1000.activeFullSnapshotTimestampMs)
        // At/after the next Full, state comes from that snapshot (not a future jump).
        assertNull(at1000.recoveryWarning)
    }

    @Test
    fun recoversToNextFullSnapshotOnlyWhenNotInFuture() {
        val document = decoder.decode(ReplayFixtures.diffWithInvalidRef).getOrThrow()
        val timeline = FullSnapshotTimeline.create(document).getOrThrow()

        val beforeFail = timeline.resolveAt(50).getOrThrow()
        assertEquals("home", beforeFail.state.screenId)
        assertNull(beforeFail.recoveryWarning)

        val atFailTime = timeline.resolveAt(100).getOrThrow()
        assertEquals("home", atFailTime.state.screenId)
        val warningAtFail = assertNotNull(atFailTime.recoveryWarning)
        assertEquals(1, warningAtFail.frameIndex)
        assertNull(warningAtFail.recoveredToFullSnapshotTimestampMs)

        val afterNextFull = timeline.resolveAt(500).getOrThrow()
        assertEquals("recovered", afterNextFull.state.screenId)
        assertEquals(listOf(2L), afterNextFull.state.rootIds)
        // Past the next Full timestamp, state is that Full (not a future jump from recovery).
        assertNull(afterNextFull.recoveryWarning)
    }

    @Test
    fun unknownDiffOperationFailsSegmentNotWholeFile() {
        val document = decoder.decode(ReplayFixtures.diffUnknownOperation).getOrThrow()
        val diff = assertIs<DiffFrame>(document.frames[1])
        assertIs<UnknownDiffOperation>(diff.operations.single())

        val timeline = FullSnapshotTimeline.create(document).getOrThrow()
        val atFail = timeline.resolveAt(50).getOrThrow()
        assertEquals("home", atFail.state.screenId)
        val warningAtFail = assertNotNull(atFail.recoveryWarning)
        assertTrue(warningAtFail.reason.contains("futureOp"))
        assertNull(warningAtFail.recoveredToFullSnapshotTimestampMs)

        val atNext = timeline.resolveAt(200).getOrThrow()
        assertEquals("next", atNext.state.screenId)
        assertNull(atNext.recoveryWarning)
    }

    @Test
    fun screenshotResourceIdAttachedToState() {
        val document = decoder.decode(ReplayFixtures.withScreenshotAndResource).getOrThrow()
        val timeline = FullSnapshotTimeline.create(document).getOrThrow()
        val state = timeline.stateAt(0).getOrThrow()
        assertEquals("shot-1", state.screenshotResourceId)
        assertEquals("shot-1", state.nodes.getValue(1).resourceId)
        assertEquals(1, timeline.resources.size)
    }
}

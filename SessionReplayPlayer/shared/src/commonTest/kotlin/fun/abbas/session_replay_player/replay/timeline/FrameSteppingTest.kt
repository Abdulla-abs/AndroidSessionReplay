package `fun`.abbas.session_replay_player.replay.timeline

import `fun`.abbas.session_replay_player.replay.ReplayFixtures
import `fun`.abbas.session_replay_player.replay.decoder.JsonReplayDecoder
import `fun`.abbas.session_replay_player.replay.model.DiffFrame
import `fun`.abbas.session_replay_player.replay.model.DiffRecoveryWarning
import `fun`.abbas.session_replay_player.replay.model.FullSnapshotFrame
import `fun`.abbas.session_replay_player.replay.model.ReplayFrameKind
import `fun`.abbas.session_replay_player.replay.model.ReplayNode
import `fun`.abbas.session_replay_player.replay.model.ScreenshotFrame
import `fun`.abbas.session_replay_player.replay.model.classifyReplayFrameKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FrameSteppingTest {

    private val decoder = JsonReplayDecoder()

    private fun node(id: Long = 1L) = ReplayNode(
        id = id,
        type = "container",
        left = 0.0,
        top = 0.0,
        right = 10.0,
        bottom = 10.0,
        visibility = "visible",
        alpha = 1.0,
    )

    @Test
    fun frameTimestampsAreDistinctAndSorted() {
        val document = decoder.decode(ReplayFixtures.fullThenDiff).getOrThrow()
        val timeline = FullSnapshotTimeline.create(document).getOrThrow()

        assertEquals(listOf(0L, 100L, 200L, 300L, 1000L), timeline.frameTimestamps)
    }

    @Test
    fun previousAndNextFrameAroundExactTimestamps() {
        val document = decoder.decode(ReplayFixtures.fullThenDiff).getOrThrow()
        val timeline = FullSnapshotTimeline.create(document).getOrThrow()

        assertNull(timeline.previousFrameTimestamp(0))
        assertEquals(100L, timeline.nextFrameTimestamp(0))

        assertEquals(0L, timeline.previousFrameTimestamp(100))
        assertEquals(200L, timeline.nextFrameTimestamp(100))

        assertEquals(300L, timeline.previousFrameTimestamp(1000))
        assertNull(timeline.nextFrameTimestamp(1000))
    }

    @Test
    fun previousAndNextFrameBetweenTimestamps() {
        val document = decoder.decode(ReplayFixtures.fullThenDiff).getOrThrow()
        val timeline = FullSnapshotTimeline.create(document).getOrThrow()

        assertEquals(100L, timeline.previousFrameTimestamp(150))
        assertEquals(200L, timeline.nextFrameTimestamp(150))

        assertEquals(300L, timeline.previousFrameTimestamp(999))
        assertEquals(1000L, timeline.nextFrameTimestamp(999))
    }

    @Test
    fun resolveReportsFullVersusDiffFrameKind() {
        val document = decoder.decode(ReplayFixtures.fullThenDiff).getOrThrow()
        val timeline = FullSnapshotTimeline.create(document).getOrThrow()

        assertEquals(ReplayFrameKind.Full, timeline.resolveAt(0).getOrThrow().frameKind)
        assertEquals(ReplayFrameKind.Diff, timeline.resolveAt(100).getOrThrow().frameKind)
        assertEquals(ReplayFrameKind.Diff, timeline.resolveAt(250).getOrThrow().frameKind)
        assertEquals(ReplayFrameKind.Full, timeline.resolveAt(1000).getOrThrow().frameKind)
    }

    @Test
    fun emptyFrameListHasNoStepTargets() {
        val index = SnapshotIndex(emptyList())
        assertTrue(index.frameTimestamps.isEmpty())
        assertNull(index.previousFrameTimestamp(0))
        assertNull(index.nextFrameTimestamp(0))
        assertNull(index.previousFrameTimestamp(Long.MIN_VALUE))
        assertNull(index.nextFrameTimestamp(Long.MAX_VALUE))
    }

    @Test
    fun singleFullSnapshotHasNoNeighbors() {
        val index = SnapshotIndex(
            listOf(FullSnapshotFrame(timestampMs = 42L, nodes = listOf(node()))),
        )
        assertEquals(listOf(42L), index.frameTimestamps)
        assertNull(index.previousFrameTimestamp(42))
        assertNull(index.nextFrameTimestamp(42))
        assertNull(index.previousFrameTimestamp(41))
        assertEquals(42L, index.nextFrameTimestamp(41))
        assertEquals(42L, index.previousFrameTimestamp(43))
        assertNull(index.nextFrameTimestamp(43))
    }

    @Test
    fun duplicateTimestampsCollapseForStepping() {
        val index = SnapshotIndex(
            listOf(
                FullSnapshotFrame(timestampMs = 100L, nodes = listOf(node())),
                DiffFrame(timestampMs = 100L, operations = emptyList()),
                ScreenshotFrame(timestampMs = 100L, resourceId = "s", sourceWidthPx = 1, sourceHeightPx = 1),
                DiffFrame(timestampMs = 200L, operations = emptyList()),
            ),
        )
        assertEquals(listOf(100L, 200L), index.frameTimestamps)
        assertNull(index.previousFrameTimestamp(100))
        assertEquals(200L, index.nextFrameTimestamp(100))
        assertTrue(index.hasFullAtExact(100))
        assertTrue(index.hasDiffAtExact(100))
        assertTrue(index.hasScreenshotAtExact(100))
        assertTrue(!index.isScreenshotOnlyAt(100))
    }

    @Test
    fun positionBeforeFirstAndAfterLast() {
        val index = SnapshotIndex(
            listOf(
                FullSnapshotFrame(timestampMs = 100L, nodes = listOf(node())),
                DiffFrame(timestampMs = 300L, operations = emptyList()),
            ),
        )
        assertNull(index.previousFrameTimestamp(0))
        assertEquals(100L, index.nextFrameTimestamp(0))
        assertEquals(300L, index.previousFrameTimestamp(500))
        assertNull(index.nextFrameTimestamp(500))
        assertNull(index.previousFrameTimestamp(-1))
        assertEquals(100L, index.nextFrameTimestamp(-1))
    }

    @Test
    fun extremeTimestampsDoNotOverflow() {
        val index = SnapshotIndex(
            listOf(
                FullSnapshotFrame(timestampMs = Long.MIN_VALUE, nodes = listOf(node())),
                DiffFrame(timestampMs = 0L, operations = emptyList()),
                ScreenshotFrame(
                    timestampMs = Long.MAX_VALUE,
                    resourceId = "s",
                    sourceWidthPx = 1,
                    sourceHeightPx = 1,
                ),
            ),
        )
        assertNull(index.previousFrameTimestamp(Long.MIN_VALUE))
        assertEquals(0L, index.nextFrameTimestamp(Long.MIN_VALUE))
        assertEquals(0L, index.previousFrameTimestamp(Long.MAX_VALUE))
        assertNull(index.nextFrameTimestamp(Long.MAX_VALUE))
    }

    @Test
    fun recoveryFrameKindWhenDiffFailsAfterGoodDiff() {
        val document = decoder.decode(ReplayFixtures.goodDiffThenInvalidDiff).getOrThrow()
        val timeline = FullSnapshotTimeline.create(document).getOrThrow()

        val atGood = timeline.resolveAt(100).getOrThrow()
        assertEquals(ReplayFrameKind.Diff, atGood.frameKind)
        assertNull(atGood.recoveryWarning)
        assertEquals("Updated", atGood.state.nodes.getValue(1).text)

        val atFail = timeline.resolveAt(200).getOrThrow()
        assertEquals(ReplayFrameKind.Recovery, atFail.frameKind)
        assertNotNull(atFail.recoveryWarning)
        assertEquals(100L, atFail.structureRevisionMs)
        assertEquals("Updated", atFail.state.nodes.getValue(1).text)
    }

    @Test
    fun recoveryFrameKindWhenDiffFailsWithNoPriorDiff() {
        val document = decoder.decode(ReplayFixtures.diffInvalidThenLateFull).getOrThrow()
        val timeline = FullSnapshotTimeline.create(document).getOrThrow()

        val atFail = timeline.resolveAt(100).getOrThrow()
        assertEquals(ReplayFrameKind.Recovery, atFail.frameKind)
        assertNotNull(atFail.recoveryWarning)
        assertEquals(0L, atFail.structureRevisionMs)
    }

    @Test
    fun screenshotOnlyAtExactTimestamp() {
        val document = decoder.decode(ReplayFixtures.fullThenScreenshotOnly).getOrThrow()
        val timeline = FullSnapshotTimeline.create(document).getOrThrow()

        assertEquals(listOf(0L, 500L), timeline.frameTimestamps)
        assertEquals(ReplayFrameKind.Full, timeline.resolveAt(0).getOrThrow().frameKind)
        assertEquals(ReplayFrameKind.Screenshot, timeline.resolveAt(500).getOrThrow().frameKind)
        // Between Full and Screenshot: still structural Full (last Full ≤ position).
        assertEquals(ReplayFrameKind.Full, timeline.resolveAt(250).getOrThrow().frameKind)
    }

    @Test
    fun coTimedScreenshotDoesNotOverrideFull() {
        val document = decoder.decode(ReplayFixtures.withScreenshotAndResource).getOrThrow()
        val timeline = FullSnapshotTimeline.create(document).getOrThrow()
        assertEquals(ReplayFrameKind.Full, timeline.resolveAt(0).getOrThrow().frameKind)
    }

    @Test
    fun classifyPriorityRecoveryBeatsScreenshotAndDiff() {
        val warning = DiffRecoveryWarning(
            frameIndex = 1,
            operationIndex = 0,
            reason = "missing child",
            recoveredToFullSnapshotTimestampMs = null,
        )
        assertEquals(
            ReplayFrameKind.Recovery,
            classifyReplayFrameKind(
                recoveryWarning = warning,
                activeFullSnapshotTimestampMs = 0L,
                structureRevisionMs = 100L,
                screenshotOnlyAtPosition = true,
            ),
        )
        assertEquals(
            ReplayFrameKind.Screenshot,
            classifyReplayFrameKind(
                recoveryWarning = null,
                activeFullSnapshotTimestampMs = 0L,
                structureRevisionMs = 0L,
                screenshotOnlyAtPosition = true,
            ),
        )
        assertEquals(
            ReplayFrameKind.Diff,
            classifyReplayFrameKind(
                recoveryWarning = null,
                activeFullSnapshotTimestampMs = 0L,
                structureRevisionMs = 100L,
                screenshotOnlyAtPosition = false,
            ),
        )
        assertEquals(
            ReplayFrameKind.None,
            classifyReplayFrameKind(
                recoveryWarning = null,
                activeFullSnapshotTimestampMs = null,
                structureRevisionMs = null,
                screenshotOnlyAtPosition = false,
            ),
        )
    }
}

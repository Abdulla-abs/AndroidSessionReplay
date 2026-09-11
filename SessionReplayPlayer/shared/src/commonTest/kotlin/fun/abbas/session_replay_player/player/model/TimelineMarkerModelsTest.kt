package `fun`.abbas.session_replay_player.player.model

import `fun`.abbas.session_replay_player.replay.ReplayCore
import `fun`.abbas.session_replay_player.replay.ReplayFixtures
import `fun`.abbas.session_replay_player.replay.model.ReplayNodeRef
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TimelineMarkerModelsTest {
    @Test
    fun buildsMarkersMatchingFrameKindsForDiffRecovery() {
        val timeline = ReplayCore.timelineOf(ReplayFixtures.goodDiffThenInvalidDiff).getOrThrow()
        val analysis = timeline.buildTimelineAnalysis()
        val markers = analysis.markers
        assertTrue(markers.isNotEmpty())
        assertEquals(TimelineMarkerKind.Full, markers.first { it.timestampMs == 0L }.kind)
        assertEquals(TimelineMarkerKind.Diff, markers.first { it.timestampMs == 100L }.kind)
        assertEquals(TimelineMarkerKind.Recovery, markers.first { it.timestampMs == 200L }.kind)
    }

    @Test
    fun buildsScreenshotMarkerForScreenshotOnlyFixture() {
        val timeline = ReplayCore.timelineOf(ReplayFixtures.fullThenScreenshotOnly).getOrThrow()
        val markers = timeline.buildTimelineFrameMarkers()
        assertEquals(TimelineMarkerKind.Full, markers.first { it.timestampMs == 0L }.kind)
        assertEquals(TimelineMarkerKind.Screenshot, markers.first { it.timestampMs == 500L }.kind)
    }

    @Test
    fun nodeAppearanceSpansTrackFirstAndLastFramePresence() {
        val timeline = ReplayCore.timelineOf(ReplayFixtures.fullThenDiff).getOrThrow()
        val appearances = timeline.buildNodeAppearanceIndex()
        // Node 2 is the Hello text at Full@0; Diff path keeps/updates nodes — id 2 should span.
        val hello = appearances[ReplayNodeRef(null, 2L)]
        assertNotNull(hello)
        assertEquals(0L, hello.firstMs)
        assertTrue(hello.lastMs >= hello.firstMs)
    }
}

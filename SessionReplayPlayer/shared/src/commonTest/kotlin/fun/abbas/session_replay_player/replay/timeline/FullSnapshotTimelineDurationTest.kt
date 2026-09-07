package `fun`.abbas.session_replay_player.replay.timeline

import `fun`.abbas.session_replay_player.replay.ReplayFixtures
import `fun`.abbas.session_replay_player.replay.decoder.JsonReplayDecoder
import kotlin.test.Test
import kotlin.test.assertEquals

class FullSnapshotTimelineDurationTest {

    @Test
    fun durationUsesMaxOfFramesAndEvents() {
        val document = JsonReplayDecoder().decode(ReplayFixtures.minimalFull).getOrThrow()
        val timeline = FullSnapshotTimeline.create(document).getOrThrow()
        // frame at 0, event at 100
        assertEquals(100, timeline.durationMs)
    }

    @Test
    fun durationUsesLastFullSnapshotWhenLaterThanEvents() {
        val document = JsonReplayDecoder().decode(ReplayFixtures.multipleFullSnapshots).getOrThrow()
        val timeline = FullSnapshotTimeline.create(document).getOrThrow()
        // last frame 1000, last event 1500
        assertEquals(1500, timeline.durationMs)
    }
}

package `fun`.abbas.session_replay_player.replay.export

import `fun`.abbas.session_replay_player.replay.ReplayCore
import `fun`.abbas.session_replay_player.replay.ReplayFixtures
import `fun`.abbas.session_replay_player.replay.model.ReplayFrameKind
import kotlin.test.Test
import kotlin.test.assertTrue

class ReplayStateExportTest {
    @Test
    fun prettyJsonIncludesFrameKindAndNodes() {
        val timeline = ReplayCore.timelineOf(ReplayFixtures.minimalFull).getOrThrow()
        val state = timeline.stateAt(0).getOrThrow()
        val json = state.toPrettyJson(ReplayFrameKind.Full)
        assertTrue(json.contains("\"frameKind\""))
        assertTrue(json.contains("Full"))
        assertTrue(json.contains("\"nodes\""))
        assertTrue(json.contains("Hello"))
    }
}

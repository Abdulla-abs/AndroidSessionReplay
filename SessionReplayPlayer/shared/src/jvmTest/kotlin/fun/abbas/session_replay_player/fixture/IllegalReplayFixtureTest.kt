package `fun`.abbas.session_replay_player.fixture

import `fun`.abbas.session_replay_player.replay.ReplayFixtures
import `fun`.abbas.session_replay_player.replay.decoder.JsonReplayDecoder
import `fun`.abbas.session_replay_player.replay.decoder.ReplayDecodeError
import `fun`.abbas.session_replay_player.replay.timeline.FullSnapshotTimeline
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Negative / illegal Replay Format v1 cases.
 * Kept as unit fixtures (not CrossProject packages) because the runner requires successful decode.
 */
class IllegalReplayFixtureTest {
    private val decoder = JsonReplayDecoder()

    @Test
    fun corruptedJsonFailsDecode() {
        val error = decoder.decode(ReplayFixtures.corruptedJson).exceptionOrNull()
        assertIs<ReplayDecodeError>(error)
    }

    @Test
    fun unsupportedVersionFailsDecode() {
        val error = decoder.decode(ReplayFixtures.unsupportedVersion).exceptionOrNull()
        assertIs<ReplayDecodeError.UnsupportedVersion>(error)
    }

    @Test
    fun invalidHeaderFailsDecode() {
        val error = decoder.decode(ReplayFixtures.invalidHeader).exceptionOrNull()
        assertIs<ReplayDecodeError>(error)
    }

    @Test
    fun unknownDiffOperationDoesNotFailWholeFile() {
        val document = decoder.decode(ReplayFixtures.diffUnknownOperation).getOrThrow()
        val timeline = FullSnapshotTimeline.create(document).getOrThrow()
        val atFail = timeline.resolveAt(100).getOrThrow()
        assertTrue(atFail.recoveryWarning != null || atFail.frameKind.name == "Recovery")
    }

    @Test
    fun missingScreenshotResourceFailsDecodeAtValidation() {
        val error = decoder.decode(ReplayFixtures.missingScreenshotResourceId).exceptionOrNull()
        assertIs<ReplayDecodeError.InvalidFrame>(error)
        assertTrue(error.reason.contains("does not exist"))
    }

    @Test
    fun missingNodeResourceFailsDecodeAtValidation() {
        val error = decoder.decode(ReplayFixtures.missingNodeResourceId).exceptionOrNull()
        assertIs<ReplayDecodeError.InvalidFrame>(error)
        assertTrue(error.reason.contains("does not exist") || error.reason.contains("missing"))
    }

    @Test
    fun screenshotWithResourceBuildsTimeline() {
        val document = decoder.decode(ReplayFixtures.withScreenshotAndResource).getOrThrow()
        val timeline = FullSnapshotTimeline.create(document).getOrThrow()
        val state = timeline.stateAt(0).getOrThrow()
        assertTrue(state.screenshotResourceId == "shot-1")
    }
}

package `fun`.abbas.session_replay_player.replay.decoder

import `fun`.abbas.session_replay_player.replay.ReplayFixtures
import `fun`.abbas.session_replay_player.replay.model.FullSnapshotFrame
import `fun`.abbas.session_replay_player.replay.source.ReplaySource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class JsonReplayDecoderTest {

    private val decoder = JsonReplayDecoder()

    @Test
    fun decodesMinimalFullSnapshot() {
        val document = decoder.decode(ReplayFixtures.minimalFull).getOrThrow()

        assertEquals("android-session-replay", document.format)
        assertEquals(1, document.version)
        assertEquals(1080, document.header.screenWidthPx)
        assertEquals(1, document.frames.size)

        val frame = assertIs<FullSnapshotFrame>(document.frames.single())
        assertEquals("home", frame.screenId)
        assertEquals(2, frame.nodes.size)
        assertEquals(listOf(2L), frame.nodes.first().children)
        assertEquals(1, document.events.size)
    }

    @Test
    fun decodesFromReplaySource() {
        val document = decoder.decode(ReplaySource.fromText(ReplayFixtures.minimalFull)).getOrThrow()
        assertEquals(1, document.version)
    }

    @Test
    fun ignoresUnknownOptionalFields() {
        val document = decoder.decode(ReplayFixtures.unknownOptionalField).getOrThrow()
        assertEquals(1, document.frames.size)
    }

    @Test
    fun rejectsCorruptedJson() {
        val error = decoder.decode(ReplayFixtures.corruptedJson).exceptionOrNull()
        assertIs<ReplayDecodeError.InvalidJson>(error)
    }

    @Test
    fun rejectsUnsupportedVersion() {
        val error = decoder.decode(ReplayFixtures.unsupportedVersion).exceptionOrNull()
        assertIs<ReplayDecodeError.UnsupportedVersion>(error)
        assertEquals(99, error.version)
    }

    @Test
    fun rejectsUnsupportedFormat() {
        val json = ReplayFixtures.minimalFull.replace(
            "android-session-replay",
            "other-format",
        )
        val error = decoder.decode(json).exceptionOrNull()
        assertIs<ReplayDecodeError.UnsupportedFormat>(error)
    }

    @Test
    fun rejectsInvalidHeader() {
        val error = decoder.decode(ReplayFixtures.invalidHeader).exceptionOrNull()
        assertIs<ReplayDecodeError.InvalidHeader>(error)
        assertTrue(error.reason.contains("screenWidthPx"))
    }

    @Test
    fun rejectsOutOfOrderFrames() {
        val error = decoder.decode(ReplayFixtures.outOfOrderFrames).exceptionOrNull()
        assertIs<ReplayDecodeError.InvalidFrame>(error)
        assertEquals(1, error.index)
    }

    @Test
    fun rejectsMissingChildReference() {
        val error = decoder.decode(ReplayFixtures.invalidNodeTree).exceptionOrNull()
        assertIs<ReplayDecodeError.InvalidFrame>(error)
        assertTrue(error.reason.contains("99"))
    }

    @Test
    fun rejectsDuplicateNodeId() {
        val error = decoder.decode(ReplayFixtures.duplicateNodeId).exceptionOrNull()
        assertIs<ReplayDecodeError.InvalidFrame>(error)
        assertTrue(error.reason.contains("duplicate"))
    }

    @Test
    fun rejectsInvalidBounds() {
        val error = decoder.decode(ReplayFixtures.invalidBounds).exceptionOrNull()
        assertIs<ReplayDecodeError.InvalidFrame>(error)
        assertTrue(error.reason.contains("right >= left"))
    }

    @Test
    fun rejectsMissingParent() {
        val error = decoder.decode(ReplayFixtures.invalidParent).exceptionOrNull()
        assertIs<ReplayDecodeError.InvalidFrame>(error)
        assertTrue(error.reason.contains("parentId"))
    }

    @Test
    fun acceptsEmptyFramesDocument() {
        val document = decoder.decode(ReplayFixtures.emptyFrames).getOrThrow()
        assertTrue(document.frames.isEmpty())
    }

    @Test
    fun rejectsOrphanChildNotListedInParentChildren() {
        val error = decoder.decode(ReplayFixtures.orphanChild).exceptionOrNull()
        assertIs<ReplayDecodeError.InvalidFrame>(error)
        assertTrue(error.reason.contains("not listed in parent children"))
    }

    @Test
    fun rejectsCyclicNodeTree() {
        val error = decoder.decode(ReplayFixtures.cyclicNodes).exceptionOrNull()
        assertIs<ReplayDecodeError.InvalidFrame>(error)
        assertTrue(
            error.reason.contains("root") || error.reason.contains("cycle"),
            "expected root or cycle error, got: ${error.reason}",
        )
    }

    @Test
    fun rejectsDuplicateChildrenReferences() {
        val error = decoder.decode(ReplayFixtures.duplicateChildren).exceptionOrNull()
        assertIs<ReplayDecodeError.InvalidFrame>(error)
        assertTrue(error.reason.contains("duplicate"))
    }

    @Test
    fun rejectsOutOfOrderEvents() {
        val error = decoder.decode(ReplayFixtures.outOfOrderEvents).exceptionOrNull()
        assertIs<ReplayDecodeError.InvalidJson>(error)
        assertTrue(error.message!!.contains("non-decreasing"))
    }

    @Test
    fun rejectsMissingNodeResourceId() {
        val error = decoder.decode(ReplayFixtures.missingNodeResourceId).exceptionOrNull()
        assertIs<ReplayDecodeError.InvalidFrame>(error)
        assertTrue(error.reason.contains("missing-res"))
    }

    @Test
    fun rejectsMissingScreenshotResourceId() {
        val error = decoder.decode(ReplayFixtures.missingScreenshotResourceId).exceptionOrNull()
        assertIs<ReplayDecodeError.InvalidFrame>(error)
        assertTrue(error.reason.contains("no-such"))
    }
}

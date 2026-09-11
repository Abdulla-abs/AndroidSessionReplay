package `fun`.abbas.session_replay_player.replay.decoder

import `fun`.abbas.replay.protocol.ProtocolConstants
import `fun`.abbas.session_replay_player.replay.ReplayFixtures
import `fun`.abbas.session_replay_player.replay.model.DiffFrame
import `fun`.abbas.session_replay_player.replay.model.FullSnapshotFrame
import `fun`.abbas.session_replay_player.replay.model.ReplayDocument
import `fun`.abbas.session_replay_player.replay.model.ScreenshotFrame
import `fun`.abbas.session_replay_player.replay.source.ReplayContainerDetector
import `fun`.abbas.session_replay_player.replay.source.ReplayContainerKind
import `fun`.abbas.session_replay_player.replay.timeline.FullSnapshotTimeline
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * JSON Format v1 and ASRP Protobuf must restore the same Player [ReplayDocument]
 * (and the same timeline resolve results) for shared fixtures.
 */
class ProtoJsonSemanticEquivalenceTest {

    private val jsonDecoder = JsonReplayDecoder()

    @Test
    fun minimalFull_jsonAndProtobuf_areSemanticallyEqual() {
        assertSemanticEquivalence(ReplayFixtures.minimalFull)
    }

    @Test
    fun fullThenDiff_jsonAndProtobuf_areSemanticallyEqual() {
        assertSemanticEquivalence(ReplayFixtures.fullThenDiff)
    }

    @Test
    fun withScreenshotAndResource_jsonAndProtobuf_areSemanticallyEqual() {
        assertSemanticEquivalence(ReplayFixtures.withScreenshotAndResource)
    }

    @Test
    fun encodeProducesAsrpMagicAndDecodableFooter() {
        val document = jsonDecoder.decode(ReplayFixtures.minimalFull).getOrThrow()
        val bytes = ProtoReplayDecoder.encodeToByteArray(document, runId = "equiv-1")
        assertTrue(bytes.size >= 4)
        assertEquals('A'.code.toByte(), bytes[0])
        assertEquals('S'.code.toByte(), bytes[1])
        assertEquals('R'.code.toByte(), bytes[2])
        assertEquals('P'.code.toByte(), bytes[3])

        val restored = ProtoReplayDecoder.decode(bytes).getOrThrow()
        assertEquals(ReplayValidator.SUPPORTED_FORMAT, restored.format)
        assertEquals(ReplayValidator.VERSION_V2, restored.version)
        assertEquals(document.copy(version = ReplayValidator.VERSION_V2), restored)
    }

    @Test
    fun detectAndDecodeDocument_roundTripViaTempFile() {
        val document = jsonDecoder.decode(ReplayFixtures.minimalFull).getOrThrow()
        val temp = File.createTempFile("player-asrp-", ".replay.pb")
        try {
            temp.writeBytes(ProtoReplayDecoder.encodeToByteArray(document))
            assertEquals(ReplayContainerKind.PlaintextProtobuf, ReplayContainerDetector.detect(temp))
            val decoded = ReplayContainerDetector.decodeDocument(temp).getOrThrow()
            assertEquals(document.copy(version = ReplayValidator.VERSION_V2), decoded)
        } finally {
            temp.delete()
        }
    }

    @Test
    fun committedProtobufFixture_opensAndMatchesJsonSemantics() {
        val fixturePath = resolveOrCreateMinimalProtobufFixture()
        assertEquals(ReplayContainerKind.PlaintextProtobuf, ReplayContainerDetector.detect(fixturePath))

        val fromPb = ProtoReplayDecoder.decode(fixturePath).getOrThrow()
        val fromJson = jsonDecoder.decode(ReplayFixtures.minimalFull).getOrThrow()
        assertEquals(fromJson.copy(version = ReplayValidator.VERSION_V2), fromPb)

        val timeline = FullSnapshotTimeline.create(fromPb).getOrThrow()
        val resolved = timeline.resolveAt(0).getOrThrow()
        assertEquals("home", resolved.state.screenId)
        assertEquals("Hello", resolved.state.nodes[2L]?.text)
    }

    @Test
    fun androidCodecSampleFixture_decodesAndPlaysInPlayer() {
        val resource = javaClass.classLoader.getResource(
            "fixtures/protobuf/v1/android-codec-sample.replay.pb",
        ) ?: error("missing android-codec-sample.replay.pb (regenerate via Android ProtoFramedDocumentCodecTest)")
        val file = File(resource.toURI())
        assertEquals(ReplayContainerKind.PlaintextProtobuf, ReplayContainerDetector.detect(file))

        val document = ReplayContainerDetector.decodeDocument(file).getOrThrow()
        assertEquals(ReplayValidator.SUPPORTED_FORMAT, document.format)
        assertEquals(ReplayValidator.VERSION_V2, document.version)
        assertEquals("home", (document.frames.first() as FullSnapshotFrame).screenId)
        assertEquals("hi", (document.frames.first() as FullSnapshotFrame).nodes[1].text)
        assertTrue(document.frames.any { it is DiffFrame })
        assertTrue(document.frames.any { it is ScreenshotFrame })
        assertEquals("click", document.events.single().type)
        assertEquals("shot", document.resources.single().id)

        val timeline = FullSnapshotTimeline.create(document).getOrThrow()
        val atDiff = timeline.resolveAt(50).getOrThrow()
        assertEquals("bye", atDiff.state.nodes[2L]?.text)
        val atShot = timeline.resolveAt(80).getOrThrow()
        assertEquals("shot", atShot.state.screenshotResourceId)
    }

    /**
     * Prefers the committed classpath fixture (wire-compatible with Android ASRP).
     * If missing (fresh checkout before resources sync), regenerates next to test sources.
     */
    private fun resolveOrCreateMinimalProtobufFixture(): File {
        val resource = javaClass.classLoader.getResource("fixtures/protobuf/v1/minimal.replay.pb")
        if (resource != null) {
            return File(resource.toURI())
        }
        val document = jsonDecoder.decode(ReplayFixtures.minimalFull).getOrThrow()
        val bytes = ProtoReplayDecoder.encodeToByteArray(document, runId = "fixture-minimal")
        val out = File(
            "src/jvmTest/resources/fixtures/protobuf/v1/minimal.replay.pb",
        ).canonicalFile
        out.parentFile.mkdirs()
        out.writeBytes(bytes)
        return out
    }

    private fun assertSemanticEquivalence(json: String) {
        val fromJson = jsonDecoder.decode(json).getOrThrow()
        val bytes = ProtoReplayDecoder.encodeToByteArray(fromJson)
        val fromPb = ProtoReplayDecoder.decode(bytes).getOrThrow()
        assertEquals(fromJson.copy(version = ReplayValidator.VERSION_V2), fromPb)
        assertTimelineEquivalence(fromJson.copy(version = ReplayValidator.VERSION_V2), fromPb)
    }

    private fun assertTimelineEquivalence(a: ReplayDocument, b: ReplayDocument) {
        val timelineA = FullSnapshotTimeline.create(a).getOrThrow()
        val timelineB = FullSnapshotTimeline.create(b).getOrThrow()
        assertEquals(timelineA.durationMs, timelineB.durationMs)

        val sampleTimes = linkedSetOf(0L)
        for (frame in a.frames) {
            sampleTimes.add(frame.timestampMs)
            when (frame) {
                is FullSnapshotFrame,
                is DiffFrame,
                is ScreenshotFrame,
                is `fun`.abbas.session_replay_player.replay.model.WindowDiffFrame,
                is `fun`.abbas.session_replay_player.replay.model.SceneSnapshotFrame,
                -> Unit
            }
        }
        for (event in a.events) {
            sampleTimes.add(event.timestampMs)
        }
        for (t in sampleTimes) {
            val ra = timelineA.resolveAt(t).getOrThrow()
            val rb = timelineB.resolveAt(t).getOrThrow()
            assertEquals(ra.state, rb.state, "state mismatch at $t")
            assertEquals(ra.frameKind, rb.frameKind, "frameKind mismatch at $t")
        }
    }
}

class ReplayContainerDetectorProtobufTest {

    @Test
    fun detect_asrpMagic_isPlaintextProtobuf() {
        val document = JsonReplayDecoder().decode(ReplayFixtures.minimalFull).getOrThrow()
        val temp = File.createTempFile("detect-asrp-", ".bin")
        try {
            temp.writeBytes(ProtoReplayDecoder.encodeToByteArray(document))
            assertEquals(ReplayContainerKind.PlaintextProtobuf, ReplayContainerDetector.detect(temp))
        } finally {
            temp.delete()
        }
    }

    @Test
    fun detect_replayPbExtensionWithoutMagic_isUnknown() {
        val temp = File.createTempFile("bad-", ".replay.pb")
        try {
            temp.writeBytes(byteArrayOf(0, 1, 2, 3, 4, 5, 6, 7))
            val kind = ReplayContainerDetector.detect(temp)
            assertIs<ReplayContainerKind.Unknown>(kind)
            assertTrue(kind.reason.contains("ASRP") || kind.reason.contains("magic"))
        } finally {
            temp.delete()
        }
    }

    @Test
    fun open_rejectsProtobufAsTextSource() {
        val document = JsonReplayDecoder().decode(ReplayFixtures.minimalFull).getOrThrow()
        val temp = File.createTempFile("open-asrp-", ".replay.pb")
        try {
            temp.writeBytes(ProtoReplayDecoder.encodeToByteArray(document))
            val error = kotlin.runCatching { ReplayContainerDetector.open(temp) }.exceptionOrNull()
            assertTrue(error is `fun`.abbas.session_replay_player.replay.crypto.ReplayEnvelopeError.MalformedEnvelope)
        } finally {
            temp.delete()
        }
    }

    @Test
    fun protocolConstants_matchDocumentExpectations() {
        assertEquals("ASRP", ProtocolConstants.MAGIC)
        assertEquals("android-session-replay-pb", ProtocolConstants.FORMAT)
        assertEquals(1, ProtocolConstants.VERSION)
    }

    @Test
    fun decode_inputStream_enforcesMaxFileBytes() {
        val document = JsonReplayDecoder().decode(ReplayFixtures.minimalFull).getOrThrow()
        val bytes = ProtoReplayDecoder.encodeToByteArray(document)
        assertTrue(bytes.size > 8)
        val error = ProtoReplayDecoder.decode(
            input = bytes.inputStream(),
            maxFileBytes = 8L,
        ).exceptionOrNull()
        assertIs<ReplayDecodeError.LimitExceeded>(error)
    }
}

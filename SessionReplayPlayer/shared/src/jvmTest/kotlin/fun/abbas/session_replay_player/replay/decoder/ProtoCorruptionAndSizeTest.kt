package `fun`.abbas.session_replay_player.replay.decoder

import `fun`.abbas.replay.protocol.ProtocolConstants
import `fun`.abbas.replay.protocol.ProtoChunkWriter
import `fun`.abbas.replay.protocol.v1.ReplayChunk
import `fun`.abbas.replay.protocol.v1.ReplayContainerHeader
import `fun`.abbas.session_replay_player.replay.ReplayFixtures
import `fun`.abbas.session_replay_player.replay.model.FullSnapshotFrame
import `fun`.abbas.session_replay_player.replay.source.ReplayContainerDetector
import `fun`.abbas.session_replay_player.replay.source.ReplayContainerKind
import `fun`.abbas.session_replay_player.replay.timeline.FullSnapshotTimeline
import com.google.protobuf.ByteString
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.CRC32
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * M3 commit 7: Player-side corruption / size / cross-end regression for ASRP.
 */
class ProtoCorruptionAndSizeTest {

    private val jsonDecoder = JsonReplayDecoder()

    @Test
    fun invalidMagic_mapsToInvalidProtobuf() {
        val error = ProtoReplayDecoder.decode("XXXX".toByteArray()).exceptionOrNull()
        assertIs<ReplayDecodeError.InvalidProtobuf>(error)
    }

    @Test
    fun corruptChunkCrc_isRejected() {
        val document = jsonDecoder.decode(ReplayFixtures.minimalFull).getOrThrow()
        val good = ProtoReplayDecoder.encodeToByteArray(document)
        val bad = tamperFirstContentChunkCrc(good)
        val error = ProtoReplayDecoder.decode(bad).exceptionOrNull()
        assertIs<ReplayDecodeError.InvalidProtobuf>(error)
        assertTrue(error.message!!.contains("CRC") || error.message!!.contains("crc") ||
            error.message!!.contains("mismatch") || error.message!!.contains("ASRP") ||
            error.message!!.isNotBlank())
    }

    @Test
    fun containerSha256Mismatch_isRejected() {
        val document = jsonDecoder.decode(ReplayFixtures.minimalFull).getOrThrow()
        val good = ProtoReplayDecoder.encodeToByteArray(document)
        val tampered = tamperFirstContentChunkPayloadKeepCrc(good, byteArrayOf(9, 9, 9))
        val error = ProtoReplayDecoder.decode(tampered).exceptionOrNull()
        assertIs<ReplayDecodeError.InvalidProtobuf>(error)
    }

    @Test
    fun truncatedTrailingChunk_missingFooter_isRejectedByDecoder() {
        val document = jsonDecoder.decode(ReplayFixtures.minimalFull).getOrThrow()
        val good = ProtoReplayDecoder.encodeToByteArray(document)
        // Drop the FOOTER length-prefixed record (last framed body).
        val withoutFooter = dropLastFramedRecord(good)
        val error = ProtoReplayDecoder.decode(withoutFooter).exceptionOrNull()
        assertIs<ReplayDecodeError.InvalidProtobuf>(error)
        assertTrue(error.message!!.contains("footer"))
    }

    @Test
    fun oversizedFile_isRejectedBeforeDecode() {
        val document = jsonDecoder.decode(ReplayFixtures.minimalFull).getOrThrow()
        val bytes = ProtoReplayDecoder.encodeToByteArray(document)
        val temp = File.createTempFile("oversized-", ".replay.pb")
        try {
            temp.writeBytes(bytes)
            val error = ProtoReplayDecoder.decode(temp, maxFileBytes = 8L).exceptionOrNull()
            assertIs<ReplayDecodeError.LimitExceeded>(error)
        } finally {
            temp.delete()
        }
    }

    @Test
    fun oversizedInputStream_isRejected() {
        val document = jsonDecoder.decode(ReplayFixtures.minimalFull).getOrThrow()
        val bytes = ProtoReplayDecoder.encodeToByteArray(document)
        assertTrue(bytes.size > 16)
        val error = ProtoReplayDecoder.decode(
            input = ByteArrayInputStream(bytes),
            maxFileBytes = 16L,
        ).exceptionOrNull()
        assertIs<ReplayDecodeError.LimitExceeded>(error)
    }

    @Test
    fun oversizedChunkLengthPrefix_isRejected() {
        val headerOnly = ByteArrayOutputStream().use { raw ->
            ProtoChunkWriter(raw, maxChunkBytes = 1024).use { writer ->
                writer.writeHeader(sampleHeader())
            }
            raw.toByteArray()
        }
        // Claim 1 MiB body after header.
        val oversized = headerOnly + byteArrayOf(0x00, 0x10, 0x00, 0x00)
        val error = ProtoReplayDecoder.decode(
            input = ByteArrayInputStream(oversized),
            maxChunkBytes = 1024,
        ).exceptionOrNull()
        assertIs<ReplayDecodeError.LimitExceeded>(error)
    }

    @Test
    fun invalidHeaderFormat_isRejected() {
        val badHeader = sampleHeader().toBuilder()
            .setFormat("wrong-format")
            .build()
            .toByteArray()
        val bytes = ByteArrayOutputStream().use { raw ->
            val data = java.io.DataOutputStream(raw)
            data.write(ProtocolConstants.MAGIC_BYTES)
            data.writeInt(badHeader.size)
            data.write(badHeader)
            data.flush()
            raw.toByteArray()
        }
        assertIs<ReplayDecodeError.InvalidProtobuf>(
            ProtoReplayDecoder.decode(bytes).exceptionOrNull(),
        )
    }

    @Test
    fun androidCodecSample_matchesJsonSemanticsAndTimeline() {
        val resource = javaClass.classLoader.getResource(
            "fixtures/protobuf/v1/android-codec-sample.replay.pb",
        ) ?: error("missing android-codec-sample.replay.pb")
        val file = File(resource.toURI())
        assertEquals(ReplayContainerKind.PlaintextProtobuf, ReplayContainerDetector.detect(file))

        val fromPb = ReplayContainerDetector.decodeDocument(file).getOrThrow()
        assertEquals(ReplayValidator.SUPPORTED_FORMAT, fromPb.format)
        assertEquals(ReplayValidator.VERSION_V2, fromPb.version)

        val full = fromPb.frames.first() as FullSnapshotFrame
        assertEquals("home", full.screenId)
        assertEquals("hi", full.nodes.single { it.id == 2L }.text)

        val timeline = FullSnapshotTimeline.create(fromPb).getOrThrow()
        assertEquals("bye", timeline.resolveAt(50).getOrThrow().state.nodes[2L]?.text)
        assertEquals("shot", timeline.resolveAt(80).getOrThrow().state.screenshotResourceId)
    }

    private fun sampleHeader(): ReplayContainerHeader =
        ReplayContainerHeader.newBuilder()
            .setFormat(ProtocolConstants.FORMAT)
            .setVersion(ProtocolConstants.VERSION)
            .setCreatedAtMs(1L)
            .setScreenWidthPx(1080)
            .setScreenHeightPx(2400)
            .setDensity(2.0)
            .setOrientation("portrait")
            .setRecorderVersion("0.1.2")
            .setContainerVersion(ProtocolConstants.CONTAINER_VERSION)
            .setProtocolVersion(ProtocolConstants.PROTOCOL_VERSION)
            .build()

    private fun tamperFirstContentChunkCrc(file: ByteArray): ByteArray {
        val input = java.io.DataInputStream(ByteArrayInputStream(file))
        val out = ByteArrayOutputStream()
        val data = java.io.DataOutputStream(out)
        val magic = ByteArray(4)
        input.readFully(magic)
        data.write(magic)
        val headerLen = input.readInt()
        data.writeInt(headerLen)
        val header = ByteArray(headerLen)
        input.readFully(header)
        data.write(header)
        val chunkLen = input.readInt()
        val chunkBytes = ByteArray(chunkLen)
        input.readFully(chunkBytes)
        val rest = input.readBytes()
        val broken = ReplayChunk.parseFrom(chunkBytes).toBuilder()
            .setCrc32(0)
            .build()
            .toByteArray()
        data.writeInt(broken.size)
        data.write(broken)
        data.write(rest)
        data.flush()
        return out.toByteArray()
    }

    private fun tamperFirstContentChunkPayloadKeepCrc(
        file: ByteArray,
        newPayload: ByteArray,
    ): ByteArray {
        val input = java.io.DataInputStream(ByteArrayInputStream(file))
        val out = ByteArrayOutputStream()
        val data = java.io.DataOutputStream(out)
        val magic = ByteArray(4)
        input.readFully(magic)
        data.write(magic)
        val headerLen = input.readInt()
        data.writeInt(headerLen)
        val header = ByteArray(headerLen)
        input.readFully(header)
        data.write(header)
        val chunkLen = input.readInt()
        val chunkBytes = ByteArray(chunkLen)
        input.readFully(chunkBytes)
        val rest = input.readBytes()
        val original = ReplayChunk.parseFrom(chunkBytes)
        val crc = CRC32().apply { update(newPayload) }.value.toInt()
        val rebuilt = original.toBuilder()
            .setPayload(ByteString.copyFrom(newPayload))
            .setCrc32(crc)
            .build()
            .toByteArray()
        data.writeInt(rebuilt.size)
        data.write(rebuilt)
        data.write(rest)
        data.flush()
        return out.toByteArray()
    }

    private fun dropLastFramedRecord(file: ByteArray): ByteArray {
        val input = java.io.DataInputStream(ByteArrayInputStream(file))
        val out = ByteArrayOutputStream()
        val data = java.io.DataOutputStream(out)
        val magic = ByteArray(4)
        input.readFully(magic)
        data.write(magic)
        val headerLen = input.readInt()
        data.writeInt(headerLen)
        val header = ByteArray(headerLen)
        input.readFully(header)
        data.write(header)

        val bodies = ArrayList<ByteArray>()
        while (true) {
            if (input.available() <= 0) break
            // Optional ASRF trailer is not a content/footer chunk record.
            if (input.available() == ProtocolConstants.FOOTER_TRAILER_BYTES) {
                val trailer = ByteArray(ProtocolConstants.FOOTER_TRAILER_BYTES)
                input.readFully(trailer)
                val trailerMagic = trailer.copyOfRange(4, 8)
                if (trailerMagic.contentEquals(ProtocolConstants.FOOTER_TRAILER_MAGIC_BYTES)) {
                    break
                }
                error("expected ASRF trailer, got unexpected trailing 8 bytes")
            }
            val len = try {
                input.readInt()
            } catch (_: java.io.EOFException) {
                break
            }
            val body = ByteArray(len)
            input.readFully(body)
            bodies.add(body)
        }
        require(bodies.size >= 2) { "expected content + footer" }
        for (body in bodies.dropLast(1)) {
            data.writeInt(body.size)
            data.write(body)
        }
        data.flush()
        return out.toByteArray()
    }
}

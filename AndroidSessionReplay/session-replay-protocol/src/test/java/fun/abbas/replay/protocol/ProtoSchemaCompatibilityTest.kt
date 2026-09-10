package `fun`.abbas.replay.protocol

import `fun`.abbas.replay.protocol.v1.ChunkType
import `fun`.abbas.replay.protocol.v1.FullFrame
import `fun`.abbas.replay.protocol.v1.ReplayChunk
import `fun`.abbas.replay.protocol.v1.ReplayContainerHeader
import `fun`.abbas.replay.protocol.v1.ReplayFooter
import `fun`.abbas.replay.protocol.v1.ReplayFramePayload
import `fun`.abbas.replay.protocol.v1.ReplayNode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class ProtoSchemaCompatibilityTest {

    @Test
    fun protocolConstants_matchFrozenWireIdentity() {
        assertEquals("ASRP", ProtocolConstants.MAGIC)
        assertArrayEquals(
            byteArrayOf(0x41, 0x53, 0x52, 0x50),
            ProtocolConstants.MAGIC_BYTES,
        )
        assertEquals("android-session-replay-pb", ProtocolConstants.FORMAT)
        assertEquals(1, ProtocolConstants.VERSION)
        assertEquals(1, ProtocolConstants.CONTAINER_VERSION)
        assertEquals(1, ProtocolConstants.PROTOCOL_VERSION)
        assertEquals(2, ProtocolConstants.PROTOCOL_VERSION_WITH_COMPRESSION)
        assertEquals(2, ProtocolConstants.MAX_PROTOCOL_VERSION)
        assertTrue(ProtocolConstants.MAX_CHUNK_BYTES > 0)
    }

    @Test
    fun containerHeader_roundTrips_andIgnoresUnknownFields() {
        val original = ReplayContainerHeader.newBuilder()
            .setFormat(ProtocolConstants.FORMAT)
            .setVersion(ProtocolConstants.VERSION)
            .setCreatedAtMs(1_700_000_000_000L)
            .setScreenWidthPx(1080)
            .setScreenHeightPx(2400)
            .setDensity(2.75)
            .setOrientation("portrait")
            .setRecorderVersion("0.1.2")
            .setRunId("run-1")
            .setContainerVersion(ProtocolConstants.CONTAINER_VERSION)
            .setProtocolVersion(ProtocolConstants.PROTOCOL_VERSION)
            .build()

        val parsed = ReplayContainerHeader.parseFrom(original.toByteArray())
        assertEquals(original, parsed)

        // Append unknown field 99 (length-delimited "future") — lite readers must not crash.
        val withUnknown = appendLengthDelimitedField(original.toByteArray(), fieldNumber = 99, "future")
        val tolerant = ReplayContainerHeader.parseFrom(withUnknown)
        assertEquals(ProtocolConstants.FORMAT, tolerant.getFormat())
        assertEquals(ProtocolConstants.VERSION, tolerant.getVersion())
        assertEquals(original.createdAtMs, tolerant.createdAtMs)
    }

    @Test
    fun chunkAndFooter_roundTrip() {
        val chunk = ReplayChunk.newBuilder()
            .setType(ChunkType.FULL_SNAPSHOT)
            .setSequence(0L)
            .setFirstTimestampMs(0L)
            .setLastTimestampMs(0L)
            .setPayload(
                ReplayFramePayload.newBuilder()
                    .setTimestampMs(0L)
                    .setScreenId("home")
                    .setFull(
                        FullFrame.newBuilder()
                            .addNodes(
                                ReplayNode.newBuilder()
                                    .setId(1L)
                                    .setType("container")
                                    .setLeft(0.0)
                                    .setTop(0.0)
                                    .setRight(1080.0)
                                    .setBottom(2400.0)
                                    .setVisibility("visible")
                                    .setAlpha(1.0)
                                    .build(),
                            )
                            .build(),
                    )
                    .build()
                    .toByteString(),
            )
            .setCrc32(0x12345678)
            .build()

        assertEquals(chunk, ReplayChunk.parseFrom(chunk.toByteArray()))

        val footer = ReplayFooter.newBuilder()
            .setChunkCount(1L)
            .setDurationMs(0L)
            .setFullSnapshotCount(1L)
            .build()
        assertEquals(footer, ReplayFooter.parseFrom(footer.toByteArray()))
    }

    @Test
    fun unknownChunkType_doesNotCrashParser() {
        val raw = ReplayChunk.newBuilder()
            .setTypeValue(999)
            .setSequence(1L)
            .build()
            .toByteArray()

        val parsed = ReplayChunk.parseFrom(raw)
        assertEquals(999, parsed.typeValue)
        assertEquals(ChunkType.UNRECOGNIZED, parsed.type)
    }

    private fun appendLengthDelimitedField(
        message: ByteArray,
        fieldNumber: Int,
        utf8: String,
    ): ByteArray {
        val payload = utf8.toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        out.write(message)
        writeVarint(out, (fieldNumber shl 3) or 2)
        writeVarint(out, payload.size)
        out.write(payload)
        return out.toByteArray()
    }

    private fun writeVarint(out: ByteArrayOutputStream, value: Int) {
        var v = value
        while (v and 0x7F.inv() != 0) {
            out.write((v and 0x7F) or 0x80)
            v = v ushr 7
        }
        out.write(v)
    }
}

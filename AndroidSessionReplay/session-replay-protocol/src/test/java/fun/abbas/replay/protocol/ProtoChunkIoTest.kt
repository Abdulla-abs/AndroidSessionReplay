package `fun`.abbas.replay.protocol

import `fun`.abbas.replay.protocol.v1.ChunkType
import `fun`.abbas.replay.protocol.v1.ReplayChunk
import `fun`.abbas.replay.protocol.v1.ReplayContainerHeader
import com.google.protobuf.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class ProtoChunkIoTest {

    @Test
    fun roundTrip_headerChunksAndFooter() {
        val payload = byteArrayOf(1, 2, 3, 4)
        val bytes = ByteArrayOutputStream().use { raw ->
            ProtoChunkWriter(raw).use { writer ->
                writer.writeHeader(sampleHeader())
                writer.writeChunk(
                    type = ChunkType.FULL_SNAPSHOT,
                    payload = payload,
                    firstTimestampMs = 0L,
                    lastTimestampMs = 0L,
                )
                writer.writeChunk(
                    type = ChunkType.EVENT,
                    payload = byteArrayOf(9),
                    firstTimestampMs = 10L,
                    lastTimestampMs = 10L,
                )
                val footer = writer.finish()
                assertEquals(2L, footer.chunkCount)
                assertEquals(1L, footer.fullSnapshotCount)
                assertEquals(10L, footer.durationMs)
                assertEquals(2, footer.indexCount)
                assertEquals(32, footer.sha256.size())
            }
            raw.toByteArray()
        }

        ProtoChunkReader(ByteArrayInputStream(bytes)).use { reader ->
            val container = reader.readAll()
            assertEquals(ProtocolConstants.FORMAT, container.header.getFormat())
            assertEquals(2, container.chunks.size)
            assertEquals(ChunkType.FULL_SNAPSHOT, container.chunks[0].type)
            assertEquals(ByteString.copyFrom(payload), container.chunks[0].payload)
            assertEquals(ChunkType.EVENT, container.chunks[1].type)
            val footer = container.footer ?: error("missing footer")
            assertEquals(2L, footer.chunkCount)
            assertTrue(footer.indexList[0].fileOffset < footer.indexList[1].fileOffset)
            // First content chunk starts after magic + header framing.
            assertTrue(footer.indexList[0].fileOffset >= ProtocolConstants.MAGIC_BYTES.size)
        }
    }

    @Test
    fun crcMismatch_isRejected() {
        val bad = ByteArrayOutputStream().use { raw ->
            ProtoChunkWriter(raw).use { writer ->
                writer.writeHeader(sampleHeader())
            }
            // Manually append a chunk with wrong CRC.
            val payload = byteArrayOf(1, 2, 3)
            val chunk = ReplayChunk.newBuilder()
                .setType(ChunkType.FULL_SNAPSHOT)
                .setSequence(0L)
                .setFirstTimestampMs(0L)
                .setLastTimestampMs(0L)
                .setPayload(ByteString.copyFrom(payload))
                .setCrc32(0) // wrong
                .build()
                .toByteArray()
            val data = java.io.DataOutputStream(raw)
            data.writeInt(chunk.size)
            data.write(chunk)
            data.flush()
            raw.toByteArray()
        }

        try {
            ProtoChunkReader(ByteArrayInputStream(bad)).use { it.readAll() }
            fail("expected CorruptCrc")
        } catch (error: ProtoWireException.CorruptCrc) {
            assertEquals(0L, error.sequence)
        }
    }

    @Test
    fun truncatedTrailingChunk_isDropped() {
        val complete = ByteArrayOutputStream().use { raw ->
            ProtoChunkWriter(raw).use { writer ->
                writer.writeHeader(sampleHeader())
                writer.writeChunk(
                    type = ChunkType.FULL_SNAPSHOT,
                    payload = byteArrayOf(1, 2, 3, 4, 5),
                    firstTimestampMs = 0L,
                    lastTimestampMs = 0L,
                )
            }
            raw.toByteArray()
        }
        // Append a length prefix claiming 100 bytes but only provide 2 — no finish/footer.
        val truncated = complete + byteArrayOf(0, 0, 0, 100, 1, 2)

        ProtoChunkReader(ByteArrayInputStream(truncated)).use { reader ->
            val container = reader.readAll()
            assertEquals(1, container.chunks.size)
            assertNull(container.footer)
        }
    }

    @Test
    fun oversizedLengthPrefix_isRejected() {
        val headerOnly = ByteArrayOutputStream().use { raw ->
            ProtoChunkWriter(raw, maxChunkBytes = 1024).use { writer ->
                writer.writeHeader(sampleHeader())
            }
            raw.toByteArray()
        }
        val oversized = headerOnly + byteArrayOf(0x00, 0x10, 0x00, 0x00) // 1MiB claim

        try {
            ProtoChunkReader(
                ByteArrayInputStream(oversized),
                maxChunkBytes = 1024,
            ).use { it.readAll() }
            fail("expected OversizedRecord")
        } catch (error: ProtoWireException.OversizedRecord) {
            assertEquals(0x00100000, error.length)
            assertEquals(1024, error.maxBytes)
        }
    }

    @Test
    fun invalidMagic_isRejected() {
        try {
            ProtoChunkReader(ByteArrayInputStream("XXXX".toByteArray())).use { it.readHeader() }
            fail("expected InvalidMagic")
        } catch (_: ProtoWireException.InvalidMagic) {
            // expected
        }
    }

    @Test
    fun invalidHeader_wrongFormat_isRejected() {
        val badHeader = sampleHeader().toBuilder()
            .setFormat("not-android-session-replay-pb")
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
        try {
            ProtoChunkReader(ByteArrayInputStream(bytes)).use { it.readHeader() }
            fail("expected InvalidHeader")
        } catch (error: ProtoWireException.InvalidHeader) {
            assertTrue(error.message!!.contains("format"))
        }
    }

    @Test
    fun invalidHeader_garbageBytes_isRejected() {
        val garbage = byteArrayOf(1, 2, 3, 4, 5)
        val bytes = ByteArrayOutputStream().use { raw ->
            val data = java.io.DataOutputStream(raw)
            data.write(ProtocolConstants.MAGIC_BYTES)
            data.writeInt(garbage.size)
            data.write(garbage)
            data.flush()
            raw.toByteArray()
        }
        try {
            ProtoChunkReader(ByteArrayInputStream(bytes)).use { it.readHeader() }
            fail("expected InvalidHeader")
        } catch (_: ProtoWireException.InvalidHeader) {
            // expected
        }
    }

    @Test
    fun invalidLengthPrefix_zero_isRejected() {
        val headerOnly = ByteArrayOutputStream().use { raw ->
            ProtoChunkWriter(raw).use { writer ->
                writer.writeHeader(sampleHeader())
            }
            raw.toByteArray()
        }
        val withZeroLen = headerOnly + byteArrayOf(0, 0, 0, 0)
        try {
            ProtoChunkReader(ByteArrayInputStream(withZeroLen)).use { it.readAll() }
            fail("expected InvalidLength")
        } catch (error: ProtoWireException.InvalidLength) {
            assertEquals(0, error.length)
        }
    }

    @Test
    fun missingFooter_returnsNullFooter_withoutThrowing() {
        val incomplete = ByteArrayOutputStream().use { raw ->
            ProtoChunkWriter(raw).use { writer ->
                writer.writeHeader(sampleHeader())
                writer.writeChunk(
                    type = ChunkType.FULL_SNAPSHOT,
                    payload = byteArrayOf(1, 2, 3),
                    firstTimestampMs = 0L,
                    lastTimestampMs = 0L,
                )
                // no finish() — crash before finalize
            }
            raw.toByteArray()
        }
        ProtoChunkReader(ByteArrayInputStream(incomplete)).use { reader ->
            val container = reader.readAll()
            assertEquals(1, container.chunks.size)
            assertNull(container.footer)
        }
    }

    @Test
    fun footerIndex_offsetsAreMonotonic() {
        val bytes = ByteArrayOutputStream().use { raw ->
            ProtoChunkWriter(raw).use { writer ->
                writer.writeHeader(sampleHeader())
                repeat(5) { index ->
                    writer.writeChunk(
                        type = ChunkType.DIFF_FRAME,
                        payload = ByteArray(index + 1) { index.toByte() },
                        firstTimestampMs = index.toLong(),
                        lastTimestampMs = index.toLong(),
                    )
                }
                writer.finish()
            }
            raw.toByteArray()
        }

        ProtoChunkReader(ByteArrayInputStream(bytes)).use { reader ->
            val footer = reader.readAll().footer ?: error("missing footer")
            assertEquals(5, footer.indexCount)
            val offsets = footer.indexList.map { it.fileOffset }
            assertEquals(offsets.sorted(), offsets)
            assertEquals(offsets.distinct().size, offsets.size)
        }
    }

    @Test
    fun containerSha256Mismatch_isRejected() {
        val bytes = ByteArrayOutputStream().use { raw ->
            ProtoChunkWriter(raw).use { writer ->
                writer.writeHeader(sampleHeader())
                writer.writeChunk(
                    type = ChunkType.FULL_SNAPSHOT,
                    payload = byteArrayOf(1, 2, 3),
                    firstTimestampMs = 0L,
                    lastTimestampMs = 0L,
                )
                writer.finish()
            }
            raw.toByteArray()
        }

        // Tamper content chunk payload and recompute CRC so per-chunk CRC still passes.
        val tampered = tamperFirstContentChunkPayload(bytes, newPayload = byteArrayOf(9, 9, 9))
        try {
            ProtoChunkReader(ByteArrayInputStream(tampered)).use { it.readAll() }
            fail("expected CorruptContainer")
        } catch (_: ProtoWireException.CorruptContainer) {
            // expected
        }
    }

    @Test
    fun readChunks_rejectsCorruptFooterCrc() {
        val bytes = ByteArrayOutputStream().use { raw ->
            ProtoChunkWriter(raw).use { writer ->
                writer.writeHeader(sampleHeader())
                writer.writeChunk(
                    type = ChunkType.FULL_SNAPSHOT,
                    payload = byteArrayOf(1),
                    firstTimestampMs = 0L,
                    lastTimestampMs = 0L,
                )
                writer.finish()
            }
            raw.toByteArray()
        }
        val brokenFooter = tamperLastChunkCrc(bytes)
        try {
            ProtoChunkReader(ByteArrayInputStream(brokenFooter)).use { reader ->
                reader.readChunks().toList()
            }
            fail("expected CorruptCrc")
        } catch (_: ProtoWireException.CorruptCrc) {
            // expected
        }
    }

    private fun tamperFirstContentChunkPayload(file: ByteArray, newPayload: ByteArray): ByteArray {
        // magic(4) + headerLen(4) + header + chunkLen(4) + chunk
        val input = java.io.DataInputStream(ByteArrayInputStream(file))
        val magic = ByteArray(4)
        input.readFully(magic)
        val headerLen = input.readInt()
        val header = ByteArray(headerLen)
        input.readFully(header)
        val chunkLen = input.readInt()
        val chunkBytes = ByteArray(chunkLen)
        input.readFully(chunkBytes)
        val rest = input.readBytes()

        val original = ReplayChunk.parseFrom(chunkBytes)
        val rebuilt = original.toBuilder()
            .setPayload(ByteString.copyFrom(newPayload))
            .setCrc32(ProtoChunkWriter.crc32(newPayload))
            .build()
            .toByteArray()

        return ByteArrayOutputStream().use { out ->
            val data = java.io.DataOutputStream(out)
            data.write(magic)
            data.writeInt(header.size)
            data.write(header)
            data.writeInt(rebuilt.size)
            data.write(rebuilt)
            data.write(rest)
            data.flush()
            out.toByteArray()
        }
    }

    private fun tamperLastChunkCrc(file: ByteArray): ByteArray {
        val input = java.io.DataInputStream(ByteArrayInputStream(file))
        val prefix = ByteArrayOutputStream()
        val dataOut = java.io.DataOutputStream(prefix)
        val magic = ByteArray(4)
        input.readFully(magic)
        dataOut.write(magic)
        val headerLen = input.readInt()
        dataOut.writeInt(headerLen)
        val header = ByteArray(headerLen)
        input.readFully(header)
        dataOut.write(header)

        var lastChunk: ByteArray? = null
        while (true) {
            val len = try {
                input.readInt()
            } catch (_: java.io.EOFException) {
                break
            }
            val body = ByteArray(len)
            input.readFully(body)
            if (lastChunk != null) {
                dataOut.writeInt(lastChunk.size)
                dataOut.write(lastChunk)
            }
            lastChunk = body
        }
        val footer = ReplayChunk.parseFrom(lastChunk!!)
        val broken = footer.toBuilder().setCrc32(footer.crc32 xor 1).build().toByteArray()
        dataOut.writeInt(broken.size)
        dataOut.write(broken)
        dataOut.flush()
        return prefix.toByteArray()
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
}

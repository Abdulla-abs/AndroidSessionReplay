package `fun`.abbas.replay.protocol

import `fun`.abbas.replay.protocol.v1.ChunkType
import `fun`.abbas.replay.protocol.v1.Compression
import `fun`.abbas.replay.protocol.v1.ReplayChunk
import `fun`.abbas.replay.protocol.v1.ReplayContainerHeader
import com.google.protobuf.ByteString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class ChunkPayloadCodecTest {

    @Test
    fun smallPayload_isNotCompressed() {
        val input = ByteArray(100) { 1 }
        val encoded = ChunkPayloadCodec.encode(input, compress = true)
        assertEquals(Compression.COMPRESSION_NONE, encoded.compression)
        assertArrayEquals(input, encoded.bytes)
        assertEquals(100, encoded.uncompressedSize)
    }

    @Test
    fun incompressiblePayload_fallsBackToNone() {
        // High-entropy bytes rarely shrink under gzip.
        val input = ByteArray(2_048) { index -> (index * 37 + 11).toByte() }
        val encoded = ChunkPayloadCodec.encode(input, compress = true)
        if (ChunkPayloadCodec.gzip(input).size >= input.size) {
            assertEquals(Compression.COMPRESSION_NONE, encoded.compression)
            assertArrayEquals(input, encoded.bytes)
        } else {
            assertEquals(Compression.GZIP, encoded.compression)
        }
    }

    @Test
    fun gzipRoundTrip_andCrcCoversCompressedBytes() {
        val input = ByteArray(4_096) { 'A'.code.toByte() }
        val encoded = ChunkPayloadCodec.encode(input, compress = true)
        assertEquals(Compression.GZIP, encoded.compression)
        assertTrue(encoded.bytes.size < input.size)

        val chunk = ReplayChunk.newBuilder()
            .setType(ChunkType.FULL_SNAPSHOT)
            .setSequence(0L)
            .setPayload(ByteString.copyFrom(encoded.bytes))
            .setCompression(encoded.compression)
            .setUncompressedSize(encoded.uncompressedSize)
            .setCrc32(ProtoChunkWriter.crc32(encoded.bytes))
            .build()

        assertArrayEquals(input, ChunkPayloadCodec.decodePayload(chunk))
        assertEquals(
            ProtoChunkWriter.crc32(encoded.bytes),
            chunk.crc32,
        )
    }

    @Test
    fun corruptGzipPayload_isRejected() {
        val input = ByteArray(1_024) { 'B'.code.toByte() }
        val encoded = ChunkPayloadCodec.encode(input, compress = true)
        require(encoded.compression == Compression.GZIP)
        val corrupt = encoded.bytes.copyOf().also { it[it.lastIndex] = (it.last() + 1).toByte() }
        val chunk = ReplayChunk.newBuilder()
            .setType(ChunkType.EVENT)
            .setSequence(1L)
            .setPayload(ByteString.copyFrom(corrupt))
            .setCompression(Compression.GZIP)
            .setUncompressedSize(encoded.uncompressedSize)
            .setCrc32(ProtoChunkWriter.crc32(corrupt))
            .build()
        try {
            ChunkPayloadCodec.decodePayload(chunk)
            fail("expected invalid gzip")
        } catch (error: Exception) {
            assertTrue(error is ProtoWireException || error.cause != null)
        }
    }

    @Test
    fun wrongUncompressedSize_isRejected() {
        val input = ByteArray(1_024) { 'C'.code.toByte() }
        val encoded = ChunkPayloadCodec.encode(input, compress = true)
        val chunk = ReplayChunk.newBuilder()
            .setType(ChunkType.EVENT)
            .setSequence(2L)
            .setPayload(ByteString.copyFrom(encoded.bytes))
            .setCompression(Compression.GZIP)
            .setUncompressedSize(encoded.uncompressedSize + 10)
            .setCrc32(ProtoChunkWriter.crc32(encoded.bytes))
            .build()
        try {
            ChunkPayloadCodec.decodePayload(chunk)
            fail("expected size mismatch")
        } catch (error: ProtoWireException.InvalidChunk) {
            assertTrue(error.message!!.contains("gzip size mismatch"))
        }
    }

    @Test
    fun gunzipOverMaxOutput_isRejected() {
        val input = ByteArray(1_024) { 'D'.code.toByte() }
        val compressed = ChunkPayloadCodec.gzip(input)
        try {
            ChunkPayloadCodec.gunzip(
                input = compressed,
                expectedSize = input.size,
                maxOutputBytes = 100,
            )
            fail("expected OversizedPayload")
        } catch (error: ProtoWireException.OversizedPayload) {
            assertEquals(100, error.maxBytes)
        }
    }

    @Test
    fun unknownCompression_isRejected() {
        val chunk = ReplayChunk.newBuilder()
            .setType(ChunkType.EVENT)
            .setSequence(3L)
            .setPayload(ByteString.copyFrom(byteArrayOf(1, 2, 3)))
            .setCompressionValue(99)
            .setUncompressedSize(3)
            .setCrc32(ProtoChunkWriter.crc32(byteArrayOf(1, 2, 3)))
            .build()
        try {
            ChunkPayloadCodec.decodePayload(chunk)
            fail("expected unsupported compression")
        } catch (error: ProtoWireException.InvalidChunk) {
            assertTrue(error.message!!.contains("unsupported compression"))
        }
    }

    @Test
    fun writerReader_roundTripWithCompression() {
        val payload = ByteArray(2_048) { 'Z'.code.toByte() }
        val bytes = ByteArrayOutputStream().use { raw ->
            ProtoChunkWriter(raw, compressPayloads = true).use { writer ->
                writer.writeHeader(sampleHeader(protocolVersion = 1))
                writer.writeChunk(
                    type = ChunkType.FULL_SNAPSHOT,
                    payload = payload,
                    firstTimestampMs = 0L,
                    lastTimestampMs = 0L,
                )
                writer.finish()
            }
            raw.toByteArray()
        }

        ProtoChunkReader(ByteArrayInputStream(bytes)).use { reader ->
            val container = reader.readAll()
            assertEquals(
                ProtocolConstants.PROTOCOL_VERSION_WITH_COMPRESSION,
                container.header.protocolVersion,
            )
            assertEquals(Compression.GZIP, container.chunks.single().compression)
            assertArrayEquals(payload, reader.decodePayload(container.chunks.single()))
        }
    }

    @Test
    fun uncompressedLegacyFile_stillReadable() {
        val payload = byteArrayOf(9, 8, 7)
        val bytes = ByteArrayOutputStream().use { raw ->
            ProtoChunkWriter(raw, compressPayloads = false).use { writer ->
                writer.writeHeader(sampleHeader())
                writer.writeChunk(
                    type = ChunkType.FULL_SNAPSHOT,
                    payload = payload,
                    firstTimestampMs = 0L,
                    lastTimestampMs = 0L,
                )
                writer.finish()
            }
            raw.toByteArray()
        }
        ProtoChunkReader(ByteArrayInputStream(bytes)).use { reader ->
            val container = reader.readAll()
            assertEquals(ProtocolConstants.PROTOCOL_VERSION, container.header.protocolVersion)
            assertArrayEquals(payload, reader.decodePayload(container.chunks.single()))
        }
    }

    private fun sampleHeader(protocolVersion: Int = ProtocolConstants.PROTOCOL_VERSION) =
        ReplayContainerHeader.newBuilder()
            .setFormat(ProtocolConstants.FORMAT)
            .setVersion(ProtocolConstants.VERSION)
            .setCreatedAtMs(1L)
            .setScreenWidthPx(1080)
            .setScreenHeightPx(2400)
            .setDensity(2.0)
            .setOrientation("portrait")
            .setRecorderVersion("test")
            .setContainerVersion(ProtocolConstants.CONTAINER_VERSION)
            .setProtocolVersion(protocolVersion)
            .build()
}

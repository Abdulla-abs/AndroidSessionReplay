package `fun`.abbas.replay.protocol

import `fun`.abbas.replay.protocol.v1.ChunkType
import `fun`.abbas.replay.protocol.v1.ReplayChunk
import `fun`.abbas.replay.protocol.v1.ReplayContainerHeader
import `fun`.abbas.replay.protocol.v1.ReplayFooter
import com.google.protobuf.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.zip.CRC32

class ProtoRandomAccessReaderTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun footerTrailer_offsetsMatchIndexAndSeek() {
        val file = temp.newFile("seek.replay.pb")
        val payloads = listOf(
            byteArrayOf(1, 1, 1),
            byteArrayOf(2, 2),
            byteArrayOf(3),
        )
        FileOutputStream(file).use { out ->
            ProtoChunkWriter(out, writeFooterTrailer = true).use { writer ->
                writer.writeHeader(sampleHeader())
                writer.writeChunk(ChunkType.FULL_SNAPSHOT, payloads[0], 0L, 0L)
                writer.writeChunk(ChunkType.DIFF_FRAME, payloads[1], 50L, 50L)
                writer.writeChunk(ChunkType.FULL_SNAPSHOT, payloads[2], 100L, 100L)
                writer.finish()
            }
        }

        RandomAccessFile(file, "r").use { raf ->
            ProtoRandomAccessReader(raf).use { reader ->
                val footer = reader.readFooterIndex()
                assertEquals(3, footer.indexCount)
                for (entry in footer.indexList) {
                    raf.seek(entry.fileOffset)
                    val length = raf.readInt()
                    assertEquals(entry.encodedLength, length.toLong() + 4L)
                }

                when (val seek = reader.seekTo(75L)) {
                    is ReplaySeekResult.Chunks -> {
                        assertEquals(0L, seek.snapshot.timestampMs)
                        assertEquals(2, seek.chunks.size)
                        assertEquals(ChunkType.FULL_SNAPSHOT, seek.chunks[0].type)
                        assertEquals(ChunkType.DIFF_FRAME, seek.chunks[1].type)
                    }
                    else -> fail("expected chunks, got $seek")
                }

                when (val early = reader.seekTo(0L)) {
                    is ReplaySeekResult.Chunks -> {
                        assertEquals(1, early.chunks.size)
                        assertEquals(0L, early.chunks[0].firstTimestampMs)
                    }
                    else -> fail("expected chunks")
                }

                when (val mid = reader.seekTo(100L)) {
                    is ReplaySeekResult.Chunks -> {
                        assertEquals(100L, mid.snapshot.timestampMs)
                        assertTrue(mid.chunks.any { it.firstTimestampMs == 100L })
                    }
                    else -> fail("expected chunks")
                }
            }
        }
    }

    @Test
    fun missingTrailer_isRejected() {
        val file = temp.newFile("no-trailer.replay.pb")
        FileOutputStream(file).use { out ->
            ProtoChunkWriter(out, writeFooterTrailer = false).use { writer ->
                writer.writeHeader(sampleHeader())
                writer.writeChunk(ChunkType.FULL_SNAPSHOT, byteArrayOf(1), 0L, 0L)
                writer.finish()
            }
        }
        try {
            ProtoRandomAccessReader(file).use { it.readFooterIndex() }
            fail("expected corrupt container")
        } catch (error: ProtoWireException.CorruptContainer) {
            assertTrue(error.message!!.contains("ASRF"))
        }
    }

    @Test
    fun seekBeforeFirstSnapshot_returnsNoSnapshot() {
        val file = temp.newFile("late.replay.pb")
        FileOutputStream(file).use { out ->
            ProtoChunkWriter(out, writeFooterTrailer = true).use { writer ->
                writer.writeHeader(sampleHeader())
                writer.writeChunk(ChunkType.FULL_SNAPSHOT, byteArrayOf(1), 100L, 100L)
                writer.finish()
            }
        }
        ProtoRandomAccessReader(file).use { reader ->
            assertEquals(ReplaySeekResult.NoSnapshot, reader.seekTo(0L))
        }
    }

    @Test
    fun tamperedContentWithRecalculatedCrc_isRejectedByContainerSha256() {
        val original = writeSampleFile("tamper-sha.replay.pb")
        val tampered = File(temp.root, "tamper-sha-out.replay.pb")
        tampered.writeBytes(tamperFirstContentPayloadKeepCrc(original.readBytes()))

        try {
            ProtoRandomAccessReader(tampered).use { it.seekTo(0L) }
            fail("expected container SHA-256 mismatch")
        } catch (error: ProtoWireException.CorruptContainer) {
            assertTrue(error.message!!.contains("SHA-256"))
        }
    }

    @Test
    fun tamperedIndexType_isRejectedEvenWhenSha256Unchanged() {
        // Footer is excluded from container SHA-256, so a malicious index rewrite must
        // still be caught by index↔chunk consistency checks.
        val original = writeSampleFile("tamper-index.replay.pb")
        val tampered = File(temp.root, "tamper-index-out.replay.pb")
        tampered.writeBytes(rewriteFooterIndexType(original.readBytes(), index = 1, type = ChunkType.FULL_SNAPSHOT))

        try {
            ProtoRandomAccessReader(tampered).use { it.readFooterIndex() }
            fail("expected index type mismatch")
        } catch (error: ProtoWireException.CorruptContainer) {
            assertTrue(
                error.message!!.contains("type mismatch") ||
                    error.message!!.contains("FULL_SNAPSHOT"),
            )
        }
    }

    @Test
    fun nonMonotonicIndexOffset_isRejected() {
        val original = writeSampleFile("bad-offset.replay.pb")
        val tampered = File(temp.root, "bad-offset-out.replay.pb")
        tampered.writeBytes(rewriteFooterSwapIndexOffsets(original.readBytes()))

        try {
            ProtoRandomAccessReader(tampered).use { it.readFooterIndex() }
            fail("expected non-monotonic offset rejection")
        } catch (error: ProtoWireException.CorruptContainer) {
            assertTrue(
                error.message!!.contains("fileOffset") ||
                    error.message!!.contains("not strictly increasing"),
            )
        }
    }

    private fun writeSampleFile(name: String): File {
        val file = temp.newFile(name)
        FileOutputStream(file).use { out ->
            ProtoChunkWriter(out, writeFooterTrailer = true).use { writer ->
                writer.writeHeader(sampleHeader())
                writer.writeChunk(ChunkType.FULL_SNAPSHOT, byteArrayOf(1, 1, 1), 0L, 0L)
                writer.writeChunk(ChunkType.DIFF_FRAME, byteArrayOf(2, 2), 50L, 50L)
                writer.writeChunk(ChunkType.FULL_SNAPSHOT, byteArrayOf(3), 100L, 100L)
                writer.finish()
            }
        }
        return file
    }

    private fun sampleHeader() =
        ReplayContainerHeader.newBuilder()
            .setFormat(ProtocolConstants.FORMAT)
            .setVersion(ProtocolConstants.VERSION)
            .setCreatedAtMs(1L)
            .setScreenWidthPx(1)
            .setScreenHeightPx(1)
            .setDensity(1.0)
            .setOrientation("portrait")
            .setRecorderVersion("test")
            .setContainerVersion(ProtocolConstants.CONTAINER_VERSION)
            .setProtocolVersion(ProtocolConstants.PROTOCOL_VERSION)
            .build()

    private fun tamperFirstContentPayloadKeepCrc(file: ByteArray): ByteArray {
        val input = DataInputStream(ByteArrayInputStream(file))
        val out = ByteArrayOutputStream()
        val data = DataOutputStream(out)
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
        val newPayload = byteArrayOf(9, 9, 9) // same length as original framing
        val original = ReplayChunk.parseFrom(chunkBytes)
        require(original.payload.size() == newPayload.size) {
            "tamper helper requires same-sized payload to preserve framing"
        }
        val crc = CRC32().apply { update(newPayload) }.value.toInt()
        val rebuilt = original.toBuilder()
            .setPayload(ByteString.copyFrom(newPayload))
            .setCompression(`fun`.abbas.replay.protocol.v1.Compression.COMPRESSION_NONE)
            .setUncompressedSize(newPayload.size)
            .setCrc32(crc)
            .build()
            .toByteArray()
        data.writeInt(rebuilt.size)
        data.write(rebuilt)
        data.write(rest)
        data.flush()
        return out.toByteArray()
    }

    private fun rewriteFooterIndexType(file: ByteArray, index: Int, type: ChunkType): ByteArray {
        val parts = splitAsrp(file)
        val footerChunk = ReplayChunk.parseFrom(parts.footerBody)
        val footer = ReplayFooter.parseFrom(footerChunk.payload)
        val entries = footer.indexList.toMutableList()
        entries[index] = entries[index].toBuilder().setType(type).build()
        return rebuildWithFooter(parts, footer.toBuilder().clearIndex().addAllIndex(entries).build())
    }

    private fun rewriteFooterSwapIndexOffsets(file: ByteArray): ByteArray {
        val parts = splitAsrp(file)
        val footerChunk = ReplayChunk.parseFrom(parts.footerBody)
        val footer = ReplayFooter.parseFrom(footerChunk.payload)
        require(footer.indexCount >= 2)
        val entries = footer.indexList.toMutableList()
        val a = entries[0]
        val b = entries[1]
        entries[0] = a.toBuilder().setFileOffset(b.fileOffset).build()
        entries[1] = b.toBuilder().setFileOffset(a.fileOffset).build()
        return rebuildWithFooter(parts, footer.toBuilder().clearIndex().addAllIndex(entries).build())
    }

    private data class AsrpParts(
        val prefix: ByteArray,
        val footerBody: ByteArray,
        val trailer: ByteArray,
    )

    private fun splitAsrp(file: ByteArray): AsrpParts {
        val input = DataInputStream(ByteArrayInputStream(file))
        val prefix = ByteArrayOutputStream()
        val data = DataOutputStream(prefix)
        val magic = ByteArray(4)
        input.readFully(magic)
        data.write(magic)
        val headerLen = input.readInt()
        data.writeInt(headerLen)
        val header = ByteArray(headerLen)
        input.readFully(header)
        data.write(header)

        val bodies = ArrayList<ByteArray>()
        while (input.available() > ProtocolConstants.FOOTER_TRAILER_BYTES) {
            val len = input.readInt()
            val body = ByteArray(len)
            input.readFully(body)
            bodies.add(body)
        }
        require(bodies.size >= 2)
        for (body in bodies.dropLast(1)) {
            data.writeInt(body.size)
            data.write(body)
        }
        val trailer = ByteArray(ProtocolConstants.FOOTER_TRAILER_BYTES)
        input.readFully(trailer)
        return AsrpParts(
            prefix = prefix.toByteArray(),
            footerBody = bodies.last(),
            trailer = trailer,
        )
    }

    private fun rebuildWithFooter(parts: AsrpParts, footer: ReplayFooter): ByteArray {
        val footerPayload = footer.toByteArray()
        val footerChunk = ReplayChunk.newBuilder()
            .setType(ChunkType.FOOTER)
            .setSequence(99L)
            .setFirstTimestampMs(0L)
            .setLastTimestampMs(0L)
            .setPayload(ByteString.copyFrom(footerPayload))
            .setCrc32(CRC32().apply { update(footerPayload) }.value.toInt())
            .build()
            .toByteArray()
        val out = ByteArrayOutputStream()
        val data = DataOutputStream(out)
        data.write(parts.prefix)
        data.writeInt(footerChunk.size)
        data.write(footerChunk)
        data.writeInt(footerChunk.size + 4)
        data.write(ProtocolConstants.FOOTER_TRAILER_MAGIC_BYTES)
        data.flush()
        return out.toByteArray()
    }
}

package `fun`.abbas.replay.protocol

import `fun`.abbas.replay.protocol.v1.ChunkType
import `fun`.abbas.replay.protocol.v1.ReplayContainerHeader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.FileOutputStream
import java.io.RandomAccessFile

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
            // timestamps are relative; seeking before first snapshot timestamp
            assertEquals(ReplaySeekResult.NoSnapshot, reader.seekTo(0L))
        }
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
}

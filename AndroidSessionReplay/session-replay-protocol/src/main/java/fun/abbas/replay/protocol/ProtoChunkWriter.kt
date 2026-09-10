package `fun`.abbas.replay.protocol

import `fun`.abbas.replay.protocol.v1.ChunkType
import `fun`.abbas.replay.protocol.v1.ReplayChunk
import `fun`.abbas.replay.protocol.v1.ReplayContainerHeader
import `fun`.abbas.replay.protocol.v1.ReplayFooter
import com.google.protobuf.ByteString
import java.io.Closeable
import java.io.DataOutputStream
import java.io.Flushable
import java.io.OutputStream
import java.util.zip.CRC32

/**
 * Length-prefixed ASRP writer:
 *
 * ```
 * magic | headerLen | header | (chunkLen | ReplayChunk)* | (footer as ChunkType.FOOTER)
 * ```
 *
 * Does not close the underlying [output]; call [finish] then [close] (flush only).
 */
class ProtoChunkWriter(
    output: OutputStream,
    private val maxChunkBytes: Int = ProtocolConstants.MAX_CHUNK_BYTES,
) : Closeable, Flushable {
    private val data = DataOutputStream(output)
    private var sequence = 0L
    private var headerWritten = false
    private var finished = false
    private var closed = false

    private var chunkCount = 0L
    private var fullSnapshotCount = 0L
    private var firstTimestampMs: Long? = null
    private var lastTimestampMs: Long? = null
    private val index = ArrayList<IndexedChunk>()
    private val digest = ProtoWireFraming.newSha256()

    private data class IndexedChunk(
        val sequence: Long,
        val type: ChunkType,
        val timestampMs: Long,
        val fileOffset: Long,
        val encodedLength: Long,
    )

    fun writeHeader(header: ReplayContainerHeader) {
        checkWritable()
        check(!headerWritten) { "header already written" }
        require(header.getFormat() == ProtocolConstants.FORMAT) {
            "header format must be ${ProtocolConstants.FORMAT}"
        }
        require(header.getVersion() == ProtocolConstants.VERSION) {
            "header version must be ${ProtocolConstants.VERSION}"
        }

        data.write(ProtocolConstants.MAGIC_BYTES)
        val bytes = header.toByteArray()
        writeLengthPrefixed(bytes)
        digest.update(ProtocolConstants.MAGIC_BYTES)
        digest.update(ProtoWireFraming.intToBytes(bytes.size))
        digest.update(bytes)
        headerWritten = true
    }

    /**
     * Appends a content chunk. [payload] CRC is computed over these bytes as stored.
     */
    fun writeChunk(
        type: ChunkType,
        payload: ByteArray,
        firstTimestampMs: Long,
        lastTimestampMs: Long,
    ): ReplayChunk {
        checkWritable()
        check(headerWritten) { "header must be written first" }
        require(type != ChunkType.FOOTER && type != ChunkType.CHUNK_TYPE_UNSPECIFIED) {
            "content chunk type must not be FOOTER/UNSPECIFIED"
        }
        require(firstTimestampMs >= 0L && lastTimestampMs >= firstTimestampMs) {
            "invalid timestamp range"
        }

        val crc = crc32(payload)
        val chunk = ReplayChunk.newBuilder()
            .setType(type)
            .setSequence(sequence++)
            .setFirstTimestampMs(firstTimestampMs)
            .setLastTimestampMs(lastTimestampMs)
            .setPayload(ByteString.copyFrom(payload))
            .setCrc32(crc)
            .build()

        val fileOffset = data.size().toLong()
        val encoded = chunk.toByteArray()
        writeLengthPrefixed(encoded)
        digest.update(ProtoWireFraming.intToBytes(encoded.size))
        digest.update(encoded)

        chunkCount++
        if (type == ChunkType.FULL_SNAPSHOT) {
            fullSnapshotCount++
        }
        this.firstTimestampMs = this.firstTimestampMs ?: firstTimestampMs
        this.lastTimestampMs = lastTimestampMs
        index.add(
            IndexedChunk(
                sequence = chunk.sequence,
                type = type,
                timestampMs = firstTimestampMs,
                fileOffset = fileOffset,
                encodedLength = encoded.size.toLong() + 4L,
            ),
        )
        return chunk
    }

    fun write(chunk: ReplayChunk) {
        checkWritable()
        check(headerWritten) { "header must be written first" }
        require(chunk.type != ChunkType.FOOTER) { "use finish() to write footer" }
        val payload = chunk.payload.toByteArray()
        val expectedCrc = crc32(payload)
        require(chunk.crc32 == expectedCrc) {
            "chunk CRC mismatch for sequence=${chunk.sequence}"
        }
        val fileOffset = data.size().toLong()
        val encoded = chunk.toByteArray()
        writeLengthPrefixed(encoded)
        digest.update(ProtoWireFraming.intToBytes(encoded.size))
        digest.update(encoded)
        sequence = maxOf(sequence, chunk.sequence + 1L)
        chunkCount++
        if (chunk.type == ChunkType.FULL_SNAPSHOT) {
            fullSnapshotCount++
        }
        firstTimestampMs = firstTimestampMs ?: chunk.firstTimestampMs
        lastTimestampMs = chunk.lastTimestampMs
        index.add(
            IndexedChunk(
                sequence = chunk.sequence,
                type = chunk.type,
                timestampMs = chunk.firstTimestampMs,
                fileOffset = fileOffset,
                encodedLength = encoded.size.toLong() + 4L,
            ),
        )
    }

    /**
     * Writes the footer index chunk and marks the stream finished.
     * Safe to call only once; does not close the stream.
     */
    fun finish(): ReplayFooter {
        checkWritable()
        check(headerWritten) { "header must be written first" }
        check(!finished) { "already finished" }

        val duration = when {
            firstTimestampMs == null || lastTimestampMs == null -> 0L
            else -> (lastTimestampMs!! - firstTimestampMs!!).coerceAtLeast(0L)
        }
        val footer = ReplayFooter.newBuilder()
            .setChunkCount(chunkCount)
            .setDurationMs(duration)
            .setFullSnapshotCount(fullSnapshotCount)
            .addAllIndex(
                index.map {
                    `fun`.abbas.replay.protocol.v1.ChunkIndexEntry.newBuilder()
                        .setSequence(it.sequence)
                        .setType(it.type)
                        .setTimestampMs(it.timestampMs)
                        .setFileOffset(it.fileOffset)
                        .setEncodedLength(it.encodedLength)
                        .build()
                },
            )
            .setSha256(ByteString.copyFrom(digest.digest()))
            .build()

        val footerChunk = ReplayChunk.newBuilder()
            .setType(ChunkType.FOOTER)
            .setSequence(sequence++)
            .setFirstTimestampMs(lastTimestampMs ?: 0L)
            .setLastTimestampMs(lastTimestampMs ?: 0L)
            .setPayload(footer.toByteString())
            .setCrc32(crc32(footer.toByteArray()))
            .build()

        writeLengthPrefixed(footerChunk.toByteArray())
        finished = true
        data.flush()
        return footer
    }

    override fun flush() {
        if (!closed) {
            data.flush()
        }
    }

    override fun close() {
        if (!closed) {
            data.flush()
            closed = true
        }
    }

    private fun checkWritable() {
        check(!closed) { "writer is closed" }
        check(!finished) { "writer is finished" }
    }

    private fun writeLengthPrefixed(bytes: ByteArray) {
        if (bytes.isEmpty()) {
            throw ProtoWireException.InvalidLength(0)
        }
        if (bytes.size > maxChunkBytes) {
            throw ProtoWireException.OversizedRecord(bytes.size, maxChunkBytes)
        }
        data.writeInt(bytes.size)
        data.write(bytes)
    }

    companion object {
        fun crc32(payload: ByteArray): Int =
            CRC32().apply { update(payload) }.value.toInt()
    }
}

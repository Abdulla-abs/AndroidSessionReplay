package `fun`.abbas.replay.protocol

import `fun`.abbas.replay.protocol.v1.ChunkIndexEntry
import `fun`.abbas.replay.protocol.v1.ChunkType
import `fun`.abbas.replay.protocol.v1.ReplayChunk
import `fun`.abbas.replay.protocol.v1.ReplayContainerHeader
import `fun`.abbas.replay.protocol.v1.ReplayFooter
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.RandomAccessFile

/**
 * Random-access ASRP reader using the footer index + fixed end trailer (`ASRF`).
 *
 * Seek algorithm: locate nearest Full Snapshot with `timestamp <= t`, then read
 * subsequent chunks until past [timestampMs].
 */
class ProtoRandomAccessReader(
    private val file: RandomAccessFile,
    private val maxChunkBytes: Int = ProtocolConstants.MAX_CHUNK_BYTES,
    private val verifyCrc: Boolean = true,
    private val maxUncompressedBytes: Int = ProtocolConstants.MAX_UNCOMPRESSED_CHUNK_BYTES,
) : Closeable {
    private var header: ReplayContainerHeader? = null
    private var footer: ReplayFooter? = null
    private var footerOffset: Long = -1L

    constructor(
        path: File,
        maxChunkBytes: Int = ProtocolConstants.MAX_CHUNK_BYTES,
        verifyCrc: Boolean = true,
        maxUncompressedBytes: Int = ProtocolConstants.MAX_UNCOMPRESSED_CHUNK_BYTES,
    ) : this(
        file = RandomAccessFile(path, "r"),
        maxChunkBytes = maxChunkBytes,
        verifyCrc = verifyCrc,
        maxUncompressedBytes = maxUncompressedBytes,
    )

    fun readHeader(): ReplayContainerHeader {
        header?.let { return it }
        file.seek(0L)
        val magic = ByteArray(ProtocolConstants.MAGIC_BYTES.size)
        file.readFully(magic)
        if (!magic.contentEquals(ProtocolConstants.MAGIC_BYTES)) {
            throw ProtoWireException.InvalidMagic()
        }
        val headerLen = file.readInt()
        if (headerLen <= 0 || headerLen > maxChunkBytes) {
            throw ProtoWireException.InvalidLength(headerLen)
        }
        val headerBytes = ByteArray(headerLen)
        file.readFully(headerBytes)
        val parsed = ReplayContainerHeader.parseFrom(headerBytes)
        if (parsed.getFormat() != ProtocolConstants.FORMAT ||
            parsed.getVersion() != ProtocolConstants.VERSION ||
            parsed.protocolVersion !in 1..ProtocolConstants.MAX_PROTOCOL_VERSION
        ) {
            throw ProtoWireException.InvalidHeader(
                "unsupported header format/version/protocol",
            )
        }
        header = parsed
        return parsed
    }

    fun readFooterIndex(): ReplayFooter {
        footer?.let { return it }
        val located = locateFooter()
        footerOffset = located.offset
        file.seek(located.offset)
        val length = file.readInt()
        if (length != located.recordLength - 4) {
            throw ProtoWireException.CorruptContainer(
                "footer length mismatch: trailer=${located.recordLength} prefix=$length",
            )
        }
        if (length <= 0 || length > maxChunkBytes) {
            throw ProtoWireException.OversizedRecord(length, maxChunkBytes)
        }
        val body = ByteArray(length)
        file.readFully(body)
        val chunk = ReplayChunk.parseFrom(body)
        if (chunk.type != ChunkType.FOOTER) {
            throw ProtoWireException.InvalidChunk("trailer does not point at FOOTER chunk")
        }
        if (verifyCrc) {
            ChunkPayloadCodec.verifyCrc(chunk)
        }
        val payload = ChunkPayloadCodec.decodePayload(
            chunk = chunk,
            verifyCrc = false,
            maxUncompressedBytes = maxUncompressedBytes,
        )
        val parsed = ReplayFooter.parseFrom(payload)
        footer = parsed
        return parsed
    }

    fun seekTo(timestampMs: Long): ReplaySeekResult {
        require(timestampMs >= 0L) { "timestampMs must be >= 0" }
        readHeader()
        val index = readFooterIndex().indexList
        if (index.isEmpty()) {
            return ReplaySeekResult.NoIndex
        }

        val snapshot = index
            .filter { it.type == ChunkType.FULL_SNAPSHOT && it.timestampMs <= timestampMs }
            .maxByOrNull { it.timestampMs }
            ?: return ReplaySeekResult.NoSnapshot

        file.seek(snapshot.fileOffset)
        val frames = ArrayList<ReplayChunk>()
        while (true) {
            val chunk = readNextChunk() ?: break
            if (chunk.type == ChunkType.FOOTER) break
            if (chunk.firstTimestampMs > timestampMs) break
            frames += chunk
        }
        return ReplaySeekResult.Chunks(
            snapshot = snapshot,
            chunks = frames,
        )
    }

    /**
     * Reads one length-prefixed chunk starting at the current file position.
     * Returns null on EOF / truncated trailing record.
     */
    fun readNextChunk(): ReplayChunk? {
        val length = try {
            file.readInt()
        } catch (_: EOFException) {
            return null
        }
        if (length <= 0) {
            throw ProtoWireException.InvalidLength(length)
        }
        if (length > maxChunkBytes) {
            throw ProtoWireException.OversizedRecord(length, maxChunkBytes)
        }
        val body = ByteArray(length)
        return try {
            file.readFully(body)
            val chunk = ReplayChunk.parseFrom(body)
            if (verifyCrc && chunk.type != ChunkType.FOOTER) {
                ChunkPayloadCodec.verifyCrc(chunk)
            } else if (verifyCrc) {
                ChunkPayloadCodec.verifyCrc(chunk)
            }
            chunk
        } catch (_: EOFException) {
            null
        }
    }

    fun decodePayload(chunk: ReplayChunk): ByteArray =
        ChunkPayloadCodec.decodePayload(
            chunk = chunk,
            verifyCrc = verifyCrc,
            maxUncompressedBytes = maxUncompressedBytes,
        )

    override fun close() {
        file.close()
    }

    private data class LocatedFooter(
        val offset: Long,
        val recordLength: Int,
    )

    private fun locateFooter(): LocatedFooter {
        val size = file.length()
        if (size < ProtocolConstants.FOOTER_TRAILER_BYTES + 5L) {
            throw ProtoWireException.Truncated("file too small for footer trailer")
        }
        file.seek(size - ProtocolConstants.FOOTER_TRAILER_BYTES)
        val recordLength = file.readInt()
        val magic = ByteArray(4)
        file.readFully(magic)
        if (!magic.contentEquals(ProtocolConstants.FOOTER_TRAILER_MAGIC_BYTES)) {
            throw ProtoWireException.CorruptContainer(
                "missing ASRF footer trailer",
            )
        }
        if (recordLength <= 4 || recordLength > maxChunkBytes + 4) {
            throw ProtoWireException.CorruptContainer(
                "invalid footer record length $recordLength",
            )
        }
        val offset = size - ProtocolConstants.FOOTER_TRAILER_BYTES - recordLength
        if (offset < ProtocolConstants.MAGIC_BYTES.size) {
            throw ProtoWireException.CorruptContainer(
                "footer offset out of range: $offset",
            )
        }
        return LocatedFooter(offset = offset, recordLength = recordLength)
    }
}

sealed class ReplaySeekResult {
    data object NoIndex : ReplaySeekResult()
    data object NoSnapshot : ReplaySeekResult()

    data class Chunks(
        val snapshot: ChunkIndexEntry,
        val chunks: List<ReplayChunk>,
    ) : ReplaySeekResult()
}

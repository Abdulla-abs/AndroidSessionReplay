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
 * On first [readFooterIndex] / [seekTo], verifies container SHA-256 (magic + header +
 * content chunks) and that every [ReplayFooter.index] entry matches the on-disk chunk
 * (offset, encoded length, sequence, type, timestamp). Seek is therefore an integrity path
 * equivalent to sequential [ProtoChunkReader] for tamper detection.
 *
 * Seek algorithm: locate nearest Full Snapshot with `timestamp <= t`, then read
 * subsequent chunks until past [timestampMs].
 */
class ProtoRandomAccessReader(
    private val file: RandomAccessFile,
    private val maxChunkBytes: Int = ProtocolConstants.MAX_CHUNK_BYTES,
    private val verifyCrc: Boolean = true,
    private val verifyContainerSha256: Boolean = true,
    private val verifyIndex: Boolean = true,
    private val maxUncompressedBytes: Int = ProtocolConstants.MAX_UNCOMPRESSED_CHUNK_BYTES,
) : Closeable {
    private var header: ReplayContainerHeader? = null
    private var footer: ReplayFooter? = null
    private var footerOffset: Long = -1L
    private var integrityVerified = false

    constructor(
        path: File,
        maxChunkBytes: Int = ProtocolConstants.MAX_CHUNK_BYTES,
        verifyCrc: Boolean = true,
        verifyContainerSha256: Boolean = true,
        verifyIndex: Boolean = true,
        maxUncompressedBytes: Int = ProtocolConstants.MAX_UNCOMPRESSED_CHUNK_BYTES,
    ) : this(
        file = RandomAccessFile(path, "r"),
        maxChunkBytes = maxChunkBytes,
        verifyCrc = verifyCrc,
        verifyContainerSha256 = verifyContainerSha256,
        verifyIndex = verifyIndex,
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
        ensureIntegrity(parsed)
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
            if (verifyCrc) {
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

    /**
     * Scans magic + header + content chunks once: verifies footer SHA-256 and that each
     * index entry matches the real chunk framing/metadata.
     */
    private fun ensureIntegrity(footer: ReplayFooter) {
        if (integrityVerified) return
        if (!verifyContainerSha256 && !verifyIndex) {
            integrityVerified = true
            return
        }
        if (footerOffset < 0L) {
            throw ProtoWireException.CorruptContainer("footer offset unknown")
        }

        validateIndexStructure(footer.indexList, footerOffset)

        val digest = ProtoWireFraming.newSha256()
        file.seek(0L)

        val magic = ByteArray(ProtocolConstants.MAGIC_BYTES.size)
        file.readFully(magic)
        if (!magic.contentEquals(ProtocolConstants.MAGIC_BYTES)) {
            throw ProtoWireException.InvalidMagic()
        }
        digest.update(magic)

        val headerLen = file.readInt()
        if (headerLen <= 0 || headerLen > maxChunkBytes) {
            throw ProtoWireException.InvalidLength(headerLen)
        }
        val headerBytes = ByteArray(headerLen)
        file.readFully(headerBytes)
        digest.update(ProtoWireFraming.intToBytes(headerLen))
        digest.update(headerBytes)
        if (header == null) {
            header = try {
                ReplayContainerHeader.parseFrom(headerBytes)
            } catch (error: Exception) {
                throw ProtoWireException.InvalidHeader("failed to parse container header", error)
            }
        }

        val index = footer.indexList
        var indexPos = 0
        while (file.filePointer < footerOffset) {
            val chunkOffset = file.filePointer
            val length = file.readInt()
            if (length <= 0) {
                throw ProtoWireException.InvalidLength(length)
            }
            if (length > maxChunkBytes) {
                throw ProtoWireException.OversizedRecord(length, maxChunkBytes)
            }
            if (chunkOffset + 4L + length.toLong() > footerOffset) {
                throw ProtoWireException.CorruptContainer(
                    "content chunk overruns footer at offset=$chunkOffset",
                )
            }
            val body = ByteArray(length)
            file.readFully(body)
            digest.update(ProtoWireFraming.intToBytes(length))
            digest.update(body)

            val chunk = try {
                ReplayChunk.parseFrom(body)
            } catch (error: Exception) {
                throw ProtoWireException.InvalidChunk("failed to parse content chunk", error)
            }
            if (verifyCrc) {
                ChunkPayloadCodec.verifyCrc(chunk)
            }
            if (chunk.type == ChunkType.FOOTER) {
                throw ProtoWireException.CorruptContainer(
                    "FOOTER chunk encountered before footer offset",
                )
            }

            if (verifyIndex) {
                if (indexPos >= index.size) {
                    throw ProtoWireException.CorruptContainer(
                        "more content chunks than footer index entries",
                    )
                }
                validateIndexEntry(index[indexPos], chunk, chunkOffset, length)
                indexPos++
            }
        }

        if (verifyIndex && indexPos != index.size) {
            throw ProtoWireException.CorruptContainer(
                "footer index has ${index.size} entries but scanned $indexPos content chunks",
            )
        }

        if (verifyContainerSha256) {
            val expected = footer.sha256.toByteArray()
            if (expected.size != 32) {
                throw ProtoWireException.CorruptContainer(
                    "footer sha256 must be 32 bytes, got ${expected.size}",
                )
            }
            val actual = digest.digest()
            if (!actual.contentEquals(expected)) {
                throw ProtoWireException.CorruptContainer("container SHA-256 mismatch")
            }
        }

        integrityVerified = true
    }

    private fun validateIndexStructure(
        index: List<ChunkIndexEntry>,
        footerOffset: Long,
    ) {
        if (!verifyIndex) return
        var prevSequence = -1L
        var prevOffset = -1L
        for ((i, entry) in index.withIndex()) {
            if (entry.encodedLength <= 4L) {
                throw ProtoWireException.CorruptContainer(
                    "index[$i] encodedLength must be > 4, got ${entry.encodedLength}",
                )
            }
            if (entry.fileOffset < 0L) {
                throw ProtoWireException.CorruptContainer(
                    "index[$i] fileOffset must be >= 0",
                )
            }
            if (entry.fileOffset + entry.encodedLength > footerOffset) {
                throw ProtoWireException.CorruptContainer(
                    "index[$i] extends into or past footer",
                )
            }
            if (prevSequence >= 0L && entry.sequence <= prevSequence) {
                throw ProtoWireException.CorruptContainer(
                    "index[$i] sequence not strictly increasing",
                )
            }
            if (prevOffset >= 0L && entry.fileOffset <= prevOffset) {
                throw ProtoWireException.CorruptContainer(
                    "index[$i] fileOffset not strictly increasing",
                )
            }
            if (entry.type == ChunkType.CHUNK_TYPE_UNSPECIFIED ||
                entry.type == ChunkType.UNRECOGNIZED ||
                entry.type == ChunkType.FOOTER
            ) {
                throw ProtoWireException.CorruptContainer(
                    "index[$i] has invalid content type ${entry.type}",
                )
            }
            prevSequence = entry.sequence
            prevOffset = entry.fileOffset
        }
    }

    private fun validateIndexEntry(
        entry: ChunkIndexEntry,
        chunk: ReplayChunk,
        chunkOffset: Long,
        bodyLength: Int,
    ) {
        if (entry.fileOffset != chunkOffset) {
            throw ProtoWireException.CorruptContainer(
                "index sequence=${entry.sequence} fileOffset mismatch: " +
                    "index=${entry.fileOffset} actual=$chunkOffset",
            )
        }
        val encodedLength = bodyLength.toLong() + 4L
        if (entry.encodedLength != encodedLength) {
            throw ProtoWireException.CorruptContainer(
                "index sequence=${entry.sequence} encodedLength mismatch: " +
                    "index=${entry.encodedLength} actual=$encodedLength",
            )
        }
        if (entry.sequence != chunk.sequence) {
            throw ProtoWireException.CorruptContainer(
                "index sequence mismatch: index=${entry.sequence} chunk=${chunk.sequence}",
            )
        }
        if (entry.type != chunk.type) {
            throw ProtoWireException.CorruptContainer(
                "index sequence=${entry.sequence} type mismatch: " +
                    "index=${entry.type} chunk=${chunk.type}",
            )
        }
        if (entry.timestampMs != chunk.firstTimestampMs) {
            throw ProtoWireException.CorruptContainer(
                "index sequence=${entry.sequence} timestamp mismatch: " +
                    "index=${entry.timestampMs} chunk=${chunk.firstTimestampMs}",
            )
        }
        if (entry.type == ChunkType.FULL_SNAPSHOT && chunk.type != ChunkType.FULL_SNAPSHOT) {
            throw ProtoWireException.CorruptContainer(
                "index claims FULL_SNAPSHOT but chunk is ${chunk.type}",
            )
        }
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

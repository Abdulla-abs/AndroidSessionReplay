package `fun`.abbas.replay.protocol

import `fun`.abbas.replay.protocol.v1.ChunkType
import `fun`.abbas.replay.protocol.v1.ReplayChunk
import `fun`.abbas.replay.protocol.v1.ReplayContainerHeader
import `fun`.abbas.replay.protocol.v1.ReplayFooter
import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.security.MessageDigest

/**
 * Streaming reader for ASRP length-prefixed containers.
 *
 * Truncation: an incomplete trailing length/body is ignored (crash recovery).
 * Corrupt CRC: throws [ProtoWireException.CorruptCrc] (reject the file).
 * Oversized length prefix: throws [ProtoWireException.OversizedRecord].
 * When a FOOTER is present, container SHA-256 (magic+header+content chunks) is verified.
 *
 * Optional footer trailer (`footerRecordLen` + `ASRF`) is ignored by sequential reads.
 */
class ProtoChunkReader(
    input: InputStream,
    private val maxChunkBytes: Int = ProtocolConstants.MAX_CHUNK_BYTES,
    private val verifyCrc: Boolean = true,
    private val verifyContainerSha256: Boolean = true,
    private val maxUncompressedBytes: Int = ProtocolConstants.MAX_UNCOMPRESSED_CHUNK_BYTES,
) : Closeable {
    private val data = DataInputStream(input)
    private var header: ReplayContainerHeader? = null
    private var closed = false
    private val digest: MessageDigest = ProtoWireFraming.newSha256()
    private var digestSealed = false

    fun readHeader(): ReplayContainerHeader {
        check(!closed) { "reader is closed" }
        header?.let { return it }

        val magic = ByteArray(ProtocolConstants.MAGIC_BYTES.size)
        try {
            data.readFully(magic)
        } catch (error: EOFException) {
            throw ProtoWireException.Truncated("missing ASRP magic", error)
        }
        if (!magic.contentEquals(ProtocolConstants.MAGIC_BYTES)) {
            throw ProtoWireException.InvalidMagic(
                "expected ASRP magic, got ${magic.joinToString("") { "%02x".format(it) }}",
            )
        }
        digest.update(magic)

        val headerBytes = readLengthPrefixedBody()
            ?: throw ProtoWireException.Truncated("missing container header")
        digest.update(ProtoWireFraming.intToBytes(headerBytes.size))
        digest.update(headerBytes)

        val parsed = try {
            ReplayContainerHeader.parseFrom(headerBytes)
        } catch (error: Exception) {
            throw ProtoWireException.InvalidHeader("failed to parse container header", error)
        }
        if (parsed.getFormat() != ProtocolConstants.FORMAT) {
            throw ProtoWireException.InvalidHeader(
                "unsupported format ${parsed.getFormat()}",
            )
        }
        if (parsed.getVersion() != ProtocolConstants.VERSION) {
            throw ProtoWireException.InvalidHeader(
                "unsupported version ${parsed.getVersion()}",
            )
        }
        if (parsed.protocolVersion !in 1..ProtocolConstants.MAX_PROTOCOL_VERSION) {
            throw ProtoWireException.InvalidHeader(
                "unsupported protocol_version ${parsed.protocolVersion}",
            )
        }
        header = parsed
        return parsed
    }

    /**
     * Yields content chunks until EOF or FOOTER.
     * FOOTER CRC and container SHA-256 are verified before ending (same as [readAll]).
     * Truncated trailing bytes do not throw; iteration simply ends.
     */
    fun readChunks(): Sequence<ReplayChunk> = sequence {
        readHeader()
        while (true) {
            val body = readLengthPrefixedBody() ?: break
            val chunk = parseChunk(body)
            if (chunk.type == ChunkType.FOOTER) {
                acceptFooter(chunk)
                break
            }
            absorbContentChunk(body, chunk)
            yield(chunk)
        }
    }

    /**
     * Reads through content chunks and returns the footer when present.
     * Returns null when the stream ends without a FOOTER (crash / incomplete finalize).
     */
    fun readFooter(): ReplayFooter? {
        readHeader()
        while (true) {
            val body = readLengthPrefixedBody() ?: return null
            val chunk = parseChunk(body)
            if (chunk.type == ChunkType.FOOTER) {
                return acceptFooter(chunk)
            }
            absorbContentChunk(body, chunk)
        }
    }

    /**
     * Reads the full container: header, content chunks, optional footer.
     * Prefer this for in-memory round-trips; for streaming use [readChunks].
     */
    fun readAll(): ProtoContainer {
        val header = readHeader()
        val chunks = ArrayList<ReplayChunk>()
        var footer: ReplayFooter? = null
        while (true) {
            val body = readLengthPrefixedBody() ?: break
            val chunk = parseChunk(body)
            if (chunk.type == ChunkType.FOOTER) {
                footer = acceptFooter(chunk)
                break
            }
            absorbContentChunk(body, chunk)
            chunks.add(chunk)
        }
        return ProtoContainer(header = header, chunks = chunks, footer = footer)
    }

    /**
     * Verifies CRC (optional) and returns the logical (decompressed) payload.
     */
    fun decodePayload(chunk: ReplayChunk): ByteArray =
        ChunkPayloadCodec.decodePayload(
            chunk = chunk,
            verifyCrc = verifyCrc,
            maxUncompressedBytes = maxUncompressedBytes,
        )

    fun decode(chunk: ReplayChunk): ChunkPayloadCodec.DecodedReplayChunk =
        ChunkPayloadCodec.decode(
            chunk = chunk,
            verifyCrc = verifyCrc,
            maxUncompressedBytes = maxUncompressedBytes,
        )

    override fun close() {
        if (!closed) {
            closed = true
            data.close()
        }
    }

    private fun absorbContentChunk(body: ByteArray, chunk: ReplayChunk) {
        check(!digestSealed) { "content after footer is not allowed" }
        digest.update(ProtoWireFraming.intToBytes(body.size))
        digest.update(body)
        if (verifyCrc) {
            ChunkPayloadCodec.verifyCrc(chunk)
        }
    }

    private fun acceptFooter(chunk: ReplayChunk): ReplayFooter {
        if (verifyCrc) {
            ChunkPayloadCodec.verifyCrc(chunk)
        }
        val footerBytes = ChunkPayloadCodec.decodePayload(
            chunk = chunk,
            verifyCrc = false,
            maxUncompressedBytes = maxUncompressedBytes,
        )
        val footer = try {
            ReplayFooter.parseFrom(footerBytes)
        } catch (error: Exception) {
            throw ProtoWireException.InvalidChunk("failed to parse footer payload", error)
        }
        if (verifyContainerSha256) {
            verifyContainerSha256(footer)
        } else {
            digestSealed = true
        }
        return footer
    }

    private fun verifyContainerSha256(footer: ReplayFooter) {
        if (digestSealed) {
            throw ProtoWireException.CorruptContainer("container digest already sealed")
        }
        val expected = footer.sha256.toByteArray()
        if (expected.size != 32) {
            throw ProtoWireException.CorruptContainer(
                "footer sha256 must be 32 bytes, got ${expected.size}",
            )
        }
        val actual = digest.digest()
        digestSealed = true
        if (!actual.contentEquals(expected)) {
            throw ProtoWireException.CorruptContainer("container SHA-256 mismatch")
        }
    }

    private fun parseChunk(body: ByteArray): ReplayChunk =
        try {
            ReplayChunk.parseFrom(body)
        } catch (error: Exception) {
            throw ProtoWireException.InvalidChunk("failed to parse ReplayChunk", error)
        }

    /**
     * @return null on clean EOF before the next record (including after a partial length that
     * cannot be completed — treated as truncated trailing chunk and dropped).
     */
    private fun readLengthPrefixedBody(): ByteArray? {
        val length = try {
            data.readInt()
        } catch (_: EOFException) {
            return null
        }

        if (length <= 0) {
            throw ProtoWireException.InvalidLength(length)
        }
        if (length > maxChunkBytes) {
            // Trailer's trailing magic can look like a length if we over-read; treat
            // oversized as corrupt unless this is clearly past content (caller stops at FOOTER).
            throw ProtoWireException.OversizedRecord(length, maxChunkBytes)
        }

        val body = ByteArray(length)
        return try {
            data.readFully(body)
            body
        } catch (_: EOFException) {
            // Incomplete trailing chunk — crash recovery drops it.
            null
        }
    }
}

data class ProtoContainer(
    val header: ReplayContainerHeader,
    val chunks: List<ReplayChunk>,
    val footer: ReplayFooter?,
)

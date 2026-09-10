package `fun`.abbas.replay.protocol

import `fun`.abbas.replay.protocol.v1.Compression
import `fun`.abbas.replay.protocol.v1.ReplayChunk
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Encodes/decodes [ReplayChunk.payload] with optional gzip.
 * CRC is always computed over the stored (possibly compressed) bytes.
 */
object ChunkPayloadCodec {
    const val MIN_COMPRESS_BYTES: Int = 256

    data class EncodedPayload(
        val bytes: ByteArray,
        val compression: Compression,
        val uncompressedSize: Int,
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is EncodedPayload) return false
            return compression == other.compression &&
                uncompressedSize == other.uncompressedSize &&
                bytes.contentEquals(other.bytes)
        }

        override fun hashCode(): Int {
            var result = bytes.contentHashCode()
            result = 31 * result + compression.hashCode()
            result = 31 * result + uncompressedSize
            return result
        }
    }

    data class DecodedReplayChunk(
        val chunk: ReplayChunk,
        val payload: ByteArray,
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is DecodedReplayChunk) return false
            return chunk == other.chunk && payload.contentEquals(other.payload)
        }

        override fun hashCode(): Int = 31 * chunk.hashCode() + payload.contentHashCode()
    }

    fun encode(
        input: ByteArray,
        compress: Boolean,
    ): EncodedPayload {
        if (!compress || input.size < MIN_COMPRESS_BYTES) {
            return EncodedPayload(
                bytes = input,
                compression = Compression.COMPRESSION_NONE,
                uncompressedSize = input.size,
            )
        }

        val compressed = gzip(input)
        return if (compressed.size < input.size) {
            EncodedPayload(
                bytes = compressed,
                compression = Compression.GZIP,
                uncompressedSize = input.size,
            )
        } else {
            EncodedPayload(
                bytes = input,
                compression = Compression.COMPRESSION_NONE,
                uncompressedSize = input.size,
            )
        }
    }

    fun decodePayload(
        chunk: ReplayChunk,
        verifyCrc: Boolean = true,
        maxUncompressedBytes: Int = ProtocolConstants.MAX_UNCOMPRESSED_CHUNK_BYTES,
    ): ByteArray {
        val raw = chunk.payload.toByteArray()
        if (verifyCrc) {
            verifyCrc(chunk, raw)
        }

        return when (chunk.compression) {
            Compression.COMPRESSION_NONE,
            Compression.UNRECOGNIZED,
            -> {
                // UNRECOGNIZED treated as NONE only when type value is 0 / absent;
                // unknown non-zero compression must be rejected.
                if (chunk.compression == Compression.UNRECOGNIZED && chunk.compressionValue != 0) {
                    throw ProtoWireException.InvalidChunk(
                        "unsupported compression value=${chunk.compressionValue}",
                    )
                }
                val declared = chunk.uncompressedSize
                if (declared != 0 && declared != raw.size) {
                    throw ProtoWireException.InvalidChunk(
                        "uncompressed_size mismatch: declared=$declared actual=${raw.size}",
                    )
                }
                raw
            }

            Compression.GZIP -> gunzip(
                input = raw,
                expectedSize = chunk.uncompressedSize,
                maxOutputBytes = maxUncompressedBytes,
            )

            else -> throw ProtoWireException.InvalidChunk(
                "unsupported compression ${chunk.compression}",
            )
        }
    }

    fun decode(
        chunk: ReplayChunk,
        verifyCrc: Boolean = true,
        maxUncompressedBytes: Int = ProtocolConstants.MAX_UNCOMPRESSED_CHUNK_BYTES,
    ): DecodedReplayChunk =
        DecodedReplayChunk(
            chunk = chunk,
            payload = decodePayload(
                chunk = chunk,
                verifyCrc = verifyCrc,
                maxUncompressedBytes = maxUncompressedBytes,
            ),
        )

    fun gzip(input: ByteArray): ByteArray {
        val output = ByteArrayOutputStream(input.size)
        GZIPOutputStream(output).use { gzip ->
            gzip.write(input)
        }
        return output.toByteArray()
    }

    fun gunzip(
        input: ByteArray,
        expectedSize: Int,
        maxOutputBytes: Int,
    ): ByteArray {
        if (expectedSize !in 0..maxOutputBytes) {
            throw ProtoWireException.OversizedPayload(expectedSize, maxOutputBytes)
        }

        return try {
            GZIPInputStream(ByteArrayInputStream(input)).use { gzip ->
                val output = ByteArrayOutputStream(expectedSize.coerceAtLeast(0))
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)

                while (true) {
                    val count = gzip.read(buffer)
                    if (count < 0) break

                    if (output.size() + count > maxOutputBytes) {
                        throw ProtoWireException.OversizedPayload(
                            output.size() + count,
                            maxOutputBytes,
                        )
                    }
                    output.write(buffer, 0, count)
                }

                val result = output.toByteArray()
                if (result.size != expectedSize) {
                    throw ProtoWireException.InvalidChunk(
                        "gzip size mismatch: expected=$expectedSize actual=${result.size}",
                    )
                }
                result
            }
        } catch (error: ProtoWireException) {
            throw error
        } catch (error: Exception) {
            throw ProtoWireException.InvalidChunk("corrupt gzip payload", error)
        }
    }

    fun verifyCrc(chunk: ReplayChunk, payloadBytes: ByteArray = chunk.payload.toByteArray()) {
        val actual = ProtoChunkWriter.crc32(payloadBytes)
        if (actual != chunk.crc32) {
            throw ProtoWireException.CorruptCrc(
                sequence = chunk.sequence,
                expected = chunk.crc32,
                actual = actual,
            )
        }
    }
}

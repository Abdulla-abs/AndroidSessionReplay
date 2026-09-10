package `fun`.abbas.replay.recorder.crypto

import `fun`.abbas.replay.protocol.ReplayPayloadFormat
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer

/**
 * Strict prefix/header parse and encode. Does not interpret Replay JSON/Protobuf content.
 * Supports ASRENC01 (single-blob GCM) and ASRENC02 (chunked GCM).
 */
object ReplayEnvelopeCodec {
    fun encodePrefixAndHeader(
        headerUtf8: ByteArray,
        magic: ByteArray = ReplayEnvelopeV1.MAGIC,
    ): ByteArray {
        validateHeaderUtf8(headerUtf8)
        require(magic.size == 8) { "magic must be 8 bytes" }
        val out = ByteArray(ReplayEnvelopeV1.PREFIX_BYTES + headerUtf8.size)
        System.arraycopy(magic, 0, out, 0, 8)
        ByteBuffer.wrap(out, 8, 4).putInt(headerUtf8.size)
        System.arraycopy(headerUtf8, 0, out, 12, headerUtf8.size)
        return out
    }

    fun writePrefixAndHeader(
        stream: OutputStream,
        headerUtf8: ByteArray,
        magic: ByteArray = ReplayEnvelopeV1.MAGIC,
    ) {
        validateHeaderUtf8(headerUtf8)
        require(magic.size == 8) { "magic must be 8 bytes" }
        stream.write(magic)
        stream.write(intToBigEndian(headerUtf8.size))
        stream.write(headerUtf8)
    }

    fun readMagic(file: File): Result<ByteArray> {
        if (!file.isFile || !file.canRead() || file.length() < 8L) {
            return Result.failure(EnvelopeError.MalformedEnvelope("envelope too short"))
        }
        return try {
            FileInputStream(file).use { input ->
                val magic = ByteArray(8)
                if (readFully(input, magic) != 8) {
                    Result.failure(EnvelopeError.MalformedEnvelope("envelope too short"))
                } else {
                    Result.success(magic)
                }
            }
        } catch (error: Exception) {
            Result.failure(EnvelopeError.EncryptedIntegrityFailed(cause = error))
        }
    }

    fun resolveEnvelopeVersion(magic: ByteArray): Result<Int> = when {
        magic.contentEquals(ReplayEnvelopeV1.MAGIC) -> Result.success(ReplayEnvelopeV1.VERSION)
        magic.contentEquals(ReplayEnvelopeV2.MAGIC) -> Result.success(ReplayEnvelopeV2.VERSION)
        else -> Result.failure(EnvelopeError.MalformedEnvelope("unknown envelope magic"))
    }

    /**
     * Reads only the fixed prefix + header JSON from [input].
     * [totalFileBytes] must be the known on-disk size used to compute body length
     * without buffering the body.
     */
    fun readHeader(
        input: InputStream,
        totalFileBytes: Long,
        maxFileBytes: Long,
    ): Result<StreamEnvelopeHeader> {
        if (totalFileBytes <= 0L) {
            return Result.failure(EnvelopeError.MalformedEnvelope("envelope too short"))
        }
        if (totalFileBytes > maxFileBytes) {
            return Result.failure(EnvelopeError.EnvelopeTooLarge(totalFileBytes, maxFileBytes))
        }
        if (totalFileBytes < ReplayEnvelopeV1.PREFIX_BYTES + 1L + ReplayEnvelopeV1.TAG_BYTES) {
            return Result.failure(EnvelopeError.MalformedEnvelope("envelope too short"))
        }

        val magic = ByteArray(8)
        if (readFully(input, magic) != 8) {
            return Result.failure(EnvelopeError.MalformedEnvelope("envelope too short"))
        }
        val envelopeVersion = resolveEnvelopeVersion(magic).getOrElse { return Result.failure(it) }

        val lengthBytes = ByteArray(4)
        if (readFully(input, lengthBytes) != 4) {
            return Result.failure(EnvelopeError.MalformedEnvelope("envelope too short"))
        }
        val headerLength = ByteBuffer.wrap(lengthBytes).int
        if (headerLength !in 1..ReplayEnvelopeV1.MAX_HEADER_BYTES) {
            return Result.failure(
                EnvelopeError.HeaderTooLarge(headerLength, ReplayEnvelopeV1.MAX_HEADER_BYTES),
            )
        }

        val headerEnd = ReplayEnvelopeV1.PREFIX_BYTES.toLong() + headerLength.toLong()
        val minBody = when (envelopeVersion) {
            ReplayEnvelopeV2.VERSION -> ReplayEnvelopeV2.CHUNK_FRAME_BYTES + 1 + ReplayEnvelopeV2.TAG_BYTES
            else -> ReplayEnvelopeV1.TAG_BYTES
        }
        if (totalFileBytes < headerEnd + minBody) {
            return Result.failure(EnvelopeError.MalformedEnvelope("truncated envelope"))
        }

        val headerUtf8 = ByteArray(headerLength)
        if (readFully(input, headerUtf8) != headerLength) {
            return Result.failure(EnvelopeError.MalformedEnvelope("truncated header"))
        }

        val bodyBytes = totalFileBytes - headerEnd
        if (bodyBytes > Int.MAX_VALUE.toLong()) {
            return Result.failure(EnvelopeError.EnvelopeTooLarge(totalFileBytes, maxFileBytes))
        }

        return parseHeader(headerUtf8, expectedVersion = envelopeVersion).map { header ->
            StreamEnvelopeHeader(
                envelopeVersion = envelopeVersion,
                magic = magic,
                header = header,
                headerUtf8 = headerUtf8,
                bodyBytes = bodyBytes,
            )
        }
    }

    fun parse(bytes: ByteArray, maxFileBytes: Long): Result<ParsedEnvelope> {
        if (bytes.size.toLong() > maxFileBytes) {
            return Result.failure(
                EnvelopeError.EnvelopeTooLarge(bytes.size.toLong(), maxFileBytes),
            )
        }
        if (bytes.size < ReplayEnvelopeV1.PREFIX_BYTES + 1 + ReplayEnvelopeV1.TAG_BYTES) {
            return Result.failure(EnvelopeError.MalformedEnvelope("envelope too short"))
        }
        val magic = bytes.copyOfRange(0, 8)
        val envelopeVersion = resolveEnvelopeVersion(magic).getOrElse { return Result.failure(it) }
        val headerLength = ByteBuffer.wrap(bytes, 8, 4).int
        if (headerLength !in 1..ReplayEnvelopeV1.MAX_HEADER_BYTES) {
            return Result.failure(
                EnvelopeError.HeaderTooLarge(headerLength, ReplayEnvelopeV1.MAX_HEADER_BYTES),
            )
        }
        val headerEnd = ReplayEnvelopeV1.PREFIX_BYTES + headerLength
        val minBody = when (envelopeVersion) {
            ReplayEnvelopeV2.VERSION -> ReplayEnvelopeV2.CHUNK_FRAME_BYTES + 1 + ReplayEnvelopeV2.TAG_BYTES
            else -> ReplayEnvelopeV1.TAG_BYTES
        }
        if (bytes.size < headerEnd + minBody) {
            return Result.failure(EnvelopeError.MalformedEnvelope("truncated envelope"))
        }
        val headerUtf8 = bytes.copyOfRange(ReplayEnvelopeV1.PREFIX_BYTES, headerEnd)
        val body = bytes.copyOfRange(headerEnd, bytes.size)
        return parseHeader(headerUtf8, expectedVersion = envelopeVersion).map { header ->
            ParsedEnvelope(
                envelopeVersion = envelopeVersion,
                magic = magic,
                headerUtf8 = headerUtf8,
                header = header,
                ciphertextAndTag = body,
            )
        }
    }

    fun parseStream(stream: InputStream, maxFileBytes: Long): Result<ParsedEnvelope> {
        val magic = ByteArray(8)
        if (readFully(stream, magic) != 8) {
            return Result.failure(EnvelopeError.MalformedEnvelope("envelope too short"))
        }
        val envelopeVersion = resolveEnvelopeVersion(magic).getOrElse { return Result.failure(it) }
        val lengthBytes = ByteArray(4)
        if (readFully(stream, lengthBytes) != 4) {
            return Result.failure(EnvelopeError.MalformedEnvelope("envelope too short"))
        }
        val headerLength = ByteBuffer.wrap(lengthBytes).int
        if (headerLength !in 1..ReplayEnvelopeV1.MAX_HEADER_BYTES) {
            return Result.failure(
                EnvelopeError.HeaderTooLarge(headerLength, ReplayEnvelopeV1.MAX_HEADER_BYTES),
            )
        }
        val minBody = when (envelopeVersion) {
            ReplayEnvelopeV2.VERSION -> ReplayEnvelopeV2.CHUNK_FRAME_BYTES + 1 + ReplayEnvelopeV2.TAG_BYTES
            else -> ReplayEnvelopeV1.TAG_BYTES
        }
        val fixed = ReplayEnvelopeV1.PREFIX_BYTES + headerLength + minBody
        if (fixed.toLong() > maxFileBytes) {
            return Result.failure(EnvelopeError.EnvelopeTooLarge(fixed.toLong(), maxFileBytes))
        }
        val headerUtf8 = ByteArray(headerLength)
        if (readFully(stream, headerUtf8) != headerLength) {
            return Result.failure(EnvelopeError.MalformedEnvelope("truncated header"))
        }
        val remainingBudget = maxFileBytes - ReplayEnvelopeV1.PREFIX_BYTES - headerLength
        val body = stream.readBytes()
        if (body.size.toLong() > remainingBudget) {
            return Result.failure(
                EnvelopeError.EnvelopeTooLarge(
                    ReplayEnvelopeV1.PREFIX_BYTES + headerLength + body.size.toLong(),
                    maxFileBytes,
                ),
            )
        }
        if (body.size < minBody) {
            return Result.failure(EnvelopeError.MalformedEnvelope("truncated envelope body"))
        }
        return parseHeader(headerUtf8, expectedVersion = envelopeVersion).map { header ->
            ParsedEnvelope(
                envelopeVersion = envelopeVersion,
                magic = magic,
                headerUtf8 = headerUtf8,
                header = header,
                ciphertextAndTag = body,
            )
        }
    }

    fun parseHeader(
        headerUtf8: ByteArray,
        expectedVersion: Int? = null,
    ): Result<EnvelopeHeader> {
        validateHeaderUtf8(headerUtf8)
        val header = try {
            EnvelopeHeaderJson.format.decodeFromString(
                EnvelopeHeader.serializer(),
                String(headerUtf8, Charsets.UTF_8),
            )
        } catch (_: Exception) {
            return Result.failure(EnvelopeError.MalformedEnvelope("invalid header JSON"))
        }
        if (expectedVersion != null && header.version != expectedVersion) {
            return Result.failure(
                EnvelopeError.MalformedEnvelope(
                    "header version ${header.version} mismatches magic version $expectedVersion",
                ),
            )
        }
        return validateHeader(header).map { header }
    }

    fun encodeHeader(header: EnvelopeHeader): ByteArray {
        validateHeader(header).getOrThrow()
        return EnvelopeHeaderJson.format.encodeToString(EnvelopeHeader.serializer(), header)
            .toByteArray(Charsets.UTF_8)
            .also { validateHeaderUtf8(it) }
    }

    fun resolvePayloadFormat(header: EnvelopeHeader): Result<ReplayPayloadFormat> {
        val fromContentType = ReplayPayloadFormat.fromContentType(header.contentType)
            ?: return Result.failure(EnvelopeError.MalformedEnvelope("unsupported content type"))
        val payload = header.payload
        if (payload == null) {
            return if (fromContentType == ReplayPayloadFormat.JSON_V1) {
                Result.success(ReplayPayloadFormat.JSON_V1)
            } else {
                Result.failure(EnvelopeError.MalformedEnvelope("missing payload for non-JSON content type"))
            }
        }
        val fromPayload = ReplayPayloadFormat.fromWire(payload.format, payload.version)
            ?: return Result.failure(EnvelopeError.MalformedEnvelope("unsupported payload format"))
        if (fromPayload != fromContentType) {
            return Result.failure(EnvelopeError.MalformedEnvelope("payload format mismatches contentType"))
        }
        return Result.success(fromPayload)
    }

    fun validateHeader(header: EnvelopeHeader): Result<Unit> {
        if (header.envelope != ReplayEnvelopeV1.ENVELOPE_ID) {
            return Result.failure(EnvelopeError.MalformedEnvelope("unknown envelope id"))
        }
        when (header.version) {
            ReplayEnvelopeV1.VERSION -> {
                if (header.cipher.chunkBytes != null) {
                    return Result.failure(EnvelopeError.MalformedEnvelope("ASRENC01 must omit chunkBytes"))
                }
            }
            ReplayEnvelopeV2.VERSION -> {
                if (header.cipher.chunkBytes != ReplayEnvelopeV2.CHUNK_BYTES) {
                    return Result.failure(EnvelopeError.MalformedEnvelope("invalid ASRENC02 chunkBytes"))
                }
            }
            else -> return Result.failure(EnvelopeError.UnsupportedEnvelopeVersion(header.version))
        }
        resolvePayloadFormat(header).getOrElse { return Result.failure(it) }
        if (header.cipher.name != ReplayEnvelopeV1.CIPHER_NAME ||
            header.cipher.tagBytes != ReplayEnvelopeV1.TAG_BYTES
        ) {
            return Result.failure(EnvelopeError.MalformedEnvelope("unsupported cipher"))
        }
        val contentNonce = ReplayBase64Url.tryDecode(header.cipher.nonce).getOrElse {
            return Result.failure(EnvelopeError.MalformedEnvelope("invalid content nonce"))
        }
        if (contentNonce.size != ReplayEnvelopeV1.NONCE_BYTES) {
            return Result.failure(EnvelopeError.MalformedEnvelope("invalid content nonce length"))
        }
        val fileId = ReplayBase64Url.tryDecode(header.fileId).getOrElse {
            return Result.failure(EnvelopeError.MalformedEnvelope("invalid fileId"))
        }
        if (fileId.size != ReplayEnvelopeV1.FILE_ID_BYTES) {
            return Result.failure(EnvelopeError.MalformedEnvelope("invalid fileId length"))
        }
        if (header.keySlots.isEmpty() || header.keySlots.size > ReplayEnvelopeV1.MAX_KEY_SLOTS) {
            return Result.failure(EnvelopeError.MalformedEnvelope("invalid keySlots count"))
        }
        val ids = HashSet<String>()
        for (slot in header.keySlots) {
            if (slot.id.isBlank() || slot.id.length > ReplayEnvelopeV1.MAX_SLOT_ID_CHARS) {
                return Result.failure(EnvelopeError.MalformedEnvelope("invalid slot id"))
            }
            if (!ids.add(slot.id)) {
                return Result.failure(EnvelopeError.MalformedEnvelope("duplicate slot id"))
            }
            if (slot.type.isBlank() || slot.type.length > ReplayEnvelopeV1.MAX_SLOT_TYPE_CHARS) {
                return Result.failure(EnvelopeError.MalformedEnvelope("invalid slot type"))
            }
            if (slot.nonce.length > ReplayEnvelopeV1.MAX_BASE64_FIELD_CHARS ||
                slot.wrappedDek.length > ReplayEnvelopeV1.MAX_BASE64_FIELD_CHARS
            ) {
                return Result.failure(EnvelopeError.MalformedEnvelope("slot field too long"))
            }
            val nonce = ReplayBase64Url.tryDecode(slot.nonce).getOrElse {
                return Result.failure(EnvelopeError.MalformedEnvelope("invalid slot nonce"))
            }
            if (nonce.size != ReplayEnvelopeV1.NONCE_BYTES) {
                return Result.failure(EnvelopeError.MalformedEnvelope("invalid slot nonce length"))
            }
            val wrapped = ReplayBase64Url.tryDecode(slot.wrappedDek).getOrElse {
                return Result.failure(EnvelopeError.MalformedEnvelope("invalid wrappedDek"))
            }
            if (wrapped.size != ReplayEnvelopeV1.DEK_BYTES + ReplayEnvelopeV1.TAG_BYTES) {
                return Result.failure(EnvelopeError.MalformedEnvelope("invalid wrappedDek length"))
            }
            if (slot.type == ReplayEnvelopeV1.LOCAL_SLOT_TYPE && slot.keyAlias.isNullOrBlank()) {
                return Result.failure(EnvelopeError.MalformedEnvelope("local slot missing keyAlias"))
            }
        }
        return Result.success(Unit)
    }

    private fun validateHeaderUtf8(headerUtf8: ByteArray) {
        require(headerUtf8.isNotEmpty()) { "header empty" }
        require(headerUtf8.size <= ReplayEnvelopeV1.MAX_HEADER_BYTES) {
            "header exceeds ${ReplayEnvelopeV1.MAX_HEADER_BYTES}"
        }
    }

    private fun readFully(stream: InputStream, buffer: ByteArray): Int {
        var offset = 0
        while (offset < buffer.size) {
            val read = stream.read(buffer, offset, buffer.size - offset)
            if (read < 0) break
            offset += read
        }
        return offset
    }
}

/**
 * Prefix + header parsed from a stream without buffering the body.
 */
data class StreamEnvelopeHeader(
    val envelopeVersion: Int,
    val magic: ByteArray,
    val header: EnvelopeHeader,
    val headerUtf8: ByteArray,
    /** Remaining file bytes after prefix+header (V1 ciphertext||tag or V2 chunk stream). */
    val bodyBytes: Long,
) {
    @Deprecated("Use bodyBytes", ReplaceWith("bodyBytes"))
    val ciphertextBytes: Long get() = bodyBytes
}

package `fun`.abbas.replay.recorder.crypto

import `fun`.abbas.replay.protocol.ReplayPayloadFormat
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer

/**
 * Strict prefix/header parse and encode. Does not interpret Replay JSON content.
 */
object ReplayEnvelopeCodec {
    fun encodePrefixAndHeader(headerUtf8: ByteArray): ByteArray {
        validateHeaderUtf8(headerUtf8)
        val out = ByteArray(ReplayEnvelopeV1.PREFIX_BYTES + headerUtf8.size)
        System.arraycopy(ReplayEnvelopeV1.MAGIC, 0, out, 0, 8)
        ByteBuffer.wrap(out, 8, 4).putInt(headerUtf8.size)
        System.arraycopy(headerUtf8, 0, out, 12, headerUtf8.size)
        return out
    }

    fun writePrefixAndHeader(stream: OutputStream, headerUtf8: ByteArray) {
        validateHeaderUtf8(headerUtf8)
        stream.write(ReplayEnvelopeV1.MAGIC)
        stream.write(intToBigEndian(headerUtf8.size))
        stream.write(headerUtf8)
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
        for (i in 0 until 8) {
            if (bytes[i] != ReplayEnvelopeV1.MAGIC[i]) {
                return Result.failure(EnvelopeError.MalformedEnvelope("invalid magic"))
            }
        }
        val headerLength = ByteBuffer.wrap(bytes, 8, 4).int
        if (headerLength !in 1..ReplayEnvelopeV1.MAX_HEADER_BYTES) {
            return Result.failure(
                EnvelopeError.HeaderTooLarge(headerLength, ReplayEnvelopeV1.MAX_HEADER_BYTES),
            )
        }
        val headerEnd = ReplayEnvelopeV1.PREFIX_BYTES + headerLength
        if (bytes.size < headerEnd + ReplayEnvelopeV1.TAG_BYTES) {
            return Result.failure(EnvelopeError.MalformedEnvelope("truncated envelope"))
        }
        val headerUtf8 = bytes.copyOfRange(ReplayEnvelopeV1.PREFIX_BYTES, headerEnd)
        val ciphertextAndTag = bytes.copyOfRange(headerEnd, bytes.size)
        return parseHeader(headerUtf8).map { header ->
            ParsedEnvelope(
                headerUtf8 = headerUtf8,
                header = header,
                ciphertextAndTag = ciphertextAndTag,
            )
        }
    }

    fun parseStream(stream: InputStream, maxFileBytes: Long): Result<ParsedEnvelope> {
        val magic = ByteArray(8)
        if (stream.read(magic) != 8) {
            return Result.failure(EnvelopeError.MalformedEnvelope("envelope too short"))
        }
        for (i in 0 until 8) {
            if (magic[i] != ReplayEnvelopeV1.MAGIC[i]) {
                return Result.failure(EnvelopeError.MalformedEnvelope("invalid magic"))
            }
        }
        val lengthBytes = ByteArray(4)
        if (stream.read(lengthBytes) != 4) {
            return Result.failure(EnvelopeError.MalformedEnvelope("envelope too short"))
        }
        val headerLength = ByteBuffer.wrap(lengthBytes).int
        if (headerLength !in 1..ReplayEnvelopeV1.MAX_HEADER_BYTES) {
            return Result.failure(
                EnvelopeError.HeaderTooLarge(headerLength, ReplayEnvelopeV1.MAX_HEADER_BYTES),
            )
        }
        val fixed = ReplayEnvelopeV1.PREFIX_BYTES + headerLength + ReplayEnvelopeV1.TAG_BYTES
        if (fixed.toLong() > maxFileBytes) {
            return Result.failure(EnvelopeError.EnvelopeTooLarge(fixed.toLong(), maxFileBytes))
        }
        val headerUtf8 = ByteArray(headerLength)
        if (readFully(stream, headerUtf8) != headerLength) {
            return Result.failure(EnvelopeError.MalformedEnvelope("truncated header"))
        }
        val remainingBudget = maxFileBytes - ReplayEnvelopeV1.PREFIX_BYTES - headerLength
        val cipherBuf = stream.readBytes()
        if (cipherBuf.size.toLong() > remainingBudget) {
            return Result.failure(
                EnvelopeError.EnvelopeTooLarge(
                    ReplayEnvelopeV1.PREFIX_BYTES + headerLength + cipherBuf.size.toLong(),
                    maxFileBytes,
                ),
            )
        }
        if (cipherBuf.size < ReplayEnvelopeV1.TAG_BYTES) {
            return Result.failure(EnvelopeError.MalformedEnvelope("missing authentication tag"))
        }
        return parseHeader(headerUtf8).map { header ->
            ParsedEnvelope(
                headerUtf8 = headerUtf8,
                header = header,
                ciphertextAndTag = cipherBuf,
            )
        }
    }

    fun parseHeader(headerUtf8: ByteArray): Result<EnvelopeHeader> {
        validateHeaderUtf8(headerUtf8)
        val header = try {
            EnvelopeHeaderJson.format.decodeFromString(EnvelopeHeader.serializer(), String(headerUtf8, Charsets.UTF_8))
        } catch (_: Exception) {
            return Result.failure(EnvelopeError.MalformedEnvelope("invalid header JSON"))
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
            // Legacy envelopes omit payload and always wrapped JSON.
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
        if (header.version != ReplayEnvelopeV1.VERSION) {
            return Result.failure(EnvelopeError.UnsupportedEnvelopeVersion(header.version))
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

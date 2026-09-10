package `fun`.abbas.session_replay_player.replay.crypto

import `fun`.abbas.replay.protocol.ReplayPayloadFormat
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

@Serializable
data class EnvelopeHeader(
    val envelope: String,
    val version: Int,
    val fileId: String,
    val contentType: String,
    val cipher: EnvelopeCipherSpec,
    val keySlots: List<EnvelopeKeySlot>,
    val payload: EnvelopePayloadSpec? = null,
)

@Serializable
data class EnvelopePayloadSpec(
    val format: String,
    val version: Int,
)

@Serializable
data class EnvelopeCipherSpec(
    val name: String,
    val nonce: String,
    @SerialName("tagBytes")
    val tagBytes: Int,
    val chunkBytes: Int? = null,
)

@Serializable
data class EnvelopeKeySlot(
    val id: String,
    val type: String,
    val nonce: String,
    val wrappedDek: String,
    val keyAlias: String? = null,
)

data class ParsedEnvelope(
    val envelopeVersion: Int = ReplayEnvelopeV1.VERSION,
    val magic: ByteArray = ReplayEnvelopeV1.MAGIC,
    val headerUtf8: ByteArray,
    val header: EnvelopeHeader,
    val ciphertextAndTag: ByteArray,
)

internal object EnvelopeHeaderJson {
    val format: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = false
    }
}

object ReplayKeyWrapper {
    fun wrapDek(wrappingKey: ByteArray, dek: ByteArray, nonce: ByteArray, aad: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(ReplayEnvelopeV1.CIPHER_TRANSFORMATION)
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(wrappingKey, "AES"),
            GCMParameterSpec(ReplayEnvelopeV1.TAG_BYTES * 8, nonce),
        )
        cipher.updateAAD(aad)
        return cipher.doFinal(dek)
    }

    fun unwrapDek(wrappingKey: ByteArray, wrappedDek: ByteArray, nonce: ByteArray, aad: ByteArray): ByteArray {
        return try {
            val cipher = Cipher.getInstance(ReplayEnvelopeV1.CIPHER_TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(wrappingKey, "AES"),
                GCMParameterSpec(ReplayEnvelopeV1.TAG_BYTES * 8, nonce),
            )
            cipher.updateAAD(aad)
            cipher.doFinal(wrappedDek)
        } catch (_: Exception) {
            throw ReplayEnvelopeError.InvalidKeyOrCorruptEnvelope()
        }
    }

    fun encryptContent(dek: ByteArray, nonce: ByteArray, aad: ByteArray, plaintext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(ReplayEnvelopeV1.CIPHER_TRANSFORMATION)
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(dek, "AES"),
            GCMParameterSpec(ReplayEnvelopeV1.TAG_BYTES * 8, nonce),
        )
        cipher.updateAAD(aad)
        return cipher.doFinal(plaintext)
    }

    fun decryptContent(dek: ByteArray, nonce: ByteArray, aad: ByteArray, ciphertextAndTag: ByteArray): ByteArray {
        return try {
            val cipher = Cipher.getInstance(ReplayEnvelopeV1.CIPHER_TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(dek, "AES"),
                GCMParameterSpec(ReplayEnvelopeV1.TAG_BYTES * 8, nonce),
            )
            cipher.updateAAD(aad)
            cipher.doFinal(ciphertextAndTag)
        } catch (_: Exception) {
            throw ReplayEnvelopeError.InvalidKeyOrCorruptEnvelope()
        }
    }
}

object ReplayEnvelopeCodec {
    fun parse(bytes: ByteArray, maxFileBytes: Long): Result<ParsedEnvelope> {
        if (bytes.size.toLong() > maxFileBytes) {
            return Result.failure(ReplayEnvelopeError.EnvelopeTooLarge(bytes.size.toLong(), maxFileBytes))
        }
        if (bytes.size < ReplayEnvelopeV1.PREFIX_BYTES + 1 + ReplayEnvelopeV1.TAG_BYTES) {
            return Result.failure(ReplayEnvelopeError.MalformedEnvelope("envelope too short"))
        }
        val magic = bytes.copyOfRange(0, 8)
        val envelopeVersion = when {
            magic.contentEquals(ReplayEnvelopeV1.MAGIC) -> ReplayEnvelopeV1.VERSION
            magic.contentEquals(ReplayEnvelopeV2.MAGIC) -> ReplayEnvelopeV2.VERSION
            else -> return Result.failure(ReplayEnvelopeError.MalformedEnvelope("unknown envelope magic"))
        }
        val headerLength = ByteBuffer.wrap(bytes, 8, 4).int
        if (headerLength !in 1..ReplayEnvelopeV1.MAX_HEADER_BYTES) {
            return Result.failure(ReplayEnvelopeError.HeaderTooLarge(headerLength, ReplayEnvelopeV1.MAX_HEADER_BYTES))
        }
        val headerEnd = ReplayEnvelopeV1.PREFIX_BYTES + headerLength
        val minBody = when (envelopeVersion) {
            ReplayEnvelopeV2.VERSION -> ReplayEnvelopeV2.CHUNK_FRAME_BYTES + 1 + ReplayEnvelopeV2.TAG_BYTES
            else -> ReplayEnvelopeV1.TAG_BYTES
        }
        if (bytes.size < headerEnd + minBody) {
            return Result.failure(ReplayEnvelopeError.MalformedEnvelope("truncated envelope"))
        }
        val headerUtf8 = bytes.copyOfRange(ReplayEnvelopeV1.PREFIX_BYTES, headerEnd)
        val ciphertextAndTag = bytes.copyOfRange(headerEnd, bytes.size)
        return parseHeader(headerUtf8, expectedVersion = envelopeVersion).map { header ->
            ParsedEnvelope(
                envelopeVersion = envelopeVersion,
                magic = magic,
                headerUtf8 = headerUtf8,
                header = header,
                ciphertextAndTag = ciphertextAndTag,
            )
        }
    }

    fun parseHeader(
        headerUtf8: ByteArray,
        expectedVersion: Int? = null,
    ): Result<EnvelopeHeader> {
        val header = try {
            EnvelopeHeaderJson.format.decodeFromString(
                EnvelopeHeader.serializer(),
                String(headerUtf8, Charsets.UTF_8),
            )
        } catch (_: Exception) {
            return Result.failure(ReplayEnvelopeError.MalformedEnvelope("invalid header JSON"))
        }
        if (expectedVersion != null && header.version != expectedVersion) {
            return Result.failure(
                ReplayEnvelopeError.MalformedEnvelope(
                    "header version ${header.version} mismatches magic version $expectedVersion",
                ),
            )
        }
        return validateHeader(header).map { header }
    }

    fun encodeHeader(header: EnvelopeHeader): ByteArray =
        EnvelopeHeaderJson.format.encodeToString(EnvelopeHeader.serializer(), header)
            .toByteArray(Charsets.UTF_8)

    fun encodeEnvelope(
        headerUtf8: ByteArray,
        ciphertextAndTag: ByteArray,
        magic: ByteArray = ReplayEnvelopeV1.MAGIC,
    ): ByteArray {
        val out = ByteArray(ReplayEnvelopeV1.PREFIX_BYTES + headerUtf8.size + ciphertextAndTag.size)
        System.arraycopy(magic, 0, out, 0, 8)
        ByteBuffer.wrap(out, 8, 4).putInt(headerUtf8.size)
        System.arraycopy(headerUtf8, 0, out, 12, headerUtf8.size)
        System.arraycopy(ciphertextAndTag, 0, out, 12 + headerUtf8.size, ciphertextAndTag.size)
        return out
    }

    fun resolvePayloadFormat(header: EnvelopeHeader): Result<ReplayPayloadFormat> {
        val fromContentType = ReplayPayloadFormat.fromContentType(header.contentType)
            ?: return Result.failure(ReplayEnvelopeError.MalformedEnvelope("unsupported content type"))
        val payload = header.payload
        if (payload == null) {
            return if (fromContentType == ReplayPayloadFormat.JSON_V1) {
                Result.success(ReplayPayloadFormat.JSON_V1)
            } else {
                Result.failure(ReplayEnvelopeError.MalformedEnvelope("missing payload for non-JSON content type"))
            }
        }
        val fromPayload = ReplayPayloadFormat.fromWire(payload.format, payload.version)
            ?: return Result.failure(ReplayEnvelopeError.MalformedEnvelope("unsupported payload format"))
        if (fromPayload != fromContentType) {
            return Result.failure(ReplayEnvelopeError.MalformedEnvelope("payload format mismatches contentType"))
        }
        return Result.success(fromPayload)
    }

    fun validateHeader(header: EnvelopeHeader): Result<Unit> {
        if (header.envelope != ReplayEnvelopeV1.ENVELOPE_ID) {
            return Result.failure(ReplayEnvelopeError.MalformedEnvelope("unknown envelope id"))
        }
        when (header.version) {
            ReplayEnvelopeV1.VERSION -> {
                if (header.cipher.chunkBytes != null) {
                    return Result.failure(ReplayEnvelopeError.MalformedEnvelope("ASRENC01 must omit chunkBytes"))
                }
            }
            ReplayEnvelopeV2.VERSION -> {
                if (header.cipher.chunkBytes != ReplayEnvelopeV2.CHUNK_BYTES) {
                    return Result.failure(ReplayEnvelopeError.MalformedEnvelope("invalid ASRENC02 chunkBytes"))
                }
            }
            else -> return Result.failure(ReplayEnvelopeError.UnsupportedEnvelopeVersion(header.version))
        }
        resolvePayloadFormat(header).getOrElse { return Result.failure(it) }
        if (header.cipher.name != ReplayEnvelopeV1.CIPHER_NAME ||
            header.cipher.tagBytes != ReplayEnvelopeV1.TAG_BYTES
        ) {
            return Result.failure(ReplayEnvelopeError.MalformedEnvelope("unsupported cipher"))
        }
        val contentNonce = ReplayBase64Url.tryDecode(header.cipher.nonce).getOrElse {
            return Result.failure(ReplayEnvelopeError.MalformedEnvelope("invalid content nonce"))
        }
        if (contentNonce.size != ReplayEnvelopeV1.NONCE_BYTES) {
            return Result.failure(ReplayEnvelopeError.MalformedEnvelope("invalid content nonce length"))
        }
        val fileId = ReplayBase64Url.tryDecode(header.fileId).getOrElse {
            return Result.failure(ReplayEnvelopeError.MalformedEnvelope("invalid fileId"))
        }
        if (fileId.size != ReplayEnvelopeV1.FILE_ID_BYTES) {
            return Result.failure(ReplayEnvelopeError.MalformedEnvelope("invalid fileId length"))
        }
        if (header.keySlots.isEmpty() || header.keySlots.size > ReplayEnvelopeV1.MAX_KEY_SLOTS) {
            return Result.failure(ReplayEnvelopeError.MalformedEnvelope("invalid keySlots count"))
        }
        for (slot in header.keySlots) {
            val nonce = ReplayBase64Url.tryDecode(slot.nonce).getOrElse {
                return Result.failure(ReplayEnvelopeError.MalformedEnvelope("invalid slot nonce"))
            }
            if (nonce.size != ReplayEnvelopeV1.NONCE_BYTES) {
                return Result.failure(ReplayEnvelopeError.MalformedEnvelope("invalid slot nonce length"))
            }
            val wrapped = ReplayBase64Url.tryDecode(slot.wrappedDek).getOrElse {
                return Result.failure(ReplayEnvelopeError.MalformedEnvelope("invalid wrappedDek"))
            }
            if (wrapped.size != ReplayEnvelopeV1.DEK_BYTES + ReplayEnvelopeV1.TAG_BYTES) {
                return Result.failure(ReplayEnvelopeError.MalformedEnvelope("invalid wrappedDek length"))
            }
        }
        return Result.success(Unit)
    }

    fun decryptV2Body(
        body: ByteArray,
        dek: ByteArray,
        baseNonce: ByteArray,
        headerUtf8: ByteArray,
    ): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var offset = 0
        var sequence = 0L
        while (offset < body.size) {
            if (body.size - offset < 8) {
                throw ReplayEnvelopeError.InvalidKeyOrCorruptEnvelope()
            }
            val plaintextBytes = ByteBuffer.wrap(body, offset, 4).int
            offset += 4
            val ciphertextBytes = ByteBuffer.wrap(body, offset, 4).int
            offset += 4
            if (plaintextBytes !in 1..ReplayEnvelopeV2.CHUNK_BYTES ||
                ciphertextBytes != plaintextBytes + ReplayEnvelopeV2.TAG_BYTES ||
                body.size - offset < ciphertextBytes
            ) {
                throw ReplayEnvelopeError.InvalidKeyOrCorruptEnvelope()
            }
            val cipherBytes = body.copyOfRange(offset, offset + ciphertextBytes)
            offset += ciphertextBytes
            try {
                val cipher = Cipher.getInstance(ReplayEnvelopeV2.CIPHER_TRANSFORMATION)
                cipher.init(
                    Cipher.DECRYPT_MODE,
                    SecretKeySpec(dek, "AES"),
                    GCMParameterSpec(
                        ReplayEnvelopeV2.TAG_BYTES * 8,
                        ReplayEnvelopeV2.nonceForChunk(baseNonce, sequence),
                    ),
                )
                cipher.updateAAD(ReplayEnvelopeV2.chunkAad(headerUtf8, sequence, plaintextBytes))
                val plaintext = cipher.doFinal(cipherBytes)
                if (plaintext.size != plaintextBytes) {
                    throw ReplayEnvelopeError.InvalidKeyOrCorruptEnvelope()
                }
                out.write(plaintext)
            } catch (error: ReplayEnvelopeError) {
                throw error
            } catch (_: Exception) {
                throw ReplayEnvelopeError.InvalidKeyOrCorruptEnvelope()
            }
            sequence++
        }
        return out.toByteArray()
    }
}

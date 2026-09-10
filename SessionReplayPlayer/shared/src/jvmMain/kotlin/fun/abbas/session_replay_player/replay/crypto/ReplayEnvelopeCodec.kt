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
        for (i in 0 until 8) {
            if (bytes[i] != ReplayEnvelopeV1.MAGIC[i]) {
                return Result.failure(ReplayEnvelopeError.MalformedEnvelope("invalid magic"))
            }
        }
        val headerLength = ByteBuffer.wrap(bytes, 8, 4).int
        if (headerLength !in 1..ReplayEnvelopeV1.MAX_HEADER_BYTES) {
            return Result.failure(ReplayEnvelopeError.HeaderTooLarge(headerLength, ReplayEnvelopeV1.MAX_HEADER_BYTES))
        }
        val headerEnd = ReplayEnvelopeV1.PREFIX_BYTES + headerLength
        if (bytes.size < headerEnd + ReplayEnvelopeV1.TAG_BYTES) {
            return Result.failure(ReplayEnvelopeError.MalformedEnvelope("truncated envelope"))
        }
        val headerUtf8 = bytes.copyOfRange(ReplayEnvelopeV1.PREFIX_BYTES, headerEnd)
        val ciphertextAndTag = bytes.copyOfRange(headerEnd, bytes.size)
        return parseHeader(headerUtf8).map { header ->
            ParsedEnvelope(headerUtf8, header, ciphertextAndTag)
        }
    }

    fun parseHeader(headerUtf8: ByteArray): Result<EnvelopeHeader> {
        val header = try {
            EnvelopeHeaderJson.format.decodeFromString(
                EnvelopeHeader.serializer(),
                String(headerUtf8, Charsets.UTF_8),
            )
        } catch (_: Exception) {
            return Result.failure(ReplayEnvelopeError.MalformedEnvelope("invalid header JSON"))
        }
        return validateHeader(header).map { header }
    }

    fun encodeHeader(header: EnvelopeHeader): ByteArray =
        EnvelopeHeaderJson.format.encodeToString(EnvelopeHeader.serializer(), header)
            .toByteArray(Charsets.UTF_8)

    fun encodeEnvelope(headerUtf8: ByteArray, ciphertextAndTag: ByteArray): ByteArray {
        val out = ByteArray(ReplayEnvelopeV1.PREFIX_BYTES + headerUtf8.size + ciphertextAndTag.size)
        System.arraycopy(ReplayEnvelopeV1.MAGIC, 0, out, 0, 8)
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
        if (header.version != ReplayEnvelopeV1.VERSION) {
            return Result.failure(ReplayEnvelopeError.UnsupportedEnvelopeVersion(header.version))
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
        var hasPortable = false
        for (slot in header.keySlots) {
            if (slot.type == ReplayEnvelopeV1.PORTABLE_SLOT_TYPE) hasPortable = true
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
        if (!hasPortable && header.keySlots.none { it.type == ReplayEnvelopeV1.PORTABLE_SLOT_TYPE }) {
            // Unknown-only slots are allowed at parse; decrypt reports NoSupportedKeySlot.
        }
        return Result.success(Unit)
    }
}

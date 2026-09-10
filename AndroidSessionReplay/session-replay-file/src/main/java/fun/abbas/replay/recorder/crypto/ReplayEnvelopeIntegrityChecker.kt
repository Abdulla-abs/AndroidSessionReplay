package `fun`.abbas.replay.recorder.crypto

import `fun`.abbas.replay.protocol.ReplayPayloadFormat
import `fun`.abbas.replay.recorder.writer.IntegrityReport
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Authenticates an encrypted envelope and validates the inner payload by declared format.
 *
 * Production path delegates to [StreamingReplayEnvelopeIntegrityChecker] (ASRENC01 + ASRENC02).
 * Player decrypt still uses [ReplayEnvelopeDecryptor.decryptToBytes].
 */
class ReplayEnvelopeIntegrityChecker(
    maxFileBytes: Long,
) {
    private val streaming = StreamingReplayEnvelopeIntegrityChecker(maxFileBytes)

    fun checkWithDek(file: File, dek: ByteArray): Result<IntegrityReport> =
        streaming.checkWithDek(file, dek)

    fun checkWithPortableKey(file: File, portableKey: ReplayPortableKey): Result<IntegrityReport> =
        streaming.checkWithPortableKey(file, portableKey)

    fun checkWithLocalKeyStore(
        file: File,
        keyStore: AndroidLocalKeyStore = AndroidLocalKeyStore(),
    ): Result<IntegrityReport> =
        streaming.checkWithLocalKeyStore(file, keyStore)
}

object ReplayEnvelopeDecryptor {
    fun unwrapDekWithPortableKey(
        file: File,
        portableKey: ReplayPortableKey,
        maxFileBytes: Long,
    ): Result<ByteArray> {
        val bytes = BoundedFileReads.readAll(file, maxFileBytes).getOrElse { return Result.failure(it) }
        return unwrapDekFromBytes(bytes, portableKey)
    }

    fun unwrapDekWithLocalSlot(
        file: File,
        keyStore: AndroidLocalKeyStore,
        maxFileBytes: Long,
    ): Result<ByteArray> {
        val bytes = BoundedFileReads.readAll(file, maxFileBytes).getOrElse { return Result.failure(it) }
        return unwrapDekFromBytesWithLocalSlot(bytes, keyStore)
    }

    fun unwrapDekFromBytes(
        bytes: ByteArray,
        portableKey: ReplayPortableKey,
    ): Result<ByteArray> {
        val parsed = ReplayEnvelopeCodec.parse(bytes, bytes.size.toLong()).getOrElse {
            return Result.failure(it)
        }
        return unwrapPortable(parsed, portableKey)
    }

    fun unwrapDekFromBytesWithLocalSlot(
        bytes: ByteArray,
        keyStore: AndroidLocalKeyStore,
    ): Result<ByteArray> {
        val parsed = ReplayEnvelopeCodec.parse(bytes, bytes.size.toLong()).getOrElse {
            return Result.failure(it)
        }
        val slot = parsed.header.keySlots.firstOrNull {
            it.type == ReplayEnvelopeV1.LOCAL_SLOT_TYPE
        } ?: return Result.failure(EnvelopeError.PortableKeyRequired())

        val fileId = ReplayBase64Url.decode(parsed.header.fileId)
        val nonce = ReplayBase64Url.decode(slot.nonce)
        val wrapped = ReplayBase64Url.decode(slot.wrappedDek)
        val aad = KeySlotAad.dekWrapAad(fileId, slot.id, slot.type, parsed.magic)
        return keyStore.unwrapDek(
            wrappedDek = wrapped,
            nonce = nonce,
            aad = aad,
            keyAlias = slot.keyAlias ?: ReplayEnvelopeV1.LOCAL_KEY_ALIAS,
        )
    }

    /** Decrypts payload bytes. Caller must wipe the returned array. */
    fun decryptToBytes(
        file: File,
        portableKey: ReplayPortableKey,
        maxFileBytes: Long,
    ): Result<DecryptedEnvelopePayload> {
        val bytes = BoundedFileReads.readAll(file, maxFileBytes).getOrElse { return Result.failure(it) }
        val parsed = ReplayEnvelopeCodec.parse(bytes, maxFileBytes).getOrElse {
            return Result.failure(it)
        }
        val format = ReplayEnvelopeCodec.resolvePayloadFormat(parsed.header).getOrElse {
            return Result.failure(it)
        }
        val dek = unwrapPortable(parsed, portableKey).getOrElse {
            return Result.failure(it)
        }
        return try {
            val contentNonce = ReplayBase64Url.decode(parsed.header.cipher.nonce)
            val plaintext = when (parsed.envelopeVersion) {
                ReplayEnvelopeV2.VERSION -> decryptV2Body(
                    body = parsed.ciphertextAndTag,
                    dek = dek,
                    baseNonce = contentNonce,
                    headerUtf8 = parsed.headerUtf8,
                )
                else -> ReplayKeyWrapper.decryptContent(
                    dek = dek,
                    nonce = contentNonce,
                    aad = KeySlotAad.contentAad(parsed.headerUtf8, parsed.magic),
                    ciphertextAndTag = parsed.ciphertextAndTag,
                )
            }
            Result.success(DecryptedEnvelopePayload(format = format, bytes = plaintext))
        } catch (error: EnvelopeError) {
            Result.failure(error)
        } catch (error: AuthFailedException) {
            Result.failure(EnvelopeError.InvalidKeyOrCorruptEnvelope())
        } catch (_: Exception) {
            Result.failure(EnvelopeError.InvalidKeyOrCorruptEnvelope())
        } finally {
            ReplaySecret.wipe(dek)
        }
    }

    fun decryptToUtf8(
        file: File,
        portableKey: ReplayPortableKey,
        maxFileBytes: Long,
    ): Result<String> {
        val decrypted = decryptToBytes(file, portableKey, maxFileBytes).getOrElse {
            return Result.failure(it)
        }
        return try {
            if (decrypted.format != ReplayPayloadFormat.JSON_V1) {
                return Result.failure(
                    EnvelopeError.EncryptedIntegrityFailed(
                        "expected JSON payload representation, got ${decrypted.format.wireName}",
                    ),
                )
            }
            Result.success(String(decrypted.bytes, Charsets.UTF_8))
        } finally {
            ReplaySecret.wipe(decrypted.bytes)
        }
    }

    private fun decryptV2Body(
        body: ByteArray,
        dek: ByteArray,
        baseNonce: ByteArray,
        headerUtf8: ByteArray,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        ChunkDecryptingInputStream(
            input = ByteArrayInputStream(body),
            dek = dek,
            baseNonce = baseNonce,
            headerUtf8 = headerUtf8,
        ).use { input ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
            }
        }
        return out.toByteArray()
    }

    private fun unwrapPortable(
        parsed: ParsedEnvelope,
        portableKey: ReplayPortableKey,
    ): Result<ByteArray> {
        val slot = parsed.header.keySlots.firstOrNull {
            it.type == ReplayEnvelopeV1.PORTABLE_SLOT_TYPE
        } ?: return Result.failure(EnvelopeError.NoSupportedKeySlot())

        val pak = portableKey.copyBytes()
        return try {
            val fileId = ReplayBase64Url.decode(parsed.header.fileId)
            val nonce = ReplayBase64Url.decode(slot.nonce)
            val wrapped = ReplayBase64Url.decode(slot.wrappedDek)
            val aad = KeySlotAad.dekWrapAad(fileId, slot.id, slot.type, parsed.magic)
            Result.success(
                ReplayKeyWrapper.unwrapDek(
                    wrappingKey = pak,
                    wrappedDek = wrapped,
                    nonce = nonce,
                    aad = aad,
                ),
            )
        } catch (error: EnvelopeError) {
            Result.failure(error)
        } catch (_: Exception) {
            Result.failure(EnvelopeError.InvalidKeyOrCorruptEnvelope())
        } finally {
            ReplaySecret.wipe(pak)
        }
    }
}

data class DecryptedEnvelopePayload(
    val format: ReplayPayloadFormat,
    val bytes: ByteArray,
)

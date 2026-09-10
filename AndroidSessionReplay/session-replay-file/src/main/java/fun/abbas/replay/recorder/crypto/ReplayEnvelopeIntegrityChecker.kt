package `fun`.abbas.replay.recorder.crypto

import `fun`.abbas.replay.protocol.ReplayPayloadFormat
import `fun`.abbas.replay.recorder.writer.IntegrityReport
import `fun`.abbas.replay.recorder.writer.ReplaySha256
import java.io.File

/**
 * Authenticates an encrypted envelope and validates the inner payload by declared format.
 */
class ReplayEnvelopeIntegrityChecker(
    private val maxFileBytes: Long,
) {
    fun checkWithDek(file: File, dek: ByteArray): Result<IntegrityReport> {
        val bytes = BoundedFileReads.readAll(file, maxFileBytes).getOrElse { return Result.failure(it) }
        val parsed = ReplayEnvelopeCodec.parse(bytes, maxFileBytes).getOrElse { return Result.failure(it) }
        val decrypted = try {
            val contentNonce = ReplayBase64Url.decode(parsed.header.cipher.nonce)
            ReplayKeyWrapper.decryptContent(
                dek = dek,
                nonce = contentNonce,
                aad = KeySlotAad.contentAad(parsed.headerUtf8),
                ciphertextAndTag = parsed.ciphertextAndTag,
            )
        } catch (error: EnvelopeError) {
            return Result.failure(error)
        } catch (_: Exception) {
            return Result.failure(EnvelopeError.InvalidKeyOrCorruptEnvelope())
        }
        return try {
            validatePlaintext(fileBytes = bytes, plaintext = decrypted, header = parsed.header)
        } finally {
            ReplaySecret.wipe(decrypted)
        }
    }

    fun checkWithPortableKey(file: File, portableKey: ReplayPortableKey): Result<IntegrityReport> {
        val bytes = BoundedFileReads.readAll(file, maxFileBytes).getOrElse { return Result.failure(it) }
        val parsed = ReplayEnvelopeCodec.parse(bytes, maxFileBytes).getOrElse { return Result.failure(it) }
        val dek = ReplayEnvelopeDecryptor.unwrapDekFromBytes(bytes, portableKey).getOrElse {
            return Result.failure(it)
        }
        return try {
            val decrypted = try {
                val contentNonce = ReplayBase64Url.decode(parsed.header.cipher.nonce)
                ReplayKeyWrapper.decryptContent(
                    dek = dek,
                    nonce = contentNonce,
                    aad = KeySlotAad.contentAad(parsed.headerUtf8),
                    ciphertextAndTag = parsed.ciphertextAndTag,
                )
            } catch (error: EnvelopeError) {
                return Result.failure(error)
            } catch (_: Exception) {
                return Result.failure(EnvelopeError.InvalidKeyOrCorruptEnvelope())
            }
            try {
                validatePlaintext(fileBytes = bytes, plaintext = decrypted, header = parsed.header)
            } finally {
                ReplaySecret.wipe(decrypted)
            }
        } finally {
            ReplaySecret.wipe(dek)
        }
    }

    fun checkWithLocalKeyStore(
        file: File,
        keyStore: AndroidLocalKeyStore = AndroidLocalKeyStore(),
    ): Result<IntegrityReport> {
        val bytes = BoundedFileReads.readAll(file, maxFileBytes).getOrElse { return Result.failure(it) }
        val parsed = ReplayEnvelopeCodec.parse(bytes, maxFileBytes).getOrElse { return Result.failure(it) }
        val dek = ReplayEnvelopeDecryptor.unwrapDekFromBytesWithLocalSlot(bytes, keyStore).getOrElse {
            return Result.failure(it)
        }
        return try {
            val decrypted = try {
                val contentNonce = ReplayBase64Url.decode(parsed.header.cipher.nonce)
                ReplayKeyWrapper.decryptContent(
                    dek = dek,
                    nonce = contentNonce,
                    aad = KeySlotAad.contentAad(parsed.headerUtf8),
                    ciphertextAndTag = parsed.ciphertextAndTag,
                )
            } catch (error: EnvelopeError) {
                return Result.failure(error)
            } catch (_: Exception) {
                return Result.failure(EnvelopeError.InvalidKeyOrCorruptEnvelope())
            }
            try {
                validatePlaintext(fileBytes = bytes, plaintext = decrypted, header = parsed.header)
            } finally {
                ReplaySecret.wipe(decrypted)
            }
        } finally {
            ReplaySecret.wipe(dek)
        }
    }

    private fun validatePlaintext(
        fileBytes: ByteArray,
        plaintext: ByteArray,
        header: EnvelopeHeader,
    ): Result<IntegrityReport> {
        val format = ReplayEnvelopeCodec.resolvePayloadFormat(header).getOrElse {
            return Result.failure(
                EnvelopeError.EncryptedIntegrityFailed(
                    it.message ?: "unsupported payload format",
                    it,
                ),
            )
        }
        val overhead = fileBytes.size.toLong() - plaintext.size.toLong()
        val plaintextBudget = (maxFileBytes - overhead).coerceAtLeast(1L)
        val report = ReplayPayloadCodecs.forFormat(format)
            .validate(plaintext, plaintextBudget)
            .getOrElse { error ->
                return Result.failure(
                    EnvelopeError.EncryptedIntegrityFailed(
                        error.message ?: "inner payload invalid",
                        error,
                    ),
                )
            }
        return Result.success(
            IntegrityReport(
                fileBytes = fileBytes.size.toLong(),
                fileSha256 = ReplaySha256.hex(fileBytes),
                frameCount = report.frameCount,
                eventCount = report.eventCount,
                resourceCount = report.resourceCount,
                fullSnapshotCount = report.fullSnapshotCount,
                durationMs = report.durationMs,
            ),
        )
    }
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
        val aad = KeySlotAad.dekWrapAad(fileId, slot.id, slot.type)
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
            val plaintext = ReplayKeyWrapper.decryptContent(
                dek = dek,
                nonce = contentNonce,
                aad = KeySlotAad.contentAad(parsed.headerUtf8),
                ciphertextAndTag = parsed.ciphertextAndTag,
            )
            Result.success(DecryptedEnvelopePayload(format = format, bytes = plaintext))
        } catch (error: EnvelopeError) {
            Result.failure(error)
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
            val aad = KeySlotAad.dekWrapAad(fileId, slot.id, slot.type)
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

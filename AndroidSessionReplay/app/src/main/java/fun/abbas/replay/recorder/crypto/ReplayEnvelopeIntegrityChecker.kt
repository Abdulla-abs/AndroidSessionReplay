package `fun`.abbas.replay.recorder.crypto

import `fun`.abbas.replay.recorder.writer.IntegrityReport
import `fun`.abbas.replay.recorder.writer.ReplayJson
import `fun`.abbas.replay.recorder.writer.ReplaySha256
import `fun`.abbas.replay.recorder.writer.ReplayWriterValidator
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import java.io.File

/**
 * Authenticates an encrypted envelope and validates the inner Replay Format v1 document.
 */
class ReplayEnvelopeIntegrityChecker(
    private val maxFileBytes: Long,
) {
    fun checkWithDek(file: File, dek: ByteArray): Result<IntegrityReport> {
        val bytes = BoundedFileReads.readAll(file, maxFileBytes).getOrElse { return Result.failure(it) }
        val decrypted = decryptBytes(bytes, dek).getOrElse { return Result.failure(it) }
        return try {
            validatePlaintext(file, bytes, decrypted)
        } finally {
            ReplaySecret.wipe(decrypted)
        }
    }

    fun checkWithPortableKey(file: File, portableKey: ReplayPortableKey): Result<IntegrityReport> {
        val bytes = BoundedFileReads.readAll(file, maxFileBytes).getOrElse { return Result.failure(it) }
        val dek = ReplayEnvelopeDecryptor.unwrapDekFromBytes(bytes, portableKey).getOrElse {
            return Result.failure(it)
        }
        return try {
            val decrypted = decryptBytes(bytes, dek).getOrElse { return Result.failure(it) }
            try {
                validatePlaintext(file, bytes, decrypted)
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
        val dek = ReplayEnvelopeDecryptor.unwrapDekFromBytesWithLocalSlot(bytes, keyStore).getOrElse {
            return Result.failure(it)
        }
        return try {
            val decrypted = decryptBytes(bytes, dek).getOrElse { return Result.failure(it) }
            try {
                validatePlaintext(file, bytes, decrypted)
            } finally {
                ReplaySecret.wipe(decrypted)
            }
        } finally {
            ReplaySecret.wipe(dek)
        }
    }

    private fun decryptBytes(bytes: ByteArray, dek: ByteArray): Result<ByteArray> {
        val parsed = ReplayEnvelopeCodec.parse(bytes, maxFileBytes).getOrElse {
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
            Result.success(plaintext)
        } catch (error: EnvelopeError) {
            Result.failure(error)
        } catch (_: Exception) {
            Result.failure(EnvelopeError.InvalidKeyOrCorruptEnvelope())
        }
    }

    private fun validatePlaintext(
        file: File,
        fileBytes: ByteArray,
        plaintext: ByteArray,
    ): Result<IntegrityReport> {
        val text = try {
            String(plaintext, Charsets.UTF_8)
        } catch (error: Exception) {
            return Result.failure(EnvelopeError.EncryptedIntegrityFailed("inner content not UTF-8", error))
        }
        val document = try {
            ReplayJson.format.decodeFromString(ReplayDocument.serializer(), text)
        } catch (error: Exception) {
            return Result.failure(EnvelopeError.EncryptedIntegrityFailed("inner content not Replay JSON", error))
        }
        val overhead = fileBytes.size.toLong() - plaintext.size.toLong()
        val plaintextBudget = (maxFileBytes - overhead).coerceAtLeast(1L)
        val structureError = ReplayWriterValidator.validate(document, plaintextBudget)
        if (structureError != null) {
            return Result.failure(EnvelopeError.EncryptedIntegrityFailed("inner Replay invalid"))
        }
        return Result.success(
            IntegrityReport(
                fileBytes = fileBytes.size.toLong(),
                fileSha256 = ReplaySha256.hex(fileBytes),
                frameCount = document.frames.size,
                eventCount = document.events.size,
                resourceCount = document.resources.size,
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

    fun decryptToUtf8(
        file: File,
        portableKey: ReplayPortableKey,
        maxFileBytes: Long,
    ): Result<String> {
        val bytes = BoundedFileReads.readAll(file, maxFileBytes).getOrElse { return Result.failure(it) }
        val dek = unwrapDekFromBytes(bytes, portableKey).getOrElse {
            return Result.failure(it)
        }
        return try {
            val parsed = ReplayEnvelopeCodec.parse(bytes, maxFileBytes).getOrThrow()
            val contentNonce = ReplayBase64Url.decode(parsed.header.cipher.nonce)
            val plaintext = ReplayKeyWrapper.decryptContent(
                dek = dek,
                nonce = contentNonce,
                aad = KeySlotAad.contentAad(parsed.headerUtf8),
                ciphertextAndTag = parsed.ciphertextAndTag,
            )
            try {
                Result.success(String(plaintext, Charsets.UTF_8))
            } finally {
                ReplaySecret.wipe(plaintext)
            }
        } catch (error: EnvelopeError) {
            Result.failure(error)
        } catch (_: Exception) {
            Result.failure(EnvelopeError.InvalidKeyOrCorruptEnvelope())
        } finally {
            ReplaySecret.wipe(dek)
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

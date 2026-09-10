package `fun`.abbas.replay.recorder.crypto

import `fun`.abbas.replay.recorder.writer.IntegrityReport
import `fun`.abbas.replay.recorder.writer.ReplaySha256
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Authenticate an encrypted envelope and stream-validate the inner payload.
 *
 * - **ASRENC02**: chunked AEAD — peak plaintext memory is O(chunk).
 * - **ASRENC01**: single-blob GCM — avoids a separate full-file ciphertext [ByteArray]
 *   copy, but typical JCA providers may still buffer full plaintext in [Cipher.doFinal].
 */
class StreamingReplayEnvelopeIntegrityChecker(
    private val maxFileBytes: Long,
) {
    fun checkWithDek(file: File, dek: ByteArray): Result<IntegrityReport> =
        checkWithResolvedDek(file, dek)

    fun checkWithPortableKey(
        file: File,
        portableKey: ReplayPortableKey,
    ): Result<IntegrityReport> {
        if (!file.isFile || !file.canRead()) {
            return Result.failure(EnvelopeError.EncryptedIntegrityFailed("file not readable"))
        }
        val length = file.length()
        if (length <= 0L) {
            return Result.failure(EnvelopeError.EncryptedIntegrityFailed("file empty"))
        }
        if (length > maxFileBytes) {
            return Result.failure(EnvelopeError.EnvelopeTooLarge(length, maxFileBytes))
        }

        val digest = MessageDigest.getInstance("SHA-256")
        return try {
            FileInputStream(file).use { raw ->
                DigestInputStream(raw, digest).use { hashed ->
                    val header = ReplayEnvelopeCodec
                        .readHeader(hashed, length, maxFileBytes)
                        .getOrElse { return Result.failure(it) }
                    val dek = unwrapPortable(header, portableKey).getOrElse {
                        return Result.failure(it)
                    }
                    try {
                        authenticateAndValidate(
                            hashed = hashed,
                            digest = digest,
                            fileBytes = length,
                            header = header,
                            dek = dek,
                        )
                    } finally {
                        ReplaySecret.wipe(dek)
                    }
                }
            }
        } catch (error: EnvelopeError) {
            Result.failure(error)
        } catch (error: Exception) {
            Result.failure(EnvelopeError.EncryptedIntegrityFailed(cause = error))
        }
    }

    fun checkWithLocalKeyStore(
        file: File,
        keyStore: AndroidLocalKeyStore = AndroidLocalKeyStore(),
    ): Result<IntegrityReport> {
        if (!file.isFile || !file.canRead()) {
            return Result.failure(EnvelopeError.EncryptedIntegrityFailed("file not readable"))
        }
        val length = file.length()
        if (length <= 0L) {
            return Result.failure(EnvelopeError.EncryptedIntegrityFailed("file empty"))
        }
        if (length > maxFileBytes) {
            return Result.failure(EnvelopeError.EnvelopeTooLarge(length, maxFileBytes))
        }

        val digest = MessageDigest.getInstance("SHA-256")
        return try {
            FileInputStream(file).use { raw ->
                DigestInputStream(raw, digest).use { hashed ->
                    val header = ReplayEnvelopeCodec
                        .readHeader(hashed, length, maxFileBytes)
                        .getOrElse { return Result.failure(it) }
                    val dek = unwrapLocal(header, keyStore).getOrElse {
                        return Result.failure(it)
                    }
                    try {
                        authenticateAndValidate(
                            hashed = hashed,
                            digest = digest,
                            fileBytes = length,
                            header = header,
                            dek = dek,
                        )
                    } finally {
                        ReplaySecret.wipe(dek)
                    }
                }
            }
        } catch (error: EnvelopeError) {
            Result.failure(error)
        } catch (error: Exception) {
            Result.failure(EnvelopeError.EncryptedIntegrityFailed(cause = error))
        }
    }

    private fun checkWithResolvedDek(
        file: File,
        dek: ByteArray,
    ): Result<IntegrityReport> {
        if (!file.isFile || !file.canRead()) {
            return Result.failure(EnvelopeError.EncryptedIntegrityFailed("file not readable"))
        }
        val length = file.length()
        if (length <= 0L) {
            return Result.failure(EnvelopeError.EncryptedIntegrityFailed("file empty"))
        }
        if (length > maxFileBytes) {
            return Result.failure(EnvelopeError.EnvelopeTooLarge(length, maxFileBytes))
        }

        val digest = MessageDigest.getInstance("SHA-256")
        return try {
            FileInputStream(file).use { raw ->
                DigestInputStream(raw, digest).use { hashed ->
                    val header = ReplayEnvelopeCodec
                        .readHeader(hashed, length, maxFileBytes)
                        .getOrElse { return Result.failure(it) }
                    authenticateAndValidate(
                        hashed = hashed,
                        digest = digest,
                        fileBytes = length,
                        header = header,
                        dek = dek,
                    )
                }
            }
        } catch (error: EnvelopeError) {
            Result.failure(error)
        } catch (error: Exception) {
            Result.failure(EnvelopeError.EncryptedIntegrityFailed(cause = error))
        }
    }

    private fun authenticateAndValidate(
        hashed: DigestInputStream,
        digest: MessageDigest,
        fileBytes: Long,
        header: StreamEnvelopeHeader,
        dek: ByteArray,
    ): Result<IntegrityReport> {
        val format = ReplayEnvelopeCodec.resolvePayloadFormat(header.header).getOrElse {
            return Result.failure(
                EnvelopeError.EncryptedIntegrityFailed(
                    it.message ?: "unsupported payload format",
                    it,
                ),
            )
        }

        val plaintextBudget = when (header.envelopeVersion) {
            ReplayEnvelopeV2.VERSION ->
                ReplayEnvelopeV2.maxPlaintextBytes(header.headerUtf8.size, maxFileBytes)
            else -> {
                val overhead = ReplayEnvelopeV1.envelopeOverheadBytes(header.headerUtf8.size)
                (maxFileBytes - overhead).coerceAtLeast(1L)
            }
        }.coerceAtLeast(1L)

        val contentNonce = try {
            ReplayBase64Url.decode(header.header.cipher.nonce)
        } catch (_: Exception) {
            return Result.failure(EnvelopeError.MalformedEnvelope("invalid content nonce"))
        }

        val bounded = BoundedInputStream(hashed, header.bodyBytes)
        val decrypted: InputStream = when (header.envelopeVersion) {
            ReplayEnvelopeV2.VERSION -> ChunkDecryptingInputStream(
                input = bounded,
                dek = dek,
                baseNonce = contentNonce,
                headerUtf8 = header.headerUtf8,
            )
            else -> {
                val cipher = Cipher.getInstance(ReplayEnvelopeV1.CIPHER_TRANSFORMATION).apply {
                    init(
                        Cipher.DECRYPT_MODE,
                        SecretKeySpec(dek, "AES"),
                        GCMParameterSpec(ReplayEnvelopeV1.TAG_BYTES * 8, contentNonce),
                    )
                    updateAAD(KeySlotAad.contentAad(header.headerUtf8, header.magic))
                }
                AesGcmDecryptingInputStream(bounded, cipher)
            }
        }

        var payloadReport: IntegrityReport? = null
        var payloadFailure: Throwable? = null
        var authFailed = false
        try {
            payloadReport = ReplayPayloadCodecs.forFormat(format)
                .validateStream(decrypted, plaintextBudget)
                .getOrThrow()
        } catch (error: Throwable) {
            if (isAuthFailure(error)) {
                authFailed = true
            } else {
                payloadFailure = error
            }
        } finally {
            try {
                // Drain remaining body so every V2 chunk (or V1 GCM tag) is authenticated
                // and the envelope SHA-256 covers the full file.
                drainToEof(decrypted)
            } catch (drainError: Throwable) {
                if (isAuthFailure(drainError) || !authFailed) {
                    authFailed = true
                }
            }
        }

        if (authFailed) {
            return Result.failure(EnvelopeError.InvalidKeyOrCorruptEnvelope())
        }

        if (hashed.read() != -1) {
            return Result.failure(EnvelopeError.EnvelopeTooLarge(fileBytes + 1, maxFileBytes))
        }

        if (payloadFailure != null) {
            return Result.failure(
                EnvelopeError.EncryptedIntegrityFailed(
                    payloadFailure.message ?: "inner payload invalid",
                    payloadFailure,
                ),
            )
        }

        val report = payloadReport
            ?: return Result.failure(EnvelopeError.EncryptedIntegrityFailed("inner payload invalid"))

        return Result.success(
            report.copy(
                fileBytes = fileBytes,
                fileSha256 = ReplaySha256.hex(digest.digest()),
            ),
        )
    }

    private fun isAuthFailure(error: Throwable): Boolean {
        var current: Throwable? = error
        while (current != null) {
            if (current is AuthFailedException) return true
            if (current is javax.crypto.AEADBadTagException) return true
            if (current is javax.crypto.BadPaddingException) return true
            if (current is javax.crypto.IllegalBlockSizeException) return true
            val message = current.message.orEmpty()
            if (message.contains("Tag mismatch", ignoreCase = true) ||
                message.contains("AES-GCM authentication failed", ignoreCase = true) ||
                message.contains("Input too short", ignoreCase = true)
            ) {
                return true
            }
            current = current.cause
        }
        return false
    }

    private fun unwrapPortable(
        streamHeader: StreamEnvelopeHeader,
        portableKey: ReplayPortableKey,
    ): Result<ByteArray> {
        val header = streamHeader.header
        val slot = header.keySlots.firstOrNull {
            it.type == ReplayEnvelopeV1.PORTABLE_SLOT_TYPE
        } ?: return Result.failure(EnvelopeError.NoSupportedKeySlot())

        val pak = portableKey.copyBytes()
        return try {
            val fileId = ReplayBase64Url.decode(header.fileId)
            val nonce = ReplayBase64Url.decode(slot.nonce)
            val wrapped = ReplayBase64Url.decode(slot.wrappedDek)
            val aad = KeySlotAad.dekWrapAad(fileId, slot.id, slot.type, streamHeader.magic)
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

    private fun unwrapLocal(
        streamHeader: StreamEnvelopeHeader,
        keyStore: AndroidLocalKeyStore,
    ): Result<ByteArray> {
        val header = streamHeader.header
        val slot = header.keySlots.firstOrNull {
            it.type == ReplayEnvelopeV1.LOCAL_SLOT_TYPE
        } ?: return Result.failure(EnvelopeError.PortableKeyRequired())

        val fileId = ReplayBase64Url.decode(header.fileId)
        val nonce = ReplayBase64Url.decode(slot.nonce)
        val wrapped = ReplayBase64Url.decode(slot.wrappedDek)
        val aad = KeySlotAad.dekWrapAad(fileId, slot.id, slot.type, streamHeader.magic)
        return keyStore.unwrapDek(
            wrappedDek = wrapped,
            nonce = nonce,
            aad = aad,
            keyAlias = slot.keyAlias ?: ReplayEnvelopeV1.LOCAL_KEY_ALIAS,
        )
    }

    private fun drainToEof(input: InputStream) {
        val sink = ByteArray(16 * 1024)
        while (true) {
            val n = input.read(sink)
            if (n < 0) return
        }
    }
}

package `fun`.abbas.replay.recorder.crypto

import `fun`.abbas.replay.recorder.api.RecorderError
import `fun`.abbas.replay.recorder.api.ReplayEncryptedOutput
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.writer.AtomicFileMoves
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Writes an already-encoded replay payload as an AES-GCM encrypted envelope.
 *
 * - [ReplayEnvelopeV2.VERSION] / ASRENC02: chunked AEAD (true streaming integrity).
 * - [ReplayEnvelopeV1.VERSION] / ASRENC01: single-blob GCM (legacy fixtures / compat).
 */
class ReplayEnvelopeWriter(
    private val maxFileBytes: Long,
    private val integrityChecker: ReplayEnvelopeIntegrityChecker =
        ReplayEnvelopeIntegrityChecker(maxFileBytes),
) {
    /**
     * Streams [stagedPayload] into the encrypted envelope without loading the whole file into memory.
     */
    fun write(
        stagedPayload: File,
        output: ReplayEncryptedOutput,
        session: PreparedEncryptionSession,
        dekForAuth: ByteArray? = null,
    ): Result<File> {
        val format = session.payloadFormat
        ReplayEnvelopeCodec.parseHeader(session.headerUtf8, expectedVersion = session.envelopeVersion)
            .mapCatching { header ->
                val headerFormat = ReplayEnvelopeCodec.resolvePayloadFormat(header).getOrThrow()
                if (headerFormat != format) {
                    error(
                        "Prepared encryption format ${format.wireName} does not match envelope header ${headerFormat.wireName}",
                    )
                }
            }
            .getOrElse { return Result.failure(it) }

        val plaintextBudget = session.maxPlaintextBytes(maxFileBytes)
        if (plaintextBudget <= 0L) {
            return Result.failure(EnvelopeError.EnvelopeTooLarge(session.envelopeOverheadBytes, maxFileBytes))
        }
        if (!stagedPayload.isFile) {
            return Result.failure(RecorderError.WriteFailed("Staged payload missing: ${stagedPayload.path}"))
        }
        val payloadSize = stagedPayload.length()
        if (payloadSize <= 0L) {
            return Result.failure(RecorderError.ValidationFailed("Encrypted payload is empty"))
        }
        if (payloadSize > plaintextBudget) {
            return Result.failure(
                RecorderError.LimitExceeded(
                    "Encoded replay size exceeds encrypted maxFileBytes budget",
                ),
            )
        }
        val validation = ReplayPayloadCodecs.forFormat(format).validateFile(stagedPayload, plaintextBudget)
        if (validation.isFailure) {
            return Result.failure(
                RecorderError.ValidationFailed(
                    validation.exceptionOrNull()?.message ?: "Encrypted payload validation failed",
                ),
            )
        }

        val projectedSize = session.projectedEnvelopeBytes(payloadSize)
        if (projectedSize > maxFileBytes) {
            return Result.failure(
                RecorderError.LimitExceeded("Encrypted envelope would exceed maxFileBytes"),
            )
        }

        val directory = output.directory
        if (!directory.exists() && !directory.mkdirs()) {
            return Result.failure(
                RecorderError.WriteFailed("Cannot create output directory"),
            )
        }

        val temp = output.tempFile
        val finalFile = output.finalFile
        if (temp.parentFile?.canonicalFile != finalFile.parentFile?.canonicalFile) {
            return Result.failure(
                RecorderError.WriteFailed("Temp and final replay files must share the same directory"),
            )
        }

        var dekBytes: ByteArray? = null
        return try {
            if (temp.exists() && !temp.delete()) {
                return Result.failure(RecorderError.WriteFailed("Cannot clear temp file"))
            }

            dekBytes = dekForAuth?.copyOf() ?: session.dek.copyBytes()
            FileInputStream(stagedPayload).use { input ->
                FileOutputStream(temp).use { stream ->
                    when (session.envelopeVersion) {
                        ReplayEnvelopeV2.VERSION -> writeV2(input, stream, session, dekBytes!!)
                        else -> writeV1(input, stream, session, dekBytes!!)
                    }
                    stream.flush()
                    stream.fd.sync()
                }
            }

            val authKey = dekBytes
            val tempCheck = integrityChecker.checkWithDek(temp, authKey)
            if (tempCheck.isFailure) {
                return Result.failure(
                    RecorderError.IntegrityFailed(
                        "Temp encrypted integrity check failed; temp retained",
                        tempCheck.exceptionOrNull(),
                    ),
                )
            }

            try {
                AtomicFileMoves.replace(temp, finalFile)
            } catch (error: Exception) {
                return Result.failure(
                    RecorderError.WriteFailed("Atomic replace failed; temp retained", error),
                )
            }

            val finalCheck = integrityChecker.checkWithDek(finalFile, authKey)
            if (finalCheck.isFailure) {
                return Result.failure(
                    RecorderError.IntegrityFailed(
                        "Final encrypted revalidation failed",
                        finalCheck.exceptionOrNull(),
                    ),
                )
            }

            Result.success(finalFile)
        } catch (error: EnvelopeError) {
            Result.failure(error)
        } catch (error: Exception) {
            Result.failure(EnvelopeError.EncryptionFailed(cause = error))
        } finally {
            ReplaySecret.wipe(dekBytes)
        }
    }

    private fun writeV2(
        input: FileInputStream,
        stream: FileOutputStream,
        session: PreparedEncryptionSession,
        dek: ByteArray,
    ) {
        ReplayEnvelopeCodec.writePrefixAndHeader(stream, session.headerUtf8, session.magic)
        val buffer = ByteArray(ReplayEnvelopeV2.CHUNK_BYTES)
        var sequence = 0L
        while (true) {
            val count = input.read(buffer)
            if (count <= 0) break
            ReplayEnvelopeV2Crypto.writeChunk(
                out = stream,
                plaintext = buffer,
                count = count,
                baseNonce = session.contentNonce,
                headerUtf8 = session.headerUtf8,
                sequence = sequence++,
                dek = dek,
            )
        }
    }

    private fun writeV1(
        input: FileInputStream,
        stream: FileOutputStream,
        session: PreparedEncryptionSession,
        dek: ByteArray,
    ) {
        val key = SecretKeySpec(dek, "AES")
        val cipher = Cipher.getInstance(ReplayEnvelopeV1.CIPHER_TRANSFORMATION)
        cipher.init(
            Cipher.ENCRYPT_MODE,
            key,
            GCMParameterSpec(ReplayEnvelopeV1.TAG_BYTES * 8, session.contentNonce),
        )
        cipher.updateAAD(session.contentAad)

        ReplayEnvelopeCodec.writePrefixAndHeader(stream, session.headerUtf8, session.magic)
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count <= 0) break
            val part = cipher.update(buffer, 0, count)
            if (part != null && part.isNotEmpty()) {
                stream.write(part)
            }
        }
        stream.write(cipher.doFinal())
    }

    /** Test / small-payload helper that still streams through a temp file path. */
    fun write(
        payload: ByteArray,
        output: ReplayEncryptedOutput,
        session: PreparedEncryptionSession,
        dekForAuth: ByteArray? = null,
    ): Result<File> {
        if (payload.isEmpty()) {
            return Result.failure(RecorderError.ValidationFailed("Encrypted payload is empty"))
        }
        val staging = File(
            output.directory,
            "_payload${ReplayStagingNames.PAYLOAD_SUFFIX}",
        )
        var result: Result<File> = Result.failure(
            RecorderError.WriteFailed("Encrypted payload write did not run"),
        )
        try {
            if (!output.directory.exists() && !output.directory.mkdirs()) {
                result = Result.failure(RecorderError.WriteFailed("Cannot create output directory"))
            } else {
                staging.writeBytes(payload)
                result = write(
                    stagedPayload = staging,
                    output = output,
                    session = session,
                    dekForAuth = dekForAuth,
                )
            }
        } catch (error: Exception) {
            result = Result.failure(EnvelopeError.EncryptionFailed(cause = error))
        } finally {
            val cleanup = PlaintextStagedCleanup.deleteOrFail(staging)
            if (cleanup.isFailure) {
                val deleteError = cleanup.exceptionOrNull()
                    ?: RecorderError.IntegrityFailed("Cannot delete plaintext staged replay")
                result = result.fold(
                    onSuccess = {
                        Result.failure(
                            deleteError as? Exception
                                ?: RecorderError.IntegrityFailed(
                                    deleteError.message ?: "Cannot delete plaintext staged replay",
                                    deleteError,
                                ),
                        )
                    },
                    onFailure = { primary ->
                        primary.addSuppressed(deleteError)
                        Result.failure(primary)
                    },
                )
            }
        }
        return result
    }

    /** Plaintext [ReplayOutput] path must not call this writer. */
    @Suppress("UNUSED_PARAMETER")
    fun rejectPlaintext(output: ReplayOutput): Result<File> =
        Result.failure(EnvelopeError.PlaintextOutputForbidden())
}

/**
 * Deletes a plaintext staged payload. Missing file is success; failed delete is IntegrityFailed.
 */
object PlaintextStagedCleanup {
    fun deleteOrFail(staged: File): Result<Unit> {
        if (!staged.exists()) return Result.success(Unit)
        return if (staged.delete()) {
            Result.success(Unit)
        } else {
            Result.failure(
                RecorderError.IntegrityFailed(
                    "Cannot delete plaintext staged replay: ${staged.absolutePath}",
                ),
            )
        }
    }
}

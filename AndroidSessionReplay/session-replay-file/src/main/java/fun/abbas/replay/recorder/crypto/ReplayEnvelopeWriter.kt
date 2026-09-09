package `fun`.abbas.replay.recorder.crypto

import `fun`.abbas.replay.recorder.api.RecorderError
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.writer.AtomicFileMoves
import `fun`.abbas.replay.recorder.writer.ReplayJson
import `fun`.abbas.replay.recorder.writer.ReplayWriterValidator
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import java.io.File
import java.io.FileOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Writes Replay Format v1 JSON as an encrypted envelope. Disk never receives plaintext JSON.
 */
class ReplayEnvelopeWriter(
    private val maxFileBytes: Long,
    private val integrityChecker: ReplayEnvelopeIntegrityChecker =
        ReplayEnvelopeIntegrityChecker(maxFileBytes),
) {
    fun write(
        document: ReplayDocument,
        output: EncryptedReplayOutput,
        session: PreparedEncryptionSession,
        dekForAuth: ByteArray? = null,
    ): Result<File> {
        val plaintextBudget = maxFileBytes - session.envelopeOverheadBytes
        if (plaintextBudget <= 0L) {
            return Result.failure(EnvelopeError.EnvelopeTooLarge(session.envelopeOverheadBytes, maxFileBytes))
        }
        val validationError = ReplayWriterValidator.validate(document, plaintextBudget)
        if (validationError != null) {
            return Result.failure(RecorderError.ValidationFailed(validationError))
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

        var plaintext: ByteArray? = null
        var dekBytes: ByteArray? = null
        return try {
            if (temp.exists() && !temp.delete()) {
                return Result.failure(RecorderError.WriteFailed("Cannot clear temp file"))
            }

            val json = ReplayJson.format.encodeToString(ReplayDocument.serializer(), document)
            plaintext = json.toByteArray(Charsets.UTF_8)
            if (plaintext.size.toLong() > plaintextBudget) {
                return Result.failure(
                    RecorderError.LimitExceeded(
                        "Encoded replay size exceeds encrypted maxFileBytes budget",
                    ),
                )
            }

            val projectedSize = session.envelopeOverheadBytes + plaintext.size.toLong()
            if (projectedSize > maxFileBytes) {
                return Result.failure(
                    RecorderError.LimitExceeded("Encrypted envelope would exceed maxFileBytes"),
                )
            }

            dekBytes = dekForAuth?.copyOf() ?: session.dek.copyBytes()
            val key = SecretKeySpec(dekBytes, "AES")
            val cipher = Cipher.getInstance(ReplayEnvelopeV1.CIPHER_TRANSFORMATION)
            cipher.init(
                Cipher.ENCRYPT_MODE,
                key,
                GCMParameterSpec(ReplayEnvelopeV1.TAG_BYTES * 8, session.contentNonce),
            )
            cipher.updateAAD(session.contentAad)

            FileOutputStream(temp).use { stream ->
                ReplayEnvelopeCodec.writePrefixAndHeader(stream, session.headerUtf8)
                // Manual GCM update/doFinal — CipherOutputStream closes the underlying stream.
                val plain = plaintext
                var offset = 0
                val chunk = 16 * 1024
                while (offset < plain.size) {
                    val len = minOf(chunk, plain.size - offset)
                    val part = cipher.update(plain, offset, len)
                    if (part != null && part.isNotEmpty()) {
                        stream.write(part)
                    }
                    offset += len
                }
                stream.write(cipher.doFinal())
                stream.flush()
                stream.fd.sync()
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
            ReplaySecret.wipe(plaintext)
            ReplaySecret.wipe(dekBytes)
        }
    }

    /** Plaintext [ReplayOutput] path must not call this writer. */
    @Suppress("UNUSED_PARAMETER")
    fun rejectPlaintext(output: ReplayOutput): Result<File> =
        Result.failure(EnvelopeError.PlaintextOutputForbidden())
}

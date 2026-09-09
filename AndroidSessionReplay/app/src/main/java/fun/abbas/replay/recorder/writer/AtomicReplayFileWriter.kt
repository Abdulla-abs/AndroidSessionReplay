package `fun`.abbas.replay.recorder.writer

import `fun`.abbas.replay.recorder.api.RecorderError
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Validates then writes a complete document to a temp file, revalidates on disk,
 * atomically replaces the final `.replay`, and revalidates the final file.
 *
 * On rename/move failure the temp file is retained and the previous final file (if any) is left untouched.
 * On integrity failure after writing the temp file, the temp is retained and any existing final is unchanged.
 */
class AtomicReplayFileWriter(
    private val maxFileBytes: Long,
    private val integrityChecker: ReplayFileIntegrityChecker = ReplayFileIntegrityChecker(maxFileBytes),
) {
    fun write(document: ReplayDocument, output: ReplayOutput): Result<File> {
        val validationError = ReplayWriterValidator.validate(document, maxFileBytes)
        if (validationError != null) {
            return Result.failure(RecorderError.ValidationFailed(validationError))
        }

        val directory = output.directory
        if (!directory.exists() && !directory.mkdirs()) {
            return Result.failure(
                RecorderError.WriteFailed("Cannot create output directory: ${directory.absolutePath}"),
            )
        }

        val temp = output.tempFile
        val finalFile = output.finalFile
        if (temp.parentFile?.canonicalFile != finalFile.parentFile?.canonicalFile) {
            return Result.failure(
                RecorderError.WriteFailed("Temp and final replay files must share the same directory"),
            )
        }

        return try {
            if (temp.exists() && !temp.delete()) {
                return Result.failure(RecorderError.WriteFailed("Cannot clear temp file: ${temp.absolutePath}"))
            }

            val json = ReplayJson.format.encodeToString(ReplayDocument.serializer(), document)
            val bytes = json.toByteArray(Charsets.UTF_8)
            if (bytes.size.toLong() > maxFileBytes) {
                return Result.failure(
                    RecorderError.LimitExceeded(
                        "Encoded replay size ${bytes.size} exceeds maxFileBytes=$maxFileBytes",
                    ),
                )
            }

            FileOutputStream(temp).use { stream ->
                stream.write(bytes)
                stream.flush()
                stream.fd.sync()
            }

            val tempCheck = integrityChecker.check(temp)
            if (tempCheck.isFailure) {
                val reason = tempCheck.exceptionOrNull()?.message ?: "temp integrity check failed"
                return Result.failure(
                    RecorderError.IntegrityFailed(
                        "Temp file integrity check failed; temp retained at ${temp.name}: $reason",
                        tempCheck.exceptionOrNull(),
                    ),
                )
            }

            try {
                Files.move(
                    temp.toPath(),
                    finalFile.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (error: AtomicMoveNotSupportedException) {
                return Result.failure(
                    RecorderError.WriteFailed(
                        "Atomic move unsupported; temp retained at ${temp.absolutePath}",
                        error,
                    ),
                )
            } catch (error: Exception) {
                return Result.failure(
                    RecorderError.WriteFailed(
                        "Atomic replace failed; temp retained at ${temp.absolutePath}",
                        error,
                    ),
                )
            }

            val finalCheck = integrityChecker.check(finalFile)
            if (finalCheck.isFailure) {
                val reason = finalCheck.exceptionOrNull()?.message ?: "final integrity check failed"
                return Result.failure(
                    RecorderError.IntegrityFailed(
                        "Final file revalidation failed: $reason",
                        finalCheck.exceptionOrNull(),
                    ),
                )
            }

            Result.success(finalFile)
        } catch (error: Exception) {
            Result.failure(RecorderError.WriteFailed("Failed to write replay file", error))
        }
    }
}

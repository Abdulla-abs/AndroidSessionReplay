package `fun`.abbas.replay.recorder.writer

import `fun`.abbas.replay.recorder.api.RecorderError
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import java.io.File
import java.io.FileOutputStream

/**
 * Validates then writes a complete document to a temp file, revalidates on disk,
 * atomically replaces the final replay file, and revalidates the final file.
 *
 * On rename/move failure the temp file is retained and the previous final file (if any) is left untouched.
 * On integrity failure after writing the temp file, the temp is retained and any existing final is unchanged.
 */
class AtomicReplayFileWriter(
    private val maxFileBytes: Long,
    private val integrityChecker: ReplayFileIntegrityChecker = ReplayFileIntegrityChecker(maxFileBytes),
    private val protoIntegrityChecker: ProtoReplayIntegrityChecker = ProtoReplayIntegrityChecker(maxFileBytes),
) {
    fun write(document: ReplayDocument, output: ReplayOutput): Result<File> {
        require(!output.isProtobuf) { "AtomicReplayFileWriter.write() is JSON-only" }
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

            promoteValidatedTemp(temp, output.finalFile, protobuf = false)
        } catch (error: Exception) {
            Result.failure(RecorderError.WriteFailed("Failed to write replay file", error))
        }
    }

    /**
     * Promotes an already-written staged file through integrity + atomic replace.
     * When [staged] is already [ReplayOutput.tempFile], no byte copy is performed.
     */
    fun promoteStaged(staged: File, output: ReplayOutput): Result<File> {
        val directory = output.directory
        if (!directory.exists() && !directory.mkdirs()) {
            return Result.failure(
                RecorderError.WriteFailed("Cannot create output directory: ${directory.absolutePath}"),
            )
        }
        if (!staged.isFile || staged.length() <= 0L) {
            return Result.failure(RecorderError.WriteFailed("Staged replay missing or empty"))
        }
        if (staged.length() > maxFileBytes) {
            return Result.failure(
                RecorderError.LimitExceeded(
                    "Staged replay size ${staged.length()} exceeds maxFileBytes=$maxFileBytes",
                ),
            )
        }

        val temp = output.tempFile
        val finalFile = output.finalFile
        return try {
            if (staged.parentFile?.canonicalFile != finalFile.parentFile?.canonicalFile) {
                return Result.failure(
                    RecorderError.WriteFailed(
                        "Staged file must share the final file directory for zero-copy promote",
                    ),
                )
            }
            if (staged.canonicalFile != temp.canonicalFile) {
                if (temp.exists() && !temp.delete()) {
                    return Result.failure(RecorderError.WriteFailed("Cannot clear temp file: ${temp.absolutePath}"))
                }
                AtomicFileMoves.replace(staged, temp)
            }
            promoteValidatedTemp(temp, finalFile, protobuf = output.isProtobuf, visual = output.isVisual)
        } catch (error: Exception) {
            Result.failure(RecorderError.WriteFailed("Failed to promote staged replay file", error))
        }
    }

    /** @deprecated Use [promoteStaged]. */
    fun promoteStagedJson(staged: File, output: ReplayOutput): Result<File> = promoteStaged(staged, output)

    private fun promoteValidatedTemp(temp: File, finalFile: File, protobuf: Boolean, visual: Boolean = false): Result<File> {
        if (temp.parentFile?.canonicalFile != finalFile.parentFile?.canonicalFile) {
            return Result.failure(
                RecorderError.WriteFailed("Temp and final replay files must share the same directory"),
            )
        }

        val tempCheck = if (visual) {
            `fun`.abbas.replay.recorder.sink.VisualStreamIntegrity.check(temp,maxFileBytes)
        } else if (protobuf) {
            protoIntegrityChecker.check(temp)
        } else {
            integrityChecker.check(temp)
        }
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
            AtomicFileMoves.replace(temp, finalFile)
        } catch (error: Exception) {
            return Result.failure(
                RecorderError.WriteFailed(
                    "Atomic replace failed; temp retained at ${temp.absolutePath}",
                    error,
                ),
            )
        }

        val finalCheck = if (visual) {
            `fun`.abbas.replay.recorder.sink.VisualStreamIntegrity.check(finalFile,maxFileBytes)
        } else if (protobuf) {
            protoIntegrityChecker.check(finalFile)
        } else {
            integrityChecker.check(finalFile)
        }
        if (finalCheck.isFailure) {
            val reason = finalCheck.exceptionOrNull()?.message ?: "final integrity check failed"
            return Result.failure(
                RecorderError.IntegrityFailed(
                    "Final file revalidation failed: $reason",
                    finalCheck.exceptionOrNull(),
                ),
            )
        }

        return Result.success(finalFile)
    }
}

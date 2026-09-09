package `fun`.abbas.replay.recorder.crypto

import java.io.File
import java.io.FileInputStream

/** Length-checked file reads that reject growth past [maxFileBytes]. */
object BoundedFileReads {
    fun readAll(file: File, maxFileBytes: Long): Result<ByteArray> {
        if (!file.exists() || !file.isFile || !file.canRead()) {
            return Result.failure(EnvelopeError.EncryptedIntegrityFailed("file not readable"))
        }
        val length = file.length()
        if (length <= 0L) {
            return Result.failure(EnvelopeError.EncryptedIntegrityFailed("file empty"))
        }
        if (length > maxFileBytes || length > Int.MAX_VALUE.toLong()) {
            return Result.failure(EnvelopeError.EnvelopeTooLarge(length, maxFileBytes))
        }
        val expected = length.toInt()
        return try {
            FileInputStream(file).use { input ->
                val bytes = ByteArray(expected)
                var offset = 0
                while (offset < expected) {
                    val read = input.read(bytes, offset, expected - offset)
                    if (read < 0) {
                        return Result.failure(
                            EnvelopeError.EncryptedIntegrityFailed("file truncated during read"),
                        )
                    }
                    offset += read
                }
                // Reject files that grew past the pre-checked length / budget.
                if (input.read() != -1) {
                    return Result.failure(
                        EnvelopeError.EnvelopeTooLarge(length + 1, maxFileBytes),
                    )
                }
                Result.success(bytes)
            }
        } catch (error: EnvelopeError) {
            Result.failure(error)
        } catch (error: Exception) {
            Result.failure(EnvelopeError.EncryptedIntegrityFailed(cause = error))
        }
    }
}

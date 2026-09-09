package `fun`.abbas.replay.recorder.writer

import `fun`.abbas.replay.recorder.api.RecorderError
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/**
 * File-level integrity check shared by normal writes and pending recovery.
 * File SHA-256 is reported for logs/upload metadata and is not written into Replay JSON.
 */
class ReplayFileIntegrityChecker(
    private val maxFileBytes: Long,
) {
    fun check(file: File): Result<IntegrityReport> {
        if (!file.exists() || !file.isFile) {
            return Result.failure(
                RecorderError.IntegrityFailed("file missing or not a regular file: ${file.name}"),
            )
        }
        if (!file.canRead()) {
            return Result.failure(
                RecorderError.IntegrityFailed("file not readable: ${file.name}"),
            )
        }
        val length = file.length()
        if (length <= 0L) {
            return Result.failure(
                RecorderError.IntegrityFailed("file is empty: ${file.name}"),
            )
        }
        if (length > maxFileBytes) {
            return Result.failure(
                RecorderError.IntegrityFailed(
                    "file exceeds maxFileBytes=$maxFileBytes: ${file.name}",
                ),
            )
        }

        val bytes = try {
            file.readBytes()
        } catch (error: Exception) {
            return Result.failure(
                RecorderError.IntegrityFailed("failed to read file: ${file.name}", error),
            )
        }
        if (bytes.size.toLong() > maxFileBytes) {
            return Result.failure(
                RecorderError.IntegrityFailed(
                    "file exceeds maxFileBytes=$maxFileBytes: ${file.name}",
                ),
            )
        }

        val text = try {
            decodeUtf8Strict(bytes)
        } catch (error: Exception) {
            return Result.failure(
                RecorderError.IntegrityFailed("file is not valid UTF-8: ${file.name}", error),
            )
        }

        val document = try {
            ReplayJson.format.decodeFromString(ReplayDocument.serializer(), text)
        } catch (error: Exception) {
            return Result.failure(
                RecorderError.IntegrityFailed("file is not valid Replay JSON: ${file.name}", error),
            )
        }

        val structureError = ReplayWriterValidator.validate(document, maxFileBytes)
        if (structureError != null) {
            return Result.failure(
                RecorderError.IntegrityFailed("Replay structure invalid: $structureError"),
            )
        }

        return Result.success(
            IntegrityReport(
                fileBytes = bytes.size.toLong(),
                fileSha256 = ReplaySha256.hex(bytes),
                frameCount = document.frames.size,
                eventCount = document.events.size,
                resourceCount = document.resources.size,
            ),
        )
    }

    companion object {
        fun decodeUtf8Strict(bytes: ByteArray): String {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            return decoder.decode(ByteBuffer.wrap(bytes)).toString()
        }
    }
}

data class IntegrityReport(
    val fileBytes: Long,
    val fileSha256: String,
    val frameCount: Int,
    val eventCount: Int,
    val resourceCount: Int,
)

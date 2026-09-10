package `fun`.abbas.replay.recorder.writer

import `fun`.abbas.replay.protocol.ProtoChunkReader
import `fun`.abbas.replay.protocol.v1.ChunkType
import java.io.File
import java.io.FileInputStream

/**
 * Validates a finished `.replay.pb` (ASRP) file: magic/header, CRC, footer, and at least one Full Snapshot.
 */
class ProtoReplayIntegrityChecker(
    val maxFileBytes: Long,
) {
    fun check(file: File): Result<IntegrityReport> {
        if (!file.isFile) {
            return Result.failure(IllegalArgumentException("not a file: ${file.path}"))
        }
        if (file.length() <= 0L) {
            return Result.failure(IllegalArgumentException("empty protobuf replay"))
        }
        if (file.length() > maxFileBytes) {
            return Result.failure(
                IllegalArgumentException("file size ${file.length()} exceeds maxFileBytes=$maxFileBytes"),
            )
        }
        return try {
            FileInputStream(file).use { input ->
                ProtoChunkReader(input).use { reader ->
                    val container = reader.readAll()
                    val footer = container.footer ?: run {
                        return Result.failure(IllegalArgumentException("missing ASRP footer"))
                    }
                    val fullSnapshotCount = container.chunks.count { it.type == ChunkType.FULL_SNAPSHOT }
                    val hasFull = fullSnapshotCount > 0
                    if (!hasFull) {
                        return Result.failure(IllegalArgumentException("no Full Snapshot chunk"))
                    }
                    Result.success(
                        IntegrityReport(
                            fileBytes = file.length(),
                            fileSha256 = footer.sha256.toByteArray()
                                .joinToString("") { byte -> "%02x".format(byte) },
                            frameCount = container.chunks.count {
                                it.type == ChunkType.FULL_SNAPSHOT ||
                                    it.type == ChunkType.DIFF_FRAME ||
                                    it.type == ChunkType.SCREENSHOT_FRAME
                            },
                            eventCount = container.chunks.count { it.type == ChunkType.EVENT },
                            resourceCount = container.chunks.count { it.type == ChunkType.RESOURCE },
                            fullSnapshotCount = fullSnapshotCount,
                            durationMs = footer.durationMs,
                        ),
                    )
                }
            }
        } catch (error: Exception) {
            Result.failure(error)
        }
    }
}

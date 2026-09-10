package `fun`.abbas.replay.recorder.writer

import java.io.File

/**
 * File-level integrity check shared by normal writes and pending recovery.
 * File SHA-256 is reported for logs/upload metadata and is not written into Replay JSON.
 *
 * Production path uses [StreamingReplayIntegrityChecker] to avoid a full-document decode peak.
 * Prefer [FullReplayIntegrityChecker] only for tests, debugging, or tools that need ReplayDocument.
 */
class ReplayFileIntegrityChecker(
    val maxFileBytes: Long,
) {
    private val streaming = StreamingReplayIntegrityChecker(maxFileBytes)

    fun check(file: File): Result<IntegrityReport> = streaming.check(file)

    companion object {
        fun decodeUtf8Strict(bytes: ByteArray): String =
            FullReplayIntegrityChecker.decodeUtf8Strict(bytes)
    }
}

data class IntegrityReport(
    val fileBytes: Long,
    val fileSha256: String,
    val frameCount: Int,
    val eventCount: Int,
    val resourceCount: Int,
    val fullSnapshotCount: Int = 0,
    val durationMs: Long? = null,
)

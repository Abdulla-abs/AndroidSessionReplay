package `fun`.abbas.replay.recorder.api

import `fun`.abbas.replay.recorder.crypto.ReplayFileNames
import java.io.File

/**
 * Where the final plaintext `.replay` file should be written.
 * Prefer [fun.abbas.replay.recorder.crypto.EncryptedReplayOutput] for production.
 * A temporary sibling file is used until validation succeeds.
 */
data class ReplayOutput(
    val directory: File,
    val fileName: String = "session.replay",
) {
    init {
        ReplayFileNames.requirePlaintextFileName(fileName)
    }

    val finalFile: File get() = File(directory, fileName)
    val tempFile: File get() = File(directory, "$fileName.tmp")
}

package `fun`.abbas.replay.recorder.api

import java.io.File

/**
 * Where the final plaintext replay file should be written.
 * Prefer [fun.abbas.replay.recorder.crypto.EncryptedReplayOutput] for production (JSON inner).
 * A temporary sibling file is used until validation succeeds.
 *
 * Supported names: `*.replay` (JSON v1) or `*.replay.pb` (Protobuf v1).
 */
data class ReplayOutput(
    val directory: File,
    val fileName: String = "session.replay",
) {
    init {
        require(fileName.isNotBlank()) { "fileName must not be blank" }
        require(fileName.endsWith(".replay") || fileName.endsWith(".replay.pb")) {
            "fileName must end with .replay or .replay.pb"
        }
        require(!fileName.contains('/') && !fileName.contains('\\')) {
            "fileName must not contain path separators"
        }
        require(fileName != "." && fileName != "..") { "fileName must not be . or .." }
        require(!fileName.contains("..")) { "fileName must not contain .." }
    }

    val isProtobuf: Boolean get() = fileName.endsWith(".replay.pb")

    val finalFile: File get() = File(directory, fileName)
    val tempFile: File get() = File(directory, "$fileName.tmp")
}

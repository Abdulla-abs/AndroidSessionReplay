package `fun`.abbas.replay.recorder.api

import java.io.File

/**
 * Where the final plaintext `.replay` file should be written.
 * Encrypted output is not supported by the API 19 legacy artifact
 * ([ReplayError.Code.Unsupported] via [SessionReplay.startEncrypted]).
 * A temporary sibling file is used until validation succeeds.
 */
data class ReplayOutput(
    val directory: File,
    val fileName: String = "session.replay",
) {
    init {
        require(fileName.isNotBlank()) { "fileName must not be blank" }
        require(fileName.endsWith(".replay")) { "fileName must end with .replay" }
        require(!fileName.contains('/') && !fileName.contains('\\')) {
            "fileName must not contain path separators"
        }
        require(fileName != "." && fileName != "..") { "fileName must not be . or .." }
        require(!fileName.contains("..")) { "fileName must not contain .." }
    }

    val finalFile: File get() = File(directory, fileName)
    val tempFile: File get() = File(directory, "$fileName.tmp")
}

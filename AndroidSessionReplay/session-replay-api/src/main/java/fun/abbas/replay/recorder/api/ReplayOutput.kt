package `fun`.abbas.replay.recorder.api

import java.io.File

/**
 * Where the final plaintext replay file should be written.
 * Prefer [fun.abbas.replay.recorder.crypto.EncryptedReplayOutput] for production
 * (JSON or Protobuf inner payload, declared in the envelope header).
 * A temporary sibling file is used until validation succeeds.
 *
 * Supported names: `*.replay` (JSON v1), `*.replay.pb` (Protobuf v1),
 * or `*.replay.vsc` (experimental VSC2).
 */
data class ReplayOutput(
    val directory: File,
    val fileName: String = "session.replay",
    /**
     * Sibling staging name suffix.
     * Plaintext promote uses [DEFAULT_STAGING_SUFFIX] (`.tmp`).
     * Encrypted recording uses [PAYLOAD_STAGE_SUFFIX] so pending recovery never
     * treats plaintext payload as a publishable `.replay.tmp` / `.replay.pb.tmp`.
     */
    val stagingSuffix: String = DEFAULT_STAGING_SUFFIX,
) {
    init {
        require(fileName.isNotBlank()) { "fileName must not be blank" }
        require(fileName.endsWith(".replay") || fileName.endsWith(".replay.pb") || fileName.endsWith(".replay.vsc")) {
            "fileName must end with .replay or .replay.pb"
        }
        require(!fileName.contains('/') && !fileName.contains('\\')) {
            "fileName must not contain path separators"
        }
        require(fileName != "." && fileName != "..") { "fileName must not be . or .." }
        require(!fileName.contains("..")) { "fileName must not contain .." }
        require(stagingSuffix == DEFAULT_STAGING_SUFFIX || stagingSuffix == PAYLOAD_STAGE_SUFFIX) {
            "stagingSuffix must be .tmp or .payload.tmp"
        }
    }

    val isProtobuf: Boolean get() = fileName.endsWith(".replay.pb")
    val isVisual: Boolean get() = fileName.endsWith(".replay.vsc")

    val finalFile: File get() = File(directory, fileName)
    val tempFile: File get() = File(directory, "$fileName$stagingSuffix")

    companion object {
        const val DEFAULT_STAGING_SUFFIX = ".tmp"
        /** Encrypted-recording plaintext staging; must match [fun.abbas.replay.recorder.crypto.ReplayStagingNames.PAYLOAD_SUFFIX]. */
        const val PAYLOAD_STAGE_SUFFIX = ".payload.tmp"
    }
}

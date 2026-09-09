package `fun`.abbas.replay.recorder.crypto

import android.content.Context
import java.io.File

/**
 * Encrypted recording destination. Production path should use [defaultAppPrivateDirectory].
 */
data class EncryptedReplayOutput(
    val directory: File,
    val fileName: String = "session.replay.enc",
    val portableKeyProvider: ReplayPortableKeyProvider,
    val enableLocalRecoverySlot: Boolean = true,
) {
    init {
        ReplayFileNames.requireEncryptedFileName(fileName)
    }

    val finalFile: File get() = File(directory, fileName)
    val tempFile: File get() = File(directory, "$fileName.tmp")

    companion object {
        fun defaultAppPrivateDirectory(context: Context): File =
            File(context.noBackupFilesDir, "replays")

        fun appFilesDirectory(context: Context): File =
            File(context.filesDir, "replays")
    }
}

object ReplayFileNames {
    fun requireEncryptedFileName(fileName: String) {
        require(fileName.isNotBlank()) { "fileName must not be blank" }
        require(fileName.endsWith(ReplayEnvelopeV1.ENC_EXTENSION)) {
            "fileName must end with ${ReplayEnvelopeV1.ENC_EXTENSION}"
        }
        require(!fileName.contains('/') && !fileName.contains('\\')) {
            "fileName must not contain path separators"
        }
        require(fileName != "." && fileName != "..") { "fileName must not be . or .." }
        require(!fileName.contains("..")) { "fileName must not contain .." }
    }

    fun requirePlaintextFileName(fileName: String) {
        require(fileName.isNotBlank()) { "fileName must not be blank" }
        require(fileName.endsWith(".replay")) { "fileName must end with .replay" }
        require(!fileName.contains('/') && !fileName.contains('\\')) {
            "fileName must not contain path separators"
        }
        require(fileName != "." && fileName != "..") { "fileName must not be . or .." }
        require(!fileName.contains("..")) { "fileName must not contain .." }
    }

    fun isAppPrivateStorage(context: Context, directory: File): Boolean {
        val canonical = runCatching { directory.canonicalFile }.getOrElse { return false }
        val noBackup = runCatching { context.noBackupFilesDir.canonicalFile }.getOrNull()
        val files = runCatching { context.filesDir.canonicalFile }.getOrNull()
        return (noBackup != null && canonical.path.startsWith(noBackup.path)) ||
            (files != null && canonical.path.startsWith(files.path))
    }
}

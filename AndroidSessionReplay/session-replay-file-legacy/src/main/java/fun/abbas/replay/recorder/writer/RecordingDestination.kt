package `fun`.abbas.replay.recorder.writer

import `fun`.abbas.replay.recorder.api.ReplayOutput
import java.io.File

/** Internal recording destination used by the API 19 legacy recorder (plaintext only). */
sealed class RecordingDestination {
    abstract val directory: File
    abstract val finalFile: File
    abstract val tempFile: File

    data class Plaintext(
        val output: ReplayOutput,
    ) : RecordingDestination() {
        override val directory: File get() = output.directory
        override val finalFile: File get() = output.finalFile
        override val tempFile: File get() = output.tempFile
    }

    fun jsonBudgetMaxFileBytes(configuredMaxFileBytes: Long): Long = configuredMaxFileBytes

    /** No-op on plaintext destinations (secrets exist only on the encrypted modern path). */
    fun destroySecrets() = Unit
}

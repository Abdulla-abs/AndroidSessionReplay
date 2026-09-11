package `fun`.abbas.replay.recorder.crypto

import java.io.File

/** Internal recording destination used by [fun.abbas.replay.recorder.DefaultReplayRecorder]. */
sealed class RecordingDestination {
    abstract val directory: File
    abstract val finalFile: File
    abstract val tempFile: File

    data class Plaintext(
        val output: `fun`.abbas.replay.recorder.api.ReplayOutput,
    ) : RecordingDestination() {
        override val directory: File get() = output.directory
        override val finalFile: File get() = output.finalFile
        override val tempFile: File get() = output.tempFile
    }

    data class Encrypted(
        val output: `fun`.abbas.replay.recorder.api.ReplayEncryptedOutput,
        val session: PreparedEncryptionSession,
        val isAppPrivateStorage: Boolean?,
    ) : RecordingDestination() {
        override val directory: File get() = output.directory
        override val finalFile: File get() = output.finalFile
        override val tempFile: File get() = output.tempFile
    }

    fun jsonBudgetMaxFileBytes(configuredMaxFileBytes: Long): Long =
        when (this) {
            is Plaintext -> configuredMaxFileBytes
            is Encrypted -> {
                val budget = session.maxPlaintextBytes(configuredMaxFileBytes)
                require(budget > 0L) { "envelope overhead exceeds maxFileBytes" }
                budget
            }
        }

    fun destroySecrets() {
        if (this is Encrypted) {
            session.destroy()
        }
    }
}

fun mapEnvelopeError(error: Throwable): Exception =
    when (error) {
        is EnvelopeError.EncryptionFailed ->
            `fun`.abbas.replay.recorder.api.RecorderError.EncryptionFailed(cause = error)
        is EnvelopeError.EncryptedIntegrityFailed ->
            `fun`.abbas.replay.recorder.api.RecorderError.EncryptedIntegrityFailed(cause = error)
        is EnvelopeError.InvalidKeyOrCorruptEnvelope ->
            `fun`.abbas.replay.recorder.api.RecorderError.InvalidKeyOrCorruptEnvelope()
        is EnvelopeError.PortableKeyRequired ->
            `fun`.abbas.replay.recorder.api.RecorderError.PortableKeyRequired()
        is EnvelopeError.KeyStoreUnavailable ->
            `fun`.abbas.replay.recorder.api.RecorderError.EncryptionFailed(error.message ?: "Keystore unavailable", error)
        is EnvelopeError ->
            `fun`.abbas.replay.recorder.api.RecorderError.EncryptionFailed(error.message ?: "envelope error", error)
        else ->
            `fun`.abbas.replay.recorder.api.RecorderError.WriteFailed(error.message ?: "write failed", error)
    }

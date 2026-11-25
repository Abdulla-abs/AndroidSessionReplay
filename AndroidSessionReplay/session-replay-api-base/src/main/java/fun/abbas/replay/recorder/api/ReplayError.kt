package `fun`.abbas.replay.recorder.api

/**
 * Java-friendly structured error for the historical `SessionReplay` facade.
 * Prefer this over Kotlin [Result] at the public boundary.
 */
data class ReplayError(
    val code: Code,
    val message: String,
    val cause: Throwable? = null,
) {
    enum class Code {
        NotInitialized,
        InvalidState,
        NoActivity,
        MainThreadForbidden,
        StartFailed,
        StopFailed,
        Storage,
        Encryption,
        Unsupported,
        Unknown,
    }

    companion object {
        @JvmStatic
        fun from(throwable: Throwable): ReplayError {
            val code = when (throwable) {
                is RecorderError.InvalidState,
                is RecorderError.AlreadyStarted,
                is RecorderError.NotRecording,
                -> Code.InvalidState
                is RecorderError.NoActivity -> Code.NoActivity
                is RecorderError.MainThreadForbidden -> Code.MainThreadForbidden
                is RecorderError.InsufficientStorage,
                is RecorderError.StorageCheckFailed,
                is RecorderError.FileSizeLimitReached,
                is RecorderError.LimitExceeded,
                -> Code.Storage
                is RecorderError.EncryptionFailed,
                is RecorderError.EncryptedIntegrityFailed,
                is RecorderError.PortableKeyRequired,
                is RecorderError.InvalidKeyOrCorruptEnvelope,
                -> Code.Encryption
                is RecorderError.UnsupportedCapability -> Code.Unsupported
                else -> Code.Unknown
            }
            return ReplayError(
                code = code,
                message = throwable.message ?: throwable.javaClass.simpleName,
                cause = throwable,
            )
        }
    }
}

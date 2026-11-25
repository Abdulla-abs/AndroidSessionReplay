package `fun`.abbas.replay.recorder.api

sealed class RecorderError(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    class InvalidState(
        val from: RecorderState,
        val operation: String,
    ) : RecorderError("Cannot $operation from state $from")

    class AlreadyStarted : RecorderError("Recording already started")

    class NotRecording(operation: String) : RecorderError("Cannot $operation: not recording")

    class WriteFailed(message: String, cause: Throwable? = null) :
        RecorderError(message, cause)

    class ValidationFailed(message: String) : RecorderError(message)

    class IntegrityFailed(message: String, cause: Throwable? = null) :
        RecorderError(message, cause)

    class LimitExceeded(message: String) : RecorderError(message)

    class NoActivity : RecorderError("Activity is no longer available")

    class QueueOverflow(message: String = "Critical recorder task rejected: queue full") :
        RecorderError(message)

    class InsufficientStorage(
        val requiredBytes: Long,
        val availableBytes: Long?,
        cause: Throwable? = null,
    ) : RecorderError(
        buildString {
            append("Insufficient storage: required=$requiredBytes")
            if (availableBytes != null) {
                append(", available=$availableBytes")
            }
        },
        cause,
    )

    class StorageCheckFailed(message: String, cause: Throwable? = null) :
        RecorderError(message, cause)

    class FileSizeLimitReached(
        val maxFileBytes: Long,
        val estimatedBytes: Long,
    ) : RecorderError(
        "Replay file size limit reached: estimated=$estimatedBytes maxFileBytes=$maxFileBytes",
    )

    /**
     * The historical synchronous `ReplayRecorder.start` was invoked on the main thread.
     * UI code must use the async overload so directory/disk work never blocks the UI.
     */
    class MainThreadForbidden(
        val operation: String,
    ) : RecorderError(
        "Cannot $operation on the main thread; use the async API instead",
    )

    class EncryptionFailed(message: String = "Encryption failed", cause: Throwable? = null) :
        RecorderError(message, cause)

    class EncryptedIntegrityFailed(message: String = "Encrypted integrity check failed", cause: Throwable? = null) :
        RecorderError(message, cause)

    class PortableKeyRequired(message: String = "Portable access key required") :
        RecorderError(message)

    class InvalidKeyOrCorruptEnvelope :
        RecorderError("Invalid key or corrupt envelope")

    /**
     * Requested capability is not available in this artifact
     * (e.g. encrypted recording on the API 19 legacy line).
     */
    class UnsupportedCapability(message: String) : RecorderError(message)
}

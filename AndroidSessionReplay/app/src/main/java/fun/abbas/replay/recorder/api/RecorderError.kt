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
}

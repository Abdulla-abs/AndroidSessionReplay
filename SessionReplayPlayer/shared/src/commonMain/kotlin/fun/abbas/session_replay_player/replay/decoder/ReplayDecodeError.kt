package `fun`.abbas.session_replay_player.replay.decoder

sealed class ReplayDecodeError(message: String) : Exception(message) {
    class InvalidJson(message: String, cause: Throwable? = null) :
        ReplayDecodeError(message) {
        init {
            if (cause != null) initCause(cause)
        }
    }

    class InvalidProtobuf(message: String, cause: Throwable? = null) :
        ReplayDecodeError(message) {
        init {
            if (cause != null) initCause(cause)
        }
    }

    class UnsupportedFormat(val format: String) :
        ReplayDecodeError("Unsupported format: $format")

    class UnsupportedVersion(val version: Int) :
        ReplayDecodeError("Unsupported version: $version")

    class InvalidHeader(val reason: String) :
        ReplayDecodeError("Invalid header: $reason")

    class InvalidFrame(val index: Int, val reason: String) :
        ReplayDecodeError("Invalid frame at index $index: $reason")

    class DiffApplyError(
        val frameIndex: Int,
        val operationIndex: Int,
        val reason: String,
    ) : ReplayDecodeError(
        if (operationIndex < 0) {
            "Diff frame $frameIndex failed: $reason"
        } else {
            "Diff frame $frameIndex operation $operationIndex failed: $reason"
        },
    )

    data object NoFullSnapshot : ReplayDecodeError("Replay contains no Full Snapshot")

    class LimitExceeded(val reason: String) :
        ReplayDecodeError("Replay limit exceeded: $reason")
}

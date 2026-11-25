package `fun`.abbas.replay.recorder.api

/**
 * Why a recording entered finalize. Success is still possible for duration/disk/size
 * auto-stops when a complete `.replay` file is written.
 */
enum class RecordingStopReason {
    UserRequested,
    DurationLimit,
    FileSizeLimit,
    LowDiskSpace,
    ;

    /** Non-sensitive wire value for `recordingStopped` event payload. */
    fun wireValue(): String = when (this) {
        UserRequested -> "userRequested"
        DurationLimit -> "durationLimit"
        FileSizeLimit -> "fileSizeLimit"
        LowDiskSpace -> "lowDiskSpace"
    }
}

/**
 * Notified when the historical recorder auto-stops due to a limit, rather than a user stop.
 * Invoked after writer/finalize completes, at most once per recording.
 */
fun interface ReplayRecorderListener {
    fun onAutoStopped(
        reason: RecordingStopReason,
        result: Result<ReplayFile>,
    )
}

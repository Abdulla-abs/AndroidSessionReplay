package `fun`.abbas.replay.recorder.api

enum class RecorderState {
    Idle,
    /** Async [ReplayRecorder.start] is preparing output directory / disk space. */
    Preparing,
    Recording,
    Paused,
    /** Stop accepted; writer is finalizing. Rejects start/pause/resume/reattach/stop. */
    Finalizing,
    Stopped,
}

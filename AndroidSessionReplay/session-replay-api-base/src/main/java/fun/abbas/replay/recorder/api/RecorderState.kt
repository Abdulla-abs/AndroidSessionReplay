package `fun`.abbas.replay.recorder.api

enum class RecorderState {
    Idle,
    /** The historical async recorder is preparing its output directory and checking disk space. */
    Preparing,
    Recording,
    Paused,
    /** Stop accepted; writer is finalizing. Rejects start/pause/resume/reattach/stop. */
    Finalizing,
    Stopped,
}

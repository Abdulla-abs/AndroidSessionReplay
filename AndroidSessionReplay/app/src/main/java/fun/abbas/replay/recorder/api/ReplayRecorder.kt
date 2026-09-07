package `fun`.abbas.replay.recorder.api

interface ReplayRecorder {
    val state: RecorderState

    fun start(output: ReplayOutput): Result<Unit>

    fun pause(): Result<Unit>

    fun resume(): Result<Unit>

    /**
     * Stops capture on the calling thread, then finalizes JSON validation/encoding/file write
     * on the recorder writer thread.
     *
     * @return immediate acceptance of the stop request (state/errors only).
     * @param onComplete invoked on the writer thread with the finalize result; never runs encode/write
     * on the caller thread.
     */
    fun stop(onComplete: (Result<ReplayFile>) -> Unit): Result<Unit>
}

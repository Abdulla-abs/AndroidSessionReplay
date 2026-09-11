package `fun`.abbas.replay.recorder.api

internal interface ReplayRecorder {
    val state: RecorderState

    /**
     * Synchronously starts **plaintext** recording after preparing the output directory and disk space.
     * Prefer [startEncrypted] for production.
     *
     * **Thread constraint:** must not be called on the main thread (returns
     * [RecorderError.MainThreadForbidden]). Intended for background/test callers.
     * UI code must use [start] with a callback.
     */
    fun start(output: ReplayOutput): Result<Unit>

    /**
     * Prepares plaintext output and checks free space off the calling thread, then binds
     * capture on the main thread. [onComplete] runs on the main thread.
     */
    fun start(output: ReplayOutput, onComplete: (Result<Unit>) -> Unit)

    /**
     * Synchronously starts **encrypted** recording (`.replay.enc`).
     * Must not be called on the main thread.
     * Accepts any [ReplayEncryptedOutput] implementation (API encryption port).
     */
    fun startEncrypted(output: ReplayEncryptedOutput): Result<Unit>

    /**
     * Async encrypted start for UI / main-thread callers. [onComplete] runs on the main thread.
     */
    fun startEncrypted(output: ReplayEncryptedOutput, onComplete: (Result<Unit>) -> Unit)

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

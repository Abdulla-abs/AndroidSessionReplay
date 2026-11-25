package `fun`.abbas.replay.recorder.api

/** Result of the historical `SessionReplay.start` operation. */
sealed class ReplayStartResult {
    data object Success : ReplayStartResult()

    data class Failure(
        val error: ReplayError,
    ) : ReplayStartResult()
}

/** Result of the historical `SessionReplay.stop` operation. */
sealed class ReplayStopResult {
    data class Success(
        val file: ReplayFile,
    ) : ReplayStopResult()

    data class Failure(
        val error: ReplayError,
    ) : ReplayStopResult()
}

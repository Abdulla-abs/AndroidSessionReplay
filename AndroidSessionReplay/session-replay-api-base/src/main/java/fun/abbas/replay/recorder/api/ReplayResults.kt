package `fun`.abbas.replay.recorder.api

/** Result of [SessionReplay.start]. */
sealed class ReplayStartResult {
    data object Success : ReplayStartResult()

    data class Failure(
        val error: ReplayError,
    ) : ReplayStartResult()
}

/** Result of [SessionReplay.stop]. */
sealed class ReplayStopResult {
    data class Success(
        val file: ReplayFile,
    ) : ReplayStopResult()

    data class Failure(
        val error: ReplayError,
    ) : ReplayStopResult()
}

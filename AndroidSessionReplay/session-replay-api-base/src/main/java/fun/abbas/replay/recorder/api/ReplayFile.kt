package `fun`.abbas.replay.recorder.api

import java.io.File

data class ReplayFile(
    val recordingId: String,
    val file: File,
    val durationMs: Long,
    val frameCount: Int,
    val eventCount: Int,
    val droppedSampleCount: Long,
    val performance: RecordingPerformanceSummary? = null,
    val stopReason: RecordingStopReason = RecordingStopReason.UserRequested,
    val protection: ReplayProtection = ReplayProtection.Plaintext,
    /** True when [file] lives under app-private storage; null when unknown / no Context. */
    val isAppPrivateStorage: Boolean? = null,
)

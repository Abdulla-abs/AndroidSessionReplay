package `fun`.abbas.replay.recorder.api

data class ReplayRecorderConfig(
    val sampleIntervalMs: Long = 100L,
    val fullSnapshotIntervalMs: Long = 2_000L,
    val maxDurationMs: Long = 5 * 60_000L,
    val maxFileBytes: Long = 32L * 1024L * 1024L,
    val queueCapacity: Int = 32,
    val recordTouchCoordinates: Boolean = true,
    val maskEditTextContent: Boolean = true,
    val passwordPlaceholder: String = "••••",
    val recorderVersion: String = "0.1.0",
) {
    init {
        require(sampleIntervalMs > 0) { "sampleIntervalMs must be > 0" }
        require(fullSnapshotIntervalMs > 0) { "fullSnapshotIntervalMs must be > 0" }
        require(maxDurationMs > 0) { "maxDurationMs must be > 0" }
        require(maxFileBytes > 0) { "maxFileBytes must be > 0" }
        require(queueCapacity > 0) { "queueCapacity must be > 0" }
        require(recorderVersion.isNotBlank()) { "recorderVersion must not be blank" }
        require(passwordPlaceholder.isNotBlank()) { "passwordPlaceholder must not be blank" }
    }
}

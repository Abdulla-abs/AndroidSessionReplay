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
    /** Bytes to keep free on the output filesystem after a successful write. */
    val minFreeDiskBytes: Long = 64L * 1024L * 1024L,
    /** Interval for usable-space checks while recording. */
    val diskCheckIntervalMs: Long = 5_000L,
    /**
     * Reserved UTF-8 budget for stop event / JSON container overhead before accepting
     * new frames or events during recording.
     */
    val finalizationHeadroomBytes: Long = 8L * 1024L,
    val encoding: ReplayEncoding = ReplayEncoding.JSON_V1,
    /** Legacy switch, used only when [imageMode] is null. Prefer [imageMode]. */
    val imageCaptureEnabled: Boolean = false,
    /** Explicit mode overrides [imageCaptureEnabled]. Null preserves legacy configuration. */
    val imageMode: ReplayImageMode? = null,
) {
    val effectiveImageMode: ReplayImageMode
        get() = imageMode ?: if (imageCaptureEnabled) ReplayImageMode.CAPTURE else ReplayImageMode.OFF

    init {
        require(sampleIntervalMs > 0) { "sampleIntervalMs must be > 0" }
        require(fullSnapshotIntervalMs > 0) { "fullSnapshotIntervalMs must be > 0" }
        require(maxDurationMs > 0) { "maxDurationMs must be > 0" }
        require(maxFileBytes > 0) { "maxFileBytes must be > 0" }
        require(queueCapacity > 0) { "queueCapacity must be > 0" }
        require(recorderVersion.isNotBlank()) { "recorderVersion must not be blank" }
        require(passwordPlaceholder.isNotBlank()) { "passwordPlaceholder must not be blank" }
        require(minFreeDiskBytes >= 0) { "minFreeDiskBytes must be >= 0" }
        require(diskCheckIntervalMs > 0) { "diskCheckIntervalMs must be > 0" }
        require(finalizationHeadroomBytes > 0) { "finalizationHeadroomBytes must be > 0" }
        require(finalizationHeadroomBytes < maxFileBytes) {
            "finalizationHeadroomBytes must be < maxFileBytes"
        }
    }
}

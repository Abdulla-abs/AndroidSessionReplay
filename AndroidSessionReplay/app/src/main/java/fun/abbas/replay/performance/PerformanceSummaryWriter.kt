package `fun`.abbas.replay.performance

import android.os.Build
import `fun`.abbas.replay.recorder.api.RecordingPerformanceSummary
import `fun`.abbas.replay.recorder.api.ReplayFile
import `fun`.abbas.replay.recorder.api.ReplayRecorderConfig
import `fun`.abbas.replay.recorder.writer.ReplayJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File
import java.util.UUID

/**
 * Writes aggregate-only `performance-summary.json` for recorder performance runs.
 * Never embeds user input, passwords, or absolute private paths.
 */
object PerformanceSummaryWriter {
    fun write(
        outputDir: File,
        suite: String,
        scenario: String,
        pageConfig: PerformancePageConfig,
        recorderConfig: ReplayRecorderConfig,
        replay: ReplayFile,
        status: String = "pass",
        runId: String = UUID.randomUUID().toString(),
    ): File {
        if (!outputDir.exists() && !outputDir.mkdirs()) {
            error("Cannot create performance summary dir")
        }
        val performance = replay.performance
        val summary = PerformanceSummaryDocument(
            suite = suite,
            scenario = scenario,
            runId = runId,
            device = DeviceInfo(
                model = Build.MODEL ?: "unknown",
                apiLevel = Build.VERSION.SDK_INT,
                fingerprint = redactFingerprint(Build.FINGERPRINT),
            ),
            config = RunConfig(
                sampleIntervalMs = recorderConfig.sampleIntervalMs,
                fullSnapshotIntervalMs = recorderConfig.fullSnapshotIntervalMs,
                queueCapacity = recorderConfig.queueCapacity,
                maxFileBytes = recorderConfig.maxFileBytes,
                maxDurationMs = recorderConfig.maxDurationMs,
                durationMs = replay.durationMs,
                nodeCount = pageConfig.targetNodeCount,
                profile = pageConfig.profile,
                seed = pageConfig.seed,
                churnIntervalMs = pageConfig.churnIntervalMs,
            ),
            result = ResultMetrics(
                replayBytes = replay.file.length(),
                frameCount = replay.frameCount,
                eventCount = replay.eventCount,
                droppedSampleCount = replay.droppedSampleCount,
                fullSnapshotCount = performance?.fullSnapshotCount ?: replay.frameCount,
                captureP50Ms = performance?.capture?.p50Ms ?: 0.0,
                captureP95Ms = performance?.capture?.p95Ms ?: 0.0,
                captureMaxMs = performance?.capture?.maxMs ?: 0.0,
                preDrawP50Ms = performance?.preDraw?.p50Ms ?: 0.0,
                preDrawP95Ms = performance?.preDraw?.p95Ms ?: 0.0,
                preDrawMaxMs = performance?.preDraw?.maxMs ?: 0.0,
                signatureP95Ms = performance?.signature?.p95Ms ?: 0.0,
                queuePeak = performance?.queuePeak ?: 0,
                rejectedCriticalCount = performance?.rejectedCriticalCount ?: 0L,
                finalizeTimeMs = performance?.finalizeTimeMs ?: 0L,
                javaHeapDeltaBytes = performance?.javaHeapDeltaBytes ?: 0L,
                javaHeapRecordingDeltaBytes = performance?.javaHeapRecordingDeltaBytes
                    ?: performance?.javaHeapDeltaBytes ?: 0L,
                nativeHeapDeltaBytes = performance?.nativeHeapDeltaBytes ?: 0L,
            ),
            status = status,
        )
        val file = File(outputDir, "performance-summary.json")
        file.writeText(ReplayJson.format.encodeToString(summary), Charsets.UTF_8)
        return file
    }

    fun fromMetrics(
        performance: RecordingPerformanceSummary?,
        replayBytes: Long,
        frameCount: Int,
        eventCount: Int,
        droppedSampleCount: Long,
    ): ResultMetrics {
        return ResultMetrics(
            replayBytes = replayBytes,
            frameCount = frameCount,
            eventCount = eventCount,
            droppedSampleCount = droppedSampleCount,
            fullSnapshotCount = performance?.fullSnapshotCount ?: frameCount,
            captureP50Ms = performance?.capture?.p50Ms ?: 0.0,
            captureP95Ms = performance?.capture?.p95Ms ?: 0.0,
            captureMaxMs = performance?.capture?.maxMs ?: 0.0,
            preDrawP50Ms = performance?.preDraw?.p50Ms ?: 0.0,
            preDrawP95Ms = performance?.preDraw?.p95Ms ?: 0.0,
            preDrawMaxMs = performance?.preDraw?.maxMs ?: 0.0,
            signatureP95Ms = performance?.signature?.p95Ms ?: 0.0,
            queuePeak = performance?.queuePeak ?: 0,
            rejectedCriticalCount = performance?.rejectedCriticalCount ?: 0L,
            finalizeTimeMs = performance?.finalizeTimeMs ?: 0L,
            javaHeapDeltaBytes = performance?.javaHeapDeltaBytes ?: 0L,
            javaHeapRecordingDeltaBytes = performance?.javaHeapRecordingDeltaBytes
                ?: performance?.javaHeapDeltaBytes ?: 0L,
            nativeHeapDeltaBytes = performance?.nativeHeapDeltaBytes ?: 0L,
        )
    }

    private fun redactFingerprint(raw: String?): String {
        if (raw.isNullOrBlank()) return "unknown"
        // Keep vendor/product/api shape only; drop build id tail when present.
        val parts = raw.split('/')
        return parts.take(3).joinToString("/")
    }
}

@Serializable
data class PerformanceSummaryDocument(
    val suite: String,
    val scenario: String,
    val runId: String,
    val device: DeviceInfo,
    val config: RunConfig,
    val result: ResultMetrics,
    val status: String,
)

@Serializable
data class DeviceInfo(
    val model: String,
    val apiLevel: Int,
    val fingerprint: String,
)

@Serializable
data class RunConfig(
    val sampleIntervalMs: Long,
    val fullSnapshotIntervalMs: Long,
    val queueCapacity: Int,
    val maxFileBytes: Long,
    val maxDurationMs: Long,
    val durationMs: Long,
    val nodeCount: Int,
    val profile: String,
    val seed: Long,
    val churnIntervalMs: Long,
)

@Serializable
data class ResultMetrics(
    val replayBytes: Long,
    val frameCount: Int,
    val eventCount: Int,
    val droppedSampleCount: Long,
    val fullSnapshotCount: Int,
    val captureP50Ms: Double,
    val captureP95Ms: Double,
    val captureMaxMs: Double,
    val preDrawP50Ms: Double,
    val preDrawP95Ms: Double,
    val preDrawMaxMs: Double,
    val signatureP95Ms: Double,
    val queuePeak: Int,
    val rejectedCriticalCount: Long,
    val finalizeTimeMs: Long,
    val javaHeapDeltaBytes: Long,
    val javaHeapRecordingDeltaBytes: Long = javaHeapDeltaBytes,
    val nativeHeapDeltaBytes: Long,
)

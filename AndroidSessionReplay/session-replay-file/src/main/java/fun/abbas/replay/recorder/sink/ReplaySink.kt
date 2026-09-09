package `fun`.abbas.replay.recorder.sink

import `fun`.abbas.replay.recorder.api.RecordingStopReason
import `fun`.abbas.replay.recorder.writer.BudgetAppendResult
import `fun`.abbas.replay.recorder.writer.RecorderWriteFailure
import `fun`.abbas.replay.recorder.writer.model.ReplayEvent
import `fun`.abbas.replay.recorder.writer.model.ReplayFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.model.ReplayResource
import java.io.File

/**
 * Append-only output boundary for a recording session.
 * Implementations must not retain unbounded frame/event lists across the full session.
 */
interface ReplaySink {
    fun open(header: ReplayHeader)
    fun append(message: ReplayMessage): BudgetAppendResult
    fun flush()
    fun close(reason: RecordingStopReason): SinkResult
}

sealed interface ReplayMessage {
    data class Frame(val value: ReplayFrame) : ReplayMessage
    data class Event(val value: ReplayEvent) : ReplayMessage
    data class Resource(val value: ReplayResource) : ReplayMessage
}

sealed interface SinkResult {
    data class Success(
        val stagedJsonFile: File,
        val frameCount: Int,
        val eventCount: Int,
        val estimatedDocumentBytes: Long,
        val bytesWritten: Long,
    ) : SinkResult

    data class Failure(
        val failure: RecorderWriteFailure,
        val estimatedDocumentBytes: Long,
        val hasFullSnapshot: Boolean,
    ) : SinkResult
}

data class FileReplaySinkConfig(
    val segmentMaxBytes: Long = MAX_SEGMENT_BYTES,
    val segmentMaxItems: Int = 16,
    val flushIntervalMs: Long = 250L,
) {
    init {
        require(segmentMaxBytes > 0L) { "segmentMaxBytes must be > 0" }
        require(segmentMaxBytes <= MAX_SEGMENT_BYTES) {
            "segmentMaxBytes=$segmentMaxBytes exceeds hard max $MAX_SEGMENT_BYTES"
        }
        require(segmentMaxItems > 0) { "segmentMaxItems must be > 0" }
        require(flushIntervalMs > 0L) { "flushIntervalMs must be > 0" }
    }

    companion object {
        /** Hard upper bound for one in-memory segment decode during streaming finalize. */
        const val MAX_SEGMENT_BYTES: Long = 256L * 1024L
    }
}

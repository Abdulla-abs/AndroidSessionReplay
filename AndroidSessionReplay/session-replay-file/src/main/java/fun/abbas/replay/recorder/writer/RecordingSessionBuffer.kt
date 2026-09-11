package `fun`.abbas.replay.recorder.writer

import `fun`.abbas.replay.recorder.api.RecordingStopReason
import `fun`.abbas.replay.recorder.writer.model.FullSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import `fun`.abbas.replay.recorder.writer.model.ReplayEvent
import `fun`.abbas.replay.recorder.writer.model.ReplayFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.model.ReplayNode
import `fun`.abbas.replay.recorder.writer.model.ReplayResource
import `fun`.abbas.replay.recorder.writer.model.ReplayWindowSnapshot
import `fun`.abbas.replay.recorder.writer.model.SceneSnapshotFrame
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Single-threaded buffer for frames/events accumulated during a recording session.
 * Size budgeting is enforced before mutating lists.
 */
class RecordingSessionBuffer(
    private val timeline: TimelineNormalizer,
    private val budget: ReplayEncodedSizeBudget,
) {
    private val frames = ArrayList<ReplayFrame>()
    private val events = ArrayList<ReplayEvent>()
    private val resources = ArrayList<ReplayResource>()
    private var writeFailed: RecorderWriteFailure? = null

    val frameCount: Int get() = frames.size
    val eventCount: Int get() = events.size
    val failure: RecorderWriteFailure? get() = writeFailed
    val estimatedDocumentBytes: Long get() = budget.estimatedDocumentBytes
    val hasFullSnapshot: Boolean
        get() = frames.any { it is FullSnapshotFrame || it is SceneSnapshotFrame }
    val hasRecordingStopped: Boolean get() = events.any { it.type == "recordingStopped" }

    fun markFailed(message: String, cause: Throwable? = null) {
        if (writeFailed == null) {
            writeFailed = RecorderWriteFailure(message, cause)
        }
    }

    /**
     * Writer-thread guarantee that finalize always includes a stop event with reason,
     * even when the main-thread queue rejected the enqueue under tight capacity.
     */
    fun ensureRecordingStopped(
        reason: RecordingStopReason,
        timestampMs: Long,
    ): BudgetAppendResult {
        if (hasRecordingStopped) {
            return BudgetAppendResult.Accepted(budget.estimatedDocumentBytes)
        }
        return tryAddEvent(
            type = "recordingStopped",
            timestampMs = timestampMs,
            payload = JsonObject(
                mapOf("reason" to JsonPrimitive(reason.wireValue())),
            ),
            reserveHeadroom = false,
        )
    }

    fun tryAddFullSnapshot(
        timestampMs: Long,
        screenId: String?,
        nodes: List<ReplayNode>,
        windowId: String? = null,
        reserveHeadroom: Boolean = true,
    ): BudgetAppendResult {
        if (writeFailed != null) {
            return BudgetAppendResult.Accepted(budget.estimatedDocumentBytes)
        }
        val normalized = try {
            timeline.normalizeFrame(timestampMs)
        } catch (error: IllegalArgumentException) {
            markFailed(error.message ?: "Invalid frame timestamp", error)
            return BudgetAppendResult.Accepted(budget.estimatedDocumentBytes)
        }
        val frame = FullSnapshotFrame(
            timestampMs = normalized,
            screenId = screenId,
            windowId = windowId,
            nodes = nodes,
        )
        val result = budget.tryAppendFrame(frame, reserveHeadroom = reserveHeadroom)
        if (result is BudgetAppendResult.Accepted) {
            frames += frame
        }
        return result
    }

    fun tryAddSceneSnapshot(
        timestampMs: Long,
        windows: List<ReplayWindowSnapshot>,
        reserveHeadroom: Boolean = true,
    ): BudgetAppendResult {
        if (writeFailed != null) {
            return BudgetAppendResult.Accepted(budget.estimatedDocumentBytes)
        }
        val normalized = try {
            timeline.normalizeFrame(timestampMs)
        } catch (error: IllegalArgumentException) {
            markFailed(error.message ?: "Invalid frame timestamp", error)
            return BudgetAppendResult.Accepted(budget.estimatedDocumentBytes)
        }
        val frame = SceneSnapshotFrame(timestampMs = normalized, windows = windows)
        val result = budget.tryAppendFrame(frame, reserveHeadroom = reserveHeadroom)
        if (result is BudgetAppendResult.Accepted) {
            frames += frame
        }
        return result
    }

    fun tryAddEvent(
        type: String,
        timestampMs: Long,
        payload: JsonElement? = null,
        reserveHeadroom: Boolean = true,
    ): BudgetAppendResult {
        if (writeFailed != null) {
            return BudgetAppendResult.Accepted(budget.estimatedDocumentBytes)
        }
        val normalized = try {
            timeline.normalizeEvent(timestampMs)
        } catch (error: IllegalArgumentException) {
            markFailed(error.message ?: "Invalid event timestamp", error)
            return BudgetAppendResult.Accepted(budget.estimatedDocumentBytes)
        }
        val event = ReplayEvent(type = type, timestampMs = normalized, payload = payload)
        val result = budget.tryAppendEvent(event, reserveHeadroom = reserveHeadroom)
        if (result is BudgetAppendResult.Accepted) {
            events += event
        }
        return result
    }

    fun buildDocument(header: ReplayHeader): ReplayDocument {
        return ReplayDocument(
            format = ReplayWriterValidator.FORMAT,
            version = ReplayWriterValidator.VERSION,
            header = header,
            frames = frames.toList(),
            events = events.toList(),
            resources = resources.toList(),
        )
    }

    fun clear() {
        frames.clear()
        events.clear()
        resources.clear()
        writeFailed = null
        timeline.reset()
    }
}

data class RecorderWriteFailure(
    val message: String,
    val cause: Throwable? = null,
)

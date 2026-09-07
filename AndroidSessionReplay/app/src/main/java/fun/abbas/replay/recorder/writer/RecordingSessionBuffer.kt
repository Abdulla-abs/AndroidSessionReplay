package `fun`.abbas.replay.recorder.writer

import `fun`.abbas.replay.recorder.writer.model.FullSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import `fun`.abbas.replay.recorder.writer.model.ReplayEvent
import `fun`.abbas.replay.recorder.writer.model.ReplayFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.model.ReplayNode
import `fun`.abbas.replay.recorder.writer.model.ReplayResource
import kotlinx.serialization.json.JsonElement

/**
 * Single-threaded buffer for frames/events accumulated during a recording session.
 */
class RecordingSessionBuffer(
    private val timeline: TimelineNormalizer,
) {
    private val frames = ArrayList<ReplayFrame>()
    private val events = ArrayList<ReplayEvent>()
    private val resources = ArrayList<ReplayResource>()
    private var writeFailed: RecorderWriteFailure? = null

    val frameCount: Int get() = frames.size
    val eventCount: Int get() = events.size
    val failure: RecorderWriteFailure? get() = writeFailed

    fun markFailed(message: String, cause: Throwable? = null) {
        if (writeFailed == null) {
            writeFailed = RecorderWriteFailure(message, cause)
        }
    }

    fun addFullSnapshot(timestampMs: Long, screenId: String?, nodes: List<ReplayNode>) {
        if (writeFailed != null) return
        val normalized = try {
            timeline.normalizeFrame(timestampMs)
        } catch (error: IllegalArgumentException) {
            markFailed(error.message ?: "Invalid frame timestamp", error)
            return
        }
        frames += FullSnapshotFrame(
            timestampMs = normalized,
            screenId = screenId,
            nodes = nodes,
        )
    }

    fun addEvent(type: String, timestampMs: Long, payload: JsonElement? = null) {
        if (writeFailed != null) return
        val normalized = try {
            timeline.normalizeEvent(timestampMs)
        } catch (error: IllegalArgumentException) {
            markFailed(error.message ?: "Invalid event timestamp", error)
            return
        }
        events += ReplayEvent(type = type, timestampMs = normalized, payload = payload)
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

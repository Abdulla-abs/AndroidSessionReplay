package `fun`.abbas.replay.recorder.internal

import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.api.RecordingStopReason

/**
 * Output boundary for capture. M1 keeps the existing in-memory buffer + atomic writer path;
 * [FileReplaySink] will wrap that path in M2 without changing capture call sites.
 */
internal interface ReplaySink {
    fun open(header: ReplayHeader)
    fun append(message: ReplayMessage)
    fun close(reason: RecordingStopReason)
}

/** Typed recorder message for future Sink migration. */
internal sealed class ReplayMessage {
    data class Frame(val payload: Any) : ReplayMessage()
    data class Event(val payload: Any) : ReplayMessage()
}

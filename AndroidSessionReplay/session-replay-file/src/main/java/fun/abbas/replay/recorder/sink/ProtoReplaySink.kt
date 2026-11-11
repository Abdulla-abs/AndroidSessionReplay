package `fun`.abbas.replay.recorder.sink

import `fun`.abbas.replay.protocol.ProtoChunkWriter
import `fun`.abbas.replay.protocol.v1.ChunkType
import `fun`.abbas.replay.recorder.api.RecordingStopReason
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.writer.BudgetAppendResult
import `fun`.abbas.replay.recorder.writer.RecorderWriteFailure
import `fun`.abbas.replay.recorder.writer.ReplayEncodedSizeBudget
import `fun`.abbas.replay.recorder.writer.TimelineNormalizer
import `fun`.abbas.replay.recorder.writer.model.FullSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayEvent
import `fun`.abbas.replay.recorder.writer.model.ReplayFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.model.ReplayNode
import `fun`.abbas.replay.recorder.writer.model.ReplayResource
import `fun`.abbas.replay.recorder.writer.model.ReplayWindowSnapshot
import `fun`.abbas.replay.recorder.writer.model.WindowDiffFrame
import `fun`.abbas.replay.recorder.writer.model.SceneSnapshotFrame
import `fun`.abbas.replay.recorder.writer.protobuf.ProtoDocumentMapper
import `fun`.abbas.replay.recorder.writer.protobuf.ProtoResourceDeduper
import `fun`.abbas.replay.recorder.writer.protobuf.toProto
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.BufferedOutputStream
import java.io.FileOutputStream

/**
 * Append-only Protobuf sink: writes ASRP chunks directly to [ReplayOutput.tempFile].
 * Does not change the recorder state machine; JSON [FileReplaySink] remains the default.
 */
class ProtoReplaySink(
    private val output: ReplayOutput,
    private val maxFileBytes: Long,
    private val finalizationHeadroomBytes: Long,
    private val maxDurationMs: Long,
    private val runId: String = "",
) : RecordingReplaySink {
    init {
        require(output.isProtobuf) {
            "ProtoReplaySink requires a .replay.pb ReplayOutput, got ${output.fileName}"
        }
    }

    private val timeline = TimelineNormalizer(maxDurationMs)
    private var budget: ReplayEncodedSizeBudget? = null
    private var opened = false
    private var closed = false
    private var writeFailed: RecorderWriteFailure? = null

    private var fileStream: FileOutputStream? = null
    private var buffered: BufferedOutputStream? = null
    private var writer: ProtoChunkWriter? = null

    private var committedFrameCount = 0
    private var committedEventCount = 0
    private var hasFullSnapshotFlag = false
    private var hasRecordingStoppedFlag = false
    private var bytesWritten = 0L
    private val resourceBytesByHash = HashMap<String, ByteArray>()
    private val writtenResourceIds = HashSet<String>()

    override val frameCount: Int get() = committedFrameCount
    override val eventCount: Int get() = committedEventCount
    override val failure: RecorderWriteFailure? get() = writeFailed
    override val estimatedDocumentBytes: Long
        get() = budget?.estimatedDocumentBytes ?: bytesWritten
    override val hasFullSnapshot: Boolean get() = hasFullSnapshotFlag
    override val hasRecordingStopped: Boolean get() = hasRecordingStoppedFlag

    override fun markFailed(message: String, cause: Throwable?) {
        if (writeFailed == null) {
            writeFailed = RecorderWriteFailure(message, cause)
        }
    }

    override fun open(header: ReplayHeader) {
        check(!opened) { "ProtoReplaySink already open" }
        check(!closed) { "ProtoReplaySink already closed" }
        if (!output.directory.exists() && !output.directory.mkdirs()) {
            error("Cannot create output directory: ${output.directory.absolutePath}")
        }
        val temp = output.tempFile
        if (temp.exists() && !temp.delete()) {
            error("Cannot clear temp file: ${temp.absolutePath}")
        }

        val fos = FileOutputStream(temp)
        val bos = BufferedOutputStream(fos, 64 * 1024)
        val chunkWriter = ProtoChunkWriter(
            output = bos,
            compressPayloads = true,
            writeFooterTrailer = true,
        )
        chunkWriter.writeHeader(header.toProto(runId = runId))
        bos.flush()

        fileStream = fos
        buffered = bos
        writer = chunkWriter
        budget = ReplayEncodedSizeBudget(
            header = header,
            maxFileBytes = maxFileBytes,
            finalizationHeadroomBytes = finalizationHeadroomBytes,
        )
        bytesWritten = temp.length()
        opened = true
    }

    override fun append(message: ReplayMessage): BudgetAppendResult {
        checkOpen()
        if (writeFailed != null) {
            return BudgetAppendResult.Accepted(estimatedDocumentBytes)
        }
        return when (message) {
            is ReplayMessage.Frame -> appendFrame(message.value, reserveHeadroom = true)
            is ReplayMessage.Event ->
                appendEvent(message.value, reserveHeadroom = message.value.type != "recordingStopped")
            is ReplayMessage.Resource -> appendResource(message.value, reserveHeadroom = true)
        }
    }

    override fun tryAddFullSnapshot(
        timestampMs: Long,
        screenId: String?,
        nodes: List<ReplayNode>,
        windowId: String?,
        reserveHeadroom: Boolean,
    ): BudgetAppendResult {
        checkOpen()
        if (writeFailed != null) {
            return BudgetAppendResult.Accepted(estimatedDocumentBytes)
        }
        val normalized = try {
            timeline.normalizeFrame(timestampMs)
        } catch (error: IllegalArgumentException) {
            markFailed(error.message ?: "Invalid frame timestamp", error)
            return BudgetAppendResult.Accepted(estimatedDocumentBytes)
        }
        return appendFrame(
            FullSnapshotFrame(timestampMs = normalized, screenId = screenId, windowId = windowId, nodes = nodes),
            reserveHeadroom = reserveHeadroom,
        )
    }

    override fun tryAddSceneSnapshot(
        timestampMs: Long,
        windows: List<ReplayWindowSnapshot>,
        reserveHeadroom: Boolean,
    ): BudgetAppendResult = appendTimedFrame(timestampMs, reserveHeadroom) { normalized ->
        SceneSnapshotFrame(timestampMs = normalized, windows = windows)
    }

    override fun tryAddWindowDiff(frame: WindowDiffFrame): BudgetAppendResult =
        appendTimedFrame(frame.timestampMs, reserveHeadroom = true) { normalized ->
            frame.copy(timestampMs = normalized)
        }

    private fun appendTimedFrame(
        timestampMs: Long,
        reserveHeadroom: Boolean,
        frame: (Long) -> ReplayFrame,
    ): BudgetAppendResult {
        checkOpen()
        if (writeFailed != null) {
            return BudgetAppendResult.Accepted(estimatedDocumentBytes)
        }
        val normalized = try {
            timeline.normalizeFrame(timestampMs)
        } catch (error: IllegalArgumentException) {
            markFailed(error.message ?: "Invalid frame timestamp", error)
            return BudgetAppendResult.Accepted(estimatedDocumentBytes)
        }
        return appendFrame(frame(normalized), reserveHeadroom)
    }

    override fun tryAddEvent(
        type: String,
        timestampMs: Long,
        payload: JsonElement?,
        reserveHeadroom: Boolean,
    ): BudgetAppendResult {
        checkOpen()
        if (writeFailed != null) {
            return BudgetAppendResult.Accepted(estimatedDocumentBytes)
        }
        val normalized = try {
            timeline.normalizeEvent(timestampMs)
        } catch (error: IllegalArgumentException) {
            markFailed(error.message ?: "Invalid event timestamp", error)
            return BudgetAppendResult.Accepted(estimatedDocumentBytes)
        }
        return appendEvent(
            ReplayEvent(type = type, timestampMs = normalized, payload = payload),
            reserveHeadroom = reserveHeadroom,
        )
    }

    override fun ensureRecordingStopped(
        reason: RecordingStopReason,
        timestampMs: Long,
    ): BudgetAppendResult {
        if (hasRecordingStopped) {
            return BudgetAppendResult.Accepted(estimatedDocumentBytes)
        }
        return tryAddEvent(
            type = "recordingStopped",
            timestampMs = timestampMs,
            payload = JsonObject(mapOf("reason" to JsonPrimitive(reason.wireValue()))),
            reserveHeadroom = false,
        )
    }

    override fun flush() {
        if (!opened || closed || writeFailed != null) return
        try {
            writer?.flush()
            buffered?.flush()
            fileStream?.fd?.sync()
            bytesWritten = output.tempFile.length()
        } catch (error: Exception) {
            markFailed("Failed to flush protobuf sink", error)
        }
    }

    override fun close(reason: RecordingStopReason): SinkResult {
        check(!closed) { "ProtoReplaySink already closed" }
        if (!opened) {
            return SinkResult.Failure(
                failure = RecorderWriteFailure("Sink was never opened"),
                estimatedDocumentBytes = 0L,
                hasFullSnapshot = false,
            )
        }
        closed = true

        val failure = writeFailed
        if (failure != null) {
            closeStreamsQuietly()
            return SinkResult.Failure(
                failure = failure,
                estimatedDocumentBytes = estimatedDocumentBytes,
                hasFullSnapshot = hasFullSnapshot,
            )
        }
        if (!hasFullSnapshot) {
            closeStreamsQuietly()
            return SinkResult.Failure(
                failure = RecorderWriteFailure("Recording has no Full Snapshot"),
                estimatedDocumentBytes = estimatedDocumentBytes,
                hasFullSnapshot = false,
            )
        }

        return try {
            val chunkWriter = writer ?: error("missing chunk writer")
            chunkWriter.finish()
            buffered?.flush()
            fileStream?.fd?.sync()
            closeStreamsQuietly()
            val staged = output.tempFile
            val size = staged.length()
            if (size > maxFileBytes) {
                return SinkResult.Failure(
                    failure = RecorderWriteFailure(
                        "Protobuf replay size $size exceeds maxFileBytes=$maxFileBytes",
                    ),
                    estimatedDocumentBytes = size,
                    hasFullSnapshot = true,
                )
            }
            bytesWritten = size
            SinkResult.Success(
                stagedFile = staged,
                format = `fun`.abbas.replay.protocol.ReplayPayloadFormat.PROTOBUF_V1,
                frameCount = frameCount,
                eventCount = eventCount,
                estimatedDocumentBytes = estimatedDocumentBytes,
                bytesWritten = size,
            )
        } catch (error: Exception) {
            closeStreamsQuietly()
            SinkResult.Failure(
                failure = RecorderWriteFailure(error.message ?: "Protobuf finalize failed", error),
                estimatedDocumentBytes = estimatedDocumentBytes,
                hasFullSnapshot = hasFullSnapshot,
            )
        }
    }

    override fun discardWorkDir() {
        // No segment work directory for protobuf path.
    }

    private fun appendFrame(frame: ReplayFrame, reserveHeadroom: Boolean): BudgetAppendResult {
        val activeBudget = budget ?: return BudgetAppendResult.WouldExceed(0, 0, maxFileBytes)
        val result = activeBudget.tryAppendFrame(frame, reserveHeadroom = reserveHeadroom)
        if (result !is BudgetAppendResult.Accepted) return result
        if (!writeChunk(
                type = ProtoDocumentMapper.chunkTypeFor(frame),
                payload = frame.toProto().toByteArray(),
                firstTs = frame.timestampMs,
                lastTs = frame.timestampMs,
            )
        ) {
            return BudgetAppendResult.Accepted(estimatedDocumentBytes)
        }
        committedFrameCount++
        if (frame is FullSnapshotFrame || frame is SceneSnapshotFrame) {
            hasFullSnapshotFlag = true
        }
        return BudgetAppendResult.Accepted(estimatedDocumentBytes)
    }

    private fun appendEvent(event: ReplayEvent, reserveHeadroom: Boolean): BudgetAppendResult {
        val activeBudget = budget ?: return BudgetAppendResult.WouldExceed(0, 0, maxFileBytes)
        val result = activeBudget.tryAppendEvent(event, reserveHeadroom = reserveHeadroom)
        if (result !is BudgetAppendResult.Accepted) return result
        if (!writeChunk(
                type = ChunkType.EVENT,
                payload = event.toProto().toByteArray(),
                firstTs = event.timestampMs,
                lastTs = event.timestampMs,
            )
        ) {
            return BudgetAppendResult.Accepted(estimatedDocumentBytes)
        }
        committedEventCount++
        if (event.type == "recordingStopped") {
            hasRecordingStoppedFlag = true
        }
        return BudgetAppendResult.Accepted(estimatedDocumentBytes)
    }

    private fun appendResource(resource: ReplayResource, reserveHeadroom: Boolean): BudgetAppendResult {
        val activeBudget = budget ?: return BudgetAppendResult.WouldExceed(0, 0, maxFileBytes)
        val plan = ProtoResourceDeduper.planWrite(
            resource,
            resourceBytesByHash,
            writtenResourceIds,
        )
        if (plan is ProtoResourceDeduper.WritePlan.Skip) {
            return BudgetAppendResult.Accepted(estimatedDocumentBytes)
        }
        val toWrite = when (plan) {
            is ProtoResourceDeduper.WritePlan.Full -> plan.resource
            is ProtoResourceDeduper.WritePlan.Alias -> plan.resource
            ProtoResourceDeduper.WritePlan.Skip -> return BudgetAppendResult.Accepted(estimatedDocumentBytes)
        }
        val result = activeBudget.tryAppendResource(toWrite, reserveHeadroom = reserveHeadroom)
        if (result !is BudgetAppendResult.Accepted) {
            // Roll back dedupe bookkeeping when budget rejects the append.
            writtenResourceIds.remove(resource.id)
            if (plan is ProtoResourceDeduper.WritePlan.Full) {
                toWrite.sha256?.let { resourceBytesByHash.remove(it.lowercase()) }
            }
            return result
        }
        writeChunk(
            type = ChunkType.RESOURCE,
            payload = toWrite.toProto().toByteArray(),
            firstTs = 0L,
            lastTs = 0L,
            resourceKey = toWrite.sha256
                ?: ProtoResourceDeduper.contentSha256Hex(toWrite),
        )
        return BudgetAppendResult.Accepted(estimatedDocumentBytes)
    }

    private fun writeChunk(
        type: ChunkType,
        payload: ByteArray,
        firstTs: Long,
        lastTs: Long,
        resourceKey: String? = null,
    ): Boolean {
        val chunkWriter = writer
        if (chunkWriter == null) {
            markFailed("Chunk writer missing")
            return false
        }
        return try {
            chunkWriter.writeChunk(type, payload, firstTs, lastTs, resourceKey = resourceKey)
            bytesWritten = output.tempFile.length()
            true
        } catch (error: Exception) {
            markFailed("Failed to write protobuf chunk", error)
            false
        }
    }

    private fun checkOpen() {
        check(opened && !closed) { "ProtoReplaySink is not open" }
    }

    private fun closeStreamsQuietly() {
        try {
            writer?.close()
        } catch (_: Exception) {
        }
        try {
            buffered?.close()
        } catch (_: Exception) {
        }
        try {
            fileStream?.close()
        } catch (_: Exception) {
        }
        writer = null
        buffered = null
        fileStream = null
    }
}

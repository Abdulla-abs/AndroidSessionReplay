package `fun`.abbas.replay.recorder.sink

import `fun`.abbas.replay.recorder.api.RecordingStopReason
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.sink.SegmentCodec.Type
import `fun`.abbas.replay.recorder.writer.BudgetAppendResult
import `fun`.abbas.replay.recorder.writer.RecorderWriteFailure
import `fun`.abbas.replay.recorder.writer.ReplayEncodedSizeBudget
import `fun`.abbas.replay.recorder.writer.ReplayJson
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
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicLong

/**
 * Segmented on-disk sink: keeps only the current open segment in memory and flushes
 * when item/byte/time thresholds are hit. Final close reassembles Replay Format v1.
 */
class FileReplaySink(
    private val output: ReplayOutput,
    private val maxFileBytes: Long,
    private val finalizationHeadroomBytes: Long,
    private val maxDurationMs: Long,
    private val config: FileReplaySinkConfig = FileReplaySinkConfig(),
    private val clock: ReplayClock = SystemReplayClock,
) : RecordingReplaySink {
    private val workDir: File = File(
        output.directory,
        ".${output.fileName.removeSuffix(".replay")}.segments",
    )
    private val timeline = TimelineNormalizer(maxDurationMs)
    private var budget: ReplayEncodedSizeBudget? = null
    private var header: ReplayHeader? = null
    private var opened = false
    private var closed = false
    private var writeFailed: RecorderWriteFailure? = null
    private var nextSequence = 0L
    private var lastFlushElapsedMs = 0L
    private val startElapsedMs = AtomicLong(clock.elapsedRealtimeMs())

    private val openFrames = ArrayList<ReplayFrame>()
    private val openEvents = ArrayList<ReplayEvent>()
    private val openResources = ArrayList<ReplayResource>()
    private var openFramesBytes = 0L
    private var openEventsBytes = 0L
    private var openResourcesBytes = 0L

    private var committedFrameCount = 0
    private var committedEventCount = 0
    private var committedResourceCount = 0
    private var hasFullSnapshotFlag = false
    private var hasRecordingStoppedFlag = false

    override val frameCount: Int get() = committedFrameCount + openFrames.size
    override val eventCount: Int get() = committedEventCount + openEvents.size
    override val failure: RecorderWriteFailure? get() = writeFailed
    override val estimatedDocumentBytes: Long get() = budget?.estimatedDocumentBytes ?: 0L
    override val hasFullSnapshot: Boolean
        get() = hasFullSnapshotFlag ||
            openFrames.any { it is FullSnapshotFrame || it is SceneSnapshotFrame }
    override val hasRecordingStopped: Boolean
        get() = hasRecordingStoppedFlag || openEvents.any { it.type == "recordingStopped" }
    val segmentWorkDir: File get() = workDir

    override fun markFailed(message: String, cause: Throwable?) {
        if (writeFailed == null) {
            writeFailed = RecorderWriteFailure(message, cause)
        }
    }

    override fun open(header: ReplayHeader) {
        check(!opened) { "FileReplaySink already open" }
        check(!closed) { "FileReplaySink already closed" }
        if (workDir.exists()) {
            workDir.deleteRecursively()
        }
        if (!workDir.mkdirs()) {
            error("Cannot create segment work dir: ${workDir.absolutePath}")
        }
        File(workDir, "frames").mkdirs()
        File(workDir, "events").mkdirs()
        File(workDir, "resources").mkdirs()
        File(workDir, "header.json").writeText(
            ReplayJson.format.encodeToString(ReplayHeader.serializer(), header),
            Charsets.UTF_8,
        )
        this.header = header
        budget = ReplayEncodedSizeBudget(
            header = header,
            maxFileBytes = maxFileBytes,
            finalizationHeadroomBytes = finalizationHeadroomBytes,
        )
        opened = true
        startElapsedMs.set(clock.elapsedRealtimeMs())
        lastFlushElapsedMs = 0L
    }

    override fun append(message: ReplayMessage): BudgetAppendResult {
        checkOpen()
        if (writeFailed != null) {
            return BudgetAppendResult.Accepted(estimatedDocumentBytes)
        }
        maybeTimedFlush()
        return when (message) {
            is ReplayMessage.Frame -> appendFrame(message.value, reserveHeadroom = true)
            is ReplayMessage.Event -> appendEvent(message.value, reserveHeadroom = message.value.type != "recordingStopped")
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
        maybeTimedFlush()
        val normalized = try {
            timeline.normalizeFrame(timestampMs)
        } catch (error: IllegalArgumentException) {
            markFailed(error.message ?: "Invalid frame timestamp", error)
            return BudgetAppendResult.Accepted(estimatedDocumentBytes)
        }
        val frame = FullSnapshotFrame(
            timestampMs = normalized,
            screenId = screenId,
            windowId = windowId,
            nodes = nodes,
        )
        return appendFrame(frame, reserveHeadroom)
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
        maybeTimedFlush()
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
        maybeTimedFlush()
        val normalized = try {
            timeline.normalizeEvent(timestampMs)
        } catch (error: IllegalArgumentException) {
            markFailed(error.message ?: "Invalid event timestamp", error)
            return BudgetAppendResult.Accepted(estimatedDocumentBytes)
        }
        val event = ReplayEvent(type = type, timestampMs = normalized, payload = payload)
        return appendEvent(event, reserveHeadroom)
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
            payload = JsonObject(
                mapOf("reason" to JsonPrimitive(reason.wireValue())),
            ),
            reserveHeadroom = false,
        )
    }

    override fun flush() {
        if (!opened || closed || writeFailed != null) return
        flushType(Type.FRAME)
        flushType(Type.EVENT)
        flushType(Type.RESOURCE)
        lastFlushElapsedMs = elapsedMs()
    }

    override fun close(reason: RecordingStopReason): SinkResult {
        check(!closed) { "FileReplaySink already closed" }
        if (!opened) {
            return SinkResult.Failure(
                failure = RecorderWriteFailure("Sink was never opened"),
                estimatedDocumentBytes = 0L,
                hasFullSnapshot = false,
            )
        }
        flush()
        closed = true

        val failure = writeFailed
        if (failure != null) {
            return SinkResult.Failure(
                failure = failure,
                estimatedDocumentBytes = estimatedDocumentBytes,
                hasFullSnapshot = hasFullSnapshot,
            )
        }
        if (!hasFullSnapshot) {
            return SinkResult.Failure(
                failure = RecorderWriteFailure("Recording has no Full Snapshot"),
                estimatedDocumentBytes = estimatedDocumentBytes,
                hasFullSnapshot = false,
            )
        }

        return try {
            // Write staged JSON directly as the sibling `.tmp` so promote is zero-copy.
            val staged = output.tempFile
            val streamed = StreamingV1JsonWriter(maxFileBytes).write(workDir, staged)
            streamed.fold(
                onSuccess = { report ->
                    SinkResult.Success(
                        stagedFile = staged,
                        format = `fun`.abbas.replay.protocol.ReplayPayloadFormat.JSON_V1,
                        frameCount = report.frameCount,
                        eventCount = report.eventCount,
                        estimatedDocumentBytes = estimatedDocumentBytes,
                        bytesWritten = report.bytesWritten,
                    )
                },
                onFailure = { error ->
                    SinkResult.Failure(
                        failure = RecorderWriteFailure(error.message ?: "Streaming finalize failed", error),
                        estimatedDocumentBytes = estimatedDocumentBytes,
                        hasFullSnapshot = hasFullSnapshot,
                    )
                },
            )
        } catch (error: Exception) {
            SinkResult.Failure(
                failure = RecorderWriteFailure(error.message ?: "Segment assemble failed", error),
                estimatedDocumentBytes = estimatedDocumentBytes,
                hasFullSnapshot = hasFullSnapshot,
            )
        }
    }

    /** Deletes the temporary segment directory after a successful final write. */
    override fun discardWorkDir() {
        if (workDir.exists()) {
            workDir.deleteRecursively()
        }
    }

    private fun appendFrame(frame: ReplayFrame, reserveHeadroom: Boolean): BudgetAppendResult {
        val activeBudget = budget ?: return BudgetAppendResult.WouldExceed(0, 0, maxFileBytes)
        val result = activeBudget.tryAppendFrame(frame, reserveHeadroom = reserveHeadroom)
        if (result !is BudgetAppendResult.Accepted) return result
        val encodedBytes = utf8Size(ReplayJson.format.encodeToString(ReplayFrame.serializer(), frame))
        openFrames += frame
        openFramesBytes += encodedBytes
        if (frame is FullSnapshotFrame || frame is SceneSnapshotFrame) {
            hasFullSnapshotFlag = true
        }
        if (shouldFlush(openFrames.size, openFramesBytes)) {
            flushType(Type.FRAME)
        }
        return result
    }

    private fun appendEvent(event: ReplayEvent, reserveHeadroom: Boolean): BudgetAppendResult {
        val activeBudget = budget ?: return BudgetAppendResult.WouldExceed(0, 0, maxFileBytes)
        val result = activeBudget.tryAppendEvent(event, reserveHeadroom = reserveHeadroom)
        if (result !is BudgetAppendResult.Accepted) return result
        val encodedBytes = utf8Size(ReplayJson.format.encodeToString(ReplayEvent.serializer(), event))
        openEvents += event
        openEventsBytes += encodedBytes
        if (event.type == "recordingStopped") {
            hasRecordingStoppedFlag = true
        }
        if (shouldFlush(openEvents.size, openEventsBytes)) {
            flushType(Type.EVENT)
        }
        return result
    }

    private fun appendResource(resource: ReplayResource, reserveHeadroom: Boolean): BudgetAppendResult {
        val activeBudget = budget ?: return BudgetAppendResult.WouldExceed(0, 0, maxFileBytes)
        val result = activeBudget.tryAppendResource(resource, reserveHeadroom = reserveHeadroom)
        if (result !is BudgetAppendResult.Accepted) return result
        val encodedBytes = utf8Size(ReplayJson.format.encodeToString(ReplayResource.serializer(), resource))
        openResources += resource
        openResourcesBytes += encodedBytes
        if (shouldFlush(openResources.size, openResourcesBytes)) {
            flushType(Type.RESOURCE)
        }
        return result
    }

    private fun shouldFlush(itemCount: Int, bytes: Long): Boolean {
        return itemCount >= config.segmentMaxItems || bytes >= config.segmentMaxBytes
    }

    private fun maybeTimedFlush() {
        if (elapsedMs() - lastFlushElapsedMs >= config.flushIntervalMs) {
            flush()
        }
    }

    private fun flushType(type: Type) {
        when (type) {
            Type.FRAME -> {
                if (openFrames.isEmpty()) return
                val payload = ReplayJson.format.encodeToString(
                    ListSerializer(ReplayFrame.serializer()),
                    openFrames.toList(),
                ).toByteArray(Charsets.UTF_8)
                writeSegment(type, payload)
                committedFrameCount += openFrames.size
                openFrames.clear()
                openFramesBytes = 0L
            }
            Type.EVENT -> {
                if (openEvents.isEmpty()) return
                val payload = ReplayJson.format.encodeToString(
                    ListSerializer(ReplayEvent.serializer()),
                    openEvents.toList(),
                ).toByteArray(Charsets.UTF_8)
                writeSegment(type, payload)
                committedEventCount += openEvents.size
                openEvents.clear()
                openEventsBytes = 0L
            }
            Type.RESOURCE -> {
                if (openResources.isEmpty()) return
                val payload = ReplayJson.format.encodeToString(
                    ListSerializer(ReplayResource.serializer()),
                    openResources.toList(),
                ).toByteArray(Charsets.UTF_8)
                writeSegment(type, payload)
                committedResourceCount += openResources.size
                openResources.clear()
                openResourcesBytes = 0L
            }
        }
    }

    private fun writeSegment(type: Type, payload: ByteArray) {
        if (payload.size.toLong() > FileReplaySinkConfig.MAX_SEGMENT_BYTES) {
            markFailed(
                "Segment payload ${payload.size} exceeds hard max ${FileReplaySinkConfig.MAX_SEGMENT_BYTES}",
            )
            return
        }
        val sequence = nextSequence
        nextSequence += 1L
        val encoded = SegmentCodec.encode(sequence, type, payload)
        val subdir = when (type) {
            Type.FRAME -> "frames"
            Type.EVENT -> "events"
            Type.RESOURCE -> "resources"
        }
        val file = File(File(workDir, subdir), "%06d.segment".format(sequence))
        try {
            FileOutputStream(file).use { stream ->
                stream.write(encoded)
                stream.flush()
                stream.fd.sync()
            }
        } catch (error: Exception) {
            markFailed("Failed to write segment ${file.name}", error)
            file.delete()
        }
    }

    private fun checkOpen() {
        check(opened && !closed) { "FileReplaySink is not open" }
    }

    private fun elapsedMs(): Long = (clock.elapsedRealtimeMs() - startElapsedMs.get()).coerceAtLeast(0L)

    private fun utf8Size(text: String): Long = text.toByteArray(Charsets.UTF_8).size.toLong()
}

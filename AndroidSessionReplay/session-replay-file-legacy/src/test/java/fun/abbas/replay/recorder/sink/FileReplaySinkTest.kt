package `fun`.abbas.replay.recorder.sink

import `fun`.abbas.replay.recorder.api.RecordingStopReason
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.writer.ReplayJson
import `fun`.abbas.replay.recorder.writer.ReplayWriterValidator
import `fun`.abbas.replay.recorder.writer.model.FullSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayEvent
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.model.ReplayNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SegmentCodecTest {
    @Test
    fun roundTripPreservesPayload() {
        val payload = """[{"type":"full","timestampMs":1}]""".toByteArray(Charsets.UTF_8)
        val encoded = SegmentCodec.encode(7L, SegmentCodec.Type.FRAME, payload)
        val decoded = SegmentCodec.decode(encoded)
        assertNotNull(decoded)
        assertEquals(7L, decoded!!.sequence)
        assertEquals(SegmentCodec.Type.FRAME, decoded.type)
        assertTrue(payload.contentEquals(decoded.payload))
    }

    @Test
    fun rejectsCrcCorruption() {
        val encoded = SegmentCodec.encode(0L, SegmentCodec.Type.EVENT, byteArrayOf(1, 2, 3)).clone()
        encoded[encoded.lastIndex] = (encoded[encoded.lastIndex] + 1).toByte()
        assertNull(SegmentCodec.decode(encoded))
    }

    @Test
    fun rejectsTruncatedPayload() {
        val encoded = SegmentCodec.encode(0L, SegmentCodec.Type.FRAME, ByteArray(16) { it.toByte() })
        assertNull(SegmentCodec.decode(encoded.copyOf(encoded.size - 3)))
    }

    @Test
    fun rejectsLengthOverflowClaim() {
        val payload = byteArrayOf(9, 9, 9)
        val encoded = SegmentCodec.encode(1L, SegmentCodec.Type.RESOURCE, payload).clone()
        // Overwrite length field (offset 14) to claim more bytes than present.
        encoded[14] = 0
        encoded[15] = 0
        encoded[16] = 0
        encoded[17] = 99
        assertNull(SegmentCodec.decode(encoded))
    }

    @Test
    fun decodeFileMatchesDecodeBytes() {
        val payload = """[{"type":"full","timestampMs":3,"nodes":[]}]""".toByteArray(Charsets.UTF_8)
        val encoded = SegmentCodec.encode(2L, SegmentCodec.Type.FRAME, payload)
        val file = kotlin.io.path.createTempFile(prefix = "seg", suffix = ".segment").toFile()
        try {
            file.writeBytes(encoded)
            val fromFile = SegmentCodec.decode(file)
            val fromBytes = SegmentCodec.decode(encoded)
            assertNotNull(fromFile)
            assertEquals(fromBytes, fromFile)
        } finally {
            file.delete()
        }
    }
}

class FileReplaySinkAssembleTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun flushesMultipleSegmentsAndAssemblesValidV1() {
        val output = ReplayOutput(temp.root, "m2.replay")
        val sink = FileReplaySink(
            output = output,
            maxFileBytes = 8L * 1024L * 1024L,
            finalizationHeadroomBytes = 4_096L,
            maxDurationMs = 60_000L,
            config = FileReplaySinkConfig(segmentMaxBytes = 256L, segmentMaxItems = 2, flushIntervalMs = 60_000L),
        )
        val header = ReplayHeader(
            createdAtMs = 1L,
            screenWidthPx = 100,
            screenHeightPx = 200,
            density = 2.0,
            orientation = "portrait",
            recorderVersion = "test",
        )
        sink.open(header)

        repeat(5) { index ->
            val result = sink.tryAddFullSnapshot(
                timestampMs = index * 10L,
                screenId = "main",
                nodes = listOf(node(index + 1)),
            )
            assertTrue(result.toString(), result is `fun`.abbas.replay.recorder.writer.BudgetAppendResult.Accepted)
        }
        sink.tryAddEvent("recordingStarted", 0L)
        sink.ensureRecordingStopped(RecordingStopReason.UserRequested, 50L)

        val segmentFiles = StreamingV1Assembler.listSegmentFiles(sink.segmentWorkDir)
        assertTrue("expected flushed segments before close", segmentFiles.size >= 2)

        val closed = sink.close(RecordingStopReason.UserRequested)
        assertTrue(closed is SinkResult.Success)
        val success = closed as SinkResult.Success
        assertEquals(5, success.frameCount)
        assertEquals(2, success.eventCount)
        assertTrue(success.stagedJsonFile.isFile)
        val document = ReplayJson.format.decodeFromString(
            `fun`.abbas.replay.recorder.writer.model.ReplayDocument.serializer(),
            success.stagedJsonFile.readText(Charsets.UTF_8),
        )
        assertNull(ReplayWriterValidator.validate(document))
        assertEquals(5, document.frames.size)
        assertTrue(document.frames.all { it is FullSnapshotFrame })
    }

    @Test
    fun assemblerDropsCorruptTailSegment() {
        val workDir = temp.newFolder("segments")
        File(workDir, "frames").mkdirs()
        File(workDir, "events").mkdirs()
        val header = ReplayHeader(
            createdAtMs = 1L,
            screenWidthPx = 10,
            screenHeightPx = 10,
            density = 1.0,
            orientation = "portrait",
            recorderVersion = "test",
        )
        File(workDir, "header.json").writeText(
            ReplayJson.format.encodeToString(ReplayHeader.serializer(), header),
            Charsets.UTF_8,
        )

        val framePayload = ReplayJson.format.encodeToString(
            kotlinx.serialization.builtins.ListSerializer(
                `fun`.abbas.replay.recorder.writer.model.ReplayFrame.serializer(),
            ),
            listOf(
                FullSnapshotFrame(timestampMs = 0L, screenId = "s", nodes = listOf(node(1))),
            ),
        ).toByteArray(Charsets.UTF_8)
        val good = SegmentCodec.encode(0L, SegmentCodec.Type.FRAME, framePayload)
        File(File(workDir, "frames"), "000000.segment").writeBytes(good)

        val eventPayload = ReplayJson.format.encodeToString(
            kotlinx.serialization.builtins.ListSerializer(ReplayEvent.serializer()),
            listOf(ReplayEvent(type = "recordingStarted", timestampMs = 0L)),
        ).toByteArray(Charsets.UTF_8)
        val bad = SegmentCodec.encode(1L, SegmentCodec.Type.EVENT, eventPayload).clone()
        // Corrupt CRC
        bad[bad.lastIndex] = (bad[bad.lastIndex] + 3).toByte()
        File(File(workDir, "events"), "000001.segment").writeBytes(bad)

        val assembled = StreamingV1Assembler(workDir).assemble()
        assertEquals(1, assembled.frames.size)
        assertEquals(0, assembled.events.size)
        assertTrue(assembled.discardedTail)
        assertEquals(0L, assembled.lastSequence)
    }

    @Test
    fun openKeepsOnlyCurrentSegmentInMemoryAcrossFlushes() {
        val output = ReplayOutput(temp.root, "mem.replay")
        val sink = FileReplaySink(
            output = output,
            maxFileBytes = 8L * 1024L * 1024L,
            finalizationHeadroomBytes = 1_024L,
            maxDurationMs = 60_000L,
            config = FileReplaySinkConfig(segmentMaxItems = 1, segmentMaxBytes = 1L, flushIntervalMs = 60_000L),
        )
        sink.open(
            ReplayHeader(
                createdAtMs = 1L,
                screenWidthPx = 10,
                screenHeightPx = 10,
                density = 1.0,
                orientation = "portrait",
                recorderVersion = "test",
            ),
        )
        repeat(20) { index ->
            sink.tryAddFullSnapshot(index.toLong(), "s", listOf(node(1)))
        }
        // After forced flushes, open list should not retain all 20 frames.
        assertTrue(sink.frameCount == 20)
        assertTrue(StreamingV1Assembler.listSegmentFiles(sink.segmentWorkDir).size >= 19)
        sink.ensureRecordingStopped(RecordingStopReason.UserRequested, 20L)
        val result = sink.close(RecordingStopReason.UserRequested)
        assertTrue(result is SinkResult.Success)
        assertEquals(20, (result as SinkResult.Success).frameCount)
        val promoted = `fun`.abbas.replay.recorder.writer.AtomicReplayFileWriter(8L * 1024L * 1024L)
            .promoteStagedJson(result.stagedJsonFile, output)
        assertTrue(promoted.isSuccess)
        assertTrue(output.finalFile.isFile && output.finalFile.length() > 0L)
    }

    private fun node(id: Int) = ReplayNode(
        id = id.toLong(),
        type = "android.view.View",
        left = 0.0,
        top = 0.0,
        right = 10.0,
        bottom = 10.0,
        visibility = "visible",
        alpha = 1.0,
    )
}

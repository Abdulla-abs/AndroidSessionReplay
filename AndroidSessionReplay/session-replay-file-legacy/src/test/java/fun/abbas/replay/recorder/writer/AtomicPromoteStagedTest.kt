package `fun`.abbas.replay.recorder.writer

import `fun`.abbas.replay.recorder.api.RecorderError
import `fun`.abbas.replay.recorder.api.RecordingStopReason
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.sink.FakeReplayClock
import `fun`.abbas.replay.recorder.sink.FileReplaySink
import `fun`.abbas.replay.recorder.sink.FileReplaySinkConfig
import `fun`.abbas.replay.recorder.sink.SinkResult
import `fun`.abbas.replay.recorder.writer.model.FullSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.model.ReplayNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FileReplaySinkConfigHardCapTest {
    @Test
    fun rejectsSegmentMaxBytesAboveHardCap() {
        try {
            FileReplaySinkConfig(segmentMaxBytes = FileReplaySinkConfig.MAX_SEGMENT_BYTES + 1L)
            fail("expected IllegalArgumentException")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message!!.contains("hard max"))
        }
    }

    @Test
    fun acceptsSegmentMaxBytesAtHardCap() {
        val config = FileReplaySinkConfig(segmentMaxBytes = FileReplaySinkConfig.MAX_SEGMENT_BYTES)
        assertEquals(FileReplaySinkConfig.MAX_SEGMENT_BYTES, config.segmentMaxBytes)
    }
}

class AtomicPromoteStagedTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun promotePreservesExistingFinalWhenStagedIsCorrupt() {
        val output = ReplayOutput(temp.root, "session.replay")
        val writer = AtomicReplayFileWriter(maxFileBytes = 1024L * 1024L)
        val good = writer.write(validDoc(), output)
        assertTrue(good.isSuccess)
        val finalBytes = output.finalFile.readBytes()

        val staged = output.tempFile
        staged.writeText("""{"format":"android-session-replay","version":1""")
        val promote = writer.promoteStagedJson(staged, output)
        assertTrue(promote.isFailure)
        assertTrue(promote.exceptionOrNull() is RecorderError.IntegrityFailed ||
            promote.exceptionOrNull() is RecorderError.WriteFailed)
        assertTrue(output.finalFile.exists())
        assertTrue(finalBytes.contentEquals(output.finalFile.readBytes()))
        assertTrue("corrupt temp should be retained for recovery", output.tempFile.exists())
    }

    @Test
    fun promoteRejectsWhenStagedExceedsMaxFileBytes() {
        val output = ReplayOutput(temp.root, "limit.replay")
        val staged = output.tempFile
        staged.writeBytes(ByteArray(64) { 1 })
        val promote = AtomicReplayFileWriter(maxFileBytes = 16).promoteStagedJson(staged, output)
        assertTrue(promote.isFailure)
        assertTrue(promote.exceptionOrNull() is RecorderError.LimitExceeded)
        assertFalse(output.finalFile.exists())
        assertTrue(staged.exists())
    }

    @Test
    fun promoteRejectsTruncatedStagedJsonAndKeepsTemp() {
        val output = ReplayOutput(temp.root, "trunc.replay")
        val staged = output.tempFile
        staged.writeText("""{"format":"android-session-replay","version":1,"header":{""")
        val promote = AtomicReplayFileWriter(maxFileBytes = 1024L * 1024L).promoteStagedJson(staged, output)
        assertTrue(promote.isFailure)
        assertFalse(output.finalFile.exists())
        assertTrue(output.tempFile.exists())
    }

    @Test
    fun zeroCopyPromoteWhenStagedIsAlreadyTemp() {
        val output = ReplayOutput(temp.root, "zerocopy.replay")
        val sink = FileReplaySink(
            output = output,
            maxFileBytes = 8L * 1024L * 1024L,
            finalizationHeadroomBytes = 1024L,
            maxDurationMs = 60_000L,
            config = FileReplaySinkConfig(segmentMaxItems = 2, flushIntervalMs = 60_000L),
        )
        sink.open(header())
        sink.tryAddFullSnapshot(0L, "s", listOf(node(1)))
        sink.ensureRecordingStopped(RecordingStopReason.UserRequested, 1L)
        val closed = sink.close(RecordingStopReason.UserRequested)
        assertTrue(closed is SinkResult.Success)
        val success = closed as SinkResult.Success
        assertEquals(output.tempFile.canonicalFile, success.stagedJsonFile.canonicalFile)

        val promote = AtomicReplayFileWriter(maxFileBytes = 8L * 1024L * 1024L)
            .promoteStagedJson(success.stagedJsonFile, output)
        assertTrue(promote.isSuccess)
        assertTrue(output.finalFile.isFile && output.finalFile.length() > 0L)
        assertFalse("temp should be consumed by atomic replace", output.tempFile.exists())
        assertNullValidate(output.finalFile)
    }

    private fun assertNullValidate(file: File) {
        val document = ReplayJson.format.decodeFromString(
            `fun`.abbas.replay.recorder.writer.model.ReplayDocument.serializer(),
            file.readText(Charsets.UTF_8),
        )
        assertEquals(null, ReplayWriterValidator.validate(document))
    }

    private fun validDoc() = `fun`.abbas.replay.recorder.writer.model.ReplayDocument(
        format = ReplayWriterValidator.FORMAT,
        version = ReplayWriterValidator.VERSION,
        header = header(),
        frames = listOf(FullSnapshotFrame(timestampMs = 0L, screenId = "s", nodes = listOf(node(1)))),
        events = listOf(`fun`.abbas.replay.recorder.writer.model.ReplayEvent("recordingStarted", 0L)),
    )

    private fun header() = ReplayHeader(
        createdAtMs = 1L,
        screenWidthPx = 10,
        screenHeightPx = 10,
        density = 1.0,
        orientation = "portrait",
        recorderVersion = "test",
    )

    private fun node(id: Long) = ReplayNode(
        id = id,
        type = "android.view.View",
        left = 0.0,
        top = 0.0,
        right = 10.0,
        bottom = 10.0,
        visibility = "visible",
        alpha = 1.0,
    )
}

class FastFiveMinuteVolumeSinkTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun injectsFiveMinuteEquivalentFramesWithoutWaiting() {
        val output = ReplayOutput(temp.root, "fast5m.replay")
        val clock = FakeReplayClock()
        val sink = FileReplaySink(
            output = output,
            maxFileBytes = 32L * 1024L * 1024L,
            finalizationHeadroomBytes = 4_096L,
            maxDurationMs = 300_000L,
            config = FileReplaySinkConfig(
                segmentMaxBytes = FileReplaySinkConfig.MAX_SEGMENT_BYTES,
                segmentMaxItems = 8,
                flushIntervalMs = 250L,
            ),
            clock = clock,
        )
        sink.open(
            ReplayHeader(
                createdAtMs = 1L,
                screenWidthPx = 1080,
                screenHeightPx = 1920,
                density = 2.0,
                orientation = "portrait",
                recorderVersion = "test",
            ),
        )

        // ~5 minutes at 1 full snapshot / second, without real wall-clock wait.
        val frameCount = 300
        val nodes = listOf(node(1), node(2), node(3))
        repeat(frameCount) { index ->
            clock.advanceBy(1_000L)
            val result = sink.tryAddFullSnapshot(
                timestampMs = index * 1_000L,
                screenId = "Performance",
                nodes = nodes,
            )
            assertTrue(result.toString(), result is BudgetAppendResult.Accepted)
        }
        sink.ensureRecordingStopped(RecordingStopReason.UserRequested, 300_000L)
        val closed = sink.close(RecordingStopReason.UserRequested)
        assertTrue(closed is SinkResult.Success)
        val success = closed as SinkResult.Success
        assertEquals(frameCount, success.frameCount)
        assertTrue(success.bytesWritten > 0L)

        val promote = AtomicReplayFileWriter(maxFileBytes = 32L * 1024L * 1024L)
            .promoteStagedJson(success.stagedJsonFile, output)
        assertTrue(promote.isSuccess)
        val document = ReplayJson.format.decodeFromString(
            `fun`.abbas.replay.recorder.writer.model.ReplayDocument.serializer(),
            output.finalFile.readText(Charsets.UTF_8),
        )
        assertEquals(null, ReplayWriterValidator.validate(document))
        assertEquals(frameCount, document.frames.size)
    }

    private fun node(id: Long) = ReplayNode(
        id = id,
        type = "android.view.View",
        left = 0.0,
        top = 0.0,
        right = 10.0,
        bottom = 10.0,
        visibility = "visible",
        alpha = 1.0,
    )
}

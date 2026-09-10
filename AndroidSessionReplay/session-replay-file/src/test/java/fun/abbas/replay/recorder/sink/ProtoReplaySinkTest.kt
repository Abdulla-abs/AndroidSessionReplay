package `fun`.abbas.replay.recorder.sink

import `fun`.abbas.replay.recorder.api.RecordingStopReason
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.writer.AtomicReplayFileWriter
import `fun`.abbas.replay.recorder.writer.ProtoReplayIntegrityChecker
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.model.ReplayNode
import `fun`.abbas.replay.recorder.writer.protobuf.ProtoFramedDocumentCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.FileInputStream

class ProtoReplaySinkTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun writesFramedProtobufAndPromotes() {
        val output = ReplayOutput(temp.root, "session.replay.pb")
        val sink = ProtoReplaySink(
            output = output,
            maxFileBytes = 1024 * 1024L,
            finalizationHeadroomBytes = 8 * 1024L,
            maxDurationMs = 60_000L,
            runId = "proto-sink-1",
        )
        sink.open(
            ReplayHeader(
                createdAtMs = 1L,
                screenWidthPx = 1080,
                screenHeightPx = 2400,
                density = 2.0,
                orientation = "portrait",
                recorderVersion = "0.1.2",
            ),
        )
        val append = sink.tryAddFullSnapshot(
            timestampMs = 0L,
            screenId = "home",
            nodes = listOf(
                ReplayNode(
                    id = 1L,
                    type = "container",
                    left = 0.0,
                    top = 0.0,
                    right = 10.0,
                    bottom = 10.0,
                    visibility = "visible",
                    alpha = 1.0,
                ),
            ),
        )
        assertTrue(append.toString().contains("Accepted") || append is `fun`.abbas.replay.recorder.writer.BudgetAppendResult.Accepted)
        sink.ensureRecordingStopped(RecordingStopReason.UserRequested, timestampMs = 10L)

        val result = sink.close(RecordingStopReason.UserRequested)
        assertTrue(result is SinkResult.Success)
        val success = result as SinkResult.Success
        assertTrue(success.stagedFile.isFile)
        assertTrue(success.frameCount >= 1)

        val promoted = AtomicReplayFileWriter(1024 * 1024L)
            .promoteStaged(success.stagedFile, output)
        assertTrue(promoted.isSuccess)
        assertTrue(output.finalFile.isFile)
        assertTrue(ProtoReplayIntegrityChecker(1024 * 1024L).check(output.finalFile).isSuccess)

        val document = FileInputStream(output.finalFile).use { ProtoFramedDocumentCodec.decode(it) }
        assertEquals(1, document.frames.size)
        assertEquals("home", (document.frames.first() as `fun`.abbas.replay.recorder.writer.model.FullSnapshotFrame).screenId)
    }
}

package `fun`.abbas.replay.recorder.sink

import `fun`.abbas.replay.recorder.api.RecordingStopReason
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.writer.BudgetAppendResult
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.model.ReplayNode
import `fun`.abbas.replay.recorder.writer.model.ReplayWindowSnapshot
import `fun`.abbas.replay.recorder.writer.model.SceneSnapshotFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SceneSnapshotSinkTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun fileSinkWritesSceneSnapshotFrame() {
        val output = ReplayOutput(temp.root, "scene.replay")
        val sink = FileReplaySink(
            output = output,
            maxFileBytes = 2L * 1024L * 1024L,
            finalizationHeadroomBytes = 64L * 1024L,
            maxDurationMs = 60_000L,
        )
        sink.open(header())
        val result = sink.tryAddSceneSnapshot(
            timestampMs = 0L,
            windows = listOf(
                ReplayWindowSnapshot(
                    id = "activity:demo",
                    name = "Demo",
                    windowType = "activity",
                    zIndex = 0,
                    nodes = listOf(node(1)),
                ),
                ReplayWindowSnapshot(
                    id = "dialog:Confirm:1",
                    name = "Confirm",
                    windowType = "dialog",
                    zIndex = 1,
                    dimAmount = 0.5,
                    nodes = listOf(node(2)),
                ),
            ),
        )
        assertTrue(result is BudgetAppendResult.Accepted)
        assertTrue(sink.hasFullSnapshot)
        when (val closed = sink.close(RecordingStopReason.UserRequested)) {
            is SinkResult.Success -> {
                val text = closed.stagedFile.readText(Charsets.UTF_8)
                assertTrue(text.contains("\"version\":2"))
                assertTrue(text.contains("\"type\":\"scene\""))
                assertTrue(text.contains("dialog:Confirm:1"))
            }
            is SinkResult.Failure -> error(closed.failure.message)
        }
    }

    @Test
    fun sceneFrameRoundTripsThroughJsonModel() {
        val frame = SceneSnapshotFrame(
            timestampMs = 12L,
            windows = listOf(
                ReplayWindowSnapshot(id = "a", nodes = listOf(node(1))),
            ),
        )
        val encoded = `fun`.abbas.replay.recorder.writer.ReplayJson.format
            .encodeToString(`fun`.abbas.replay.recorder.writer.model.ReplayFrame.serializer(), frame)
        val decoded = `fun`.abbas.replay.recorder.writer.ReplayJson.format
            .decodeFromString(`fun`.abbas.replay.recorder.writer.model.ReplayFrame.serializer(), encoded)
        assertEquals(frame, decoded)
    }

    private fun header() = ReplayHeader(
        createdAtMs = 0L,
        screenWidthPx = 1080,
        screenHeightPx = 1920,
        density = 2.0,
        orientation = "portrait",
        recorderVersion = "test",
    )

    private fun node(id: Long) = ReplayNode(
        id = id,
        type = "View",
        left = 0.0,
        top = 0.0,
        right = 10.0,
        bottom = 10.0,
        visibility = "visible",
        alpha = 1.0,
    )
}

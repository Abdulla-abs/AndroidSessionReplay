package `fun`.abbas.replay.recorder.writer

import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.writer.model.FullSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import `fun`.abbas.replay.recorder.writer.model.ReplayEvent
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.model.ReplayNode
import java.io.File

/**
 * Helpers for API 19 smoke / manual recovery drills. Writes pending artifacts only
 * (does not promote to final).
 */
object LegacyPendingFixtures {
    fun writeValidReplayTemp(
        directory: File,
        fileName: String = "smoke-valid.replay",
        createdAtMs: Long = System.currentTimeMillis(),
        screenWidthPx: Int = 1080,
        screenHeightPx: Int = 1920,
        density: Double = 2.0,
    ): File {
        directory.mkdirs()
        val output = ReplayOutput(directory, fileName)
        val document = ReplayDocument(
            format = ReplayWriterValidator.FORMAT,
            version = ReplayWriterValidator.VERSION,
            header = ReplayHeader(
                createdAtMs = createdAtMs,
                screenWidthPx = screenWidthPx,
                screenHeightPx = screenHeightPx,
                density = density,
                orientation = "portrait",
                recorderVersion = "legacy-smoke",
            ),
            frames = listOf(
                FullSnapshotFrame(
                    timestampMs = 0L,
                    screenId = "Main",
                    nodes = listOf(
                        ReplayNode(
                            id = 1L,
                            type = "container",
                            left = 0.0,
                            top = 0.0,
                            right = 100.0,
                            bottom = 100.0,
                            visibility = "visible",
                            alpha = 1.0,
                        ),
                    ),
                ),
            ),
            events = listOf(ReplayEvent(type = "recordingStarted", timestampMs = 0L)),
        )
        output.tempFile.writeText(
            ReplayJson.format.encodeToString(ReplayDocument.serializer(), document),
        )
        return output.tempFile
    }

    fun writeCorruptReplayTemp(
        directory: File,
        fileName: String = "smoke-corrupt.replay",
    ): File {
        directory.mkdirs()
        val output = ReplayOutput(directory, fileName)
        output.tempFile.writeText("""{"format":"android-session-replay","version":1""")
        return output.tempFile
    }
}

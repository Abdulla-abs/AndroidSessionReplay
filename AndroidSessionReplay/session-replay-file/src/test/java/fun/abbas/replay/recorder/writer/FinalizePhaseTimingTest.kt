package `fun`.abbas.replay.recorder.writer

import `fun`.abbas.replay.recorder.writer.model.FullSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayEvent
import `fun`.abbas.replay.recorder.writer.model.ReplayFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.model.ReplayNode
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream

/**
 * Lightweight host-side phase timing for plaintext finalize components.
 *
 * Not a device gate. Used once to decide whether further finalize optimization is warranted.
 * Mirrors promoteValidatedTemp: integrity(temp) + rename + integrity(final).
 */
class FinalizePhaseTimingTest {
    @Test
    fun profileFiveMibPhases_andPrintBreakdown() {
        val dir = kotlin.io.path.createTempDirectory(prefix = "finalize-phase").toFile()
        try {
            val writeStart = System.nanoTime()
            val file = writeLargeReplay(dir, minBytes = 5L * 1024 * 1024)
            val writeMs = elapsedMs(writeStart)
            assertTrue(file.length() >= 5L * 1024 * 1024)

            val maxBytes = file.length() + 1024
            val streaming = StreamingReplayIntegrityChecker(maxBytes)
            val full = FullReplayIntegrityChecker(maxBytes)

            // Warmup (class load / JIT); discarded from report.
            streaming.check(file).getOrThrow()

            val integrity1Start = System.nanoTime()
            streaming.check(file).getOrThrow()
            val integrity1Ms = elapsedMs(integrity1Start)

            val renameStart = System.nanoTime()
            val promoted = File(dir, "promoted.replay")
            assertTrue(file.renameTo(promoted) || (file.copyTo(promoted, overwrite = true).exists() && file.delete()))
            val renameMs = elapsedMs(renameStart)

            val integrity2Start = System.nanoTime()
            streaming.check(promoted).getOrThrow()
            val integrity2Ms = elapsedMs(integrity2Start)

            val fullStart = System.nanoTime()
            full.check(promoted).getOrThrow()
            val fullMs = elapsedMs(fullStart)

            val promoteLikeMs = integrity1Ms + renameMs + integrity2Ms
            val report = buildString {
                appendLine("FinalizePhaseTiming (~5 MiB host JVM)")
                appendLine("fileBytes=${promoted.length()}")
                appendLine("jsonAssembleWriteMs=$writeMs")
                appendLine("streamingIntegrityTempMs=$integrity1Ms")
                appendLine("renameMs=$renameMs")
                appendLine("streamingIntegrityFinalMs=$integrity2Ms")
                appendLine("promoteLikeTotalMs=$promoteLikeMs (temp check + rename + final check)")
                appendLine("fullIntegrityOnceMs=$fullMs")
            }
            println(report)

            val outDir = File("build/performance-summaries").also { it.mkdirs() }
            File(outDir, "finalize-phase-timing-5mib.txt").writeText(report)

            // Sanity: dual streaming integrity should dominate rename; write is separate sink.close phase.
            assertTrue("rename should be negligible vs integrity", renameMs < integrity1Ms)
            assertTrue("streaming integrity should finish", integrity1Ms > 0L && integrity2Ms > 0L)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun elapsedMs(startedAtNs: Long): Long =
        ((System.nanoTime() - startedAtNs) / 1_000_000L).coerceAtLeast(0L)

    private fun writeLargeReplay(dir: File, minBytes: Long): File {
        val file = File(dir, "large.replay")
        val header = ReplayHeader(
            createdAtMs = 1,
            screenWidthPx = 1080,
            screenHeightPx = 2400,
            density = 3.0,
            orientation = "portrait",
            recorderVersion = "phase-timing",
        )
        val textChunk = "あいうえお".repeat(200)
        var bytesWritten = 0L
        var frameIndex = 0
        BufferedOutputStream(FileOutputStream(file), 64 * 1024).use { out ->
            fun write(s: String) {
                val bytes = s.toByteArray(Charsets.UTF_8)
                out.write(bytes)
                bytesWritten += bytes.size
            }
            write("""{"format":"${ReplayWriterValidator.FORMAT}","version":${ReplayWriterValidator.VERSION},"header":""")
            write(ReplayJson.format.encodeToString(ReplayHeader.serializer(), header))
            write(""","frames":[""")
            while (bytesWritten < minBytes || frameIndex < 2) {
                if (frameIndex > 0) write(",")
                val node = ReplayNode(
                    id = 1,
                    parentId = null,
                    type = "text",
                    left = 0.0,
                    top = 0.0,
                    right = 100.0,
                    bottom = 200.0,
                    visibility = "visible",
                    alpha = 1.0,
                    text = "$textChunk-$frameIndex",
                )
                write(
                    ReplayJson.format.encodeToString(
                        ReplayFrame.serializer(),
                        FullSnapshotFrame(timestampMs = frameIndex.toLong(), nodes = listOf(node)),
                    ),
                )
                frameIndex++
                if (frameIndex > 1_000_000) error("failed to reach minBytes")
            }
            write("""],"events":[""")
            write(
                ReplayJson.format.encodeToString(
                    ReplayEvent.serializer(),
                    ReplayEvent(type = "recordingStarted", timestampMs = 0),
                ),
            )
            write("""],"resources":[]}""")
            out.flush()
        }
        return file
    }
}

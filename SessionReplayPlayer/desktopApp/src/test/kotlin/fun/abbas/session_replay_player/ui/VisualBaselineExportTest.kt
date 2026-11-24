package `fun`.abbas.session_replay_player.ui

import `fun`.abbas.replay.format.VisualCompletion
import `fun`.abbas.replay.format.VisualEndReason
import `fun`.abbas.replay.format.VisualPaint
import `fun`.abbas.replay.format.VisualRecordingReader
import `fun`.abbas.replay.importer.LegacyReplayImporter
import `fun`.abbas.session_replay_player.replay.source.ReplayContainerDetector
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class VisualBaselineExportTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun exportImageTimelines() = runBlocking {
        val root = System.getenv("VSC3_BASELINE_DIR")
        assumeTrue("Set VSC3_BASELINE_DIR to export image timelines", !root.isNullOrBlank())
        val runs = checkNotNull(File(checkNotNull(root)).listFiles()).filter { it.resolve("metrics.json").isFile }
        assertTrue(runs.isNotEmpty())
        for (run in runs) {
            val vsc3 = run.resolve("recording.vsc3")
            val protobuf = run.resolve("recording.replay.pb")
            val source = when {
                vsc3.isFile -> vsc3
                protobuf.isFile -> convertProtobuf(protobuf)
                else -> continue
            }
            VisualRecordingReader.openForRecovery(source).use { reader ->
                assertEquals(VisualCompletion.Finished(VisualEndReason.Stopped), reader.completion, run.name)
                val times = (0L..reader.durationMs step 20L).toMutableList()
                if (times.last() < reader.durationMs) times.add(reader.durationMs)
                val resources = HashSet<Long>()
                val pngDigests = sortedSetOf<String>()
                val sha256 = MessageDigest.getInstance("SHA-256")
                val rows = times.map { time ->
                    val images = reader.sceneAt(time)?.windows.orEmpty().flatMap { window ->
                        window.elements.mapNotNull { it.paint as? VisualPaint.Image }
                    }
                    for (image in images) {
                        val offset = image.resource ?: continue
                        if (resources.add(offset)) {
                            pngDigests += Base64.getEncoder().encodeToString(sha256.digest(reader.readPng(offset)))
                        }
                    }
                    JsonArray(listOf(JsonPrimitive(time), JsonPrimitive(images.size), JsonPrimitive(images.count { it.resource != null })))
                }
                run.resolve("image-timeline.json").writeText(JsonArray(rows).toString())
                run.resolve("png-sha256.txt").writeText(pngDigests.joinToString("\n", postfix = "\n"))
            }
        }
    }

    private suspend fun convertProtobuf(source: File): File {
        val document = ReplayContainerDetector.decodeDocument(source).getOrThrow()
        val signature = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
        val images = document.resources.filter { it.type == "image" }
        var bytes = 0L
        var repeatedBytes = 0L
        val distinct = HashSet<String>()
        val sha256 = MessageDigest.getInstance("SHA-256")
        for (image in images) {
            assertEquals("image/png", image.mimeType, source.parentFile.name)
            assertTrue(image.width in 1..256 && image.height in 1..256, source.parentFile.name)
            val raw = Base64.getDecoder().decode(checkNotNull(image.data))
            assertTrue(raw.copyOf(signature.size).contentEquals(signature), source.parentFile.name)
            bytes += raw.size
            if (!distinct.add(Base64.getEncoder().encodeToString(sha256.digest(raw)))) repeatedBytes += raw.size
        }
        source.parentFile.resolve("recording-counts.json").writeText(buildJsonObject {
            put("resourceCount", images.size)
            put("resourceBytes", bytes)
            put("repeatedResourceBytes", repeatedBytes)
            put("eventCount", document.events.size)
        }.toString())
        val destination = folder.newFolder().resolve("converted.vsc3")
        LegacyReplayImporter.convert(source, destination)
        return destination
    }
}

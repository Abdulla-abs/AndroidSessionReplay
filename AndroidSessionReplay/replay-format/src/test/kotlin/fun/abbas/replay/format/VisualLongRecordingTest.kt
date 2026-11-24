package `fun`.abbas.replay.format

import java.io.File
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VisualLongRecordingTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun deviceRecordingUsesBoundedCachesAcrossHistoricalSeeks() {
        val path = System.getenv("VSC3_LONG_RECORDING")
        assumeTrue("Set VSC3_LONG_RECORDING to validate a device recording", !path.isNullOrBlank())
        val file = File(checkNotNull(path))
        val census = countRecords(file)
        assertTrue(census.checkpoints.size > 64)
        assertTrue(census.resources > 256)
        assertTrue(census.indexPages > 8 && census.indexLevel >= 2 && census.spilledPages > 8)
        assertTrue(census.scenes - census.emptyScenes >= 5_000)
        assertTrue("Last observed list position ${census.maxRow}", census.maxRow >= 1_000)

        VisualRecordingReader.openForRecovery(file).use { reader ->
            assertEquals(VisualCompletion.Finished(VisualEndReason.Stopped), reader.completion)
            assertTrue(reader.durationMs >= 600_000)
            assertEquals(census.commits, reader.commitCount)
            assertEquals(listOf("long-start", "long-stop"), buildList { reader.forEachEvent { add(it.name) } })
        }
        val times = census.checkpoints.zipWithNext().flatMap { (start, end) ->
            listOf(start, start + (end - start) / 2)
        } + census.checkpoints.last()
        val expected = VisualRecordingReader.open(file).use { reader ->
            times.associateWith(reader::sceneAt)
        }
        var peakIndexPages = 0
        var peakResourceProofs = 0
        VisualRecordingReader.open(file).use { reader ->
            for (time in times.shuffled(Random(19))) {
                val scene = reader.sceneAt(time)
                assertNotNull(scene)
                assertEquals("Scene at ${time}ms", expected.getValue(time), scene)
                peakIndexPages = maxOf(peakIndexPages, reader.cachedIndexPages)
                peakResourceProofs = maxOf(peakResourceProofs, reader.cachedResourceProofs)
            }
        }
        assertEquals(8, peakIndexPages)
        assertEquals(256, peakResourceProofs)
        println("${census.commits} commits, ${census.scenes} scene transactions (${census.emptyScenes} empty), " +
            "last observed row ${census.maxRow}, " +
            "${census.checkpoints.size} checkpoints, ${census.resources} PNG blocks, " +
            "${census.indexPages} index pages (${census.spilledPages} written during recording), " +
            "root level ${census.indexLevel}, peak caches $peakIndexPages index pages and $peakResourceProofs resource proofs")
    }

    @Test
    fun recoveryCompactsAnchorsPastTheirLimit() {
        val file = folder.newFile()
        val base = VisualScene(200, 200, emptyList())
        val count = 1_025
        VisualRecordingWriter(file, 2_000_000).use { writer ->
            repeat(count) { index ->
                writer.appendScene(index * 3_001L, base.copy(width = 200 + index))
                assertTrue(writer.pendingIndexEntries <= 7 * 4)
            }
        }
        VisualRecordingReader.openForRecovery(file).use { reader ->
            assertEquals(VisualCompletion.RecoveredPartial, reader.completion)
            assertEquals(count.toLong(), reader.commitCount)
            assertTrue(reader.recoveryAnchorCount in 1..512)
            for (index in listOf(1_024, 5, 511, 512, 513, 0, 1_023)) {
                assertEquals(base.copy(width = 200 + index), reader.sceneAt(index * 3_001L))
            }
        }
    }

    private fun countRecords(file: File): Census = VisualBlockInput.open(file, null).use { input ->
        val result = Census()
        val end = input.length()
        var scene: VisualScene? = null
        var pagesAtLastCommit = 0
        while (input.filePointer < end) {
            val offset = input.filePointer
            val type = input.readUnsignedByte()
            input.seek(offset)
            when (type) {
                INDEX -> {
                    result.indexPages++
                    val block = input.readBlock(end)
                    result.indexLevel = maxOf(result.indexLevel, block.indexPage(offset).level)
                }
                END -> {
                    input.readBlock(end)
                    assertEquals(end, input.filePointer)
                }
                else -> {
                    val transaction = input.readTransaction(offset, end)
                    result.commits++
                    if (transaction.resource != null) result.resources++
                    transaction.scene?.let { bytes ->
                        result.scenes++
                        val next = if (transaction.checkpoint) {
                            result.checkpoints += transaction.commit.time
                            decodeScene(bytes)
                        } else decodeDelta(checkNotNull(scene), bytes)
                        if (next.windows.all { it.elements.isEmpty() }) result.emptyScenes++
                        for (window in next.windows) for (element in window.elements) {
                            val text = (element.paint as? VisualPaint.Text)?.text ?: continue
                            if (text.startsWith("Native row ")) {
                                val row = text.removePrefix("Native row ").toIntOrNull() ?: continue
                                result.maxRow = maxOf(result.maxRow, row)
                            }
                        }
                        scene = next
                    }
                    pagesAtLastCommit = result.indexPages
                }
            }
        }
        result.spilledPages = pagesAtLastCommit
        result
    }

    private class Census {
        val checkpoints = ArrayList<Long>()
        var commits = 0L
        var scenes = 0
        var emptyScenes = 0
        var maxRow = 0
        var resources = 0
        var indexPages = 0
        var spilledPages = 0
        var indexLevel = 0
    }
}

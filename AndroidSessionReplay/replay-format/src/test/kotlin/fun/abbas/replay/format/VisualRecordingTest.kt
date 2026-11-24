package `fun`.abbas.replay.format

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import javax.imageio.ImageIO
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VisualRecordingTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun eventGoldenVector() {
        val golden = (
            "415352565343330104000000000700000007359b239900000003676f21" +
                "05000000001c0000001ce47704650000000000000001000000000000007d0000000000000008208ddc1f" +
                "060000000029000000294e147a520000000000000001000000000000007d000000000000001d" +
                "0000000000000000000000000000000001"
            ).chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val file = folder.newFile()
        VisualRecordingWriter(file, 1024).use {
            it.appendEvent(125, "go!")
            it.finish(VisualEndReason.Stopped)
        }
        assertArrayEquals(golden, file.readBytes())
        VisualRecordingReader.open(file).use {
            assertEquals(VisualCompletion.Finished(VisualEndReason.Stopped), it.completion)
            assertEquals(listOf(VisualEvent(125, "go!")), buildList { it.forEachEvent(::add) })
        }
    }

    @Test
    fun readsFirstRevisionGoldenVector() {
        val file = folder.newFile()
        file.writeBytes((
            "415352565343330a04000000000700000007359b239900000003676f21" +
                "05000000001c0000001ce47704650000000000000001000000000000007d0000000000000008208ddc1f" +
                "06000000001900000019cd3dd85f0000000000000001000000000000007d000000000000001d01"
            ).chunked(2).map { it.toInt(16).toByte() }.toByteArray())
        VisualRecordingReader.open(file).use {
            assertEquals(VisualCompletion.Finished(VisualEndReason.Stopped), it.completion)
            assertEquals(listOf(VisualEvent(125, "go!")), buildList { it.forEachEvent(::add) })
        }
    }

    @Test
    fun imageFirstAppearsWithItsCommitAndCanBeReadAfterSeekingBack() {
        val file = folder.newFile()
        val png = png()
        val pending = scene(VisualPaint.Image(null))
        val offset = VisualRecordingWriter(file, 16_384).use {
            it.appendScene(10, pending)
            val offset = it.appendScene(20, pending, VisualRecordingWriter.NewImage(9, png))
            it.appendEvent(25, "between")
            it.appendScene(30, scene(VisualPaint.Redaction))
            assertThrows(IllegalArgumentException::class.java) {
                it.appendScene(35, scene(VisualPaint.Image(offset)))
            }
            it.finish(VisualEndReason.Stopped)
            checkNotNull(offset)
        }
        VisualRecordingReader.open(file).use {
            assertNull(it.sceneAt(9))
            assertEquals(pending, it.sceneAt(10))
            assertEquals(scene(VisualPaint.Image(offset)), it.sceneAt(25))
            assertEquals(scene(VisualPaint.Redaction), it.sceneAt(30))
            assertEquals(scene(VisualPaint.Image(offset)), it.sceneAt(20))
            assertArrayEquals(png, it.readPng(offset))
        }
    }

    @Test
    fun everyTruncationAfterFirstCommitExposesOnlyCommittedState() {
        val file = folder.newFile()
        val beforeImage: Long
        val afterImage: Long
        VisualRecordingWriter(file, 16_384).use {
            it.appendScene(0, scene(VisualPaint.Image(null)))
            beforeImage = file.length()
            it.appendScene(100, scene(VisualPaint.Image(null)), VisualRecordingWriter.NewImage(9, png()))
            afterImage = file.length()
            it.finish(VisualEndReason.Stopped)
        }
        val complete = file.readBytes()
        for (length in beforeImage.toInt() until complete.size) {
            file.writeBytes(complete.copyOf(length))
            VisualRecordingReader.open(file).use {
                assertEquals(VisualCompletion.RecoveredPartial, it.completion)
                val imageCommitted = length >= afterImage
                assertEquals(if (imageCommitted) afterImage else beforeImage, it.committedBytes)
                val image = it.sceneAt(100)?.windows?.single()?.elements?.single()?.paint as VisualPaint.Image
                assertEquals(imageCommitted, image.resource != null)
            }
        }
    }

    @Test
    fun corruptedBlockRecoversAndUnknownValidTypeRejects() {
        val file = folder.newFile()
        val start: Long
        VisualRecordingWriter(file, 16_384).use {
            it.appendEvent(1, "first")
            start = file.length()
            it.appendEvent(2, "second")
            it.finish(VisualEndReason.Stopped)
        }
        RandomAccessFile(file, "rw").use {
            it.seek(start + BLOCK_HEADER)
            it.writeByte(99)
        }
        VisualRecordingReader.open(file).use {
            assertEquals(VisualCompletion.RecoveredPartial, it.completion)
            assertEquals(start, it.committedBytes)
        }
        RandomAccessFile(file, "rw").use {
            it.seek(start)
            makeBlock(99, byteArrayOf(1)).write(it)
        }
        assertThrows(UnsupportedVisualReplay::class.java) { VisualRecordingReader.open(file).close() }
    }

    @Test
    fun pngWithInvalidChunkChecksumCannotBeCommitted() {
        val file = folder.newFile()
        val corrupted = png().also { it[it.lastIndex] = 0 }
        VisualRecordingWriter(file, 16_384).use {
            it.appendScene(0, scene(VisualPaint.Image(null)))
            val before = file.length()
            assertThrows(CorruptReplay::class.java) {
                it.appendScene(100, scene(VisualPaint.Image(null)), VisualRecordingWriter.NewImage(9, corrupted))
            }
            assertEquals(before, file.length())
            it.finish(VisualEndReason.Stopped)
        }
    }

    @Test
    fun limitReservesEndAndKeepsTheCommittedPrefix() {
        val file = folder.newFile()
        VisualRecordingWriter(file, 128).use {
            it.appendEvent(1, "first")
            assertThrows(VisualFileLimit::class.java) { it.appendEvent(2, "second") }
            it.finish(VisualEndReason.LimitReached)
        }
        VisualRecordingReader.open(file).use {
            assertEquals(VisualCompletion.Finished(VisualEndReason.LimitReached), it.completion)
            assertEquals(1L, it.commitCount)
            assertEquals(1L, it.durationMs)
        }
    }

    @Test
    fun largeCompressedCheckpointAndIndexedDeltasRoundTrip() {
        val file = folder.newFile()
        val text = VisualPaint.Text("内容".repeat(10_000), -1, 14.25f, 18.75f, 3.125f, false, true)
        val sample = scene(text)
        val window = sample.windows.single()
        val large = sample.copy(windows = listOf(window.copy(
            elements = List(20) { window.elements.single().copy(id = it + 1L) },
        )))
        VisualRecordingWriter(file, 2_000_000).use {
            it.appendScene(0, large)
            for (time in 1L..1100L) it.appendScene(time, scene(VisualPaint.Fill(time.toInt())))
            it.finish(VisualEndReason.Stopped)
        }
        VisualRecordingReader.open(file).use {
            assertEquals(large, it.sceneAt(0))
            assertEquals(scene(VisualPaint.Fill(1003)), it.sceneAt(1003))
            assertEquals(scene(VisualPaint.Fill(111)), it.sceneAt(111))
            assertNotNull(it.sceneAt(1100))
        }
    }

    @Test
    fun deltaSharesExactTranslationAndUsesAbsoluteUpdateForChangedClip() {
        val base = scene(VisualPaint.Fill(-1))
        val window = base.windows.single()
        val first = window.elements.single()
        val before = base.copy(windows = listOf(window.copy(elements = List(3) { first.copy(id = it + 1L) })))
        val viewport = first.clips[0]
        val after = before.copy(windows = listOf(before.windows.single().copy(
            elements = before.windows.single().elements.map { element ->
                val bounds = element.bounds
                val moved = bounds.copy(left = bounds.left + 0.5f, right = bounds.right + 0.5f)
                val clip = element.clips[1]
                val newClip = clip.copy(left = clip.left + 0.5f, right = clip.right + if (element.id == 3L) 1f else 0.5f)
                element.copy(bounds = moved, clips = listOf(viewport, newClip))
            },
        )))
        val bytes = encodeDelta(before, after)
        assertEquals(after, decodeDelta(before, bytes))
        bytes.inputStream().dataInput().use {
            // Scene fields, window identity, patch flag, bounds, and unchanged-order flag.
            assertEquals(47, it.skipBytes(47))
            assertEquals(2, it.readInt())
            assertEquals(0.5f, it.readFloat())
            assertEquals(0f, it.readFloat())
            repeat(2) { index ->
                assertEquals(index + 1L, it.readLong())
                assertEquals(2L, it.readLong())
            }
            assertEquals(1, it.readInt())
        }
    }

    @Test
    fun deltaTracksWindowGenerationsAndElementDrawOrder() {
        val base = scene(VisualPaint.Fill(1))
        val first = base.windows.single()
        val item = first.elements.single()
        val before = base.copy(windows = listOf(
            first.copy(elements = listOf(item, item.copy(id = 11))),
            first.copy(id = 2, elements = listOf(item.copy(id = 12))),
            first.copy(id = 3, elements = emptyList()),
        ))
        val after = base.copy(windows = listOf(
            before.windows[1].copy(generation = 2, elements = listOf(item.copy(id = 12, paint = VisualPaint.Redaction))),
            first.copy(elements = listOf(item.copy(id = 11), item.copy(id = 13), item)),
        ))
        assertEquals(after, decodeDelta(before, encodeDelta(before, after)))
    }

    @Test
    fun diskIndexSpillsFullPagesAndFinishesAtFanoutBoundaries() {
        for (count in listOf(7, 8, 9, 63, 64, 65)) {
            val file = folder.newFile()
            VisualRecordingWriter(file, 2_000_000).use {
                for (index in 0 until count) it.appendScene(index * 3_001L, scene(VisualPaint.Fill(index)))
                assertEquals(count / INDEX_FANOUT, records(file).count { type -> type == INDEX } -
                    count / (INDEX_FANOUT * INDEX_FANOUT))
                it.finish(VisualEndReason.Stopped)
            }
            VisualRecordingReader.open(file).use {
                assertEquals(VisualCompletion.Finished(VisualEndReason.Stopped), it.completion)
                val jumps = listOf(count - 1, 0, count / 2, 1, count - 2)
                for (index in jumps) assertEquals(scene(VisualPaint.Fill(index)), it.sceneAt(index * 3_001L))
            }
        }
    }

    @Test
    fun missingTailIndexRebuildsCheckpointLookupAndKeepsEarlierImage() {
        val file = folder.newFile()
        val base = scene(VisualPaint.Image(null))
        val png = png()
        val offset: Long
        val dataEnd: Long
        VisualRecordingWriter(file, 2_000_000).use {
            it.appendScene(0, base)
            offset = checkNotNull(it.appendScene(10, base, VisualRecordingWriter.NewImage(9, png)))
            val withImage = scene(VisualPaint.Image(offset))
            for (i in 1..10) {
                it.appendScene(3_001L * i, withImage)
                it.appendScene(3_001L * i + 20, withImage)
            }
            dataEnd = file.length()
            it.finish(VisualEndReason.Stopped)
        }
        for (complete in listOf(true, false)) {
            if (!complete) RandomAccessFile(file, "rw").use { it.setLength(dataEnd) }
            VisualRecordingReader.open(file).use {
                assertEquals(if (complete) VisualCompletion.Finished(VisualEndReason.Stopped)
                    else VisualCompletion.RecoveredPartial, it.completion)
                assertEquals(scene(VisualPaint.Image(offset)), it.sceneAt(30_030))
                assertArrayEquals(png, it.readPng(offset))
                assertEquals(base, it.sceneAt(0))
                assertEquals(scene(VisualPaint.Image(offset)), it.sceneAt(24_010))
            }
        }
    }

    @Test
    fun openingIndexedFileDoesNotScanUnrelatedHistoricalSegments() {
        val file = folder.newFile()
        val lastGoodEnd: Long
        VisualRecordingWriter(file, 20_000).use {
            it.appendScene(0, scene(VisualPaint.Fill(1)))
            lastGoodEnd = file.length()
            it.appendScene(100, scene(VisualPaint.Fill(2)))
            it.appendScene(3_001, scene(VisualPaint.Fill(3)))
            it.finish(VisualEndReason.Stopped)
        }
        VisualRecordingReader.openForRecovery(file).use {
            assertEquals(VisualCompletion.Finished(VisualEndReason.Stopped), it.completion)
            assertEquals(3L, it.commitCount)
        }
        RandomAccessFile(file, "rw").use {
            it.seek(lastGoodEnd + BLOCK_HEADER)
            val byte = it.readUnsignedByte()
            it.seek(it.filePointer - 1)
            it.writeByte(byte xor 1)
        }
        VisualRecordingReader.open(file).use {
            assertEquals(scene(VisualPaint.Fill(3)), it.sceneAt(3_001))
            assertThrows(CorruptReplay::class.java) { it.sceneAt(100) }
        }
        VisualRecordingReader.openForRecovery(file).use {
            assertEquals(VisualCompletion.RecoveredPartial, it.completion)
            assertEquals(lastGoodEnd, it.committedBytes)
            assertEquals(1L, it.commitCount)
            assertEquals(scene(VisualPaint.Fill(1)), it.sceneAt(3_001))
        }
    }

    @Test
    fun damageInFinalDeltaChainDowngradesToLastVerifiedCommit() {
        val file = folder.newFile()
        val damaged: Long
        VisualRecordingWriter(file, 20_000).use {
            it.appendScene(0, scene(VisualPaint.Fill(1)))
            damaged = file.length()
            it.appendScene(100, scene(VisualPaint.Fill(2)))
            it.appendScene(200, scene(VisualPaint.Fill(3)))
            it.finish(VisualEndReason.Stopped)
        }
        RandomAccessFile(file, "rw").use {
            it.seek(damaged + BLOCK_HEADER)
            val byte = it.readUnsignedByte()
            it.seek(it.filePointer - 1)
            it.writeByte(byte xor 1)
        }
        VisualRecordingReader.open(file).use {
            assertEquals(VisualCompletion.RecoveredPartial, it.completion)
            assertEquals(damaged, it.committedBytes)
            assertEquals(scene(VisualPaint.Fill(1)), it.sceneAt(200))
        }
    }

    @Test
    fun segmentStartsAtFrameTimeAndByteLimits() {
        val file = folder.newFile()
        val base = scene(VisualPaint.Image(null))
        VisualRecordingWriter(file, 1_000_000).use {
            repeat(33) { index -> it.appendScene(index * 50L, base) }
            it.appendScene(4_600, base)
            val random = kotlin.random.Random(3)
            val noise = BufferedImage(256, 256, BufferedImage.TYPE_INT_ARGB)
            noise.setRGB(0, 0, 256, 256, IntArray(256 * 256) { random.nextInt() }, 0, 256)
            val bytes = ByteArrayOutputStream().use { buffer ->
                ImageIO.write(noise, "png", buffer)
                buffer.toByteArray()
            }
            it.appendScene(4_601, base, VisualRecordingWriter.NewImage(9, bytes))
            it.finish(VisualEndReason.Stopped)
        }
        val frameTypes = records(file).filter { it == SCENE_LAST || it == DELTA_LAST }
        assertEquals(listOf(SCENE_LAST) + List(31) { DELTA_LAST } + List(3) { SCENE_LAST }, frameTypes)
        VisualRecordingReader.open(file).use {
            assertEquals(VisualCompletion.Finished(VisualEndReason.Stopped), it.completion)
            assertEquals(base, it.sceneAt(4_600))
            assertNotNull((it.sceneAt(4_601)?.windows?.single()?.elements?.single()?.paint as VisualPaint.Image).resource)
        }
    }

    private fun records(file: File): List<Int> = RandomAccessFile(file, "r").use {
        it.seek(magic.size.toLong())
        buildList {
            while (it.filePointer < it.length()) add(it.readBlock(it.length()).type)
        }
    }

    private fun scene(paint: VisualPaint): VisualScene {
        val bounds = VisualRect(0.25f, 1.5f, 60.125f, 70.75f)
        val clips = listOf(VisualRect(0f, 0f, 72f, 80f), VisualRect(0f, 4f, 64f, 73f))
        return VisualScene(72, 80, listOf(VisualWindow(1, 1, bounds, listOf(
            VisualElement(9, bounds, 0.37f, clips, paint),
        ))))
    }

    private fun png(): ByteArray = ByteArrayOutputStream().use {
        ImageIO.write(BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB), "png", it)
        it.toByteArray()
    }
}

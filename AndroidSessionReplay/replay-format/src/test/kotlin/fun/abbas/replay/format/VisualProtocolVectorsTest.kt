package `fun`.abbas.replay.format

import java.io.File
import java.io.RandomAccessFile
import javax.imageio.ImageIO
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VisualProtocolVectorsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun writerMatchesIndependentUncompressedFileByteForByte() {
        val scene = VisualScene(0x11223344, 0x55667788, emptyList())
        val file = folder.newFile()
        VisualRecordingWriter(file, 4096).use {
            it.appendScene(3, scene)
            it.finish(VisualEndReason.LimitReached)
        }
        assertArrayEquals(fixture("minimal-indexed.vsc3").readBytes(), file.readBytes())
        VisualRecordingReader.open(file).use {
            assertEquals(VisualCompletion.Finished(VisualEndReason.LimitReached), it.completion)
            assertNull(it.sceneAt(2))
            assertEquals(scene, it.sceneAt(3))
        }
    }

    @Test
    fun independentIndexedFileLocksSceneDeltaResourceAndIndexLayouts() {
        val file = fixture("indexed.vsc3")
        val initial = initialScene()
        val moved = movedScene(228)
        val reordered = reorderedScene(228)
        VisualRecordingReader.open(file).use { reader ->
            assertEquals(VisualCompletion.Finished(VisualEndReason.Stopped), reader.completion)
            assertEquals(13L, reader.commitCount)
            assertEquals(24_008L, reader.durationMs)
            assertEquals(2_721L, reader.committedBytes)
            for ((time, expected) in listOf(24_008L to reordered, 0L to initial, 125L to moved,
                124L to initial, 200L to reordered, 201L to reordered)) {
                assertEquals("time $time", expected, reader.sceneAt(time))
            }
            val image = ImageIO.read(reader.readPng(228).inputStream())
            assertEquals(0x801080ff.toInt(), image.getRGB(0, 0))
            assertEquals(listOf(VisualEvent(125, "触摸", "{\"x\":1.25}")), buildList { reader.forEachEvent { add(it) } })
            assertTrue(reader.cachedIndexPages >= 3)
        }
        // The uncompressed field bytes are canonical, even across different zlib encoders.
        val records = RandomAccessFile(file, "r").use { input ->
            input.seek(8)
            buildList { while (input.filePointer < input.length()) add(input.readBlock(input.length())) }
        }
        val deltas = records.filter { it.type == DELTA_LAST }
        assertArrayEquals(records.first().bytes, encodeScene(initial))
        assertArrayEquals(deltas[0].bytes, encodeDelta(initial, moved))
        assertArrayEquals(deltas[1].bytes, encodeDelta(moved, reordered))
        assertArrayEquals(deltas[2].bytes, encodeDelta(reordered, reordered))
        assertArrayEquals(records.last { it.type == SCENE_LAST }.bytes, encodeScene(reordered))
    }

    @Test
    fun previewWithoutIndexStillReadsVisualDataAndAnEarlierPng() {
        VisualRecordingReader.open(fixture("preview.vsc3")).use { reader ->
            assertEquals(VisualCompletion.Finished(VisualEndReason.Stopped), reader.completion)
            assertEquals(5L, reader.commitCount)
            assertEquals(201L, reader.durationMs)
            assertEquals(reorderedScene(228), reader.sceneAt(201))
            assertEquals(initialScene(), reader.sceneAt(0))
            assertEquals(0x801080ff.toInt(), ImageIO.read(reader.readPng(228).inputStream()).getRGB(0, 0))
        }
    }

    @Test
    fun revisionTwoCanRestoreAnEarlierResourceInADeltaAndACheckpoint() {
        val file = fixture("dormant-image.vsc3")
        assertTrue(VisualRecordingReader.recognizes(file))
        VisualRecordingReader.openForRecovery(file).use { reader ->
            assertEquals(VisualCompletion.Finished(VisualEndReason.Stopped), reader.completion)
            assertEquals(5L, reader.commitCount)
            for (time in listOf(3001L, 200L, 0L)) {
                val image = reader.sceneAt(time)!!.windows.single().elements.single()
                assertEquals(VisualPaint.Image(8), image.paint)
                assertEquals(0x801080ff.toInt(), ImageIO.read(reader.readPng(8).inputStream()).getRGB(0, 0))
            }
            for (time in listOf(300L, 100L)) assertTrue(reader.sceneAt(time)!!.windows.single().elements.isEmpty())
        }
        val partial = folder.newFile().apply { writeBytes(file.readBytes().copyOf(387)) }
        VisualRecordingReader.openForRecovery(partial).use { reader ->
            assertEquals(VisualCompletion.RecoveredPartial, reader.completion)
            assertEquals(3L, reader.commitCount)
            assertEquals(VisualPaint.Image(8), reader.sceneAt(200)!!.windows.single().elements.single().paint)
        }
        RandomAccessFile(file, "rw").use { it.seek(7); it.writeByte(1) }
        VisualRecordingReader.openForRecovery(file).use { reader ->
            assertEquals(VisualCompletion.RecoveredPartial, reader.completion)
            assertEquals(2L, reader.commitCount)
        }
    }

    @Test
    fun acceptsOnlyCommittedHandlesFromTheSameRecording() {
        val file = folder.newFile()
        val golden = fixture("dormant-image.vsc3")
        val png = VisualRecordingReader.open(golden).use { it.readPng(8) }
        val scene = initialScene()
        val empty = scene.copy(windows = emptyList())
        val writer = VisualRecordingWriter(file, 30_000, revision = VisualFormatRevision.V2)
        writer.use {
            val image = writer.appendImage(0, scene, VisualRecordingWriter.NewImage(13, png))
            writer.appendScene(100, empty)
            val restored = movedScene(image.offset)
            assertThrows(IllegalArgumentException::class.java) { writer.appendScene(200, restored) }
            VisualRecordingWriter(folder.newFile(), 30_000, revision = VisualFormatRevision.V2).use { other ->
                assertThrows(IllegalArgumentException::class.java) { other.appendScene(200, restored, image) }
            }
            writer.appendScene(200, restored, image)
            writer.finish(VisualEndReason.Stopped)
            VisualRecordingReader.openForRecovery(file).use { reader ->
                assertEquals(3L, reader.commitCount)
                assertEquals(empty, reader.sceneAt(100))
                assertEquals(restored, reader.sceneAt(200))
                assertArrayEquals(png, reader.readPng(image.offset))
            }
        }
    }

    @Test
    fun refusesUnknownRequiredOperationAndRecoversBeforeMissingResource() {
        val unsupported = fixture("unknown-operation.vsc3")
        assertThrows(UnsupportedVisualReplay::class.java) { VisualRecordingReader.openForRecovery(unsupported).close() }
        VisualRecordingReader.openForRecovery(fixture("missing-resource.vsc3")).use { reader ->
            assertEquals(VisualCompletion.RecoveredPartial, reader.completion)
            assertEquals(1L, reader.commitCount)
            assertEquals(96L, reader.committedBytes)
            assertTrue(reader.sceneAt(3001)!!.windows.single().elements.isEmpty())
        }
    }

    @Test
    fun recoversIndexedFileAtCommitBoundariesAndRebuildsTailIndex() {
        val golden = fixture("indexed.vsc3").readBytes()
        val variant = folder.newFile()
        for (length in listOf(228, 229, 311, 312, 400, 401, 442, 443, 2721, 2722, 2824, 2879)) {
            variant.writeBytes(golden.copyOf(length))
            val count = when {
                length < 443 -> 1L
                length == 443 -> 2L
                else -> 13L
            }
            VisualRecordingReader.openForRecovery(variant).use { reader ->
                assertEquals("cut at $length", VisualCompletion.RecoveredPartial, reader.completion)
                assertEquals("cut at $length", count, reader.commitCount)
                val expected = when (count) {
                    1L -> initialScene()
                    2L -> movedScene(228)
                    else -> reorderedScene(228)
                }
                assertEquals(expected, reader.sceneAt(reader.durationMs))
            }
        }
        for ((offset, count) in listOf(262 to 1L, 2785 to 13L, 2879 to 13L)) {
            variant.writeBytes(golden.copyOf().apply { this[offset] = (this[offset].toInt() xor 1).toByte() })
            VisualRecordingReader.openForRecovery(variant).use { reader ->
                assertEquals(VisualCompletion.RecoveredPartial, reader.completion)
                assertEquals(count, reader.commitCount)
            }
        }
    }

    @Test
    fun multiBlockCheckpointAndDeltaBecomeVisibleOnlyWithTheirCommit() {
        val golden = fixture("fragmented.vsc3").readBytes()
        val variant = folder.newFile()
        for ((length, count, text) in listOf(Triple(1765, 1L, null), Triple(1807, 2L, "A"),
            Triple(3480, 2L, "A"), Triple(3522, 3L, "B"), Triple(golden.size, 3L, "B"))) {
            variant.writeBytes(golden.copyOf(length))
            VisualRecordingReader.openForRecovery(variant).use { reader ->
                assertEquals(count, reader.commitCount)
                assertEquals(if (length == golden.size) VisualCompletion.Finished(VisualEndReason.Stopped)
                    else VisualCompletion.RecoveredPartial, reader.completion)
                val scene = reader.sceneAt(3200)!!
                if (text == null) assertNull(scene.windows.single().elements.firstOrNull())
                else {
                    val expected = text.repeat(65_536)
                    assertEquals(17, scene.windows.single().elements.size)
                    assertTrue(scene.windows.single().elements.all { (it.paint as VisualPaint.Text).text == expected })
                }
            }
        }
    }

    @Test
    fun acceptsTheMaximumSceneAndRejectsOneByteOverBeforeCommit() {
        val file = folder.newFile()
        fun scene(finalTextBytes: Int) = VisualScene(64, 48, listOf(VisualWindow(7, 1, viewport,
            (1L..64L).map { id ->
                val length = if (id == 64L) finalTextBytes else 65_536
                VisualElement(id, viewport, 1f, emptyList(),
                    VisualPaint.Text("A".repeat(length), 0, 1f, 0f, 0f, bold = false, italic = false))
            },
        )))
        val valid = scene(62_160)
        assertEquals(4 * 1024 * 1024, encodeScene(valid).size)
        VisualRecordingWriter(file, 30_000).use { writer ->
            writer.appendScene(0, valid)
            val before = file.length()
            assertThrows(VisualSceneLimit::class.java) { writer.appendScene(3001, scene(62_161)) }
            assertEquals(before, file.length())
            writer.finish(VisualEndReason.SceneLimit)
        }
        VisualRecordingReader.openForRecovery(file).use {
            assertEquals(VisualCompletion.Finished(VisualEndReason.SceneLimit), it.completion)
            assertEquals(valid, it.sceneAt(0))
        }
        VisualRecordingReader.openForRecovery(fixture("oversized-scene.vsc3")).use {
            assertEquals(VisualCompletion.RecoveredPartial, it.completion)
            assertEquals(96L, it.committedBytes)
        }
    }

    private fun fixture(name: String): File {
        val bytes = checkNotNull(javaClass.getResourceAsStream("/vsc3/$name")).use { it.readBytes() }
        return folder.newFile(name).apply { writeBytes(bytes) }
    }

    private fun initialScene() = VisualScene(64, 48, listOf(
        VisualWindow(7, 3, viewport, listOf(
            VisualElement(11, VisualRect(4f, 5f, 20f, 15f), .75f, clips, VisualPaint.Fill(0xc0abcdef.toInt())),
            VisualElement(12, VisualRect(8f, 6f, 32f, 18f), .5f, clips,
                VisualPaint.Text("图 A", 0xff112233.toInt(), 12.5f, 9.75f, -.25f, bold = true, italic = false)),
            VisualElement(13, VisualRect(24f, 24f, 40f, 40f), 1f, emptyList(), VisualPaint.Image(null)),
            VisualElement(14, VisualRect(40f, 4f, 58f, 18f), 1f, emptyList(), VisualPaint.Redaction),
        )),
        VisualWindow(8, 1, viewport, listOf(VisualElement(21, viewport, .25f, emptyList(), VisualPaint.Fill(0x80000000.toInt())))),
    ))

    private fun movedScene(resource: Long): VisualScene {
        val scene = initialScene()
        val window = scene.windows.first()
        val (fill, text, pending, redaction) = window.elements
        return scene.copy(windows = listOf(window.copy(elements = listOf(
            fill.copy(bounds = VisualRect(5.25f, 4.5f, 21.25f, 14.5f), clips = listOf(VisualRect(1.25f, -.5f, 41.25f, 29.5f), clips[1])),
            text.copy(bounds = VisualRect(9.25f, 5.5f, 33.25f, 17.5f), clips = listOf(clips[0], VisualRect(3.25f, 2.5f, 31.25f, 23.5f))),
            pending.copy(paint = VisualPaint.Image(resource)), redaction,
        )), scene.windows.last()))
    }

    private fun reorderedScene(resource: Long): VisualScene {
        val scene = movedScene(resource)
        val first = scene.windows.first()
        val overlay = VisualWindow(8, 2, viewport,
            listOf(VisualElement(22, viewport, .25f, emptyList(), VisualPaint.Fill(0x800000ff.toInt()))))
        return scene.copy(windows = listOf(overlay, first.copy(elements = first.elements.take(3).reversed())))
    }

    private companion object {
        val viewport = VisualRect(0f, 0f, 64f, 48f)
        val clips = listOf(VisualRect(0f, 0f, 40f, 30f), VisualRect(2f, 3f, 30f, 24f))
    }
}

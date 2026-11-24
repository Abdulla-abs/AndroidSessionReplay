package `fun`.abbas.replay.sdk

import `fun`.abbas.replay.format.VisualEndReason
import `fun`.abbas.replay.format.VisualElement
import `fun`.abbas.replay.format.VisualFormatRevision
import `fun`.abbas.replay.format.VisualPaint
import `fun`.abbas.replay.format.VisualRecordingReader
import `fun`.abbas.replay.format.VisualRecordingWriter
import `fun`.abbas.replay.format.VisualRect
import `fun`.abbas.replay.format.VisualScene
import `fun`.abbas.replay.format.VisualWindow
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SceneWriterImageCacheTest {
    @get:Rule val folder = TemporaryFolder()
    private val bounds = VisualRect(0f, 0f, 64f, 48f)

    @Test
    fun rebindsTheCommittedPngAfterItsElementDisappears() {
        val file = folder.newFile()
        val encoded = PreparedImage.Encode(key(1), png())
        VisualRecordingWriter(file, 30_000, revision = VisualFormatRevision.V2).use { writer ->
            val scenes = SceneWriter(writer)
            scenes.observe(0, capture(11, 1))
            scenes.bind(10, 11, 1, encoded)
            scenes.observe(100, capture(null))
            scenes.observe(200, capture(12, 2))
            scenes.bind(205, 12, 1, encoded)
            // The same PNG may already have been encoded before the first sample's commit.
            scenes.bind(210, 12, 2, PreparedImage.Encode(key(1), encoded.png))
            assertEquals(1L, scenes.reusedBindings)
            assertEquals(encoded.png.size + 128, scenes.peakCacheBytes)
            writer.finish(VisualEndReason.Stopped)
        }
        VisualRecordingReader.openForRecovery(file).use { reader ->
            assertEquals(5L, reader.commitCount)
            fun imageAt(time: Long) = reader.sceneAt(time)!!.windows.single().elements.single().paint as VisualPaint.Image
            val original = imageAt(10).resource
            assertNotNull(original)
            assertNull(imageAt(205).resource)
            assertEquals(original, imageAt(210).resource)
        }
    }

    @Test
    fun evictsLeastRecentlyUsedEntriesAtTheByteLimit() {
        val image = png()
        val capacity = 2 * (image.size + 128)
        VisualRecordingWriter(folder.newFile(), 30_000, revision = VisualFormatRevision.V2).use { writer ->
            val scene = capture(11, 1).scene
            fun commit(number: Int) = RecordedImage(key(number),
                writer.appendImage(number.toLong(), scene, VisualRecordingWriter.NewImage(11, image)), image.size)
            val cache = ImageCache(capacity)
            val first = commit(1)
            val second = commit(2)
            cache.remember(first)
            cache.remember(second)
            assertEquals(first, cache[key(1)])
            val third = commit(3)
            cache.remember(third)
            cache.remember(RecordedImage(key(4), third.handle, capacity))
            assertEquals(capacity, cache.peakBytes)
            assertNull(cache[key(2)])
            assertNull(cache[key(4)])
            assertEquals(first, cache[key(1)])
            assertEquals(third, cache[key(3)])
        }
    }

    private fun key(value: Int) = ImageFingerprint(ByteArray(32) { value.toByte() })

    @Test
    fun staleImageCannotReappearAfterRemovalOrRevisionChange() {
        val file = folder.newFile()
        val encoded = PreparedImage.Encode(key(1), png())
        VisualRecordingWriter(file, 30_000, revision = VisualFormatRevision.V2).use { writer ->
            val scenes = SceneWriter(writer)
            scenes.observe(0, capture(11, 1))
            scenes.bind(10, 11, 1, encoded)
            scenes.observe(20, capture(null))
            val afterRemoval = file.length()
            scenes.bind(30, 11, 1, encoded)
            assertEquals(afterRemoval, file.length())
            scenes.observe(40, capture(11, 2))
            val afterRevision = file.length()
            scenes.bind(50, 11, 1, encoded)
            assertEquals(afterRevision, file.length())
            scenes.bind(60, 11, 2, encoded)
            writer.finish(VisualEndReason.Stopped)
        }
        VisualRecordingReader.openForRecovery(file).use { reader ->
            assertEquals(5L, reader.commitCount)
            assertEquals(emptyList<VisualElement>(), reader.sceneAt(30)!!.windows.single().elements)
            val pending = reader.sceneAt(50)!!.windows.single().elements.single().paint as VisualPaint.Image
            assertNull(pending.resource)
            val rebound = reader.sceneAt(60)!!.windows.single().elements.single().paint as VisualPaint.Image
            assertNotNull(rebound.resource)
        }
    }

    private fun capture(id: Long?, revision: Long = 0): CapturedScene {
        val elements = if (id == null) emptyList() else listOf(VisualElement(id, bounds, 1f, emptyList(), VisualPaint.Image(null)))
        val scene = VisualScene(64, 48, listOf(VisualWindow(1, 1, bounds, elements)))
        return CapturedScene(scene, if (id == null) emptyMap() else mapOf(id to revision), bytes = 4096)
    }

    private fun png(): ByteArray = ByteArrayOutputStream().use { buffer ->
        ImageIO.write(BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB), "png", buffer)
        buffer.toByteArray()
    }
}

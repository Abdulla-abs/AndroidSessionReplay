package `fun`.abbas.session_replay_player.ui

import `fun`.abbas.replay.crypto.VisualAesGcm
import `fun`.abbas.replay.format.VisualCompletion
import `fun`.abbas.replay.format.VisualEndReason
import `fun`.abbas.replay.format.VisualEvent
import `fun`.abbas.replay.format.VisualPaint
import `fun`.abbas.replay.format.VisualRecordingReader
import `fun`.abbas.replay.importer.LegacyReplayImporter
import `fun`.abbas.session_replay_player.replay.crypto.ReplayEnvelopeError
import `fun`.abbas.session_replay_player.replay.crypto.ReplayPortableKey
import `fun`.abbas.session_replay_player.replay.decoder.JsonReplayDecoder
import `fun`.abbas.session_replay_player.replay.decoder.ReplayDecodeError
import `fun`.abbas.session_replay_player.replay.model.ScreenshotFrame
import `fun`.abbas.session_replay_player.replay.source.ReplayContainerDetector
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.FileAlreadyExistsException
import java.util.Base64
import javax.imageio.ImageIO
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class LegacyReplayImportTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun convertsExistingJsonProtobufAndBothEncryptedEnvelopesForDesktopSeek() = runBlocking {
        val cases = listOf(
            "fixtures/v1/basic-view/basic-view.replay",
            "fixtures/v1/full-then-diff/full-then-diff.replay",
            "fixtures/v1/recycler-scroll/recycler-scroll.replay",
            "fixtures/v1/privacy-controls/privacy-controls.replay",
            "fixtures/v1/screenshot-only/screenshot-only.replay",
            "fixtures/v2/minimal-scene/session.replay",
            "v1/minimal.replay.pb",
            "v1/android-codec-sample.replay.pb",
            "fixtures/encryption/v1/valid-envelope.replay.enc",
            "fixtures/encryption/v1/android-wire-protobuf.replay.enc",
            "fixtures/encryption/v2/android-wire-json.replay.enc",
            "fixtures/encryption/v2/android-wire-protobuf.replay.enc",
        )
        portableKey().use { key ->
            cases.forEachIndexed { index, path ->
                val source = copyFixture(path)
                val original = source.readBytes()
                val encrypted = path.endsWith(".enc")
                val destination = File(folder.root, "result-$index.vsc3" + if (encrypted) ".enc" else "")
                val document = if (path.startsWith("fixtures/v2/")) {
                    JsonReplayDecoder().decode(source.readText().removePrefix("\uFEFF")).getOrThrow()
                } else ReplayContainerDetector.decodeDocument(source, key).getOrThrow()
                val report = LegacyReplayImporter.convert(source, destination, key)
                assertContentEquals(original, source.readBytes(), path)
                assertEquals(encrypted, report.encrypted, path)
                assertEquals(document.frames.map { it.timestampMs }.distinct().size, report.scenes, path)
                val provider = if (encrypted) VisualAesGcm(key::copyBytes) else null
                VisualRecordingReader.open(destination, provider).use { reader ->
                    assertEquals(VisualCompletion.Finished(VisualEndReason.Stopped), reader.completion, path)
                    assertEquals(encrypted, reader.isEncrypted, path)
                    assertEquals(document.events.map { VisualEvent(it.timestampMs, it.type, it.payload?.toString()) },
                        buildList { reader.forEachEvent(::add) }, path)
                    assertEquals(maxOf(document.frames.last().timestampMs, document.events.lastOrNull()?.timestampMs ?: 0),
                        reader.durationMs, path)
                    when {
                        path.contains("full-then-diff") -> {
                            assertEquals(listOf("Updated", "Child"), labels(reader, 200))
                            assertEquals(listOf("Hello"), labels(reader, 0))
                            assertEquals(listOf("Updated"), labels(reader, 300))
                        }
                        path.contains("minimal-scene") -> {
                            assertEquals(2, reader.sceneAt(0)?.windows?.size)
                            assertEquals(listOf("Hello", "Confirmed"), labels(reader, 50))
                            assertEquals(listOf("Hello", "Confirm?"), labels(reader, 0))
                        }
                    }
                }
                val timestamps = document.frames.map { it.timestampMs }.distinct()
                val targets = if (timestamps.size <= 8) timestamps else (0..7).map {
                    timestamps[it * timestamps.lastIndex / 7]
                }
                val expected = VisualDesktopSession(destination, provider).use { player ->
                    targets.associateWith { time -> pixelHash(player, time) }
                }
                VisualDesktopSession(destination, provider).use { player ->
                    targets.shuffled(Random(19)).forEach { time ->
                        assertEquals(expected[time], pixelHash(player, time), "$path at ${time}ms")
                    }
                }
            }
        }
    }

    @Test
    fun keepsAllScreenshotPixelsInTilesAndBindsThemAtTheLegacyTimestamp() = runBlocking {
        val source = copyFixture("fixtures/v1/screenshot-only/screenshot-only.replay")
        val document = ReplayContainerDetector.decodeDocument(source).getOrThrow()
        val image = BufferedImage(257, 2, BufferedImage.TYPE_INT_ARGB)
        image.setRGB(255, 0, 0xff00ff00.toInt())
        image.setRGB(256, 0, 0xffff0000.toInt())
        val png = ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
        val resource = document.resources.single().copy(
            width = 257, height = 2, byteSize = png.size.toLong(), sha256 = null,
            data = Base64.getEncoder().encodeToString(png),
        )
        val frames = document.frames.map { if (it is ScreenshotFrame) it.copy(sourceWidthPx = 257) else it }
        source.writeText("\uFEFF\n" + JsonReplayDecoder.defaultJson.encodeToString(
            document.copy(frames = frames, resources = listOf(resource)),
        ))
        val destination = File(folder.root, "tiles.vsc3")
        LegacyReplayImporter.convert(source, destination)
        VisualRecordingReader.open(destination).use { reader ->
            val time = document.frames.last().timestampMs
            fun images(at: Long) = reader.sceneAt(at)?.windows.orEmpty().flatMap { it.elements }
                .mapNotNull { (it.paint as? VisualPaint.Image)?.resource }
            assertTrue(images(time - 1).isEmpty())
            val tiles = images(time).map { ImageIO.read(reader.readPng(it).inputStream()) }
            assertEquals(listOf(256, 1), tiles.map { it.width })
            assertEquals(0xff00ff00.toInt(), tiles[0].getRGB(255, 0))
            assertEquals(0xffff0000.toInt(), tiles[1].getRGB(0, 0))
        }
    }

    @Test
    fun rejectsWrongKeyTruncationAndBadDiffWithoutPublishingOrOverwriting() = runBlocking {
        val destination = File(folder.root, "rejected.vsc3")
        val encrypted = copyFixture("fixtures/encryption/v2/android-wire-json.replay.enc")
        ReplayPortableKey.fromBytes(ByteArray(32)).getOrThrow().use { wrongKey ->
            assertFailsWith<ReplayEnvelopeError.InvalidKeyOrCorruptEnvelope> {
                LegacyReplayImporter.convert(encrypted, destination, wrongKey)
            }
        }
        portableKey().use { key ->
            for (path in listOf(
                "fixtures/encryption/v1/tampered-ciphertext.replay.enc",
                "fixtures/encryption/v1/truncated-tag.replay.enc",
            )) {
                assertFailsWith<ReplayEnvelopeError> {
                    LegacyReplayImporter.convert(copyFixture(path), destination, key)
                }
                assertFalse(destination.exists())
            }
        }
        val protobuf = copyFixture("v1/minimal.replay.pb")
        protobuf.writeBytes(protobuf.readBytes().dropLast(1).toByteArray())
        assertFailsWith<ReplayDecodeError> { LegacyReplayImporter.convert(protobuf, destination) }
        val damaged = copyFixture("replay/invalid-node-tree.json")
        assertFailsWith<ReplayDecodeError> { LegacyReplayImporter.convert(damaged, destination) }
        val badDiff = copyFixture("fixtures/v1/diff-recovery/diff-recovery.replay")
        assertFailsWith<ReplayDecodeError.DiffApplyError> { LegacyReplayImporter.convert(badDiff, destination) }
        assertFalse(destination.exists())
        assertTrue(folder.root.listFiles().orEmpty().none { it.name.endsWith(".importing") })

        val source = copyFixture("fixtures/v1/basic-view/basic-view.replay")
        val original = source.readBytes()
        assertFailsWith<FileAlreadyExistsException> { LegacyReplayImporter.convert(source, source) }
        assertContentEquals(original, source.readBytes())
        assertFails { LegacyReplayImporter.convert(source, destination, maxOutputBytes = 128) }
        assertFalse(destination.exists())
        assertTrue(folder.root.listFiles().orEmpty().none { it.name.endsWith(".importing") })
    }

    @Test
    fun desktopSeeksCliConvertedImageRecording() {
        val path = System.getenv("VSC3_IMPORTED_IMAGE_SAMPLE")
        assumeTrue("Set VSC3_IMPORTED_IMAGE_SAMPLE to test the converted image recording", !path.isNullOrBlank())
        val file = File(checkNotNull(path))
        val times = VisualRecordingReader.open(file).use { reader ->
            val points = (1..10).map { reader.durationMs * it / 10 }
            val resources = points.flatMap { time ->
                reader.sceneAt(time)?.windows.orEmpty().flatMap { it.elements }
                    .mapNotNull { (it.paint as? VisualPaint.Image)?.resource }
            }.toSet()
            assertTrue(resources.size > 1)
            assertNotNull(ImageIO.read(reader.readPng(resources.first()).inputStream()))
            points
        }
        val expected = VisualDesktopSession(file).use { player ->
            times.associateWith { pixelHash(player, it) }
        }
        assertTrue(expected.values.distinct().size > 1)
        VisualDesktopSession(file).use { player ->
            for (time in times.shuffled(Random(19))) assertEquals(expected[time], pixelHash(player, time))
        }
    }

    private fun copyFixture(path: String): File {
        val file = folder.newFolder().resolve(path.substringAfterLast('/'))
        val bytes = assertNotNull(javaClass.classLoader.getResourceAsStream(path), path).use { it.readBytes() }
        file.writeBytes(bytes)
        return file
    }

    private fun portableKey() =
        ReplayPortableKey.decodeBase64Url("AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA").getOrThrow()

    private fun labels(reader: VisualRecordingReader, time: Long): List<String> =
        assertNotNull(reader.sceneAt(time)).windows.flatMap { window ->
            window.elements.mapNotNull { (it.paint as? VisualPaint.Text)?.text }
        }

    private fun pixelHash(player: VisualDesktopSession, time: Long): Int {
        val bitmap = assertNotNull(player.renderAt(time), "Missing frame at ${time}ms")
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.readPixels(pixels)
        return pixels.contentHashCode()
    }
}

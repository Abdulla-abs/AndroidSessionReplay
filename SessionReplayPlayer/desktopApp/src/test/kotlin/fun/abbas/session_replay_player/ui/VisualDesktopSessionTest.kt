package `fun`.abbas.session_replay_player.ui

import `fun`.abbas.replay.crypto.VisualAesGcm
import `fun`.abbas.replay.format.VisualAuthenticationFailed
import `fun`.abbas.replay.format.VisualCompletion
import `fun`.abbas.replay.format.VisualElement
import `fun`.abbas.replay.format.VisualEndReason
import `fun`.abbas.replay.format.VisualEncryptionProvider
import `fun`.abbas.replay.format.VisualPaint
import `fun`.abbas.replay.format.VisualRecordingReader
import `fun`.abbas.replay.format.VisualRecordingWriter
import `fun`.abbas.replay.format.VisualRect
import `fun`.abbas.replay.format.VisualScene
import `fun`.abbas.replay.format.VisualWindow
import `fun`.abbas.session_replay_player.replay.crypto.ReplayPortableKey
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class VisualDesktopSessionTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun chineseAndLatinRenderAsGlyphsInsteadOfMissingGlyphBoxes() {
        val manager = org.jetbrains.skia.FontMgr.default
        val fallback = manager.matchFamilyStyleCharacter(
            "sans-serif", org.jetbrains.skia.FontStyle.NORMAL, arrayOf("zh-CN"), '会'.code,
        )
        assumeTrue("A system Chinese font is required", fallback != null)
        fallback?.close()
        for ((bold, italic) in listOf(false to false, true to false, false to true, true to true)) {
            fun render(text: String): IntArray {
                val bounds = VisualRect(0f, 0f, 320f, 60f)
                val scene = VisualScene(320, 60, listOf(VisualWindow(1, 1, bounds, listOf(
                    VisualElement(1, bounds, 1f, emptyList(),
                        VisualPaint.Text(text, -1, 28f, 40f, 0f, bold, italic)),
                ))))
                return IntArray(320 * 60).also { pixels ->
                    renderVisualScene(scene) { error("No images") }.readPixels(pixels)
                }
            }
            val chinese = render("会员中心 ABC 123")
            val missing = render("\u0000\u0000\u0000\u0000 ABC 123")
            assertFalse(chinese.contentEquals(missing), "Chinese rendered as missing glyphs: bold=$bold italic=$italic")
            assertTrue(chinese.any { it == -1 }, "No text pixels rendered")
        }
    }

    @Test
    fun directlyRendersImageArrivalAndOrderedClipping() {
        val file = folder.newFile("render.vsc3")
        val bounds = VisualRect(0f, 0f, 32f, 32f)
        val red = 0xffff0000.toInt()
        val blue = 0xff0000ff.toInt()
        val scene = VisualScene(32, 32, listOf(VisualWindow(1, 1, bounds, listOf(
            VisualElement(1, bounds, 1f, emptyList(), VisualPaint.Fill(red)),
            VisualElement(2, bounds, 1f, listOf(
                VisualRect(4f, 4f, 28f, 28f),
                VisualRect(8f, 0f, 24f, 32f),
            ), VisualPaint.Image(null)),
        ))))
        val png = ByteArrayOutputStream().use {
            val image = BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB)
            image.setRGB(0, 0, blue)
            ImageIO.write(image, "png", it)
            it.toByteArray()
        }
        VisualRecordingWriter(file, 10_000).use {
            it.appendScene(0, scene)
            it.appendScene(100, scene, VisualRecordingWriter.NewImage(2, png))
            it.finish(VisualEndReason.Stopped)
        }
        VisualDesktopSession(file).use {
            val pixels = IntArray(1024)
            assertNotNull(it.renderAt(100)).readPixels(pixels)
            assertEquals(blue, pixels[16 * 32 + 16])
            assertEquals(red, pixels[16 * 32 + 6])
            assertEquals(red, pixels[2 * 32 + 16])
            assertNotNull(it.renderAt(0)).readPixels(pixels)
            assertEquals(0xff747982.toInt(), pixels[16 * 32 + 16])
        }
    }

    @Test
    fun deviceSmokeFilesPreservePrivacyAndRenderNativeScene() {
        val path = System.getenv("VSC3_SMOKE_DIR")
        assumeTrue("Set VSC3_SMOKE_DIR to validate device recordings", !path.isNullOrBlank())
        val files = checkNotNull(File(checkNotNull(path)).listFiles()).filter {
            it.name.endsWith("-record.vsc3") || it.name.endsWith("-publish-retry.vsc3")
        }
        assertTrue(files.isNotEmpty())
        for (file in files) {
            VisualRecordingReader.open(file).use { reader ->
                assertEquals(VisualCompletion.Finished(VisualEndReason.Stopped), reader.completion, file.name)
                assertTrue(reader.commitCount >= 15, file.name)
                val events = buildList { reader.forEachEvent { add(it.name) } }
                assertEquals(listOf("smoke-start"), events, file.name)
                var sawDialog = false
                var sawImage = false
                var sawRedaction = false
                var sawListScroll = false
                val titlePositions = mutableSetOf<Float>()
                for (time in 0L..reader.durationMs step 40L) {
                    val scene = reader.sceneAt(time) ?: continue
                    sawDialog = sawDialog || scene.windows.size > 1
                    for (element in scene.windows.flatMap { it.elements }) {
                        when (val paint = element.paint) {
                            is VisualPaint.Text -> {
                                assertFalse(paint.text.contains("vsc3-private"), file.name)
                                if (paint.text == "VSC3 native capture") titlePositions += element.bounds.left
                                if (paint.text == "Native row 12") sawListScroll = true
                            }
                            is VisualPaint.Image -> if (paint.resource != null) sawImage = true
                            VisualPaint.Redaction -> sawRedaction = true
                            else -> Unit
                        }
                    }
                }
                assertTrue(sawDialog && sawImage && sawRedaction && sawListScroll, file.name)
                assertTrue(titlePositions.size > 1, file.name)
            }
            VisualDesktopSession(file).use {
                val image = assertNotNull(it.renderAt(it.durationMs))
                val pixels = IntArray(image.width * image.height)
                image.readPixels(pixels)
                assertTrue(pixels.any { pixel -> pixel == 0xffffff00.toInt() }, file.name)
            }
            assertRandomSeeks(file)
        }
        File(path).listFiles()?.filter { it.name.endsWith("-recovered.vsc3") }?.forEach { file ->
            VisualDesktopSession(file).use {
                assertEquals(VisualCompletion.RecoveredPartial, it.completion, file.name)
                assertNotNull(it.renderAt(it.durationMs), file.name)
            }
            assertRandomSeeks(file)
        }
        File(path).listFiles()?.filter { it.name.endsWith("-limit.vsc3") }?.forEach { file ->
            VisualRecordingReader.open(file).use {
                assertEquals(VisualCompletion.Finished(VisualEndReason.LimitReached), it.completion, file.name)
                assertTrue(it.commitCount > 0 && file.length() <= 4096, file.name)
            }
        }
    }

    @Test
    fun diskFullRecoveryPreservesCommittedScenesEventsAndImages() {
        assertDiskFullRecovery("VSC3_DISK_FULL_DIR")
    }

    @Test
    fun encryptedDiskFullRecoveryPreservesAuthenticatedCommits() {
        val key = VisualAesGcm { ByteArray(32) { it.toByte() } }
        val (pending, recovered) = assertDiskFullRecovery("VSC3_ENCRYPTED_DISK_FULL_DIR", key)
        val wrongKey = VisualAesGcm { ByteArray(32) }
        assertFailsWith<VisualAuthenticationFailed> {
            VisualRecordingReader.openForRecovery(pending, wrongKey).close()
        }
        val tampered = folder.newFile("tampered.vsc3.enc")
        val bytes = pending.readBytes()
        // Recovery ends at a commit boundary. The last byte is part of the commit's AEAD tag.
        val lastCommitTagByte = recovered.length().toInt() - 1
        bytes[lastCommitTagByte] = (bytes[lastCommitTagByte].toInt() xor 1).toByte()
        tampered.writeBytes(bytes)
        assertFailsWith<VisualAuthenticationFailed> {
            VisualRecordingReader.openForRecovery(tampered, key).close()
        }
    }

    private fun assertDiskFullRecovery(
        environmentVariable: String,
        key: VisualEncryptionProvider? = null,
    ): Pair<File, File> {
        val path = System.getenv(environmentVariable)
        assumeTrue("Set $environmentVariable to validate device ENOSPC recovery", !path.isNullOrBlank())
        val directory = File(checkNotNull(path))
        val suffix = if (key == null) ".vsc3" else ".vsc3.enc"
        val baseline = File(directory, "baseline$suffix")
        val pending = File(directory, "pending$suffix")
        val recovered = File(directory, "recovered$suffix")
        VisualRecordingReader.openForRecovery(baseline, key).use { before ->
            VisualRecordingReader.openForRecovery(pending, key).use { failed ->
                VisualRecordingReader.open(recovered, key).use { result ->
                    assertEquals(key != null, result.isEncrypted)
                    assertEquals(VisualCompletion.RecoveredPartial, result.completion)
                    assertEquals(VisualCompletion.RecoveredPartial, failed.completion)
                    assertTrue(before.commitCount >= 2)
                    assertTrue(failed.commitCount >= before.commitCount)
                    assertEquals(failed.commitCount, result.commitCount)
                    assertEquals(failed.durationMs, result.durationMs)
                    assertEquals(failed.committedBytes, recovered.length())
                    val events = buildList { result.forEachEvent { add(it.name) } }
                    assertEquals(listOf("smoke-start"), events)
                    val beforeScene = assertNotNull(before.sceneAt(before.durationMs))
                    assertEquals(beforeScene, result.sceneAt(before.durationMs))
                    assertEquals(assertNotNull(failed.sceneAt(failed.durationMs)), result.sceneAt(result.durationMs))
                    val png = beforeScene.windows.flatMap { it.elements }
                        .firstNotNullOf { (it.paint as? VisualPaint.Image)?.resource }
                    assertTrue(before.readPng(png).contentEquals(result.readPng(png)))
                    assertNotNull(ImageIO.read(result.readPng(png).inputStream()))
                }
            }
        }
        VisualDesktopSession(recovered, encryption = key).use { assertNotNull(it.renderAt(it.durationMs)) }
        assertRandomSeeks(recovered, key)
        return pending to recovered
    }

    @Test
    fun glidePilotRendersBothLoadedImages() {
        val path = System.getenv("VSC3_GLIDE_PILOT_FILE")
        assumeTrue("Set VSC3_GLIDE_PILOT_FILE to validate the Glide pilot", !path.isNullOrBlank())
        val file = File(checkNotNull(path))
        val encodedKey = System.getenv("VSC3_GLIDE_PILOT_KEY")
        val key = encodedKey?.let { ReplayPortableKey.decodeBase64Url(it).getOrThrow() }
        key.use {
            val provider = key?.let { VisualAesGcm(it::copyBytes) }
            assertGlidePilot(file, provider, VisualCompletion.Finished(VisualEndReason.Stopped))
        }
    }

    @Test
    fun recoveredEncryptedGlidePilotRendersBothLoadedImages() {
        val path = System.getenv("VSC3_GLIDE_RECOVERED_FILE")
        assumeTrue("Set VSC3_GLIDE_RECOVERED_FILE to validate restart recovery", !path.isNullOrBlank())
        val file = File(checkNotNull(path))
        val encodedKey = checkNotNull(System.getenv("VSC3_GLIDE_RECOVERED_KEY"))
        ReplayPortableKey.decodeBase64Url(encodedKey).getOrThrow().use { key ->
            assertGlidePilot(file, VisualAesGcm(key::copyBytes), VisualCompletion.RecoveredPartial)
        }
    }

    private fun assertGlidePilot(file: File, provider: VisualEncryptionProvider?, completion: VisualCompletion) {
        VisualRecordingReader.openForRecovery(file, provider).use { reader ->
            assertEquals(completion, reader.completion)
            assertEquals(provider != null, reader.isEncrypted)
            val timesByResource = linkedMapOf<Long, Long>()
            for (time in 0L..reader.durationMs step 100L) {
                val elements = reader.sceneAt(time)?.windows.orEmpty().flatMap { it.elements }
                for (element in elements) {
                    val resource = (element.paint as? VisualPaint.Image)?.resource ?: continue
                    timesByResource.putIfAbsent(resource, time)
                }
            }
            assertTrue(timesByResource.size >= 2)
            assertTrue(timesByResource.keys.map { reader.readPng(it).contentHashCode() }.distinct().size >= 2)
            VisualDesktopSession(file, provider).use { player ->
                assertTrue(timesByResource.values.map { assertNotNull(frameHash(player, it)) }.distinct().size >= 2)
            }
        }
        assertRandomSeeks(file, provider)
    }

    @Test
    fun longDeviceRecordingEvictsImagesAndRendersAfterSeekingBack() {
        val path = System.getenv("VSC3_LONG_RECORDING")
        assumeTrue("Set VSC3_LONG_RECORDING to validate a device recording", !path.isNullOrBlank())
        var peakImageBytes = 0
        VisualDesktopSession(File(checkNotNull(path))).use { player ->
            assertEquals(VisualCompletion.Finished(VisualEndReason.Stopped), player.completion)
            val keyTimes = listOf(1_000L, player.durationMs / 2, player.durationMs)
            val expected = keyTimes.associateWith { assertNotNull(frameHash(player, it)) }
            assertEquals(keyTimes.size, expected.values.toSet().size)
            val times = (1..96).map { player.durationMs * it / 96 }.shuffled(kotlin.random.Random(19))
            for (time in times) {
                assertNotNull(player.renderAt(time), "frame at ${time}ms")
                peakImageBytes = maxOf(peakImageBytes, player.cachedImageBytes)
            }
            assertTrue(peakImageBytes in 15 * 1024 * 1024..16 * 1024 * 1024, "$peakImageBytes bytes cached")
            for (time in keyTimes.reversed()) assertEquals(expected[time], frameHash(player, time))
        }
        println("Peak desktop image cache during randomized playback: $peakImageBytes bytes")
    }

    @Test
    fun deviceTintChangeRebindsImageAndMaskRemovesIt() {
        val path = System.getenv("VSC3_TINT_SMOKE_FILE")
        assumeTrue("Set VSC3_TINT_SMOKE_FILE to validate device tint changes", !path.isNullOrBlank())
        VisualRecordingReader.open(File(checkNotNull(path))).use { reader ->
            assertEquals(VisualCompletion.Finished(VisualEndReason.Stopped), reader.completion)
            val events = buildMap { reader.forEachEvent { put(it.name, it.timeMs) } }
            val tint = events.getValue("smoke-image-tint")
            val mask = events.getValue("smoke-image-mask")
            val unmask = events.getValue("smoke-image-unmask")
            fun imagesAt(time: Long): List<VisualPaint.Image> =
                reader.sceneAt(time)?.windows.orEmpty().flatMap { window ->
                    window.elements.mapNotNull { it.paint as? VisualPaint.Image }
                }
            fun colorsDuring(times: LongRange): Set<Int> {
                val offsets = times.step(20).flatMap { time -> imagesAt(time).mapNotNull { it.resource } }.toSet()
                return offsets.map { offset ->
                    val image = ImageIO.read(reader.readPng(offset).inputStream())
                    image.getRGB(image.width / 2, image.height / 2)
                }.toSet()
            }

            assertEquals(setOf(0xffffff00.toInt()), colorsDuring(0L until tint))
            assertEquals(setOf(0xff00ffff.toInt()), colorsDuring(tint + 180 until mask))
            assertTrue((mask + 180 until unmask).step(20).all { imagesAt(it).isEmpty() })
            assertEquals(setOf(0xff00ffff.toInt()), colorsDuring(unmask + 180..reader.durationMs))
        }
    }

    @Test
    fun encryptedDeviceRecordingSeeksAndRejectsTampering() {
        val path = System.getenv("VSC3_ENCRYPTED_SMOKE_DIR")
        assumeTrue("Set VSC3_ENCRYPTED_SMOKE_DIR to validate encrypted device recordings", !path.isNullOrBlank())
        val directory = File(checkNotNull(path))
        val file = directory.resolve("api36-record.vsc3.enc")
        val recovered = directory.resolve("api36-recovered.vsc3.enc")
        val limit = directory.resolve("api36-limit.vsc3.enc")
        val key = VisualAesGcm { ByteArray(32) { it.toByte() } }
        val wrongKey = VisualAesGcm { ByteArray(32) }

        assertFailsWith<VisualAuthenticationFailed> { VisualDesktopSession(file, wrongKey).close() }
        val duration = VisualDesktopSession(file, key).use {
            assertTrue(it.isEncrypted)
            assertEquals(VisualCompletion.Finished(VisualEndReason.Stopped), it.completion)
            assertTrue(it.durationMs > 24_000)
            it.durationMs
        }
        assertRandomSeeks(file, key)
        VisualDesktopSession(recovered, key).use {
            assertTrue(it.isEncrypted)
            assertEquals(VisualCompletion.RecoveredPartial, it.completion)
            assertNotNull(it.renderAt(it.durationMs))
        }
        assertRandomSeeks(recovered, key)
        VisualDesktopSession(limit, key).use {
            assertEquals(VisualCompletion.Finished(VisualEndReason.LimitReached), it.completion)
            assertTrue(limit.length() <= 4096)
        }

        val bytes = file.readBytes()
        val blocks = buildList {
            var offset = 56
            while (offset < bytes.size) {
                add(bytes[offset].toInt() to offset)
                offset += 46 + ByteBuffer.wrap(bytes, offset + 6, 4).int
            }
            assertEquals(bytes.size, offset)
        }
        assertTrue(blocks.count { it.first == 9 } >= 3)
        val variant = folder.newFile("encrypted-variant.vsc3.enc")
        for (offset in listOf(blocks.last { it.first == 9 }.second + 30, bytes.lastIndex)) {
            variant.writeBytes(bytes.copyOf().apply { this[offset] = (this[offset].toInt() xor 1).toByte() })
            assertFailsWith<VisualAuthenticationFailed> { VisualDesktopSession(variant, key).close() }
        }
        // An earlier scene remains lazily authenticated when a seek reaches its segment.
        val early = blocks.first { it.first == 3 }.second + 30
        variant.writeBytes(bytes.copyOf().apply { this[early] = (this[early].toInt() xor 1).toByte() })
        VisualDesktopSession(variant, key).use {
            assertNotNull(it.renderAt(duration))
            assertFailsWith<VisualAuthenticationFailed> { it.renderAt(100) }
        }
        variant.writeBytes(bytes.copyOf(bytes.size - 1))
        VisualDesktopSession(variant, key).use {
            assertEquals(VisualCompletion.RecoveredPartial, it.completion)
            assertEquals(duration, it.durationMs)
            assertNotNull(it.renderAt(duration))
        }
    }

    private fun assertRandomSeeks(file: File, encryption: VisualEncryptionProvider? = null) {
        val expected = VisualDesktopSession(file, encryption).use { player ->
            val times = (1..12).map { player.durationMs * it / 12 }.distinct()
            times.associateWith { frameHash(player, it) }
        }
        assertTrue(expected.values.filterNotNull().distinct().size > 1, file.name)
        val positions = expected.keys.shuffled(kotlin.random.Random(19))
        VisualDesktopSession(file, encryption).use { player ->
            for (time in positions) {
                assertEquals(expected[time], frameHash(player, time), "${file.name} at ${time}ms")
            }
        }
    }

    private fun frameHash(player: VisualDesktopSession, time: Long): Int? {
        val bitmap = player.renderAt(time) ?: return null
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.readPixels(pixels)
        return pixels.contentHashCode()
    }
}

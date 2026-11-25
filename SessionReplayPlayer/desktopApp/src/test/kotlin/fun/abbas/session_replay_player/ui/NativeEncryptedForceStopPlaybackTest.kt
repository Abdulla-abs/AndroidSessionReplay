package `fun`.abbas.session_replay_player.ui

import `fun`.abbas.replay.crypto.VisualAesGcm
import `fun`.abbas.replay.format.*
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.*
import org.junit.Assume.assumeTrue

class NativeEncryptedForceStopPlaybackTest {
    @Test fun actualForceStoppedEncryptedNativeSessionPreservesAuthenticatedPrefixAndExport() {
        val path = System.getenv("VSC3_NATIVE_ENCRYPTED_FORCE_STOP_DIR")
        val keyPath = System.getenv("VSC3_NATIVE_ENCRYPTED_FORCE_STOP_KEY_FILE")
        assumeTrue("Use the real force-stop runner with its disposable test key", !path.isNullOrBlank() && !keyPath.isNullOrBlank())
        val directory = File(checkNotNull(path))
        val pending = File(directory, "force-stop-pending.vsc3.enc")
        val recovered = File(directory, "force-stop-recovered.vsc3.enc")
        val exported = File(directory, "force-stop-exported.bin")
        val key = File(checkNotNull(keyPath)).readBytes()
        assertEquals(32, key.size)
        try {
            assertContentEquals(recovered.readBytes(), exported.readBytes())
            assertFailsWith<VisualKeyRequired> { VisualRecordingReader.open(recovered) }
            assertFailsWith<VisualAuthenticationFailed> { VisualRecordingReader.open(recovered, VisualAesGcm { ByteArray(32) { 23 } }) }
            val provider = VisualAesGcm { key.copyOf() }
            val phases = linkedMapOf<String, Long>()
            VisualRecordingReader.openForRecovery(pending, provider).use { before ->
                VisualRecordingReader.open(recovered, provider).use { after ->
                    assertTrue(before.isEncrypted && after.isEncrypted)
                    assertEquals(VisualCompletion.RecoveredPartial, before.completion)
                    assertEquals(before.completion, after.completion)
                    assertEquals(before.commitCount, after.commitCount)
                    assertEquals(before.durationMs, after.durationMs)
                    assertEquals(before.committedBytes, recovered.length())
                    val events = mutableListOf<VisualEvent>().also { after.forEachEvent(it::add) }
                    assertTrue(events.any { it.name == "action:bump-text" })
                    assertTrue(events.any { it.name.startsWith("touch:") && it.payloadJson?.contains("\"x\"") == true })
                    val texts = mutableSetOf<String>()
                    for (time in 0..after.durationMs step 25) {
                        assertEquals(before.sceneAt(time), after.sceneAt(time))
                        for (element in after.sceneAt(time)?.windows?.flatMap { it.elements }.orEmpty()) {
                            when (val paint = element.paint) {
                                is VisualPaint.Text -> {
                                    texts += paint.text
                                    if (paint.text == "Dynamic text: 1") phases.putIfAbsent("bump", time)
                                }
                                is VisualPaint.Image -> paint.resource?.let { offset ->
                                    assertNotNull(ImageIO.read(after.readPng(offset).inputStream()))
                                    phases.putIfAbsent("image", time)
                                }
                                else -> Unit
                            }
                        }
                    }
                    for (secret in listOf("ForceStopPasswordNeverCapture", "MaskedAccountName", "BlockedChildSecret")) {
                        assertFalse(texts.any { it.contains(secret) })
                    }
                    assertTrue(phases.keys.containsAll(listOf("image", "bump")))
                    File(directory, "playback-summary.json").writeText(
                        """{"commitCount":${after.commitCount},"durationMs":${after.durationMs},"completion":"RecoveredPartial","imagesVerified":true,"privacyVerified":true}""")
                }
            }
            VisualDesktopSession(exported, provider).use { session ->
                assertTrue(session.isEncrypted)
                assertEquals(VisualCompletion.RecoveredPartial, session.completion)
                val times = (phases.values + listOf(0L, session.durationMs, session.durationMs / 2)).distinct().sorted()
                val sequential = times.associateWith { time ->
                    session.renderAt(time)?.let { frame -> IntArray(frame.width * frame.height).also(frame::readPixels) }
                }
                for (time in times.reversed()) {
                    val expected = sequential.getValue(time)
                    val frame = session.renderAt(time)
                    if (expected == null) assertNull(frame) else {
                        assertNotNull(frame)
                        assertContentEquals(expected, IntArray(frame.width * frame.height).also(frame::readPixels))
                    }
                }
                for ((name, time) in phases) {
                    val frame = assertNotNull(session.renderAt(time))
                    val pixels = IntArray(frame.width * frame.height).also(frame::readPixels)
                    assertTrue(pixels.toSet().size > 2)
                    val bitmap = BufferedImage(frame.width, frame.height, BufferedImage.TYPE_INT_ARGB)
                    bitmap.setRGB(0, 0, frame.width, frame.height, pixels, 0, frame.width)
                    ImageIO.write(bitmap, "png", File(directory, "encrypted-force-stop-$name.png"))
                }
            }
        } finally { key.fill(0) }
    }
}

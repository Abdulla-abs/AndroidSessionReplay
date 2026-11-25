package `fun`.abbas.session_replay_player.ui

import `fun`.abbas.replay.format.VisualCompletion
import `fun`.abbas.replay.format.VisualEndReason
import `fun`.abbas.replay.format.VisualPaint
import `fun`.abbas.replay.format.VisualRecordingReader
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.*
import org.junit.Assume.assumeTrue

class ComposeMigrationPlaybackTest {
    @Test fun deviceComposeScenesRenderAndSeekWithoutLeakingPrivateText() {
        val path = System.getenv("VSC3_COMPOSE_MIGRATION_DIR")
        assumeTrue("Set VSC3_COMPOSE_MIGRATION_DIR to device fixtures", !path.isNullOrBlank())
        for (name in listOf("controls", "mixed", "privacy", "navigation")) {
            val file = File(checkNotNull(path), "$name.vsc3")
            val times = linkedMapOf<String, Long>()
            VisualRecordingReader.open(file).use { reader ->
                assertEquals(VisualCompletion.Finished(VisualEndReason.Stopped), reader.completion)
                for (time in 0..reader.durationMs step 25) {
                    for (element in reader.sceneAt(time)?.windows?.flatMap { it.elements }.orEmpty()) {
                        val text = (element.paint as? VisualPaint.Text)?.text ?: continue
                        assertFalse(listOf("ComposeMaskedName", "ComposeBlockedSecret", "SECRET_EDIT_TEXT_9F31",
                            "SECRET_PASSWORD_7A22", "MixedBlockedSecret").any(text::contains))
                        if (text in listOf("ComposeDynamic: 0", "ComposeDynamic: 1", "ComposeDynamic: 3",
                                "ComposePublicAlias", "ComposeItem 16", "ComposeUnderView", "ViewSidePublic")) {
                            times.putIfAbsent(text, time)
                        }
                    }
                }
                when (name) {
                    "controls" -> assertTrue(times.keys.containsAll(listOf("ComposeDynamic: 0", "ComposeDynamic: 1", "ComposeDynamic: 3", "ComposeItem 16")))
                    "mixed" -> assertTrue(times.keys.containsAll(listOf("ViewSidePublic", "ComposeUnderView")))
                    "navigation" -> assertTrue(times.containsKey("ComposeDynamic: 0"))
                }
                times["end"] = reader.durationMs
            }
            VisualDesktopSession(file).use { session ->
                val snapshots = times.values.distinct().sorted().associateWith { time ->
                    val frame = assertNotNull(session.renderAt(time))
                    IntArray(frame.width * frame.height).also(frame::readPixels)
                }
                for ((time, expected) in snapshots.entries.reversed()) {
                    val frame = assertNotNull(session.renderAt(time))
                    val pixels = IntArray(frame.width * frame.height).also(frame::readPixels)
                    assertContentEquals(expected, pixels)
                    assertTrue(pixels.toSet().size > 2)
                }
                val proofTime = times.entries.firstOrNull { it.key.startsWith("Compose") }?.value ?: times.getValue("end")
                val frame = assertNotNull(session.renderAt(proofTime))
                val pixels = IntArray(frame.width * frame.height).also(frame::readPixels)
                val bitmap = BufferedImage(frame.width, frame.height, BufferedImage.TYPE_INT_ARGB)
                bitmap.setRGB(0, 0, frame.width, frame.height, pixels, 0, frame.width)
                ImageIO.write(bitmap, "png", File(file.parentFile, "$name.png"))
            }
        }
    }
}

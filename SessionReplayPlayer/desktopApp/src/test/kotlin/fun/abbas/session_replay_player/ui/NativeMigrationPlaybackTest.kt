package `fun`.abbas.session_replay_player.ui

import `fun`.abbas.replay.format.VisualCompletion
import `fun`.abbas.replay.format.VisualEndReason
import `fun`.abbas.replay.format.VisualPaint
import `fun`.abbas.replay.format.VisualRecordingReader
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue

class NativeMigrationPlaybackTest {
    @Test fun forceStoppedHomeRecoversTheSameCommittedPrefix() {
        val path = System.getenv("VSC3_NATIVE_MIGRATION_FILE")
        assumeTrue("Set VSC3_NATIVE_MIGRATION_FILE to replay the native migration fixture", !path.isNullOrBlank())
        val directory = File(checkNotNull(path)).parentFile
        val pending = File(directory, "force-stop-pending.vsc3")
        val recovered = File(directory, "force-stop-recovered.vsc3")
        val exported = File(directory, "force-stop-exported.bin")
        assertTrue(recovered.readBytes().contentEquals(exported.readBytes()))
        VisualRecordingReader.open(pending).use { before ->
            VisualRecordingReader.open(recovered).use { after ->
                assertEquals(VisualCompletion.RecoveredPartial, before.completion)
                assertEquals(before.completion, after.completion)
                assertEquals(before.commitCount, after.commitCount)
                assertEquals(before.durationMs, after.durationMs)
                assertEquals(before.committedBytes, recovered.length())
                val events = mutableListOf<`fun`.abbas.replay.format.VisualEvent>()
                after.forEachEvent(events::add)
                assertTrue(events.any { it.name == "action:bump-text" })
                assertTrue(events.any { it.name.startsWith("touch:") && it.payloadJson?.contains("\"x\"") == true })
                for (time in listOf(after.durationMs, 0, after.durationMs / 2, after.durationMs)) {
                    assertEquals(before.sceneAt(time), after.sceneAt(time))
                }
                val texts = assertNotNull(after.sceneAt(after.durationMs)).windows.flatMap { it.elements }
                    .mapNotNull { it.paint as? VisualPaint.Text }.map { it.text }
                assertTrue(texts.contains("Dynamic text: 1"))
            }
        }
        VisualDesktopSession(recovered).use { assertNotNull(it.renderAt(it.durationMs)) }
        VisualDesktopSession(exported).use {
            assertEquals(VisualCompletion.RecoveredPartial, it.completion)
            assertNotNull(it.renderAt(it.durationMs))
        }
    }

    @Test fun deviceHomeSessionRendersAndSeeksAcrossNavigationAndPause() {
        val path = System.getenv("VSC3_NATIVE_MIGRATION_FILE")
        assumeTrue("Set VSC3_NATIVE_MIGRATION_FILE to replay the native migration fixture", !path.isNullOrBlank())
        val file = File(checkNotNull(path))
        val phases = linkedMapOf<String, Long>()
        VisualRecordingReader.open(file).use { reader ->
            assertEquals(VisualCompletion.Finished(VisualEndReason.Stopped), reader.completion)
            val names = mutableListOf<String>()
            reader.forEachEvent { names += it.name }
            assertTrue(names.containsAll(listOf("screen:MainActivity", "screen:DetailActivity", "recording:pause", "recording:resume")))
            assertFalse(names.contains("PausedEventNeverCapture"))
            var imageCount = 0
            for (time in 0..reader.durationMs step 25) {
                val scene = reader.sceneAt(time) ?: continue
                for (element in scene.windows.flatMap { it.elements }) when (val paint = element.paint) {
                    is VisualPaint.Text -> {
                        assertFalse(paint.text in setOf("PausedNeverCapture", "PasswordNeverCapture", "MaskedAccountName", "BlockedChildSecret"))
                        when (paint.text) {
                            "Screen: Detail" -> phases.putIfAbsent("detail", time)
                            "Popup window content" -> phases.putIfAbsent("popup", time)
                            "Confirm Dialog" -> phases.putIfAbsent("dialog", time)
                            "ResumedCapture" -> phases.putIfAbsent("resumed", time)
                        }
                    }
                    is VisualPaint.Image -> paint.resource?.let {
                        assertNotNull(ImageIO.read(reader.readPng(it).inputStream()))
                        imageCount++
                        phases.putIfAbsent("image", time)
                    }
                    else -> Unit
                }
            }
            assertTrue(imageCount > 0)
            assertEquals(setOf("detail", "popup", "dialog", "resumed", "image"), phases.keys)
        }
        VisualDesktopSession(file).use { session ->
            for ((phase, time) in phases.entries.reversed()) {
                val frame = assertNotNull(session.renderAt(time))
                val pixels = IntArray(frame.width * frame.height)
                frame.readPixels(pixels)
                assertTrue(pixels.toSet().size > 2)
                val output = BufferedImage(frame.width, frame.height, BufferedImage.TYPE_INT_ARGB)
                output.setRGB(0, 0, frame.width, frame.height, pixels, 0, frame.width)
                ImageIO.write(output, "png", File(file.parentFile, "native-$phase.png"))
            }
            // Compare sequential rendering with reverse seeks, including image loading.
            val times = phases.values.sorted()
            val sequential = times.map { time ->
                val frame = assertNotNull(session.renderAt(time))
                IntArray(frame.width * frame.height).also(frame::readPixels)
            }
            for (index in times.indices.reversed()) {
                val frame = assertNotNull(session.renderAt(times[index]))
                val actual = IntArray(frame.width * frame.height).also(frame::readPixels)
                assertTrue(sequential[index].contentEquals(actual))
            }
        }
    }
}

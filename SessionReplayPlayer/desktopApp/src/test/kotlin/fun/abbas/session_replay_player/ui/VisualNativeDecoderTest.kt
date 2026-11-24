package `fun`.abbas.session_replay_player.ui

import `fun`.abbas.session_replay_player.replay.decoder.VisualReplayDecoder
import `fun`.abbas.session_replay_player.replay.source.ReplayContainerDetector
import `fun`.abbas.session_replay_player.replay.source.ReplayContainerKind
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.*

class VisualNativeDecoderTest {
    @Test fun standaloneFilesOpenThroughNormalDetectorAndCorruptionFails() {
        val root=File(System.getenv("VISUAL_NATIVE_FIXTURES") ?: "../../build/visual-independent-v2")
        val files=root.listFiles()?.filter { it.name.endsWith(".replay.vsc") }.orEmpty()
        if(files.isEmpty()) return
        for(file in files) {
            assertEquals(ReplayContainerKind.PlaintextVisual,ReplayContainerDetector.detect(file))
            val doc=ReplayContainerDetector.decodeDocument(file).getOrThrow()
            assertTrue(doc.frames.isNotEmpty())
            assertTrue(doc.events.any { it.type=="recordingStopped" })
        }
        val directory=createTempDirectory("visual-decoder").toFile()
        try {
            val bytes=files.first().readBytes()
            val file=File(directory,"bad.replay.vsc")
            for(size in listOf(0,3,bytes.size-1,bytes.size-14)) {
                file.writeBytes(bytes.copyOf(size))
                assertTrue(VisualReplayDecoder.decode(file).isFailure)
            }
            val damaged=bytes.copyOf();damaged[20]=(damaged[20].toInt() xor 1).toByte();file.writeBytes(damaged)
            assertTrue(VisualReplayDecoder.decode(file).isFailure)
        } finally { directory.deleteRecursively() }
    }
}

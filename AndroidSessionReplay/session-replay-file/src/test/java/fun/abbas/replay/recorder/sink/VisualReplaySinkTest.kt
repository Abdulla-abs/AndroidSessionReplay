package `fun`.abbas.replay.recorder.sink

import `fun`.abbas.replay.recorder.api.*
import `fun`.abbas.replay.recorder.writer.AtomicReplayFileWriter
import `fun`.abbas.replay.recorder.writer.model.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class VisualReplaySinkTest {
    @Test fun standalonePromotesAndRejectsDamagedOrUnfinishedFiles() {
        val directory=createTempDirectory("visual-sink").toFile()
        try {
            val output=ReplayOutput(directory,"test.replay.vsc")
            val sink=VisualReplaySink(output,1_000_000,60_000)
            sink.open(ReplayHeader(0,100,100,1.0,"portrait","test"))
            sink.tryAddSceneSnapshot(10,listOf(ReplayWindowSnapshot("main",nodes=listOf(ReplayNode(1,type="text",left=0.0,top=0.0,right=100.0,bottom=20.0,visibility="visible",alpha=1.0,text="hello")))))
            sink.ensureRecordingStopped(RecordingStopReason.UserRequested,100)
            val success=sink.close(RecordingStopReason.UserRequested) as SinkResult.Success
            assertNull(success.format)
            assertTrue(AtomicReplayFileWriter(1_000_000).promoteStaged(success.stagedFile,output).isSuccess)
            sink.discardWorkDir()
            val bytes=output.finalFile.readBytes()
            assertEquals("VSC2",String(bytes.copyOfRange(0,4)))
            for(size in listOf(0,3,bytes.size-1,bytes.size-14)) {
                val damaged=File(directory,"damaged").apply { writeBytes(bytes.copyOf(size)) }
                assertTrue(VisualStreamIntegrity.check(damaged,1_000_000).isFailure)
            }
            val corrupt=bytes.copyOf();corrupt[20]=(corrupt[20].toInt() xor 1).toByte()
            output.tempFile.writeBytes(corrupt)
            assertTrue(AtomicReplayFileWriter(1_000_000).promoteStaged(output.tempFile,output).isFailure)
            assertArrayEquals(bytes,output.finalFile.readBytes())
            assertTrue(directory.listFiles()!!.none { it.extension=="pb" })
        } finally { directory.deleteRecursively() }
    }
}

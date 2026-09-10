package `fun`.abbas.replay.recorder.writer

import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.writer.model.FullSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import `fun`.abbas.replay.recorder.writer.model.ReplayEvent
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.model.ReplayNode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class BakCrashRecoveryTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = tempFolder.root
        AtomicFileMoves.ops = AtomicFileMoves.RealFileOps
    }

    @After
    fun tearDown() {
        AtomicFileMoves.ops = AtomicFileMoves.RealFileOps
    }

    @Test
    fun processDeathAfterFinalMovedToBak_restoresOldFinal_andDoesNotDeleteBakSilently() {
        val output = ReplayOutput(dir, "session.replay")
        val oldJson = encode(validDocument(eventType = "recordingStarted"))
        val bak = File(dir, "session.replay.bak")
        bak.writeText(oldJson)
        assertFalse(output.finalFile.exists())
        assertTrue(bak.exists())

        // Unrelated publish attempt must refuse to discard orphan bak.
        val strayTemp = output.tempFile
        strayTemp.writeText(encode(validDocument(eventType = "click")))
        try {
            AtomicFileMoves.replace(strayTemp, output.finalFile)
            fail("expected stale-backup refusal")
        } catch (error: IOException) {
            assertTrue(error.message!!.contains("Stale backup"))
            assertTrue(error.message!!.contains("PendingReplayRecovery"))
        }
        assertTrue("bak must not be silently deleted", bak.exists())
        assertEquals(oldJson, bak.readText())
        assertFalse(output.finalFile.exists())

        // Crash after final→bak and before a valid replacement temp exists.
        assertTrue(strayTemp.delete())

        val results = PendingReplayRecovery(ReplayFileIntegrityChecker(1024L * 1024L)).recover(dir)
        assertTrue(results.any { it is PendingReplayResult.Recovered })
        assertTrue(output.finalFile.exists())
        assertFalse("bak consumed into final", bak.exists())
        assertTrue(
            ReplayFileIntegrityChecker(1024L * 1024L).check(output.finalFile).isSuccess,
        )
        assertEquals(oldJson, output.finalFile.readText())
    }

    @Test
    fun processDeathWithValidTempAndBak_prefersTempThenCleansBak() {
        val output = ReplayOutput(dir, "session.replay")
        val oldJson = encode(validDocument(eventType = "recordingStarted"))
        val newJson = encode(validDocument(eventType = "click"))
        File(dir, "session.replay.bak").writeText(oldJson)
        output.tempFile.writeText(newJson)

        val results = PendingReplayRecovery(ReplayFileIntegrityChecker(1024L * 1024L)).recover(dir)
        assertTrue(results.any { it is PendingReplayResult.Recovered })
        assertTrue(output.finalFile.exists())
        assertFalse(output.tempFile.exists())
        assertFalse(File(dir, "session.replay.bak").exists())
        assertEquals(newJson, output.finalFile.readText())
    }

    @Test
    fun staleBakWithValidFinal_isRemovedWithoutTouchingFinal() {
        val output = ReplayOutput(dir, "session.replay")
        val finalJson = encode(validDocument(eventType = "click"))
        val bakJson = encode(validDocument(eventType = "recordingStarted"))
        output.finalFile.writeText(finalJson)
        File(dir, "session.replay.bak").writeText(bakJson)

        val results = PendingReplayRecovery(ReplayFileIntegrityChecker(1024L * 1024L)).recover(dir)
        assertTrue(results.any { it is PendingReplayResult.Ignored })
        assertEquals(finalJson, output.finalFile.readText())
        assertFalse(File(dir, "session.replay.bak").exists())
    }

    @Test
    fun corruptFinalWithValidBak_restoresBak() {
        val output = ReplayOutput(dir, "session.replay")
        val bakJson = encode(validDocument(eventType = "recordingStarted"))
        output.finalFile.writeText("{not-json")
        File(dir, "session.replay.bak").writeText(bakJson)

        val results = PendingReplayRecovery(ReplayFileIntegrityChecker(1024L * 1024L)).recover(dir)
        assertTrue(results.any { it is PendingReplayResult.Recovered })
        assertEquals(bakJson, output.finalFile.readText())
        assertFalse(File(dir, "session.replay.bak").exists())
        assertFalse(File(dir, "session.replay.corrupt").exists())
    }

    @Test
    fun validBakCorruptFinalValidTemp_publishFailureKeepsBakRecoverable() {
        val output = ReplayOutput(dir, "session.replay")
        val bakJson = encode(validDocument(eventType = "recordingStarted"))
        val tempJson = encode(validDocument(eventType = "click"))
        output.finalFile.writeText("{not-json")
        File(dir, "session.replay.bak").writeText(bakJson)
        output.tempFile.writeText(tempJson)

        AtomicFileMoves.ops = object : AtomicFileMoves.FileOps by AtomicFileMoves.RealFileOps {
            override fun rename(from: File, to: File): Boolean {
                // Allow bak → previous and final → bak; block temp → final publish.
                if (from.name.endsWith(".bak") && to.name.endsWith(".bak.previous")) {
                    return AtomicFileMoves.RealFileOps.rename(from, to)
                }
                if (from.name == "session.replay" && to.name.endsWith(".bak")) {
                    return AtomicFileMoves.RealFileOps.rename(from, to)
                }
                if (from.name.endsWith(".bak.previous") && to.name == "session.replay") {
                    return AtomicFileMoves.RealFileOps.rename(from, to)
                }
                return false
            }

            override fun copy(from: File, to: File) {
                throw IOException("simulated temp publish failure")
            }
        }

        val results = PendingReplayRecovery(ReplayFileIntegrityChecker(1024L * 1024L)).recover(dir)

        // Temp promote fails; bak phase / restore must leave recoverable good content.
        assertTrue(output.tempFile.exists())
        assertEquals(tempJson, output.tempFile.readText())
        assertTrue(
            "good bak content must remain as final or bak/previous",
            output.finalFile.exists() && output.finalFile.readText() == bakJson ||
                File(dir, "session.replay.bak").takeIf { it.exists() }?.readText() == bakJson ||
                File(dir, "session.replay.bak.previous").takeIf { it.exists() }?.readText() == bakJson,
        )
        assertFalse(
            "corrupt final must not be the recovered final",
            output.finalFile.exists() && output.finalFile.readText() == "{not-json",
        )

        // A second recovery with real ops must be able to finish from retained artifacts.
        AtomicFileMoves.ops = AtomicFileMoves.RealFileOps
        val second = PendingReplayRecovery(ReplayFileIntegrityChecker(1024L * 1024L)).recover(dir)
        assertTrue(
            second.any {
                it is PendingReplayResult.Recovered || it is PendingReplayResult.Ignored
            } || output.finalFile.exists(),
        )
        assertTrue(output.finalFile.exists())
        assertTrue(
            ReplayFileIntegrityChecker(1024L * 1024L).check(output.finalFile).isSuccess,
        )
        // Prefer valid temp on retry; either temp or bak is acceptable as long as not corrupt.
        val finalText = output.finalFile.readText()
        assertTrue(finalText == tempJson || finalText == bakJson)
        assertFalse(File(dir, "session.replay.bak.previous").exists())
    }

    private fun encode(document: ReplayDocument): String =
        ReplayJson.format.encodeToString(ReplayDocument.serializer(), document)

    private fun validDocument(eventType: String) = ReplayDocument(
        format = ReplayWriterValidator.FORMAT,
        version = ReplayWriterValidator.VERSION,
        header = ReplayHeader(
            createdAtMs = 1L,
            screenWidthPx = 10,
            screenHeightPx = 10,
            density = 1.0,
            orientation = "portrait",
            recorderVersion = "test",
        ),
        frames = listOf(
            FullSnapshotFrame(
                timestampMs = 0L,
                screenId = "s",
                nodes = listOf(
                    ReplayNode(
                        id = 1L,
                        type = "view",
                        left = 0.0,
                        top = 0.0,
                        right = 10.0,
                        bottom = 10.0,
                        visibility = "visible",
                        alpha = 1.0,
                    ),
                ),
            ),
        ),
        events = listOf(ReplayEvent(type = eventType, timestampMs = 0L)),
    )
}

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

class AtomicFileMovesLegacyTest {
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
    fun replaceWhenAbsentUsesRename() {
        val finalFile = File(dir, "session.replay")
        val temp = File(dir, "session.replay.tmp")
        temp.writeText("new-content")

        AtomicFileMoves.replace(temp, finalFile)

        assertEquals("new-content", finalFile.readText())
        assertFalse(temp.exists())
    }

    @Test
    fun replaceUsesBackupAndPreservesOldFinalWhenRenameAndCopyFail() {
        val finalFile = File(dir, "session.replay")
        val temp = File(dir, "session.replay.tmp")
        finalFile.writeText("old-good")
        temp.writeText("new-content")

        AtomicFileMoves.ops = object : AtomicFileMoves.FileOps by AtomicFileMoves.RealFileOps {
            override fun rename(from: File, to: File): Boolean {
                // Allow moving final -> bak, but block temp -> final and any other rename.
                if (from.name == "session.replay" && to.name.endsWith(".bak")) {
                    return AtomicFileMoves.RealFileOps.rename(from, to)
                }
                if (from.name.endsWith(".bak") && to.name == "session.replay") {
                    return AtomicFileMoves.RealFileOps.rename(from, to)
                }
                return false
            }

            override fun copy(from: File, to: File) {
                throw IOException("simulated copy failure")
            }
        }

        try {
            AtomicFileMoves.replace(temp, finalFile)
            fail("expected IOException")
        } catch (error: IOException) {
            assertTrue(
                error.message!!.contains("temp retained") ||
                    error.message!!.contains("copy") ||
                    error.cause?.message?.contains("copy") == true,
            )
        }

        assertTrue(finalFile.exists())
        assertEquals("old-good", finalFile.readText())
        assertTrue("temp must be retained for recovery", temp.exists())
        assertEquals("new-content", temp.readText())
        assertFalse(File(dir, "session.replay.bak").exists())
    }

    @Test
    fun replacePreservesOldFinalWhenCopyWritesPartialThenFails() {
        val finalFile = File(dir, "session.replay")
        val temp = File(dir, "session.replay.tmp")
        finalFile.writeText("old-good")
        temp.writeText("new-content")

        AtomicFileMoves.ops = object : AtomicFileMoves.FileOps by AtomicFileMoves.RealFileOps {
            override fun rename(from: File, to: File): Boolean {
                if (from.name == "session.replay" && to.name.endsWith(".bak")) {
                    return AtomicFileMoves.RealFileOps.rename(from, to)
                }
                if (from.name.endsWith(".bak") && to.name == "session.replay") {
                    return AtomicFileMoves.RealFileOps.rename(from, to)
                }
                return false
            }

            override fun copy(from: File, to: File) {
                AtomicFileMoves.RealFileOps.copy(from, to)
                throw IOException("simulated post-copy failure")
            }
        }

        try {
            AtomicFileMoves.replace(temp, finalFile)
            fail("expected IOException")
        } catch (_: IOException) {
            // expected
        }

        assertEquals("old-good", finalFile.readText())
        assertTrue(temp.exists())
        assertEquals("new-content", temp.readText())
    }

    @Test
    fun replaceSuccessRemovesBackup() {
        val finalFile = File(dir, "session.replay")
        val temp = File(dir, "session.replay.tmp")
        finalFile.writeText("old-good")
        temp.writeText("new-content")

        AtomicFileMoves.replace(temp, finalFile)

        assertEquals("new-content", finalFile.readText())
        assertFalse(temp.exists())
        assertFalse(File(dir, "session.replay.bak").exists())
    }

    @Test
    fun failedReplaceAllowsRecoveryToRetry() {
        val output = ReplayOutput(dir, "session.replay")
        output.tempFile.writeText(
            ReplayJson.format.encodeToString(ReplayDocument.serializer(), validDocument()),
        )

        AtomicFileMoves.ops = object : AtomicFileMoves.FileOps by AtomicFileMoves.RealFileOps {
            override fun rename(from: File, to: File): Boolean = false
            override fun copy(from: File, to: File) {
                throw IOException("first publish attempt fails")
            }
        }
        try {
            AtomicFileMoves.replace(output.tempFile, output.finalFile)
            fail("expected failure")
        } catch (_: IOException) {
            // expected
        }
        assertTrue(output.tempFile.exists())
        assertFalse(output.finalFile.exists())

        AtomicFileMoves.ops = AtomicFileMoves.RealFileOps
        val results = PendingReplayRecovery(ReplayFileIntegrityChecker(maxFileBytes = 1024L * 1024L))
            .recover(dir)
        assertEquals(1, results.size)
        assertTrue(results.single() is PendingReplayResult.Recovered)
        assertTrue(output.finalFile.exists())
        assertFalse(output.tempFile.exists())
        assertTrue(
            ReplayFileIntegrityChecker(maxFileBytes = 1024L * 1024L).check(output.finalFile).isSuccess,
        )
    }

    @Test
    fun moveIfAbsentRejectsExistingDestination() {
        val finalFile = File(dir, "session.replay")
        val temp = File(dir, "session.replay.tmp")
        finalFile.writeText("existing")
        temp.writeText("new")

        try {
            AtomicFileMoves.moveIfAbsent(temp, finalFile)
            fail("expected IOException")
        } catch (error: IOException) {
            assertEquals("Destination already exists", error.message)
        }
        assertEquals("existing", finalFile.readText())
        assertTrue(temp.exists())
    }

    @Test
    fun moveIfAbsentCopyFallbackDoesNotTruncateExistingRace() {
        val finalFile = File(dir, "session.replay")
        val temp = File(dir, "session.replay.tmp")
        temp.writeText("new")

        AtomicFileMoves.ops = object : AtomicFileMoves.FileOps by AtomicFileMoves.RealFileOps {
            override fun rename(from: File, to: File): Boolean {
                // First rename (temp -> final) fails; staging rename also fails after race.
                if (from == temp || from.name == temp.name) return false
                if (from.name.endsWith(".publish.tmp")) {
                    // Simulate another writer creating final between exists-check and rename.
                    finalFile.writeText("racer-won")
                    return false
                }
                return AtomicFileMoves.RealFileOps.rename(from, to)
            }
        }

        try {
            AtomicFileMoves.moveIfAbsent(temp, finalFile)
            fail("expected IOException")
        } catch (error: IOException) {
            assertTrue(
                error.message!!.contains("already exists") ||
                    error.message!!.contains("Cannot publish"),
            )
        }
        assertEquals("racer-won", finalFile.readText())
        assertTrue("temp retained", temp.exists())
        assertFalse(File(dir, "session.replay.publish.tmp").exists())
    }

    private fun validDocument() = ReplayDocument(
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
        events = listOf(ReplayEvent(type = "recordingStarted", timestampMs = 0L)),
    )
}

package `fun`.abbas.replay.sdk

import `fun`.abbas.replay.crypto.VisualAesGcm
import `fun`.abbas.replay.format.VisualCompletion
import `fun`.abbas.replay.format.VisualEndReason
import `fun`.abbas.replay.format.VisualKeyRequired
import `fun`.abbas.replay.format.VisualRecordingReader
import `fun`.abbas.replay.format.VisualRecordingWriter
import java.io.File
import java.io.IOException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PendingVisualFilesTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun activeRecordingIsSkippedUntilReleased() {
        val pending = PendingVisualFiles.reserve(folder.root, false)
        try {
            write(pending, finish = true)
            assertTrue(PendingVisualFiles.recover(folder.root, null).isEmpty())
            assertTrue(pending.exists())
        } finally { PendingVisualFiles.release(pending) }
        val result = PendingVisualFiles.recover(folder.root, null).single() as VisualRecoveryResult.Published
        assertEquals(VisualCompletion.Finished(VisualEndReason.Stopped), result.completion)
        assertFalse(pending.exists())
        assertTrue(PendingVisualFiles.recover(folder.root, null).isEmpty())
    }

    @Test fun publicationConflictPreservesBothFilesAndCanBeRetried() {
        val pending = folder.newFile("replay-conflict.vsc3.pending")
        write(pending, finish = true)
        val original = pending.readBytes()
        val target = folder.newFile("replay-conflict.vsc3").apply { writeText("existing recording") }
        assertThrows(IOException::class.java) { PendingVisualFiles.publish(pending) }
        assertTrue(PendingVisualFiles.recover(folder.root, null).single() is VisualRecoveryResult.Rejected)
        assertArrayEquals(original, pending.readBytes())
        assertEquals("existing recording", target.readText())
        assertTrue(target.delete())
        val result = PendingVisualFiles.recover(folder.root, null).single() as VisualRecoveryResult.Published
        assertEquals(VisualCompletion.Finished(VisualEndReason.Stopped), result.completion)
        assertArrayEquals(original, result.file.readBytes())
    }

    @Test fun tornTailPublishesOnlyCommittedPrefixWithoutInventingNormalStop() {
        val pending = folder.newFile("replay-torn.vsc3.pending")
        write(pending, finish = false)
        val committed = pending.readBytes()
        pending.appendBytes(byteArrayOf(4, 0, 1))
        val result = PendingVisualFiles.recover(folder.root, null).single() as VisualRecoveryResult.Published
        assertEquals(VisualCompletion.RecoveredPartial, result.completion)
        assertArrayEquals(committed, result.file.readBytes())
        VisualRecordingReader.openForRecovery(result.file).use {
            assertEquals(1L, it.commitCount)
            assertEquals(VisualCompletion.RecoveredPartial, it.completion)
            val names = mutableListOf<String>()
            it.forEachEvent { event -> names += event.name }
            assertEquals(listOf("accepted"), names)
        }
    }

    @Test fun unrelatedLegacyFilesAreNeverTouched() {
        val files = listOf("old.tmp", "old.bak", "old.bak.previous", "old.publish.tmp",
            "unrelated.vsc3.pending", "replay-final.vsc3").map {
            folder.newFile(it).apply { writeText(it) }
        }
        assertTrue(PendingVisualFiles.recover(folder.root, null).isEmpty())
        files.forEach { assertEquals(it.name, it.readText()) }
    }

    @Test fun encryptedPendingWithoutKeyIsRetained() {
        val pending = folder.newFile("replay-secret.vsc3.enc.pending").apply { writeText("VSC3ENC2") }
        val original = pending.readBytes()
        val result = PendingVisualFiles.recover(folder.root, null).single() as VisualRecoveryResult.Rejected
        assertTrue(result.cause is VisualKeyRequired)
        assertArrayEquals(original, pending.readBytes())
        assertFalse(File(folder.root, "replay-secret.vsc3.enc").exists())
    }

    @Test fun malformedAccessKeyRejectsOnlyItsFile() {
        val encrypted = folder.newFile("replay-encrypted.vsc3.enc.pending")
        VisualRecordingWriter(encrypted, 4096, VisualAesGcm { ByteArray(32) }).use {
            it.appendEvent(7, "encrypted")
        }
        val original = encrypted.readBytes()
        val plain = folder.newFile("replay-plain.vsc3.pending")
        write(plain, finish = true)

        val results = PendingVisualFiles.recover(folder.root, VisualAesGcm { ByteArray(31) })

        val rejected = results.filterIsInstance<VisualRecoveryResult.Rejected>().single()
        assertEquals(encrypted, rejected.pendingFile)
        assertArrayEquals(original, encrypted.readBytes())
        assertFalse(File(folder.root, "replay-encrypted.vsc3.enc").exists())
        val published = results.filterIsInstance<VisualRecoveryResult.Published>().single()
        assertEquals("replay-plain.vsc3", published.file.name)
        assertEquals(VisualCompletion.Finished(VisualEndReason.Stopped), published.completion)
        assertFalse(plain.exists())
    }

    @Test fun reservationsAreUniqueAndDirectoryFailureDoesNotOverwriteFile() {
        val first = PendingVisualFiles.reserve(folder.root, false)
        val second = PendingVisualFiles.reserve(folder.root, false)
        try { assertNotEquals(first, second) } finally {
            PendingVisualFiles.release(first)
            PendingVisualFiles.release(second)
        }
        val blocker = folder.newFile("blocked").apply { writeText("keep") }
        assertThrows(IOException::class.java) { PendingVisualFiles.reserve(blocker, false) }
        assertEquals("keep", blocker.readText())
    }

    private fun write(file: File, finish: Boolean) {
        VisualRecordingWriter(file, 4096).use {
            it.appendEvent(7, "accepted")
            if (finish) it.finish(VisualEndReason.Stopped)
        }
    }
}

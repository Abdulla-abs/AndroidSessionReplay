package `fun`.abbas.replay.crypto

import `fun`.abbas.replay.format.VisualAuthenticationFailed
import `fun`.abbas.replay.format.VisualCompletion
import `fun`.abbas.replay.format.VisualEncryptedTruncated
import `fun`.abbas.replay.format.VisualEndReason
import `fun`.abbas.replay.format.VisualEvent
import `fun`.abbas.replay.format.VisualFileLimit
import `fun`.abbas.replay.format.VisualKeyRequired
import `fun`.abbas.replay.format.VisualRecordingReader
import `fun`.abbas.replay.format.VisualRecordingWriter
import `fun`.abbas.replay.format.VisualScene
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VisualAesGcmTest {
    @get:Rule val folder = TemporaryFolder()
    private val key = VisualAesGcm(::fixtureKey)

    @Test
    fun readsIndependentHkdfAndAesGcmWireVector() {
        // HMAC-SHA256 and AESGCM output generated independently with Python cryptography.
        val hex = "56534333454e4331202122232425262728292a2b2c2d2e2f303132333435363738393a3b3c3d3e3f" +
            "4f4c4d6132ff50ea0ff694d0fabb34d7" +
            "0400000000070000000700000000e55e8ad242dda431c2814affe041e0b85df1876b91af62eb67d15fcf8cae9ec53982f0699b2ce6" +
            "05000000001c0000001c00000000cfa30f7e2e676851967fc8d81f367c9029d8856637d63ebc841f1c52c8f659da18a3041e60ea5b66b8b428f34e0c6dcf5e8b11af448af28251e7da1b" +
            "06000000002900000029000000007c11c9856dbb597a5b33df956a12885008d39f8d102a68cd998074829e7841d70232439cbe10a8650814c67c06a6cbf6ad349edaae91102f9010238d780e7d4c6de43849f90c974767"
        val file = folder.newFile().apply { writeBytes(hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()) }
        VisualRecordingReader.open(file, key).use {
            assertEquals(VisualCompletion.Finished(VisualEndReason.Stopped), it.completion)
            assertEquals(listOf(VisualEvent(125, "go!")), buildList { it.forEachEvent(::add) })
        }
    }

    @Test
    fun protectsFramingTagsAndEndAndRejectsWrongKey() {
        val file = folder.newFile()
        val recording = eventRecording()
        assertEquals(0, ByteBuffer.wrap(recording, 56 + 10, 4).int)
        file.writeBytes(recording)
        assertThrows(VisualKeyRequired::class.java) { VisualRecordingReader.open(file).close() }
        assertThrows(VisualAuthenticationFailed::class.java) {
            VisualRecordingReader.open(file, VisualAesGcm { ByteArray(32) }).close()
        }
        val offsets = listOf(8, 55, 56, 56 + 9, 56 + 14, 56 + 30, recording.lastIndex)
        for (offset in offsets) {
            file.writeBytes(recording.copyOf().apply { this[offset] = (this[offset].toInt() xor 1).toByte() })
            assertThrows("offset $offset", VisualAuthenticationFailed::class.java) {
                VisualRecordingReader.open(file, key).use { it.forEachEvent { _ -> } }
            }
        }
        file.writeBytes(recording + byteArrayOf(0))
        assertThrows(VisualAuthenticationFailed::class.java) { VisualRecordingReader.open(file, key).close() }
    }

    @Test
    fun rejectsReorderedAndCrossFileBlocksAtAuthenticatedPositions() {
        val file = folder.newFile()
        val first = eventRecording()
        val second = eventRecording()
        assertFalse(first.copyOfRange(8, 40).contentEquals(second.copyOfRange(8, 40)))
        val start = 56
        val bodyBytes = 46 + ByteBuffer.wrap(first, start + 6, 4).int
        val nextEvent = start + bodyBytes + 74
        val reordered = first.copyOf()
        first.copyInto(reordered, nextEvent, start, start + bodyBytes)
        first.copyInto(reordered, start, nextEvent, nextEvent + bodyBytes)
        file.writeBytes(reordered)
        assertThrows(VisualAuthenticationFailed::class.java) { VisualRecordingReader.open(file, key).close() }
        file.writeBytes(first.copyOf().also { second.copyInto(it, start, start, start + bodyBytes) })
        assertThrows(VisualAuthenticationFailed::class.java) {
            VisualRecordingReader.open(file, key).use { it.forEachEvent { _ -> } }
        }
    }

    @Test
    fun truncationReturnsOnlyAuthenticatedCommits() {
        val file = folder.newFile()
        val recording = eventRecording()
        val firstCommitEnd = 56 + 46 + 9 + 74
        for (length in listOf(56, firstCommitEnd - 1, firstCommitEnd, firstCommitEnd + 38, recording.size - 1)) {
            file.writeBytes(recording.copyOf(length))
            if (length < firstCommitEnd) {
                assertThrows(VisualEncryptedTruncated::class.java) { VisualRecordingReader.open(file, key).close() }
            } else VisualRecordingReader.open(file, key).use {
                assertEquals(VisualCompletion.RecoveredPartial, it.completion)
                assertEquals(if (length == recording.size - 1) 2L else 1L, it.commitCount)
            }
        }
    }

    @Test
    fun recoveryAuthenticatesEarlierSegmentsBeforePublication() {
        val file = folder.newFile()
        val final = VisualScene(64, 64, emptyList())
        val damaged: Long
        VisualRecordingWriter(file, 10_000, key).use {
            it.appendScene(0, final)
            damaged = file.length()
            it.appendScene(100, final.copy(width = 128))
            it.appendScene(3_001, final)
            it.finish(VisualEndReason.Stopped)
        }
        VisualRecordingReader.openForRecovery(file, key).use {
            assertEquals(VisualCompletion.Finished(VisualEndReason.Stopped), it.completion)
        }
        RandomAccessFile(file, "rw").use {
            it.seek(damaged + 30)
            val byte = it.readUnsignedByte()
            it.seek(it.filePointer - 1)
            it.writeByte(byte xor 1)
        }
        VisualRecordingReader.open(file, key).use {
            assertEquals(final, it.sceneAt(3_001))
        }
        assertThrows(VisualAuthenticationFailed::class.java) {
            VisualRecordingReader.openForRecovery(file, key).close()
        }
    }

    @Test
    fun chargesFramingAndWipesAcquiredKey() {
        val file = folder.newFile()
        val disposable = fixtureKey()
        // Header (56), one event (55), its commit (74), and the authenticated end (87).
        VisualRecordingWriter(file, 272, VisualAesGcm { disposable }).use {
            assertArrayEquals(ByteArray(32), disposable)
            it.appendEvent(1, "first")
            assertThrows(VisualFileLimit::class.java) { it.appendEvent(2, "other") }
            it.finish(VisualEndReason.LimitReached)
        }
        assertEquals(272L, file.length())
        VisualRecordingReader.open(file, key).use {
            assertEquals(VisualCompletion.Finished(VisualEndReason.LimitReached), it.completion)
        }
    }

    private fun eventRecording(): ByteArray {
        val file = folder.newFile()
        VisualRecordingWriter(file, 10_000, key).use {
            it.appendEvent(1, "first")
            it.appendEvent(2, "other")
            it.finish(VisualEndReason.Stopped)
        }
        return file.readBytes()
    }

    private fun fixtureKey() = ByteArray(32) { it.toByte() }
}

package `fun`.abbas.replay.crypto

import `fun`.abbas.replay.format.VisualAuthenticationFailed
import `fun`.abbas.replay.format.VisualCompletion
import `fun`.abbas.replay.format.VisualEncryptedTruncated
import `fun`.abbas.replay.format.VisualEndReason
import `fun`.abbas.replay.format.VisualEvent
import `fun`.abbas.replay.format.VisualFormatRevision
import `fun`.abbas.replay.format.VisualKeyRequired
import `fun`.abbas.replay.format.VisualPaint
import `fun`.abbas.replay.format.VisualRecordingReader
import `fun`.abbas.replay.format.VisualRecordingWriter
import java.io.IOException
import javax.imageio.ImageIO
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VisualEncryptedProtocolVectorsTest {
    @get:Rule val folder = TemporaryFolder()
    private val provider = VisualAesGcm { ByteArray(32) { it.toByte() } }

    @Test
    fun independentFileAuthenticatesIndexAndSeeksAcrossResourceBinding() {
        val file = folder.newFile().apply { writeBytes(vector("indexed.vsc3.enc")) }
        val header = file.readBytes().copyOfRange(0, 56)
        provider.open(header.copyOfRange(8, 40)).use { cipher ->
            assertArrayEquals(header.copyOfRange(40, 56), cipher.seal(ByteArray(12), header.copyOf(40), ByteArray(0)))
        }
        assertThrows(VisualKeyRequired::class.java) { VisualRecordingReader.open(file).close() }
        VisualRecordingReader.openForRecovery(file, provider).use { reader ->
            assertEquals(VisualCompletion.Finished(VisualEndReason.Stopped), reader.completion)
            assertEquals(13L, reader.commitCount)
            assertEquals(24_008L, reader.durationMs)
            assertEquals(3_673L, reader.committedBytes)
            assertEquals(listOf(8L, 7L), reader.sceneAt(24_008)!!.windows.map { it.id })
            assertEquals(listOf(2L, 3L), reader.sceneAt(24_008)!!.windows.map { it.generation })
            assertEquals(340L, imageAt(reader, 125).resource)
            assertNull(imageAt(reader, 124).resource)
            assertEquals(0x801080ff.toInt(), ImageIO.read(reader.readPng(340).inputStream()).getRGB(0, 0))
            assertEquals(listOf(VisualEvent(125, "触摸", "{\"x\":1.25}")), buildList { reader.forEachEvent { add(it) } })
        }
    }

    @Test
    fun exactTruncationsExposeOnlyAuthenticatedCommits() {
        val bytes = vector("indexed.vsc3.enc")
        val file = folder.newFile()
        for (length in listOf(0, 8, 55, 56, 339, 340, 341, 369, 370, 455, 456, 576, 577, 650, 651,
            3673, 3674, 3745, 3840, 3841, 3927)) {
            file.writeBytes(bytes.copyOf(length))
            val expected = when {
                length < 340 -> 0L
                length < 651 -> 1L
                length == 651 -> 2L
                else -> 13L
            }
            if (expected == 0L) {
                assertThrows("cut at $length", VisualEncryptedTruncated::class.java) {
                    VisualRecordingReader.openForRecovery(file, provider).close()
                }
            } else VisualRecordingReader.openForRecovery(file, provider).use { reader ->
                assertEquals("cut at $length", VisualCompletion.RecoveredPartial, reader.completion)
                assertEquals("cut at $length", expected, reader.commitCount)
                assertEquals(if (expected == 1L) null else 340L, imageAt(reader, reader.durationMs).resource)
            }
        }
    }

    @Test
    fun rejectsTamperedSaltFramingDataIndexAndEnd() {
        val golden = vector("indexed.vsc3.enc")
        val file = folder.newFile()
        for (offset in listOf(0, 8, 55, 340, 346, 354, 370, 650, 3775, 3927)) {
            file.writeBytes(golden.copyOf().apply { this[offset] = (this[offset].toInt() xor 1).toByte() })
            assertThrows("byte $offset", VisualAuthenticationFailed::class.java) {
                VisualRecordingReader.openForRecovery(file, provider).close()
            }
        }
        file.writeBytes(golden.copyOfRange(0, 340) + golden.copyOfRange(456, 577) +
            golden.copyOfRange(340, 456) + golden.copyOfRange(577, golden.size))
        assertThrows(VisualAuthenticationFailed::class.java) { VisualRecordingReader.openForRecovery(file, provider).close() }
    }

    @Test
    fun rejectsAuthenticatedRecordWithIncompletePayload() {
        val file = folder.newFile().apply { writeBytes(vector("malformed-authenticated.vsc3.enc")) }
        val error = assertThrows(IOException::class.java) { VisualRecordingReader.openForRecovery(file, provider).close() }
        assertEquals("Incomplete authenticated payload", error.message)
    }

    @Test
    fun authenticatesTheNewRevisionAndItsHistoricalResource() {
        val golden = vector("dormant-image.vsc3.enc")
        val file = folder.newFile().apply { writeBytes(golden) }
        assertTrue(VisualRecordingReader.requiresKey(file))
        val written = folder.newFile()
        VisualRecordingReader.openForRecovery(file, provider).use { reader ->
            assertEquals(VisualCompletion.Finished(VisualEndReason.Stopped), reader.completion)
            assertEquals(5L, reader.commitCount)
            assertEquals(VisualPaint.Image(56), reader.sceneAt(200)!!.windows.single().elements.single().paint)
            assertEquals(0x801080ff.toInt(), ImageIO.read(reader.readPng(56).inputStream()).getRGB(0, 0))
            VisualRecordingWriter(written, 30_000, provider, VisualFormatRevision.V2).use { writer ->
                val image = writer.appendImage(0, reader.sceneAt(0)!!, VisualRecordingWriter.NewImage(11, reader.readPng(56)))
                writer.appendScene(100, reader.sceneAt(100)!!)
                writer.appendScene(200, reader.sceneAt(200)!!, image)
                writer.finish(VisualEndReason.Stopped)
            }
        }
        assertEquals("VSC3ENC2", written.readBytes().copyOf(8).decodeToString())
        VisualRecordingReader.openForRecovery(written, provider).use { reader ->
            assertEquals(VisualCompletion.Finished(VisualEndReason.Stopped), reader.completion)
            assertEquals(VisualPaint.Image(56), reader.sceneAt(200)!!.windows.single().elements.single().paint)
        }
        file.writeBytes(golden.copyOf(659))
        VisualRecordingReader.openForRecovery(file, provider).use { reader ->
            assertEquals(VisualCompletion.RecoveredPartial, reader.completion)
            assertEquals(3L, reader.commitCount)
            assertEquals(VisualPaint.Image(56), reader.sceneAt(200)!!.windows.single().elements.single().paint)
        }
        val downgraded = golden.copyOf().apply { this[7] = '1'.code.toByte() }
        val corrupted = golden.copyOf().apply { this[86] = (this[86].toInt() xor 1).toByte() }
        for (variant in listOf(downgraded, corrupted)) {
            file.writeBytes(variant)
            assertThrows(VisualAuthenticationFailed::class.java) { VisualRecordingReader.openForRecovery(file, provider).close() }
        }
    }

    private fun imageAt(reader: VisualRecordingReader, time: Long) = reader.sceneAt(time)!!.windows
        .flatMap { it.elements }.single { it.id == 13L }.paint as VisualPaint.Image

    private fun vector(name: String): ByteArray = checkNotNull(javaClass.getResourceAsStream("/vsc3/$name")).use { it.readBytes() }
}

package `fun`.abbas.replay.format

import java.io.RandomAccessFile
import java.util.zip.CRC32
import java.util.zip.Deflater
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VisualBlockBoundsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun rejectsInvalidLengthsBeforeAllocatingOrReadingPayload() {
        for ((plain, stored) in listOf(-1 to 1, 0 to 0, Int.MAX_VALUE to 1,
            (BLOCK_LIMIT + 1) to 1, 1 to -1, 1 to 0, 1 to Int.MAX_VALUE, 1 to 2)) {
            val file = folder.newFile()
            RandomAccessFile(file, "rw").use {
                it.writeByte(EVENT); it.writeByte(0)
                it.writeInt(plain); it.writeInt(stored); it.writeInt(0)
                it.seek(0)
                assertThrows("plain=$plain stored=$stored", CorruptReplay::class.java) { it.readBlock(it.length()) }
            }
        }
    }

    @Test fun rejectsCompressedExpansionBeyondDeclaredSizeAndTrailingData() {
        val compressed = Deflater(6).let { deflater ->
            try {
                deflater.setInput(ByteArray(4096)); deflater.finish()
                val buffer = ByteArray(4096)
                buffer.copyOf(deflater.deflate(buffer))
            } finally { deflater.end() }
        }
        reject(1, 128, compressed, CorruptReplay::class.java)
        reject(1, 4096, compressed + byteArrayOf(0), CorruptReplay::class.java)
        reject(1, 4096, compressed.copyOf(compressed.size - 1), CorruptReplay::class.java)
    }

    @Test fun rejectsUnknownCodecEvenWithValidChecksum() {
        reject(255, 1, byteArrayOf(1), UnsupportedVisualReplay::class.java)
    }

    private fun reject(codec: Int, plain: Int, payload: ByteArray, error: Class<out Throwable>) {
        val crc = CRC32().apply {
            update(EVENT); update(codec); addInt(plain); addInt(payload.size); update(payload)
        }
        RandomAccessFile(folder.newFile(), "rw").use {
            it.writeByte(EVENT); it.writeByte(codec); it.writeInt(plain)
            it.writeInt(payload.size); it.writeInt(crc.value.toInt()); it.write(payload); it.seek(0)
            assertThrows(error) { it.readBlock(it.length()) }
        }
    }
}

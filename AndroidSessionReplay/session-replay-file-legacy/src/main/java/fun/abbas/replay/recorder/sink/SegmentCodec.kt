package `fun`.abbas.replay.recorder.sink

import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.util.zip.CRC32

/**
 * Binary codec for temporary on-disk recording segments.
 * This is an internal format only — final output remains Replay Format v1 JSON.
 *
 * Layout:
 * magic(4) version(1) sequence(8) type(1) length(4) payload(N) crc32(4)
 * CRC covers all bytes before the CRC field.
 */
object SegmentCodec {
    const val MAGIC: Int = 0x41535253 // "ASRS"
    const val VERSION: Byte = 1
    const val HEADER_BYTES: Int = 4 + 1 + 8 + 1 + 4
    const val TRAILER_BYTES: Int = 4

    enum class Type(val code: Byte) {
        FRAME(1),
        EVENT(2),
        RESOURCE(3),
        ;

        companion object {
            fun fromCode(code: Byte): Type? = entries.firstOrNull { it.code == code }
        }
    }

    data class Record(
        val sequence: Long,
        val type: Type,
        val payload: ByteArray,
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Record) return false
            return sequence == other.sequence &&
                type == other.type &&
                payload.contentEquals(other.payload)
        }

        override fun hashCode(): Int {
            var result = sequence.hashCode()
            result = 31 * result + type.hashCode()
            result = 31 * result + payload.contentHashCode()
            return result
        }
    }

    fun encode(sequence: Long, type: Type, payload: ByteArray): ByteArray {
        require(sequence >= 0L) { "sequence must be >= 0" }
        require(payload.size.toLong() <= Int.MAX_VALUE.toLong()) { "payload too large" }
        val out = ByteArrayOutputStream(HEADER_BYTES + payload.size + TRAILER_BYTES)
        DataOutputStream(out).use { data ->
            data.writeInt(MAGIC)
            data.writeByte(VERSION.toInt())
            data.writeLong(sequence)
            data.writeByte(type.code.toInt())
            data.writeInt(payload.size)
            data.write(payload)
            data.flush()
        }
        val withoutCrc = out.toByteArray()
        val crc = CRC32().also { it.update(withoutCrc) }.value.toInt()
        DataOutputStream(out).use { it.writeInt(crc) }
        return out.toByteArray()
    }

    fun decode(file: File): Record? {
        if (!file.isFile || file.length() < HEADER_BYTES + TRAILER_BYTES) return null
        return try {
            BufferedInputStream(FileInputStream(file)).use { raw ->
                val crc = CRC32()
                val header = ByteArray(HEADER_BYTES)
                if (raw.read(header) != HEADER_BYTES) return null
                crc.update(header)
                DataInputStream(ByteArrayInputStream(header)).use { data ->
                    val magic = data.readInt()
                    if (magic != MAGIC) return null
                    val version = data.readByte()
                    if (version != VERSION) return null
                    val sequence = data.readLong()
                    if (sequence < 0L) return null
                    val type = Type.fromCode(data.readByte()) ?: return null
                    val length = data.readInt()
                    if (length < 0) return null
                    if (file.length() != (HEADER_BYTES + length + TRAILER_BYTES).toLong()) return null
                    val payload = ByteArray(length)
                    DataInputStream(raw).readFully(payload)
                    crc.update(payload)
                    val expectedCrc = DataInputStream(raw).readInt()
                    if (expectedCrc != crc.value.toInt()) return null
                    Record(sequence = sequence, type = type, payload = payload)
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Decodes a complete segment. Returns null when magic/version/type/length/CRC are invalid
     * or the buffer is truncated.
     */
    fun decode(bytes: ByteArray): Record? {
        if (bytes.size < HEADER_BYTES + TRAILER_BYTES) return null
        return try {
            DataInputStream(ByteArrayInputStream(bytes)).use { data ->
                val magic = data.readInt()
                if (magic != MAGIC) return null
                val version = data.readByte()
                if (version != VERSION) return null
                val sequence = data.readLong()
                if (sequence < 0L) return null
                val type = Type.fromCode(data.readByte()) ?: return null
                val length = data.readInt()
                if (length < 0) return null
                val expectedSize = HEADER_BYTES + length + TRAILER_BYTES
                if (bytes.size != expectedSize) return null
                val payload = ByteArray(length)
                data.readFully(payload)
                val expectedCrc = data.readInt()
                val actualCrc = CRC32().also {
                    it.update(bytes, 0, HEADER_BYTES + length)
                }.value.toInt()
                if (expectedCrc != actualCrc) return null
                Record(sequence = sequence, type = type, payload = payload)
            }
        } catch (_: Exception) {
            null
        }
    }
}

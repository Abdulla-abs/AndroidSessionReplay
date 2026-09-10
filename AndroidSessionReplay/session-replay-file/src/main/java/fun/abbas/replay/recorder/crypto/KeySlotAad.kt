package `fun`.abbas.replay.recorder.crypto

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * Pure AAD builders for envelope key slots and V1 content.
 * Slot wrap AAD must never depend on JSON field order or re-serialization.
 */
object KeySlotAad {
    /**
     * V1 single-blob content AAD: magic || headerLen || headerUtf8.
     * ASRENC02 uses [ReplayEnvelopeV2.chunkAad] per chunk instead.
     */
    fun contentAad(
        headerUtf8: ByteArray,
        magic: ByteArray = ReplayEnvelopeV1.MAGIC,
    ): ByteArray {
        require(headerUtf8.isNotEmpty()) { "header must not be empty" }
        require(headerUtf8.size <= ReplayEnvelopeV1.MAX_HEADER_BYTES) {
            "header exceeds max"
        }
        require(magic.size == 8) { "magic must be 8 bytes" }
        val out = ByteArray(ReplayEnvelopeV1.PREFIX_BYTES + headerUtf8.size)
        System.arraycopy(magic, 0, out, 0, 8)
        ByteBuffer.wrap(out, 8, 4).putInt(headerUtf8.size)
        System.arraycopy(headerUtf8, 0, out, 12, headerUtf8.size)
        return out
    }

    fun dekWrapAad(
        fileIdRaw: ByteArray,
        slotId: String,
        slotType: String,
        magic: ByteArray = ReplayEnvelopeV1.MAGIC,
    ): ByteArray {
        require(fileIdRaw.size == ReplayEnvelopeV1.FILE_ID_BYTES) {
            "fileId must be ${ReplayEnvelopeV1.FILE_ID_BYTES} bytes"
        }
        require(magic.size == 8) { "magic must be 8 bytes" }
        val slotIdUtf8 = slotId.toByteArray(Charsets.UTF_8)
        val slotTypeUtf8 = slotType.toByteArray(Charsets.UTF_8)
        val label = ReplayEnvelopeV1.DEK_WRAP_LABEL.toByteArray(Charsets.US_ASCII)
        val stream = ByteArrayOutputStream(
            magic.size +
                2 + fileIdRaw.size +
                2 + slotIdUtf8.size +
                2 + slotTypeUtf8.size +
                label.size,
        )
        stream.write(magic)
        writeUint16Be(stream, fileIdRaw.size)
        stream.write(fileIdRaw)
        writeUint16Be(stream, slotIdUtf8.size)
        stream.write(slotIdUtf8)
        writeUint16Be(stream, slotTypeUtf8.size)
        stream.write(slotTypeUtf8)
        stream.write(label)
        return stream.toByteArray()
    }

    private fun writeUint16Be(stream: ByteArrayOutputStream, value: Int) {
        require(value in 0..0xFFFF) { "uint16 out of range: $value" }
        stream.write((value ushr 8) and 0xFF)
        stream.write(value and 0xFF)
    }
}

package `fun`.abbas.replay.format

import java.io.EOFException
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

internal val legacyMagic = "ASRVSC3\n".toByteArray(Charsets.US_ASCII)
internal val magic = VisualFormatRevision.V1.plainMagic

enum class VisualFormatRevision(plain: String, encrypted: String) {
    V1("ASRVSC3\u0001", "VSC3ENC1"),
    V2("ASRVSC3\u0002", "VSC3ENC2"),
    ;

    internal val plainMagic = plain.toByteArray(Charsets.US_ASCII)
    internal val encryptedMagic = encrypted.toByteArray(Charsets.US_ASCII)
}
internal const val BLOCK_LIMIT = 1024 * 1024
internal const val SCENE_LIMIT = 4 * BLOCK_LIMIT
internal const val BLOCK_HEADER = 14
internal const val RESOURCE = 1
internal const val SCENE_PART = 2
internal const val SCENE_LAST = 3
internal const val EVENT = 4
internal const val COMMIT = 5
internal const val END = 6
internal const val DELTA_PART = 7
internal const val DELTA_LAST = 8
internal const val INDEX = 9
internal const val COMMIT_BYTES = BLOCK_HEADER + 28
internal const val END_BYTES = BLOCK_HEADER + 41
internal const val SEGMENT_FRAMES = 32
internal const val SEGMENT_MS = 3_000L
internal const val SEGMENT_BYTES = 256 * 1024

internal class CorruptReplay(message: String) : IOException(message)
internal class TornVisualBlock(message: String) : EOFException(message)
class UnsupportedVisualReplay(message: String) : IOException(message)
class VisualSceneLimit : IOException("Visual scene exceeds format limits")

internal fun checked(condition: Boolean, message: String) {
    if (!condition) throw CorruptReplay(message)
}

internal fun CRC32.addInt(value: Int) {
    update(value ushr 24)
    update(value ushr 16)
    update(value ushr 8)
    update(value)
}

internal class VisualBlock(
    val type: Int,
    val codec: Int,
    val plainSize: Int,
    val stored: ByteArray,
    val checksum: Int,
) {
    val size: Int get() = BLOCK_HEADER + stored.size

    fun write(file: RandomAccessFile, protection: ProtectedVisualBlocks? = null) {
        if (protection != null) {
            // The commit carries the checksum inside its encrypted payload. Keep the wire slot zero.
            val header = ByteBuffer.allocate(BLOCK_HEADER).put(type.toByte()).put(codec.toByte())
                .putInt(plainSize).putInt(stored.size).putInt(0).array()
            protection.write(file, header, stored)
            return
        }
        file.writeByte(type)
        file.writeByte(codec)
        file.writeInt(plainSize)
        file.writeInt(stored.size)
        file.writeInt(checksum)
        file.write(stored)
    }
}

internal fun makeBlock(type: Int, plain: ByteArray, compress: Boolean = false): VisualBlock {
    require(plain.size in 1..BLOCK_LIMIT)
    var codec = 0
    var stored = plain
    if (compress) {
        val deflater = Deflater(6)
        try {
            deflater.setInput(plain)
            deflater.finish()
            val compressed = ByteArray(plain.size)
            val length = deflater.deflate(compressed)
            if (deflater.finished() && length < plain.size) {
                stored = compressed.copyOf(length)
                codec = 1
            }
        } finally {
            deflater.end()
        }
    }
    return VisualBlock(type, codec, plain.size, stored, checksum(type, codec, plain.size, stored))
}

internal data class DecodedBlock(val type: Int, val bytes: ByteArray, val checksum: Int)

internal fun RandomAccessFile.readBlock(end: Long, protection: ProtectedVisualBlocks? = null): DecodedBlock {
    val offset = filePointer
    val headerTagSize = if (protection == null) 0 else AUTH_TAG_BYTES
    requireBlockBytes(end - offset, BLOCK_HEADER + headerTagSize, protection != null, "Truncated block header")
    val header = ByteArray(BLOCK_HEADER).also(::readFully)
    if (protection != null) protection.verifyFraming(offset, header, ByteArray(AUTH_TAG_BYTES).also(::readFully))
    val fields = ByteBuffer.wrap(header)
    val type = fields.get().toInt() and 0xff
    val codec = fields.get().toInt() and 0xff
    val plainSize = fields.int
    val storedSize = fields.int
    val wireChecksum = fields.int
    checked(plainSize in 1..BLOCK_LIMIT && storedSize in 1..plainSize, "Invalid block size")
    requireBlockBytes(end - filePointer, storedSize + headerTagSize, protection != null, "Truncated block body")
    val wire = ByteArray(storedSize + headerTagSize).also(::readFully)
    val stored = protection?.openBody(offset, header, wire) ?: wire
    checked(stored.size == storedSize, "Invalid authenticated block size")
    val crc = checksum(type, codec, plainSize, stored)
    checked(wireChecksum == if (protection == null) crc else 0, "Block checksum mismatch")
    if (type !in RESOURCE..INDEX) throw UnsupportedVisualReplay("Unknown record type $type")
    val bytes = when (codec) {
        0 -> {
            checked(plainSize == storedSize, "Invalid raw block size")
            stored
        }
        1 -> inflate(stored, plainSize)
        else -> throw UnsupportedVisualReplay("Unknown compression codec $codec")
    }
    return DecodedBlock(type, bytes, crc)
}

private fun requireBlockBytes(available: Long, expected: Int, encrypted: Boolean, message: String) {
    if (available >= expected) return
    if (encrypted) throw TornVisualBlock(message)
    throw CorruptReplay(message)
}

private fun checksum(type: Int, codec: Int, plainSize: Int, stored: ByteArray): Int = CRC32().run {
    update(type)
    update(codec)
    addInt(plainSize)
    addInt(stored.size)
    update(stored)
    value.toInt()
}

private fun inflate(stored: ByteArray, plainSize: Int): ByteArray {
    val inflater = Inflater()
    try {
        inflater.setInput(stored)
        val bytes = ByteArray(plainSize)
        var offset = 0
        while (offset < plainSize && !inflater.finished()) {
            val count = inflater.inflate(bytes, offset, plainSize - offset)
            checked(count > 0, "Incomplete compressed block")
            offset += count
        }
        if (!inflater.finished()) {
            checked(inflater.inflate(ByteArray(1)) == 0, "Compressed block exceeds declared size")
        }
        checked(offset == plainSize && inflater.finished() && inflater.remaining == 0, "Invalid compressed block length")
        return bytes
    } catch (_: DataFormatException) {
        throw CorruptReplay("Invalid compressed block")
    } finally {
        inflater.end()
    }
}

internal fun validatePng(bytes: ByteArray) {
    checked(bytes.size in 57..BLOCK_LIMIT, "Invalid PNG size")
    bytes.inputStream().dataInput().use {
        checked(it.readLong() == 0x89504e470d0a1a0aUL.toLong(), "Invalid PNG signature")
        val crc = CRC32()
        var sawImageData = false
        while (it.available() >= 12) {
            val length = it.readInt()
            val start = bytes.size - it.available()
            checked(length in 0..(it.available() - 8), "Invalid PNG chunk length")
            val type = it.readInt()
            if (start == 12) {
                checked(type == PNG_HEADER && length == 13, "Missing PNG IHDR")
                val width = it.readInt()
                val height = it.readInt()
                checked(width in 1..256 && height in 1..256, "PNG dimensions exceed image limit")
                it.skipBytes(length - 8)
            } else {
                checked(type != PNG_HEADER, "Duplicate PNG IHDR")
                it.skipBytes(length)
            }
            crc.reset()
            crc.update(bytes, start, length + 4)
            checked(it.readInt() == crc.value.toInt(), "PNG chunk checksum mismatch")
            when (type) {
                PNG_IMAGE_DATA -> if (length > 0) sawImageData = true
                PNG_END -> {
                    checked(sawImageData && length == 0 && it.available() == 0, "Invalid PNG end")
                    return
                }
            }
        }
        throw CorruptReplay("Missing PNG end")
    }
}

private const val PNG_HEADER = 0x49484452
private const val PNG_IMAGE_DATA = 0x49444154
private const val PNG_END = 0x49454e44

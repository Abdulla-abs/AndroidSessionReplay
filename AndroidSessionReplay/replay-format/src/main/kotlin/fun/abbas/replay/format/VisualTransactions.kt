package `fun`.abbas.replay.format

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32

internal data class VisualCommit(val sequence: Long, val time: Long, val start: Long, val checksum: Int)

internal data class VisualTransaction(
    val commit: VisualCommit,
    val marker: Long,
    val end: Long,
    val checkpoint: Boolean,
    val scene: ByteArray?,
    val event: String?,
    val eventPayload: String?,
    val resource: Long?,
)

internal fun DecodedBlock.commit(): VisualCommit {
    checked(type == COMMIT && bytes.size == 28, "Invalid commit marker")
    return bytes.inputStream().dataInput().use {
        VisualCommit(it.readLong(), it.readLong(), it.readLong(), it.readInt()).also { commit ->
            checked(commit.sequence > 0 && commit.time >= 0, "Invalid commit sequence or time")
        }
    }
}

internal fun VisualBlockInput.readTransaction(start: Long, limit: Long, materialize: Boolean = true): VisualTransaction {
    seek(start)
    val crc = CRC32()
    var block = readBlock(limit)
    var resource: Long? = null
    if (block.type == RESOURCE) {
        validatePng(block.bytes)
        resource = start
        crc.addInt(block.checksum)
        block = readBlock(limit)
    }
    val checkpoint = block.type == SCENE_PART || block.type == SCENE_LAST
    var scene: ByteArray? = null
    var event: String? = null
    var eventPayload: String? = null
    when (block.type) {
        SCENE_PART, SCENE_LAST, DELTA_PART, DELTA_LAST -> {
            val part = if (checkpoint) SCENE_PART else DELTA_PART
            val last = if (checkpoint) SCENE_LAST else DELTA_LAST
            if (block.type == last) {
                crc.addInt(block.checksum)
                if (materialize) scene = block.bytes
            } else {
                val buffer = if (materialize) ByteArrayOutputStream() else null
                var size = 0
                while (true) {
                    checked(block.type == part || block.type == last, "Missing scene fragment")
                    checked(block.bytes.size <= SCENE_LIMIT - size, "Scene exceeds byte limit")
                    size += block.bytes.size
                    crc.addInt(block.checksum)
                    buffer?.write(block.bytes)
                    if (block.type == last) break
                    checked(block.bytes.size == BLOCK_LIMIT, "Invalid scene fragment size")
                    block = readBlock(limit)
                }
                scene = buffer?.toByteArray()
            }
        }
        EVENT -> {
            checked(resource == null, "Unexpected resource in event")
            crc.addInt(block.checksum)
            block.bytes.inputStream().dataInput().use {
                event = it.readString(MAX_EVENT)
                if (it.available() != 0) eventPayload = it.readString(MAX_EVENT_PAYLOAD)
                checked(it.available() == 0, "Trailing event bytes")
            }
        }
        else -> throw CorruptReplay("Missing transaction record")
    }
    val marker = filePointer
    val commit = readBlock(limit).commit()
    checked(commit.start == start && commit.checksum == crc.value.toInt(), "Commit range or checksum mismatch")
    return VisualTransaction(commit, marker, filePointer, checkpoint, scene, event, eventPayload, resource)
}

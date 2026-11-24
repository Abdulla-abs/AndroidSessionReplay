package `fun`.abbas.replay.format

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.zip.CRC32

class VisualFileLimit : IOException("Recording byte limit reached")

/** The caller owns publication. Append and finish are confined to one worker. */
class VisualRecordingWriter(
    file: File,
    private val maxBytes: Long,
    encryption: VisualEncryptionProvider?,
    private val revision: VisualFormatRevision,
) : Closeable {
    constructor(file: File, maxBytes: Long, encryption: VisualEncryptionProvider? = null) :
        this(file, maxBytes, encryption, VisualFormatRevision.V1)

    constructor(file: File, maxBytes: Long, revision: VisualFormatRevision) :
        this(file, maxBytes, null, revision)

    private val imageOwner = Any()
    private val output: RandomAccessFile
    private val protection: ProtectedVisualBlocks?
    private val overhead = if (encryption != null) ENCRYPTED_BLOCK_OVERHEAD else 0
    private val endBytes = END_BYTES + overhead
    private var sequence = 0L
    private var lastTime = 0L
    private var lastCommit = 0L
    private var lastCheckpoint = 0L
    private var previousScene: VisualScene? = null
    private var segmentTime = 0L
    private var segmentFrames = 0
    private var segmentBytes = 0L
    private var index = VisualIndexBuilder()
    private var indexTailBytes = 0L
    private var activeResources = emptySet<Long>()
    private var finished = false
    private var failed = false

    /** Checkpoint references still buffered in the writer. Read on the writer thread. */
    val pendingIndexEntries: Int get() = index.pendingEntries

    init {
        require(maxBytes >= if (encryption == null) MIN_FILE_BYTES else MIN_ENCRYPTED_FILE_BYTES)
        if (encryption != null && !encryption.isSupported()) throw UnsupportedVisualReplay("AES-256-GCM is unavailable")
        output = RandomAccessFile(file, "rw")
        try {
            require(output.length() == 0L) { "Writer requires an empty reserved file" }
            protection = if (encryption == null) {
                output.write(revision.plainMagic)
                null
            } else ProtectedVisualBlocks.writeHeader(output, encryption, revision.encryptedMagic)
        } catch (error: Exception) {
            output.close()
            throw error
        }
    }

    /** Transfers ownership of the scene lists. The PNG and its first reference share a commit. */
    fun appendScene(timeMs: Long, scene: VisualScene, image: NewImage? = null): Long? =
        appendScene(timeMs, scene, image, reusedOffset = null)

    /** Returns a handle only after both the PNG and its referencing scene have been committed. */
    fun appendImage(timeMs: Long, scene: VisualScene, image: NewImage): CommittedImage =
        CommittedImage(checkNotNull(appendScene(timeMs, scene, image)), imageOwner)

    /** Accepts one earlier PNG owned by this revision-2 recording. Other references must be active. */
    fun appendScene(timeMs: Long, scene: VisualScene, reusedImage: CommittedImage) {
        require(revision == VisualFormatRevision.V2 && reusedImage.owner === imageOwner) { "Invalid reused image handle" }
        appendScene(timeMs, scene, image = null, reusedOffset = reusedImage.offset)
    }

    private fun appendScene(timeMs: Long, scene: VisualScene, image: NewImage?, reusedOffset: Long?): Long? {
        val blocks = ArrayList<VisualBlock>()
        val offset = image?.let {
            validatePng(it.png)
            blocks += makeBlock(RESOURCE, it.png)
            output.filePointer
        }
        val next = if (image == null) scene else scene.withResource(image.elementId, checkNotNull(offset))
        val references = next.resourceOffsets()
        require(references.all { it == offset || it == reusedOffset || it in activeResources }) { "Missing image resource" }
        val before = previousScene
        val delta = if (before != null && segmentFrames < SEGMENT_FRAMES &&
            timeMs - segmentTime < SEGMENT_MS && segmentBytes < SEGMENT_BYTES) {
            try {
                sceneBlocks(encodeDelta(before, next), DELTA_PART, DELTA_LAST)
            } catch (_: VisualSceneLimit) {
                null
            }
        } else null
        val checkpoint = delta == null || segmentBytes + blocks.sumOf { wireSize(it) } +
            delta.sumOf { wireSize(it) } + COMMIT_BYTES + overhead > SEGMENT_BYTES
        blocks += if (checkpoint) sceneBlocks(encodeScene(next), SCENE_PART, SCENE_LAST)
        else checkNotNull(delta)
        val written = append(timeMs, blocks, checkpoint)
        if (checkpoint) {
            segmentTime = timeMs
            segmentFrames = 0
            segmentBytes = 0
        }
        segmentFrames++
        segmentBytes += written
        previousScene = next
        activeResources = references
        return offset
    }

    fun appendEvent(timeMs: Long, name: String, payloadJson: String? = null) {
        val event = makeBlock(EVENT, payload {
            writeString(name, MAX_EVENT)
            if (payloadJson != null) writeString(payloadJson, MAX_EVENT_PAYLOAD)
        })
        segmentBytes += append(timeMs, listOf(event))
    }

    fun finish(reason: VisualEndReason) {
        check(!finished && !failed)
        val writes = IndexWrites(output.filePointer, overhead)
        val root = index.copy().finish(writes)
        val end = makeBlock(END, payload {
            writeLong(sequence)
            writeLong(lastTime)
            writeLong(lastCommit)
            writeLong(lastCheckpoint)
            writeLong(root)
            writeByte(reason.wireId)
        })
        check(wireSize(end) == endBytes && maxBytes - writes.nextOffset >= endBytes)
        write {
            writes.blocks.forEach { it.write(output, protection) }
            end.write(output, protection)
            output.fd.sync()
        }
        finished = true
    }

    override fun close() {
        try {
            output.close()
        } finally {
            protection?.close()
        }
    }

    private fun wireSize(block: VisualBlock): Int = block.size + overhead

    private fun append(timeMs: Long, blocks: List<VisualBlock>, checkpoint: Boolean = false): Int {
        check(!finished && !failed)
        require(timeMs >= lastTime) { "Recording time moved backwards" }
        val start = output.filePointer
        val nextSequence = sequence + 1
        val crc = CRC32()
        blocks.forEach { crc.addInt(it.checksum) }
        val commit = makeBlock(COMMIT, payload {
            writeLong(nextSequence)
            writeLong(timeMs)
            writeLong(start)
            writeInt(crc.value.toInt())
        })
        val bodySize = blocks.sumOf { wireSize(it) }
        val transactionSize = bodySize + wireSize(commit)
        if (maxBytes - start < transactionSize + endBytes) throw VisualFileLimit()
        val writes = IndexWrites(start + transactionSize, overhead)
        val nextIndex = if (checkpoint) index.copy().also {
            it.add(IndexEntry(timeMs, nextSequence, start), writes)
        } else index
        val tailBytes = if (checkpoint) nextIndex.finishBytes(overhead) else indexTailBytes
        if (maxBytes - writes.nextOffset < tailBytes + endBytes) throw VisualFileLimit()
        write {
            blocks.forEach { it.write(output, protection) }
            commit.write(output, protection)
            writes.blocks.forEach { it.write(output, protection) }
        }
        index = nextIndex
        indexTailBytes = tailBytes
        if (checkpoint) lastCheckpoint = start
        sequence = nextSequence
        lastTime = timeMs
        lastCommit = start + bodySize
        return transactionSize
    }

    private inline fun write(block: () -> Unit) {
        try {
            block()
        } catch (error: Exception) {
            failed = true
            throw error
        }
    }

    data class NewImage(val elementId: Long, val png: ByteArray)

    class CommittedImage internal constructor(val offset: Long, internal val owner: Any)

    companion object {
        const val MIN_FILE_BYTES = 8L + END_BYTES
        const val MIN_ENCRYPTED_FILE_BYTES = ENCRYPTED_HEADER_BYTES.toLong() + END_BYTES + ENCRYPTED_BLOCK_OVERHEAD
    }
}

private fun sceneBlocks(bytes: ByteArray, part: Int, last: Int): List<VisualBlock> =
    bytes.indices.step(BLOCK_LIMIT).map { start ->
        val end = minOf(start + BLOCK_LIMIT, bytes.size)
        makeBlock(if (end == bytes.size) last else part, bytes.copyOfRange(start, end), compress = true)
    }

private fun VisualScene.withResource(id: Long, offset: Long): VisualScene {
    var found = false
    val updated = copy(windows = windows.map { window ->
        window.copy(elements = window.elements.map { element ->
            if (element.id != id) element else {
                require(!found && element.paint is VisualPaint.Image)
                found = true
                element.copy(paint = VisualPaint.Image(offset))
            }
        })
    })
    require(found) { "Image target is absent" }
    return updated
}

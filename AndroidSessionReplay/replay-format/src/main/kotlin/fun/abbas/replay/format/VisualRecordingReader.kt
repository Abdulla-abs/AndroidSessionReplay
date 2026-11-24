package `fun`.abbas.replay.format

import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.RandomAccessFile

/** A finished recording opens through its footer. An interrupted recording is scanned once. */
class VisualRecordingReader private constructor(
    private val input: VisualBlockInput,
    verifyPrefix: Boolean,
) : Closeable {
    private val anchors = ArrayList<IndexEntry>()
    private var anchorStride = 1L
    private var checkpointCount = 0L
    private var cursor: Cursor? = null
    private val verifiedResources = LinkedHashMap<Long, ResourceCommit>(16, 0.75f, true)
    private val summary: Summary
    val completion get() = summary.completion
    val committedBytes get() = summary.dataEnd
    val durationMs get() = summary.time
    val commitCount get() = summary.sequence
    val isEncrypted get() = input.encrypted

    internal val cachedIndexPages get() = summary.index?.cachedPages ?: 0
    internal val cachedResourceProofs get() = verifiedResources.size
    internal val recoveryAnchorCount get() = anchors.size

    init {
        val fileSize = input.length()
        val indexed = if (input.legacy) null else tryIndexed(fileSize)
        summary = when {
            indexed == null -> recover(fileSize)
            verifyPrefix -> recover(indexed.dataEnd, indexed)
            else -> indexed
        }
    }

    /** Returns the most recent committed scene at this time. The file must remain immutable. */
    @Synchronized
    fun sceneAt(timeMs: Long): VisualScene? {
        val target = timeMs.coerceIn(0, durationMs)
        val anchor = (summary.index?.floor(target) ?: anchors.lastOrNull { it.time <= target }) ?: return null
        val cached = cursor?.takeIf { it.time <= target && it.next.offset > anchor.offset }
        var position = cached?.next ?: Position(anchor.offset, anchor.sequence, anchor.time)
        var scene = cached?.scene
        while (position.offset < committedBytes) {
            val offset = skipPages(position.offset, committedBytes)
            val transaction = input.readTransaction(offset, committedBytes)
            transaction.checkPosition(position)
            val atAnchor = position.offset == anchor.offset
            if (atAnchor) transaction.checkAnchor(anchor)
            if (transaction.commit.time > target) break
            scene = apply(transaction, scene, externalResources = atAnchor && scene == null)
            position = transaction.nextPosition()
        }
        cursor = Cursor(target, position, scene)
        return scene
    }

    @Synchronized
    fun readPng(offset: Long): ByteArray {
        checked(offset in input.headerBytes until committedBytes, "Invalid resource location")
        if ((input.encrypted || input.revision == VisualFormatRevision.V2) && verifiedResources[offset] == null) {
            val transaction = input.readTransaction(offset, committedBytes, materialize = false)
            checked(transaction.resource == offset, "Resource transaction expected")
            rememberResource(offset, transaction.resourceCommit())
        }
        input.seek(offset)
        val block = input.readBlock(committedBytes)
        checked(block.type == RESOURCE, "Resource block expected")
        validatePng(block.bytes)
        return block.bytes
    }

    /** Events are streamed independently of scene playback. */
    @Synchronized
    fun forEachEvent(consume: (VisualEvent) -> Unit) {
        var position = initialPosition()
        while (position.offset < committedBytes) {
            val offset = skipPages(position.offset, committedBytes)
            val transaction = input.readTransaction(offset, committedBytes, materialize = false)
            transaction.checkPosition(position)
            transaction.event?.let { consume(VisualEvent(transaction.commit.time, it, transaction.eventPayload)) }
            position = transaction.nextPosition()
        }
    }

    @Synchronized
    override fun close() = input.close()

    private fun tryIndexed(fileSize: Long): Summary? {
        val endOffset = fileSize - END_BYTES - input.overhead
        if (endOffset < input.headerBytes) return null
        var authenticatedEnd = false
        return try {
            input.seek(endOffset)
            val block = input.readBlock(fileSize)
            authenticatedEnd = input.encrypted && block.type == END
            val end = block.footer(legacy = false)
            checked(input.filePointer == fileSize, "Unexpected end record size")
            val last = if (end.sequence == 0L) {
                checked(end.lastCommit == 0L && end.time == 0L && end.checkpoint == 0L && end.root == 0L &&
                    endOffset == input.headerBytes, "Invalid empty recording end")
                null
            } else {
                checkIndexedTail(end, endOffset)
            }
            val dataEnd = last?.end ?: endOffset
            val index = VisualDiskIndex(input, end.root, endOffset, dataEnd)
            val latest = index.floor(end.time)
            checked((latest?.offset ?: 0L) == end.checkpoint, "Index does not reach the final checkpoint")
            if (latest != null) {
                checked(latest.sequence <= end.sequence, "Index sequence exceeds recording end")
                verifyFinalSegment(latest, checkNotNull(last))
            }
            Summary(VisualCompletion.Finished(end.reason), dataEnd, end.time, end.sequence, index)
        } catch (error: VisualAuthenticationFailed) {
            if (authenticatedEnd) throw error
            null
        } catch (error: CorruptReplay) {
            if (authenticatedEnd) throw error
            null
        } catch (error: EOFException) {
            if (authenticatedEnd) throw VisualAuthenticationFailed(error)
            null
        } catch (error: UnsupportedVisualReplay) {
            // A fixed-size footer probe may land in a torn data block. Verify from the header.
            input.seek(endOffset)
            if (input.readUnsignedByte() == END) throw error
            null
        }
    }

    private fun checkIndexedTail(end: Footer, endOffset: Long): VisualTransaction {
        val commitBytes = COMMIT_BYTES + input.overhead
        checked(end.lastCommit in input.headerBytes..(endOffset - commitBytes), "Invalid final commit location")
        input.seek(end.lastCommit)
        val commit = input.readBlock(endOffset).commit()
        val dataEnd = input.filePointer
        checked(commit.sequence == end.sequence && commit.time == end.time &&
            commit.start in input.headerBytes until end.lastCommit &&
            dataEnd == end.lastCommit + commitBytes, "Final commit does not match end")
        val transaction = input.readTransaction(commit.start, dataEnd, materialize = false)
        checked(transaction.marker == end.lastCommit, "Final transaction does not reach its marker")
        checked(!transaction.checkpoint || transaction.commit.start == end.checkpoint, "Final checkpoint is missing")
        checked(transaction.event != null || end.checkpoint != 0L, "Scene has no indexed checkpoint")
        checked((end.root == 0L) == (end.checkpoint == 0L), "Invalid index root")
        checked(skipPages(dataEnd, endOffset) == endOffset, "Unexpected bytes before end")
        return transaction
    }

    private fun verifyFinalSegment(anchor: IndexEntry, last: VisualTransaction) {
        var transaction = input.readTransaction(anchor.offset, last.end)
        transaction.checkAnchor(anchor)
        var scene = apply(transaction, before = null, externalResources = true)
        // Event-only tails can outlive the final visual segment. Their last commit was checked directly.
        if (last.event != null) return
        checked(last.end - transaction.end <= 2L * SEGMENT_BYTES, "Final segment exceeds byte budget")
        var frames = 1
        while (transaction.end < last.end) {
            val position = transaction.nextPosition()
            val offset = skipPages(position.offset, last.end)
            transaction = input.readTransaction(offset, last.end)
            transaction.checkPosition(position)
            checked(!transaction.checkpoint, "Index omitted a checkpoint in the final segment")
            if (transaction.scene != null) checked(++frames <= SEGMENT_FRAMES, "Too many frames in final segment")
            scene = apply(transaction, scene, externalResources = false)
        }
    }

    private fun recover(fileSize: Long, indexed: Summary? = null): Summary {
        var position = initialPosition()
        var lastCommit = 0L
        var scene: VisualScene? = null
        var result: VisualCompletion = VisualCompletion.RecoveredPartial
        while (position.offset < fileSize) {
            try {
                val offset = if (input.legacy) position.offset else skipPages(position.offset, fileSize)
                if (offset == fileSize) break
                input.seek(offset)
                if (input.readUnsignedByte() == END) {
                    input.seek(offset)
                    val footer = input.readBlock(fileSize).footer(input.legacy)
                    if (input.encrypted) throw VisualAuthenticationFailed()
                    if (input.legacy) {
                        checked(footer.sequence == position.sequence - 1 && footer.time == position.time &&
                            footer.lastCommit == lastCommit && input.filePointer == fileSize, "Invalid legacy end")
                        result = VisualCompletion.Finished(footer.reason)
                    }
                    break
                }
                val transaction = input.readTransaction(offset, fileSize)
                transaction.checkPosition(position)
                scene = apply(transaction, scene, externalResources = false)
                if (transaction.checkpoint) addAnchor(transaction.commit)
                lastCommit = transaction.marker
                position = transaction.nextPosition()
            } catch (error: CorruptReplay) {
                if (lastCommit == 0L || input.encrypted) throw error
                break
            } catch (error: EOFException) {
                if (input.encrypted && error !is TornVisualBlock) throw CorruptReplay("Incomplete authenticated payload")
                if (lastCommit == 0L && !input.encrypted) throw error
                break
            }
        }
        if (indexed != null && position.offset == indexed.dataEnd && position.time == indexed.time &&
            position.sequence - 1 == indexed.sequence) return indexed
        if (lastCommit == 0L && input.encrypted) throw VisualEncryptedTruncated()
        checked(lastCommit != 0L || result is VisualCompletion.Finished, "No committed data")
        return Summary(result, position.offset, position.time, position.sequence - 1)
    }

    private fun skipPages(start: Long, limit: Long): Long {
        var offset = start
        while (offset < limit) {
            input.seek(offset)
            if (input.readUnsignedByte() != INDEX) break
            input.seek(offset)
            input.readBlock(limit).indexPage(offset)
            offset = input.filePointer
        }
        return offset
    }

    private fun apply(transaction: VisualTransaction, before: VisualScene?, externalResources: Boolean): VisualScene? {
        val bytes = transaction.scene ?: return before
        val after = if (transaction.checkpoint) decodeScene(bytes)
        else decodeDelta(before ?: throw CorruptReplay("Delta before checkpoint"), bytes)
        if (after === before && transaction.resource == null) return before
        val next = after.resourceOffsets()
        val previous = before?.resourceOffsets().orEmpty()
        for (offset in next) {
            if (offset == transaction.resource || offset in previous) continue
            checked(input.revision == VisualFormatRevision.V2 || (transaction.checkpoint && externalResources),
                "Uncommitted image resource")
            verifyEarlierResource(offset, transaction.commit)
        }
        transaction.resource?.let { offset ->
            checked(offset in next, "Unreferenced image resource")
            rememberResource(offset, transaction.resourceCommit())
        }
        return after
    }

    private fun verifyEarlierResource(offset: Long, reference: VisualCommit) {
        checked(offset in input.headerBytes until reference.start, "Invalid earlier image locator")
        val proof = verifiedResources[offset] ?: input.readTransaction(offset, reference.start, materialize = false).let {
            checked(it.resource == offset, "Locator does not address an image transaction")
            it.resourceCommit().also { commit -> rememberResource(offset, commit) }
        }
        checked(proof.end <= reference.start && proof.sequence < reference.sequence && proof.time <= reference.time,
            "Image was not committed before this scene")
    }

    private fun VisualTransaction.resourceCommit() = ResourceCommit(end, commit.sequence, commit.time)

    private fun rememberResource(offset: Long, commit: ResourceCommit) {
        verifiedResources[offset] = commit
        if (verifiedResources.size > 256) {
            val entries = verifiedResources.entries.iterator()
            entries.next()
            entries.remove()
        }
    }

    private fun addAnchor(commit: VisualCommit) {
        val ordinal = checkpointCount++
        if (ordinal % anchorStride == 0L) anchors += IndexEntry(commit.time, commit.sequence, commit.start)
        if (anchors.size > 512) {
            anchorStride *= 2
            for (index in anchors.lastIndex downTo 1) if (index % 2 == 1) anchors.removeAt(index)
        }
    }

    private fun initialPosition() = Position(input.headerBytes, 1, 0)

    private fun VisualTransaction.checkPosition(position: Position) {
        checked(commit.sequence == position.sequence && commit.time >= position.time, "Commit sequence or time mismatch")
    }

    private fun VisualTransaction.checkAnchor(anchor: IndexEntry) {
        checked(checkpoint && commit.start == anchor.offset && commit.time == anchor.time &&
            commit.sequence == anchor.sequence, "Index entry does not identify its checkpoint")
    }

    private fun VisualTransaction.nextPosition() = Position(end, commit.sequence + 1, commit.time)

    private fun DecodedBlock.footer(legacy: Boolean): Footer {
        checked(type == END && bytes.size == (if (legacy) 25 else 41), "Invalid end record")
        return bytes.inputStream().dataInput().use {
            val sequence = it.readLong()
            val time = it.readLong()
            val lastCommit = it.readLong()
            val checkpoint = if (legacy) 0 else it.readLong()
            val root = if (legacy) 0 else it.readLong()
            val reasonId = it.readUnsignedByte()
            val reason = VisualEndReason.entries.firstOrNull { reason -> reason.wireId == reasonId }
                ?: throw UnsupportedVisualReplay("Unknown end reason $reasonId")
            checked(sequence >= 0 && time >= 0, "Invalid end sequence or time")
            Footer(sequence, time, lastCommit, checkpoint, root, reason)
        }
    }

    private data class Position(val offset: Long, val sequence: Long, val time: Long)
    private data class Cursor(val time: Long, val next: Position, val scene: VisualScene?)
    private data class ResourceCommit(val end: Long, val sequence: Long, val time: Long)
    private data class Footer(
        val sequence: Long,
        val time: Long,
        val lastCommit: Long,
        val checkpoint: Long,
        val root: Long,
        val reason: VisualEndReason,
    )
    private data class Summary(
        val completion: VisualCompletion,
        val dataEnd: Long,
        val time: Long,
        val sequence: Long,
        val index: VisualDiskIndex? = null,
    )

    companion object {
        fun recognizes(file: File): Boolean = fileMagic(file)?.let { header ->
            header.contentEquals(legacyMagic) || VisualFormatRevision.entries.any { revision ->
                header.contentEquals(revision.plainMagic) || header.contentEquals(revision.encryptedMagic)
            }
        } ?: false

        fun requiresKey(file: File): Boolean = fileMagic(file)?.let { header ->
            VisualFormatRevision.entries.any { header.contentEquals(it.encryptedMagic) }
        } ?: false

        private fun fileMagic(file: File): ByteArray? = try {
            RandomAccessFile(file, "r").use {
                ByteArray(magic.size).also(it::readFully)
            }
        } catch (_: java.io.IOException) {
            null
        }

        fun open(file: File, encryption: VisualEncryptionProvider? = null): VisualRecordingReader =
            open(file, encryption, verifyPrefix = false)

        /** Verifies the committed prefix before the caller publishes a pending file. */
        fun openForRecovery(file: File, encryption: VisualEncryptionProvider? = null): VisualRecordingReader =
            open(file, encryption, verifyPrefix = true)

        private fun open(file: File, encryption: VisualEncryptionProvider?, verifyPrefix: Boolean): VisualRecordingReader {
            val input = VisualBlockInput.open(file, encryption)
            try {
                return VisualRecordingReader(input, verifyPrefix)
            } catch (error: Exception) {
                input.close()
                throw error
            }
        }
    }
}

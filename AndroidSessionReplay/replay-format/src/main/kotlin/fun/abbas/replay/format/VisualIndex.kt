package `fun`.abbas.replay.format

internal const val INDEX_FANOUT = 8
private const val INDEX_MAX_LEVEL = 20
private const val INDEX_ENTRY_BYTES = 24

/** A checkpoint in a leaf, or the first checkpoint and address of a child page. */
internal data class IndexEntry(val time: Long, val sequence: Long, val offset: Long)

internal data class IndexPage(val level: Int, val entries: List<IndexEntry>)

/** Only the unfinished right edge is held in memory. Full pages are emitted during append. */
internal class VisualIndexBuilder(
    private val levels: MutableList<MutableList<IndexEntry>> = ArrayList(),
) {
    val pendingEntries: Int get() = levels.sumOf { it.size }

    fun copy() = VisualIndexBuilder(levels.mapTo(ArrayList()) { ArrayList(it) })

    fun add(checkpoint: IndexEntry, writes: IndexWrites) = add(0, checkpoint, writes)

    fun finish(writes: IndexWrites): Long {
        var level = 0
        while (level < levels.size) {
            val entries = levels[level]
            if (entries.isNotEmpty()) {
                if (level == levels.lastIndex) {
                    return if (level > 0 && entries.size == 1) entries.single().offset
                    else writes.append(level, entries).offset
                }
                add(level + 1, writes.append(level, entries), writes)
                entries.clear()
            }
            level++
        }
        return 0
    }

    /** A dry run counts the exact raw page sizes and shares the same flush logic as finish. */
    fun finishBytes(overhead: Int): Long = IndexWrites(0, overhead, collect = false).also { copy().finish(it) }.nextOffset

    private fun add(level: Int, entry: IndexEntry, writes: IndexWrites) {
        check(level <= INDEX_MAX_LEVEL)
        if (level == levels.size) levels.add(ArrayList(INDEX_FANOUT))
        val entries = levels[level]
        entries += entry
        if (entries.size == INDEX_FANOUT) {
            val parent = writes.append(level, entries)
            entries.clear()
            add(level + 1, parent, writes)
        }
    }
}

internal class IndexWrites(startOffset: Long, private val overhead: Int, private val collect: Boolean = true) {
    val blocks = ArrayList<VisualBlock>()
    var nextOffset = startOffset
        private set

    fun append(level: Int, entries: List<IndexEntry>): IndexEntry {
        val page = entries.first().copy(offset = nextOffset)
        nextOffset += BLOCK_HEADER + overhead + 2 + INDEX_ENTRY_BYTES * entries.size
        if (collect) blocks += makeBlock(INDEX, payload {
            writeByte(level)
            writeByte(entries.size)
            for (entry in entries) {
                writeLong(entry.time)
                writeLong(entry.sequence)
                writeLong(entry.offset)
            }
        })
        return page
    }
}

internal fun DecodedBlock.indexPage(offset: Long): IndexPage {
    checked(type == INDEX, "Index page expected")
    return bytes.inputStream().dataInput().use {
        val level = it.readUnsignedByte()
        val count = it.readUnsignedByte()
        checked(level in 0..INDEX_MAX_LEVEL && count in 1..INDEX_FANOUT &&
            it.available() == count * INDEX_ENTRY_BYTES, "Invalid index page size")
        var previous = IndexEntry(0, 0, magic.size.toLong() - 1)
        val entries = List(count) { _ ->
            val entry = IndexEntry(it.readLong(), it.readLong(), it.readLong())
            checked(entry.time >= previous.time && entry.sequence > previous.sequence &&
                entry.offset > previous.offset && entry.offset < offset, "Unordered index entry")
            previous = entry
            entry
        }
        IndexPage(level, entries)
    }
}

internal class VisualDiskIndex(
    private val input: VisualBlockInput,
    private val root: Long,
    private val endOffset: Long,
    private val dataEnd: Long,
) {
    private val pages = LinkedHashMap<Long, IndexPage>(8, 0.75f, true)
    val cachedPages get() = pages.size

    fun floor(target: Long): IndexEntry? {
        if (root == 0L) return null
        var page = pageAt(root)
        while (true) {
            val entry = page.entries.lastOrNull { it.time <= target } ?: return null
            if (page.level == 0) {
                checked(entry.offset < dataEnd, "Checkpoint outside committed data")
                return entry
            }
            val child = pageAt(entry.offset)
            val first = child.entries.first()
            checked(child.level == page.level - 1 && first.time == entry.time &&
                first.sequence == entry.sequence, "Index child does not match its parent")
            page = child
        }
    }

    private fun pageAt(offset: Long): IndexPage {
        checked(offset in input.headerBytes until endOffset, "Index page outside file")
        pages[offset]?.let { return it }
        input.seek(offset)
        val page = input.readBlock(endOffset).indexPage(offset)
        pages[offset] = page
        if (pages.size > 8) {
            val iterator = pages.entries.iterator()
            iterator.next()
            iterator.remove()
        }
        return page
    }
}

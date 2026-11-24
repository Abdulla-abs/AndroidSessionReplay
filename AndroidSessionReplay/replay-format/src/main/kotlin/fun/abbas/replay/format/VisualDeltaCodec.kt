package `fun`.abbas.replay.format

import java.io.DataInputStream
import java.io.DataOutputStream

internal fun encodeDelta(before: VisualScene, after: VisualScene): ByteArray = payload {
    if (before == after) {
        writeByte(0)
        return@payload
    }
    if (after.windows.size > MAX_WINDOWS) throw VisualSceneLimit()
    require(after.width > 0 && after.height > 0)
    require(after.hasUniqueIds()) { "Invalid scene identity" }
    after.checkActiveSize()
    writeByte(1)
    writeInt(after.width)
    writeInt(after.height)
    writeInt(after.windows.size)
    val old = before.windows.associateBy { it.id }
    for (window in after.windows) {
        val previous = old[window.id]?.takeIf { it.generation == window.generation }
        writeLong(window.id)
        writeLong(window.generation)
        writeBoolean(previous != window)
        if (previous != window) writeWindowPatch(previous, window)
    }
}

private fun DataOutputStream.writeWindowPatch(before: VisualWindow?, after: VisualWindow) {
    writeRect(after.bounds)
    val oldElements = before?.elements.orEmpty()
    val old = oldElements.associateBy { it.id }
    val orderChanged = before == null || oldElements.size != after.elements.size ||
        after.elements.indices.any { oldElements[it].id != after.elements[it].id }
    writeBoolean(orderChanged)
    if (orderChanged) {
        writeInt(after.elements.size)
        after.elements.forEach { writeLong(it.id) }
    }
    val changed = after.elements.filter { old[it.id] != it }
    val groups = LinkedHashMap<Translation, MutableList<TranslatedElement>>()
    for (element in changed) {
        val previous = old[element.id] ?: continue
        val move = translationOf(previous, element) ?: continue
        groups.getOrPut(move.first) { ArrayList() }.add(TranslatedElement(element.id, move.second))
    }
    val shared = groups.entries.maxByOrNull { it.value.size }?.takeIf { it.value.size >= 2 }
    val movedIds = HashSet<Long>()
    writeInt(shared?.value?.size ?: 0)
    if (shared != null) {
        writeFloat(shared.key.x)
        writeFloat(shared.key.y)
        for (element in shared.value) {
            writeLong(element.id)
            writeLong(element.clipMask)
            movedIds += element.id
        }
    }
    writeInt(changed.size - movedIds.size)
    for (element in changed) if (element.id !in movedIds) writeElement(element)
}

internal fun decodeDelta(before: VisualScene, bytes: ByteArray): VisualScene =
    bytes.inputStream().dataInput().use { input ->
        val scene = when (val operation = input.readUnsignedByte()) {
            0 -> before
            1 -> input.readDeltaScene(before)
            else -> throw UnsupportedVisualReplay("Unknown scene delta operation $operation")
        }
        checked(input.available() == 0, "Trailing delta bytes")
        scene
    }

private fun DataInputStream.readDeltaScene(before: VisualScene): VisualScene {
    val width = readInt()
    val height = readInt()
    val count = readInt()
    checked(width > 0 && height > 0 && count in 0..MAX_WINDOWS, "Invalid delta scene dimensions")
    val old = before.windows.associateBy { it.id }
    var remainingElements = MAX_ELEMENTS
    val windows = List(count) {
        val id = readLong()
        val generation = readLong()
        val previous = old[id]?.takeIf { it.generation == generation }
        val window = when (val operation = readUnsignedByte()) {
            0 -> previous ?: throw CorruptReplay("Missing reused window")
            1 -> readWindowPatch(id, generation, previous, remainingElements)
            else -> throw UnsupportedVisualReplay("Unknown window delta operation $operation")
        }
        remainingElements -= window.elements.size
        checked(remainingElements >= 0, "Too many active elements")
        window
    }
    val scene = VisualScene(width, height, windows)
    checked(scene.hasUniqueIds(), "Invalid delta identity")
    try {
        scene.checkActiveSize()
    } catch (_: VisualSceneLimit) {
        throw CorruptReplay("Delta scene exceeds active size limit")
    }
    return scene
}

private fun DataInputStream.readWindowPatch(
    id: Long,
    generation: Long,
    before: VisualWindow?,
    remainingElements: Int,
): VisualWindow {
    val bounds = readRect()
    val old = before?.elements.orEmpty().associateBy { it.id }
    val order = when (val operation = readUnsignedByte()) {
        0 -> before?.elements?.map { it.id } ?: throw CorruptReplay("Missing window draw order")
        1 -> {
            val count = readInt()
            checked(count in 0..remainingElements, "Invalid delta draw order size")
            List(count) { readLong() }
        }
        else -> throw UnsupportedVisualReplay("Unknown draw order operation $operation")
    }
    val orderedIds = order.toHashSet()
    checked(orderedIds.size == order.size, "Duplicate draw order id")
    val changes = HashMap<Long, VisualElement>()
    val moveCount = readInt()
    checked(moveCount == 0 || moveCount in 2..order.size, "Invalid shared translation size")
    if (moveCount > 0) {
        val move = Translation(readFloat(), readFloat())
        checked(move.x.isFinite() && move.y.isFinite() && (move.x != 0f || move.y != 0f), "Invalid translation")
        repeat(moveCount) {
            val target = readLong()
            val mask = readLong()
            val element = old[target] ?: throw CorruptReplay("Missing translation target")
            checked(target in orderedIds && target !in changes, "Invalid translation target")
            checked(element.clips.size == MAX_CLIPS || mask ushr element.clips.size == 0L, "Invalid clip mask")
            changes[target] = element.copy(
                bounds = element.bounds.moved(move) ?: throw CorruptReplay("Invalid translated bounds"),
                clips = element.clips.mapIndexed { index, clip ->
                    if ((mask ushr index) and 1L == 0L) clip
                    else clip.moved(move) ?: throw CorruptReplay("Invalid translated clip")
                },
            )
        }
    }
    val absoluteCount = readInt()
    checked(absoluteCount in 0..(order.size - moveCount), "Invalid absolute update count")
    repeat(absoluteCount) {
        val element = readElement()
        checked(element.id in orderedIds && changes.put(element.id, element) == null, "Invalid absolute update target")
    }
    return VisualWindow(id, generation, bounds, order.map {
        changes[it] ?: old[it] ?: throw CorruptReplay("Missing draw order element")
    })
}

private data class Translation(val x: Float, val y: Float)
private data class TranslatedElement(val id: Long, val clipMask: Long)

private fun translationOf(before: VisualElement, after: VisualElement): Pair<Translation, Long>? {
    if (before.paint != after.paint || before.alpha.toRawBits() != after.alpha.toRawBits() ||
        before.clips.size != after.clips.size) return null
    val move = Translation(after.bounds.left - before.bounds.left, after.bounds.top - before.bounds.top)
    if (!move.x.isFinite() || !move.y.isFinite() || (move.x == 0f && move.y == 0f) ||
        before.bounds.moved(move) != after.bounds) return null
    var mask = 0L
    for (i in before.clips.indices) {
        if (before.clips[i] == after.clips[i]) continue
        if (before.clips[i].moved(move) != after.clips[i]) return null
        mask = mask or (1L shl i)
    }
    return move to mask
}

private fun VisualRect.moved(move: Translation): VisualRect? {
    val left = left + move.x
    val top = top + move.y
    val right = right + move.x
    val bottom = bottom + move.y
    if (!left.isFinite() || !top.isFinite() || !right.isFinite() || !bottom.isFinite()) return null
    return VisualRect(left, top, right, bottom)
}

private fun VisualScene.hasUniqueIds(): Boolean {
    val windowsSeen = HashSet<Long>()
    val elementsSeen = HashSet<Long>()
    return windows.all { window ->
        window.id > 0 && window.generation > 0 && windowsSeen.add(window.id) &&
            window.elements.all { it.id > 0 && elementsSeen.add(it.id) }
    }
}

private fun VisualScene.checkActiveSize() {
    var upper = 12L + 36L * windows.size
    var count = 0
    for (window in windows) for (element in window.elements) {
        if (++count > MAX_ELEMENTS || element.clips.size > MAX_CLIPS) throw VisualSceneLimit()
        upper += 30L + 16L * element.clips.size
        upper += when (val paint = element.paint) {
            is VisualPaint.Text -> 22L + 3L * paint.text.length
            is VisualPaint.Image -> 8L
            is VisualPaint.Fill -> 4L
            VisualPaint.Redaction -> 0L
        }
    }
    // For near-limit scenes, fall back to the exact UTF-8 wire size.
    if (upper > SCENE_LIMIT) encodeScene(this)
}

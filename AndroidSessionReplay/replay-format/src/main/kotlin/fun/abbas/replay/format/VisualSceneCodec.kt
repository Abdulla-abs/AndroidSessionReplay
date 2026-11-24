package `fun`.abbas.replay.format

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

internal const val MAX_WINDOWS = 32
internal const val MAX_ELEMENTS = 16_384
internal const val MAX_CLIPS = 64
internal const val MAX_TEXT = 64 * 1024
internal const val MAX_EVENT = 4096
internal const val MAX_EVENT_PAYLOAD = 256 * 1024

internal fun java.io.InputStream.dataInput() = DataInputStream(this)

internal fun payload(write: DataOutputStream.() -> Unit): ByteArray {
    val buffer = BoundedPayload()
    DataOutputStream(buffer).use(write)
    return buffer.toByteArray()
}

private class BoundedPayload : ByteArrayOutputStream() {
    override fun write(value: Int) {
        if (size() == SCENE_LIMIT) throw VisualSceneLimit()
        super.write(value)
    }

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        if (length > SCENE_LIMIT - size()) throw VisualSceneLimit()
        super.write(bytes, offset, length)
    }
}

internal fun DataOutputStream.writeString(text: String, max: Int) {
    if (text.length > max) throw VisualSceneLimit()
    val bytes = text.toByteArray(Charsets.UTF_8)
    if (bytes.size > max) throw VisualSceneLimit()
    writeInt(bytes.size)
    write(bytes)
}

internal fun DataInputStream.readString(max: Int): String {
    val length = readInt()
    checked(length in 0..max && length <= available(), "Invalid UTF-8 string length")
    val bytes = ByteArray(length)
    readFully(bytes)
    return try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: CharacterCodingException) {
        throw CorruptReplay("Invalid UTF-8 string")
    }
}

internal fun encodeScene(scene: VisualScene): ByteArray = payload {
    if (scene.windows.size > MAX_WINDOWS) throw VisualSceneLimit()
    require(scene.width > 0 && scene.height > 0)
    writeInt(scene.width)
    writeInt(scene.height)
    writeInt(scene.windows.size)
    val windowIds = HashSet<Long>()
    val elementIds = HashSet<Long>()
    for (window in scene.windows) {
        if (window.elements.size > MAX_ELEMENTS - elementIds.size) throw VisualSceneLimit()
        require(window.id > 0 && window.generation > 0 && windowIds.add(window.id)) { "Invalid window identity" }
        writeLong(window.id)
        writeLong(window.generation)
        writeRect(window.bounds)
        writeInt(window.elements.size)
        for (element in window.elements) {
            require(element.id > 0 && elementIds.add(element.id)) { "Invalid element identity" }
            writeElement(element)
        }
    }
}

internal fun DataOutputStream.writeElement(element: VisualElement) {
    if (element.clips.size > MAX_CLIPS) throw VisualSceneLimit()
    require(element.alpha in 0f..1f) { "Invalid element alpha" }
    writeLong(element.id)
    writeRect(element.bounds)
    writeFloat(element.alpha)
    writeByte(element.clips.size)
    element.clips.forEach { writeRect(it) }
    when (val paint = element.paint) {
        is VisualPaint.Fill -> {
            writeByte(1)
            writeInt(paint.argb)
        }
        is VisualPaint.Text -> {
            require(paint.size.isFinite() && paint.size > 0 && paint.baseline.isFinite() && paint.x.isFinite()) {
                "Invalid text geometry"
            }
            writeByte(2)
            writeString(paint.text, MAX_TEXT)
            writeInt(paint.argb)
            writeFloat(paint.size)
            writeFloat(paint.baseline)
            writeFloat(paint.x)
            writeBoolean(paint.bold)
            writeBoolean(paint.italic)
        }
        is VisualPaint.Image -> {
            writeByte(3)
            writeLong(paint.resource ?: 0L)
        }
        VisualPaint.Redaction -> writeByte(4)
    }
}

internal fun DataOutputStream.writeRect(rect: VisualRect) {
    writeFloat(rect.left)
    writeFloat(rect.top)
    writeFloat(rect.right)
    writeFloat(rect.bottom)
}

internal fun decodeScene(bytes: ByteArray): VisualScene = bytes.inputStream().dataInput().use {
    val width = it.readInt()
    val height = it.readInt()
    checked(width > 0 && height > 0, "Invalid scene size")
    val windowCount = it.readInt()
    checked(windowCount in 0..MAX_WINDOWS, "Invalid window count")
    val windows = HashSet<Long>()
    val elements = HashSet<Long>()
    val scene = VisualScene(width, height, List(windowCount) { _ ->
        val id = it.readLong()
        val generation = it.readLong()
        checked(id > 0 && windows.add(id) && generation > 0, "Invalid window identity")
        val bounds = it.readRect()
        val count = it.readInt()
        checked(count in 0..(MAX_ELEMENTS - elements.size), "Invalid element count")
        VisualWindow(id, generation, bounds, List(count) { _ ->
            val element = it.readElement()
            checked(element.id > 0 && elements.add(element.id), "Invalid element identity")
            element
        })
    })
    checked(it.available() == 0, "Trailing scene bytes")
    scene
}

internal fun DataInputStream.readElement(): VisualElement {
    val id = readLong()
    val bounds = readRect()
    val alpha = readFloat()
    checked(alpha in 0f..1f, "Invalid element alpha")
    val clipCount = readUnsignedByte()
    checked(clipCount <= MAX_CLIPS, "Too many clip rectangles")
    val clips = List(clipCount) { readRect() }
    val paint = when (val type = readUnsignedByte()) {
        1 -> VisualPaint.Fill(readInt())
        2 -> {
            val text = readString(MAX_TEXT)
            val color = readInt()
            val size = readFloat()
            val baseline = readFloat()
            val x = readFloat()
            checked(size.isFinite() && size > 0 && baseline.isFinite() && x.isFinite(), "Invalid text geometry")
            val bold = readUnsignedByte()
            val italic = readUnsignedByte()
            checked(bold <= 1 && italic <= 1, "Invalid text style")
            VisualPaint.Text(text, color, size, baseline, x, bold == 1, italic == 1)
        }
        3 -> {
            val offset = readLong()
            checked(offset >= 0, "Invalid resource locator")
            VisualPaint.Image(offset.takeIf { it != 0L })
        }
        4 -> VisualPaint.Redaction
        else -> throw UnsupportedVisualReplay("Unknown paint operation $type")
    }
    return VisualElement(id, bounds, alpha, clips, paint)
}

internal fun DataInputStream.readRect(): VisualRect = try {
    VisualRect(readFloat(), readFloat(), readFloat(), readFloat())
} catch (_: IllegalArgumentException) {
    throw CorruptReplay("Invalid rectangle")
}

internal fun VisualScene.resourceOffsets(): Set<Long> = buildSet {
    for (window in windows) for (element in window.elements) {
        (element.paint as? VisualPaint.Image)?.resource?.let { add(it) }
    }
}

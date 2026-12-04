package `fun`.abbas.session_replay_player.ui

import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.skiaCanvas
import `fun`.abbas.replay.format.VisualEncryptionProvider
import `fun`.abbas.replay.format.VisualPaint
import `fun`.abbas.replay.format.VisualRecordingReader
import `fun`.abbas.replay.format.VisualRect
import `fun`.abbas.replay.format.VisualScene
import java.io.Closeable
import java.io.File
import org.jetbrains.skia.Font
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontStyle
import org.jetbrains.skia.Image
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.shaper.Shaper
import kotlin.math.roundToInt

internal class VisualDesktopSession(file: File, encryption: VisualEncryptionProvider? = null) : Closeable {
    private val reader = VisualRecordingReader.open(file, encryption)
    private val images = LinkedHashMap<Long, Image>(16, 0.75f, true)
    private var imageBytes = 0
    private var renderedScene: VisualScene? = null
    private var renderedFrame: ImageBitmap? = null
    val durationMs get() = reader.durationMs
    val completion get() = reader.completion
    val isEncrypted get() = reader.isEncrypted
    internal val cachedImageBytes get() = imageBytes

    fun renderAt(timeMs: Long): ImageBitmap? {
        val scene = reader.sceneAt(timeMs)
        if (scene !== renderedScene) {
            renderedFrame = scene?.let { renderVisualScene(it, ::loadImage) }
            renderedScene = scene
        }
        return renderedFrame
    }

    private fun loadImage(offset: Long): Image {
        images[offset]?.let { return it }
        val image = Image.makeFromEncoded(reader.readPng(offset))
        val bytes = image.decodedBytes
        while (imageBytes + bytes > IMAGE_CACHE_BYTES) {
            val first = images.entries.iterator()
            val discarded = first.next().value
            first.remove()
            imageBytes -= discarded.decodedBytes
            discarded.close()
        }
        images[offset] = image
        imageBytes += bytes
        return image
    }

    override fun close() {
        images.values.forEach(Image::close)
        images.clear()
        imageBytes = 0
        renderedScene = null
        renderedFrame = null
        reader.close()
    }

    private val Image.decodedBytes get() = width * height * 4

    private companion object {
        const val IMAGE_CACHE_BYTES = 16 * 1024 * 1024
    }
}

internal fun renderVisualScene(scene: VisualScene, loadImage: (Long) -> Image): ImageBitmap {
    val scale = minOf(1f, 2048f / maxOf(scene.width, scene.height))
    val width = (scene.width * scale).roundToInt().coerceAtLeast(1)
    val height = (scene.height * scale).roundToInt().coerceAtLeast(1)
    val output = ImageBitmap(width, height)
    val canvas = Canvas(output).skiaCanvas
    canvas.clear(0xff1b1c20.toInt())
    canvas.scale(scale, scale)
    Shaper.make(FontMgr.default).use { shaper ->
        Paint().use { brush ->
            brush.isAntiAlias = true
            for (window in scene.windows) {
                for (element in window.elements) {
                    canvas.save()
                    try {
                        for (clip in element.clips) canvas.clipRect(clip.skia, true)
                        val bounds = element.bounds
                        when (val style = element.paint) {
                            is VisualPaint.Fill -> {
                                brush.color = style.argb.withOpacity(element.alpha)
                                canvas.drawRect(bounds.skia, brush)
                            }
                            VisualPaint.Redaction -> {
                                brush.color = 0xff42464d.toInt().withOpacity(element.alpha)
                                canvas.drawRect(bounds.skia, brush)
                            }
                            is VisualPaint.Text -> {
                                canvas.clipRect(bounds.skia, true)
                                brush.color = style.argb.withOpacity(element.alpha)
                                val fontStyle = when {
                                    style.bold && style.italic -> FontStyle.BOLD_ITALIC
                                    style.bold -> FontStyle.BOLD
                                    style.italic -> FontStyle.ITALIC
                                    else -> FontStyle.NORMAL
                                }
                                val typeface = FontMgr.default.matchFamilyStyle("sans-serif", fontStyle)
                                    ?: FontMgr.default.legacyMakeTypeface("", fontStyle)
                                typeface.use {
                                    Font(it, style.size).use { font ->
                                        // Shape with the system font manager so missing glyphs use fallback fonts.
                                        // Keep the recorded line's baseline and bounds; do not reflow its text.
                                        shaper.shapeLine(style.text, font).use { line ->
                                            canvas.drawTextLine(line, bounds.left + style.x, bounds.top + style.baseline, brush)
                                        }
                                    }
                                }
                            }
                            is VisualPaint.Image -> {
                                val resource = style.resource
                                if (resource == null) {
                                    brush.color = 0xff747982.toInt().withOpacity(element.alpha)
                                    canvas.drawRect(bounds.skia, brush)
                                } else {
                                    val image = loadImage(resource)
                                    brush.color = (-1).withOpacity(element.alpha)
                                    canvas.drawImageRect(
                                        image, Rect.makeWH(image.width.toFloat(), image.height.toFloat()),
                                        bounds.skia, SamplingMode.LINEAR, brush, true,
                                    )
                                }
                            }
                        }
                    } finally {
                        canvas.restore()
                    }
                }
            }
        }
    }
    return output
}

private val VisualRect.skia get() = Rect(left, top, right, bottom)

private fun Int.withOpacity(alpha: Float): Int =
    (this and 0x00ffffff) or (((this ushr 24) * alpha).roundToInt() shl 24)

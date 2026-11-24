package `fun`.abbas.replay.importer

import androidx.compose.ui.graphics.toComposeImageBitmap
import `fun`.abbas.session_replay_player.replay.model.ReplayResource
import `fun`.abbas.session_replay_player.replay.resource.DecodingReplayResourceLoader
import `fun`.abbas.session_replay_player.replay.resource.JvmReplayByteHasher
import `fun`.abbas.session_replay_player.replay.resource.ReplayImage
import `fun`.abbas.session_replay_player.replay.resource.ReplayImageDecoder
import `fun`.abbas.session_replay_player.replay.resource.ReplayResourceLimits
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream
import javax.imageio.stream.MemoryCacheImageOutputStream
import org.jetbrains.skia.Image

internal class LegacyImages(private val resources: Map<String, ReplayResource>) {
    private val limits = ReplayResourceLimits()
    private var decoded: Pair<String, ReplayImage>? = null

    suspend fun png(tile: ImageTile): ByteArray {
        val image = decoded?.takeIf { it.first == tile.resource }?.second ?: load(resources.getValue(tile.resource))
        val part = BufferedImage(tile.width, tile.height, BufferedImage.TYPE_INT_ARGB)
        part.setRGB(0, 0, tile.width, tile.height, image.argb8888, tile.y * image.width + tile.x, image.width)
        val bytes = ByteArrayOutputStream()
        // Explicit memory streams also keep decoded encrypted input off disk.
        MemoryCacheImageOutputStream(bytes).use { output ->
            if (!ImageIO.write(part, "png", output)) throw IOException("PNG encoder unavailable")
        }
        return bytes.toByteArray()
    }

    private suspend fun load(resource: ReplayResource): ReplayImage {
        val loader = DecodingReplayResourceLoader(
            imageDecoder = ReplayImageDecoder { bytes, mime -> decode(bytes, mime, resource) },
            hasher = JvmReplayByteHasher,
            limits = limits,
        )
        return loader.load(resource).also { decoded = resource.id to it }
    }

    private fun decode(bytes: ByteArray, mime: String, resource: ReplayResource): ReplayImage {
        if (mime.equals("image/webp", ignoreCase = true)) {
            return Image.makeFromEncoded(bytes).use { image ->
                validateDimensions(image.width, image.height, resource)
                val pixels = IntArray(image.width * image.height)
                image.toComposeImageBitmap().readPixels(pixels)
                ReplayImage(image.width, image.height, pixels)
            }
        }
        return MemoryCacheImageInputStream(ByteArrayInputStream(bytes)).use { input ->
            val readers = ImageIO.getImageReaders(input)
            if (!readers.hasNext()) throw IOException("Unsupported recorded image encoding")
            val reader = readers.next()
            try {
                reader.setInput(input, true, true)
                val width = reader.getWidth(0)
                val height = reader.getHeight(0)
                validateDimensions(width, height, resource)
                val image = reader.read(0)
                ReplayImage(width, height, image.getRGB(0, 0, width, height, null, 0, width))
            } finally {
                reader.dispose()
            }
        }
    }

    private fun validateDimensions(width: Int, height: Int, resource: ReplayResource) {
        if (width != resource.width || height != resource.height) throw IOException("Recorded image dimensions disagree")
        if (width.toLong() * height > limits.maxPixels) throw IOException("Recorded image exceeds pixel limit")
    }
}

package `fun`.abbas.session_replay_player.replay.resource

import java.io.ByteArrayInputStream
import java.security.MessageDigest
import javax.imageio.ImageIO
import androidx.compose.ui.graphics.toComposeImageBitmap

object JvmReplayByteHasher : ReplayByteHasher {
    override fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { b ->
            val v = b.toInt() and 0xff
            val hex = v.toString(16)
            if (hex.length == 1) "0$hex" else hex
        }
    }
}

object JvmReplayImageDecoder : ReplayImageDecoder {
    override fun decode(bytes: ByteArray, mimeType: String): ReplayImage {
        if(mimeType=="image/webp") {
            val image=org.jetbrains.skia.Image.makeFromEncoded(bytes)
            try {
                val bitmap=image.toComposeImageBitmap()
                val pixels=IntArray(bitmap.width*bitmap.height)
                bitmap.readPixels(pixels)
                return ReplayImage(bitmap.width,bitmap.height,pixels)
            } finally { image.close() }
        }
        val buffered = ImageIO.read(ByteArrayInputStream(bytes))
            ?: throw IllegalArgumentException("unsupported or corrupt image (mime=$mimeType)")
        val width = buffered.width
        val height = buffered.height
        val argb = IntArray(width * height)
        buffered.getRGB(0, 0, width, height, argb, 0, width)
        return ReplayImage(width = width, height = height, argb8888 = argb)
    }
}

fun createJvmReplayResourceLoader(
    limits: ReplayResourceLimits = ReplayResourceLimits(),
): ReplayResourceLoader = CachingReplayResourceLoader(
    delegate = DecodingReplayResourceLoader(
        imageDecoder = JvmReplayImageDecoder,
        hasher = JvmReplayByteHasher,
        limits = limits,
    ),
    limits = limits,
)

package `fun`.abbas.replay.sdk

import android.graphics.Bitmap
import `fun`.abbas.replay.format.VisualPaint
import `fun`.abbas.replay.format.VisualRecordingWriter
import `fun`.abbas.replay.format.VisualScene
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.Buffer
import java.nio.ByteBuffer
import java.security.MessageDigest

/** Owns captured scene state and the session's image cache on the serial writer. */
internal class SceneWriter(
    private val writer: VisualRecordingWriter,
    cacheBytes: Int = IMAGE_CACHE_BYTES,
) {
    private data class Binding(val revision: Long, val image: RecordedImage)

    private var observed: CapturedScene? = null
    private val bindings = HashMap<Long, Binding>()
    private val cache = ImageCache(cacheBytes)
    private val hash = MessageDigest.getInstance("SHA-256")
    private val pixels by lazy(LazyThreadSafetyMode.NONE) { ByteBuffer.allocate(256 * 256 * 4) }
    val bindingCount get() = bindings.size
    val peakCacheBytes get() = cache.peakBytes
    var reusedBindings = 0L
        private set

    fun observe(time: Long, capture: CapturedScene) {
        bindings.entries.removeAll { (id, binding) -> capture.imageRevisions[id] != binding.revision }
        writer.appendScene(time, resolved(capture))
        observed = capture
    }

    fun prepare(bitmap: Bitmap): PreparedImage {
        val scratch = pixels
        (scratch as Buffer).clear()
        scratch.putInt(bitmap.width)
        scratch.putInt(bitmap.height)
        hash.update(scratch.array(), 0, scratch.position())
        // Some older Android implementations release the wrong JNI pointer at a nonzero position.
        (scratch as Buffer).clear()
        bitmap.copyPixelsToBuffer(scratch)
        hash.update(scratch.array(), 0, scratch.position())
        val key = ImageFingerprint(hash.digest())
        find(key)?.let { return PreparedImage.Reuse(it) }
        val png = captureTrace("VSC3.encodePng") {
            ByteArrayOutputStream().use {
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) throw IOException("PNG encoding failed")
                it.toByteArray()
            }
        }
        return PreparedImage.Encode(key, png)
    }

    fun bind(time: Long, id: Long, revision: Long, prepared: PreparedImage) {
        val capture = observed ?: return
        if (capture.imageRevisions[id] != revision || bindings[id]?.image?.key == prepared.key) return
        // Another queued image may have committed the same pixels after this work was prepared.
        val image = when (prepared) {
            is PreparedImage.Reuse -> prepared.image
            is PreparedImage.Encode -> find(prepared.key)
        }
        if (image != null) {
            writer.appendScene(time, resolved(capture, id, image), image.handle)
            reusedBindings++
            bindings[id] = Binding(revision, image)
        } else {
            val png = (prepared as PreparedImage.Encode).png
            val handle = writer.appendImage(time, resolved(capture), VisualRecordingWriter.NewImage(id, png))
            val recorded = RecordedImage(prepared.key, handle, png.size)
            cache.remember(recorded)
            bindings[id] = Binding(revision, recorded)
        }
    }

    private fun find(key: ImageFingerprint): RecordedImage? =
        cache[key] ?: bindings.values.firstOrNull { it.image.key == key }?.image

    private fun resolved(capture: CapturedScene, id: Long = 0, replacement: RecordedImage? = null): VisualScene {
        if (bindings.isEmpty() && replacement == null) return capture.scene
        return capture.scene.copy(windows = capture.scene.windows.map { window ->
            window.copy(elements = window.elements.map { element ->
                val image = if (element.id == id) replacement else bindings[element.id]?.image
                if (image == null) element else element.copy(paint = VisualPaint.Image(image.handle.offset))
            })
        })
    }

    companion object {
        const val IMAGE_CACHE_BYTES = 4 * 1024 * 1024
    }
}

internal class ImageFingerprint(private val digest: ByteArray) {
    private val hashCode = digest.contentHashCode()
    override fun hashCode(): Int = hashCode
    override fun equals(other: Any?): Boolean = other is ImageFingerprint && digest.contentEquals(other.digest)
}

internal data class RecordedImage(
    val key: ImageFingerprint,
    val handle: VisualRecordingWriter.CommittedImage,
    val pngBytes: Int,
)

internal sealed class PreparedImage(val key: ImageFingerprint, val queueBytes: Int) {
    class Reuse(val image: RecordedImage) : PreparedImage(image.key, 128)
    class Encode(key: ImageFingerprint, val png: ByteArray) : PreparedImage(key, 128 + png.size)
}

/** Charges each entry for its PNG size and descriptor. The actual PNG stays on disk. */
internal class ImageCache(private val maxBytes: Int) {
    private val images = LinkedHashMap<ImageFingerprint, RecordedImage>(16, .75f, true)
    private var bytes = 0
    var peakBytes = 0
        private set

    operator fun get(key: ImageFingerprint): RecordedImage? = images[key]

    fun remember(image: RecordedImage) {
        val charge = image.charge
        if (charge > maxBytes) return
        images.remove(image.key)?.let { bytes -= it.charge }
        val entries = images.values.iterator()
        while (bytes > maxBytes - charge) {
            bytes -= entries.next().charge
            entries.remove()
        }
        images[image.key] = image
        bytes += charge
        peakBytes = maxOf(peakBytes, bytes)
    }

    private val RecordedImage.charge get() = pngBytes + 128
}

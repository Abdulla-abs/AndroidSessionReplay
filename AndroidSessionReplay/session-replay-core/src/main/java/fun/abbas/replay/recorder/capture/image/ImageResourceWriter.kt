package `fun`.abbas.replay.recorder.capture.image

import `fun`.abbas.replay.recorder.api.replayTrace
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import `fun`.abbas.replay.protocol.ResourceContentHash
import `fun`.abbas.replay.recorder.api.ReplayPrivacy
import `fun`.abbas.replay.recorder.sink.RecordingReplaySink
import `fun`.abbas.replay.recorder.sink.ReplayMessage
import `fun`.abbas.replay.recorder.writer.BudgetAppendResult
import `fun`.abbas.replay.recorder.writer.ReplayWriterValidator
import `fun`.abbas.replay.recorder.writer.model.ReplayResource
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Runs on the serial writer, before the sampled snapshot can reach the scene aggregator. */
internal class ImageResourceWriter(private val sink: RecordingReplaySink, losslessWebp: Boolean = false) {
    private val useWebp=losslessWebp && android.os.Build.VERSION.SDK_INT>=30
    private val main = Handler(Looper.getMainLooper())
    private val acceptedIds = HashSet<String>()
    private var acceptedBytes = 0L
    private val pixelIds = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>): Boolean =
            size > 4_096
    }

    fun write(sample: ImageSample) {
        try {
            replayTrace("Replay.imageWrite") { writeIfCurrent(sample) }
        } finally {
            sample.release()
        }
    }

    private fun writeIfCurrent(sample: ImageSample) {
        if (sink.failure != null || !isCurrent(sample)) return
        val bitmap = sample.bitmap
        val fingerprint = replayTrace("Replay.pixelHash") { bitmap?.let(::fingerprint) }
        val cached = fingerprint?.let(pixelIds::get)
        val bytes = replayTrace("Replay.imageEncode") { if (bitmap != null && cached == null) encode(bitmap) else null }
        if (!replayTrace("Replay.imageValidateWait") { validate(sample) }) return

        if (cached != null) {
            sample.reference.resourceId = cached
            return
        }
        if (bitmap == null || bytes == null || fingerprint == null) {
            sample.reference.resourceId = null
            return
        }
        val sha = ResourceContentHash.sha256Hex(bytes)
        val id = "image-$sha"
        if (!isCurrent(sample)) return
        if (id !in acceptedIds) {
            if (acceptedIds.size >= 10_000 ||
                bytes.size > ReplayWriterValidator.MAX_TOTAL_RESOURCE_BYTES - acceptedBytes
            ) {
                sample.reference.resourceId = null
                return
            }
            val resource = ReplayResource(
                id = id,
                type = "image",
                mimeType = if(useWebp) "image/webp" else "image/png",
                width = bitmap.width,
                height = bitmap.height,
                byteSize = bytes.size.toLong(),
                sha256 = sha,
                data = Base64.encodeToString(bytes, Base64.NO_WRAP),
            )
            if (!isCurrent(sample)) return
            if (sink.append(ReplayMessage.Resource(resource)) !is BudgetAppendResult.Accepted) {
                sample.reference.resourceId = null
                return
            }
            // The resource must be durable before any referencing frame is staged.
            sink.flush()
            if (sink.failure != null) return
            acceptedIds += id
            acceptedBytes += bytes.size
        }
        pixelIds[fingerprint] = id
        sample.reference.resourceId = id
    }

    private fun isCurrent(sample: ImageSample): Boolean =
        sample.reference.valid && sample.privacyRevision == ReplayPrivacy.revision() &&
            SystemClock.uptimeMillis() < sample.deadlineMs

    private fun validate(sample: ImageSample): Boolean {
        if (!isCurrent(sample)) return false
        val task = FutureTask(sample.validateOnMain)
        if (!main.post(task)) return false
        return try {
            val remaining = (sample.deadlineMs - SystemClock.uptimeMillis()).coerceAtLeast(0)
            task.get(remaining, TimeUnit.MILLISECONDS) && isCurrent(sample)
        } catch (_: TimeoutException) {
            false
        } catch (_: java.util.concurrent.ExecutionException) {
            false
        } finally {
            task.cancel(false)
            main.removeCallbacks(task)
        }
    }

    private fun fingerprint(bitmap: Bitmap): String {
        val pixels = ByteBuffer.allocate(12 + bitmap.byteCount)
        pixels.putInt(1) // Rasterization version.
        pixels.putInt(bitmap.width)
        pixels.putInt(bitmap.height)
        bitmap.copyPixelsToBuffer(pixels)
        return ResourceContentHash.sha256Hex(pixels.array())
    }

    private fun encode(bitmap: Bitmap): ByteArray? {
        val output = ByteArrayOutputStream()
        if (!bitmap.compress(if(useWebp) Bitmap.CompressFormat.WEBP_LOSSLESS else Bitmap.CompressFormat.PNG, if(useWebp) 60 else 100, output)) return null
        // Leave room for Base64 and metadata in a 256 KiB JSON segment.
        if (output.size() > 160 * 1024) return null
        return output.toByteArray()
    }
}

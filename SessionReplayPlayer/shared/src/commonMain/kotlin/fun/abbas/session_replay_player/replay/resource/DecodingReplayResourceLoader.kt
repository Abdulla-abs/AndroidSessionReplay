package `fun`.abbas.session_replay_player.replay.resource

import `fun`.abbas.session_replay_player.replay.model.ReplayResource
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

fun interface ReplayByteHasher {
    fun sha256Hex(bytes: ByteArray): String
}

fun interface ReplayImageDecoder {
    fun decode(bytes: ByteArray, mimeType: String): ReplayImage
}

object ReplayPlaceholders {
    /** Magenta 1x1 placeholder used when decode fails. */
    val FAILED: ReplayImage = ReplayImage(
        width = 1,
        height = 1,
        argb8888 = intArrayOf(0xFFFF00FF.toInt()),
    )
}

/**
 * Decodes Base64-embedded [ReplayResource] data on a caller-chosen dispatcher.
 * Does not log resource payload bytes.
 *
 * [ReplayResource.byteSize] is an integrity field: decoded Base64 length must match exactly.
 */
class DecodingReplayResourceLoader(
    private val imageDecoder: ReplayImageDecoder,
    private val hasher: ReplayByteHasher? = null,
    private val limits: ReplayResourceLimits = ReplayResourceLimits(),
) : ReplayResourceLoader {

    @OptIn(ExperimentalEncodingApi::class)
    override suspend fun load(resource: ReplayResource): ReplayImage {
        val data = resource.data
            ?: throw ResourceLoadException("resource ${resource.id} has no inline data")
        if (resource.byteSize > limits.maxSingleResourceBytes) {
            throw ResourceLoadException("resource ${resource.id} exceeds maxSingleResourceBytes")
        }

        val bytes = try {
            Base64.decode(data)
        } catch (error: IllegalArgumentException) {
            throw ResourceLoadException("resource ${resource.id} has invalid Base64", error)
        }

        if (bytes.size.toLong() != resource.byteSize) {
            throw ResourceLoadException(
                "resource ${resource.id} byteSize mismatch " +
                    "(declared=${resource.byteSize}, decoded=${bytes.size})",
            )
        }

        val expectedSha = resource.sha256
        if (expectedSha != null) {
            val hasher = this.hasher
                ?: throw ResourceLoadException(
                    "resource ${resource.id} requires sha256 but no hasher configured",
                )
            val actual = hasher.sha256Hex(bytes)
            if (!actual.equals(expectedSha, ignoreCase = true)) {
                throw ResourceLoadException("resource ${resource.id} sha256 mismatch")
            }
        }

        val image = try {
            imageDecoder.decode(bytes, resource.mimeType)
        } catch (error: Exception) {
            throw ResourceLoadException("resource ${resource.id} image decode failed", error)
        }

        if (image.width != resource.width || image.height != resource.height) {
            throw ResourceLoadException(
                "resource ${resource.id} decoded size mismatch " +
                    "(declared=${resource.width}x${resource.height}, " +
                    "decoded=${image.width}x${image.height})",
            )
        }

        val pixels = image.width.toLong() * image.height.toLong()
        if (pixels > limits.maxPixels) {
            throw ResourceLoadException("resource ${resource.id} exceeds maxPixels")
        }
        val decodedBytes = pixels * 4
        if (decodedBytes > limits.maxDecodedBytes) {
            throw ResourceLoadException("resource ${resource.id} exceeds maxDecodedBytes")
        }
        return image
    }
}

class ResourceLoadException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * LRU cache over a delegate loader. Failed loads are not cached as success.
 *
 * Cache mutation is guarded by [Mutex] so parallel preload is safe.
 * Decode work runs outside the lock to allow concurrent loads of different resources.
 */
class CachingReplayResourceLoader(
    private val delegate: ReplayResourceLoader,
    private val limits: ReplayResourceLimits = ReplayResourceLimits(),
) : ReplayResourceLoader {
    private val mutex = Mutex()
    private val cache = object : LinkedHashMap<String, ReplayImage>(
        limits.maxCacheEntries,
        0.75f,
        true,
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ReplayImage>?): Boolean =
            size > limits.maxCacheEntries
    }

    private var decodedBytesInCache: Long = 0

    override suspend fun load(resource: ReplayResource): ReplayImage {
        mutex.withLock {
            cache[resource.id]
        }?.let { return it }

        val image = delegate.load(resource)
        val bytes = image.width.toLong() * image.height.toLong() * 4

        return mutex.withLock {
            cache[resource.id]?.let { return@withLock it }

            while (
                cache.isNotEmpty() &&
                (decodedBytesInCache + bytes > limits.maxDecodedBytes ||
                    cache.size >= limits.maxCacheEntries)
            ) {
                val eldest = cache.entries.iterator().next()
                cache.remove(eldest.key)
                decodedBytesInCache -=
                    eldest.value.width.toLong() * eldest.value.height.toLong() * 4
            }
            cache[resource.id] = image
            decodedBytesInCache += bytes
            image
        }
    }

    suspend fun clear() {
        mutex.withLock {
            cache.clear()
            decodedBytesInCache = 0
        }
    }

    suspend fun cachedOrNull(resourceId: String): ReplayImage? =
        mutex.withLock { cache[resourceId] }
}

package `fun`.abbas.session_replay_player.replay.resource

import `fun`.abbas.session_replay_player.replay.model.ReplayResource

/**
 * Loads replay image resources. Implemented on JVM/Android; commonMain stays free of ImageBitmap.
 */
interface ReplayResourceLoader {
    suspend fun load(resource: ReplayResource): ReplayImage
}

class ReplayResourceLimits(
    val maxPixels: Int = 8_294_400, // ~4K * 2
    /** Cap on decoded ARGB memory retained in the LRU cache. */
    val maxDecodedBytes: Long = 64L * 1024L * 1024L,
    val maxCacheEntries: Int = 32,
    /** Cap on a single resource's encoded byte payload. */
    val maxSingleResourceBytes: Long = 32L * 1024L * 1024L,
    /** Cap on the sum of declared [ReplayResource.byteSize] across the document. */
    val maxTotalResourceBytes: Long = 128L * 1024L * 1024L,
)

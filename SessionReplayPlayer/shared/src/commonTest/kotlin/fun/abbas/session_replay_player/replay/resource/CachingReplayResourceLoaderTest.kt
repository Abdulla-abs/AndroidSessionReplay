package `fun`.abbas.session_replay_player.replay.resource

import `fun`.abbas.session_replay_player.replay.model.ReplayResource
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlinx.coroutines.runBlocking

@OptIn(ExperimentalEncodingApi::class)
class CachingReplayResourceLoaderTest {

    @Test
    fun cachesByResourceId() = runBlocking {
        var loads = 0
        val delegate = object : ReplayResourceLoader {
            override suspend fun load(resource: ReplayResource): ReplayImage {
                loads += 1
                return ReplayImage(1, 1, intArrayOf(resource.id.hashCode()))
            }
        }
        val loader = CachingReplayResourceLoader(delegate, ReplayResourceLimits(maxCacheEntries = 4))
        val resource = sampleResource("a")

        val first = loader.load(resource)
        val second = loader.load(resource)
        assertSame(first, second)
        assertEquals(1, loads)
    }

    @Test
    fun rejectsInvalidBase64() = runBlocking {
        val loader = DecodingReplayResourceLoader(
            imageDecoder = object : ReplayImageDecoder {
                override fun decode(bytes: ByteArray, mimeType: String): ReplayImage =
                    ReplayPlaceholders.FAILED
            },
        )
        assertFailsWith<ResourceLoadException> {
            loader.load(sampleResource("bad", data = "%%%not-base64%%%"))
        }
        Unit
    }

    @Test
    fun verifiesSha256WhenPresent() = runBlocking {
        val bytes = byteArrayOf(1, 2, 3)
        val loader = DecodingReplayResourceLoader(
            imageDecoder = object : ReplayImageDecoder {
                override fun decode(bytes: ByteArray, mimeType: String): ReplayImage =
                    ReplayImage(1, 1, intArrayOf(1))
            },
            hasher = ReplayByteHasher { "abc" },
        )
        assertFailsWith<ResourceLoadException> {
            loader.load(
                sampleResource(
                    id = "x",
                    data = Base64.encode(bytes),
                    byteSize = bytes.size.toLong(),
                    sha256 = "deadbeef",
                ),
            )
        }
        Unit
    }

    @Test
    fun rejectsByteSizeMismatch() = runBlocking {
        val loader = DecodingReplayResourceLoader(
            imageDecoder = object : ReplayImageDecoder {
                override fun decode(bytes: ByteArray, mimeType: String): ReplayImage =
                    ReplayImage(1, 1, intArrayOf(1))
            },
        )
        assertFailsWith<ResourceLoadException> {
            loader.load(
                sampleResource(
                    id = "mismatch",
                    data = Base64.encode(byteArrayOf(1, 2, 3)),
                    byteSize = 99,
                ),
            )
        }
        Unit
    }

    private fun sampleResource(
        id: String,
        data: String = Base64.encode(byteArrayOf(0)),
        byteSize: Long = 1,
        sha256: String? = null,
    ) = ReplayResource(
        id = id,
        type = "image",
        mimeType = "image/png",
        width = 1,
        height = 1,
        byteSize = byteSize,
        sha256 = sha256,
        data = data,
    )
}

package `fun`.abbas.replay.recorder.crypto

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * Base64URL without padding.
 * Uses Kotlin stdlib encoding (available on minSdk 24 JVM/ART; avoids java.util.Base64 API 26).
 */
@OptIn(ExperimentalEncodingApi::class)
object ReplayBase64Url {
    private val codec = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

    fun encode(bytes: ByteArray): String = codec.encode(bytes)

    fun encodeTo(destination: Appendable, bytes: ByteArray) {
        destination.append(encode(bytes))
    }

    fun decode(value: String): ByteArray = codec.decode(value)

    fun decode(chars: CharArray): ByteArray = decode(String(chars))

    fun tryDecode(value: String): Result<ByteArray> =
        runCatching { decode(value) }

    fun tryDecode(chars: CharArray): Result<ByteArray> =
        runCatching { decode(chars) }
}

package `fun`.abbas.session_replay_player.replay.crypto

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.Arrays

fun interface ReplayPortableKeyProvider {
    fun acquire(): ReplayPortableKey
}

class ReplayPortableKey private constructor(
    private val secret: ReplaySecret,
) : AutoCloseable {
    fun encodeBase64Url(destination: Appendable) {
        secret.useBytes { bytes ->
            ReplayBase64Url.encodeTo(destination, bytes)
        }
    }

    fun encodeBase64Url(): String {
        val sb = StringBuilder(43)
        encodeBase64Url(sb)
        return sb.toString()
    }

    fun copyBytes(): ByteArray = secret.copyBytes()

    override fun close() = destroy()

    fun destroy() = secret.destroy()

    fun isDestroyed(): Boolean = secret.isDestroyed()

    companion object {
        const val KEY_BYTES = ReplayEnvelopeV1.DEK_BYTES
        const val ENCODED_LENGTH = 43

        fun generate(random: SecureRandom = SecureRandom()): ReplayPortableKey {
            val bytes = ByteArray(KEY_BYTES)
            random.nextBytes(bytes)
            return ReplayPortableKey(ReplaySecret.wrap(bytes)).also { ReplaySecret.wipe(bytes) }
        }

        fun decodeBase64Url(value: CharArray): Result<ReplayPortableKey> {
            if (value.size != ENCODED_LENGTH) {
                return Result.failure(ReplayEnvelopeError.MalformedEnvelope("portable key length"))
            }
            return try {
                val decoded = ReplayBase64Url.decode(value)
                if (decoded.size != KEY_BYTES) {
                    ReplaySecret.wipe(decoded)
                    return Result.failure(ReplayEnvelopeError.MalformedEnvelope("portable key size"))
                }
                Result.success(ReplayPortableKey(ReplaySecret.wrap(decoded)).also {
                    ReplaySecret.wipe(decoded)
                })
            } catch (_: Exception) {
                Result.failure(ReplayEnvelopeError.MalformedEnvelope("invalid portable key"))
            } finally {
                Arrays.fill(value, '\u0000')
            }
        }

        fun decodeBase64Url(value: String): Result<ReplayPortableKey> =
            decodeBase64Url(value.toCharArray())

        fun fromBytes(bytes: ByteArray): Result<ReplayPortableKey> {
            if (bytes.size != KEY_BYTES) {
                return Result.failure(ReplayEnvelopeError.MalformedEnvelope("portable key size"))
            }
            return Result.success(ReplayPortableKey(ReplaySecret.wrap(bytes)))
        }
    }
}

object KeySlotAad {
    fun contentAad(
        headerUtf8: ByteArray,
        magic: ByteArray = ReplayEnvelopeV1.MAGIC,
    ): ByteArray {
        val out = ByteArray(ReplayEnvelopeV1.PREFIX_BYTES + headerUtf8.size)
        System.arraycopy(magic, 0, out, 0, 8)
        ByteBuffer.wrap(out, 8, 4).putInt(headerUtf8.size)
        System.arraycopy(headerUtf8, 0, out, 12, headerUtf8.size)
        return out
    }

    fun dekWrapAad(
        fileIdRaw: ByteArray,
        slotId: String,
        slotType: String,
        magic: ByteArray = ReplayEnvelopeV1.MAGIC,
    ): ByteArray {
        val slotIdUtf8 = slotId.toByteArray(Charsets.UTF_8)
        val slotTypeUtf8 = slotType.toByteArray(Charsets.UTF_8)
        val label = ReplayEnvelopeV1.DEK_WRAP_LABEL.toByteArray(Charsets.US_ASCII)
        val stream = ByteArrayOutputStream()
        stream.write(magic)
        writeUint16Be(stream, fileIdRaw.size)
        stream.write(fileIdRaw)
        writeUint16Be(stream, slotIdUtf8.size)
        stream.write(slotIdUtf8)
        writeUint16Be(stream, slotTypeUtf8.size)
        stream.write(slotTypeUtf8)
        stream.write(label)
        return stream.toByteArray()
    }

    private fun writeUint16Be(stream: ByteArrayOutputStream, value: Int) {
        stream.write((value ushr 8) and 0xFF)
        stream.write(value and 0xFF)
    }
}

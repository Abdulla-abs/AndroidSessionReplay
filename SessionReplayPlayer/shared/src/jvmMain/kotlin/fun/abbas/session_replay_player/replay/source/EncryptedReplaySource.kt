package `fun`.abbas.session_replay_player.replay.source

import `fun`.abbas.replay.protocol.ReplayPayloadFormat
import `fun`.abbas.session_replay_player.replay.crypto.EnvelopeCipherSpec
import `fun`.abbas.session_replay_player.replay.crypto.EnvelopeHeader
import `fun`.abbas.session_replay_player.replay.crypto.EnvelopeKeySlot
import `fun`.abbas.session_replay_player.replay.crypto.EnvelopePayloadSpec
import `fun`.abbas.session_replay_player.replay.crypto.KeySlotAad
import `fun`.abbas.session_replay_player.replay.crypto.ReplayBase64Url
import `fun`.abbas.session_replay_player.replay.crypto.ReplayEnvelopeCodec
import `fun`.abbas.session_replay_player.replay.crypto.ReplayEnvelopeError
import `fun`.abbas.session_replay_player.replay.crypto.ReplayEnvelopeV1
import `fun`.abbas.session_replay_player.replay.crypto.ReplayEnvelopeV2
import `fun`.abbas.session_replay_player.replay.crypto.ReplayKeyWrapper
import `fun`.abbas.session_replay_player.replay.crypto.ReplayPortableKey
import `fun`.abbas.session_replay_player.replay.crypto.ReplaySecret
import `fun`.abbas.session_replay_player.replay.decoder.JsonReplayDecoder
import java.io.File

data class DecryptedReplayPayload(
    val format: ReplayPayloadFormat,
    val bytes: ByteArray,
)

/**
 * Decrypts a `.replay.enc` ASRENC01 / ASRENC02 file to authenticated payload bytes.
 * Format is taken from the envelope header (`payload` / `contentType`); legacy files are JSON.
 */
class EncryptedReplaySource(
    private val file: File,
    private val portableKey: ReplayPortableKey,
    private val maxPayloadBytes: Long = JsonReplayDecoder.DEFAULT_MAX_FILE_BYTES,
) : ReplaySource {
    private val maxEnvelopeBytes: Long = maxOf(
        ReplayEnvelopeV1.maxEnvelopeBytes(maxPayloadBytes),
        ReplayEnvelopeV2.maxEnvelopeBytes(maxPayloadBytes),
    )

    /** JSON-only convenience; prefer [decrypt] when format may be Protobuf. */
    override fun readText(): String {
        val decrypted = decrypt()
        return try {
            if (decrypted.format != ReplayPayloadFormat.JSON_V1) {
                throw ReplayEnvelopeError.UnsupportedPayloadRepresentation(
                    expected = ReplayPayloadFormat.JSON_V1,
                    actual = decrypted.format,
                )
            }
            String(decrypted.bytes, Charsets.UTF_8)
        } finally {
            ReplaySecret.wipe(decrypted.bytes)
        }
    }

    fun decrypt(): DecryptedReplayPayload {
        val length = file.length()
        if (length > maxEnvelopeBytes) {
            throw ReplayEnvelopeError.EnvelopeTooLarge(length, maxEnvelopeBytes)
        }
        val bytes = file.readBytes()
        if (bytes.size.toLong() > maxEnvelopeBytes) {
            throw ReplayEnvelopeError.EnvelopeTooLarge(bytes.size.toLong(), maxEnvelopeBytes)
        }
        val parsed = ReplayEnvelopeCodec.parse(bytes, maxEnvelopeBytes).getOrElse { throw it }
        val format = ReplayEnvelopeCodec.resolvePayloadFormat(parsed.header).getOrElse { throw it }
        val slot = parsed.header.keySlots.firstOrNull {
            it.type == ReplayEnvelopeV1.PORTABLE_SLOT_TYPE
        } ?: throw ReplayEnvelopeError.NoSupportedKeySlot()

        val pak = portableKey.copyBytes()
        var dek: ByteArray? = null
        return try {
            val fileId = ReplayBase64Url.decode(parsed.header.fileId)
            val slotNonce = ReplayBase64Url.decode(slot.nonce)
            val wrapped = ReplayBase64Url.decode(slot.wrappedDek)
            val wrapAad = KeySlotAad.dekWrapAad(fileId, slot.id, slot.type, parsed.magic)
            dek = ReplayKeyWrapper.unwrapDek(pak, wrapped, slotNonce, wrapAad)

            val contentNonce = ReplayBase64Url.decode(parsed.header.cipher.nonce)
            val plaintext = when (parsed.envelopeVersion) {
                ReplayEnvelopeV2.VERSION -> ReplayEnvelopeCodec.decryptV2Body(
                    body = parsed.ciphertextAndTag,
                    dek = dek,
                    baseNonce = contentNonce,
                    headerUtf8 = parsed.headerUtf8,
                )
                else -> ReplayKeyWrapper.decryptContent(
                    dek = dek,
                    nonce = contentNonce,
                    aad = KeySlotAad.contentAad(parsed.headerUtf8, parsed.magic),
                    ciphertextAndTag = parsed.ciphertextAndTag,
                )
            }
            if (plaintext.size.toLong() > maxPayloadBytes) {
                ReplaySecret.wipe(plaintext)
                throw ReplayEnvelopeError.EnvelopeTooLarge(plaintext.size.toLong(), maxPayloadBytes)
            }
            DecryptedReplayPayload(format = format, bytes = plaintext)
        } catch (error: ReplayEnvelopeError) {
            throw error
        } catch (_: Exception) {
            throw ReplayEnvelopeError.InvalidKeyOrCorruptEnvelope()
        } finally {
            ReplaySecret.wipe(pak)
            ReplaySecret.wipe(dek)
        }
    }
}

/** Builds a portable-only envelope for tests / fixture generation. */
object ReplayEnvelopeEncoder {
    fun encrypt(
        plaintextUtf8: ByteArray,
        portableKey: ReplayPortableKey,
        dek: ByteArray,
        fileId: ByteArray,
        contentNonce: ByteArray,
        portableNonce: ByteArray,
        payloadFormat: ReplayPayloadFormat = ReplayPayloadFormat.JSON_V1,
        includePayloadField: Boolean = true,
    ): ByteArray {
        val wrapAad = KeySlotAad.dekWrapAad(
            fileId,
            ReplayEnvelopeV1.DEFAULT_PORTABLE_SLOT_ID,
            ReplayEnvelopeV1.PORTABLE_SLOT_TYPE,
        )
        val pak = portableKey.copyBytes()
        val wrapped = try {
            ReplayKeyWrapper.wrapDek(pak, dek, portableNonce, wrapAad)
        } finally {
            ReplaySecret.wipe(pak)
        }
        val header = EnvelopeHeader(
            envelope = ReplayEnvelopeV1.ENVELOPE_ID,
            version = ReplayEnvelopeV1.VERSION,
            fileId = ReplayBase64Url.encode(fileId),
            contentType = payloadFormat.contentType,
            cipher = EnvelopeCipherSpec(
                name = ReplayEnvelopeV1.CIPHER_NAME,
                nonce = ReplayBase64Url.encode(contentNonce),
                tagBytes = ReplayEnvelopeV1.TAG_BYTES,
            ),
            keySlots = listOf(
                EnvelopeKeySlot(
                    id = ReplayEnvelopeV1.DEFAULT_PORTABLE_SLOT_ID,
                    type = ReplayEnvelopeV1.PORTABLE_SLOT_TYPE,
                    nonce = ReplayBase64Url.encode(portableNonce),
                    wrappedDek = ReplayBase64Url.encode(wrapped),
                ),
            ),
            payload = if (includePayloadField) {
                EnvelopePayloadSpec(
                    format = payloadFormat.wireName,
                    version = payloadFormat.wireVersion,
                )
            } else {
                null
            },
        )
        val headerUtf8 = ReplayEnvelopeCodec.encodeHeader(header)
        val contentAad = KeySlotAad.contentAad(headerUtf8)
        val cipherAndTag = ReplayKeyWrapper.encryptContent(dek, contentNonce, contentAad, plaintextUtf8)
        return ReplayEnvelopeCodec.encodeEnvelope(headerUtf8, cipherAndTag)
    }
}

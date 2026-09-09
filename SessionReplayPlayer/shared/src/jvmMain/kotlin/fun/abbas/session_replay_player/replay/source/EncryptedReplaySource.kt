package `fun`.abbas.session_replay_player.replay.source

import `fun`.abbas.session_replay_player.replay.crypto.KeySlotAad
import `fun`.abbas.session_replay_player.replay.crypto.ReplayBase64Url
import `fun`.abbas.session_replay_player.replay.crypto.ReplayEnvelopeCodec
import `fun`.abbas.session_replay_player.replay.crypto.ReplayEnvelopeError
import `fun`.abbas.session_replay_player.replay.crypto.ReplayEnvelopeV1
import `fun`.abbas.session_replay_player.replay.crypto.ReplayKeyWrapper
import `fun`.abbas.session_replay_player.replay.crypto.ReplayPortableKey
import `fun`.abbas.session_replay_player.replay.crypto.ReplaySecret
import `fun`.abbas.session_replay_player.replay.decoder.JsonReplayDecoder
import java.io.File

/**
 * Decrypts a `.replay.enc` / ASRENC01 file to UTF-8 Replay Format v1 JSON.
 * Does not render or decode until [readText] returns authenticated plaintext.
 */
class EncryptedReplaySource(
    private val file: File,
    private val portableKey: ReplayPortableKey,
    private val maxJsonBytes: Long = JsonReplayDecoder.DEFAULT_MAX_FILE_BYTES,
) : ReplaySource {
    private val maxEnvelopeBytes: Long = ReplayEnvelopeV1.maxEnvelopeBytes(maxJsonBytes)

    override fun readText(): String {
        val length = file.length()
        if (length > maxEnvelopeBytes) {
            throw ReplayEnvelopeError.EnvelopeTooLarge(length, maxEnvelopeBytes)
        }
        val bytes = file.readBytes()
        if (bytes.size.toLong() > maxEnvelopeBytes) {
            throw ReplayEnvelopeError.EnvelopeTooLarge(bytes.size.toLong(), maxEnvelopeBytes)
        }
        val parsed = ReplayEnvelopeCodec.parse(bytes, maxEnvelopeBytes).getOrElse { throw it }
        val slot = parsed.header.keySlots.firstOrNull {
            it.type == ReplayEnvelopeV1.PORTABLE_SLOT_TYPE
        } ?: throw ReplayEnvelopeError.NoSupportedKeySlot()

        val pak = portableKey.copyBytes()
        var dek: ByteArray? = null
        var plaintext: ByteArray? = null
        return try {
            val fileId = ReplayBase64Url.decode(parsed.header.fileId)
            val slotNonce = ReplayBase64Url.decode(slot.nonce)
            val wrapped = ReplayBase64Url.decode(slot.wrappedDek)
            val wrapAad = KeySlotAad.dekWrapAad(fileId, slot.id, slot.type)
            dek = ReplayKeyWrapper.unwrapDek(pak, wrapped, slotNonce, wrapAad)

            val contentNonce = ReplayBase64Url.decode(parsed.header.cipher.nonce)
            val contentAad = KeySlotAad.contentAad(parsed.headerUtf8)
            plaintext = ReplayKeyWrapper.decryptContent(
                dek = dek,
                nonce = contentNonce,
                aad = contentAad,
                ciphertextAndTag = parsed.ciphertextAndTag,
            )
            if (plaintext.size.toLong() > maxJsonBytes) {
                throw ReplayEnvelopeError.EnvelopeTooLarge(plaintext.size.toLong(), maxJsonBytes)
            }
            String(plaintext, Charsets.UTF_8)
        } catch (error: ReplayEnvelopeError) {
            throw error
        } catch (_: Exception) {
            throw ReplayEnvelopeError.InvalidKeyOrCorruptEnvelope()
        } finally {
            ReplaySecret.wipe(pak)
            ReplaySecret.wipe(dek)
            ReplaySecret.wipe(plaintext)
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
        val header = `fun`.abbas.session_replay_player.replay.crypto.EnvelopeHeader(
            envelope = ReplayEnvelopeV1.ENVELOPE_ID,
            version = ReplayEnvelopeV1.VERSION,
            fileId = ReplayBase64Url.encode(fileId),
            contentType = ReplayEnvelopeV1.CONTENT_TYPE,
            cipher = `fun`.abbas.session_replay_player.replay.crypto.EnvelopeCipherSpec(
                name = ReplayEnvelopeV1.CIPHER_NAME,
                nonce = ReplayBase64Url.encode(contentNonce),
                tagBytes = ReplayEnvelopeV1.TAG_BYTES,
            ),
            keySlots = listOf(
                `fun`.abbas.session_replay_player.replay.crypto.EnvelopeKeySlot(
                    id = ReplayEnvelopeV1.DEFAULT_PORTABLE_SLOT_ID,
                    type = ReplayEnvelopeV1.PORTABLE_SLOT_TYPE,
                    nonce = ReplayBase64Url.encode(portableNonce),
                    wrappedDek = ReplayBase64Url.encode(wrapped),
                ),
            ),
        )
        val headerUtf8 = ReplayEnvelopeCodec.encodeHeader(header)
        val contentAad = KeySlotAad.contentAad(headerUtf8)
        val cipherAndTag = ReplayKeyWrapper.encryptContent(dek, contentNonce, contentAad, plaintextUtf8)
        return ReplayEnvelopeCodec.encodeEnvelope(headerUtf8, cipherAndTag)
    }
}

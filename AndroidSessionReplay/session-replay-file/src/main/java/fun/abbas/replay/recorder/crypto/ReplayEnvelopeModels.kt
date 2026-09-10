package `fun`.abbas.replay.recorder.crypto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class EnvelopeHeader(
    val envelope: String,
    val version: Int,
    val fileId: String,
    val contentType: String,
    val cipher: EnvelopeCipherSpec,
    val keySlots: List<EnvelopeKeySlot>,
    /**
     * Explicit inner payload format. Absent on legacy ASRENC01 files (treat as JSON v1).
     */
    val payload: EnvelopePayloadSpec? = null,
)

@Serializable
data class EnvelopePayloadSpec(
    /** Wire name: `json` or `protobuf`. */
    val format: String,
    val version: Int,
)

@Serializable
data class EnvelopeCipherSpec(
    val name: String,
    val nonce: String,
    @SerialName("tagBytes")
    val tagBytes: Int,
    /**
     * Present on ASRENC02 only: max plaintext bytes per AEAD chunk.
     * Absent / null on legacy ASRENC01 envelopes.
     */
    val chunkBytes: Int? = null,
)

@Serializable
data class EnvelopeKeySlot(
    val id: String,
    val type: String,
    val nonce: String,
    val wrappedDek: String,
    val keyAlias: String? = null,
)

data class ParsedEnvelope(
    val envelopeVersion: Int = ReplayEnvelopeV1.VERSION,
    val magic: ByteArray = ReplayEnvelopeV1.MAGIC,
    val headerUtf8: ByteArray,
    val header: EnvelopeHeader,
    /** V1: ciphertext||tag. V2: raw chunk stream bytes. */
    val ciphertextAndTag: ByteArray,
) {
    val contentCiphertextSize: Int
        get() = when (envelopeVersion) {
            ReplayEnvelopeV2.VERSION -> ciphertextAndTag.size
            else -> ciphertextAndTag.size - ReplayEnvelopeV1.TAG_BYTES
        }
}

internal object EnvelopeHeaderJson {
    val format: Json = Json {
        ignoreUnknownKeys = false
        encodeDefaults = false
        explicitNulls = false
    }
}

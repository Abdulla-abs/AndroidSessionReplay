package `fun`.abbas.replay.recorder.crypto

import `fun`.abbas.replay.protocol.ReplayPayloadFormat
import java.security.SecureRandom

/**
 * Session material prepared at encrypted start: DEK + sealed header slots + [payloadFormat].
 *
 * [prepare] copies bytes from the provided [ReplayPortableKey] and does **not** destroy it.
 * Encrypted start wraps [acquire][ReplayPortableKeyProvider.acquire] in [withAcquiredPortableKey]
 * so the provider's recording-scoped copy is destroyed after prepare returns.
 */
class PreparedEncryptionSession private constructor(
    val payloadFormat: ReplayPayloadFormat,
    val dek: ReplaySecret,
    val fileId: ByteArray,
    val contentNonce: ByteArray,
    val headerUtf8: ByteArray,
    val localRecoveryAvailable: Boolean,
) : AutoCloseable {
    val envelopeOverheadBytes: Long =
        ReplayEnvelopeV1.envelopeOverheadBytes(headerUtf8.size)

    val contentAad: ByteArray = KeySlotAad.contentAad(headerUtf8)

    override fun close() {
        destroy()
    }

    fun destroy() {
        dek.destroy()
        ReplaySecret.wipe(fileId)
        ReplaySecret.wipe(contentNonce)
        // headerUtf8 is not secret beyond wrapped DEKs already sealed; still wipe for hygiene
        ReplaySecret.wipe(headerUtf8)
        ReplaySecret.wipe(contentAad)
    }

    companion object {
        fun prepare(
            portableKey: ReplayPortableKey,
            enableLocalRecoverySlot: Boolean,
            payloadFormat: ReplayPayloadFormat = ReplayPayloadFormat.JSON_V1,
            random: SecureRandom = SecureRandom(),
            localKeyStore: AndroidLocalKeyStore = AndroidLocalKeyStore(),
        ): Result<PreparedEncryptionSession> {
            val dek = ReplaySecret.random(ReplayEnvelopeV1.DEK_BYTES, random)
            val fileId = ByteArray(ReplayEnvelopeV1.FILE_ID_BYTES).also { random.nextBytes(it) }
            val contentNonce = ByteArray(ReplayEnvelopeV1.NONCE_BYTES).also { random.nextBytes(it) }
            val portableNonce = ByteArray(ReplayEnvelopeV1.NONCE_BYTES).also { random.nextBytes(it) }

            return try {
                val pakBytes = portableKey.copyBytes()
                val dekBytes = dek.copyBytes()
                try {
                    val portableAad = KeySlotAad.dekWrapAad(
                        fileIdRaw = fileId,
                        slotId = ReplayEnvelopeV1.DEFAULT_PORTABLE_SLOT_ID,
                        slotType = ReplayEnvelopeV1.PORTABLE_SLOT_TYPE,
                    )
                    val wrappedPortable = ReplayKeyWrapper.wrapDek(
                        wrappingKey = pakBytes,
                        dek = dekBytes,
                        nonce = portableNonce,
                        aad = portableAad,
                    )
                    val slots = mutableListOf(
                        EnvelopeKeySlot(
                            id = ReplayEnvelopeV1.DEFAULT_PORTABLE_SLOT_ID,
                            type = ReplayEnvelopeV1.PORTABLE_SLOT_TYPE,
                            nonce = ReplayBase64Url.encode(portableNonce),
                            wrappedDek = ReplayBase64Url.encode(wrappedPortable),
                        ),
                    )
                    var localOk = false
                    if (enableLocalRecoverySlot) {
                        val localAad = KeySlotAad.dekWrapAad(
                            fileIdRaw = fileId,
                            slotId = ReplayEnvelopeV1.DEFAULT_LOCAL_SLOT_ID,
                            slotType = ReplayEnvelopeV1.LOCAL_SLOT_TYPE,
                        )
                        val wrapResult = localKeyStore.wrapDek(dekBytes, localAad)
                        if (wrapResult.isSuccess) {
                            val local = wrapResult.getOrThrow()
                            slots += EnvelopeKeySlot(
                                id = ReplayEnvelopeV1.DEFAULT_LOCAL_SLOT_ID,
                                type = ReplayEnvelopeV1.LOCAL_SLOT_TYPE,
                                nonce = ReplayBase64Url.encode(local.nonce),
                                wrappedDek = ReplayBase64Url.encode(local.wrappedDek),
                                keyAlias = ReplayEnvelopeV1.LOCAL_KEY_ALIAS,
                            )
                            localOk = true
                            ReplaySecret.wipe(local.nonce)
                            ReplaySecret.wipe(local.wrappedDek)
                        }
                        ReplaySecret.wipe(localAad)
                    }
                    ReplaySecret.wipe(wrappedPortable)
                    ReplaySecret.wipe(portableAad)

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
                        keySlots = slots,
                        payload = EnvelopePayloadSpec(
                            format = payloadFormat.wireName,
                            version = payloadFormat.wireVersion,
                        ),
                    )
                    val headerUtf8 = ReplayEnvelopeCodec.encodeHeader(header)
                    Result.success(
                        PreparedEncryptionSession(
                            payloadFormat = payloadFormat,
                            dek = dek,
                            fileId = fileId.copyOf(),
                            contentNonce = contentNonce.copyOf(),
                            headerUtf8 = headerUtf8,
                            localRecoveryAvailable = localOk,
                        ),
                    )
                } finally {
                    ReplaySecret.wipe(pakBytes)
                    ReplaySecret.wipe(dekBytes)
                    ReplaySecret.wipe(portableNonce)
                }
            } catch (error: Exception) {
                dek.destroy()
                ReplaySecret.wipe(fileId)
                ReplaySecret.wipe(contentNonce)
                ReplaySecret.wipe(portableNonce)
                Result.failure(
                    when (error) {
                        is EnvelopeError -> error
                        else -> EnvelopeError.EncryptionFailed(cause = error)
                    },
                )
            }
        }

        /** Vector / test helper with fixed material (does not destroy [portableKey]). */
        fun prepareFixed(
            portableKeyBytes: ByteArray,
            dekBytes: ByteArray,
            fileId: ByteArray,
            contentNonce: ByteArray,
            portableNonce: ByteArray,
            localNonce: ByteArray? = null,
            localWrappedDek: ByteArray? = null,
            payloadFormat: ReplayPayloadFormat = ReplayPayloadFormat.JSON_V1,
        ): PreparedEncryptionSession {
            val portableAad = KeySlotAad.dekWrapAad(
                fileIdRaw = fileId,
                slotId = ReplayEnvelopeV1.DEFAULT_PORTABLE_SLOT_ID,
                slotType = ReplayEnvelopeV1.PORTABLE_SLOT_TYPE,
            )
            val wrappedPortable = ReplayKeyWrapper.wrapDek(
                wrappingKey = portableKeyBytes,
                dek = dekBytes,
                nonce = portableNonce,
                aad = portableAad,
            )
            val slots = mutableListOf(
                EnvelopeKeySlot(
                    id = ReplayEnvelopeV1.DEFAULT_PORTABLE_SLOT_ID,
                    type = ReplayEnvelopeV1.PORTABLE_SLOT_TYPE,
                    nonce = ReplayBase64Url.encode(portableNonce),
                    wrappedDek = ReplayBase64Url.encode(wrappedPortable),
                ),
            )
            if (localNonce != null && localWrappedDek != null) {
                slots += EnvelopeKeySlot(
                    id = ReplayEnvelopeV1.DEFAULT_LOCAL_SLOT_ID,
                    type = ReplayEnvelopeV1.LOCAL_SLOT_TYPE,
                    nonce = ReplayBase64Url.encode(localNonce),
                    wrappedDek = ReplayBase64Url.encode(localWrappedDek),
                    keyAlias = ReplayEnvelopeV1.LOCAL_KEY_ALIAS,
                )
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
                keySlots = slots,
                payload = EnvelopePayloadSpec(
                    format = payloadFormat.wireName,
                    version = payloadFormat.wireVersion,
                ),
            )
            return PreparedEncryptionSession(
                payloadFormat = payloadFormat,
                dek = ReplaySecret.wrap(dekBytes),
                fileId = fileId.copyOf(),
                contentNonce = contentNonce.copyOf(),
                headerUtf8 = ReplayEnvelopeCodec.encodeHeader(header),
                localRecoveryAvailable = localNonce != null,
            )
        }
    }
}

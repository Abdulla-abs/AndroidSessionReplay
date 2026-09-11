package `fun`.abbas.replay.recorder.crypto

import `fun`.abbas.replay.protocol.ReplayPayloadFormat
import `fun`.abbas.replay.recorder.api.ReplayPortableKeyMaterial
import java.security.SecureRandom

/**
 * Session material prepared at encrypted start: DEK + sealed header slots + [payloadFormat].
 *
 * Production [prepare] writes **ASRENC02** (chunked AEAD).
 * [prepareFixed] defaults to **ASRENC01** for cross-project fixture vectors.
 *
 * [prepare] copies bytes from the provided [ReplayPortableKeyMaterial] and does **not** destroy it.
 * Encrypted start wraps acquire via [fun.abbas.replay.recorder.api.withAcquiredPortableKey]
 * so the provider's recording-scoped copy is destroyed after prepare returns.
 */
class PreparedEncryptionSession private constructor(
    val payloadFormat: ReplayPayloadFormat,
    val envelopeVersion: Int,
    val dek: ReplaySecret,
    val fileId: ByteArray,
    val contentNonce: ByteArray,
    val headerUtf8: ByteArray,
    val localRecoveryAvailable: Boolean,
) : AutoCloseable {
    val magic: ByteArray
        get() = when (envelopeVersion) {
            ReplayEnvelopeV2.VERSION -> ReplayEnvelopeV2.MAGIC
            else -> ReplayEnvelopeV1.MAGIC
        }

    /**
     * Fixed-size overhead used for quick budgeting.
     * For ASRENC02 prefer [projectedEnvelopeBytes] / [maxPlaintextBytes] — chunk framing
     * grows with plaintext size.
     */
    val envelopeOverheadBytes: Long
        get() = when (envelopeVersion) {
            ReplayEnvelopeV2.VERSION ->
                ReplayEnvelopeV2.PREFIX_BYTES.toLong() + headerUtf8.size.toLong()
            else -> ReplayEnvelopeV1.envelopeOverheadBytes(headerUtf8.size)
        }

    /** V1 single-blob content AAD. Unused for ASRENC02 (per-chunk AAD). */
    val contentAad: ByteArray = KeySlotAad.contentAad(headerUtf8, magic)

    fun projectedEnvelopeBytes(plaintextBytes: Long): Long = when (envelopeVersion) {
        ReplayEnvelopeV2.VERSION ->
            ReplayEnvelopeV2.projectedEnvelopeBytes(headerUtf8.size, plaintextBytes)
        else -> envelopeOverheadBytes + plaintextBytes
    }

    fun maxPlaintextBytes(maxFileBytes: Long): Long = when (envelopeVersion) {
        ReplayEnvelopeV2.VERSION ->
            ReplayEnvelopeV2.maxPlaintextBytes(headerUtf8.size, maxFileBytes)
        else -> (maxFileBytes - envelopeOverheadBytes).coerceAtLeast(0L)
    }

    override fun close() {
        destroy()
    }

    fun destroy() {
        dek.destroy()
        ReplaySecret.wipe(fileId)
        ReplaySecret.wipe(contentNonce)
        ReplaySecret.wipe(headerUtf8)
        ReplaySecret.wipe(contentAad)
    }

    companion object {
        fun prepare(
            portableKey: ReplayPortableKeyMaterial,
            enableLocalRecoverySlot: Boolean,
            payloadFormat: ReplayPayloadFormat = ReplayPayloadFormat.JSON_V1,
            random: SecureRandom = SecureRandom(),
            localKeyStore: AndroidLocalKeyStore = AndroidLocalKeyStore(),
            envelopeVersion: Int = ReplayEnvelopeV2.VERSION,
        ): Result<PreparedEncryptionSession> {
            require(envelopeVersion == ReplayEnvelopeV1.VERSION || envelopeVersion == ReplayEnvelopeV2.VERSION) {
                "unsupported envelopeVersion=$envelopeVersion"
            }
            val magic = if (envelopeVersion == ReplayEnvelopeV2.VERSION) {
                ReplayEnvelopeV2.MAGIC
            } else {
                ReplayEnvelopeV1.MAGIC
            }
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
                        magic = magic,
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
                            magic = magic,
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
                        version = envelopeVersion,
                        fileId = ReplayBase64Url.encode(fileId),
                        contentType = payloadFormat.contentType,
                        cipher = EnvelopeCipherSpec(
                            name = ReplayEnvelopeV1.CIPHER_NAME,
                            nonce = ReplayBase64Url.encode(contentNonce),
                            tagBytes = ReplayEnvelopeV1.TAG_BYTES,
                            chunkBytes = if (envelopeVersion == ReplayEnvelopeV2.VERSION) {
                                ReplayEnvelopeV2.CHUNK_BYTES
                            } else {
                                null
                            },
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
                            envelopeVersion = envelopeVersion,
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
            envelopeVersion: Int = ReplayEnvelopeV1.VERSION,
        ): PreparedEncryptionSession {
            require(envelopeVersion == ReplayEnvelopeV1.VERSION || envelopeVersion == ReplayEnvelopeV2.VERSION)
            val magic = if (envelopeVersion == ReplayEnvelopeV2.VERSION) {
                ReplayEnvelopeV2.MAGIC
            } else {
                ReplayEnvelopeV1.MAGIC
            }
            val portableAad = KeySlotAad.dekWrapAad(
                fileIdRaw = fileId,
                slotId = ReplayEnvelopeV1.DEFAULT_PORTABLE_SLOT_ID,
                slotType = ReplayEnvelopeV1.PORTABLE_SLOT_TYPE,
                magic = magic,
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
                version = envelopeVersion,
                fileId = ReplayBase64Url.encode(fileId),
                contentType = payloadFormat.contentType,
                cipher = EnvelopeCipherSpec(
                    name = ReplayEnvelopeV1.CIPHER_NAME,
                    nonce = ReplayBase64Url.encode(contentNonce),
                    tagBytes = ReplayEnvelopeV1.TAG_BYTES,
                    chunkBytes = if (envelopeVersion == ReplayEnvelopeV2.VERSION) {
                        ReplayEnvelopeV2.CHUNK_BYTES
                    } else {
                        null
                    },
                ),
                keySlots = slots,
                payload = EnvelopePayloadSpec(
                    format = payloadFormat.wireName,
                    version = payloadFormat.wireVersion,
                ),
            )
            return PreparedEncryptionSession(
                payloadFormat = payloadFormat,
                envelopeVersion = envelopeVersion,
                dek = ReplaySecret.wrap(dekBytes),
                fileId = fileId.copyOf(),
                contentNonce = contentNonce.copyOf(),
                headerUtf8 = ReplayEnvelopeCodec.encodeHeader(header),
                localRecoveryAvailable = localNonce != null,
            )
        }
    }
}

package `fun`.abbas.replay.recorder.crypto

import `fun`.abbas.replay.protocol.ReplayPayloadFormat
import `fun`.abbas.replay.recorder.api.RecorderError
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.writer.PendingReplayRecovery
import `fun`.abbas.replay.recorder.writer.ReplayFileIntegrityChecker
import `fun`.abbas.replay.recorder.writer.ReplayWriterValidator
import `fun`.abbas.replay.recorder.writer.model.FullSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import `fun`.abbas.replay.recorder.writer.model.ReplayEvent
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.model.ReplayNode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ReplayPayloadEncryptionUnitTest {
    @Test
    fun jsonEncryptedRoundTrip() {
        roundTrip(ReplayPayloadFormat.JSON_V1)
    }

    @Test
    fun protobufEncryptedRoundTrip() {
        roundTrip(ReplayPayloadFormat.PROTOBUF_V1)
    }

    /**
     * Android Writer + fixed vector material (same as fixtures/encryption/v1/vector.json).
     * Proves ASRENC01 with PROTOBUF_V1 inner payload using the production envelope path.
     */
    @Test
    fun androidWriterFixedVectorProtobufEncryptedRoundTrip() {
        val dir = createTempDir(prefix = "android-wire-pb-enc-")
        try {
            val encrypted = writeAndroidWireEncrypted(
                dir = dir,
                format = ReplayPayloadFormat.PROTOBUF_V1,
                envelopeVersion = ReplayEnvelopeV1.VERSION,
                fileName = "android-wire-protobuf.replay.enc",
            )
            assertTrue(encrypted.exists())
            assertArrayEquals(
                ReplayEnvelopeV1.MAGIC,
                encrypted.readBytes().copyOfRange(0, 8),
            )
            val pak = ReplayPortableKey.fromBytes(FIXED_PAK).getOrThrow()
            try {
                assertTrue(
                    ReplayEnvelopeIntegrityChecker(2L * 1024L * 1024L)
                        .checkWithPortableKey(encrypted, pak)
                        .isSuccess,
                )
                val decrypted = ReplayEnvelopeDecryptor.decryptToBytes(
                    file = encrypted,
                    portableKey = pak,
                    maxFileBytes = 2L * 1024L * 1024L,
                ).getOrThrow()
                try {
                    assertEquals(ReplayPayloadFormat.PROTOBUF_V1, decrypted.format)
                    ReplayPayloadCodecs.forFormat(ReplayPayloadFormat.PROTOBUF_V1)
                        .validate(decrypted.bytes, decrypted.bytes.size.toLong())
                        .getOrThrow()
                } finally {
                    ReplaySecret.wipe(decrypted.bytes)
                }
            } finally {
                pak.destroy()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun androidWriterFixedVectorAsrenc02JsonAndProtobufRoundTrip() {
        val dir = createTempDir(prefix = "android-wire-v2-")
        try {
            for (format in listOf(ReplayPayloadFormat.JSON_V1, ReplayPayloadFormat.PROTOBUF_V1)) {
                val encrypted = writeAndroidWireEncrypted(
                    dir = dir,
                    format = format,
                    envelopeVersion = ReplayEnvelopeV2.VERSION,
                    fileName = "v2-${format.wireName}.replay.enc",
                )
                assertArrayEquals(
                    ReplayEnvelopeV2.MAGIC,
                    encrypted.readBytes().copyOfRange(0, 8),
                )
                val parsed = ReplayEnvelopeCodec
                    .parse(encrypted.readBytes(), 2L * 1024L * 1024L)
                    .getOrThrow()
                assertEquals(ReplayEnvelopeV2.VERSION, parsed.envelopeVersion)
                assertEquals(ReplayEnvelopeV2.CHUNK_BYTES, parsed.header.cipher.chunkBytes)

                val pak = ReplayPortableKey.fromBytes(FIXED_PAK).getOrThrow()
                try {
                    ReplayEnvelopeIntegrityChecker(2L * 1024L * 1024L)
                        .checkWithPortableKey(encrypted, pak)
                        .getOrThrow()
                    val decrypted = ReplayEnvelopeDecryptor.decryptToBytes(
                        file = encrypted,
                        portableKey = pak,
                        maxFileBytes = 2L * 1024L * 1024L,
                    ).getOrThrow()
                    try {
                        assertEquals(format, decrypted.format)
                        ReplayPayloadCodecs.forFormat(format)
                            .validate(decrypted.bytes, decrypted.bytes.size.toLong())
                            .getOrThrow()
                    } finally {
                        ReplaySecret.wipe(decrypted.bytes)
                    }
                } finally {
                    pak.destroy()
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    /**
     * Keeps the committed Android→Desktop protobuf-encrypted fixture in sync.
     * Same pattern as Player `regenerateEncryptionFixtures`.
     */
    @Test
    fun writeCrossProjectAndroidWireProtobufEncFixture() {
        val payload = ProtoReplayPayloadCodec.encode(validDocument()).getOrThrow()
        val dir = createTempDir(prefix = "write-android-wire-pb-enc-")
        try {
            val encrypted = writeAndroidWireEncrypted(
                dir = dir,
                format = ReplayPayloadFormat.PROTOBUF_V1,
                envelopeVersion = ReplayEnvelopeV1.VERSION,
                fileName = "android-wire-protobuf.replay.enc",
                payload = payload,
            )
            val bytes = encrypted.readBytes()
            for (outDir in encryptionFixtureOutDirs(versionDir = "v1")) {
                outDir.mkdirs()
                File(outDir, "android-wire-protobuf.replay.enc").writeBytes(bytes)
            }
        } finally {
            ReplaySecret.wipe(payload)
            dir.deleteRecursively()
        }
    }

    /**
     * Commits Android Writer ASRENC02 fixtures (JSON + Protobuf inner) for Player decodeDocument.
     */
    @Test
    fun writeCrossProjectAndroidWireAsrenc02EncFixtures() {
        val dir = createTempDir(prefix = "write-android-wire-v2-")
        try {
            val specs = listOf(
                ReplayPayloadFormat.JSON_V1 to "android-wire-json.replay.enc",
                ReplayPayloadFormat.PROTOBUF_V1 to "android-wire-protobuf.replay.enc",
            )
            for ((format, fileName) in specs) {
                val encrypted = writeAndroidWireEncrypted(
                    dir = dir,
                    format = format,
                    envelopeVersion = ReplayEnvelopeV2.VERSION,
                    fileName = fileName,
                )
                val bytes = encrypted.readBytes()
                assertArrayEquals(ReplayEnvelopeV2.MAGIC, bytes.copyOfRange(0, 8))
                for (outDir in encryptionFixtureOutDirs(versionDir = "v2")) {
                    outDir.mkdirs()
                    File(outDir, fileName).writeBytes(bytes)
                    File(outDir, "vector.json").writeText(V2_VECTOR_JSON)
                    File(outDir, "README.md").writeText(V2_README)
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun legacyJsonEnvelopeWithoutPayloadFieldStillDecrypts() {
        val document = validDocument()
        val plaintext = JsonReplayPayloadCodec.encode(document).getOrThrow()
        val pakBytes = ByteArray(32) { 11 }
        val dek = ByteArray(32) { 12 }
        val fileId = ByteArray(16) { 13 }
        val contentNonce = ByteArray(12) { 14 }
        val portableNonce = ByteArray(12) { 15 }
        val pak = ReplayPortableKey.fromBytes(pakBytes).getOrThrow()

        val wrapAad = KeySlotAad.dekWrapAad(
            fileId,
            ReplayEnvelopeV1.DEFAULT_PORTABLE_SLOT_ID,
            ReplayEnvelopeV1.PORTABLE_SLOT_TYPE,
        )
        val wrapped = ReplayKeyWrapper.wrapDek(pakBytes, dek, portableNonce, wrapAad)
        val header = EnvelopeHeader(
            envelope = ReplayEnvelopeV1.ENVELOPE_ID,
            version = ReplayEnvelopeV1.VERSION,
            fileId = ReplayBase64Url.encode(fileId),
            contentType = ReplayEnvelopeV1.CONTENT_TYPE_JSON,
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
            payload = null,
        )
        val headerUtf8 = ReplayEnvelopeCodec.encodeHeader(header)
        assertFalse(String(headerUtf8, Charsets.UTF_8).contains("\"payload\""))
        val cipher = ReplayKeyWrapper.encryptContent(
            dek = dek,
            nonce = contentNonce,
            aad = KeySlotAad.contentAad(headerUtf8),
            plaintext = plaintext,
        )
        val dir = createTempDir(prefix = "legacy-json-enc-")
        try {
            val file = File(dir, "legacy.replay.enc")
            file.writeBytes(ReplayEnvelopeCodec.encodePrefixAndHeader(headerUtf8) + cipher)
            val report = ReplayEnvelopeIntegrityChecker(2L * 1024L * 1024L)
                .checkWithPortableKey(file, pak)
                .getOrThrow()
            assertEquals(1, report.fullSnapshotCount)
            val decrypted = ReplayEnvelopeDecryptor.decryptToBytes(file, pak, 2L * 1024L * 1024L)
                .getOrThrow()
            assertEquals(ReplayPayloadFormat.JSON_V1, decrypted.format)
            ReplaySecret.wipe(decrypted.bytes)
        } finally {
            dir.deleteRecursively()
            pak.destroy()
        }
    }

    @Test
    fun protobufEncryptedTamperFails() {
        val dir = createTempDir(prefix = "pb-enc-tamper-")
        val pak = ReplayPortableKey.generate()
        try {
            val file = writeEncrypted(dir, ReplayPayloadFormat.PROTOBUF_V1, pak)
            val bytes = file.readBytes()
            bytes[bytes.lastIndex - 20] = (bytes[bytes.lastIndex - 20].toInt() xor 1).toByte()
            file.writeBytes(bytes)
            val result = ReplayEnvelopeIntegrityChecker(2L * 1024L * 1024L)
                .checkWithPortableKey(file, pak)
            assertTrue(result.exceptionOrNull() is EnvelopeError.InvalidKeyOrCorruptEnvelope)
        } finally {
            dir.deleteRecursively()
            pak.destroy()
        }
    }

    @Test
    fun protobufEncryptedTruncationFails() {
        val dir = createTempDir(prefix = "pb-enc-trunc-")
        val pak = ReplayPortableKey.generate()
        try {
            val file = writeEncrypted(dir, ReplayPayloadFormat.PROTOBUF_V1, pak)
            file.writeBytes(file.readBytes().copyOf(file.length().toInt() / 2))
            val result = ReplayEnvelopeIntegrityChecker(2L * 1024L * 1024L)
                .checkWithPortableKey(file, pak)
            assertTrue(result.isFailure)
        } finally {
            dir.deleteRecursively()
            pak.destroy()
        }
    }

    @Test
    fun unsupportedPayloadFormatRejected() {
        val header = EnvelopeHeader(
            envelope = ReplayEnvelopeV1.ENVELOPE_ID,
            version = ReplayEnvelopeV1.VERSION,
            fileId = ReplayBase64Url.encode(ByteArray(16) { 1 }),
            contentType = ReplayEnvelopeV1.CONTENT_TYPE_JSON,
            cipher = EnvelopeCipherSpec(
                name = ReplayEnvelopeV1.CIPHER_NAME,
                nonce = ReplayBase64Url.encode(ByteArray(12) { 2 }),
                tagBytes = ReplayEnvelopeV1.TAG_BYTES,
            ),
            keySlots = listOf(
                EnvelopeKeySlot(
                    id = "portable-1",
                    type = ReplayEnvelopeV1.PORTABLE_SLOT_TYPE,
                    nonce = ReplayBase64Url.encode(ByteArray(12) { 3 }),
                    wrappedDek = ReplayBase64Url.encode(ByteArray(48) { 4 }),
                ),
            ),
            payload = EnvelopePayloadSpec(format = "cbor", version = 1),
        )
        val result = ReplayEnvelopeCodec.validateHeader(header)
        assertTrue(result.exceptionOrNull() is EnvelopeError.MalformedEnvelope)
    }

    @Test
    fun payloadOverMaxFileBytesRejected() {
        val document = validDocument()
        val payload = ProtoReplayPayloadCodec.encode(document).getOrThrow()
        val pak = ReplayPortableKey.generate()
        val session = PreparedEncryptionSession.prepare(
            portableKey = pak,
            enableLocalRecoverySlot = false,
            payloadFormat = ReplayPayloadFormat.PROTOBUF_V1,
        ).getOrThrow()
        val dir = createTempDir(prefix = "pb-enc-limit-")
        try {
            val output = EncryptedReplayOutput(
                directory = dir,
                fileName = "too-big.replay.enc",
                portableKeyProvider = { error("unused") },
                enableLocalRecoverySlot = false,
            )
            val tinyMax = session.projectedEnvelopeBytes(payload.size.toLong()) - 1L
            val result = ReplayEnvelopeWriter(tinyMax).write(payload, output, session)
            assertTrue(result.isFailure)
        } finally {
            dir.deleteRecursively()
            session.destroy()
            pak.destroy()
        }
    }

    @Test
    fun plaintextStagedDeleteFailureIsIntegrityFailed() {
        val dir = createTempDir(prefix = "stage-delete-")
        try {
            val staged = File(dir, "session.replay${ReplayOutput.PAYLOAD_STAGE_SUFFIX}")
            assertTrue(staged.mkdirs())
            File(staged, "nested").writeText("keep-open")
            val result = PlaintextStagedCleanup.deleteOrFail(staged)
            assertTrue(result.exceptionOrNull() is RecorderError.IntegrityFailed)
            assertTrue(staged.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun payloadStagingIsNotPendingRecovered() {
        val dir = createTempDir(prefix = "payload-stage-recovery-")
        try {
            val staging = File(dir, "session.replay.pb${ReplayOutput.PAYLOAD_STAGE_SUFFIX}")
            staging.writeBytes(
                ProtoReplayPayloadCodec.encode(validDocument()).getOrThrow(),
            )
            // Also leave an interrupted encrypted temp that *is* recoverable with PAK.
            val pak = ReplayPortableKey.generate()
            try {
                val session = PreparedEncryptionSession.prepare(
                    portableKey = pak,
                    enableLocalRecoverySlot = false,
                    payloadFormat = ReplayPayloadFormat.PROTOBUF_V1,
                ).getOrThrow()
                try {
                    val output = EncryptedReplayOutput(
                        directory = dir,
                        fileName = "crash.replay.enc",
                        portableKeyProvider = { error("unused") },
                        enableLocalRecoverySlot = false,
                    )
                    ReplayEnvelopeWriter(2L * 1024L * 1024L)
                        .write(stagedPayload = staging, output = output, session = session)
                        .getOrThrow()
                    assertTrue(output.finalFile.renameTo(output.tempFile))
                } finally {
                    session.destroy()
                }

                val auto = PendingReplayRecovery(
                    checker = ReplayFileIntegrityChecker(2L * 1024L * 1024L),
                    maxFileBytes = 2L * 1024L * 1024L,
                ).recover(dir)
                assertEquals(1, auto.size)
                assertTrue(auto.single() is `fun`.abbas.replay.recorder.writer.PendingReplayResult.NeedsPortableKey)
                assertTrue(staging.exists())

                val recovered = PendingReplayRecovery(
                    checker = ReplayFileIntegrityChecker(2L * 1024L * 1024L),
                    maxFileBytes = 2L * 1024L * 1024L,
                ).recoverEncryptedWithPortableKey(dir, pak)
                assertEquals(1, recovered.size)
                assertTrue(recovered.single() is `fun`.abbas.replay.recorder.writer.PendingReplayResult.Recovered)
                assertTrue(File(dir, "crash.replay.enc").exists())
                assertTrue(staging.exists()) // plaintext staging still ignored by recovery
            } finally {
                pak.destroy()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun streamWriteFromStagedFileRoundTrip() {
        val dir = createTempDir(prefix = "stream-enc-")
        val pak = ReplayPortableKey.generate()
        try {
            val staged = File(dir, "session.replay.pb${ReplayOutput.PAYLOAD_STAGE_SUFFIX}")
            staged.writeBytes(ProtoReplayPayloadCodec.encode(validDocument()).getOrThrow())
            val session = PreparedEncryptionSession.prepare(
                portableKey = pak,
                enableLocalRecoverySlot = false,
                payloadFormat = ReplayPayloadFormat.PROTOBUF_V1,
            ).getOrThrow()
            try {
                val output = EncryptedReplayOutput(
                    directory = dir,
                    fileName = "session.replay.enc",
                    portableKeyProvider = { error("unused") },
                    enableLocalRecoverySlot = false,
                )
                val encrypted = ReplayEnvelopeWriter(2L * 1024L * 1024L)
                    .write(stagedPayload = staged, output = output, session = session)
                    .getOrThrow()
                assertEquals(ReplayPayloadFormat.PROTOBUF_V1, session.payloadFormat)
                assertTrue(encrypted.exists())
                PlaintextStagedCleanup.deleteOrFail(staged).getOrThrow()
                assertFalse(staged.exists())
            } finally {
                session.destroy()
            }
        } finally {
            dir.deleteRecursively()
            pak.destroy()
        }
    }

    @Test
    fun payloadFormatMismatchWithContentTypeRejected() {
        val header = EnvelopeHeader(
            envelope = ReplayEnvelopeV1.ENVELOPE_ID,
            version = ReplayEnvelopeV1.VERSION,
            fileId = ReplayBase64Url.encode(ByteArray(16) { 1 }),
            contentType = ReplayEnvelopeV1.CONTENT_TYPE_JSON,
            cipher = EnvelopeCipherSpec(
                name = ReplayEnvelopeV1.CIPHER_NAME,
                nonce = ReplayBase64Url.encode(ByteArray(12) { 2 }),
                tagBytes = ReplayEnvelopeV1.TAG_BYTES,
            ),
            keySlots = listOf(
                EnvelopeKeySlot(
                    id = "portable-1",
                    type = ReplayEnvelopeV1.PORTABLE_SLOT_TYPE,
                    nonce = ReplayBase64Url.encode(ByteArray(12) { 3 }),
                    wrappedDek = ReplayBase64Url.encode(ByteArray(48) { 4 }),
                ),
            ),
            payload = EnvelopePayloadSpec(format = "protobuf", version = 1),
        )
        val result = ReplayEnvelopeCodec.validateHeader(header)
        assertTrue(result.exceptionOrNull() is EnvelopeError.MalformedEnvelope)
    }

    @Test
    fun unknownPayloadVersionRejected() {
        val header = EnvelopeHeader(
            envelope = ReplayEnvelopeV1.ENVELOPE_ID,
            version = ReplayEnvelopeV1.VERSION,
            fileId = ReplayBase64Url.encode(ByteArray(16) { 1 }),
            contentType = ReplayEnvelopeV1.CONTENT_TYPE_PROTOBUF,
            cipher = EnvelopeCipherSpec(
                name = ReplayEnvelopeV1.CIPHER_NAME,
                nonce = ReplayBase64Url.encode(ByteArray(12) { 2 }),
                tagBytes = ReplayEnvelopeV1.TAG_BYTES,
            ),
            keySlots = listOf(
                EnvelopeKeySlot(
                    id = "portable-1",
                    type = ReplayEnvelopeV1.PORTABLE_SLOT_TYPE,
                    nonce = ReplayBase64Url.encode(ByteArray(12) { 3 }),
                    wrappedDek = ReplayBase64Url.encode(ByteArray(48) { 4 }),
                ),
            ),
            payload = EnvelopePayloadSpec(format = "protobuf", version = 99),
        )
        val result = ReplayEnvelopeCodec.validateHeader(header)
        assertTrue(result.exceptionOrNull() is EnvelopeError.MalformedEnvelope)
    }

    private fun roundTrip(format: ReplayPayloadFormat) {
        val dir = createTempDir(prefix = "payload-enc-$format-")
        val pak = ReplayPortableKey.generate()
        try {
            val file = writeEncrypted(dir, format, pak)
            val header = ReplayEnvelopeCodec.parse(file.readBytes(), 2L * 1024L * 1024L)
                .getOrThrow()
                .header
            assertEquals(format.contentType, header.contentType)
            assertEquals(format.wireName, header.payload!!.format)
            assertEquals(format.wireVersion, header.payload!!.version)

            val report = ReplayEnvelopeIntegrityChecker(2L * 1024L * 1024L)
                .checkWithPortableKey(file, pak)
                .getOrThrow()
            assertEquals(1, report.fullSnapshotCount)
            assertTrue(report.eventCount >= 1)

            val decrypted = ReplayEnvelopeDecryptor.decryptToBytes(file, pak, 2L * 1024L * 1024L)
                .getOrThrow()
            assertEquals(format, decrypted.format)
            ReplayPayloadCodecs.forFormat(format).validate(decrypted.bytes, decrypted.bytes.size.toLong())
                .getOrThrow()
            ReplaySecret.wipe(decrypted.bytes)
        } finally {
            dir.deleteRecursively()
            pak.destroy()
        }
    }

    private fun writeEncrypted(
        dir: File,
        format: ReplayPayloadFormat,
        pak: ReplayPortableKey,
    ): File {
        val document = validDocument()
        val payload = ReplayPayloadCodecs.forFormat(format).encode(document).getOrThrow()
        val session = PreparedEncryptionSession.prepare(
            portableKey = pak,
            enableLocalRecoverySlot = false,
            payloadFormat = format,
        ).getOrThrow()
        return try {
            val output = EncryptedReplayOutput(
                directory = dir,
                fileName = "session.replay.enc",
                portableKeyProvider = { error("unused") },
                enableLocalRecoverySlot = false,
            )
            ReplayEnvelopeWriter(2L * 1024L * 1024L)
                .write(payload, output, session)
                .getOrThrow()
        } finally {
            session.destroy()
        }
    }

    private fun writeAndroidWireEncrypted(
        dir: File,
        format: ReplayPayloadFormat,
        envelopeVersion: Int,
        fileName: String,
        payload: ByteArray = ReplayPayloadCodecs.forFormat(format).encode(validDocument()).getOrThrow(),
    ): File {
        val session = PreparedEncryptionSession.prepareFixed(
            portableKeyBytes = FIXED_PAK,
            dekBytes = FIXED_DEK,
            fileId = FIXED_FILE_ID,
            contentNonce = FIXED_CONTENT_NONCE,
            portableNonce = FIXED_PORTABLE_NONCE,
            payloadFormat = format,
            envelopeVersion = envelopeVersion,
        )
        return try {
            val output = EncryptedReplayOutput(
                directory = dir,
                fileName = fileName,
                portableKeyProvider = { error("unused") },
                enableLocalRecoverySlot = false,
            )
            ReplayEnvelopeWriter(2L * 1024L * 1024L)
                .write(payload, output, session)
                .getOrThrow()
        } finally {
            session.destroy()
        }
    }

    private fun encryptionFixtureOutDirs(versionDir: String): List<File> =
        listOf(
            File("../../fixtures/encryption/$versionDir").canonicalFile,
            File("../../../fixtures/encryption/$versionDir").canonicalFile,
            File("../../SessionReplayPlayer/shared/src/commonTest/resources/fixtures/encryption/$versionDir")
                .canonicalFile,
            File("../../SessionReplayPlayer/shared/src/jvmTest/resources/fixtures/encryption/$versionDir")
                .canonicalFile,
        ).filter { it.exists() || it.parentFile?.exists() == true }

    companion object {
        // TEST ONLY — same material as fixtures/encryption/v1/vector.json
        private val FIXED_PAK = ByteArray(32) { (it + 1).toByte() }
        private val FIXED_DEK = ByteArray(32) { (it + 2).toByte() }
        private val FIXED_FILE_ID = ByteArray(16) { (it + 3).toByte() }
        private val FIXED_CONTENT_NONCE = ByteArray(12) { (it + 4).toByte() }
        private val FIXED_PORTABLE_NONCE = ByteArray(12) { (it + 5).toByte() }

        private val V2_VECTOR_JSON = """
            {
              "notice": "TEST ONLY — do not reuse these keys for production recordings",
              "envelope": "ASRENC02",
              "pakBase64Url": "AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA",
              "dekBase64Url": "AgMEBQYHCAkKCwwNDg8QERITFBUWFxgZGhscHR4fICE",
              "fileIdBase64Url": "AwQFBgcICQoLDA0ODxAREg",
              "contentNonceBase64Url": "BAUGBwgJCgsMDQ4P",
              "portableNonceBase64Url": "BQYHCAkKCwwNDg8Q",
              "chunkBytes": 65536,
              "comment": "Same fixed material as encryption/v1/vector.json; V2 domain-separates DEK-wrap AAD with ASRENC02 magic and uses per-chunk content AAD."
            }
        """.trimIndent() + "\n"

        private val V2_README = """
            # Encryption fixtures v2 (TEST ONLY)

            These vectors prove Android Writer and JVM Player share the same **ASRENC02** chunked AEAD layout
            (nonce derivation, per-chunk AAD, key-slot AAD with `ASRENC02` magic).

            **WARNING:** Keys in `vector.json` are for automated tests only. Never reuse them for real recordings.

            ## Files

            | File | Purpose |
            |------|---------|
            | `vector.json` | Fixed PAK/DEK/nonces (Base64URL) — TEST ONLY (same bytes as v1, V2 AAD domain) |
            | `android-wire-json.replay.enc` | **Android Writer** ASRENC02 + JSON Format v1 inner |
            | `android-wire-protobuf.replay.enc` | **Android Writer** ASRENC02 + ASRP Protobuf v1 inner |

            Refresh via Android `:session-replay-file:testDebugUnitTest` —
            `writeCrossProjectAndroidWireAsrenc02EncFixtures`.

            Desktop opens them via `CrossProjectFixtureRunnerEncryptionTest.androidWireAsrenc02*`.
        """.trimIndent() + "\n"
    }

    private fun validDocument(): ReplayDocument = ReplayDocument(
        format = ReplayWriterValidator.FORMAT,
        version = ReplayWriterValidator.VERSION,
        header = ReplayHeader(
            createdAtMs = 1L,
            screenWidthPx = 1080,
            screenHeightPx = 2400,
            density = 2.0,
            orientation = "portrait",
            recorderVersion = "0.1.2",
        ),
        frames = listOf(
            FullSnapshotFrame(
                timestampMs = 0L,
                screenId = "home",
                nodes = listOf(
                    ReplayNode(
                        id = 1L,
                        type = "container",
                        left = 0.0,
                        top = 0.0,
                        right = 10.0,
                        bottom = 10.0,
                        visibility = "visible",
                        alpha = 1.0,
                    ),
                ),
            ),
        ),
        events = listOf(
            ReplayEvent(type = "recordingStopped", timestampMs = 10L),
        ),
        resources = emptyList(),
    )
}

package `fun`.abbas.replay.recorder.crypto

import `fun`.abbas.replay.protocol.ReplayPayloadFormat
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.writer.PendingReplayRecovery
import `fun`.abbas.replay.recorder.writer.PendingReplayResult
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
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer

class StreamingReplayEnvelopeIntegrityCheckerTest {
    @Test
    fun jsonEncryptedStreamCheckSucceeds() {
        roundTripStreamCheck(ReplayPayloadFormat.JSON_V1)
    }

    @Test
    fun protobufEncryptedStreamCheckSucceeds() {
        roundTripStreamCheck(ReplayPayloadFormat.PROTOBUF_V1)
    }

    @Test
    fun checkWithDekMatchesPortableKey() {
        val dir = createTempDir(prefix = "stream-enc-dek-")
        val pak = ReplayPortableKey.generate()
        try {
            val session = PreparedEncryptionSession.prepare(
                portableKey = pak,
                enableLocalRecoverySlot = false,
                payloadFormat = ReplayPayloadFormat.PROTOBUF_V1,
            ).getOrThrow()
            try {
                val file = writeEncrypted(dir, ReplayPayloadFormat.PROTOBUF_V1, pak, session)
                val dek = session.dek.copyBytes()
                try {
                    val viaDek = StreamingReplayEnvelopeIntegrityChecker(MAX_BYTES)
                        .checkWithDek(file, dek)
                        .getOrThrow()
                    val viaPak = StreamingReplayEnvelopeIntegrityChecker(MAX_BYTES)
                        .checkWithPortableKey(file, pak)
                        .getOrThrow()
                    assertEquals(viaDek.frameCount, viaPak.frameCount)
                    assertEquals(viaDek.eventCount, viaPak.eventCount)
                    assertEquals(viaDek.fullSnapshotCount, viaPak.fullSnapshotCount)
                    assertEquals(viaDek.fileBytes, viaPak.fileBytes)
                    assertEquals(viaDek.fileSha256, viaPak.fileSha256)
                } finally {
                    ReplaySecret.wipe(dek)
                }
            } finally {
                session.destroy()
            }
        } finally {
            dir.deleteRecursively()
            pak.destroy()
        }
    }

    @Test
    fun tamperedHeaderFailsAuthentication() {
        val dir = createTempDir(prefix = "stream-enc-hdr-")
        val pak = ReplayPortableKey.generate()
        try {
            val file = writeEncrypted(dir, ReplayPayloadFormat.JSON_V1, pak)
            val bytes = file.readBytes()
            // Flip a byte inside header JSON (after 12-byte prefix).
            val flipAt = ReplayEnvelopeV1.PREFIX_BYTES + 8
            bytes[flipAt] = (bytes[flipAt].toInt() xor 0x01).toByte()
            file.writeBytes(bytes)
            val result = StreamingReplayEnvelopeIntegrityChecker(MAX_BYTES)
                .checkWithPortableKey(file, pak)
            assertTrue(
                "expected auth failure, got ${result.exceptionOrNull()}",
                result.exceptionOrNull() is EnvelopeError.InvalidKeyOrCorruptEnvelope ||
                    result.exceptionOrNull() is EnvelopeError.MalformedEnvelope,
            )
        } finally {
            dir.deleteRecursively()
            pak.destroy()
        }
    }

    @Test
    fun tamperedCiphertextMidFailsAuthentication() {
        assertAuthFailureOnTamper { bytes ->
            // Small envelopes often have midpoint inside the header JSON; flipping there
            // can yield MalformedEnvelope instead of AEAD failure. Pin the flip to the
            // first chunk ciphertext (after prefix + header + 8-byte chunk frame).
            val headerLen = ByteBuffer.wrap(bytes, 8, 4).int
            val bodyStart = ReplayEnvelopeV1.PREFIX_BYTES + headerLen
            val flipAt = (bodyStart + ReplayEnvelopeV2.CHUNK_FRAME_BYTES + 4)
                .coerceAtMost(bytes.lastIndex - 1)
            assertTrue(
                "envelope too small to tamper ciphertext (size=${bytes.size}, bodyStart=$bodyStart)",
                flipAt >= bodyStart + ReplayEnvelopeV2.CHUNK_FRAME_BYTES,
            )
            bytes[flipAt] = (bytes[flipAt].toInt() xor 0x01).toByte()
        }
    }

    @Test
    fun tamperedGcmTagFailsAuthentication() {
        assertAuthFailureOnTamper { bytes ->
            bytes[bytes.lastIndex] = (bytes[bytes.lastIndex].toInt() xor 0x01).toByte()
        }
    }

    @Test
    fun truncatedAtPrefixFails() {
        assertTruncationFails(cutTo = 6)
    }

    @Test
    fun truncatedInHeaderFails() {
        val dir = createTempDir(prefix = "stream-enc-trunc-hdr-")
        val pak = ReplayPortableKey.generate()
        try {
            val file = writeEncrypted(dir, ReplayPayloadFormat.PROTOBUF_V1, pak)
            val bytes = file.readBytes()
            val headerLen = ByteBuffer.wrap(bytes, 8, 4).int
            val cut = ReplayEnvelopeV1.PREFIX_BYTES + headerLen / 2
            file.writeBytes(bytes.copyOf(cut))
            val result = StreamingReplayEnvelopeIntegrityChecker(MAX_BYTES)
                .checkWithPortableKey(file, pak)
            assertTrue(result.isFailure)
        } finally {
            dir.deleteRecursively()
            pak.destroy()
        }
    }

    @Test
    fun truncatedInCiphertextFails() {
        assertTruncationFails(fraction = 0.6)
    }

    @Test
    fun truncatedTagFails() {
        val dir = createTempDir(prefix = "stream-enc-trunc-tag-")
        val pak = ReplayPortableKey.generate()
        try {
            val file = writeEncrypted(dir, ReplayPayloadFormat.JSON_V1, pak)
            val bytes = file.readBytes()
            file.writeBytes(bytes.copyOf(bytes.size - 4))
            val result = StreamingReplayEnvelopeIntegrityChecker(MAX_BYTES)
                .checkWithPortableKey(file, pak)
            assertTrue(result.isFailure)
            assertTrue(
                result.exceptionOrNull() is EnvelopeError.InvalidKeyOrCorruptEnvelope ||
                    result.exceptionOrNull() is EnvelopeError.MalformedEnvelope,
            )
        } finally {
            dir.deleteRecursively()
            pak.destroy()
        }
    }

    @Test
    fun validGcmButCorruptJsonPayloadIsEncryptedIntegrityFailed() {
        val dir = createTempDir(prefix = "stream-enc-bad-json-")
        val pak = ReplayPortableKey.generate()
        try {
            val badJson = """{"format":"android-session-replay","version":1}""".toByteArray()
            val file = writeRawEncrypted(dir, ReplayPayloadFormat.JSON_V1, pak, badJson)
            val result = StreamingReplayEnvelopeIntegrityChecker(MAX_BYTES)
                .checkWithPortableKey(file, pak)
            assertTrue(result.exceptionOrNull() is EnvelopeError.EncryptedIntegrityFailed)
        } finally {
            dir.deleteRecursively()
            pak.destroy()
        }
    }

    @Test
    fun validGcmButCorruptProtobufPayloadIsEncryptedIntegrityFailed() {
        val dir = createTempDir(prefix = "stream-enc-bad-pb-")
        val pak = ReplayPortableKey.generate()
        try {
            val badPb = byteArrayOf(0x41, 0x53, 0x52, 0x50, 0x00, 0x01, 0x02, 0x03)
            val file = writeRawEncrypted(dir, ReplayPayloadFormat.PROTOBUF_V1, pak, badPb)
            val result = StreamingReplayEnvelopeIntegrityChecker(MAX_BYTES)
                .checkWithPortableKey(file, pak)
            assertTrue(result.exceptionOrNull() is EnvelopeError.EncryptedIntegrityFailed)
        } finally {
            dir.deleteRecursively()
            pak.destroy()
        }
    }

    @Test
    fun envelopeExceedingMaxFileBytesFailsEarly() {
        val dir = createTempDir(prefix = "stream-enc-too-big-")
        val pak = ReplayPortableKey.generate()
        try {
            val file = writeEncrypted(dir, ReplayPayloadFormat.JSON_V1, pak)
            val tinyMax = file.length() - 1
            val result = StreamingReplayEnvelopeIntegrityChecker(tinyMax)
                .checkWithPortableKey(file, pak)
            assertTrue(result.exceptionOrNull() is EnvelopeError.EnvelopeTooLarge)
        } finally {
            dir.deleteRecursively()
            pak.destroy()
        }
    }

    @Test
    fun readHeaderDoesNotBufferCiphertext() {
        val dir = createTempDir(prefix = "stream-enc-hdr-only-")
        val pak = ReplayPortableKey.generate()
        try {
            val file = writeEncrypted(dir, ReplayPayloadFormat.JSON_V1, pak)
            val bytes = file.readBytes()
            val header = ReplayEnvelopeCodec
                .readHeader(ByteArrayInputStream(bytes), bytes.size.toLong(), MAX_BYTES)
                .getOrThrow()
            assertTrue(header.bodyBytes >= ReplayEnvelopeV2.CHUNK_FRAME_BYTES + 1 + ReplayEnvelopeV2.TAG_BYTES)
            assertEquals(
                bytes.size.toLong() - ReplayEnvelopeV1.PREFIX_BYTES - header.headerUtf8.size,
                header.bodyBytes,
            )
        } finally {
            dir.deleteRecursively()
            pak.destroy()
        }
    }

    @Test
    fun publicCheckerDelegatesToStreaming() {
        val dir = createTempDir(prefix = "stream-enc-delegate-")
        val pak = ReplayPortableKey.generate()
        try {
            val file = writeEncrypted(dir, ReplayPayloadFormat.PROTOBUF_V1, pak)
            val report = ReplayEnvelopeIntegrityChecker(MAX_BYTES)
                .checkWithPortableKey(file, pak)
                .getOrThrow()
            assertEquals(1, report.fullSnapshotCount)
        } finally {
            dir.deleteRecursively()
            pak.destroy()
        }
    }

    @Test
    fun finalizeFailureRetainsEncryptedTempAndPayloadStaging() {
        val dir = createTempDir(prefix = "stream-enc-finalize-")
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
                // Tiny budget forces integrity/limit failure after or during write path.
                val tinyMax = session.projectedEnvelopeBytes(staged.length()) - 1
                val result = ReplayEnvelopeWriter(tinyMax).write(
                    stagedPayload = staged,
                    output = output,
                    session = session,
                )
                assertTrue(result.isFailure)
                assertTrue(staged.exists())
                assertFalse(output.finalFile.exists())
            } finally {
                session.destroy()
            }
        } finally {
            dir.deleteRecursively()
            pak.destroy()
        }
    }

    @Test
    fun encryptedPendingRecoveryWithStreamingChecker() {
        val dir = createTempDir(prefix = "stream-enc-recovery-")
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
                    fileName = "crash.replay.enc",
                    portableKeyProvider = { error("unused") },
                    enableLocalRecoverySlot = false,
                )
                ReplayEnvelopeWriter(MAX_BYTES)
                    .write(stagedPayload = staged, output = output, session = session)
                    .getOrThrow()
                assertTrue(output.finalFile.renameTo(output.tempFile))
            } finally {
                session.destroy()
            }

            val recovered = PendingReplayRecovery(
                checker = ReplayFileIntegrityChecker(MAX_BYTES),
                maxFileBytes = MAX_BYTES,
            ).recoverEncryptedWithPortableKey(dir, pak)
            assertEquals(1, recovered.size)
            assertTrue(recovered.single() is PendingReplayResult.Recovered)
            assertTrue(File(dir, "crash.replay.enc").exists())
            assertTrue(staged.exists())
            PlaintextStagedCleanup.deleteOrFail(staged).getOrThrow()
            assertFalse(staged.exists())
        } finally {
            dir.deleteRecursively()
            pak.destroy()
        }
    }

    @Test
    fun defaultWriteUsesAsrenc02Magic() {
        val dir = createTempDir(prefix = "stream-enc-magic-")
        val pak = ReplayPortableKey.generate()
        try {
            val file = writeEncrypted(dir, ReplayPayloadFormat.JSON_V1, pak)
            assertArrayEquals(ReplayEnvelopeV2.MAGIC, file.readBytes().copyOfRange(0, 8))
            val header = ReplayEnvelopeCodec.parse(file.readBytes(), MAX_BYTES).getOrThrow()
            assertEquals(ReplayEnvelopeV2.VERSION, header.envelopeVersion)
            assertEquals(ReplayEnvelopeV2.CHUNK_BYTES, header.header.cipher.chunkBytes)
        } finally {
            dir.deleteRecursively()
            pak.destroy()
        }
    }

    @Test
    fun legacyAsrenc01StillValidates() {
        val dir = createTempDir(prefix = "stream-enc-v1-")
        val pak = ReplayPortableKey.generate()
        try {
            val session = PreparedEncryptionSession.prepare(
                portableKey = pak,
                enableLocalRecoverySlot = false,
                payloadFormat = ReplayPayloadFormat.PROTOBUF_V1,
                envelopeVersion = ReplayEnvelopeV1.VERSION,
            ).getOrThrow()
            try {
                val file = writeEncrypted(dir, ReplayPayloadFormat.PROTOBUF_V1, pak, session)
                assertArrayEquals(ReplayEnvelopeV1.MAGIC, file.readBytes().copyOfRange(0, 8))
                StreamingReplayEnvelopeIntegrityChecker(MAX_BYTES)
                    .checkWithPortableKey(file, pak)
                    .getOrThrow()
            } finally {
                session.destroy()
            }
        } finally {
            dir.deleteRecursively()
            pak.destroy()
        }
    }

    private fun roundTripStreamCheck(format: ReplayPayloadFormat) {
        val dir = createTempDir(prefix = "stream-enc-ok-$format-")
        val pak = ReplayPortableKey.generate()
        try {
            val file = writeEncrypted(dir, format, pak)
            val report = StreamingReplayEnvelopeIntegrityChecker(MAX_BYTES)
                .checkWithPortableKey(file, pak)
                .getOrThrow()
            assertEquals(1, report.fullSnapshotCount)
            assertTrue(report.eventCount >= 1)
            assertEquals(file.length(), report.fileBytes)
            assertEquals(64, report.fileSha256.length)
        } finally {
            dir.deleteRecursively()
            pak.destroy()
        }
    }

    private fun assertAuthFailureOnTamper(mutate: (ByteArray) -> Unit) {
        val dir = createTempDir(prefix = "stream-enc-tamper-")
        val pak = ReplayPortableKey.generate()
        try {
            val file = writeEncrypted(dir, ReplayPayloadFormat.PROTOBUF_V1, pak)
            val bytes = file.readBytes()
            mutate(bytes)
            file.writeBytes(bytes)
            val result = StreamingReplayEnvelopeIntegrityChecker(MAX_BYTES)
                .checkWithPortableKey(file, pak)
            assertTrue(
                "expected InvalidKeyOrCorruptEnvelope, got ${result.exceptionOrNull()}",
                result.exceptionOrNull() is EnvelopeError.InvalidKeyOrCorruptEnvelope,
            )
        } finally {
            dir.deleteRecursively()
            pak.destroy()
        }
    }

    private fun assertTruncationFails(cutTo: Int? = null, fraction: Double? = null) {
        val dir = createTempDir(prefix = "stream-enc-trunc-")
        val pak = ReplayPortableKey.generate()
        try {
            val file = writeEncrypted(dir, ReplayPayloadFormat.JSON_V1, pak)
            val bytes = file.readBytes()
            val size = when {
                cutTo != null -> cutTo
                fraction != null -> (bytes.size * fraction).toInt().coerceAtLeast(1)
                else -> error("cutTo or fraction required")
            }
            file.writeBytes(bytes.copyOf(size.coerceAtMost(bytes.size)))
            val result = StreamingReplayEnvelopeIntegrityChecker(MAX_BYTES)
                .checkWithPortableKey(file, pak)
            assertTrue(result.isFailure)
        } finally {
            dir.deleteRecursively()
            pak.destroy()
        }
    }

    private fun writeEncrypted(
        dir: File,
        format: ReplayPayloadFormat,
        pak: ReplayPortableKey,
        session: PreparedEncryptionSession? = null,
    ): File {
        val owned = session == null
        val prepared = session ?: PreparedEncryptionSession.prepare(
            portableKey = pak,
            enableLocalRecoverySlot = false,
            payloadFormat = format,
        ).getOrThrow()
        return try {
            val payload = ReplayPayloadCodecs.forFormat(format).encode(validDocument()).getOrThrow()
            val output = EncryptedReplayOutput(
                directory = dir,
                fileName = "session.replay.enc",
                portableKeyProvider = { error("unused") },
                enableLocalRecoverySlot = false,
            )
            ReplayEnvelopeWriter(MAX_BYTES).write(payload, output, prepared).getOrThrow()
        } finally {
            if (owned) prepared.destroy()
        }
    }

    private fun writeRawEncrypted(
        dir: File,
        format: ReplayPayloadFormat,
        pak: ReplayPortableKey,
        plaintext: ByteArray,
    ): File {
        val session = PreparedEncryptionSession.prepare(
            portableKey = pak,
            enableLocalRecoverySlot = false,
            payloadFormat = format,
            envelopeVersion = ReplayEnvelopeV2.VERSION,
        ).getOrThrow()
        return try {
            val output = EncryptedReplayOutput(
                directory = dir,
                fileName = "raw.replay.enc",
                portableKeyProvider = { error("unused") },
                enableLocalRecoverySlot = false,
            )
            val dek = session.dek.copyBytes()
            try {
                val file = output.finalFile
                file.outputStream().use { out ->
                    ReplayEnvelopeCodec.writePrefixAndHeader(out, session.headerUtf8, session.magic)
                    var offset = 0
                    var sequence = 0L
                    while (offset < plaintext.size) {
                        val count = minOf(ReplayEnvelopeV2.CHUNK_BYTES, plaintext.size - offset)
                        val slice = plaintext.copyOfRange(offset, offset + count)
                        ReplayEnvelopeV2Crypto.writeChunk(
                            out = out,
                            plaintext = slice,
                            count = count,
                            baseNonce = session.contentNonce,
                            headerUtf8 = session.headerUtf8,
                            sequence = sequence++,
                            dek = dek,
                        )
                        offset += count
                    }
                }
                file
            } finally {
                ReplaySecret.wipe(dek)
            }
        } finally {
            session.destroy()
        }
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

    companion object {
        private const val MAX_BYTES = 2L * 1024L * 1024L
    }
}

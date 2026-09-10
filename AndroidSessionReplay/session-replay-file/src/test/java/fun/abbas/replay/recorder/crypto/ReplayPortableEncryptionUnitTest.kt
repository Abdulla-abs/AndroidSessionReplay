package `fun`.abbas.replay.recorder.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import `fun`.abbas.replay.recorder.writer.AtomicFileMoves
import java.io.File

class ReplayPortableEncryptionUnitTest {
    @Test
    fun portableKeyRoundTripAndDestroy() {
        val key = ReplayPortableKey.generate()
        val encoded = key.encodeBase64Url()
        assertEquals(43, encoded.length)
        key.destroy()
        assertTrue(key.isDestroyed())

        val restored = ReplayPortableKey.decodeBase64Url(encoded).getOrThrow()
        assertEquals(encoded, restored.encodeBase64Url())
        restored.destroy()
    }

    @Test
    fun slotAadIsLengthPrefixedNotJson() {
        val fileId = ByteArray(16) { it.toByte() }
        val aad = KeySlotAad.dekWrapAad(fileId, "portable-1", ReplayEnvelopeV1.PORTABLE_SLOT_TYPE)
        assertTrue(aad.copyOfRange(0, 8).contentEquals(ReplayEnvelopeV1.MAGIC))
        // magic + uint16(16) + fileId
        assertEquals(16, ((aad[8].toInt() and 0xFF) shl 8) or (aad[9].toInt() and 0xFF))
    }

    @Test
    fun wrapUnwrapAndWrongKeyFailsUniformly() {
        val pak = ByteArray(32) { 1 }
        val wrong = ByteArray(32) { 2 }
        val dek = ByteArray(32) { 3 }
        val nonce = ByteArray(12) { 4 }
        val aad = KeySlotAad.dekWrapAad(ByteArray(16) { 5 }, "portable-1", ReplayEnvelopeV1.PORTABLE_SLOT_TYPE)
        val wrapped = ReplayKeyWrapper.wrapDek(pak, dek, nonce, aad)
        assertEquals(48, wrapped.size)
        assertArrayEquals(dek, ReplayKeyWrapper.unwrapDek(pak, wrapped, nonce, aad))
        try {
            ReplayKeyWrapper.unwrapDek(wrong, wrapped, nonce, aad)
            throw AssertionError("expected failure")
        } catch (error: EnvelopeError.InvalidKeyOrCorruptEnvelope) {
            // expected
        }
    }

    @Test
    fun envelopeEncryptDecryptRoundTripWithoutLocalSlot() {
        val plaintext = MINI_REPLAY.toByteArray(Charsets.UTF_8)
        val pak = ReplayPortableKey.generate()
        val session = PreparedEncryptionSession.prepare(
            portableKey = pak,
            enableLocalRecoverySlot = false,
            envelopeVersion = ReplayEnvelopeV1.VERSION,
        ).getOrThrow()
        assertFalse(session.localRecoveryAvailable)

        val dir = createTempDir(prefix = "replay-enc-")
        try {
            val output = EncryptedReplayOutput(
                directory = dir,
                fileName = "session.replay.enc",
                portableKeyProvider = ReplayPortableKeyProvider {
                    error("should not re-acquire")
                },
                enableLocalRecoverySlot = false,
            )
            // Re-create session because prepare destroyed the first PAK; use fixed material via writer path:
            val pak2 = ReplayPortableKey.generate()
            val encoded = pak2.encodeBase64Url()
            val session2 = PreparedEncryptionSession.prepare(
                portableKey = pak2,
                enableLocalRecoverySlot = false,
                envelopeVersion = ReplayEnvelopeV1.VERSION,
            ).getOrThrow()

            // Write via low-level encrypt to avoid ReplayDocument dependency complexity in this test:
            val dek = session2.dek.copyBytes()
            val cipher = ReplayKeyWrapper.encryptContent(
                dek = dek,
                nonce = session2.contentNonce,
                aad = session2.contentAad,
                plaintext = plaintext,
            )
            val fileBytes = ByteArray(ReplayEnvelopeV1.PREFIX_BYTES + session2.headerUtf8.size + cipher.size)
            System.arraycopy(ReplayEnvelopeV1.MAGIC, 0, fileBytes, 0, 8)
            fileBytes[8] = ((session2.headerUtf8.size ushr 24) and 0xFF).toByte()
            fileBytes[9] = ((session2.headerUtf8.size ushr 16) and 0xFF).toByte()
            fileBytes[10] = ((session2.headerUtf8.size ushr 8) and 0xFF).toByte()
            fileBytes[11] = (session2.headerUtf8.size and 0xFF).toByte()
            System.arraycopy(session2.headerUtf8, 0, fileBytes, 12, session2.headerUtf8.size)
            System.arraycopy(cipher, 0, fileBytes, 12 + session2.headerUtf8.size, cipher.size)

            val encFile = File(dir, "roundtrip.replay.enc")
            encFile.writeBytes(fileBytes)
            // Envelope header is plaintext; ensure Replay JSON body is not.
            assertFalse(String(fileBytes, Charsets.ISO_8859_1).contains("\"screenWidthPx\":100"))

            val unlock = ReplayPortableKey.decodeBase64Url(encoded).getOrThrow()
            val decrypted = ReplayEnvelopeDecryptor.decryptToUtf8(
                file = encFile,
                portableKey = unlock,
                maxFileBytes = 1024 * 1024,
            ).getOrThrow()
            assertEquals(MINI_REPLAY, decrypted)

            ReplaySecret.wipe(dek)
            session.destroy()
            session2.destroy()
            unlock.destroy()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun tamperedCiphertextFailsAuth() {
        val pakBytes = ByteArray(32) { 9 }
        val dek = ByteArray(32) { 8 }
        val fileId = ByteArray(16) { 7 }
        val contentNonce = ByteArray(12) { 6 }
        val portableNonce = ByteArray(12) { 5 }
        val pak = ReplayPortableKey.fromBytes(pakBytes).getOrThrow()
        val session = PreparedEncryptionSession.prepareFixed(
            portableKeyBytes = pakBytes,
            dekBytes = dek,
            fileId = fileId,
            contentNonce = contentNonce,
            portableNonce = portableNonce,
        )
        val plaintext = MINI_REPLAY.toByteArray(Charsets.UTF_8)
        val cipher = ReplayKeyWrapper.encryptContent(
            dek = dek,
            nonce = contentNonce,
            aad = session.contentAad,
            plaintext = plaintext,
        )
        val prefix = ReplayEnvelopeCodec.encodePrefixAndHeader(session.headerUtf8)
        val bytes = prefix + cipher
        val flipAt = bytes.size - ReplayEnvelopeV1.TAG_BYTES - 1
        bytes[flipAt] = (bytes[flipAt].toInt() xor 0x01).toByte()

        val dir = createTempDir()
        try {
            val file = File(dir, "tampered.replay.enc")
            file.writeBytes(bytes)
            val result = ReplayEnvelopeDecryptor.decryptToUtf8(file, pak, 1024 * 1024)
            assertTrue(result.exceptionOrNull() is EnvelopeError.InvalidKeyOrCorruptEnvelope)
        } finally {
            dir.deleteRecursively()
            session.destroy()
            pak.destroy()
        }
    }

    @Test
    fun prepareDoesNotDestroyCallerPortableKey() {
        val pak = ReplayPortableKey.generate()
        val encoded = pak.encodeBase64Url()
        val session = PreparedEncryptionSession.prepare(
            portableKey = pak,
            enableLocalRecoverySlot = false,
        ).getOrThrow()
        assertFalse(pak.isDestroyed())
        assertEquals(encoded, pak.encodeBase64Url())
        val copy = pak.copyForUse()
        assertEquals(encoded, copy.encodeBase64Url())
        copy.destroy()
        session.destroy()
        pak.destroy()
    }

    @Test
    fun withAcquiredPortableKeyDestroysProviderCopy() {
        val pak = ReplayPortableKey.generate()
        val encoded = pak.encodeBase64Url()
        lateinit var acquired: ReplayPortableKey
        withAcquiredPortableKey({ pak.copyForUse().also { acquired = it } }) { key ->
            PreparedEncryptionSession.prepare(
                portableKey = key,
                enableLocalRecoverySlot = false,
            ).getOrThrow().destroy()
        }
        assertTrue(acquired.isDestroyed())
        assertFalse(pak.isDestroyed())
        assertEquals(encoded, pak.encodeBase64Url())
        pak.destroy()
    }

    @Test
    fun moveIfAbsentFailsWhenFinalExistsWithoutOverwriting() {
        val dir = createTempDir()
        try {
            val finalFile = File(dir, "session.replay.enc")
            val tempFile = File(dir, "session.replay.enc.tmp")
            val finalBytes = ByteArray(24) { 3 }
            val tempBytes = ByteArray(24) { 9 }
            finalFile.writeBytes(finalBytes)
            tempFile.writeBytes(tempBytes)

            try {
                AtomicFileMoves.moveIfAbsent(tempFile, finalFile)
                throw AssertionError("expected destination-exists failure")
            } catch (error: AssertionError) {
                throw error
            } catch (error: Exception) {
                // Keep final intact regardless of exception wording.
            }
            assertArrayEquals(finalBytes, finalFile.readBytes())
            assertTrue(tempFile.exists())
            assertArrayEquals(tempBytes, tempFile.readBytes())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun moveIfAbsentPublishesWhenFinalAbsent() {
        val dir = createTempDir()
        try {
            val finalFile = File(dir, "session.replay.enc")
            val tempFile = File(dir, "session.replay.enc.tmp")
            val tempBytes = ByteArray(24) { 5 }
            tempFile.writeBytes(tempBytes)

            AtomicFileMoves.moveIfAbsent(tempFile, finalFile)

            assertTrue(finalFile.exists())
            assertArrayEquals(tempBytes, finalFile.readBytes())
            assertFalse(tempFile.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun boundedReadRejectsOversizedBeforeAllocatingContent() {
        val dir = createTempDir()
        try {
            val file = File(dir, "huge.replay.enc")
            // Pretend envelope larger than budget: write a small file but check with tiny max.
            file.writeBytes(ByteArray(64) { 1 })
            val result = BoundedFileReads.readAll(file, maxFileBytes = 16)
            assertTrue(result.exceptionOrNull() is EnvelopeError.EnvelopeTooLarge)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun encryptedRecoveryDoesNotReplaceUnverifiedFinal() {
        val dir = createTempDir()
        try {
            val finalFile = File(dir, "session.replay.enc")
            val tempFile = File(dir, "session.replay.enc.tmp")
            // Opaque existing final (not a real envelope) — must not be replaced.
            finalFile.writeBytes(ByteArray(32) { 7 })
            tempFile.writeBytes(ByteArray(32) { 8 })

            val results = `fun`.abbas.replay.recorder.writer.PendingReplayRecovery(
                checker = `fun`.abbas.replay.recorder.writer.ReplayFileIntegrityChecker(1024 * 1024),
                maxFileBytes = 1024 * 1024,
            ).recover(dir)

            assertEquals(1, results.size)
            val result = results[0]
            assertTrue(
                result is `fun`.abbas.replay.recorder.writer.PendingReplayResult.Ignored ||
                    result is `fun`.abbas.replay.recorder.writer.PendingReplayResult.NeedsPortableKey,
            )
            assertArrayEquals(ByteArray(32) { 7 }, finalFile.readBytes())
            assertTrue(tempFile.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    companion object {
        // Minimal valid-looking JSON for crypto round-trip (structure validation is separate).
        private const val MINI_REPLAY =
            """{"format":"android-session-replay","version":1,"header":{"createdAtMs":1,"screenWidthPx":100,"screenHeightPx":200,"density":2.0,"orientation":"portrait","recorderVersion":"test"},"frames":[],"events":[],"resources":[]}"""
    }
}

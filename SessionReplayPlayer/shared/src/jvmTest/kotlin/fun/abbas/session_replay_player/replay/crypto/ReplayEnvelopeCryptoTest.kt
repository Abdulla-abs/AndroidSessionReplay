package `fun`.abbas.session_replay_player.replay.crypto

import `fun`.abbas.replay.protocol.ReplayPayloadFormat
import `fun`.abbas.session_replay_player.replay.source.EncryptedReplaySource
import `fun`.abbas.session_replay_player.replay.source.ReplayContainerDetector
import `fun`.abbas.session_replay_player.replay.source.ReplayContainerKind
import `fun`.abbas.session_replay_player.replay.source.ReplayEnvelopeEncoder
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ReplayEnvelopeCryptoTest {
    @Test
    fun detectMagicNotExtension() {
        val dir = createTempDirectory("replay-enc-").toFile()
        try {
            val enc = File(dir, "wrong-extension.replay")
            val pak = ReplayPortableKey.generate()
            val bytes = ReplayEnvelopeEncoder.encrypt(
                plaintextUtf8 = PLAINTEXT.toByteArray(Charsets.UTF_8),
                portableKey = pak,
                dek = ByteArray(32) { 1 },
                fileId = ByteArray(16) { 2 },
                contentNonce = ByteArray(12) { 3 },
                portableNonce = ByteArray(12) { 4 },
            )
            enc.writeBytes(bytes)
            assertEquals(ReplayContainerKind.EncryptedEnvelopeV1, ReplayContainerDetector.detect(enc))

            val plain = File(dir, "plain.replay.enc")
            plain.writeText(PLAINTEXT)
            assertEquals(ReplayContainerKind.PlaintextJson, ReplayContainerDetector.detect(plain))
            pak.destroy()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun encryptDecryptWithFixedVectors() {
        val pak = ReplayPortableKey.fromBytes(FIXED_PAK).getOrThrow()
        val envelope = ReplayEnvelopeEncoder.encrypt(
            plaintextUtf8 = PLAINTEXT.toByteArray(Charsets.UTF_8),
            portableKey = pak,
            dek = FIXED_DEK,
            fileId = FIXED_FILE_ID,
            contentNonce = FIXED_CONTENT_NONCE,
            portableNonce = FIXED_PORTABLE_NONCE,
        )
        assertTrue(envelope.copyOfRange(0, 8).contentEquals(ReplayEnvelopeV1.MAGIC))
        assertTrue(!String(envelope, Charsets.ISO_8859_1).contains("\"screenWidthPx\":1080"))

        val dir = createTempDirectory("replay-enc-").toFile()
        try {
            val file = File(dir, "valid-envelope.replay.enc")
            file.writeBytes(envelope)
            val unlocked = EncryptedReplaySource(file, pak).readText()
            assertEquals(PLAINTEXT, unlocked)

            val wrong = ReplayPortableKey.fromBytes(ByteArray(32) { 9 }).getOrThrow()
            val failed = runCatching { EncryptedReplaySource(file, wrong).readText() }
            assertTrue(failed.exceptionOrNull() is ReplayEnvelopeError.InvalidKeyOrCorruptEnvelope)
            wrong.destroy()
        } finally {
            dir.deleteRecursively()
            pak.destroy()
        }
    }

    @Test
    fun tamperCiphertextFails() {
        val pak = ReplayPortableKey.fromBytes(FIXED_PAK).getOrThrow()
        val envelope = ReplayEnvelopeEncoder.encrypt(
            plaintextUtf8 = PLAINTEXT.toByteArray(Charsets.UTF_8),
            portableKey = pak,
            dek = FIXED_DEK,
            fileId = FIXED_FILE_ID,
            contentNonce = FIXED_CONTENT_NONCE,
            portableNonce = FIXED_PORTABLE_NONCE,
        ).also { it[it.lastIndex - 20] = (it[it.lastIndex - 20].toInt() xor 1).toByte() }

        val dir = createTempDirectory("replay-enc-").toFile()
        try {
            val file = File(dir, "tampered.replay.enc")
            file.writeBytes(envelope)
            val failed = runCatching { EncryptedReplaySource(file, pak).readText() }
            assertTrue(failed.exceptionOrNull() is ReplayEnvelopeError.InvalidKeyOrCorruptEnvelope)
        } finally {
            dir.deleteRecursively()
            pak.destroy()
        }
    }

    @Test
    fun protobufEncryptedRoundTripViaDecodeDocument() {
        val pb = javaClass.classLoader
            .getResource("fixtures/protobuf/v1/minimal.replay.pb")
            ?.readBytes()
            ?: return
        val pak = ReplayPortableKey.fromBytes(FIXED_PAK).getOrThrow()
        val dir = createTempDirectory("replay-pb-enc-").toFile()
        try {
            val envelope = ReplayEnvelopeEncoder.encrypt(
                plaintextUtf8 = pb,
                portableKey = pak,
                dek = FIXED_DEK,
                fileId = FIXED_FILE_ID,
                contentNonce = FIXED_CONTENT_NONCE,
                portableNonce = FIXED_PORTABLE_NONCE,
                payloadFormat = ReplayPayloadFormat.PROTOBUF_V1,
            )
            val file = File(dir, "minimal.replay.enc")
            file.writeBytes(envelope)
            assertEquals(ReplayContainerKind.EncryptedEnvelopeV1, ReplayContainerDetector.detect(file))

            val document = ReplayContainerDetector.decodeDocument(file, portableKey = pak).getOrThrow()
            assertTrue(document.frames.isNotEmpty())

            // JSON-only readText must reject protobuf payloads.
            val textFailed = runCatching { EncryptedReplaySource(file, pak).readText() }
            assertTrue(textFailed.exceptionOrNull() is ReplayEnvelopeError.UnsupportedPayloadRepresentation)
        } finally {
            dir.deleteRecursively()
            pak.destroy()
        }
    }

    @Test
    fun legacyJsonWithoutPayloadFieldStillDecodes() {
        val pak = ReplayPortableKey.fromBytes(FIXED_PAK).getOrThrow()
        val dir = createTempDirectory("replay-legacy-enc-").toFile()
        try {
            val envelope = ReplayEnvelopeEncoder.encrypt(
                plaintextUtf8 = PLAINTEXT.toByteArray(Charsets.UTF_8),
                portableKey = pak,
                dek = FIXED_DEK,
                fileId = FIXED_FILE_ID,
                contentNonce = FIXED_CONTENT_NONCE,
                portableNonce = FIXED_PORTABLE_NONCE,
                payloadFormat = ReplayPayloadFormat.JSON_V1,
                includePayloadField = false,
            )
            val file = File(dir, "legacy.replay.enc")
            file.writeBytes(envelope)
            val header = ReplayEnvelopeCodec.parse(envelope, envelope.size.toLong()).getOrThrow().header
            assertEquals(null, header.payload)
            assertEquals(PLAINTEXT, EncryptedReplaySource(file, pak).readText())
            assertTrue(ReplayContainerDetector.decodeDocument(file, portableKey = pak).isSuccess)
        } finally {
            dir.deleteRecursively()
            pak.destroy()
        }
    }

    @Test
    fun writeSharedFixturesIfRequested() {
        val roots = listOf(
            File("../../fixtures/encryption/v1").canonicalFile,
            File("src/commonTest/resources/fixtures/encryption/v1").canonicalFile,
            File("../fixtures/encryption/v1").canonicalFile,
        )
        val outDirs = roots.filter { it.exists() || it.parentFile?.exists() == true }
        if (outDirs.isEmpty()) return
        val pak = ReplayPortableKey.fromBytes(FIXED_PAK).getOrThrow()
        try {
            val plaintextBytes = PLAINTEXT.toByteArray(Charsets.UTF_8)
            val valid = ReplayEnvelopeEncoder.encrypt(
                plaintextUtf8 = plaintextBytes,
                portableKey = pak,
                dek = FIXED_DEK,
                fileId = FIXED_FILE_ID,
                contentNonce = FIXED_CONTENT_NONCE,
                portableNonce = FIXED_PORTABLE_NONCE,
                // Keep v1 shared fixtures on the legacy header shape (no payload field).
                includePayloadField = false,
            )
            val tampered = valid.copyOf().also {
                it[it.lastIndex - 20] = (it[it.lastIndex - 20].toInt() xor 1).toByte()
            }
            val truncated = valid.copyOf(valid.size - 1)
            val vectorJson =
                """
                {
                  "notice": "TEST ONLY — do not reuse these keys for production recordings",
                  "pakBase64Url": "${ReplayBase64Url.encode(FIXED_PAK)}",
                  "dekBase64Url": "${ReplayBase64Url.encode(FIXED_DEK)}",
                  "fileIdBase64Url": "${ReplayBase64Url.encode(FIXED_FILE_ID)}",
                  "contentNonceBase64Url": "${ReplayBase64Url.encode(FIXED_CONTENT_NONCE)}",
                  "portableNonceBase64Url": "${ReplayBase64Url.encode(FIXED_PORTABLE_NONCE)}"
                }
                """.trimIndent() + "\n"
            for (outDir in outDirs) {
                outDir.mkdirs()
                File(outDir, "plaintext.replay").writeBytes(plaintextBytes)
                File(outDir, "valid-envelope.replay.enc").writeBytes(valid)
                File(outDir, "tampered-ciphertext.replay.enc").writeBytes(tampered)
                File(outDir, "truncated-tag.replay.enc").writeBytes(truncated)
                File(outDir, "vector.json").writeText(vectorJson)
                val packageDir = File(outDir, "valid-envelope")
                packageDir.mkdirs()
                File(packageDir, "valid-envelope.replay.enc").writeBytes(valid)
            }
        } finally {
            pak.destroy()
        }
    }

    companion object {
        // TEST ONLY — never reuse outside fixtures.
        val FIXED_PAK = ByteArray(32) { (it + 1).toByte() }
        val FIXED_DEK = ByteArray(32) { (it + 2).toByte() }
        val FIXED_FILE_ID = ByteArray(16) { (it + 3).toByte() }
        val FIXED_CONTENT_NONCE = ByteArray(12) { (it + 4).toByte() }
        val FIXED_PORTABLE_NONCE = ByteArray(12) { (it + 5).toByte() }

        const val PLAINTEXT =
            """{"format":"android-session-replay","version":1,"header":{"createdAtMs":1,"screenWidthPx":1080,"screenHeightPx":1920,"density":2.75,"orientation":"portrait","recorderVersion":"test"},"frames":[{"type":"full","timestampMs":0,"screenId":"s","nodes":[{"id":1,"parentId":null,"type":"View","left":0,"top":0,"right":10,"bottom":10,"visibility":"visible","alpha":1.0,"text":null,"children":[]}]}],"events":[],"resources":[]}"""
    }
}

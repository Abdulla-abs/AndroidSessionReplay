package `fun`.abbas.session_replay_player.fixture

import `fun`.abbas.replay.protocol.ReplayPayloadFormat
import `fun`.abbas.session_replay_player.replay.crypto.ReplayBase64Url
import `fun`.abbas.session_replay_player.replay.crypto.ReplayEnvelopeError
import `fun`.abbas.session_replay_player.replay.crypto.ReplayEnvelopeV1
import `fun`.abbas.session_replay_player.replay.crypto.ReplayEnvelopeV2
import `fun`.abbas.session_replay_player.replay.crypto.ReplayPortableKey
import `fun`.abbas.session_replay_player.replay.decoder.ReplayDecodeError
import `fun`.abbas.session_replay_player.replay.model.ReplayDocument
import `fun`.abbas.session_replay_player.replay.source.ReplayContainerDetector
import `fun`.abbas.session_replay_player.replay.source.ReplayContainerKind
import `fun`.abbas.session_replay_player.replay.source.ReplayEnvelopeEncoder
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Cross-project encrypt/decrypt path: Android-produced (or shared-vector) `.replay.enc`
 * opens on the JVM Player side via PAK without long-lived plaintext on disk.
 */
class CrossProjectFixtureRunnerEncryptionTest {
    private val runner = CrossProjectFixtureRunner()

    @Test
    fun androidWireProtobufEncryptedOpensViaDecodeDocument() {
        // Committed bytes were produced by Android ReplayEnvelopeWriter (not Player encoder).
        val file = requireResource("fixtures/encryption/v1/android-wire-protobuf.replay.enc")
        val pak = ReplayPortableKey.fromBytes(FIXED_PAK).getOrThrow()
        try {
            assertEquals(
                ReplayContainerKind.EncryptedEnvelopeV1,
                ReplayContainerDetector.detect(file),
            )
            val document = runner.decodeReplay(
                FixtureReplayInput(replayFile = file.toPath(), portableKey = pak),
            )
            assertMinimalWireDocument(document)

            // JSON text path must fail clearly for protobuf-inner envelopes.
            assertFailsWith<ReplayEnvelopeError.UnsupportedPayloadRepresentation> {
                runner.readReplayText(
                    FixtureReplayInput(replayFile = file.toPath(), portableKey = pak),
                )
            }
        } finally {
            pak.destroy()
        }
    }

    @Test
    fun androidWireAsrenc02JsonEncryptedOpensViaDecodeDocument() {
        val file = requireResource("fixtures/encryption/v2/android-wire-json.replay.enc")
        assertAsrenc02Magic(file)
        val pak = ReplayPortableKey.fromBytes(FIXED_PAK).getOrThrow()
        try {
            assertEquals(
                ReplayContainerKind.EncryptedEnvelopeV1,
                ReplayContainerDetector.detect(file),
            )
            val document = runner.decodeReplay(
                FixtureReplayInput(replayFile = file.toPath(), portableKey = pak),
            )
            assertMinimalWireDocument(document)
            // JSON-inner still exposes text path.
            val text = runner.readReplayText(
                FixtureReplayInput(replayFile = file.toPath(), portableKey = pak),
            )
            assertTrue(text.contains("\"format\":\"android-session-replay\""))
        } finally {
            pak.destroy()
        }
    }

    @Test
    fun androidWireAsrenc02ProtobufEncryptedOpensViaDecodeDocument() {
        val file = requireResource("fixtures/encryption/v2/android-wire-protobuf.replay.enc")
        assertAsrenc02Magic(file)
        val pak = ReplayPortableKey.fromBytes(FIXED_PAK).getOrThrow()
        try {
            val document = runner.decodeReplay(
                FixtureReplayInput(replayFile = file.toPath(), portableKey = pak),
            )
            assertMinimalWireDocument(document)
            assertFailsWith<ReplayEnvelopeError.UnsupportedPayloadRepresentation> {
                runner.readReplayText(
                    FixtureReplayInput(replayFile = file.toPath(), portableKey = pak),
                )
            }
        } finally {
            pak.destroy()
        }
    }

    @Test
    fun androidWireAsrenc02JsonAndProtobufAreSemanticallyEquivalent() {
        val pak = ReplayPortableKey.fromBytes(FIXED_PAK).getOrThrow()
        try {
            val jsonDoc = runner.decodeReplay(
                FixtureReplayInput(
                    replayFile = requireResource("fixtures/encryption/v2/android-wire-json.replay.enc").toPath(),
                    portableKey = pak,
                ),
            )
            val pbDoc = runner.decodeReplay(
                FixtureReplayInput(
                    replayFile = requireResource("fixtures/encryption/v2/android-wire-protobuf.replay.enc").toPath(),
                    portableKey = pak,
                ),
            )
            assertMinimalWireDocument(jsonDoc)
            assertMinimalWireDocument(pbDoc)
            assertEquals(jsonDoc.format, pbDoc.format)
            assertEquals(jsonDoc.version, pbDoc.version)
            assertEquals(jsonDoc.header.screenWidthPx, pbDoc.header.screenWidthPx)
            assertEquals(jsonDoc.header.screenHeightPx, pbDoc.header.screenHeightPx)
            assertEquals(jsonDoc.frames.size, pbDoc.frames.size)
            assertEquals(jsonDoc.events.size, pbDoc.events.size)
            assertEquals(jsonDoc.resources.size, pbDoc.resources.size)
            assertEquals(
                jsonDoc.frames.first().timestampMs,
                pbDoc.frames.first().timestampMs,
            )
        } finally {
            pak.destroy()
        }
    }

    @Test
    fun playerEncoderProtobufInnerStillOpensViaDecodeDocument() {
        val pb = requireResource("fixtures/protobuf/v1/minimal.replay.pb").readBytes()
        val pak = ReplayPortableKey.fromBytes(FIXED_PAK).getOrThrow()
        val dir = createTempDirectory("player-pb-enc-").toFile()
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
            val file = File(dir, "player-pb.replay.enc")
            file.writeBytes(envelope)
            val document = runner.decodeReplay(
                FixtureReplayInput(replayFile = file.toPath(), portableKey = pak),
            )
            assertEquals("android-session-replay", document.format)
            assertTrue(document.frames.isNotEmpty())
        } finally {
            dir.deleteRecursively()
            pak.destroy()
        }
    }

    @Test
    fun encryptedFixtureWithCorrectPakDecodes() {
        val enc = requireResource("fixtures/encryption/v1/valid-envelope.replay.enc")
        val pak = loadFixturePak()
        try {
            assertEquals(
                ReplayContainerKind.EncryptedEnvelopeV1,
                ReplayContainerDetector.detect(enc),
            )
            val document = runner.decodeReplay(
                FixtureReplayInput(replayFile = enc.toPath(), portableKey = pak),
            )
            assertEquals("android-session-replay", document.format)
            assertEquals(1, document.version)
            assertTrue(document.frames.isNotEmpty())
        } finally {
            pak.destroy()
        }
    }

    @Test
    fun runAllFromClasspathEncryptedPackageWithPak() {
        val pak = loadFixturePak()
        try {
            val ran = runner.runAllFromClasspath(
                rootResourcePath = "fixtures/encryption/v1",
                portableKey = pak,
            )
            assertTrue(
                "valid-envelope" in ran,
                "expected valid-envelope package under fixtures/encryption/v1; found=$ran",
            )
        } finally {
            pak.destroy()
        }
    }

    @Test
    fun runAllFromClasspathEncryptedPackageWithoutPakFails() {
        val error = assertFailsWith<FixtureAssertionException> {
            runner.runAllFromClasspath(
                rootResourcePath = "fixtures/encryption/v1",
                portableKey = null,
            )
        }
        assertEquals(FixtureFailureKind.ContractFailed, error.kind)
        assertTrue(error.message.orEmpty().contains("NeedsPortableKey"))
    }

    @Test
    fun wrongPakFailsAuthentication() {
        val enc = requireResource("fixtures/encryption/v1/valid-envelope.replay.enc")
        val wrong = ReplayPortableKey.fromBytes(ByteArray(32) { 9 }).getOrThrow()
        try {
            val error = assertFailsWith<ReplayEnvelopeError.InvalidKeyOrCorruptEnvelope> {
                runner.readReplayText(
                    FixtureReplayInput(replayFile = enc.toPath(), portableKey = wrong),
                )
            }
            assertTrue(!error.message.orEmpty().contains("AQID"))
        } finally {
            wrong.destroy()
        }
    }

    @Test
    fun missingPakReturnsNeedsPortableKey() {
        val enc = requireResource("fixtures/encryption/v1/valid-envelope.replay.enc")
        // PortableKeyRequired is the Player error for NeedsPortableKey.
        assertFailsWith<ReplayEnvelopeError.PortableKeyRequired> {
            runner.openSource(FixtureReplayInput(replayFile = enc.toPath(), portableKey = null))
        }
        assertFailsWith<ReplayEnvelopeError.PortableKeyRequired> {
            ReplayContainerDetector.open(file = enc, portableKey = null)
        }
    }

    @Test
    fun plaintextReplayUnchanged() {
        val plain = requireResource("fixtures/encryption/v1/plaintext.replay")
        assertEquals(ReplayContainerKind.PlaintextJson, ReplayContainerDetector.detect(plain))
        val document = runner.decodeReplay(
            FixtureReplayInput(replayFile = plain.toPath(), portableKey = null),
        )
        assertEquals("android-session-replay", document.format)
        assertEquals(1, document.version)

        // Committed v1 packages still pass without a PAK.
        val ran = runner.runAllFromClasspath("fixtures/v1")
        assertTrue(ran.contains("basic-view"))
    }

    @Test
    fun tamperedHeaderOrCiphertextFails() {
        val pak = loadFixturePak()
        val dir = createTempDirectory("fixture-enc-tamper-").toFile()
        try {
            val valid = requireResource("fixtures/encryption/v1/valid-envelope.replay.enc").readBytes()
            val headerTampered = valid.copyOf().also { bytes ->
                // Flip a bit inside the header JSON region (after magic + length).
                val index = ReplayEnvelopeV1.PREFIX_BYTES + 8
                bytes[index] = (bytes[index].toInt() xor 1).toByte()
            }
            val headerFile = File(dir, "tampered-header.replay.enc")
            headerFile.writeBytes(headerTampered)
            val headerError = assertFailsWith<ReplayEnvelopeError> {
                runner.readReplayText(
                    FixtureReplayInput(replayFile = headerFile.toPath(), portableKey = pak),
                )
            }
            assertTrue(
                headerError is ReplayEnvelopeError.InvalidKeyOrCorruptEnvelope ||
                    headerError is ReplayEnvelopeError.MalformedEnvelope,
                "unexpected header tamper error: $headerError",
            )

            val cipherFile = requireResource("fixtures/encryption/v1/tampered-ciphertext.replay.enc")
            assertFailsWith<ReplayEnvelopeError.InvalidKeyOrCorruptEnvelope> {
                runner.readReplayText(
                    FixtureReplayInput(replayFile = cipherFile.toPath(), portableKey = pak),
                )
            }

            val truncated = requireResource("fixtures/encryption/v1/truncated-tag.replay.enc")
            val truncatedError = assertFailsWith<ReplayEnvelopeError> {
                runner.readReplayText(
                    FixtureReplayInput(replayFile = truncated.toPath(), portableKey = pak),
                )
            }
            assertTrue(
                truncatedError is ReplayEnvelopeError.InvalidKeyOrCorruptEnvelope ||
                    truncatedError is ReplayEnvelopeError.MalformedEnvelope,
                "unexpected truncated error: $truncatedError",
            )
        } finally {
            dir.deleteRecursively()
            pak.destroy()
        }
    }

    @Test
    fun envelopeOverSizeLimitRejected() {
        val pak = loadFixturePak()
        val enc = requireResource("fixtures/encryption/v1/valid-envelope.replay.enc")
        try {
            val error = assertFailsWith<ReplayEnvelopeError.EnvelopeTooLarge> {
                runner.readReplayText(
                    input = FixtureReplayInput(replayFile = enc.toPath(), portableKey = pak),
                    maxJsonBytes = 32L,
                )
            }
            assertTrue(!error.message.orEmpty().contains(ReplayBase64Url.encode(FIXED_PAK)))
        } finally {
            pak.destroy()
        }
    }

    @Test
    fun decryptedNonReplayJsonFailsParse() {
        val pak = ReplayPortableKey.fromBytes(FIXED_PAK).getOrThrow()
        val dir = createTempDirectory("fixture-enc-junk-")
        try {
            val envelope = ReplayEnvelopeEncoder.encrypt(
                plaintextUtf8 = """{"not":"a-replay"}""".toByteArray(Charsets.UTF_8),
                portableKey = pak,
                dek = FIXED_DEK,
                fileId = FIXED_FILE_ID,
                contentNonce = FIXED_CONTENT_NONCE,
                portableNonce = FIXED_PORTABLE_NONCE,
            )
            val file = dir.resolve("junk.replay.enc")
            file.writeBytes(envelope)
            assertFailsWith<ReplayDecodeError> {
                runner.decodeReplay(
                    FixtureReplayInput(replayFile = file, portableKey = pak),
                )
            }
        } finally {
            dir.toFile().deleteRecursively()
            pak.destroy()
        }
    }

    @Test
    fun portableKeyArgsFromInlineAndFile() {
        val encoded = ReplayBase64Url.encode(FIXED_PAK)
        val fromInline = FixturePortableKeyArgs.parse(
            arrayOf("--portable-key", encoded, "--other", "x"),
        ) ?: error("expected inline PAK")
        fromInline.destroy()

        val dir = createTempDirectory("fixture-pak-")
        try {
            val keyFile = dir.resolve("test.pak")
            keyFile.writeText(encoded + "\n")
            val fromFileFlag = FixturePortableKeyArgs.parse(
                arrayOf("--portable-key-file", keyFile.toString()),
            ) ?: error("expected file PAK")
            fromFileFlag.destroy()

            val fromPath = FixturePortableKeyArgs.loadFromFile(keyFile)
            val enc = requireResource("fixtures/encryption/v1/valid-envelope.replay.enc")
            try {
                val text = runner.readReplayText(
                    FixtureReplayInput(replayFile = enc.toPath(), portableKey = fromPath),
                )
                assertTrue(text.startsWith("{"))
                assertTrue(text.contains("\"format\":\"android-session-replay\""))
            } finally {
                fromPath.destroy()
            }
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun portableKeyArgsErrorsDoNotEmbedKeyMaterial() {
        val encoded = ReplayBase64Url.encode(FIXED_PAK)
        try {
            FixturePortableKeyArgs.parse(
                arrayOf("--portable-key", encoded, "--portable-key-file", "x"),
            )
            fail("expected duplicate key error")
        } catch (error: IllegalStateException) {
            assertTrue(!error.message.orEmpty().contains(encoded))
        }
    }

    private fun assertMinimalWireDocument(document: ReplayDocument) {
        assertEquals("android-session-replay", document.format)
        assertTrue(
            document.version == 1 || document.version == 2,
            "expected format version 1 or 2, got ${document.version}",
        )
        assertTrue(document.frames.isNotEmpty())
        assertEquals(1080, document.header.screenWidthPx)
        assertEquals(2400, document.header.screenHeightPx)
        assertTrue(document.events.any { it.type == "recordingStopped" })
    }

    private fun assertAsrenc02Magic(file: File) {
        val magic = file.readBytes().copyOfRange(0, 8)
        assertTrue(
            magic.contentEquals(ReplayEnvelopeV2.MAGIC),
            "expected ASRENC02 magic, got ${magic.toString(Charsets.US_ASCII)}",
        )
    }

    private fun loadFixturePak(): ReplayPortableKey =
        ReplayPortableKey.fromBytes(FIXED_PAK).getOrThrow()

    private fun requireResource(path: String): File {
        val url = Thread.currentThread().contextClassLoader.getResource(path)
            ?: javaClass.classLoader.getResource(path)
            ?: error("missing resource $path")
        return File(url.toURI())
    }

    companion object {
        // TEST ONLY — same material as fixtures/encryption/v1/vector.json (and v2/vector.json)
        private val FIXED_PAK = ByteArray(32) { (it + 1).toByte() }
        private val FIXED_DEK = ByteArray(32) { (it + 2).toByte() }
        private val FIXED_FILE_ID = ByteArray(16) { (it + 3).toByte() }
        private val FIXED_CONTENT_NONCE = ByteArray(12) { (it + 4).toByte() }
        private val FIXED_PORTABLE_NONCE = ByteArray(12) { (it + 5).toByte() }
    }
}

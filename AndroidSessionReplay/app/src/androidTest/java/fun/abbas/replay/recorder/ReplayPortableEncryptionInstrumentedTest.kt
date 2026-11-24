package `fun`.abbas.replay.recorder

import android.os.Build
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import `fun`.abbas.replay.LegacyMainActivity as MainActivity
import `fun`.abbas.replay.recorder.api.RecorderState
import `fun`.abbas.replay.recorder.api.ReplayEncoding
import `fun`.abbas.replay.recorder.api.ReplayFile
import `fun`.abbas.replay.recorder.api.ReplayProtection
import `fun`.abbas.replay.recorder.api.ReplayStartResult
import `fun`.abbas.replay.recorder.api.ReplayStopResult
import `fun`.abbas.replay.recorder.api.SessionReplay
import `fun`.abbas.replay.recorder.api.SessionReplayConfig
import `fun`.abbas.replay.recorder.crypto.AndroidLocalKeyStore
import `fun`.abbas.replay.recorder.crypto.EncryptedReplayOutput
import `fun`.abbas.replay.recorder.crypto.JsonReplayPayloadCodec
import `fun`.abbas.replay.recorder.crypto.PreparedEncryptionSession
import `fun`.abbas.replay.recorder.crypto.ProtoReplayPayloadCodec
import `fun`.abbas.replay.recorder.crypto.ReplayEnvelopeDecryptor
import `fun`.abbas.replay.recorder.crypto.ReplayEnvelopeIntegrityChecker
import `fun`.abbas.replay.recorder.crypto.ReplayEnvelopeV1
import `fun`.abbas.replay.recorder.crypto.ReplayEnvelopeWriter
import `fun`.abbas.replay.recorder.crypto.ReplayPortableKey
import `fun`.abbas.replay.recorder.crypto.ReplaySecret
import `fun`.abbas.replay.recorder.crypto.ReplayStagingNames
import `fun`.abbas.replay.recorder.crypto.withAcquiredPortableKey
import `fun`.abbas.replay.protocol.ReplayPayloadFormat
import `fun`.abbas.replay.recorder.writer.AtomicFileMoves
import `fun`.abbas.replay.recorder.writer.PendingReplayRecovery
import `fun`.abbas.replay.recorder.writer.PendingReplayResult
import `fun`.abbas.replay.recorder.writer.ProtoReplayIntegrityChecker
import `fun`.abbas.replay.recorder.writer.ReplayFileIntegrityChecker
import `fun`.abbas.replay.recorder.writer.model.FullSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import `fun`.abbas.replay.recorder.writer.model.ReplayEvent
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.model.ReplayNode
import `fun`.abbas.replay.recorder.writer.protobuf.ProtoFramedDocumentCodec
import java.io.ByteArrayInputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Device coverage for portable envelope encryption / recovery.
 *
 * Exercises both [AtomicFileMoves] backends:
 * - API 24–25: Os.link / Os.remove move-if-absent
 * - API 26+: java.nio.file no-replace move
 */
@RunWith(AndroidJUnit4::class)
class ReplayPortableEncryptionInstrumentedTest {

    @Test
    fun encryptedRecording_roundTripWithPortableKey_andNoPlaintextOnDisk() {
        val outputRef = AtomicReference<EncryptedReplayOutput>()
        val pak = ReplayPortableKey.generate()
        val encoded = pak.encodeBase64Url()

        SessionReplayTestSupport.install(
            SessionReplayConfig(
                sampleIntervalMs = 100L,
                fullSnapshotIntervalMs = 500L,
                maxFileBytes = 2L * 1024L * 1024L,
                minFreeDiskBytes = 1L,
            ),
        )
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val dir = File(activity.cacheDir, "enc-roundtrip").also {
                        SessionReplayTestSupport.cleanDir(it)
                    }
                    outputRef.set(
                        EncryptedReplayOutput(
                            directory = dir,
                            fileName = "session.replay.enc",
                            portableKeyProvider = { pak.copyForUse() },
                            enableLocalRecoverySlot = true,
                        ),
                    )
                }

                assertTrue(
                    startEncryptedSessionReplayBlocking(outputRef.get()) is ReplayStartResult.Success,
                )
                assertEquals(encoded, pak.encodeBase64Url())

                Thread.sleep(600L)

                val latch = CountDownLatch(1)
                val stopResult = AtomicReference<ReplayStopResult>()
                scenario.onActivity {
                    assertEquals(RecorderState.Recording, SessionReplay.state())
                    SessionReplay.stop { result ->
                        stopResult.set(result)
                        latch.countDown()
                    }
                }
                assertTrue(latch.await(20, TimeUnit.SECONDS))
                assertTrue(stopResult.get() is ReplayStopResult.Success)

                val replayFile = (stopResult.get() as ReplayStopResult.Success).file
                assertEquals(ReplayProtection.EncryptedPortable, replayFile.protection)
                assertTrue(replayFile.file.exists())
                assertTrue(replayFile.file.name.endsWith(ReplayEnvelopeV1.ENC_EXTENSION))
                assertFalse(outputRef.get().tempFile.exists())

                val bytes = replayFile.file.readBytes()
                assertArrayEquals(ReplayEnvelopeV1.MAGIC, bytes.copyOfRange(0, 8))
                assertFalse(
                    String(bytes, Charsets.ISO_8859_1)
                        .contains("\"format\":\"android-session-replay\""),
                )

                val plaintext = ReplayEnvelopeDecryptor.decryptToUtf8(
                    file = replayFile.file,
                    portableKey = pak,
                    maxFileBytes = 2L * 1024L * 1024L,
                ).getOrThrow()
                assertTrue(plaintext.contains("\"format\":\"android-session-replay\""))
                assertTrue(plaintext.contains("\"version\":1"))
            }

            assertEquals(encoded, pak.encodeBase64Url())
        } finally {
            pak.destroy()
            SessionReplayTestSupport.restoreDemo()
        }
    }

    @Test
    fun encryptedProtobufRecording_roundTripWithPortableKey_noPlaintextStagingLeft() {
        val outputRef = AtomicReference<EncryptedReplayOutput>()
        val pak = ReplayPortableKey.generate()
        val encoded = pak.encodeBase64Url()

        SessionReplayTestSupport.install(
            SessionReplayConfig(
                sampleIntervalMs = 100L,
                fullSnapshotIntervalMs = 500L,
                maxFileBytes = 2L * 1024L * 1024L,
                minFreeDiskBytes = 1L,
                encoding = ReplayEncoding.PROTOBUF_V1,
            ),
        )
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val dir = File(activity.cacheDir, "enc-pb-roundtrip").also {
                        SessionReplayTestSupport.cleanDir(it)
                    }
                    outputRef.set(
                        EncryptedReplayOutput(
                            directory = dir,
                            fileName = "session.replay.enc",
                            portableKeyProvider = { pak.copyForUse() },
                            enableLocalRecoverySlot = true,
                        ),
                    )
                }

                assertTrue(
                    startEncryptedSessionReplayBlocking(outputRef.get()) is ReplayStartResult.Success,
                )
                assertEquals(encoded, pak.encodeBase64Url())

                Thread.sleep(600L)

                val latch = CountDownLatch(1)
                val stopResult = AtomicReference<ReplayStopResult>()
                scenario.onActivity {
                    assertEquals(RecorderState.Recording, SessionReplay.state())
                    SessionReplay.stop { result ->
                        stopResult.set(result)
                        latch.countDown()
                    }
                }
                assertTrue(latch.await(20, TimeUnit.SECONDS))
                assertTrue(stopResult.get() is ReplayStopResult.Success)

                val replayFile = (stopResult.get() as ReplayStopResult.Success).file
                assertEquals(ReplayProtection.EncryptedPortable, replayFile.protection)
                assertTrue(replayFile.file.exists())
                assertTrue(replayFile.file.name.endsWith(ReplayEnvelopeV1.ENC_EXTENSION))
                assertFalse(outputRef.get().tempFile.exists())

                val dir = outputRef.get().directory
                val leftoverPayload = dir.listFiles()?.filter {
                    it.name.endsWith(ReplayStagingNames.PAYLOAD_SUFFIX)
                }.orEmpty()
                assertTrue(
                    "plaintext payload staging must be deleted after encrypt: $leftoverPayload",
                    leftoverPayload.isEmpty(),
                )

                val bytes = replayFile.file.readBytes()
                assertArrayEquals(ReplayEnvelopeV1.MAGIC, bytes.copyOfRange(0, 8))
                assertFalse(String(bytes, Charsets.ISO_8859_1).contains("ASRP"))

                assertTrue(
                    ReplayEnvelopeIntegrityChecker(2L * 1024L * 1024L)
                        .checkWithPortableKey(replayFile.file, pak)
                        .isSuccess,
                )

                val decrypted = ReplayEnvelopeDecryptor.decryptToBytes(
                    file = replayFile.file,
                    portableKey = pak,
                    maxFileBytes = 2L * 1024L * 1024L,
                ).getOrThrow()
                try {
                    assertEquals(ReplayPayloadFormat.PROTOBUF_V1, decrypted.format)
                    assertTrue(
                        ProtoReplayIntegrityChecker(2L * 1024L * 1024L)
                            .checkBytes(decrypted.bytes, requireStoppedEvent = true)
                            .isSuccess,
                    )
                    val document = ByteArrayInputStream(decrypted.bytes).use {
                        ProtoFramedDocumentCodec.decode(it)
                    }
                    assertTrue(document.frames.isNotEmpty())
                    assertTrue(document.events.any { it.type == "recordingStopped" })
                } finally {
                    ReplaySecret.wipe(decrypted.bytes)
                }

                assertTrue(
                    ReplayEnvelopeDecryptor.decryptToUtf8(
                        file = replayFile.file,
                        portableKey = pak,
                        maxFileBytes = 2L * 1024L * 1024L,
                    ).isFailure,
                )
            }

            assertEquals(encoded, pak.encodeBase64Url())
        } finally {
            pak.destroy()
            SessionReplayTestSupport.restoreDemo()
        }
    }

    @Test
    fun recoverPending_protobufEncryptedTemp_withPortableKey() {
        val pak = ReplayPortableKey.generate()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val dir = File(activity.cacheDir, "enc-pb-need-pak").also {
                    SessionReplayTestSupport.cleanDir(it)
                }
                writeInterruptedEncryptedTemp(
                    directory = dir,
                    fileName = "need-pak-pb.replay.enc",
                    portableKey = pak,
                    enableLocalRecoverySlot = false,
                    payloadFormat = ReplayPayloadFormat.PROTOBUF_V1,
                )
                // Plaintext payload staging must never be treated as recoverables.
                File(dir, "session.replay.pb${ReplayStagingNames.PAYLOAD_SUFFIX}").writeBytes(
                    ProtoReplayPayloadCodec.encode(minimalDocumentWithStopped()).getOrThrow(),
                )

                val auto = recovery().recover(dir)
                assertEquals(1, auto.size)
                assertTrue(auto.single() is PendingReplayResult.NeedsPortableKey)

                val withKey = recovery().recoverEncryptedWithPortableKey(dir, pak)
                assertEquals(1, withKey.size)
                assertTrue(withKey.single() is PendingReplayResult.Recovered)
                val finalFile = File(dir, "need-pak-pb.replay.enc")
                assertTrue(finalFile.exists())
                assertTrue(
                    ReplayEnvelopeIntegrityChecker(2L * 1024L * 1024L)
                        .checkWithPortableKey(finalFile, pak)
                        .isSuccess,
                )
            }
        }
        pak.destroy()
    }

    @Test
    fun moveIfAbsent_refusesExistingFinal_onCurrentApiPath() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val dir = File(activity.cacheDir, "enc-move-if-absent").also {
                    SessionReplayTestSupport.cleanDir(it)
                }
                val finalFile = File(dir, "session.replay.enc")
                val tempFile = File(dir, "session.replay.enc.tmp")
                val finalBytes = ByteArray(32) { 4 }
                val tempBytes = ByteArray(32) { 8 }
                finalFile.writeBytes(finalBytes)
                tempFile.writeBytes(tempBytes)

                val apiNote = "sdk=${Build.VERSION.SDK_INT}"
                try {
                    AtomicFileMoves.moveIfAbsent(tempFile, finalFile)
                    throw AssertionError("moveIfAbsent must fail when final exists ($apiNote)")
                } catch (_: Exception) {
                    // expected on both Os.link and NIO no-replace paths
                }
                assertArrayEquals(finalBytes, finalFile.readBytes())
                assertTrue(tempFile.exists())
                assertArrayEquals(tempBytes, tempFile.readBytes())
            }
        }
    }

    @Test
    fun moveIfAbsent_publishesWhenFinalAbsent() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val dir = File(activity.cacheDir, "enc-move-publish").also {
                    SessionReplayTestSupport.cleanDir(it)
                }
                val finalFile = File(dir, "session.replay.enc")
                val tempFile = File(dir, "session.replay.enc.tmp")
                val payload = ByteArray(48) { 6 }
                tempFile.writeBytes(payload)

                AtomicFileMoves.moveIfAbsent(tempFile, finalFile)

                assertTrue(finalFile.exists())
                assertArrayEquals(payload, finalFile.readBytes())
                assertFalse(tempFile.exists())
            }
        }
    }

    @Test
    fun recoverPending_withLocalSlot_promotesInterruptedTemp() {
        val pak = ReplayPortableKey.generate()
        assertTrue(AndroidLocalKeyStore().ensureKey().isSuccess)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val dir = File(activity.cacheDir, "enc-local-recover").also {
                    SessionReplayTestSupport.cleanDir(it)
                }
                writeInterruptedEncryptedTemp(
                    directory = dir,
                    fileName = "crash.replay.enc",
                    portableKey = pak,
                    enableLocalRecoverySlot = true,
                )
                val temp = File(dir, "crash.replay.enc.tmp")
                val finalFile = File(dir, "crash.replay.enc")
                assertTrue(temp.exists())
                assertFalse(finalFile.exists())

                val results = recovery().recover(dir)
                assertEquals(1, results.size)
                assertTrue(
                    "expected Recovered, got ${results.single()}; sdk=${Build.VERSION.SDK_INT}",
                    results.single() is PendingReplayResult.Recovered,
                )
                assertTrue(finalFile.exists())
                assertFalse(temp.exists())
                assertTrue(
                    ReplayEnvelopeIntegrityChecker(2L * 1024L * 1024L)
                        .checkWithPortableKey(finalFile, pak)
                        .isSuccess,
                )
            }
        }
        pak.destroy()
    }

    @Test
    fun recoverPending_withoutLocalSlot_needsPortableKey_thenRecovers() {
        val pak = ReplayPortableKey.generate()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val dir = File(activity.cacheDir, "enc-need-pak").also {
                    SessionReplayTestSupport.cleanDir(it)
                }
                writeInterruptedEncryptedTemp(
                    directory = dir,
                    fileName = "need-pak.replay.enc",
                    portableKey = pak,
                    enableLocalRecoverySlot = false,
                )
                val temp = File(dir, "need-pak.replay.enc.tmp")
                val finalFile = File(dir, "need-pak.replay.enc")
                assertTrue(temp.exists())

                val auto = recovery().recover(dir)
                assertEquals(1, auto.size)
                assertTrue(auto.single() is PendingReplayResult.NeedsPortableKey)
                assertTrue(temp.exists())
                assertFalse(finalFile.exists())

                val withKey = recovery().recoverEncryptedWithPortableKey(dir, pak)
                assertEquals(1, withKey.size)
                assertTrue(withKey.single() is PendingReplayResult.Recovered)
                assertTrue(finalFile.exists())
                assertFalse(temp.exists())
            }
        }
        pak.destroy()
    }

    @Test
    fun recoverPending_doesNotOverwriteExistingUnverifiedFinal() {
        val pak = ReplayPortableKey.generate()
        val otherPak = ReplayPortableKey.generate()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val dir = File(activity.cacheDir, "enc-keep-final").also {
                    SessionReplayTestSupport.cleanDir(it)
                }
                writeEncryptedFinal(
                    directory = dir,
                    fileName = "keep.replay.enc",
                    portableKey = pak,
                    enableLocalRecoverySlot = false,
                )
                val finalFile = File(dir, "keep.replay.enc")
                val before = finalFile.readBytes()

                writeEncryptedFinal(
                    directory = dir,
                    fileName = "orphan.replay.enc",
                    portableKey = otherPak,
                    enableLocalRecoverySlot = false,
                )
                val orphan = File(dir, "orphan.replay.enc")
                val temp = File(dir, "keep.replay.enc.tmp")
                assertTrue(orphan.renameTo(temp))
                assertTrue(temp.exists())
                assertTrue(finalFile.exists())

                val results = recovery().recover(dir)
                assertEquals(1, results.size)
                val result = results.single()
                assertTrue(
                    result is PendingReplayResult.Ignored ||
                        result is PendingReplayResult.NeedsPortableKey ||
                        result is PendingReplayResult.Rejected,
                )
                assertArrayEquals(before, finalFile.readBytes())
                assertTrue(temp.exists())
            }
        }
        pak.destroy()
        otherPak.destroy()
    }

    @Test
    fun concurrentRecover_producesSingleFinal() {
        val pak = ReplayPortableKey.generate()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val dir = File(activity.cacheDir, "enc-concurrent").also {
                    SessionReplayTestSupport.cleanDir(it)
                }
                writeInterruptedEncryptedTemp(
                    directory = dir,
                    fileName = "race.replay.enc",
                    portableKey = pak,
                    enableLocalRecoverySlot = false,
                )
                val temp = File(dir, "race.replay.enc.tmp")
                val finalFile = File(dir, "race.replay.enc")
                assertTrue(temp.exists())
                assertFalse(finalFile.exists())

                val recovery = recovery()
                val barrier = CyclicBarrier(2)
                val recovered = AtomicInteger(0)
                val other = AtomicInteger(0)
                val errors = AtomicReference<Throwable?>(null)
                val outcomes = java.util.concurrent.ConcurrentLinkedQueue<String>()

                fun worker() {
                    try {
                        barrier.await(10, TimeUnit.SECONDS)
                        val results = recovery.recoverEncryptedWithPortableKey(dir, pak)
                        val label = when (val r = results.singleOrNull()) {
                            is PendingReplayResult.Recovered -> {
                                recovered.incrementAndGet()
                                "Recovered"
                            }
                            is PendingReplayResult.Rejected -> {
                                other.incrementAndGet()
                                "Rejected:${r.reason}"
                            }
                            is PendingReplayResult.Ignored -> {
                                other.incrementAndGet()
                                "Ignored:${r.reason}"
                            }
                            is PendingReplayResult.NeedsPortableKey -> {
                                other.incrementAndGet()
                                "NeedsPortableKey"
                            }
                            is PendingReplayResult.Failed -> {
                                other.incrementAndGet()
                                "Failed:${r.reason}"
                            }
                            null -> {
                                other.incrementAndGet()
                                "Empty"
                            }
                        }
                        outcomes.add(label)
                    } catch (error: Throwable) {
                        errors.compareAndSet(null, error)
                    }
                }

                val t1 = Thread(::worker, "enc-recover-a")
                val t2 = Thread(::worker, "enc-recover-b")
                t1.start()
                t2.start()
                t1.join(15_000)
                t2.join(15_000)
                assertEquals("workers threw: ${errors.get()}", null, errors.get())
                assertEquals("outcomes=$outcomes", 1, recovered.get())
                assertEquals("outcomes=$outcomes", 1, other.get())
                assertTrue(finalFile.exists())
                assertFalse(temp.exists())
                assertTrue(
                    ReplayEnvelopeIntegrityChecker(2L * 1024L * 1024L)
                        .checkWithPortableKey(finalFile, pak)
                        .isSuccess,
                )
            }
        }
        pak.destroy()
    }

    @Test
    fun providerCopyDestroyed_longLivedPakRemainsExportable() {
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
    fun deletedLocalKey_returnsNeedsPortableKey_thenPakRecovers() {
        val pak = ReplayPortableKey.generate()
        val keyStore = AndroidLocalKeyStore()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val dir = File(activity.cacheDir, "enc-deleted-lrk").also {
                    SessionReplayTestSupport.cleanDir(it)
                }
                writeInterruptedEncryptedTemp(
                    directory = dir,
                    fileName = "lost-lrk.replay.enc",
                    portableKey = pak,
                    enableLocalRecoverySlot = true,
                )
                keyStore.deleteKeyForTests()

                val auto = recovery().recover(dir)
                assertTrue(
                    "expected NeedsPortableKey after LRK delete, got $auto",
                    auto.single() is PendingReplayResult.NeedsPortableKey,
                )
                assertTrue(File(dir, "lost-lrk.replay.enc.tmp").exists())

                val withKey = recovery().recoverEncryptedWithPortableKey(dir, pak)
                assertTrue(withKey.single() is PendingReplayResult.Recovered)
                assertTrue(File(dir, "lost-lrk.replay.enc").exists())

                assertTrue(AndroidLocalKeyStore().ensureKey().isSuccess)
            }
        }
        pak.destroy()
    }

    private fun recovery(): PendingReplayRecovery =
        PendingReplayRecovery(
            checker = ReplayFileIntegrityChecker(2L * 1024L * 1024L),
            maxFileBytes = 2L * 1024L * 1024L,
        )

    private fun writeInterruptedEncryptedTemp(
        directory: File,
        fileName: String,
        portableKey: ReplayPortableKey,
        enableLocalRecoverySlot: Boolean,
        leaveAsTempOnly: Boolean = true,
        payloadFormat: ReplayPayloadFormat = ReplayPayloadFormat.JSON_V1,
    ) {
        writeEncryptedFinal(
            directory = directory,
            fileName = fileName,
            portableKey = portableKey,
            enableLocalRecoverySlot = enableLocalRecoverySlot,
            payloadFormat = payloadFormat,
        )
        if (!leaveAsTempOnly) return
        val finalFile = File(directory, fileName)
        val tempFile = File(directory, "$fileName.tmp")
        if (tempFile.exists()) tempFile.delete()
        assertTrue(finalFile.renameTo(tempFile))
        assertTrue(tempFile.exists())
        assertFalse(finalFile.exists())
    }

    private fun writeEncryptedFinal(
        directory: File,
        fileName: String,
        portableKey: ReplayPortableKey,
        enableLocalRecoverySlot: Boolean,
        payloadFormat: ReplayPayloadFormat = ReplayPayloadFormat.JSON_V1,
    ) {
        val output = EncryptedReplayOutput(
            directory = directory,
            fileName = fileName,
            portableKeyProvider = { portableKey.copyForUse() },
            enableLocalRecoverySlot = enableLocalRecoverySlot,
        )
        val session = PreparedEncryptionSession.prepare(
            portableKey = portableKey.copyForUse(),
            enableLocalRecoverySlot = enableLocalRecoverySlot,
            payloadFormat = payloadFormat,
        ).getOrThrow()
        try {
            if (enableLocalRecoverySlot) {
                assertTrue(
                    "local recovery slot was requested but unavailable",
                    session.localRecoveryAvailable,
                )
            }
            val document = when (payloadFormat) {
                ReplayPayloadFormat.JSON_V1 -> minimalDocument()
                ReplayPayloadFormat.PROTOBUF_V1 -> minimalDocumentWithStopped()
            }
            val payload = when (payloadFormat) {
                ReplayPayloadFormat.JSON_V1 -> JsonReplayPayloadCodec.encode(document).getOrThrow()
                ReplayPayloadFormat.PROTOBUF_V1 -> ProtoReplayPayloadCodec.encode(document).getOrThrow()
            }
            try {
                val write = ReplayEnvelopeWriter(2L * 1024L * 1024L)
                    .write(payload, output, session)
                assertTrue(write.isSuccess)
                assertTrue(output.finalFile.exists())
            } finally {
                ReplaySecret.wipe(payload)
            }
        } finally {
            session.destroy()
        }
    }

    private fun minimalDocument(): ReplayDocument = ReplayDocument(
        format = "android-session-replay",
        version = 1,
        header = ReplayHeader(1, 1080, 2400, 3.0, "portrait", "0.1.0"),
        frames = listOf(
            FullSnapshotFrame(
                timestampMs = 0,
                nodes = listOf(
                    ReplayNode(
                        id = 1,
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
            ReplayEvent(type = "recordingStarted", timestampMs = 0),
            ReplayEvent(type = "recordingStopped", timestampMs = 10),
        ),
    )

    private fun minimalDocumentWithStopped(): ReplayDocument = minimalDocument()
}

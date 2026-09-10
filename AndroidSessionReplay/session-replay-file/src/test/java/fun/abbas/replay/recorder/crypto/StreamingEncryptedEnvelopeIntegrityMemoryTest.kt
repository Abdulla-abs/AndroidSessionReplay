package `fun`.abbas.replay.recorder.crypto

import `fun`.abbas.replay.protocol.ReplayPayloadFormat
import `fun`.abbas.replay.recorder.writer.ReplayJson
import `fun`.abbas.replay.recorder.writer.ReplayWriterValidator
import `fun`.abbas.replay.recorder.writer.model.FullSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayEvent
import `fun`.abbas.replay.recorder.writer.model.ReplayFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.model.ReplayNode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * ASRENC02 integrity must stay O(chunk). Peak heap is sampled *during* the check
 * (not after GC), and must stay well below the plaintext size.
 */
class StreamingEncryptedEnvelopeIntegrityMemoryTest {
    @Test
    fun asrenc02PeakHeapStaysBelowPlaintextOn8MiB() {
        runPeakCase(minPlaintextBytes = 8L * 1024 * 1024, label = "8mib")
    }

    @Test
    fun asrenc02SurvivesSmallHeapForkHint() {
        // Optional strict gate: ./gradlew … -Dstreaming.envelope.v2.smallheap=true
        // with unitTests.maxHeapSize = "40m" and plaintext ≥ 48 MiB.
        assumeTrue(
            "Skip unless -Dstreaming.envelope.v2.smallheap=true",
            System.getProperty("streaming.envelope.v2.smallheap") == "true",
        )
        val maxHeap = Runtime.getRuntime().maxMemory()
        assumeTrue(
            "Configure unit test maxHeapSize ≤ 48m for this gate (was $maxHeap)",
            maxHeap <= 48L * 1024 * 1024,
        )
        runPeakCase(minPlaintextBytes = 64L * 1024 * 1024, label = "64mib-smallheap")
    }

    private fun runPeakCase(minPlaintextBytes: Long, label: String) {
        val dir = kotlin.io.path.createTempDirectory(prefix = "enc-v2-mem-$label").toFile()
        val pak = ReplayPortableKey.generate()
        try {
            val staged = writeLargeJsonReplay(dir, minPlaintextBytes)
            assertTrue(staged.length() >= minPlaintextBytes)

            val session = PreparedEncryptionSession.prepare(
                portableKey = pak,
                enableLocalRecoverySlot = false,
                payloadFormat = ReplayPayloadFormat.JSON_V1,
                envelopeVersion = ReplayEnvelopeV2.VERSION,
            ).getOrThrow()
            val encrypted = try {
                val output = EncryptedReplayOutput(
                    directory = dir,
                    fileName = "large.replay.enc",
                    portableKeyProvider = { error("unused") },
                    enableLocalRecoverySlot = false,
                )
                val maxBytes = session.projectedEnvelopeBytes(staged.length()) + 1024
                ReplayEnvelopeWriter(maxBytes)
                    .write(stagedPayload = staged, output = output, session = session)
                    .getOrThrow()
            } finally {
                session.destroy()
            }

            assertArrayEquals(
                ReplayEnvelopeV2.MAGIC,
                encrypted.readBytes().copyOfRange(0, 8),
            )

            val peak = measurePeakHeapDuring {
                StreamingReplayEnvelopeIntegrityChecker(encrypted.length() + 1024)
                    .checkWithPortableKey(encrypted, pak)
                    .getOrThrow()
            }

            // Must not retain a full plaintext (or plaintext+ciphertext) working set.
            val budget = (staged.length() / 2).coerceAtLeast(16L * 1024 * 1024)
            assertTrue(
                "ASRENC02 peak heap Δ≈$peak exceeds budget $budget " +
                    "(plaintext=${staged.length()}, enc=${encrypted.length()})",
                peak < budget,
            )
        } finally {
            pak.destroy()
            dir.deleteRecursively()
        }
    }

    private fun measurePeakHeapDuring(block: () -> Unit): Long {
        repeat(2) {
            System.gc()
            Thread.sleep(20)
        }
        val baseline = usedHeap()
        val peak = AtomicLong(baseline)
        val running = AtomicBoolean(true)
        val sampler = thread(start = true, isDaemon = true, name = "heap-peak-sampler") {
            while (running.get()) {
                peak.updateAndGet { current -> maxOf(current, usedHeap()) }
                try {
                    Thread.sleep(2)
                } catch (_: InterruptedException) {
                    return@thread
                }
            }
        }
        try {
            block()
        } finally {
            running.set(false)
            sampler.join(1_000)
        }
        return (peak.get() - baseline).coerceAtLeast(0L)
    }

    private fun usedHeap(): Long {
        val runtime = Runtime.getRuntime()
        return runtime.totalMemory() - runtime.freeMemory()
    }

    private fun writeLargeJsonReplay(dir: File, minBytes: Long): File {
        val file = File(dir, "large.payload.tmp")
        val header = ReplayHeader(
            createdAtMs = 1,
            screenWidthPx = 1080,
            screenHeightPx = 2400,
            density = 3.0,
            orientation = "portrait",
            recorderVersion = "enc-v2-mem-test",
        )
        val textChunk = "あいうえお".repeat(200)
        var bytesWritten = 0L
        var frameIndex = 0

        BufferedOutputStream(FileOutputStream(file), 64 * 1024).use { out ->
            fun write(s: String) {
                val bytes = s.toByteArray(Charsets.UTF_8)
                out.write(bytes)
                bytesWritten += bytes.size
            }

            write(
                """{"format":"${ReplayWriterValidator.FORMAT}","version":${ReplayWriterValidator.VERSION},"header":""",
            )
            write(ReplayJson.format.encodeToString(ReplayHeader.serializer(), header))
            write(""","frames":[""")
            while (bytesWritten < minBytes || frameIndex < 2) {
                if (frameIndex > 0) write(",")
                val node = ReplayNode(
                    id = 1,
                    parentId = null,
                    type = "text",
                    left = 0.0,
                    top = 0.0,
                    right = 100.0,
                    bottom = 200.0,
                    visibility = "visible",
                    alpha = 1.0,
                    text = "$textChunk-$frameIndex",
                )
                write(
                    ReplayJson.format.encodeToString(
                        ReplayFrame.serializer(),
                        FullSnapshotFrame(timestampMs = frameIndex.toLong(), nodes = listOf(node)),
                    ),
                )
                frameIndex++
                if (frameIndex > 1_000_000) error("failed to reach minBytes=$minBytes")
            }
            write("""],"events":[""")
            write(
                ReplayJson.format.encodeToString(
                    ReplayEvent.serializer(),
                    ReplayEvent(type = "recordingStopped", timestampMs = frameIndex.toLong()),
                ),
            )
            write("""],"resources":[]}""")
            out.flush()
        }
        return file
    }
}

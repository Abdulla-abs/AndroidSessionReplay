package `fun`.abbas.replay.recorder.writer

import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.writer.model.FullSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import `fun`.abbas.replay.recorder.writer.model.ReplayEvent
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.model.ReplayNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Host JVM coverage for plaintext recovery races and atomic promote.
 *
 * On JVM hosts [AtomicFileMoves] uses the NIO backend (not Dalvik Os.link/rename).
 * API 24–25 Os paths remain device instrumentation (`maxSdkVersion = 25`) when available.
 */
class PlaintextRecoveryConcurrencyTest {
    @Test
    fun concurrentRecover_producesSingleFinal() {
        val dir = kotlin.io.path.createTempDirectory(prefix = "plain-concurrent").toFile()
        try {
            val output = ReplayOutput(dir, "race.replay")
            writeTemp(output, validDocument())
            assertTrue(output.tempFile.exists())
            assertFalse(output.finalFile.exists())

            val recovery = PendingReplayRecovery(ReplayFileIntegrityChecker(1024 * 1024L))
            val barrier = CyclicBarrier(2)
            val recovered = AtomicInteger(0)
            val other = AtomicInteger(0)
            val errors = AtomicReference<Throwable?>(null)

            fun worker() {
                try {
                    barrier.await(10, TimeUnit.SECONDS)
                    when (val result = recovery.recover(dir).singleOrNull()) {
                        is PendingReplayResult.Recovered -> recovered.incrementAndGet()
                        is PendingReplayResult.Ignored,
                        is PendingReplayResult.Rejected,
                        is PendingReplayResult.Failed,
                        is PendingReplayResult.NeedsPortableKey,
                        null,
                        -> other.incrementAndGet()
                    }
                } catch (error: Throwable) {
                    errors.compareAndSet(null, error)
                }
            }

            val t1 = Thread(::worker, "plain-recover-a")
            val t2 = Thread(::worker, "plain-recover-b")
            t1.start()
            t2.start()
            t1.join(15_000L)
            t2.join(15_000L)

            assertEquals(null, errors.get())
            // Plaintext recovery uses replaceExisting=true, so a race may report Recovered
            // from both workers; the durable invariant is a single valid final.
            assertTrue("at least one worker must recover", recovered.get() >= 1)
            assertEquals(2, recovered.get() + other.get())
            assertTrue(output.finalFile.exists())
            assertFalse(output.tempFile.exists())
            assertTrue(
                ReplayFileIntegrityChecker(1024 * 1024L).check(output.finalFile).isSuccess,
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun atomicReplace_promotesValidTempOverCorruptFinal() {
        val dir = kotlin.io.path.createTempDirectory(prefix = "plain-promote").toFile()
        try {
            val output = ReplayOutput(dir, "promote.replay")
            output.finalFile.writeText("{corrupt")
            writeTemp(output, validDocument())

            AtomicFileMoves.replace(output.tempFile, output.finalFile)

            assertTrue(output.finalFile.exists())
            assertFalse(output.tempFile.exists())
            assertTrue(
                ReplayFileIntegrityChecker(1024 * 1024L).check(output.finalFile).isSuccess,
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun recoverPlaintext_afterReplacePath_isIdempotent() {
        val dir = kotlin.io.path.createTempDirectory(prefix = "plain-idem").toFile()
        try {
            val output = ReplayOutput(dir, "session.replay")
            writeTemp(output, validDocument())
            val recovery = PendingReplayRecovery(ReplayFileIntegrityChecker(1024 * 1024L))

            val first = recovery.recover(dir)
            assertEquals(1, first.size)
            assertTrue(first.single() is PendingReplayResult.Recovered)

            writeTemp(output, validDocument())
            val second = recovery.recover(dir)
            assertEquals(1, second.size)
            assertTrue(
                "valid final must not be overwritten",
                second.single() is PendingReplayResult.Ignored,
            )
            assertTrue(output.finalFile.exists())
            assertTrue(output.tempFile.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun writeTemp(output: ReplayOutput, document: ReplayDocument) {
        output.directory.mkdirs()
        output.tempFile.writeText(
            ReplayJson.format.encodeToString(ReplayDocument.serializer(), document),
        )
    }

    private fun validDocument(): ReplayDocument = ReplayDocument(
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
        events = listOf(ReplayEvent(type = "recordingStarted", timestampMs = 0)),
    )
}

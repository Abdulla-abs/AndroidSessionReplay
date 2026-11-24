package `fun`.abbas.replay.recorder

import android.os.Looper
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import `fun`.abbas.replay.LegacyMainActivity as MainActivity
import `fun`.abbas.replay.recorder.api.PendingReplayRecoveryResult
import `fun`.abbas.replay.recorder.api.RecorderState
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.api.ReplayStartResult
import `fun`.abbas.replay.recorder.api.ReplayStopResult
import `fun`.abbas.replay.recorder.api.SessionReplay
import `fun`.abbas.replay.recorder.api.SessionReplayConfig
import `fun`.abbas.replay.recorder.writer.ReplayFileIntegrityChecker
import `fun`.abbas.replay.recorder.writer.ReplayJson
import `fun`.abbas.replay.recorder.writer.model.FullSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import `fun`.abbas.replay.recorder.writer.model.ReplayEvent
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.model.ReplayNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class ReplayPendingRecoveryInstrumentedTest {

    @Test
    fun scheduleRecoverPending_deliversOnMain_andRecoversValidTemp() {
        SessionReplayTestSupport.install(
            SessionReplayConfig(maxFileBytes = 1024 * 1024L, minFreeDiskBytes = 1L),
        )
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val outputRef = AtomicReference<ReplayOutput>()
                scenario.onActivity { activity ->
                    val dir = File(activity.cacheDir, "instrumented-recovery").also {
                        SessionReplayTestSupport.cleanDir(it)
                    }
                    val output = ReplayOutput(dir, "crash-session.replay")
                    outputRef.set(output)
                    val document = minimalDocument()
                    output.tempFile.writeText(
                        ReplayJson.format.encodeToString(ReplayDocument.serializer(), document),
                    )
                    assertTrue(output.tempFile.exists())
                    assertFalse(output.finalFile.exists())
                }

                val output = outputRef.get()
                val callbackThread = AtomicReference<Thread>()
                val resultsRef = AtomicReference<List<PendingReplayRecoveryResult>>()
                val latch = CountDownLatch(1)

                // Must wait on the instrumentation thread: the callback is delivered on main.
                SessionReplay.scheduleRecoverPending(output.directory) { results ->
                    callbackThread.set(Thread.currentThread())
                    resultsRef.set(results)
                    latch.countDown()
                }

                assertTrue(latch.await(15, TimeUnit.SECONDS))
                assertEquals(Looper.getMainLooper().thread, callbackThread.get())
                assertEquals(1, resultsRef.get().size)
                assertTrue(resultsRef.get().single() is PendingReplayRecoveryResult.Recovered)
                assertTrue(output.finalFile.exists())
                assertFalse(output.tempFile.exists())
                assertTrue(
                    ReplayFileIntegrityChecker(1024 * 1024L).check(output.finalFile).isSuccess,
                )
            }
        } finally {
            SessionReplayTestSupport.restoreDemo()
        }
    }

    @Test
    fun rejectedTemp_doesNotBlockNewRecording() {
        val outputRef = AtomicReference<ReplayOutput>()
        val dirRef = AtomicReference<File>()

        SessionReplayTestSupport.install(
            SessionReplayConfig(
                sampleIntervalMs = 100L,
                fullSnapshotIntervalMs = 500L,
                maxFileBytes = 1024 * 1024L,
                minFreeDiskBytes = 1L,
            ),
        )
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val dir = File(activity.cacheDir, "instrumented-recovery-reject").also {
                        SessionReplayTestSupport.cleanDir(it)
                    }
                    dirRef.set(dir)
                    File(dir, "broken.replay.tmp").writeText("{truncated")
                    outputRef.set(ReplayOutput(dir, "after-reject.replay"))
                }

                val recoverLatch = CountDownLatch(1)
                SessionReplay.scheduleRecoverPending(dirRef.get()) { recoverLatch.countDown() }
                assertTrue(recoverLatch.await(15, TimeUnit.SECONDS))
                assertTrue(File(dirRef.get(), "broken.replay.tmp").exists())

                assertTrue(startSessionReplayBlocking(outputRef.get()) is ReplayStartResult.Success)

                val stopResult = SessionReplayTestSupport.stopBlocking()
                assertTrue(stopResult is ReplayStopResult.Success)
                val file = (stopResult as ReplayStopResult.Success).file.file
                assertTrue(file.exists())
                assertTrue(ReplayFileIntegrityChecker(1024 * 1024L).check(file).isSuccess)
                assertEquals(null, SessionReplay.state())
            }
        } finally {
            SessionReplayTestSupport.restoreDemo()
        }
    }

    @Test
    fun normalStop_filePassesIntegrityRecheck() {
        val outputRef = AtomicReference<ReplayOutput>()

        SessionReplayTestSupport.install(
            SessionReplayConfig(
                sampleIntervalMs = 100L,
                fullSnapshotIntervalMs = 500L,
                minFreeDiskBytes = 1L,
            ),
        )
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val dir = File(activity.cacheDir, "instrumented-integrity-stop").also {
                        SessionReplayTestSupport.cleanDir(it)
                    }
                    outputRef.set(ReplayOutput(dir, "stop-integrity.replay"))
                }

                assertTrue(startSessionReplayBlocking(outputRef.get()) is ReplayStartResult.Success)
                assertEquals(RecorderState.Recording, SessionReplay.state())

                val stopResult = SessionReplayTestSupport.stopBlocking()
                assertTrue(stopResult is ReplayStopResult.Success)
                val file = (stopResult as ReplayStopResult.Success).file.file
                assertTrue(ReplayFileIntegrityChecker(1024 * 1024L).check(file).isSuccess)
            }
        } finally {
            SessionReplayTestSupport.restoreDemo()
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
        events = listOf(ReplayEvent(type = "recordingStarted", timestampMs = 0)),
    )
}
